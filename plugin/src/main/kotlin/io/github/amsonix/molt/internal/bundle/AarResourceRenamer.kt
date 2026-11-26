package io.github.amsonix.molt.internal.bundle

import io.github.amsonix.molt.internal.keep.KeepFilter
import io.github.amsonix.molt.internal.keep.KeepXmlParser
import io.github.amsonix.molt.internal.util.ObfuscateNaming
import io.github.amsonix.molt.internal.util.SeedRandom
import io.github.amsonix.molt.internal.util.normalizePath
import java.io.File
import java.util.regex.Pattern
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * AAR 资源名混淆：AAR 没有 resources.arsc，但 res/ 里的条目名、XML 引用、R.txt 与 R 类字段
 * 共同构成了宿主 app 编译期看到的资源名。这里按 seed 重命名这些名字，keep.xml 声明的资源保留原名。
 *
 * R 类字段的改名在 [AarClassRenamer] 里通过 ASM Remapper.mapFieldName 完成（本对象只产出映射）。
 */
internal object AarResourceRenamer {

    data class Entry(
        val type: String,
        val originalName: String,
        val obfuscatedName: String,
    ) {
        val key: String get() = "$type/$originalName"
    }

    data class Result(
        val entries: List<Entry>,
        /** key = "R$<type>/<fieldName>"，供 AarClassRenamer.mapFieldName 使用。 */
        val fieldMapping: Map<String, String>,
        /** styleable 复合字段：`styleable/Style_attr -> newStyle_newAttr`（R.txt 与 R 类都用它）。 */
        val styleableFields: Map<String, String> = emptyMap(),
    ) {
        fun mappingText(): String = buildString {
            appendLine("# molt aar resource name mapping")
            entries.sortedBy { it.key }.forEach { appendLine("${it.key} -> ${it.obfuscatedName}") }
            styleableFields.toSortedMap().forEach { (key, value) -> appendLine("$key -> $value") }
        }
    }

