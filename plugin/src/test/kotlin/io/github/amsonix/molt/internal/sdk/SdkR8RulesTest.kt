package io.github.amsonix.molt.internal.sdk

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SdkR8RulesTest {

    @Test
    fun keepsManifestComponentsXmlViewsAndPublicApi() {
        val dir = Files.createTempDirectory("molt-sdk-r8-rules").toFile()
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
                    <application android:name=".SdkApp">
                        <activity android:name=".MainActivity"/>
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

        val referenced = SdkR8Rules.collectReferencedClasses(aar)
        assertTrue("相对类名要按 package 展开", referenced.contains("com.acme.sdk.MainActivity"))
        assertTrue("application 类也要保留", referenced.contains("com.acme.sdk.SdkApp"))
        assertTrue("全类名组件直接保留", referenced.contains("com.acme.sdk.FogProvider"))
        assertTrue("res XML 里的自定义 View 也按名实例化", referenced.contains("com.acme.sdk.widget.CustomView"))

        val rules = SdkR8Rules.build(aar, "com.acme.sdk", listOf("com.acme.sdk.api"))
        assertTrue(rules.contains("-dontwarn"))
        assertTrue(rules.contains("-keep class com.acme.sdk.MainActivity"))
        assertTrue(rules.contains("-keep class com.acme.sdk.widget.CustomView"))
        assertTrue(rules.contains("-keep class com.acme.sdk.shell.fog.**"))
        assertTrue(rules.contains("-keep class com.acme.sdk.shell.fogassets.**"))
        assertTrue(rules.contains("-keep public class com.acme.sdk.api.**"))
    }
}
