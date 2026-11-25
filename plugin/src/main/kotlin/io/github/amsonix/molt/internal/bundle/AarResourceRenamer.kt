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
    ) {
        fun mappingText(): String = buildString {
            appendLine("# molt aar resource name mapping")
            entries.sortedBy { it.key }.forEach { appendLine("${it.key} -> ${it.obfuscatedName}") }
        }
    }

    private val FILE_RESOURCE_TYPES = setOf(
        "anim", "animator", "color", "drawable", "font", "interpolator", "layout",
        "menu", "mipmap", "navigation", "raw", "transition", "xml",
    )
    private val VALUE_TAG_TO_TYPE = mapOf(
        "array" to "array", "bool" to "bool", "color" to "color", "dimen" to "dimen",
        "fraction" to "fraction", "id" to "id", "integer" to "integer", "item" to "item",
        "plurals" to "plurals", "string" to "string", "string-array" to "array",
        "integer-array" to "array", "style" to "style", "declare-styleable" to "styleable",
        "attr" to "attr",
    )
    private val VALUE_DECLARATION = Regex(
        """<(string|color|dimen|bool|integer|plurals|style|array|attr|id|item|fraction|""" +
            """string-array|integer-array|declare-styleable)\b[^>]*\bname="([^"]+)\"""",
    )
    private val R_TXT_LINE = Regex("""^public\s+([a-z-]+)\s+(\S+)\s+(\S+)""")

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
                if (rawType.startsWith("values")) {
                    if (path.endsWith(".xml")) {
                        val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                        VALUE_DECLARATION.findAll(text).forEach { match ->
                            val type = VALUE_TAG_TO_TYPE[match.groupValues[1]] ?: return@forEach
                            val name = match.groupValues[2]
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
        return Result(
            entries = entries,
            fieldMapping = entries.associate { it.key to it.obfuscatedName },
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
                            originalPath == "R.txt" -> rewriteRTxt(bytes, byKey)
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

    private fun renamedPath(path: String, byKey: Map<String, Entry>): String {
        val segments = path.split('/')
        if (segments.size < 3 || segments[0] != "res") return path
        val rawType = segments[1].substringBefore('-')
        if (rawType.startsWith("values") || rawType !in FILE_RESOURCE_TYPES) return path
        val name = segments.last().substringBeforeLast('.')
        val entry = byKey["$rawType/$name"] ?: return path
        return segments.dropLast(1).plus(segments.last().replace(name, entry.obfuscatedName)).joinToString("/")
    }

    private fun rewriteRTxt(bytes: ByteArray, byKey: Map<String, Entry>): ByteArray =
        bytes.toString(Charsets.UTF_8).lineSequence().map { line ->
            val match = R_TXT_LINE.find(line) ?: return@map line
            val type = match.groupValues[1]
            val name = match.groupValues[2]
            val entry = byKey["$type/$name"] ?: return@map line
            line.replace(Regex("""(\b${Pattern.quote(name)}\b)"""), entry.obfuscatedName)
        }.joinToString("\n").toByteArray(Charsets.UTF_8)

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
        }
        return text
    }
}
