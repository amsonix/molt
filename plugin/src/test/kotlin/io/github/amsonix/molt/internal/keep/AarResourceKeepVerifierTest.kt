package io.github.amsonix.molt.internal.keep

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AarResourceKeepVerifierTest {

    @Test
    fun readsQualifiersFromRTxtResEntriesAndValuesDeclarations() {
        val aar = aarWithResources()
        val qualifiers = AarResourceKeepVerifier.readQualifiers(aar)
        assertTrue(qualifiers.contains("string/app_name"))
        assertTrue(qualifiers.contains("layout/main"))
        assertTrue(qualifiers.contains("drawable/ic_logo"))
        assertFalse(qualifiers.contains("string/not_there"))

        val pass = AarResourceKeepVerifier.verify(aar, listOf("string/app_name", "layout/main"))
        assertTrue(pass.success)
        assertTrue(pass.missing.isEmpty())

        val fail = AarResourceKeepVerifier.verify(aar, listOf("string/app_name", "string/not_there"))
        assertFalse(fail.success)
        assertTrue(fail.missing.contains("string/not_there"))
    }
}

private fun aarWithResources(): File {
    val dir = Files.createTempDirectory("molt-aar-keep-verify").toFile()
    val file = File(dir, "in.aar")
    ZipOutputStream(file.outputStream().buffered()).use { zip ->
        zip.add("R.txt", "public string app_name 0x7f0d0000\npublic layout main 0x7f030000\n")
        zip.add("res/layout/main.xml", "<FrameLayout />")
        zip.add("res/drawable-hdpi/ic_logo.png", byteArrayOf(1, 2, 3))
        zip.add("res/values/values.xml", """<resources><string name="app_name">App</string></resources>""")
    }
    return file
}

private fun ZipOutputStream.add(path: String, content: String) {
    putNextEntry(ZipEntry(path))
    write(content.toByteArray(Charsets.UTF_8))
    closeEntry()
}

private fun ZipOutputStream.add(path: String, bytes: ByteArray) {
    putNextEntry(ZipEntry(path))
    write(bytes)
    closeEntry()
}
