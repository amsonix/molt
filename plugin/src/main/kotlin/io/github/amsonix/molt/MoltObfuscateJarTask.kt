package io.github.amsonix.molt

import io.github.amsonix.molt.internal.bundle.ClassStringEncryptionLeakCheck
import io.github.amsonix.molt.internal.bundle.warnIfClassStringEncryptionLeaks
import io.github.amsonix.molt.internal.jar.JarClassObfuscator
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.File

/**
 * JAR 通道（1.5.0）：对 java-library / java 项目产出的 jar 做 class 层混淆。
 * 当前阶段复用 CFF；改名/字符串加密属阶段 B。
 */
@DisableCachingByDefault(because = "CFF output depends on ASM frames")
abstract class MoltObfuscateJarTask : DefaultTask() {

    @get:InputFile
    abstract val inputJar: RegularFileProperty

    @get:OutputFile
    abstract val outputJar: RegularFileProperty

    @get:Input
    abstract val cffEnabled: Property<Boolean>

    @get:Input
    abstract val includeClasses: ListProperty<String>

    @get:Input
    abstract val excludeMethods: ListProperty<String>

    @get:Input
    abstract val maxInstructions: Property<Int>

    @get:Input
    abstract val maxBlocks: Property<Int>

    @get:Input
    abstract val skipLoops: Property<Boolean>

    @get:Input
    abstract val stringEncryptEnabled: Property<Boolean>

    /** 解密入口数；Fog 源码与调用点必须同值。 */
    @get:Input
    abstract val decryptVariants: Property<Int>

    /** 字符串加密主密钥（32 位十六进制）；未设置时回退到旧的 seed 派生。 */
    @get:Optional
    @get:Input
    abstract val keyHex: Property<String>

    /** 命中正则的字符串按站点用独立 key（1.6）。 */
    @get:Input
    abstract val perSitePatterns: ListProperty<String>

    /** 字符串自检门禁：fail / warn（默认）/ off（1.6）。 */
    @get:Input
    abstract val leakGate: Property<String>

    @get:Input
    abstract val renameClasses: Property<Boolean>

    @get:Input
    abstract val seed: Property<Int>

    @get:Input
    abstract val projectPackagePrefixes: ListProperty<String>

    /** 显式类名映射：internal name -> internal name。renameClasses=true 时生效。 */
    @get:Input
    abstract val classMapping: MapProperty<String, String>

    @TaskAction
    fun obfuscate() {
        val config = JarClassObfuscator.Config(
            cffEnabled = cffEnabled.get(),
            includeClasses = includeClasses.get().toSet(),
            excludeMethods = excludeMethods.get().map { Regex(it) },
            maxInstructions = maxInstructions.get(),
            maxBlocks = maxBlocks.get(),
            skipLoops = skipLoops.get(),
            stringEncryptEnabled = stringEncryptEnabled.get(),
            decryptVariants = decryptVariants.get().coerceIn(1, 64),
            keyHex = keyHex.orNull,
            perSitePatterns = perSitePatterns.getOrElse(emptyList()),
            seed = seed.get(),
            projectPackagePrefixes = projectPackagePrefixes.get(),
            renameClasses = renameClasses.get(),
            classMapping = classMapping.get(),
        )
        val result = JarClassObfuscator.obfuscate(
            inputJar.get().asFile,
            outputJar.get().asFile,
            config,
        )
        logger.lifecycle(
            "molt: jar 混淆完成 classes=${result.classCount} " +
                "平坦化方法=${result.methodCount} 加密字符串=${result.encryptedStrings} " +
                "改名类=${result.renamedClasses} 改动类=${result.transformedCount}",
        )
        if (stringEncryptEnabled.get()) {
            val manifest = ClassStringEncryptionLeakCheck.manifestOf(
                plaintexts = result.plaintexts,
                constants = result.constants,
                constantCiphers = result.constantCiphers,
            )
            val jar = outputJar.get().asFile
            warnIfClassStringEncryptionLeaks(
                artifact = jar,
                manifest = manifest,
                logger = logger,
                stringEncryptEnabled = true,
                gate = leakGate.get(),
                reportFile = File(jar.parentFile, "string-gate-report-jar.txt"),
            )
        }
    }
}
