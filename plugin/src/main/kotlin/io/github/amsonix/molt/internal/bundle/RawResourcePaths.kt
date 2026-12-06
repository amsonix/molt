package io.github.amsonix.molt.internal.bundle

import java.io.File

/**
 * 从 molt 自己的资源映射文件里找出「原本是 `res/raw/` 的条目」在产物里的**最终路径**。
 *
 * ## 为什么不能按旧路径前缀找
 *
 * `res/raw/x.txt` 在产物里不再是 `res/raw/x.txt`：molt 的资源名混淆会把**目录与文件名一起改**。
 *
 * 更隐蔽的是上游还有一层：**AGP release 的资源优化（`aapt2 optimize --shorten-resource-paths`）
 * 会把所有资源文件扁平化到 `res/`**，`res/raw/molt_raw_probe.txt` 在 transform 的输入 APK 里
 * 已经是 `res/dz.txt`（实测，见 `resources-mapping.txt`）。所以：
 *
 * - 按 `res/raw/` 前缀匹配：release 产物里一条都命中不了（debug 未扁平化时才碰巧能命中）
 * - 按文件名 glob 匹配：文件名与目录名都已被改写，同样命中不了
 *
 * ## 唯一可靠的依据：资源 id
 *
 * 映射文件的 `res id mapping` 段保留「原始资源名 → 混淆名」，`res entries path mapping` 段保留
 * 「旧路径 → 最终路径」，两段的第一列都是同一个资源 id。按 id 把两段连起来，就能从
 * `raw/<原始资源名>` 精确定位到产物里的最终路径，与目录/文件名是否被扁平化无关。
 *
 * ## 两种映射格式
 *
 * | 产物 | id 段的名字 | 路径段的旧/新 |
 * |---|---|---|
 * | APK | `raw/molt_raw_probe` | `res/dz.txt` → `res/ajb6/rblv2.txt` |
 * | AAB | `com.example.R.raw.config` | `base/res/raw/config.xml` → `res/c/config.xml`（新路径缺模块前缀） |
 *
 * AAB 的最终路径要补回模块前缀（从旧路径第一段取），否则条目名对不上 zip。
 */
internal object RawResourcePaths {

    /** 一条待加密的 raw 资源。 */
    data class Entry(
        /** `0x7f070004`；只有「旧路径前缀」兜底命中时可能为 null。 */
        val resourceId: String?,
        /** 原文件名（含扩展名），用于清单 glob 与告警展示。 */
        val fileName: String,
        /** 产物里的完整 zip 条目名（AAB 带 `base/` 前缀）。 */
        val finalPath: String,
    )

    private const val ID_SECTION = "res id mapping:"
    private const val PATH_SECTION = "res entries path mapping:"
    private const val RAW_TYPE = "raw"
    private const val RES_PREFIX = "res/"

    private val ID_LINE = Regex("""^\t(\S+)\s:\s(\S+)\s->\s(\S+)$""")
    /** id 列可缺省：旧版/手工映射里只有 `旧路径 -> 新路径`。 */
    private val PATH_LINE = Regex("""^\t(?:(\S+)\s:\s)?(\S+)\s->\s(\S+)$""")

