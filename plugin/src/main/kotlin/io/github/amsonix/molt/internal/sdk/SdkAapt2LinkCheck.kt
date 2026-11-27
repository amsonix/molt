package io.github.amsonix.molt.internal.sdk

import org.gradle.process.ExecOperations
import java.io.File

/**
 * 用 **aapt2 link** 当"引用分析器"，而不是当打包器。
 *
 * 相比自研的正则扫描，它有三个好处：
 * 1. 解析的是真正的资源语法，注释里的 `@color/x` 不会被误报；
 * 2. 失败信息来自 aapt2 本身（`resource color/x not found`），比正则更准；
 * 3. `--proguard` 会生成"被资源按名引用的类"的 keep 规则，可以直接喂给 R8。
 *
 * 注意：这里**不产出**任何会进入 AAR 的东西——arsc 与 R 类由消费方 link 时生成，
 * 我们只取它的诊断输出与 keep 规则。
 */
internal object SdkAapt2LinkCheck {

    data class Result(
        /** aapt2 是否真的跑起来了（找不到或跑不动时为 false）。 */
        val executed: Boolean,
        /** aapt2 报出的错误行；空表示链接通过。 */
        val errors: List<String>,
        /** `--proguard` 生成的 keep 规则；未执行时为空串。 */
        val keepRules: String,
        val report: String,
    )

    private const val MIN_SDK = "21"
    private const val TARGET_SDK = "34"

    fun analyze(
        stageDir: File,
        namespace: String,
        androidJar: File?,
        aapt2: File?,
        workDir: File,
        exec: ExecOperations,
    ): Result {
        if (aapt2 == null || !aapt2.isFile) {
            return Result(false, emptyList(), "", "# molt aapt2 link check\nskipped: aapt2 不可用\n")
        }
        if (androidJar == null || !androidJar.isFile) {
            return Result(false, emptyList(), "", "# molt aapt2 link check\nskipped: 找不到 android.jar\n")
        }
        val resDir = File(stageDir, "res")
        if (!resDir.isDirectory) {
            return Result(false, emptyList(), "", "# molt aapt2 link check\nskipped: 包里没有 res/\n")
        }

        val dir = File(workDir, "link").apply { deleteRecursively(); mkdirs() }
        val flat = File(dir, "compiled.zip")
        val manifest = File(dir, "AndroidManifest.xml")
        val proguard = File(dir, "aapt-rules.pro")
        val symbols = File(dir, "symbols.txt")
        val outApk = File(dir, "linked.apk")
        manifest.writeText(
            """<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$namespace" />
""",
            Charsets.UTF_8,
        )

        val probe = run(exec, aapt2, dir, listOf("version"))
        if (probe.exitCode != 0) {
            return Result(
                false, emptyList(), "",
                "# molt aapt2 link check\nskipped: aapt2 无法执行（exit=${probe.exitCode}）\n${probe.output}\n",
            )
        }

        val compile = run(exec, aapt2, dir, listOf("compile", "--dir", resDir.absolutePath, "-o", flat.absolutePath))
        val compileErrors = parseErrors(compile.output)
        if (compile.exitCode != 0) {
            return Result(
                true, compileErrors.ifEmpty { listOf("aapt2 compile 失败（exit=${compile.exitCode}）") }, "",
                render(compileErrors, compile.output, stage = "compile"),
            )
        }

        val link = run(
            exec, aapt2, dir,
            listOf(
                "link",
                "-o", outApk.absolutePath,
                "-I", androidJar.absolutePath,
                "--manifest", manifest.absolutePath,
                "--proguard", proguard.absolutePath,
                "--output-text-symbols", symbols.absolutePath,
                "--min-sdk-version", MIN_SDK,
                "--target-sdk-version", TARGET_SDK,
                "--auto-add-overlay",
                "-R", flat.absolutePath,
            ),
        )
        val errors = parseErrors(link.output)
        if (link.exitCode != 0 && errors.isEmpty()) {
            errors.plus("aapt2 link 失败（exit=${link.exitCode}）")
        }
        val keepRules = proguard.takeIf { it.isFile }?.readText(Charsets.UTF_8).orEmpty()
        return Result(
            executed = true,
            errors = errors,
            keepRules = keepRules,
            report = render(errors, link.output, stage = "link"),
        )
    }

    private data class ExecResult(val exitCode: Int, val output: String)

    private fun run(exec: ExecOperations, aapt2: File, workDir: File, args: List<String>): ExecResult {
        val stdout = File(workDir, "aapt2-out.txt")
        val stderr = File(workDir, "aapt2-err.txt")
        val exit = runCatching {
            exec.exec {
                workingDir = workDir
                commandLine(listOf(aapt2.absolutePath) + args)
                standardOutput = stdout.outputStream()
                errorOutput = stderr.outputStream()
                isIgnoreExitValue = true
            }.exitValue
        }.getOrElse { return ExecResult(-1, it.message.orEmpty()) }
        return ExecResult(exit, stdout.readText(Charsets.UTF_8) + stderr.readText(Charsets.UTF_8))
    }

    /** aapt2 的诊断行形如 `error: resource color/x not found.` / `warn: ...`。 */
    internal fun parseErrors(output: String): List<String> =
        output.lineSequence()
            .filter { it.contains("error:", ignoreCase = true) }
            .map { it.trim() }
            .distinct()
            .toList()

    private fun render(errors: List<String>, raw: String, stage: String): String = buildString {
        appendLine("# molt aapt2 link check")
        appendLine("stage: $stage")
        appendLine("errors: ${errors.size}")
        if (errors.isNotEmpty()) {
            appendLine()
            errors.forEach { appendLine("  - $it") }
        } else {
            appendLine("ok")
        }
        if (System.getenv("MOLT_DEBUG_AAPT2") != null) {
            appendLine()
            appendLine("## raw")
            appendLine(raw)
        }
    }
}
