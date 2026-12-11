package io.github.amsonix.molt

import io.github.amsonix.molt.internal.cff.CffClassTransformer
import org.gradle.api.DefaultTask
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 在 **class 文件阶段**（R8/D8 之前）对 project classes 做控制流平坦化。
 * 只处理 [includeClasses] 里的类；输出一个合并后的 classes.jar 交回 AGP。
 */
@DisableCachingByDefault(because = "CFF output depends on ASM frames and classpath")
abstract class MoltObfuscateCffTask : DefaultTask() {

    @get:Input
    abstract val cffEnabled: Property<Boolean>

    /** 内部名（`com/example/Foo`）。 */
    @get:Input
    abstract val includeClasses: ListProperty<String>

    /** 包前缀（`com/example/app/`）。includeClasses 为空时由 projectPackagePrefixes 派生。 */
    @get:Input
    abstract val includePackages: ListProperty<String>

    /**
     * 需要排除的包前缀。
     *
     * 自动覆盖模式下必须排除 molt 自己生成的 junk 包：它们是刻意写的无意义代码，
     * 平坦化只会白耗构建时间与 dex 体积，不增加任何逆向成本。
     */
    @get:Input
    abstract val excludePackages: ListProperty<String>

    /**
     * 实际被平坦化的类（每行一个内部名）。
     *
     * keep 规则必须按**真实处理过的类**生成：自动包前缀模式下配置期并不知道哪些类
     * 会被处理，写死整个包会 keep 过宽、削弱 R8 的剪裁。
     */
    @get:OutputFile
    abstract val flattenedClassesFile: RegularFileProperty

    /** 正则，匹配 `com/example/Foo#method`。 */
    @get:Input
    abstract val excludeMethods: ListProperty<String>

    @get:Input
    abstract val maxInstructions: Property<Int>

    @get:Input
    abstract val maxBlocks: Property<Int>

    @get:Input
    abstract val skipLoops: Property<Boolean>

    @get:Input
    abstract val maxFlattenedMethods: Property<Int>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputJars: ListProperty<RegularFile>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputDirs: ListProperty<Directory>

    @get:OutputFile
    abstract val outputJar: RegularFileProperty

    @TaskAction
    fun run() {
        val includes = includeClasses.getOrElse(emptyList()).toSet()
        val includePkg = includePackages.getOrElse(emptyList()).toSet()
        val excludePkg = excludePackages.getOrElse(emptyList()).toSet()
        val flattened = sortedSetOf<String>()
        val excludes = excludeMethods.getOrElse(emptyList()).map(::Regex)
        val output = outputJar.get().asFile
        output.parentFile.mkdirs()
        var transformed = 0
        var candidates = 0
        var skippedLoops = 0
        var skippedOther = 0
        var skippedUnsupported = 0
        var skippedTooLarge = 0
        var skippedAnalysis = 0
        var skippedTooManyBlocks = 0
        var skippedStack = 0
        var remaining = maxFlattenedMethods.get().let { if (it <= 0) Int.MAX_VALUE else it }
        val loopMethods = mutableListOf<String>()
        ZipOutputStream(output.outputStream().buffered()).use { out ->
            val written = HashSet<String>()
            fun write(name: String, bytes: ByteArray) {
                if (!written.add(name)) return
                val entry = ZipEntry(name).apply { time = 0L }
                out.putNextEntry(entry)
                out.write(bytes)
                out.closeEntry()
            }
            inputJars.get().forEach { jar ->
                ZipFile(jar.asFile).use { zip ->
                    zip.entries().asSequence().filter { !it.isDirectory }.forEach { entry ->
                        val bytes = zip.getInputStream(entry).use { it.readBytes() }
                        if (cffEnabled.getOrElse(false) && entry.name.endsWith(".class")) {
                            val result = CffClassTransformer.transform(
                            bytes,
                            includes,
                            excludes,
                            maxInstructions.get(),
                            maxBlocks.get(),
                            skipLoops.get(),
                            remaining,
                            includePkg,
                            flattened,
                            excludePkg,
                        )
                            transformed += result.methods
                            candidates += result.candidates
                            skippedLoops += result.skippedLoops
                            skippedOther += result.skippedOther
                            skippedUnsupported += result.skippedUnsupported
                            skippedTooLarge += result.skippedTooLarge
                            skippedAnalysis += result.skippedAnalysis
                            skippedTooManyBlocks += result.skippedTooManyBlocks
                            skippedStack += result.skippedStack
                            remaining -= result.methods
                            loopMethods += result.loopMethods
                            write(entry.name, result.bytes)
                        } else {
                            write(entry.name, bytes)
                        }
                    }
                }
            }
            inputDirs.get().forEach { dir ->
                val root = dir.asFile
                root.walkTopDown().filter { it.isFile }.forEach { file ->
                    val name = file.relativeTo(root).invariantSeparatorsPath
                    val bytes = file.readBytes()
                    if (cffEnabled.getOrElse(false) && name.endsWith(".class")) {
                        val result = CffClassTransformer.transform(
                            bytes,
                            includes,
                            excludes,
                            maxInstructions.get(),
                            maxBlocks.get(),
                            skipLoops.get(),
                            remaining,
                            includePkg,
                            flattened,
                            excludePkg,
                        )
                        transformed += result.methods
                        candidates += result.candidates
                        skippedLoops += result.skippedLoops
                        skippedOther += result.skippedOther
                        skippedUnsupported += result.skippedUnsupported
                        skippedTooLarge += result.skippedTooLarge
                        skippedAnalysis += result.skippedAnalysis
                        skippedTooManyBlocks += result.skippedTooManyBlocks
                        skippedStack += result.skippedStack
                        remaining -= result.methods
                        loopMethods += result.loopMethods
                        write(name, result.bytes)
                    } else {
                        write(name, bytes)
                    }
                }
            }
        }
        flattenedClassesFile.get().asFile.apply {
            parentFile.mkdirs()
            writeText(flattened.joinToString("\n") + if (flattened.isEmpty()) "" else "\n")
        }

        logger.lifecycle(
            "molt: CFF 平坦化方法数=$transformed（候选=$candidates 跳过循环=$skippedLoops " +
                "不支持=$skippedUnsupported 指令超限=$skippedTooLarge 块超限=$skippedTooManyBlocks " +
                "分析失败=$skippedAnalysis 栈非空=$skippedStack 其他=$skippedOther output=${output.name}）",
        )
        if (remaining == 0) {
            logger.warn("molt: CFF 达到 maxFlattenedMethods=${maxFlattenedMethods.get()} 上限，其余方法未平坦化")
        }
        if (loopMethods.isNotEmpty()) {
            // 1.6.0 起循环方法默认也平坦化（旧默认跳过它们，导致真实工程覆盖率接近 0）。
            // 代价是每轮循环都要穿过 dispatcher，开销明显；把清单打出来供按需排除。
            logger.warn(
                "molt: CFF 已平坦化 ${loopMethods.size} 个含循环的方法——它们运行时开销更高" +
                    "（每轮循环穿一次 dispatcher）。如需排除，用 excludeMethods 指定，" +
                    "或设 cff.skipLoops=true 回到旧行为。方法清单：" +
                    loopMethods.joinToString(", "),
            )
        }
    }
}