    private val FILE_RESOURCE_TYPES = setOf(
        "anim", "animator", "color", "drawable", "font", "interpolator", "layout",
        "menu", "mipmap", "navigation", "raw", "transition", "xml",
    )
    private val VALUE_TAG_TO_TYPE = mapOf(
        "array" to "array", "bool" to "bool", "color" to "color", "dimen" to "dimen",
        "fraction" to "fraction", "id" to "id", "integer" to "integer",
        "plurals" to "plurals", "string" to "string", "string-array" to "array",
        "integer-array" to "array", "style" to "style", "declare-styleable" to "styleable",
        "attr" to "attr",
    )
    private val VALUE_DECLARATION = Regex(
        """<(string|color|dimen|bool|integer|plurals|style|array|attr|id|fraction|""" +
            """string-array|integer-array|declare-styleable)\b[^>]*\bname="([^"]+)\"""",
    )
    /**
     * `<style ...>...</style>`：块内的 `<item name="android:background">` 是**样式属性赋值**，
     * 不是资源声明；把它当资源改名会产出 link 时报 `style attribute 'attr/xxx' not found` 的坏 AAR。
     * 匹配时排除自闭合的 `<style ... />`。
     */
    private val STYLE_BLOCK = Regex("""<style\b[^>]*?(?<!/)>[\s\S]*?</style>""")
    /** `<item ...>` 只有在带显式 `type` 时才是资源声明（如 `<item name="x" type="id"/>`）。 */
    private val ITEM_DECLARATION = Regex("""<item\b([^>]*)>""")
    private val ITEM_NAME_ATTR = Regex("""\bname="([^"]+)"""")
    private val ITEM_TYPE_ATTR = Regex("""\btype="([^"]+)"""")
    /** <declare-styleable name="LibraryView"> ... <attr name="foo" /> ... */
    private val STYLEABLE_BLOCK = Regex(
        """<declare-styleable\b[^>]*\bname="([^"]+)"[^>]*>([\s\S]*?)</declare-styleable>""",
    )
    private val STYLEABLE_ATTR = Regex("""<attr\b[^>]*\bname="([^"]+)\"""")
    /** 库 AAR 的 R.txt 用 `int type name 0x0`，应用侧 `public type name 0x...` 也要兼容。 */
    private val R_TXT_LINE = Regex("""^(?:public\s+|int(?:\[\])?\s+)([a-z-]+)\s+(\S+)""")

    /** 从 AAR 中扫描资源名并生成映射；不改动输入。 */
    fun buildMapping(
        aar: File,
        seed: Int,
        keepRules: List<KeepXmlParser.KeepResource>,
    ): Result {
        val candidates = linkedMapOf<String, Pair<String, String>>() // key -> (type, name)
        ZipFile(aar).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                if (entry.isDirectory || !entry.name.startsWith("res/")) return@forEach
                val path = normalizePath(entry.name)
                val segments = path.split('/')
                if (segments.size < 3) return@forEach
                val rawType = segments[1].substringBefore('-')
                // 固定名构建规则文件：保持原名，不参与改名。
                // 注意：aapt2 也识别 res/raw/*.keep.xml / keep_<name>.xml 等自定义名称的 keep 文件；
                // 当前规则只固定 keep.xml（见 README/配置文档说明）。
                if (path == "res/raw/keep.xml") return@forEach
                if (rawType.startsWith("values")) {
                    if (path.endsWith(".xml")) {
                        val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                        // 只清空 <style> 内部，保留开标签：样式本身仍是资源（style/xxx）。
                        val declarations = STYLE_BLOCK.replace(text) { match ->
                            match.value.substring(0, match.value.indexOf('>') + 1) + "</style>"
                        }
                        for (match in VALUE_DECLARATION.findAll(declarations)) {
                            val type = VALUE_TAG_TO_TYPE[match.groupValues[1]] ?: continue
                            val name = match.groupValues[2]
                            // 带命名空间前缀的名字（android:background 等）不可能是本模块的资源名。
                            if (name.contains(':')) continue
                            if (KeepFilter.shouldObfuscate(type, name, keepRules)) {
                                candidates.putIfAbsent("$type/$name", type to name)
                            }
                        }
                        for (match in ITEM_DECLARATION.findAll(declarations)) {
                            val attrs = match.groupValues[1]
                            val name = ITEM_NAME_ATTR.find(attrs)?.groupValues?.get(1) ?: continue
                            val type = ITEM_TYPE_ATTR.find(attrs)?.groupValues?.get(1) ?: continue
                            if (name.contains(':') || type.contains(':')) continue
                            if (KeepFilter.shouldObfuscate(type, name, keepRules)) {
                                candidates.putIfAbsent("$type/$name", type to name)
                            }
                        }
                    }
                    return@forEach
                }
                if (rawType !in FILE_RESOURCE_TYPES) return@forEach
                val name = segments.last().substringBeforeLast('.')
                if (name.isBlank()) return@forEach
                if (KeepFilter.shouldObfuscate(rawType, name, keepRules)) {
                    candidates.putIfAbsent("$rawType/$name", rawType to name)
                }
            }
        }

        val used = hashSetOf<String>()
        val entries = candidates.entries.sortedBy { it.key }.map { (key, pair) ->
            val (type, name) = pair
            var obfuscated: String
            do {
                obfuscated = ObfuscateNaming.nextResourceName(
                    SeedRandom.create(seed, "aar-res-$key"),
                    type.first(),
                )
            } while (!used.add("$type/$obfuscated") || keepRules.any {
                    it.type.equals(type, ignoreCase = true) && it.name == obfuscated
                })
            Entry(type, name, obfuscated)
        }
        val byKey = entries.associateBy { it.key }
        // styleable 复合字段（R.txt / R 类）：LibraryView_foo -> <新 styleable>_<新 attr>
        val styleableFields = linkedMapOf<String, String>()
        ZipFile(aar).use { zip ->
            zip.entries().asSequence()
                .filter { it.name.startsWith("res/values") && it.name.endsWith(".xml") }
                .forEach { entry ->
                    val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    STYLEABLE_BLOCK.findAll(text).forEach { block ->
                        val styleable = byKey["styleable/${block.groupValues[1]}"] ?: return@forEach
                        STYLEABLE_ATTR.findAll(block.groupValues[2]).forEach { attrMatch ->
                            val attr = byKey["attr/${attrMatch.groupValues[1]}"] ?: return@forEach
                            styleableFields.putIfAbsent(
                                "styleable/${styleable.originalName}_${attr.originalName}",
                                "${styleable.obfuscatedName}_${attr.obfuscatedName}",
                            )
                        }
                    }
                }
        }
        return Result(
            entries = entries,
            fieldMapping = entries.associate { it.key to it.obfuscatedName } + styleableFields,
            styleableFields = styleableFields,
        )
    }

