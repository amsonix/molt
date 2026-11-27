package io.github.amsonix.molt.internal.aar

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AarR8RulesTest {

    @Test
    fun keepsManifestComponentsXmlViewsAndPublicApi() {
        val aar = fixture()

        val referenced = AarR8Rules.collectReferencedClasses(aar)
        assertTrue("相对类名要按 package 展开", referenced.contains("com.acme.sdk.MainActivity"))
        assertTrue("application 类也要保留", referenced.contains("com.acme.sdk.SdkApp"))
        assertTrue("全类名组件直接保留", referenced.contains("com.acme.sdk.FogProvider"))
        assertTrue("res XML 里的自定义 View 也按名实例化", referenced.contains("com.acme.sdk.widget.CustomView"))

        val rules = AarR8Rules.build(aar, "com.acme.sdk")
        assertTrue(rules.contains("-dontwarn"))
        assertTrue(rules.contains("-keep class com.acme.sdk.MainActivity"))
        assertTrue(rules.contains("-keep class com.acme.sdk.widget.CustomView"))
        assertTrue(rules.contains("-keep class com.acme.sdk.shell.fog.**"))
        assertTrue(rules.contains("-keep class com.acme.sdk.shell.fogassets.**"))
    }

    /**
     * Junk Code 没有任何引用者：不 keep 会被整包 R8 全部收缩掉。
     *
     * 实测（sample，keep 范围收窄）：有这条规则时 30 个 junk 类存活、总类 37；
     * 没有时 junk 类 0 个、总类 7。
     */
    @Test
    fun keepsJunkPackageWhenProvided() {
        val aar = fixture()
        val rules = AarR8Rules.build(
            aar = aar,
            namespace = "com.acme.sdk",
            junkPackagePrefix = "com.acme.sdk.shell.junk.",
        )
        assertTrue(
            "junk 包必须被 keep",
            rules.contains("-keep class com.acme.sdk.shell.junk.** { *; }"),
        )

        val withoutJunk = AarR8Rules.build(aar, "com.acme.sdk")
        assertFalse("junk 关闭时不应产生这条规则", withoutJunk.contains("shell.junk"))
    }

    @Test
    fun onlyRealComponentNamesBecomeKeepRules() {
        val rules = AarR8Rules.build(fixture(), "com.acme.sdk")
        // 真正的组件类要 keep
        assertTrue("组件要 keep", rules.contains("com.acme.sdk.MainActivity"))
        assertTrue("alias 要按 targetActivity keep", rules.contains("com.acme.sdk.RealActivity"))
        // 非类名不得进规则：permission / meta-data / intent action|category / alias 名
        listOf(
            "android.permission.INTERNET",
            "com.google.android.gms.version",
            "android.intent.action.MAIN",
            "android.intent.category.LAUNCHER",
            "com.acme.sdk.Alias",
        ).forEach { bogus ->
            assertFalse("$bogus 不是组件类，不该出现在 keep 规则里", rules.contains(bogus))
        }
    }

    @Test
    fun failsLoudlyWhenManifestCannotBeParsed() {
        // 静默返回空集比失败更糟：会产出"没有任何组件 keep"的 AAR——
        // 构建成功，但消费方按名找不到任何组件。
        val dir = Files.createTempDirectory("molt-aar-bad-manifest").toFile()
        val aar = File(dir, "bad.aar")
        ZipOutputStream(aar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write("<manifest package=\"com.acme.sdk\">".toByteArray())   // 未闭合
            zip.closeEntry()
        }
        val error = runCatching { AarR8Rules.build(aar, "com.acme.sdk") }.exceptionOrNull()
        assertTrue("manifest 解析失败必须抛出", error != null)
        assertTrue(
            "错误信息要说明原因：${error?.message}",
            error?.message.orEmpty().contains("AndroidManifest.xml"),
        )
    }

    private fun fixture(): File {
        val dir = Files.createTempDirectory("molt-aar-r8-rules").toFile()
        val aar = File(dir, "pkg.aar")
        ZipOutputStream(aar.outputStream()).use { zip ->
            fun put(path: String, text: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            put(
                "AndroidManifest.xml",
                """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.acme.sdk">
                    <uses-permission android:name="android.permission.INTERNET"/>
                    <application android:name=".SdkApp">
                        <activity android:name=".MainActivity">
                            <intent-filter>
                                <action android:name="android.intent.action.MAIN"/>
                                <category android:name="android.intent.category.LAUNCHER"/>
                            </intent-filter>
                        </activity>
                        <activity-alias android:name=".Alias" android:targetActivity="com.acme.sdk.RealActivity"/>
                        <meta-data android:name="com.google.android.gms.version" android:value="1"/>
                        <provider android:name="com.acme.sdk.FogProvider" android:authorities="com.acme.p"/>
                    </application>
                </manifest>
                """.trimIndent(),
            )
            put(
                "res/layout/screen.xml",
                """<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"><com.acme.sdk.widget.CustomView /></FrameLayout>""",
            )
        }
        return aar
    }

    @Test
    fun allowObfuscationFlagsOnlyTheRequestedCategory() {
        val aar = fixture()
        val strict = AarR8Rules.build(aar, "com.acme.sdk")
        val relaxed = AarR8Rules.build(
            aar, "com.acme.sdk",
            allowObfuscateComponents = true, allowObfuscateViews = false,
        )
        assertTrue("默认必须严格 keep 组件", strict.contains("-keep class com.acme.sdk.MainActivity"))
        assertTrue(
            "允许 R8 改名组件时应放宽",
            relaxed.contains("-keep,allowobfuscation class com.acme.sdk.MainActivity"),
        )
        assertTrue(
            "未要求改名 View 时仍保持严格 keep",
            relaxed.contains("-keep class com.acme.sdk.widget.CustomView"),
        )
    }
}
