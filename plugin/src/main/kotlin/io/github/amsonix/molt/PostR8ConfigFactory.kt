package io.github.amsonix.molt

import io.github.amsonix.molt.internal.bundle.AssetsEncryptConfig
import io.github.amsonix.molt.internal.bundle.DexControlFlowConfig
import io.github.amsonix.molt.internal.bundle.DexPerturbationConfig
import io.github.amsonix.molt.internal.transform.StringEncryptor
import io.github.amsonix.molt.internal.transform.StringEncryptionConfig
import io.github.amsonix.molt.internal.transform.StringEncryptConfigFactory
import io.github.amsonix.molt.internal.bundle.ZipPostR8RenameProcessor
import io.github.amsonix.molt.internal.mapping.R8MappingAliasExpander
import io.github.amsonix.molt.internal.rename.RenameMapping
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import java.io.File

/**
 * APK / AAB / AAR 产物变换共用的 post-R8 配置构造。
 *
 * 抽取前，[MoltObfuscateTransformBundleTask] 与 [MoltObfuscateTransformApkTask]
 * 各有一份逐字重复的实现；library 的 AAR 变换也需要同一份配置。
 * 本对象只依赖 Gradle Property / File，不绑定任何具体产物类型。
 */
internal data class PostR8ConfigInputs(
    val r8MappingFile: RegularFileProperty,
    val componentMappingJson: RegularFileProperty,
    val viewMappingJson: RegularFileProperty,
    val componentRenameEnabled: Property<Boolean>,
    val viewRenameEnabled: Property<Boolean>,
    val axmlStrictMode: Property<Boolean>,
    val projectPackagePrefixes: ListProperty<String>,
    val excludeResXmlEntryPatterns: ListProperty<String>,
    val stringEncryptEnabled: Property<Boolean>,
    val stringEncryptExcludePatterns: ListProperty<String>,
    val stringEncryptKeepStrings: ListProperty<String>,
    val fogDescriptor: Property<String>,
    val dexPerturbEnabled: Property<Boolean>,
    val dexPerturbIntensity: Property<String>,
    val controlFlowEnabled: Property<Boolean>,
    val controlFlowIntensity: Property<String>,
    val controlFlowPredicateTier: Property<String>,
    val controlFlowExcludeMethods: ListProperty<String>,
    val assetsEncryptEnabled: Property<Boolean>,
    val assetsEncryptFilePatterns: ListProperty<String>,
    val fogAssetsDescriptor: Property<String>,
    /** `res/raw` 的 helper 描述符；null = 不改写 openRawResource。 */
    val rawAssetsHelperDescriptor: Property<String>,
)

internal object PostR8ConfigFactory {

    /** 构造 [ZipPostR8RenameProcessor.Config]；行为与抽取前两个 task 的实现逐行一致。 */
    fun build(
        inputs: PostR8ConfigInputs,
        seed: Int,
        taskName: String,
        onWarning: (String) -> Unit = {},
    ): ZipPostR8RenameProcessor.Config {
        val r8MappingFile = requireR8MappingFile(inputs, taskName)
        val componentMapping = if (inputs.componentRenameEnabled.get()) {
            R8MappingAliasExpander.expand(loadMappingJson(inputs.componentMappingJson), r8MappingFile)
        } else {
            null
        }
        val viewMapping = if (inputs.viewRenameEnabled.get()) {
            R8MappingAliasExpander.expand(loadMappingJson(inputs.viewMappingJson), r8MappingFile)
        } else {
            null
        }
        return ZipPostR8RenameProcessor.Config(
            componentMapping = componentMapping,
            viewMapping = viewMapping,
            axmlStrictMode = inputs.axmlStrictMode.get(),
            projectPackagePrefixes = inputs.projectPackagePrefixes.get(),
            excludeResXmlEntryPatterns = inputs.excludeResXmlEntryPatterns.get(),
            // 字符串加密已迁移到 class 层（MoltObfuscateStringEncryptTask，R8 前），
            // post-R8 阶段不再加密，避免双重加密 + 规避 dex method_ids 65535 溢出。
            stringEncrypt = null,
            dexPerturb = buildDexPerturbConfig(inputs, seed),
            controlFlow = buildControlFlowConfig(inputs, seed),
            assetsEncrypt = assetsEncryptConfig(inputs, seed),
        )
    }