    /** 把资源名改写应用到 AAR：res 路径、XML 引用、R.txt；classes.jar 由 AarClassRenamer 处理。 */
    fun patchZipInPlace(aar: File, result: Result) {
        if (result.entries.isEmpty()) return
        val temp = File.createTempFile("molt-aar-res", ".aar", aar.parentFile)
        try {
            val byKey = result.entries.associateBy { it.key }
            ZipFile(aar).use { zipIn ->
                ZipOutputStream(temp.outputStream().buffered()).use { zipOut ->
                    zipIn.entries().asSequence().forEach { entry ->
                        val originalPath = normalizePath(entry.name)
                        val bytes = zipIn.getInputStream(entry).use { it.readBytes() }
                        if (entry.isDirectory) {
                            zipOut.putNextEntry(AarZipEntries.entry(entry.name))
                            zipOut.closeEntry()
                            return@forEach
                        }
                        val newPath = renamedPath(originalPath, byKey)
                        val newBytes = when {
                            originalPath == "R.txt" -> rewriteRTxt(bytes, result)
                            newPath.endsWith(".xml") -> rewriteXmlReferences(bytes, result).toByteArray(Charsets.UTF_8)
                            else -> bytes
                        }
                        val outEntry = AarZipEntries.entry(newPath)
                        outEntry.method = if (entry.method == ZipEntry.STORED) ZipEntry.STORED else ZipEntry.DEFLATED
                        if (outEntry.method == ZipEntry.STORED) {
                            outEntry.size = newBytes.size.toLong()
                            outEntry.compressedSize = newBytes.size.toLong()
                            outEntry.crc = java.util.zip.CRC32().apply { update(newBytes) }.value
                        }
                        zipOut.putNextEntry(outEntry)
                        zipOut.write(newBytes)
                        zipOut.closeEntry()
                    }
                }
            }
            temp.copyTo(aar, overwrite = true)
        } finally {
            temp.delete()
        }
    }

    /**
     * 删除编译期 renameXmlFiles 产生的「原名副本」：AAR 里同时存在原名文件和 overlay 改名文件，
     * 这里按 mapping 剔除原名 res 条目、R.txt 行，并把 XML 引用改成改名后的名字。
     */
    fun dropRenamedOriginals(aar: File, originalToObfuscated: Map<String, String>): Int {
        if (originalToObfuscated.isEmpty()) return 0
        var dropped = 0
        val temp = File.createTempFile("molt-aar-drop-renamed", ".aar", aar.parentFile)
        try {
            ZipFile(aar).use { zipIn ->
                ZipOutputStream(temp.outputStream().buffered()).use { zipOut ->
                    zipIn.entries().asSequence().forEach { entry ->
                        val path = normalizePath(entry.name)
                        val bytes = zipIn.getInputStream(entry).use { it.readBytes() }
                        if (!entry.isDirectory && isRenamedOriginal(path, originalToObfuscated)) {
                            dropped++
                            return@forEach
                        }
                        val outBytes = when {
                            entry.isDirectory -> bytes
                            path == "R.txt" -> dropRTxtLines(bytes, originalToObfuscated)
                            path.endsWith(".xml") -> replaceXmlRefs(bytes, originalToObfuscated)
                            else -> bytes
                        }
                        val outEntry = AarZipEntries.entry(entry.name)
                        outEntry.method = if (entry.method == ZipEntry.STORED) ZipEntry.STORED else ZipEntry.DEFLATED
                        if (outEntry.method == ZipEntry.STORED) {
                            outEntry.size = outBytes.size.toLong()
                            outEntry.compressedSize = outBytes.size.toLong()
                            outEntry.crc = java.util.zip.CRC32().apply { update(outBytes) }.value
                        }
                        zipOut.putNextEntry(outEntry)
                        if (!entry.isDirectory) zipOut.write(outBytes)
                        zipOut.closeEntry()
                    }
                }
            }
            if (dropped > 0) temp.copyTo(aar, overwrite = true)
        } finally {
            temp.delete()
        }
        return dropped
    }

