package io.github.amsonix.molt.internal.bundle

import io.github.amsonix.molt.warnIfStringEncryptionLeaks
import org.gradle.api.logging.Logging
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipOutputStream

/** leak gate 的三态、报告与证据文件（不涉及真实扫描：空清单分支不需要解析 dex）。 */
class StringLeakGateTest {

    private val logger = Logging.getLogger(StringLeakGateTest::class.java)
    private val emptyManifest = StringEncryptionLeakCheck.Manifest()

    @Test
    fun gateOffSkipsEvenWithEmptyManifest() {
        warnIfStringEncryptionLeaks(
            apk = emptyZip("off"),
            manifest = emptyManifest,
            logger = logger,
            stringEncryptEnabled = true,
            gate = "off",
        )
    }

    @Test
    fun gateWarnWritesPassWithWarningsReport() {
        val dir = tempDir("warn")
        val manifestFile = File(dir, "plaintext-digests.txt").apply { writeText("") }
        warnIfStringEncryptionLeaks(
            apk = emptyZip("warn"),
            manifest = emptyManifest,
            logger = logger,
            stringEncryptEnabled = true,
            gate = "warn",
            manifestFile = manifestFile,
        )
        val report = File(dir, "string-gate-report.txt").readText()
        assertTrue(report, report.contains("status=PASS_WITH_WARNINGS"))
        assertTrue(report, report.contains("gate=warn"))
        assertTrue(report, report.contains("evidence=") && !report.contains("evidence=unknown"))
    }

    @Test
    fun gateFailWritesFailReportBeforeThrowing() {
        val dir = tempDir("fail")
        val manifestFile = File(dir, "plaintext-digests.txt").apply { writeText("") }
        val error = try {
            warnIfStringEncryptionLeaks(
                apk = emptyZip("fail"),
                manifest = emptyManifest,
                logger = logger,
                stringEncryptEnabled = true,
                gate = "fail",
                manifestFile = manifestFile,
            )
            null
        } catch (e: org.gradle.api.GradleException) {
            e
        }
        assertNotNull("gate=fail 应在空清单时失败", error)
        val report = File(dir, "string-gate-report.txt").readText()
        assertTrue(report, report.contains("status=FAIL"))
        assertTrue(report, report.contains("gate=fail"))
    }

    @Test
    fun unknownGateFallsBackToWarn() {
        warnIfStringEncryptionLeaks(
            apk = emptyZip("unknown"),
            manifest = emptyManifest,
            logger = logger,
            stringEncryptEnabled = true,
            gate = "whatever",
        )
    }

    private fun tempDir(tag: String): File =
        Files.createTempDirectory("molt-string-gate-$tag").toFile()

    private fun emptyZip(tag: String): File {
        val f = File(tempDir(tag), "out.zip")
        ZipOutputStream(f.outputStream().buffered()).use { }
        return f
    }
}
