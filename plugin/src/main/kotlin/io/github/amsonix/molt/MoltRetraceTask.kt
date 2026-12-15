package io.github.amsonix.molt

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * 用 R8 retrace 按 mapping 还原堆栈（含内联帧）。
 *
 * 只复用 AGP 运行时里已有的 R8 classpath（通过 `Class.forName` 定位 Retrace 的 jar），
 * 不额外引入 r8 依赖——否则 AGP 8.0.2 / 9.3.1 的 R8 版本会跟插件版本打架。
 * mapping 缺失（未开 minify）或堆栈文件缺失时给出可操作的错误。
 */
abstract class MoltRetraceTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mappingFile: RegularFileProperty

    /** 待还原的堆栈（默认 build/molt/retrace/<variant>/stacktrace.txt；可用 -Pmolt.stacktrace= 覆盖）。 */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val stackTraceFile: RegularFileProperty

    @get:OutputFile
    abstract val retracedFile: RegularFileProperty

    @TaskAction
    fun run() {
        val mapping = mappingFile.get().asFile
        val stack = stackTraceFile.get().asFile
        if (!mapping.isFile) {
            throw GradleException(
                "molt: retrace 需要 R8 mapping，但 ${mapping.path} 不存在——确认该 variant 开了 minifyEnabled。",
            )
        }
        if (!stack.isFile) {
            throw GradleException(
                "molt: 找不到待还原堆栈 ${stack.path}。把它放进该路径后重跑，或用 " +
                    "-Pmolt.stacktrace=<file> 指定。",
            )
        }
        val out = retracedFile.get().asFile
        out.parentFile?.mkdirs()
        out.writeBytes(runRetrace(mapping, stack))
        logger.lifecycle("molt: retrace 完成 → ${out.path}")
    }

    /**
     * 在进程内调用 R8 的 Retrace.run(String[])（通过反射，不引入 r8 依赖）。
     *
     * 不能另起 JVM：Gradle 加载的是被 instrumented 的 builder jar，它的 class 引用了
     * `org.gradle.internal.classpath.Instrumented`，独立 JVM 里会 ClassNotFoundException。
     */
    private fun runRetrace(mapping: File, stack: File): ByteArray {
        val outBytes = java.io.ByteArrayOutputStream()
        val errBytes = java.io.ByteArrayOutputStream()
        val originalOut = System.out
        val originalErr = System.err
        val capturedOut = java.io.PrintStream(outBytes, true, "UTF-8")
        val capturedErr = java.io.PrintStream(errBytes, true, "UTF-8")
        synchronized(RETRACE_LOCK) {
            System.setOut(capturedOut)
            System.setErr(capturedErr)
            try {
                val clazz = try {
                    Class.forName("com.android.tools.r8.retrace.Retrace", false, javaClass.classLoader)
                } catch (e: ClassNotFoundException) {
                    throw GradleException(
                        "molt: 构建 classpath 上找不到 R8 Retrace（需要 AGP 运行时）。", e,
                    )
                }
                val run = clazz.getMethod("run", Array<String>::class.java)
                run.invoke(null, arrayOf(mapping.absolutePath, stack.absolutePath))
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw GradleException(
                    "molt: retrace 失败：${e.targetException.message}\n" +
                        errBytes.toString(Charsets.UTF_8.name()),
                    e.targetException,
                )
            } finally {
                System.setOut(originalOut)
                System.setErr(originalErr)
            }
        }
        val errText = errBytes.toString(Charsets.UTF_8.name())
        if (errText.isNotBlank()) logger.warn("molt: retrace stderr：$errText")
        return outBytes.toByteArray()
    }

    private companion object {
        /** System.out/err 是进程全局的：抓 Radix 输出期间串行化。 */
        val RETRACE_LOCK = Any()
    }
}