    /**
     * assets 加密配置在 zip 变换中还会被单独使用（APK 的 assets 条目、AAB 的 base/assets），
     * 因此单独暴露，避免调用方再复制一份判定逻辑。
     */
    fun assetsEncryptConfig(
        inputs: PostR8ConfigInputs,
        seed: Int,
    ): AssetsEncryptConfig? {
        if (!inputs.assetsEncryptEnabled.get() || inputs.assetsEncryptFilePatterns.get().isEmpty()) {
            return null
        }
        return AssetsEncryptConfig(
            seed = seed,
            filePatterns = inputs.assetsEncryptFilePatterns.get(),
            fogAssetsDescriptor = inputs.fogAssetsDescriptor.get(),
            rawAssetsHelper = inputs.rawAssetsHelperDescriptor.orNull,
        )
    }

    private fun buildDexPerturbConfig(inputs: PostR8ConfigInputs, seed: Int): DexPerturbationConfig? {
        if (!inputs.dexPerturbEnabled.get()) return null
        return DexPerturbationConfig(seed = seed, intensity = inputs.dexPerturbIntensity.get())
    }

    private fun buildControlFlowConfig(inputs: PostR8ConfigInputs, seed: Int): DexControlFlowConfig? {
        if (!inputs.controlFlowEnabled.get()) return null
        return DexControlFlowConfig(
            seed = seed,
            intensity = inputs.controlFlowIntensity.get(),
            excludeMethods = inputs.controlFlowExcludeMethods.get().map(::Regex),
            predicateTier = inputs.controlFlowPredicateTier.get(),
        )
    }

    private fun buildStringEncryptConfig(
        inputs: PostR8ConfigInputs,
        seed: Int,
        taskName: String,
        onWarning: (String) -> Unit,
    ): StringEncryptionConfig? {
        if (!inputs.stringEncryptEnabled.get()) return null
        val r8Mapping = inputs.r8MappingFile.orNull?.asFile?.takeIf { it.isFile }
        if (r8Mapping == null) {
            onWarning(
                "$taskName: stringEncrypt enabled but R8 mapping missing " +
                    "(minifyEnabled=false?); skip string encryption",
            )
            return null
        }
        val prefixes = inputs.projectPackagePrefixes.get()
        return StringEncryptionConfig(
            fogDescriptor = inputs.fogDescriptor.get(),
            key = StringEncryptor.deriveKey(seed),
            encryptableR8Types = StringEncryptConfigFactory.buildEncryptableR8Types(
                r8MappingFile = r8Mapping,
                projectPackagePrefixes = prefixes,
                excludeClassPatterns = inputs.stringEncryptExcludePatterns.get(),
            ),
            projectPackagePrefixes = prefixes,
            excludeClassPatterns = inputs.stringEncryptExcludePatterns.get(),
            keepStrings = inputs.stringEncryptKeepStrings.get().map(::Regex),
        )
    }

    private fun requireR8MappingFile(inputs: PostR8ConfigInputs, taskName: String): File? {
        val required = inputs.componentRenameEnabled.get() || inputs.viewRenameEnabled.get()
        if (!required) return null
        return inputs.r8MappingFile.orNull?.asFile?.takeIf { it.isFile }
            ?: error("$taskName: post-R8 rename requires the R8 mapping artifact")
    }

    private fun loadMappingJson(property: RegularFileProperty): RenameMapping? {
        val jsonFile = property.orNull?.asFile?.takeIf { it.isFile } ?: return null
        val mapping = RenameMapping.fromJson(jsonFile.readText())
        return mapping.takeIf { it.entries().isNotEmpty() }
    }
}
