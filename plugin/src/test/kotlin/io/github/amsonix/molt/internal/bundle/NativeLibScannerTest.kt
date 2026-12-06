package io.github.amsonix.molt.internal.bundle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NativeLibScannerTest {

    private fun zipWithLib(payload: String): java.io.File {
        val file = Files.createTempFile("native-scan-", ".apk").toFile()
        file.deleteOnExit()
        ZipOutputStream(file.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("lib/arm64-v8a/libprobe.so"))
            out.write(payload.toByteArray())
            out.closeEntry()
        }
        return file
    }

    @Test
    fun findsPlaintextUrlAndKeyNames() {
        val result = NativeLibScanner.scan(
            zipWithLib("ELF\u0000https://api.example.com/v1\u0000api_key=abc\u0000"),
            listOf("lib/"),
        )

        assertEquals(1, result.libs)
        assertTrue(result.findings.any { it.kind == "url" })
        assertTrue(result.findings.any { it.kind == "api_key" })
        assertTrue(result.report().contains("libprobe.so"))
    }

    @Test
    fun cleanLibHasNoFindings() {
        val result = NativeLibScanner.scan(zipWithLib("ELF\u0000just some symbols\u0000"), listOf("lib/"))
        assertEquals(1, result.libs)
        assertEquals(0, result.findings.size)
    }
}
