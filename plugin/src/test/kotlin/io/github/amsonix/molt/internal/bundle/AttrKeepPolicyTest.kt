package io.github.amsonix.molt.internal.bundle

import io.github.amsonix.molt.internal.keep.KeepFilter
import io.github.amsonix.molt.internal.keep.KeepXmlParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `attr` 默认不改名（`obfuscateAttrNames=false`）背后的两条规则：
 * 1. APK/AAB/AAR 共用 `attr` 通配 keep（规则名 `*`）；
 * 2. AAB/AAR 的 whitelist 规则会把它翻成 `*.R.attr.*` 模式。
 *
 * `style` / `styleable` 按 id 访问，不在此列。
 */
class AttrKeepPolicyTest {

    private val attrWildcard = KeepXmlParser.KeepResource("attr", "*")

    @Test
    fun wildcardRuleKeepsEveryAttrButLeavesOtherTypesAlone() {
        assertFalse(KeepFilter.shouldObfuscate("attr", "moltProbeColor", listOf(attrWildcard)))
        assertFalse(KeepFilter.shouldObfuscate("attr", "fullscreenBackgroundColor", listOf(attrWildcard)))
        assertTrue(KeepFilter.shouldObfuscate("style", "MoltProbeTheme", listOf(attrWildcard)))
        assertTrue(KeepFilter.shouldObfuscate("styleable", "MoltProbeView", listOf(attrWildcard)))
    }

    @Test
    fun whitelistConvertsWildcardToNamespacePattern() {
        val rules = KeepWhitelistConverter.fromKeepResources(listOf(attrWildcard))

        assertTrue(rules.contains("*.R.attr.*"))
        assertTrue(rules.contains("res/raw/*"))
    }
}
