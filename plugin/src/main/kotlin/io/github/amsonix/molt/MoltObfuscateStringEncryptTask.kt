package io.github.amsonix.molt

import io.github.amsonix.molt.internal.transform.ClassStringConstants
import io.github.amsonix.molt.internal.transform.StringEncryptionConfig
import io.github.amsonix.molt.internal.transform.StringEncryptor
import io.github.amsonix.molt.internal.transform.StringEncryptVisitor
import org.gradle.api.DefaultTask
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 在 **class 文件阶段**（R8/D8 之前）对 classes 做字符串加密。
 *
 * 与旧的 post-R8 dex 加密相比，class 层的优势是 R8 会把新增的 Fog.d method reference
 * 一起纳入 dex 拆分计算，从根本上避免 method_ids 65535 溢出（真实大工程踩过的坑）。
 * 用 AGP ScopedArtifacts.Scope.ALL 可覆盖依赖库 class；是否加密仍由 projectPackagePrefixes
 * 与 excludeClassPatterns 决定（依赖库默认不匹配工程包前缀，故不会误加密）。
 *
 * 配置来自 extension（不依赖 R8 mapping——class 未改名，直接按原始类名匹配）。
 */
abstract class MoltObfuscateStringEncryptTask : DefaultTask() {

    @get:Input
    abstract val seed: Property<Int>

    /** 解密入口数；必须与 Fog 源码生成任务用同一个值（见 [StringEncryptExtension.decryptVariants]）。 */
    @get:Input
    abstract val decryptVariants: Property<Int>

    /** 字符串加密主密钥（32 位十六进制）；未设置时回退到旧的 seed 派生（仅为兼容直接构造的测试）。 */
    @get:Optional
    @get:Input
    abstract val keyHex: Property<String>

    @get:Input
    abstract val fogDescriptor: Property<String>

    @get:Input
    abstract val projectPackagePrefixes: ListProperty<String>

    @get:Input
    abstract val excludeClassPatterns: ListProperty<String>

    @get:Input
    abstract val keepStrings: ListProperty<String>

    /** 命中则走 per-site key 的字符串正则（默认空）。 */
    @get:Input
    abstract val perSitePatterns: ListProperty<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputJars: ListProperty<RegularFile>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputDirs: ListProperty<Directory>

    @get:OutputFile
    abstract val outputJar: RegularFileProperty

    /**
     * 被加密的明文清单（每行一条，已按 SHA-256 摘要，避免把明文落盘）。
     *
     * 供下游的"明文泄露自检"精确比对：它必须知道**真的加密了哪些**，而不是重新推断。
     */
    @get:OutputFile
    abstract val plaintextDigestManifest: RegularFileProperty

