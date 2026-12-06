package io.github.amsonix.molt.internal.bundle

import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * `.so` 明文扫描（可选能力，默认开启、只告警）。
 *
 * 不做 so 加密（Play 政策与兼容性风险，见 PLAN §4），只回答一个问题：
 * **原生库里有没有把 URL / key / token 这类东西以明文带进 APK**。
 * 扫描结果是构建期报告，不改变产物。
 */
internal object NativeLibScanner {

    data class Finding(val lib: String, val kind: String, val sample: String)

    data class Result(val libs: Int, val findings: List<Finding>) {
        fun report(): String = buildString {
            appendLine("libs=${libs} findings=${findings.size}")
            findings.forEach { appendLine("${it.lib}\t${it.kind}\t${it.sample}") }
        }
    }

    /** 默认特征：外链、常见密钥名、Bearer token。 */
    val DEFAULT_PATTERNS: List<Pair<String, Regex>> = listOf(
        "url" to Regex("""https?://[^\s"'<>]{4,}"""),
        "api_key" to Regex("""(?i)api[_-]?key"""),
        "secret" to Regex("""(?i)secret"""),
        "bearer" to Regex("""(?i)bearer\s+[A-Za-z0-9._-]{10,}"""),
    )

    fun scan(zipFile: File, prefixes: List<String>, patterns: List<Pair<String, Regex>> = DEFAULT_PATTERNS): Result {
        if (!zipFile.isFile) return Result(0, emptyList())
        var libs = 0
        val findings = mutableListOf<Finding>()
        ZipFile(zipFile).use { zip ->
            zip.entries().asSequence()
                .filter { entry -> entry.name.endsWith(".so") && prefixes.any { entry.name.startsWith(it) } }
                .forEach { entry ->
                    libs++
                    val text = zip.getInputStream(entry).use { printable(it) }
                    patterns.forEach { (kind, regex) ->
                        regex.find(text)?.let { match ->
                            findings += Finding(entry.name, kind, match.value.take(120))
                        }
                    }
                }
        }
        return Result(libs, findings)
    }

    /** 只保留可打印 ASCII；其余字节当分隔符，避免正则跨二进制段误配。 */
    private fun printable(input: InputStream): String {
        val bytes = input.readBytes()
        val out = StringBuilder(bytes.size / 2)
        var run = 0
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            if (value in 0x20..0x7E) {
                out.append(value.toChar())
                run++
            } else {
                if (run >= 4) out.append('\n') else if (out.isNotEmpty()) out.setLength(out.length - run)
                run = 0
            }
        }
        return out.toString()
    }
}
