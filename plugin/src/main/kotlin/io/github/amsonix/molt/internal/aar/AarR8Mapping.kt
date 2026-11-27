package io.github.amsonix.molt.internal.aar

import java.io.File

/**
 * `r8-mapping.txt` 的类名映射解析。
 *
 * 只关心类行：`com.example.Foo -> a.b:`；成员行以缩进开头、行内注释以 `#` 开头，全部跳过。
 * 返回的 map 里 identity 条目也会保留（`X -> X:`），调用方自己判断是否真的被改名。
 */
internal object AarR8Mapping {

    fun parse(file: File): Map<String, String> {
        if (!file.isFile) return emptyMap()
        val mapping = linkedMapOf<String, String>()
        file.forEachLine(Charsets.UTF_8) { raw ->
            if (raw.isEmpty() || raw[0] == '#' || raw[0] == ' ' || raw[0] == '\t') return@forEachLine
            val arrow = raw.indexOf(" -> ")
            if (arrow <= 0 || !raw.endsWith(":")) return@forEachLine
            val from = raw.substring(0, arrow).trim()
            val to = raw.substring(arrow + 4, raw.length - 1).trim()
            if (from.isNotEmpty() && to.isNotEmpty()) mapping[from] = to
        }
        return mapping
    }
}
