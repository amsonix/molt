package io.github.amsonix.molt.internal.keep

import io.github.amsonix.molt.internal.util.normalizePath
import java.io.File
import java.util.zip.ZipFile

/**
 * AAR 的 keep 验包：AAR 没有 resources.arsc，但 `R.txt` + `res/` 条目 + values 声明
 * 共同表达了宿主编译期看到的资源名集合，可直接比对这些名字是否被改名/移除。
 */
internal object AarResourceKeepVerifier {

    data class Result(
        val present: List<String>,
        val missing: List<String>,
    ) {
        val success: Boolean get() = missing.isEmpty()
    }

    private val VALUE_DECLARATION = Regex(
        """<(string|color|dimen|bool|integer|plurals|style|array|attr|id|item|fraction|""" +
            """string-array|integer-array|declare-styleable)\b[^>]*\bname="([^"]+)\"""",
    )
    private val VALUE_TAG_TO_TYPE = mapOf(
        "array" to "array", "bool" to "bool", "color" to "color", "dimen" to "dimen",
        "fraction" to "fraction", "id" to "id", "integer" to "integer", "item" to "item",
        "plurals" to "plurals", "string" to "string", "string-array" to "array",
        "integer-array" to "array", "style" to "style", "declare-styleable" to "styleable",
        "attr" to "attr",
    )
    private val R_TXT_LINE = Regex("""^public\s+([a-z-]+)\s+(\S+)""")

    /** 读取 AAR 中对外可见的资源限定名集合（type/name）。 */
    fun readQualifiers(aar: File): Set<String> {
        val result = linkedSetOf<String>()
        ZipFile(aar).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                if (entry.isDirectory) return@forEach
                val path = normalizePath(entry.name)
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                when {
                    path == "R.txt" -> {
                        bytes.toString(Charsets.UTF_8).lineSequence().forEach { line ->
                            val match = R_TXT_LINE.find(line) ?: return@forEach
                            result += "${match.groupValues[1]}/${match.groupValues[2]}"
                        }
                    }
                    path.startsWith("res/") -> {
                        val segments = path.split('/')
                        if (segments.size >= 3) {
                            val type = segments[1].substringBefore('-')
                            val name = segments.last().substringBeforeLast('.')
                            if (type.isNotBlank() && name.isNotBlank()) result += "$type/$name"
                        }
                        if (segments.getOrNull(1)?.startsWith("values") == true && path.endsWith(".xml")) {
                            VALUE_DECLARATION.findAll(bytes.toString(Charsets.UTF_8)).forEach { match ->
                                val type = VALUE_TAG_TO_TYPE[match.groupValues[1]] ?: return@forEach
                                result += "$type/${match.groupValues[2]}"
                            }
                        }
                    }
                }
            }
        }
        return result
    }

    fun verify(aar: File, required: Collection<String>): Result {
        val actual = readQualifiers(aar)
        val missing = required.filterNot { it in actual }
        return Result(required.filter { it in actual }, missing)
    }
}
