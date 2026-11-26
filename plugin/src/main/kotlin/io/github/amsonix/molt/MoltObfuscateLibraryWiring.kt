package io.github.amsonix.molt

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.Variant
import io.github.amsonix.molt.internal.util.variantCapitalizedName
import org.gradle.api.Project
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.register

/** library 专属的产物变换接线：AAR transform 复用 app 侧已有的 mapping 与配置。 */
internal object MoltObfuscateLibraryWiring {

    fun wireAarTransform(
        project: Project,
        extension: MoltObfuscateExtension,
        variant: Variant,
        prepareTask: TaskProvider<MoltObfuscatePrepareMappingTask>,
        mergeTask: TaskProvider<MoltObfuscateMergeMappingTask>,
        r8Mapping: Provider<RegularFile>,
        seed: Int,
        identity: String,
        resourceKeepFiles: org.gradle.api.file.ConfigurableFileCollection,
        xmlRenameMapping: Provider<RegularFile>? = null,
    ) {
        if (!extension.enabled.get()) return
        val capitalized = variantCapitalizedName(variant.name)
        val settings = extension.resolveVariantSettings(variant.name)
        val transformTask = project.tasks.register<MoltObfuscateTransformAarTask>(
            "moltObfuscateTransformAar$capitalized",
        ) {
            dependsOn(prepareTask)
            if (settings.componentRenameEnabled || settings.viewRenameEnabled) {
                dependsOn(mergeTask)
            }
            description = "Transform AAR for ${variant.name} (library self-contained channel)"
            variantName.set(variant.name)
            this.identity.set(identity)
            this.seed.set(seed)
            componentRenameEnabled.set(settings.componentRenameEnabled)
            viewRenameEnabled.set(settings.viewRenameEnabled)
            componentMappingJson.set(prepareTask.flatMap { it.mappingJson })
            viewMappingJson.set(prepareTask.flatMap { it.viewMappingJson })
            r8MappingFile.set(r8Mapping)
            if (settings.componentRenameEnabled || settings.viewRenameEnabled) {
                mergedMappingFile.set(mergeTask.flatMap { it.outputMapping })
            }
            axmlStrictMode.set(extension.axmlStrictMode)
            projectPackagePrefixes.set(extension.projectPackagePrefixes)
            excludeResXmlEntryPatterns.set(extension.viewRename.excludeResXmlEntryPatterns)
            assetsProtectEnabled.set(settings.assetsProtectEnabled)
            assetsProtectFilePatterns.set(extension.assetsProtect.filePatterns)
            assetsProtectJunkFileCount.set(extension.assetsProtect.junkFileCount)
            assetsProtectExcludePatterns.set(extension.assetsProtect.excludePatterns)
            stringEncryptEnabled.set(extension.stringEncrypt.enabled)
            stringEncryptExcludePatterns.set(extension.stringEncrypt.excludePatterns)
            stringEncryptKeepStrings.set(extension.stringEncrypt.keepStrings)
            fogDescriptor.set(
                io.github.amsonix.molt.internal.bundle.DexStringEncryptor.fogDescriptor(identity, seed),
            )
            dexPerturbEnabled.set(extension.dexPerturb.enabled)
            dexPerturbIntensity.set(extension.dexPerturb.intensity)
            if (xmlRenameMapping != null) xmlRenameMappingFile.set(xmlRenameMapping)
            verifyAarKeep.set(extension.verifyAarKeep)
            failOnMissingAarKeep.set(extension.failOnMissingAarKeep)
            failOnEmptyArtifactVerifyBaseline.set(extension.failOnEmptyArtifactVerifyBaseline)
            useFirebaseArtifactVerifyBaseline.set(extension.useFirebaseArtifactVerifyBaseline)
            // 库侧 AAR 资源名混淆不提供：AAR 的 res/**/*.xml 保存的是符号名，其有效性要到
            // 消费方 aapt2 link 时才检验；逐模块改名无法保证跨模块引用一致（library 引用了
            // 依赖模块的资源时必然悬空）。资源名混淆只在最终 app 的 resources.arsc 阶段做。
            resourceNameObfuscateEnabled.set(false)
            this.resourceKeepFiles.from(resourceKeepFiles)
            assetsEncryptEnabled.set(settings.assetsEncryptEnabled)
            assetsEncryptFilePatterns.set(extension.assetsEncrypt.filePatterns)
            fogAssetsDescriptor.set(
                io.github.amsonix.molt.internal.bundle.FogAssetsSource.fogAssetsDescriptor(identity, seed),
            )
            mappingOutputDirectory.set(
                extension.outputRoot.map { root -> root.dir(variant.name).dir("aar-mapping") },
            )
        }
        variant.artifacts.use(transformTask)
            .wiredWithFiles(
                MoltObfuscateTransformAarTask::inputAar,
                MoltObfuscateTransformAarTask::outputAar,
            )
            .toTransform(SingleArtifact.AAR)
    }
}
