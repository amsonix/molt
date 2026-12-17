package io.github.amsonix.molt

import io.github.amsonix.molt.internal.cff.CffClassOrderer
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
 * 处理 [includeClasses] 或 [includePackages] 命中的类；输出一个合并后的 classes.jar 交回 AGP。
 * 达到 [maxFlattenedMethods] 上限时按 [priorityClasses]/[priorityPackages]、顶层业务类、
 * 嵌套/合成类、生成类的顺序截断（见 CffClassOrderer）。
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

    /** 优先处理的类（内部名）；只影响 maxFlattenedMethods 截断时的顺序。 */
    @get:Input
    abstract val priorityClasses: ListProperty<String>

    /** 优先处理的包前缀；只影响 maxFlattenedMethods 截断时的顺序。 */
    @get:Input
    abstract val priorityPackages: ListProperty<String>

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
        val enabled = cffEnabled.getOrElse(false)
        val openJars = mutableListOf<ZipFile>()
        var transformed = 0
        var candidates = 0
        var skippedLoops = 0
        var skippedOther = 0
        var skippedUnsupported = 0
        var skippedTooLarge = 0
        var skippedAnalysis = 0
        var skippedTooManyBlocks = 0
        var skippedStack = 0
        var skippedBudget = 0
        var skippedVerification = 0
        var skippedLocalTypes = 0
        var remaining = maxFlattenedMethods.get().let { if (it <= 0) Int.MAX_VALUE else it }
        val loopMethods = mutableListOf<String>()

        try {
            // Read only entry metadata here. Keeping the ZipFiles open lets the
            // priority order be decided globally without loading every class into memory.
            val sources = LinkedHashMap<String, CffSourceEntry>()
            inputJars.get().forEach { jar ->
                val zip = ZipFile(jar.asFile)
                openJars += zip
                zip.entries().asSequence()
                    .filter { !it.isDirectory }
                    .forEach { entry ->
                        if (entry.name !in sources) {
                            sources[entry.name] = CffSourceEntry.FromJar(entry.name, zip, entry)
                        }
                    }
            }
            inputDirs.get().forEach { dir ->
                val root = dir.asFile
                root.walkTopDown().filter { it.isFile }.forEach { file ->
                    val name = file.relativeTo(root).invariantSeparatorsPath
                    if (name !in sources) sources[name] = CffSourceEntry.FromDir(name, file)
                }
            }

            // A classes.jar is conventionally read by ZipFile, but keeping non-class
            // entries first preserves the manifest-first layout of the input jar.
            val otherEntries = sources.values.filterNot { it.name.endsWith(".class") }
            val unsortedClasses = sources.values.filter { it.name.endsWith(".class") }
            val targetClasses = unsortedClasses.filter {
                CffClassTransformer.isTargetClass(it.internalName, includes, includePkg, excludePkg)
            }
            val max = maxFlattenedMethods.get()
            val baseOrderer = CffClassOrderer(priorityClasses.get(), priorityPackages.get())
            val loopClasses = if (enabled && max > 0) {
                targetClasses.mapNotNullTo(HashSet()) { entry ->
                    val tier = baseOrderer.tier(entry.internalName)
                    val ordinaryBusiness = tier == CffClassOrderer.Tier.TOP_LEVEL_BUSINESS ||
                        tier == CffClassOrderer.Tier.NESTED_BUSINESS
                    if (ordinaryBusiness && CffClassTransformer.hasLoopingMethod(entry.read())) {
                        entry.internalName
                    } else {
                        null
                    }
                }
            } else {
                emptySet()
            }
            val orderer = CffClassOrderer(priorityClasses.get(), priorityPackages.get(), loopClasses)
            val classEntries = unsortedClasses.sortedWith(Comparator { first, second ->
                orderer.compare(first.internalName, second.internalName)
            })
            val targetTiers = targetClasses.groupingBy { orderer.tier(it.internalName) }.eachCount()
            val maxLabel = if (max <= 0) "unlimited" else max.toString()
            logger.lifecycle(
                "molt: CFF 类选择顺序 loop-bearing=${loopClasses.size} " +
                    "priorityClasses=${targetTiers[CffClassOrderer.Tier.PRIORITY_CLASS] ?: 0} " +
                    "priorityPackages=${targetTiers[CffClassOrderer.Tier.PRIORITY_PACKAGE] ?: 0} " +
                    "top-level-business=${targetTiers[CffClassOrderer.Tier.TOP_LEVEL_BUSINESS] ?: 0} " +
                    "nested-business=${targetTiers[CffClassOrderer.Tier.NESTED_BUSINESS] ?: 0} " +
                    "generated=${targetTiers[CffClassOrderer.Tier.GENERATED] ?: 0} " +
                    "（目标类=${targetClasses.size}；超过 maxFlattenedMethods=$maxLabel 时按此顺序截断，" +
                    "含循环业务类优先，其后依次为顶层业务类、嵌套业务类、生成类；同类按类名稳定排序）",
            )

            ZipOutputStream(output.outputStream().buffered()).use { out ->
                val written = HashSet<String>()
                fun write(name: String, bytes: ByteArray) {
                    if (!written.add(name)) return
                    val entry = ZipEntry(name).apply { time = 0L }
                    out.putNextEntry(entry)
                    out.write(bytes)
                    out.closeEntry()
                }
                otherEntries.forEach { write(it.name, it.read()) }
                classEntries.forEach { entry ->
                    val bytes = entry.read()
                    if (enabled) {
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
                        skippedBudget += result.skippedBudget
                        skippedVerification += result.skippedVerification
                        skippedLocalTypes += result.skippedLocalTypes
                        remaining -= result.methods
                        loopMethods += result.loopMethods
                        write(entry.name, result.bytes)
                    } else {
                        write(entry.name, bytes)
                    }
                }
            }
        } finally {
            openJars.forEach { runCatching { it.close() } }
        }

        flattenedClassesFile.get().asFile.apply {
            parentFile.mkdirs()
            writeText(flattened.joinToString("\n") + if (flattened.isEmpty()) "" else "\n")
        }

        logger.lifecycle(
            "molt: CFF 平坦化方法数=$transformed（候选=$candidates 因上限未尝试=$skippedBudget " +
                "跳过循环=$skippedLoops 不支持=$skippedUnsupported 指令超限=$skippedTooLarge " +
                "块超限=$skippedTooManyBlocks 分析失败=$skippedAnalysis 栈非空=$skippedStack " +
                "局部类型冲突=$skippedLocalTypes 帧校验失败=$skippedVerification " +
                "其他=$skippedOther output=${output.name}）",
        )
        if (skippedBudget > 0) {
            logger.warn(
                "molt: CFF 达到 maxFlattenedMethods=${maxFlattenedMethods.get()} 上限，" +
                    "按类选择顺序截断；因上限未尝试 $skippedBudget 个候选方法（完整分类见上一行）",
            )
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

/**
 * One input jar/directory entry. Reads bytes lazily so CFF can sort classes by priority
 * without holding the whole project's class bytes in the Gradle daemon.
 */
private sealed class CffSourceEntry(val name: String) {
    val internalName: String get() = name.removeSuffix(".class")

    abstract fun read(): ByteArray

    class FromJar(
        name: String,
        private val zip: ZipFile,
        private val entry: ZipEntry,
    ) : CffSourceEntry(name) {
        override fun read(): ByteArray = zip.getInputStream(entry).use { it.readBytes() }
    }

    class FromDir(
        name: String,
        private val file: File,
    ) : CffSourceEntry(name) {
        override fun read(): ByteArray = file.readBytes()
    }
}