    /**
     * @return 命中的条目（按最终路径去重、保持映射里的顺序）
     */
    fun entriesFromMapping(mappingFile: File, filePatterns: List<String>): List<Entry> {
        if (!mappingFile.isFile || filePatterns.isEmpty()) return emptyList()

        // id -> 原始资源名（type=raw 才收）
        val rawNamesById = linkedMapOf<String, String>()
        // id -> [(旧路径, 最终路径)]；同一 id 的多个配置（不同 qualifier）都要保留
        val pathsById = linkedMapOf<String, MutableList<Pair<String, String>>>()
        // debug 未扁平化：旧路径仍带 `res/raw/`，不依赖 id 也能定位
        val legacy = linkedMapOf<String, Entry>()

        var section = Section.NONE
        mappingFile.forEachLine { rawLine ->
            when {
                rawLine.startsWith(ID_SECTION) -> section = Section.ID
                rawLine.startsWith(PATH_SECTION) -> section = Section.PATH
                rawLine.isBlank() -> Unit
                section == Section.ID -> {
                    val match = ID_LINE.matchEntire(rawLine) ?: return@forEachLine
                    val id = match.groupValues[1]
                    if (id == "null") return@forEachLine
                    val fullName = match.groupValues[2]
                    if (typeOf(fullName) == RAW_TYPE) {
                        rawNamesById[id] = simpleNameOf(fullName)
                    }
                }
                section == Section.PATH -> {
                    val match = PATH_LINE.matchEntire(rawLine) ?: return@forEachLine
                    val id = match.groupValues[1]
                    val oldPath = match.groupValues[2]
                    val newPath = match.groupValues[3]
                    val finalPath = zipPath(oldPath, newPath)
                    if (id.isNotEmpty() && id != "null") {
                        pathsById.getOrPut(id) { mutableListOf() }.add(oldPath to finalPath)
                    }
                    if (stripModule(oldPath).startsWith("$RES_PREFIX$RAW_TYPE/")) {
                        val fileName = oldPath.substringAfterLast('/')
                        if (matchesPatterns(fileName, filePatterns)) {
                            legacy.putIfAbsent(finalPath, Entry(null, fileName, finalPath))
                        }
                    }
                }
            }
        }

        val result = linkedMapOf<String, Entry>()
        for ((id, name) in rawNamesById) {
            for ((_, finalPath) in pathsById[id].orEmpty()) {
                val fileName = name + extensionOf(finalPath)
                if (matchesPatterns(fileName, filePatterns)) {
                    result.putIfAbsent(finalPath, Entry(id, fileName, finalPath))
                }
            }
        }
        legacy.forEach { (path, entry) -> result.putIfAbsent(path, entry) }
        return result.values.toList()
    }

    /** 兼容旧调用：只要最终路径。 */
    fun fromResourceMapping(mappingFile: File, filePatterns: List<String>): Set<String> =
        entriesFromMapping(mappingFile, filePatterns).mapTo(linkedSetOf()) { it.finalPath }

    /**
     * AAB 的映射里新路径是相对模块的（`res/c/x.xml`），旧路径带模块名（`base/res/raw/x.xml`）。
     * 用旧路径第一段补回前缀；APK 旧路径以 `res/` 开头，前缀为空。
     */
    private fun zipPath(oldPath: String, newPath: String): String {
        val module = modulePrefixOf(oldPath)
        return if (module.isEmpty() || newPath.startsWith(module)) newPath else module + newPath
    }

    private fun modulePrefixOf(path: String): String {
        val first = path.substringBefore('/')
        return if (first == "res" || first.isEmpty()) "" else "$first/"
    }

    private fun stripModule(path: String): String {
        val module = modulePrefixOf(path)
        return if (module.isEmpty()) path else path.removePrefix(module)
    }

    /** `raw/x`、`base/raw/x`、`com.example.R.raw.x` 都取倒数第二段作为资源类型。 */
    private fun typeOf(fullName: String): String {
        val segments = segmentsOf(fullName)
        return if (segments.size >= 2) segments[segments.size - 2] else ""
    }

    private fun simpleNameOf(fullName: String): String = segmentsOf(fullName).last()

    /** 资源名的分隔符可能是 `/`（APK）或 `.`（AAB 的 `R.raw.x`）；资源名本身不含这两种字符。 */
    private fun segmentsOf(fullName: String): List<String> =
        fullName.replace('.', '/').split('/').filter { it.isNotEmpty() }

    /** 最终路径的扩展名（含点）；没有扩展名时返回空串。 */
    private fun extensionOf(path: String): String {
        val fileName = path.substringAfterLast('/')
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) fileName.substring(dot) else ""
    }

    /** glob → 正则：`*` 匹配任意长度，`?` 匹配单字符。 */
    private fun matchesPatterns(name: String, patterns: List<String>): Boolean =
        patterns.any { pattern ->
            val regex = buildString {
                append('^')
                for (ch in pattern) {
                    when (ch) {
                        '*' -> append(".*")
                        '?' -> append('.')
                        '.' -> append("\\.")
                        else -> if (ch.isLetterOrDigit() || ch == '_' || ch == '-') append(ch) else append(Regex.escape(ch.toString()))
                    }
                }
                append('$')
            }
            Regex(regex).matches(name)
        }

    private enum class Section { NONE, ID, PATH }
}
