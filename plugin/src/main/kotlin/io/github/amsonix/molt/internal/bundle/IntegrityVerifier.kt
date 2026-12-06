package io.github.amsonix.molt.internal.bundle

import java.io.File

/**
 * 构建期完整性校验（APK）：
 * - 用 SDK apksigner 验证签名（v1/v2/v3）是否有效
 * - 提取签名证书 SHA-256，可选与配置的期望值比对（防错签/被替换签名）
 * - 写 integrity-report.txt
 *
 * 这是**构建期**校验，不注入运行时反篡改代码；运行期埋点需要额外的 provider 与证书摘要注入，
 * 不在本实现范围内（文档明确说明）。
 */
internal object IntegrityVerifier {

    data class Result(
        val verified: Boolean,
        val certificateSha256: String?,
        val schemes: String,
        val detail: String,
    ) {
        fun report(): String = buildString {
            appendLine("verified=$verified")
            appendLine("certificateSha256=${certificateSha256 ?: "unknown"}")
            appendLine("schemes=$schemes")
            detail.lineSequence().forEach { if (it.isNotBlank()) appendLine(it) }
        }
    }

    fun verify(apk: File, expectedCertificateSha256: String? = null): Result {
        require(apk.isFile) { "APK not found: ${apk.path}" }
        val apksigner = AndroidBuildToolLocator.require("apksigner")
        val process = ProcessBuilder(
            apksigner.absolutePath,
            "verify",
            "--verbose",
            "--print-certs",
            apk.absolutePath,
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exit = process.waitFor()
        val cert = Regex("""certificate SHA-256 digest:\s*([0-9a-fA-F]+)""")
            .find(output)?.groupValues?.get(1)?.lowercase()
        val schemes = Regex("""Verified using (v[0-9.]+) scheme[^:]*:\s*(true|false)""")
            .findAll(output)
            .joinToString(",") { "${it.groupValues[1]}=${it.groupValues[2]}" }
        val expected = expectedCertificateSha256?.replace(":", "")?.lowercase()?.takeIf { it.isNotBlank() }
        val mismatch = expected != null && cert != null && cert != expected
        val detail = buildString {
            appendLine(output.trim())
            if (expected != null) appendLine("expectedCertificateSha256=$expected")
            if (mismatch) appendLine("CERTIFICATE MISMATCH")
        }
        require(exit == 0) { "apksigner verify failed (exit=$exit)\n$detail" }
        require(!mismatch) { "APK signing certificate does not match expected SHA-256\n$detail" }
        require(cert != null) { "apksigner verify did not report a certificate SHA-256\n$detail" }
        return Result(true, cert, schemes, detail)
    }
}
