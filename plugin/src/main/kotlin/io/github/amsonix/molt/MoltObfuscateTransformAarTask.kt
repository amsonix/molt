package io.github.amsonix.molt

import com.google.gson.Gson
import io.github.amsonix.molt.internal.bundle.AarAssetsCallSiteConfig
import io.github.amsonix.molt.internal.bundle.AarClassRenamer
import io.github.amsonix.molt.internal.bundle.AarZipEntries
import io.github.amsonix.molt.internal.bundle.AarResourceRenamer
import io.github.amsonix.molt.internal.bundle.AssetsEncryptConfig
import io.github.amsonix.molt.internal.bundle.DexPerturbationConfig
import io.github.amsonix.molt.internal.bundle.DexStringEncryptor
import io.github.amsonix.molt.internal.bundle.DexStringEncryptionConfig
import io.github.amsonix.molt.internal.bundle.StringEncryptConfigFactory
import io.github.amsonix.molt.internal.bundle.AssetsProtectionConfig
import io.github.amsonix.molt.internal.bundle.AssetsProtectionEngine
import io.github.amsonix.molt.internal.bundle.ZipAssetEncryptor
import io.github.amsonix.molt.internal.bundle.ZipEntryWriter
import io.github.amsonix.molt.internal.bundle.ZipPostR8RenameProcessor
import io.github.amsonix.molt.internal.keep.AarResourceKeepVerifier
import io.github.amsonix.molt.internal.keep.KeepXmlParser
import io.github.amsonix.molt.internal.keep.MoltObfuscateArtifactVerify
import io.github.amsonix.molt.internal.mapping.R8MappingAliasExpander
import io.github.amsonix.molt.internal.rename.RenameMapping
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * library 的 AAR 产物变换（Channel B）。
 *
 * 复用 APK/AAB 通道的 XML 改写与 assets 引擎；唯独 classes.jar 需要 ASM 改写
 * （APK/AAB 走 dexlib2 改 DEX，AAR 里是 class 文件）。
 * 产物是自包含 AAR，mapping 放在 META-INF/molt/ 供宿主 app 交接。
 */