    private fun isRenamedOriginal(path: String, keys: Map<String, String>): Boolean {
        if (!path.startsWith("res/")) return false
        val segments = path.split('/')
        if (segments.size < 3) return false
        val type = segments[1].substringBefore('-')
        val name = segments.last().substringBeforeLast('.')
        return keys.containsKey("$type/$name")
    }

    private fun dropRTxtLines(bytes: ByteArray, keys: Map<String, String>): ByteArray =
        bytes.toString(Charsets.UTF_8).lineSequence()
            .filterNot { line -> R_TXT_LINE.find(line)?.let { "${it.groupValues[1]}/${it.groupValues[2]}" in keys } == true }
            .joinToString("\n").toByteArray(Charsets.UTF_8)

    private fun replaceXmlRefs(bytes: ByteArray, keys: Map<String, String>): ByteArray {
        var text = bytes.toString(Charsets.UTF_8)
        keys.forEach { (key, newName) ->
            val type = key.substringBefore('/')
            val originalName = key.substringAfter('/')
            val pattern = Pattern.compile(
                "([@?]\\+?${Pattern.quote(type)}/${Pattern.quote(originalName)})(?![A-Za-z0-9_$])",
            )
            text = pattern.matcher(text).replaceAll { match ->
                (if (match.group(1).startsWith("?")) "?" else "@") + type + "/" + newName
            }
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    private fun renamedPath(path: String, byKey: Map<String, Entry>): String {
        val segments = path.split('/')
        if (segments.size < 3 || segments[0] != "res") return path
        val rawType = segments[1].substringBefore('-')
        if (rawType.startsWith("values") || rawType !in FILE_RESOURCE_TYPES) return path
        val name = segments.last().substringBeforeLast('.')
        val entry = byKey["$rawType/$name"] ?: return path
        return segments.dropLast(1).plus(segments.last().replace(name, entry.obfuscatedName)).joinToString("/")
    }

    private fun rewriteRTxt(bytes: ByteArray, result: Result): ByteArray {
        val byKey = result.entries.associateBy { it.key }
        return bytes.toString(Charsets.UTF_8).lineSequence().map { line ->
            // styleable 条目有两类：int[] styleable Foo {...} 与 int styleable Foo_bar 0
            val match = R_TXT_LINE.find(line) ?: return@map line
            val type = match.groupValues[1]
            val name = match.groupValues[2]
            val newName = when {
                type == "styleable" -> result.styleableFields["styleable/$name"]
                    ?: byKey["styleable/$name"]?.obfuscatedName
                else -> byKey["$type/$name"]?.obfuscatedName
            } ?: return@map line
            line.replace(Regex("""(\b${Pattern.quote(name)}\b)"""), newName)
        }.joinToString("\n").toByteArray(Charsets.UTF_8)
    }

    private fun rewriteXmlReferences(bytes: ByteArray, result: Result): String {
        var text = bytes.toString(Charsets.UTF_8)
        result.entries.forEach { entry ->
            val pattern = Pattern.compile(
                "([@?]\\+?${Pattern.quote(entry.type)}/${Pattern.quote(entry.originalName)})(?![A-Za-z0-9_$])",
            )
            text = pattern.matcher(text).replaceAll { match ->
                val found = match.group(1)
                (if (found.startsWith("?")) "?" else "@") + entry.type + "/" + entry.obfuscatedName
            }
            val nameAttr = Pattern.compile(
                "(?<![\\w:])name=\"${Pattern.quote(entry.originalName)}\"",
            )
            text = nameAttr.matcher(text).replaceAll("name=\"${entry.obfuscatedName}\"")
            val parentAttr = Pattern.compile(
                "parent=\"${Pattern.quote(entry.originalName)}\"",
            )
            text = parentAttr.matcher(text).replaceAll("parent=\"${entry.obfuscatedName}\"")
            // layout 中的自定义属性用法：app:fullscreenBackgroundColor="..."。
            // 只处理 attr 类型，且要求紧跟冒号前缀与等号，避免误改普通文本。
            if (entry.type == "attr") {
                val attrUsage = Pattern.compile(
                    "(?<=:)${Pattern.quote(entry.originalName)}(?=\\s*=)",
                )
                text = attrUsage.matcher(text).replaceAll(entry.obfuscatedName)
            }
        }
        return text
    }
}
