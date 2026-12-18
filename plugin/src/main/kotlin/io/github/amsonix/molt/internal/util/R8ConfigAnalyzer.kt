package io.github.amsonix.molt.internal.util

/**
 * Heuristic breadth analysis of a merged R8/ProGuard configuration.
 *
 * This mirrors the intent of R8's Configuration Analyzer: point out keep rules that are so
 * broad that shrinking and renaming cannot remove or rename anything they match. It does not
 * parse the analyzer's protobuf report; it reads the configuration text that R8 itself
 * consumes (`-printconfiguration` output), so it is independent of AGP internal formats.
 *
 * The analysis is advisory only: callers decide whether a finding fails the build.
 */
internal object R8ConfigAnalyzer {

    enum class Severity { HIGH, MEDIUM }

    data class Finding(
        val line: Int,
        val directive: String,
        val rule: String,
        val severity: Severity,
        val reason: String,
        /** Configuration section this rule came from, when the merged text records it. */
        val source: String?,
    )

    data class Report(val ruleCount: Int, val findings: List<Finding>) {
        val high: List<Finding> get() = findings.filter { it.severity == Severity.HIGH }

        /** One-line summary plus the most severe examples, for a build log. */
        fun summary(limit: Int = 8): String = buildString {
            append("R8 keep 规则分析：共 ").append(ruleCount).append(" 条规则，过宽 ")
            append(findings.size).append(" 条（高危 ").append(high.size).append("）")
            val examples = findings.sortedWith(
                compareBy({ it.severity.ordinal }, { -it.rule.length }),
            ).take(limit)
            for (finding in examples) {
                append("\n  ").append(finding.severity).append(" line ").append(finding.line)
                append(" ").append(finding.directive).append(": ").append(finding.reason)
                finding.source?.let { append(" [").append(it).append("]") }
            }
        }
    }

    private class RawRule(val line: Int, val text: String, val source: String?)

    private val KEEP_DIRECTIVES = setOf(
        "-keep", "-keepnames", "-keepclassmembers", "-keepclassmembernames",
        "-keepclasseswithmembers", "-keepclasseswithmembernames",
    )

    private val GLOBAL_DIRECTIVES = mapOf(
        "-dontobfuscate" to "全局关闭混淆",
        "-dontshrink" to "全局关闭裁剪",
        "-dontoptimize" to "全局关闭优化",
    )

    private val CLASS_KEYWORDS = setOf("class", "interface", "enum")

    private const val SOURCE_MARKER = "# The proguard configuration file for the following section is"

    fun analyze(configuration: String): Report {
        val rules = splitRules(configuration)
        val findings = ArrayList<Finding>()
        var ruleCount = 0
        for (rule in rules) {
            if (!rule.text.startsWith("-")) continue
            ruleCount++
            classify(rule)?.let(findings::add)
        }
        return Report(ruleCount, findings)
    }

    /** Groups rules by their continuation lines: braces and trailing commas keep a rule open. */
    private fun splitRules(configuration: String): List<RawRule> {
        val rules = ArrayList<RawRule>()
        var source: String? = null
        var pending: StringBuilder? = null
        var startLine = 0
        var ruleSource: String? = null
        var depth = 0
        configuration.lineSequence().forEachIndexed { index, raw ->
            val line = raw.trim()
            if (pending == null) {
                if (line.startsWith(SOURCE_MARKER)) source = sectionSource(line)
                if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                pending = StringBuilder()
                startLine = index + 1
                ruleSource = source
                depth = 0
            }
            val buffer = pending ?: return@forEachIndexed
            if (buffer.isNotEmpty()) buffer.append(' ')
            buffer.append(line)
            depth += line.count { it == '{' } - line.count { it == '}' }
            if (depth <= 0 && !line.endsWith(",")) {
                rules += RawRule(startLine, buffer.toString(), ruleSource)
                pending = null
            }
        }
        pending?.let { rules += RawRule(startLine, it.toString(), ruleSource) }
        return rules
    }

    private fun sectionSource(line: String): String {
        val extracted = Regex("""extracted file: ([^)]+)""").find(line)?.groupValues?.get(1)
        if (extracted != null) return extracted.substringAfterLast('/')
        // Older AGP versions put the bare path after the marker.
        return line.removePrefix(SOURCE_MARKER).trim().substringAfterLast('/').take(120)
    }

    private fun classify(rule: RawRule): Finding? {
        val text = rule.text
        val directive = text.substringBefore(' ').substringBefore(',')
        GLOBAL_DIRECTIVES[directive]?.let { reason ->
            return Finding(rule.line, directive, text.take(200), Severity.HIGH, reason, rule.source)
        }
        if (directive == "-keepattributes") {
            return if (Regex("""(^|[\s,])[*](\s*,|\s*$)""").containsMatchIn(text)) {
                Finding(rule.line, directive, text.take(200), Severity.MEDIUM, "保留全部属性", rule.source)
            } else {
                null
            }
        }
        if (directive !in KEEP_DIRECTIVES) return null
        val spec = classSpec(text) ?: return null
        val members = membersOf(text)
        val wildcard = when {
            spec == "*" || spec == "**" -> 3
            "**" in spec -> 2
            "*" in spec -> 1
            else -> 0
        }
        if (wildcard == 0) return null
        val memberWildcard = members != null && (
            "*;" in members || "<fields>" in members || "<methods>" in members ||
                members.trim().split(' ', ';').any { it == "*" }
            )
        val severity = if (wildcard >= 3 || (wildcard >= 2 && memberWildcard)) {
            Severity.HIGH
        } else {
            Severity.MEDIUM
        }
        val reason = buildString {
            append(if (wildcard >= 3) "匹配任意类" else "类通配 $spec")
            if (memberWildcard) append("，且保留全部成员")
        }
        return Finding(rule.line, directive, text.take(200), severity, reason, rule.source)
    }

    private fun classSpec(text: String): String? {
        val tokens = text.split(Regex("""\s+"""))
        val keyword = tokens.indexOfFirst { it in CLASS_KEYWORDS }
        return tokens.getOrNull(keyword + 1)?.takeIf { it != "{" && it.isNotEmpty() }
    }

    private fun membersOf(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        return if (start >= 0 && end > start) text.substring(start + 1, end) else null
    }
}
