package io.github.amsonix.molt.internal.aar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AarComponentRenameTest {

    @Test
    fun neverRenamesClassesInsidePublicApiPackages() {
        val aar = fixture()
        val plan = AarComponentRename.plan(
            aar = aar,
            seed = 7,
            protectedPrefixes = listOf("com.acme.sdk"),
            renameComponents = true,
            renameViews = true,
        )
        assertNotNull("public 包外仍有组件，应该产生计划", plan)
        val renamed = plan!!.merged()!!.entries().map { it.original }.toSet()
        assertTrue("内部组件应被改名", renamed.contains("com.acme.internal.InternalActivity"))
        assertTrue("公开 API 组件不能改名", !renamed.contains("com.acme.sdk.PublicActivity"))
        assertTrue("公开 API 的 View 不能改名", !renamed.contains("com.acme.sdk.widget.CustomView"))
    }

    @Test
    fun renamesEverythingWhenNothingIsProtected() {
        val plan = AarComponentRename.plan(
            aar = fixture(),
            seed = 7,
            protectedPrefixes = emptyList(),
            renameComponents = true,
            renameViews = true,
        )!!
        val renamed = plan.merged()!!.entries().map { it.original }.toSet()
        assertEquals(
            setOf(
                "com.acme.sdk.PublicActivity",
                "com.acme.internal.InternalActivity",
                "com.acme.sdk.widget.CustomView",
            ),
            renamed,
        )
    }

    @Test
    fun returnsNullWhenDisabled() {
        assertNull(
            AarComponentRename.plan(fixture(), 7, emptyList(), renameComponents = false, renameViews = false),
        )
    }

    private fun fixture(): File {
        val dir = Files.createTempDirectory("molt-aar-component").toFile()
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
                    <application>
                        <activity android:name="com.acme.sdk.PublicActivity"/>
                        <activity android:name="com.acme.internal.InternalActivity"/>
                    </application>
                </manifest>
                """.trimIndent(),
            )
            put(
                "res/layout/screen.xml",
                """<com.acme.sdk.widget.CustomView xmlns:android="http://schemas.android.com/apk/res/android" />""",
            )
        }
        return aar
    }
}
