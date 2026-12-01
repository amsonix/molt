package io.github.amsonix.molt.internal.bundle

import java.io.File

/**
 * 从 molt 自己的资源映射文件里找出「原本是 `res/raw/` 的条目」在产物里的**最终路径**。
 *
 * ## 为什么需要它
 *
 * `res/raw/x.json` 在产物里不再是 `res/raw/x.json` —— 资源名混淆会把**目录与文件名一起改**，
 * 实测 `res/raw/molt_raw_probe.txt` 变成 `res/ajb6/rblv2.txt`。所以：
 *
 * - 按前缀 `res/raw/` 匹配：一条都命中不了
 * - 按文件名 glob 匹配：文件名也被改了，同样命中不了
 *
 * 唯一可靠的依据是 molt 在 arsc 改写阶段自己写出的映射文件里的「旧路径 → 新路径」。
 */
internal object RawResourcePaths {

    private val PATH_LINE = Regex("""^\t(?:.*\s:\s)?(\S+)\s->\s(\S+)$""")

    /**
     * @param mappingFile `resources-mapping.txt`
     * @param filePatterns 与 assetsEncrypt 共用同一份清单；匹配**原文件名**（改名之后就没有意义了）
     * @return 需要加密的最终路径集合；文件不存在或解析不到时返回空集（调用方按"无可加密条目"处理）
     */
    fun fromResourceMapping(mappingFile: File, filePatterns: List<String>): Set<String> {
        if (!mappingFile.isFile || filePatterns.isEmpty()) return emptySet()
        val result = linkedSetOf<String>()
        var inPathSection = false
        mappingFile.forEachLine { rawLine ->
            if (rawLine.startsWith("res entries path mapping:")) {
                inPathSection = true
                return@forEachLine
            }
            if (!inPathSection) return@forEachLine
            if (rawLine.isBlank()) return@forEachLine
            val match = PATH_LINE.matchEntire(rawLine) ?: return@forEachLine
            val oldPath = match.groupValues[1]
            val newPath = match.groupValues[2]
            if (!oldPath.startsWith("res/raw/")) return@forEachLine
            val name = oldPath.substringAfterLast('/')
            if (matchesPatterns(name, filePatterns)) {
                result += newPath
            }
        }
        return result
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
}
