package io.github.amsonix.molt.internal.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class R8ConfigAnalyzerTest {

    private fun analyze(text: String) = R8ConfigAnalyzer.analyze(text)

    @Test
    fun flagsGlobalDisablesAsHigh() {
        val report = analyze(
            """
            -dontobfuscate
            -dontoptimize
            -dontshrink
            """.trimIndent(),
        )

        assertEquals(3, report.ruleCount)
        assertEquals(3, report.high.size)
        assertEquals(
            setOf("-dontobfuscate", "-dontoptimize", "-dontshrink"),
            report.high.map { it.directive }.toSet(),
        )
    }

    @Test
    fun flagsKeepEverythingAsHigh() {
        val report = analyze("-keep class * { *; }")

        assertEquals(1, report.high.size)
        assertEquals("匹配任意类，且保留全部成员", report.high.single().reason)
    }

    @Test
    fun flagsPackageWideKeepWithMembersAsHigh() {
        val report = analyze("-keep class com.example.** { *; }")

        assertEquals(1, report.high.size)
    }

    @Test
    fun flagsPackageWildcardWithoutMembersAsMedium() {
        val report = analyze("-keepnames class com.example.**")

        assertEquals(0, report.high.size)
        assertEquals(1, report.findings.size)
        assertEquals(R8ConfigAnalyzer.Severity.MEDIUM, report.findings.single().severity)
    }

    @Test
    fun concreteKeepRuleIsNotReported() {
        val report = analyze(
            """
            -keep class com.example.Foo {
                void bar();
            }
            -keepclassmembers class com.example.Foo {
                <init>(...);
            }
            """.trimIndent(),
        )

        assertEquals(2, report.ruleCount)
        assertTrue(report.findings.isEmpty())
    }

    @Test
    fun keepAttributesWildcardIsMedium() {
        val report = analyze(
            """
            -keepattributes *
            -keepattributes SourceFile,LineNumberTable
            """.trimIndent(),
        )

        assertEquals(1, report.findings.size)
        assertEquals(R8ConfigAnalyzer.Severity.MEDIUM, report.findings.single().severity)
    }

    @Test
    fun multilineRuleIsCountedOnce() {
        val report = analyze(
            """
            -keepattributes AnnotationDefault,
                            EnclosingMethod,
                            InnerClasses
            -keep class * {
                public *;
            }
            """.trimIndent(),
        )

        assertEquals(2, report.ruleCount)
        assertEquals(1, report.high.size)
    }

    @Test
    fun attributesSourceSectionToRules() {
        val report = analyze(
            """
            # The proguard configuration file for the following section is Android Gradle plugin 9.3.1 (extracted file: /tmp/global/proguard-android-optimize.txt-9.3.1)
            -keep class * { *; }
            # The proguard configuration file for the following section is library X (extracted file: /tmp/libs/x/proguard.txt)
            -keep class com.x.** { *; }
            """.trimIndent(),
        )

        assertEquals(2, report.findings.size)
        assertEquals("proguard-android-optimize.txt-9.3.1", report.findings[0].source)
        assertEquals("proguard.txt", report.findings[1].source)
    }

    @Test
    fun summaryReportsCountsAndExamples() {
        val report = analyze(
            """
            -dontobfuscate
            -keep class * { *; }
            """.trimIndent(),
        )

        val summary = report.summary()
        assertTrue(summary, summary.contains("共 2 条规则"))
        assertTrue(summary, summary.contains("过宽 2 条"))
        assertTrue(summary, summary.contains("高危 2"))
    }

    @Test
    fun attributesBarePathSectionToFileName() {
        // AGP 8.x writes the path directly after the marker instead of "extracted file:".
        val report = analyze(
            """
            # The proguard configuration file for the following section is /sdk/default_proguard_files/global/proguard-android-optimize.txt-8.0.2
            -keep class * { *; }
            """.trimIndent(),
        )

        assertEquals("proguard-android-optimize.txt-8.0.2", report.findings.single().source)
    }
}