    @TaskAction
    fun run() {
        val config = StringEncryptionConfig(
            fogDescriptor = fogDescriptor.get(),
            key = keyHex.orNull?.let(StringEncryptor::keyFromHex) ?: StringEncryptor.deriveKey(seed.get()),
            encryptableR8Types = emptySet(), // class 层未改名，按原始包名匹配即可
            projectPackagePrefixes = projectPackagePrefixes.getOrElse(emptyList()),
            excludeClassPatterns = excludeClassPatterns.getOrElse(emptyList()),
            keepStrings = keepStrings.getOrElse(emptyList()).map(::Regex),
            decryptVariants = decryptVariants.get().coerceIn(1, 64),
            perSitePatterns = perSitePatterns.getOrElse(emptyList()),
        )
        val output = outputJar.get().asFile
        output.parentFile.mkdirs()
        var encrypted = 0
        var visited = 0
        val written = HashSet<String>()
        val entryCounts = linkedMapOf<String, Int>()
        val plaintextCounts = linkedMapOf<String, Int>()
        val entryPlaintexts = linkedMapOf<String, MutableSet<String>>()
        val plaintexts = linkedSetOf<String>()
        val perSiteEncryptions = IntArray(1)
        // 其中来自 ConstantValue 通道的那部分：门禁要能单独判定这条通道是否真的生效。
        val constants = linkedSetOf<String>()
        val constantCiphers = linkedSetOf<String>()
        ZipOutputStream(output.outputStream().buffered()).use { out ->
            fun write(name: String, bytes: ByteArray) {
                if (!written.add(name)) return
                val e = ZipEntry(name).apply { time = 0L }
                out.putNextEntry(e)
                out.write(bytes)
                out.closeEntry()
            }
            inputDirs.getOrElse(emptyList()).forEach { dir ->
                dir.asFile.walkTopDown().filter { it.isFile && it.extension == "class" }.forEach { f ->
                    val name = f.relativeTo(dir.asFile).path.replace(File.separatorChar, '/')
                    visited++
                    val bytes = f.readBytes()
                    val transformed = transformClass(name, bytes, config, plaintexts, constants, constantCiphers, entryCounts, entryPlaintexts, plaintextCounts, perSiteEncryptions)
                    if (!transformed.contentEquals(bytes)) encrypted++
                    write(name, transformed)
                }
            }
            inputJars.getOrElse(emptyList()).forEach { jar ->
                ZipFile(jar.asFile).use { zip ->
                    val entries = zip.entries().toList()
                    entries.forEach { entry ->
                        if (entry.isDirectory) return@forEach
                        val bytes = zip.getInputStream(entry).use { it.readBytes() }
                        if (!entry.name.endsWith(".class")) {
                            write(entry.name, bytes)
                            return@forEach
                        }
                        visited++
                        val transformed = transformClass(entry.name, bytes, config, plaintexts, constants, constantCiphers, entryCounts, entryPlaintexts, plaintextCounts, perSiteEncryptions)
                        if (!transformed.contentEquals(bytes)) encrypted++
                        write(entry.name, transformed)
                    }
                }
            }
        }
        // 源残留：加密输出里还留有本清单明文的类。这里只比较常量池，因此 annotation、
        // 签名等非 LDC/ConstantValue/invokedynamic 通道也会被发现。R8 之后内联进工程类的
        // 依赖同值串不在这里；它们随后由门禁按下游副本单独归因。
        val sourceResiduals = collectSourceResiduals(output, config, plaintexts + constants)
        // 清单只落摘要：门禁需要的是"这条明文是否还在产物里"，不需要明文本身。
        val manifest = plaintextDigestManifest.get().asFile
        manifest.parentFile.mkdirs()
        // 两种通道分开标记：`sv:` 前缀 = 来自 `static final String` 的 ConstantValue。
        // 不带前缀的行仍按原语义解析，旧清单不会被读坏。
        val lines = plaintexts.map(::digestOf) +
            constants.map { "sv:" + digestOf(it) } +
            constantCiphers.map { "cv:" + digestOf(it) } +
            // R4 的测量面：同明文出现次数 + 明文长度（不落明文）。读端忽略未知前缀。
            plaintextCounts.map { (plain, n) -> "cnt:" + digestOf(plain) + ":" + n + ":" + plain.length } +
            sourceResiduals.entries.flatMap { (type, digests) -> digests.map { "res:$type:$it" } }
        // resv:1 区分旧清单：有该行时下游门禁才会把 inScopeLeaked 解释为"加密后的源残留"。
        manifest.writeText((listOf("resv:1") + lines.sorted()).joinToString("\n"))
        logger.lifecycle(
            "molt: class 层字符串加密 visited=$visited encrypted=$encrypted " +
                "distinct=${plaintexts.size} constants=${constants.size} perSite=${perSiteEncryptions[0]} " +
                "sourceResiduals=${sourceResiduals.values.sumOf { it.size }} " +
                "manifest=${manifest.name}",
        )
        // "hook 一个解密方法能拿到多少明文"的判定口径：最大那一档的占比就是单点 hook 上限。
        val total = entryCounts.values.sum()
        if (total > 0) {
            val maxSites = entryCounts.values.max()
            val distinct = entryPlaintexts.values.sumOf { it.size }
            val maxPlaintexts = entryPlaintexts.values.maxOf { it.size }
            logger.lifecycle(
                "molt: 解密入口分布 调用点 " +
                    entryCounts.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value}" } +
                    "（共 $total，最大占比 ${maxSites * 100 / total}%）",
            )
            logger.lifecycle(
                "molt: 解密入口分布 明文 " +
                    entryPlaintexts.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value.size}" } +
                    "（共 $distinct 条去重明文，最大占比 ${if (distinct == 0) 0 else maxPlaintexts * 100 / distinct}%" +
                    "——这就是 hook 单个入口能拿到的明文上限）",
            )
        }
    }

    private fun digestOf(value: String): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        return md.digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /**
     * After encryption, walk the selected classes and find any string constant that is still
     * one of the selected plaintexts. This includes annotations, but not class/method/local
     * names. This is the pre-R8 source residual set: it catches channels we did not rewrite,
     * without being confused by R8 later inlining dependency code.
     */
    private fun collectSourceResiduals(
        outputJar: File,
        config: StringEncryptionConfig,
        targets: Set<String>,
    ): Map<String, Set<String>> {
        if (targets.isEmpty()) return emptyMap()
        val targetDigests = targets.mapTo(HashSet()) { digestOf(it) }
        val targetLengths = targets.mapTo(HashSet()) { it.length }
        val residuals = linkedMapOf<String, MutableSet<String>>()
        ZipFile(outputJar).use { zip ->
            for (entry in zip.entries().asSequence()) {
                if (entry.isDirectory || !entry.name.endsWith(".class")) continue
                val classType = "L${entry.name.removeSuffix(".class")};"
                if (!StringEncryptor.shouldEncryptClass(classType, config)) continue
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                for (value in ClassStringConstants.read(bytes)) {
                    if (value.length !in targetLengths) continue
                    val digest = digestOf(value)
                    if (digest in targetDigests) {
                        residuals.getOrPut(classType) { linkedSetOf() } += digest
                    }
                }
            }
        }
        return residuals
    }

    private fun transformClass(
        name: String,
        bytes: ByteArray,
        config: StringEncryptionConfig,
        plaintexts: MutableSet<String>,
        constants: MutableSet<String>,
        constantCiphers: MutableSet<String>,
        entryCounts: MutableMap<String, Int>,
        entryPlaintexts: MutableMap<String, MutableSet<String>>,
        plaintextCounts: MutableMap<String, Int>,
        perSiteEncryptions: IntArray,
    ): ByteArray {
        val internalName = name.removeSuffix(".class")
        val enabled = StringEncryptor.shouldEncryptClass("L$internalName;", config)
        // Scope.ALL 会把所有依赖库 class 也传进来；不在工程包内的直接原样返回，
        // 不做 ASM 重写（否则几百个依赖的 class 全部重写，构建开销剧增）。
        if (!enabled) return bytes
        val reader = ClassReader(bytes)
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        val visitor = StringEncryptVisitor(writer, config, config.fogDescriptor, enabled)
        reader.accept(visitor, 0)
        plaintexts += visitor.encryptedPlaintexts
        constants += visitor.encryptedConstants
        constantCiphers += visitor.encryptedConstantCiphers
        visitor.decryptCallsByEntry.forEach { (entry, n) -> entryCounts.merge(entry, n, Int::plus) }
        visitor.plaintextCounts.forEach { (plain, n) -> plaintextCounts.merge(plain, n, Int::plus) }
        perSiteEncryptions[0] += visitor.perSiteEncryptions
        visitor.plaintextsByEntry.forEach { (entry, values) ->
            entryPlaintexts.getOrPut(entry) { linkedSetOf() } += values
        }
        return writer.toByteArray()
    }
}