@CacheableTask
abstract class MoltObfuscateTransformAarTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputAar: RegularFileProperty

    @get:OutputFile
    abstract val outputAar: RegularFileProperty

    @get:Input
    abstract val variantName: Property<String>

    @get:Input
    abstract val identity: Property<String>

    @get:Input
    abstract val seed: Property<Int>

    @get:Input
    abstract val componentRenameEnabled: Property<Boolean>

    @get:Input
    abstract val viewRenameEnabled: Property<Boolean>

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val componentMappingJson: RegularFileProperty

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val viewMappingJson: RegularFileProperty

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val r8MappingFile: RegularFileProperty

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mergedMappingFile: RegularFileProperty

    @get:Input
    abstract val axmlStrictMode: Property<Boolean>

    @get:Input
    abstract val projectPackagePrefixes: ListProperty<String>

    @get:Input
    abstract val excludeResXmlEntryPatterns: ListProperty<String>

    @get:Input
    abstract val assetsProtectEnabled: Property<Boolean>

    @get:Input
    abstract val assetsProtectFilePatterns: ListProperty<String>

    @get:Input
    abstract val assetsProtectJunkFileCount: Property<Int>

    @get:Input
    abstract val assetsProtectExcludePatterns: ListProperty<String>

    @get:Input
    abstract val stringEncryptEnabled: Property<Boolean>

    @get:Input
    abstract val stringEncryptExcludePatterns: ListProperty<String>

    @get:Input
    abstract val stringEncryptKeepStrings: ListProperty<String>

    @get:Input
    abstract val fogDescriptor: Property<String>

    @get:Input
    abstract val dexPerturbEnabled: Property<Boolean>

    @get:Input
    abstract val dexPerturbIntensity: Property<String>

    @get:Input
    abstract val verifyAarKeep: Property<Boolean>

    @get:Input
    abstract val failOnMissingAarKeep: Property<Boolean>

    @get:Input
    abstract val failOnEmptyArtifactVerifyBaseline: Property<Boolean>

    @get:Input
    abstract val useFirebaseArtifactVerifyBaseline: Property<Boolean>

    @get:Input
    abstract val resourceNameObfuscateEnabled: Property<Boolean>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val resourceKeepFiles: ConfigurableFileCollection

    @get:Input
    abstract val assetsEncryptEnabled: Property<Boolean>

    @get:Input
    abstract val assetsEncryptFilePatterns: ListProperty<String>

    @get:Input
    abstract val fogAssetsDescriptor: Property<String>

    @get:OutputDirectory
    abstract val mappingOutputDirectory: DirectoryProperty

    init {
        group = "molt"
        description = "Transform library AAR with shell-obfuscate code/mapping protections"
    }

    @TaskAction
    fun transform() {
        val workDir = File(temporaryDir, "aar").apply { mkdirs() }
        val patched = File(workDir, "patched.aar")
        val r8Mapping = r8MappingFile.orNull?.asFile?.takeIf { it.isFile }
        val componentMapping = if (componentRenameEnabled.get()) {
            R8MappingAliasExpander.expand(readMapping(componentMappingJson.orNull?.asFile), r8Mapping)
        } else {
            null
        }
        val viewMapping = if (viewRenameEnabled.get()) {
            R8MappingAliasExpander.expand(readMapping(viewMappingJson.orNull?.asFile), r8Mapping)
        } else {
            null
        }
        val codeMapping = merge(componentMapping, viewMapping)
        val resourceResult = if (resourceNameObfuscateEnabled.get()) {
            AarResourceRenamer.buildMapping(
                inputAar.get().asFile,
                seed.get(),
                KeepXmlParser.mergeKeepXmlFiles(resourceKeepFiles.files),
            )
        } else {
            null
        }

        val encryptConfig = buildStringEncryptConfig(r8Mapping)
        val perturbConfig = if (dexPerturbEnabled.get()) {
            DexPerturbationConfig(seed.get(), dexPerturbIntensity.get())
        } else {
            null
        }
        val assetsCallSite = if (assetsEncryptEnabled.get() && assetsEncryptFilePatterns.get().isNotEmpty()) {
            AarAssetsCallSiteConfig(fogAssetsDescriptor.get())
        } else {
            null
        }
        repackAar(
            inputAar.get().asFile,
            patched,
            codeMapping,
            resourceResult,
            encryptConfig,
            perturbConfig,
            assetsCallSite,
        )
        if (resourceResult != null) AarResourceRenamer.patchZipInPlace(patched, resourceResult)
        rewriteXml(patched, componentMapping, viewMapping)
        protectAssets(patched)
        encryptAssets(patched)

        outputAar.get().asFile.apply {
            parentFile?.mkdirs()
            patched.copyTo(this, overwrite = true)
        }
        writeMappingOutputs(resourceResult)
        if (verifyAarKeep.get()) verifyKeep(inputAar.get().asFile, outputAar.get().asFile)
        logger.lifecycle(
            "$name: aar=${outputAar.get().asFile} renamed=${codeMapping?.entries()?.size ?: 0} " +
                "resources=${resourceResult?.entries?.size ?: 0}",
        )
    }

    /** 重打包 AAR：classes.jar 走 ASM 改名（含 R 字段），其余原样复制；同时写入 mapping 侧车。 */
    private fun repackAar(
        input: File,
        output: File,
        codeMapping: RenameMapping?,
        resourceResult: AarResourceRenamer.Result?,
        encryptConfig: DexStringEncryptionConfig?,
        perturbConfig: DexPerturbationConfig?,
        assetsCallSite: AarAssetsCallSiteConfig?,
    ) {
        val renamedJar = File(temporaryDir, "classes-renamed.jar")
        val classesOut = File(temporaryDir, "classes-out.jar")
        val fieldMapping = resourceResult?.fieldMapping.orEmpty()
        val hasClassesJar = ZipFile(input).use { it.getEntry("classes.jar") != null }
        val needsClassRewrite = (codeMapping != null && codeMapping.entries().isNotEmpty()) ||
            fieldMapping.isNotEmpty() || encryptConfig != null || perturbConfig != null || assetsCallSite != null
        if (hasClassesJar && needsClassRewrite) {
            ZipFile(input).use { zip ->
                zip.getInputStream(zip.getEntry("classes.jar")).use { stream ->
                    renamedJar.outputStream().buffered().use { stream.copyTo(it) }
                }
            }
            val result = AarClassRenamer.rewriteJar(
                renamedJar,
                classesOut,
                codeMapping ?: RenameMapping.fromForward(emptyMap()),
                fieldMapping,
                encryptConfig,
                perturbConfig,
                assetsCallSite,
            )
            logger.info("$name: classes.jar rewritten: ${result.renamedCount}/${result.classCount}")
        }

        ZipFile(input).use { zipIn ->
            output.parentFile?.mkdirs()
            ZipOutputStream(output.outputStream().buffered()).use { zipOut ->
                zipIn.entries().asSequence().forEach { entry ->
                    if (entry.isDirectory || entry.name.startsWith(MAPPING_PREFIX)) {
                        return@forEach
                    }
                    if (entry.name == "classes.jar" && renamedJar.isFile && needsClassRewrite) {
                        val bytes = classesOut.readBytes()
                        ZipEntryWriter.writeBytes(zipOut, entry, entry.name, bytes, contentsChanged = true)
                    } else {
                        ZipEntryWriter.copy(zipOut, zipIn, entry, entry.name)
                    }
                }
                writeMappingEntries(zipOut, resourceResult)
            }
        }
    }

    /** 复用 APK/AAB 的 zip XML 改写器：AAR 的 text Manifest 与 res layout 自动走文本分支。 */
    private fun rewriteXml(
        aar: File,
        componentMapping: RenameMapping?,
        viewMapping: RenameMapping?,
    ) {
        if (componentMapping == null && viewMapping == null) return
        ZipPostR8RenameProcessor.processZipInPlace(
            aar,
            ZipPostR8RenameProcessor.Config(
                componentMapping = componentMapping,
                viewMapping = viewMapping,
                axmlStrictMode = axmlStrictMode.get(),
                projectPackagePrefixes = projectPackagePrefixes.get(),
                excludeResXmlEntryPatterns = excludeResXmlEntryPatterns.get(),
                onWarning = { warning -> logger.warn("$name: $warning") },
                onInfo = { info -> logger.info("$name: $info") },
            ),
        )
    }

    private fun protectAssets(aar: File) {
        if (!assetsProtectEnabled.get() || assetsProtectFilePatterns.get().isEmpty()) return
        AssetsProtectionEngine.patchZipInPlace(
            aar,
            AssetsProtectionConfig(
                seed = seed.get(),
                filePatterns = assetsProtectFilePatterns.get(),
                junkFileCount = assetsProtectJunkFileCount.get(),
                excludePatterns = assetsProtectExcludePatterns.get(),
                assetsPrefix = "assets/",
                onInfo = { info -> logger.info("$name: $info") },
            ),
        )
    }

    private fun encryptAssets(aar: File) {
        if (!assetsEncryptEnabled.get() || assetsEncryptFilePatterns.get().isEmpty()) return
        val result = ZipAssetEncryptor.patchZipInPlace(
            aar,
            AssetsEncryptConfig(seed.get(), assetsEncryptFilePatterns.get(), fogAssetsDescriptor.get()),
            "assets/",
        )
        result.warnings.forEach { logger.warn("$name: $it") }
    }

    private fun writeMappingEntries(
        zipOut: ZipOutputStream,
        resourceResult: AarResourceRenamer.Result?,
    ) {
        val files = linkedMapOf<String, String>()
        if (resourceResult != null) {
            files["$MAPPING_PREFIX/resource-mapping.txt"] = resourceResult.mappingText()
        }
        componentMappingJson.orNull?.asFile?.takeIf { it.isFile }?.let {
            files["$MAPPING_PREFIX/component-mapping.json"] = it.readText()
        }
        viewMappingJson.orNull?.asFile?.takeIf { it.isFile }?.let {
            files["$MAPPING_PREFIX/view-mapping.json"] = it.readText()
        }
        mergedMappingFile.orNull?.asFile?.takeIf { it.isFile }?.let {
            files["$MAPPING_PREFIX/mapping.txt"] = it.readText()
        }
        files["$MAPPING_PREFIX/molt-manifest.json"] = Gson().toJson(
            mapOf(
                "variant" to variantName.get(),
                "identity" to identity.get(),
                "seed" to seed.get(),
                "channel" to "aar",
            ),
        )
        files.forEach { (name, content) ->
            val entry = AarZipEntries.entry(name)
            entry.method = ZipEntry.DEFLATED
            zipOut.putNextEntry(entry)
            zipOut.write(content.toByteArray(Charsets.UTF_8))
            zipOut.closeEntry()
        }
    }

    private fun writeMappingOutputs(resourceResult: AarResourceRenamer.Result?) {
        val dir = mappingOutputDirectory.get().asFile
        dir.mkdirs()
        if (resourceResult != null) {
            File(dir, "resource-mapping.txt").writeText(resourceResult.mappingText())
        }
        componentMappingJson.orNull?.asFile?.takeIf { it.isFile }
            ?.copyTo(File(dir, "component-mapping.json"), overwrite = true)
        viewMappingJson.orNull?.asFile?.takeIf { it.isFile }
            ?.copyTo(File(dir, "view-mapping.json"), overwrite = true)
        mergedMappingFile.orNull?.asFile?.takeIf { it.isFile }
            ?.copyTo(File(dir, "mapping.txt"), overwrite = true)
    }

    /** AAR keep 验包：只校验变换前确实存在的精确 keep 条目（通配与未打包资源跳过）。 */
    private fun verifyKeep(input: File, output: File) {
        val declared = KeepXmlParser.parseDeclaredKeepXmlFiles(resourceKeepFiles.files)
        val required = MoltObfuscateArtifactVerify.resolveRequired(
            declaredKeepRules = declared,
            useFirebaseBaseline = useFirebaseArtifactVerifyBaseline.get(),
        ).map { it.toQualifier() }
        val inputQualifiers = AarResourceKeepVerifier.readQualifiers(input)
        val toVerify = required.filter { it in inputQualifiers }
        if (toVerify.isEmpty()) {
            val message = "$name: verifyAarKeep enabled but no artifact verify baseline " +
                "(enable useFirebaseArtifactVerifyBaseline and/or declare exact resources in keep.xml)"
            if (failOnEmptyArtifactVerifyBaseline.get()) error(message)
            logger.warn("$message; skip")
            return
        }
        val result = AarResourceKeepVerifier.verify(output, toVerify)
        if (result.success) {
            logger.lifecycle("$name: AAR keep verification passed (${result.present.size} required resources)")
            return
        }
        val message = "$name: AAR keep verification failed, kept resources renamed or removed: " +
            result.missing.joinToString()
        if (failOnMissingAarKeep.get()) error(message)
        logger.warn(message)
    }

    private fun buildStringEncryptConfig(r8Mapping: File?): DexStringEncryptionConfig? {
        if (!stringEncryptEnabled.get()) return null
        val prefixes = projectPackagePrefixes.get()
        return DexStringEncryptionConfig(
            fogDescriptor = fogDescriptor.get(),
            key = DexStringEncryptor.deriveKey(seed.get()),
            encryptableR8Types = StringEncryptConfigFactory.buildEncryptableR8Types(
                r8MappingFile = r8Mapping,
                projectPackagePrefixes = prefixes,
                excludeClassPatterns = stringEncryptExcludePatterns.get(),
            ),
            projectPackagePrefixes = prefixes,
            excludeClassPatterns = stringEncryptExcludePatterns.get(),
            keepStrings = stringEncryptKeepStrings.get().map(::Regex),
        )
    }

    private fun readMapping(file: File?): RenameMapping? {
        if (file == null || !file.isFile) return null
        return RenameMapping.fromJson(file.readText()).takeIf { it.entries().isNotEmpty() }
    }

    private fun merge(a: RenameMapping?, b: RenameMapping?): RenameMapping? = when {
        a != null && b != null -> a.mergedWith(b)
        a != null -> a
        b != null -> b
        else -> null
    }

    private companion object {
        const val MAPPING_PREFIX = "META-INF/molt"
    }
}
