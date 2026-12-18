package io.github.amsonix.molt
import io.github.amsonix.molt.internal.transform.StringEncryptor


import io.github.amsonix.molt.internal.util.MoltOutputPaths

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.artifact.ArtifactTransformationRequest
import com.android.build.api.dsl.SdkComponents
import com.android.build.api.variant.ApplicationVariant
import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ScopedArtifacts
import com.android.build.api.variant.Variant
import io.github.amsonix.molt.internal.bundle.MoltObfuscateApkListingSeed
import io.github.amsonix.molt.internal.junk.ResolvedJunkConfig
import io.github.amsonix.molt.internal.util.CrashlyticsMappingUploadWiring
import io.github.amsonix.molt.internal.bundle.VariantSigningConfig
import io.github.amsonix.molt.internal.util.Aapt2ExecutableResolver
import io.github.amsonix.molt.internal.util.AgpToolchainCompatibility
import io.github.amsonix.molt.internal.util.KeepXmlDiscovery
import io.github.amsonix.molt.internal.util.MoltObfuscateDefaults
import io.github.amsonix.molt.internal.util.requireValidObfuscationMode
import io.github.amsonix.molt.internal.util.variantCapitalizedName
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.register
import java.io.File

/** variant 级任务注册：资源 overlay、APK/AAB Transform、keep 收集。 */
internal object MoltObfuscateVariantWiring {

    data class VariantTasks(
        val junkTask: TaskProvider<MoltObfuscateJunkCodeTask>,
        val resourceTask: TaskProvider<MoltObfuscateResourcesTask>,
    )

    /**
     * DSL [DexControlFlowExtension.flatten] is authoritative unless the internal CI property
     * `molt.dexControlFlow.flatten` is explicitly supplied, in which case it overrides.
     */
    internal fun resolveControlFlowFlattenEnabled(
        project: Project,
        extension: DexControlFlowExtension,
    ): Provider<Boolean> =
        project.providers.gradleProperty("molt.dexControlFlow.flatten")
            .map { it.toBoolean() }
            .orElse(extension.flatten)

    fun registerPrepareMappingTask(
        project: Project,
        extension: MoltObfuscateExtension,
        variantName: String,
        seed: Int,
    ): TaskProvider<MoltObfuscatePrepareMappingTask> {
        val capitalized = variantCapitalizedName(variantName)
        val variantSettings = extension.resolveVariantSettings(variantName)
        return project.tasks.register(
            "moltObfuscatePrepareMapping$capitalized",
            MoltObfuscatePrepareMappingTask::class.java,
        ) {
            description = "Prepare component and view rename mapping for $variantName"
            this.variantName.set(variantName)
            this.seed.set(seed)
            excludePatterns.set(extension.componentRename.excludePatterns)
            viewRenameEnabled.set(variantSettings.viewRenameEnabled)
            viewExcludePatterns.set(extension.viewRename.excludePatterns)
            mappingJson.set(extension.outputRoot.map { dir -> dir.file("$variantName/component-mapping.json") })
            mappingReport.set(extension.outputRoot.map { dir -> dir.file("$variantName/component-mapping.txt") })
            viewMappingJson.set(extension.outputRoot.map { dir -> dir.file("$variantName/view-mapping.json") })
            viewMappingReport.set(extension.outputRoot.map { dir -> dir.file("$variantName/view-mapping.txt") })
        }
    }

    fun wirePrepareMapping(
        project: Project,
        extension: MoltObfuscateExtension,
        variant: Variant,
        prepareTask: TaskProvider<MoltObfuscatePrepareMappingTask>,
        r8Mapping: Provider<RegularFile>,
    ): TaskProvider<MoltObfuscateMergeMappingTask> {
        val capitalized = variantCapitalizedName(variant.name)
        val variantSettings = extension.resolveVariantSettings(variant.name)
        val mergeTask = project.tasks.register<MoltObfuscateMergeMappingTask>(
            "moltObfuscateMergeMapping$capitalized",
        ) {
            description = "Merge R8 mapping with molt view/component renames"
            dependsOn(prepareTask)
            componentMappingJson.set(prepareTask.flatMap { prepared -> prepared.mappingJson })
            viewMappingJson.set(prepareTask.flatMap { prepared -> prepared.viewMappingJson })
            componentRenameEnabled.set(variantSettings.componentRenameEnabled)
            viewRenameEnabled.set(variantSettings.viewRenameEnabled)
            inputR8Mapping.set(r8Mapping)
            outputMapping.set(
                project.layout.buildDirectory.file(
                    "outputs/mapping/${variant.name}/${MoltOutputPaths.MAPPING_FILE}",
                ),
            )
            legacyOutputMapping.set(
                project.layout.buildDirectory.file(
                    "outputs/mapping/${variant.name}/${MoltOutputPaths.LEGACY_MAPPING_FILE}",
                ),
            )
        }
        mergeTask.configure {
            onlyIf {
                componentRenameEnabled.get() ||
                    viewRenameEnabled.get() ||
                    inputR8Mapping.isPresent
            }
        }
        project.tasks.matching { task ->
            task.name == "minify${capitalized}WithR8"
        }.configureEach {
            finalizedBy(mergeTask)
        }
        CrashlyticsMappingUploadWiring.wire(
            project = project,
            hookEnabled = extension.hookCrashlyticsMappingUpload.get(),
            failOnHookFailure = extension.failOnCrashlyticsHookFailure.get(),
            uploadTaskName = "uploadCrashlyticsMappingFile$capitalized",
            mergeTask = mergeTask,
        )
        return mergeTask
    }

    fun registerVariant(
        project: Project,
        extension: MoltObfuscateExtension,
        variant: Variant,
        variantName: String,
        /** identity：app = applicationId；library = namespace（未来接线）。 */
        variantIdentity: String,
        seed: Int,
        inputResDirsProvider: Provider<out Iterable<File>>,
        registerApplicationOutputs: (VariantTasks) -> Unit = {},
    ) {
        if (!extension.enabled.get()) return
        val capitalized = variantCapitalizedName(variantName)
        val junkConfig = extension.resolveJunkConfig(variantName, variantIdentity)
        val variantSettings = extension.resolveVariantSettings(variantName)

        // P3 ASM CFF：只作用于 app 的 project classes；必须在 R8/D8 之前。
        if (variant is ApplicationVariant && extension.cff.enabled.getOrElse(false)) {
            val cffTask = project.tasks.register<MoltObfuscateCffTask>("moltObfuscateCff$capitalized") {
                cffEnabled.set(true)
                includeClasses.set(extension.cff.includeClasses)
                // 显式列表为空时用工程包做前缀覆盖：真实项目不必逐个列举业务类，
                // 否则这一功能在默认配置下等于不存在。
                includePackages.set(
                    extension.cff.includeClasses.map { explicit ->
                        if (explicit.isNotEmpty()) {
                            emptyList()
                        } else {
                            extension.projectPackagePrefixes.get().map { prefix ->
                                prefix.trimEnd('.').replace('.', '/') + "/"
                            }
                        }
                    },
                )
                // 自动覆盖会扫进 molt 自己生成的 junk / fog / fogassets 包；平坦化垃圾
                // 代码或加解密 helper 零收益，还会白耗预算与构建时间，必须排除。
                excludePackages.set(
                    extension.cff.includeClasses.map { explicit ->
                        if (explicit.isNotEmpty()) {
                            emptyList()
                        } else {
                            io.github.amsonix.molt.internal.util.MoltObfuscateDefaults
                                .cffAutoExcludedPackages(variantIdentity)
                        }
                    },
                )
                excludeMethods.set(extension.cff.excludeMethods)
                maxInstructions.set(extension.cff.maxInstructions)
                maxBlocks.set(extension.cff.maxBlocks)
                skipLoops.set(extension.cff.skipLoops)
                maxFlattenedMethods.set(extension.cff.maxFlattenedMethods)
                priorityClasses.set(extension.cff.priorityClasses)
                priorityPackages.set(extension.cff.priorityPackages)
                flattenedClassesFile.set(
                    project.layout.buildDirectory.file("intermediates/molt-cff/$variantName/flattened-classes.txt"),
                )
                outputJar.set(
                    project.layout.buildDirectory.file("intermediates/molt-cff/$variantName/classes.jar"),
                )
            }
            variant.artifacts.forScope(ScopedArtifacts.Scope.PROJECT)
                .use(cffTask)
                .toTransform(
                    ScopedArtifact.CLASSES,
                    { task -> task.inputJars },
                    { task -> task.inputDirs },
                    { task -> task.outputJar },
                )
            // 自动 keep：只保成员、允许改名，避免 R8 把状态机内联/删掉。
            val keepFile = project.layout.buildDirectory
                .file("generated/cff/$variantName/cff-keep.pro").get().asFile
            keepFile.parentFile.mkdirs()
            keepFile.writeText(
                buildString {
                    appendLine("# generated by molt cff; do not edit")
                    // 自动包覆盖模式下，配置期无法知道哪些类会被处理；写包通配符会
                    // keep 过宽、削弱 R8 剪裁。因此自动模式不生成精确 keep——代价是
                    // R8 可能内联部分状态机（已知限制，见 docs/releases/1.6.0.zh-CN.md）。
                    extension.cff.includeClasses.get().forEach { internalName ->
                        appendLine(
                            "-keep,allowobfuscation class " +
                                internalName.replace('/', '.') + " { *; }",
                        )
                    }
                },
            )
            variant.proguardFiles.add(project.layout.file(project.provider { keepFile }))
        }

        // 字符串加密迁移到 class 层（R8 前）：让 R8 把新增的 Fog.d method reference
        // 一起纳入 dex 拆分，从根本上避免 post-R8 阶段的 method_ids 65535 溢出。
        // Scope.ALL 覆盖依赖库 class；不在 projectPackagePrefixes 内的直接原样透传。
        // 字符串加密主密钥：与 seed 解耦（seed 默认 applicationId.hashCode() 是公开的）。
        // 未配置时每次构建随机生成；要可复现请显式设置 stringEncrypt.key。
        val stringEncryptKeyHex = if (variantSettings.stringEncryptEnabled) {
            extension.stringEncrypt.key.orNull?.lowercase()
                ?: io.github.amsonix.molt.internal.transform.StringEncryptor.randomKeyHex().also {
                    project.logger.warn(
                        "molt: stringEncrypt.key 未设置——本次构建随机生成 128-bit 字符串加密主密钥" +
                            "（产物不可复现）；CI 请显式固定 stringEncrypt.key",
                    )
                }
        } else {
            null
        }
        if (variant is ApplicationVariant && variantSettings.stringEncryptEnabled) {
            val strEncTask = project.tasks.register<MoltObfuscateStringEncryptTask>(
                "moltObfuscateStringEncrypt$capitalized",
            ) {
                this.seed.set(seed)
                keyHex.set(stringEncryptKeyHex)
                fogDescriptor.set(
                    io.github.amsonix.molt.internal.transform.StringEncryptor
                        .fogDescriptor(variantIdentity, seed),
                )
                projectPackagePrefixes.set(extension.projectPackagePrefixes)
                excludeClassPatterns.set(extension.stringEncrypt.excludePatterns)
                keepStrings.set(extension.stringEncrypt.keepStrings)
                perSitePatterns.set(extension.stringEncrypt.perSitePatterns)
                decryptVariants.set(extension.stringEncrypt.decryptVariants)
                outputJar.set(
                    project.layout.buildDirectory.file("intermediates/molt-strenc/$variantName/classes.jar"),
                )
                plaintextDigestManifest.set(
                    project.layout.buildDirectory.file(
                        "intermediates/molt-strenc/$variantName/plaintext-digests.txt",
                    ),
                )
            }
            variant.artifacts.forScope(ScopedArtifacts.Scope.ALL)
                .use(strEncTask)
                .toTransform(
                    ScopedArtifact.CLASSES,
                    { task -> task.inputJars },
                    { task -> task.inputDirs },
                    { task -> task.outputJar },
                )
        }

        val junkTask = project.tasks.register<MoltObfuscateJunkCodeTask>("moltObfuscateJunkCode$capitalized") {
            enabled = junkConfig.enabled
            this.seed.set(seed)
            classCount.set(junkConfig.classCount)
            packageCount.set(junkConfig.packageCount)
            methodsPerClass.set(junkConfig.methodsPerClass)
            activityCountPerPackage.set(junkConfig.activityCountPerPackage)
            excludeActivityJavaFile.set(junkConfig.excludeActivityJavaFile)
            resPrefix.set(junkConfig.resPrefix)
            namespace.set(variant.namespace)
            packagePrefix.set(junkConfig.packagePrefix)
            outputDirectory.set(project.layout.buildDirectory.dir("generated/${MoltOutputPaths.ROOT}/$variantName/junk"))
        }

        if (variantSettings.stringEncryptEnabled) {
            val fogTask = project.tasks.register<MoltObfuscateGenerateFogTask>(
                "moltObfuscateGenerateFog$capitalized",
            ) {
                this.seed.set(seed)
                applicationId.set(variantIdentity)
                decryptVariants.set(extension.stringEncrypt.decryptVariants)
                outputDirectory.set(
                    project.layout.buildDirectory.dir("generated/${MoltOutputPaths.ROOT}/$variantName/fog"),
                )
            }
            variant.sources.java?.addGeneratedSourceDirectory(fogTask) { task ->
                project.objects.directoryProperty().value(task.outputDirectory.dir("java"))
            }
        }

        if (variantSettings.assetsEncryptEnabled) {
            val fogAssetsTask = project.tasks.register<MoltObfuscateGenerateFogAssetsTask>(
                "moltObfuscateGenerateFogAssets$capitalized",
            ) {
                this.seed.set(seed)
                applicationId.set(variantIdentity)
                filePatterns.set(extension.assetsEncrypt.filePatterns)
                mediaExtensions.set(
                    io.github.amsonix.molt.internal.bundle.ZipAssetEncryptor.AAPT_NO_COMPRESS_EXTENSIONS.toList(),
                )
                rawAssetsEnabled.set(extension.assetsEncrypt.includeRawResources)
                outputDirectory.set(
                    project.layout.buildDirectory.dir("generated/${MoltOutputPaths.ROOT}/$variantName/fogassets"),
                )
            }
            variant.sources.java?.addGeneratedSourceDirectory(fogAssetsTask) { task ->
                project.objects.directoryProperty().value(task.outputDirectory.dir("java"))
            }
            val mergeManifestTask = project.tasks.register<MoltObfuscateMergeFogAssetsManifestTask>(
                "moltObfuscateMergeFogAssetsManifest$capitalized",
            ) {
                providerSnippet.set(
                    io.github.amsonix.molt.internal.bundle.FogAssetsSource
                        .manifestSnippet(variantIdentity, seed),
                )
            }
            variant.artifacts.use(mergeManifestTask)
                .wiredWithFiles(
                    { task -> task.mergedManifest },
                    { task -> task.updatedManifest },
                )
                .toTransform(SingleArtifact.MERGED_MANIFEST)
        }

        if (junkConfig.enabled && junkConfig.mergeJunkManifest && junkConfig.activityCountPerPackage > 0) {
            val mergeManifestTask =
                project.tasks.register<MoltObfuscateMergeJunkManifestTask>(
                    "moltObfuscateMergeJunkManifest$capitalized",
                ) {
                    dependsOn(junkTask)
                    failOnMergeFailure.set(extension.failOnJunkManifestMergeFailure)
                    junkManifestFile.set(junkTask.flatMap { it.outputDirectory.file("AndroidManifest.xml") })
                }
            variant.artifacts.use(mergeManifestTask)
                .wiredWithFiles(
                    { task -> task.mergedManifest },
                    { task -> task.updatedManifest },
                )
                .toTransform(SingleArtifact.MERGED_MANIFEST)
        }

        val (resourceKeepFiles, resourceShrinkTask) = wireVariantKeepFiles(
            project,
            extension,
            variantName,
            capitalized,
        )

        val resourceSettings = extension.resolveResourceObfuscateSettings(variantName)

        val resourceTask = project.tasks.register<MoltObfuscateResourcesTask>("moltObfuscateResources$capitalized") {
            enabled = variantSettings.resourceObfuscateEnabled
            resourceShrinkTask?.let { dependsOn(it) }
            this.seed.set(seed)
            applicationId.set(variantIdentity)
            this.variantName.set(variantName)
            injectXmlJunk.set(resourceSettings.injectXmlJunk)
            imageAntiDetect.set(resourceSettings.imageAntiDetect)
            imageMicroCompress.set(extension.resourceObfuscate.imageMicroCompress)
            imagePngMicroCompress.set(resourceSettings.imagePngMicroCompress)
            imageJpegMicroCompress.set(resourceSettings.imageJpegMicroCompress)
            imageMicroCompressQuality.set(extension.resourceObfuscate.imageMicroCompressQuality)
            imageJpegMetadataMode.set(extension.resourceObfuscate.imageJpegMetadataMode)
            imagePngExtraChunks.set(extension.resourceObfuscate.imagePngExtraChunks)
            imagePerceptualNoise.set(extension.resourceObfuscate.imagePerceptualNoise)
            imageMarkerPrefix.set(extension.resourceObfuscate.imageMarkerPrefix)
            verifyImageAntiDetect.set(extension.resourceObfuscate.verifyImageAntiDetect)
            failOnUnchangedImageAntiDetect.set(extension.resourceObfuscate.failOnUnchangedImageAntiDetect)
            failOnSkippedUnsupportedImageAntiDetect.set(
                extension.resourceObfuscate.failOnSkippedUnsupportedImageAntiDetect,
            )
            overlayParallelism.set(extension.resourceObfuscate.overlayParallelism)
            maxWebpExtendedSkipRatio.set(extension.resourceObfuscate.maxWebpExtendedSkipRatio)
            incrementalOverlay.set(resourceSettings.incrementalOverlay)
            keepXmlFiles.from(resourceKeepFiles)
            this.inputResDirs.from(inputResDirsProvider)
            outputDirectory.set(project.layout.buildDirectory.dir("generated/${MoltOutputPaths.ROOT}/$variantName/res"))
            overlayCacheDirectory.set(
                project.layout.buildDirectory.dir("${MoltOutputPaths.ROOT}/$variantName/res-overlay-cache"),
            )
            imageAntiDetectReport.set(
                project.layout.buildDirectory.file("${MoltOutputPaths.ROOT}/$variantName/image-anti-detect-report.txt"),
            )
        }

        addGeneratedSources(
            project,
            variant,
            VariantTasks(junkTask, resourceTask),
            junkConfig,
            variantSettings.resourceObfuscateEnabled,
        )

        registerApplicationOutputs(VariantTasks(junkTask = junkTask, resourceTask = resourceTask))
    }

    /** app / library 共用：把 junk 与资源 overlay 产物注册为 variant 的 generated source dir。 */
    fun addGeneratedSources(
        project: Project,
        variant: Variant,
        tasks: VariantTasks,
        junkConfig: ResolvedJunkConfig,
        resourceObfuscateEnabled: Boolean,
    ) {
        if (!junkConfig.enabled && !resourceObfuscateEnabled) return
        variant.sources.java?.addGeneratedSourceDirectory(tasks.junkTask) { task ->
            project.objects.directoryProperty().value(task.outputDirectory.dir("java"))
        }
        if (junkConfig.activityCountPerPackage > 0) {
            variant.sources.res?.addGeneratedSourceDirectory(tasks.junkTask) { task ->
                project.objects.directoryProperty().value(task.outputDirectory.dir("res"))
            }
        }
        variant.sources.res?.addGeneratedSourceDirectory(
            tasks.resourceTask,
            MoltObfuscateResourcesTask::outputDirectory,
        )
    }

    fun wireBundleAndApkTransforms(
        project: Project,
        extension: MoltObfuscateExtension,
        variant: ApplicationVariant,
        prepareTask: TaskProvider<MoltObfuscatePrepareMappingTask>,
        mergeTask: TaskProvider<MoltObfuscateMergeMappingTask>,
        r8Mapping: Provider<RegularFile>,
        sdkComponents: SdkComponents,
        resolveProjectPackagePrefixes: (String) -> List<String>,
    ) {
        if (!extension.enabled.get()) return
        if (!extension.enabledBuildTypes.get().contains(variant.buildType)) return

        val capitalized = variantCapitalizedName(variant.name)
        val signing = VariantSigningConfig.fromBuildType(project, variant.buildType)
        val mappingDir = extension.outputRoot.map { dir ->
            dir.dir(variant.name).dir("bundle-resource")
        }
        val apkMappingDir = extension.outputRoot.map { dir ->
            dir.dir(variant.name).dir("apk-resource")
        }
        val defaultBaselineProf = project.layout.projectDirectory.file(
            "src/${variant.name}/generated/baselineProfiles/baseline-prof.txt",
        )
        val seedValue = extension.resolveSeed(variant.name, variant.applicationId.get())
        val variantSettings = extension.resolveVariantSettings(variant.name)

        val (variantKeepFiles, shrinkGenerateTask) = wireVariantKeepFiles(
            project,
            extension,
            variant.name,
            capitalized,
        )

        if (variantSettings.bundleResourceObfuscateEnabled ||
            variantSettings.stringEncryptEnabled ||
            variantSettings.assetsProtectEnabled
        ) {
            val agpVersion = AgpToolchainCompatibility.readAgpVersion()
            if (agpVersion != null &&
                !AgpToolchainCompatibility.isAgpAtLeast(
                    agpVersion,
                    AgpToolchainCompatibility.MIN_AGP_FOR_BUNDLE_TRANSFORM,
                )
            ) {
                project.logger.warn(
                    "molt: AAB resource transform (bundleResourceObfuscate.enabled) is probed on " +
                        "AGP ${AgpToolchainCompatibility.MIN_AGP_FOR_BUNDLE_TRANSFORM}+; " +
                        "current=$agpVersion — bundle transform may fail",
                )
            }
            val bundleTask = project.tasks.register<MoltObfuscateTransformBundleTask>(
                "moltObfuscateTransformBundle$capitalized",
            ) {
                dependsOn(prepareTask)
                if (variantSettings.componentRenameEnabled || variantSettings.viewRenameEnabled) {
                    dependsOn(mergeTask)
                }
                shrinkGenerateTask?.let { dependsOn(it) }
                variantName.set(variant.name)
                obfuscationMode.set(
                    extension.bundleResourceObfuscate.obfuscationMode.map(::requireValidObfuscationMode),
                )
                projectPackagePrefixes.set(resolveProjectPackagePrefixes(variant.applicationId.get()))
                keepXmlFiles.from(variantKeepFiles)
                androidBootClasspath.from(sdkComponents.bootClasspath)
                allowUnsignedOutput.set(extension.allowUnsignedOutput)
                axmlStrictMode.set(extension.axmlStrictMode)
                verifyBundleKeep.set(variantSettings.verifyBundleKeep)
                failOnMissingBundleKeep.set(extension.failOnMissingBundleKeep)
                useFirebaseArtifactVerifyBaseline.set(extension.useFirebaseArtifactVerifyBaseline)
                failOnEmptyArtifactVerifyBaseline.set(extension.failOnEmptyArtifactVerifyBaseline)
                mappingOutputDirectory.set(mappingDir)
                wireIncrementalMappingInputs(
                    project = project,
                    collection = incrementalMappingFiles,
                    extension = extension,
                    defaultMappingFile = mappingDir.map { dir -> dir.file("resources-mapping.txt") },
                    legacyDefaultMappingFile = extension.outputRoot.map { dir ->
                        MoltOutputPaths.legacyOf(dir.asFile, "${variant.name}/bundle-resource/resources-mapping.txt")
                    },
                )
                imageAntiDetectBundleFallback.set(
                    extension.resourceObfuscate.imageAntiDetect.get()
                        && extension.resourceObfuscate.imageAntiDetectBundleFallback.get(),
                )
                imagePerceptualNoise.set(extension.resourceObfuscate.imagePerceptualNoise)
                metadataScope.set("${variant.applicationId.get()}/${variant.name}")
                bundleImageSeed.set(seedValue)
                verifyBundleImageAntiDetect.set(extension.resourceObfuscate.verifyBundleImageAntiDetect)
                failOnBundleImageAntiDetectFailure.set(
                    extension.resourceObfuscate.failOnBundleImageAntiDetectFailure,
                )
                imageAntiDetectReport.set(
                    project.layout.buildDirectory.file(
                        "${MoltOutputPaths.ROOT}/${variant.name}/image-anti-detect-report.txt",
                    ),
                )
                imageAntiDetectReportOutput.set(
                    project.layout.buildDirectory.file(
                        "${MoltOutputPaths.ROOT}/${variant.name}/bundle-image-anti-detect-report.txt",
                    ),
                )
                excludeResXmlEntryPatterns.set(extension.viewRename.excludeResXmlEntryPatterns)
                viewRenameEnabled.set(variantSettings.viewRenameEnabled)
                viewMappingJson.set(prepareTask.flatMap { prepared -> prepared.viewMappingJson })
                componentRenameEnabled.set(variantSettings.componentRenameEnabled)
                componentMappingJson.set(prepareTask.flatMap { prepared -> prepared.mappingJson })
                r8MappingFile.set(r8Mapping)
                syncBaselineProfile.set(extension.syncBaselineProfile)
                failOnBaselineProfileSyncFailure.set(extension.failOnBaselineProfileSyncFailure)
                wireBaselineProfileHumanReadableIfPresent(
                    baselineProfileHumanReadable,
                    extension,
                    defaultBaselineProf,
                )
                if (variantSettings.componentRenameEnabled || variantSettings.viewRenameEnabled) {
                    mergedObfuscationMapping.set(mergeTask.flatMap { merged -> merged.outputMapping })
                }
                stringEncryptManifest.set(
                    project.layout.buildDirectory.file(
                        "intermediates/molt-strenc/${variant.name}/plaintext-digests.txt",
                    ),
                )
                stringEncryptEnabled.set(variantSettings.stringEncryptEnabled)
                failOnConstantValueLeak.set(
                    project.providers.gradleProperty("molt.failOnConstantValueLeak")
                        .map { it.toBoolean() }
                        .orElse(false),
                )
                stringEncryptGate.set(
                    if (project.providers.gradleProperty("molt.failOnConstantValueLeak")
                            .orNull?.toBoolean() == true
                    ) {
                        "fail"
                    } else {
                        extension.stringEncrypt.leakGate.get()
                    },
                )
                stringEncryptExcludePatterns.set(extension.stringEncrypt.excludePatterns)
                stringEncryptKeepStrings.set(extension.stringEncrypt.keepStrings)
                fogDescriptor.set(
                    io.github.amsonix.molt.internal.transform.StringEncryptor
                        .fogDescriptor(variant.applicationId.get(), seedValue),
                )
                assetsProtectEnabled.set(variantSettings.assetsProtectEnabled)
                assetsProtectFilePatterns.set(extension.assetsProtect.filePatterns)
                assetsProtectJunkFileCount.set(extension.assetsProtect.junkFileCount)
                assetsProtectExcludePatterns.set(extension.assetsProtect.excludePatterns)
                controlFlowEnabled.set(extension.dexControlFlow.enabled)
                controlFlowIntensity.set(extension.dexControlFlow.intensity)
                controlFlowPredicateTier.set(extension.dexControlFlow.predicateTier)
                controlFlowFlattenEnabled.set(
                    resolveControlFlowFlattenEnabled(project, extension.dexControlFlow),
                )
                controlFlowExcludeMethods.set(extension.dexControlFlow.excludeMethods)
                r8ConfigAnalysisFail.set(
                    project.providers.gradleProperty("molt.r8ConfigAnalysis.fail")
                        .map { value -> value.toBoolean() }
                        .orElse(false),
                )
                obfuscateAttrNames.set(extension.obfuscateAttrNames)
                expectedCertificateSha256.set(extension.expectedCertificateSha256)
                assetsEncryptEnabled.set(variantSettings.assetsEncryptEnabled)
                assetsEncryptFilePatterns.set(extension.assetsEncrypt.filePatterns)
                fogAssetsDescriptor.set(
                    io.github.amsonix.molt.internal.bundle.FogAssetsSource
                        .fogAssetsDescriptor(variant.applicationId.get(), seedValue),
                )
                // res/raw 加密开启时才给出 helper 描述符；否则为 null，调用点保持原样。
                if (extension.assetsEncrypt.includeRawResources.getOrElse(false)) {
                    rawAssetsHelperDescriptor.set(
                        io.github.amsonix.molt.internal.bundle.RawAssetsSource.descriptor(
                            io.github.amsonix.molt.internal.bundle.FogAssetsSource
                                .fogAssetsPackagePrefix(variant.applicationId.get()),
                        ),
                    )
                }
                signing.storeFile?.let(signingStoreFile::set)
                signingStorePassword.set(signing.storePassword.orEmpty())
                signingKeyAlias.set(signing.keyAlias.orEmpty())
                signingKeyPassword.set(signing.keyPassword.orEmpty())
            }
            variant.artifacts.use(bundleTask)
                .wiredWithFiles(
                    MoltObfuscateTransformBundleTask::inputBundle,
                    MoltObfuscateTransformBundleTask::outputBundle,
                )
                .toTransform(SingleArtifact.BUNDLE)
        }

        if (variantSettings.obfuscateApk ||
            variantSettings.stringEncryptEnabled ||
            variantSettings.assetsProtectEnabled
        ) {
            MoltObfuscateApkListingSeed.seedIfAbsent(project, variant)
            val apkTask = project.tasks.register<MoltObfuscateTransformApkTask>(
                "moltObfuscateTransformApk$capitalized",
            ) {
                dependsOn(prepareTask)
                androidBootClasspath.from(sdkComponents.bootClasspath)
                stringEncryptManifest.set(
                    project.layout.buildDirectory.file(
                        "intermediates/molt-strenc/${variant.name}/plaintext-digests.txt",
                    ),
                )
                // ConstantValue 通道的产物级门禁：默认关，CI/回归夹具用
                // `molt.failOnConstantValueLeak=true` 打开（见 sample/gradle.properties）。
                failOnConstantValueLeak.set(
                    project.providers.gradleProperty("molt.failOnConstantValueLeak")
                        .map { it.toBoolean() }
                        .orElse(false),
                )
                stringEncryptGate.set(
                    if (project.providers.gradleProperty("molt.failOnConstantValueLeak")
                            .orNull?.toBoolean() == true
                    ) {
                        "fail"
                    } else {
                        extension.stringEncrypt.leakGate.get()
                    },
                )
                if (variantSettings.componentRenameEnabled || variantSettings.viewRenameEnabled) {
                    dependsOn(mergeTask)
                }
                shrinkGenerateTask?.let { dependsOn(it) }
                seed.set(seedValue)
                obfuscationMode.set(
                    extension.bundleResourceObfuscate.obfuscationMode.map(::requireValidObfuscationMode),
                )
                projectPackagePrefixes.set(resolveProjectPackagePrefixes(variant.applicationId.get()))
                keepXmlFiles.from(variantKeepFiles)
                verifyApkKeep.set(variantSettings.verifyApkKeep)
                failOnMissingApkKeep.set(extension.failOnMissingApkKeep)
                useFirebaseArtifactVerifyBaseline.set(extension.useFirebaseArtifactVerifyBaseline)
                failOnEmptyArtifactVerifyBaseline.set(extension.failOnEmptyArtifactVerifyBaseline)
                imageAntiDetectApkFallback.set(
                    extension.resourceObfuscate.imageAntiDetect.get()
                        && extension.resourceObfuscate.imageAntiDetectApkFallback.get(),
                )
                imagePerceptualNoise.set(extension.resourceObfuscate.imagePerceptualNoise)
                metadataScope.set("${variant.applicationId.get()}/${variant.name}")
                verifyApkImageAntiDetect.set(extension.resourceObfuscate.verifyApkImageAntiDetect)
                failOnApkImageAntiDetectFailure.set(extension.resourceObfuscate.failOnApkImageAntiDetectFailure)
                imageAntiDetectReport.set(
                    project.layout.buildDirectory.file(
                        "${MoltOutputPaths.ROOT}/${variant.name}/image-anti-detect-report.txt",
                    ),
                )
                imageAntiDetectReportOutput.set(
                    project.layout.buildDirectory.file(
                        "${MoltOutputPaths.ROOT}/${variant.name}/apk-image-anti-detect-report.txt",
                    ),
                )
                allowUnsignedOutput.set(extension.allowUnsignedOutput)
                axmlStrictMode.set(extension.axmlStrictMode)
                excludeResXmlEntryPatterns.set(extension.viewRename.excludeResXmlEntryPatterns)
                viewRenameEnabled.set(variantSettings.viewRenameEnabled)
                viewMappingJson.set(prepareTask.flatMap { prepared -> prepared.viewMappingJson })
                componentRenameEnabled.set(variantSettings.componentRenameEnabled)
                componentMappingJson.set(prepareTask.flatMap { prepared -> prepared.mappingJson })
                r8MappingFile.set(r8Mapping)
                syncBaselineProfile.set(extension.syncBaselineProfile)
                failOnBaselineProfileSyncFailure.set(extension.failOnBaselineProfileSyncFailure)
                wireBaselineProfileHumanReadableIfPresent(
                    baselineProfileHumanReadable,
                    extension,
                    defaultBaselineProf,
                )
                if (variantSettings.componentRenameEnabled || variantSettings.viewRenameEnabled) {
                    mergedObfuscationMapping.set(mergeTask.flatMap { merged -> merged.outputMapping })
                }
                stringEncryptEnabled.set(variantSettings.stringEncryptEnabled)
                stringEncryptExcludePatterns.set(extension.stringEncrypt.excludePatterns)
                stringEncryptKeepStrings.set(extension.stringEncrypt.keepStrings)
                fogDescriptor.set(
                    io.github.amsonix.molt.internal.transform.StringEncryptor
                        .fogDescriptor(variant.applicationId.get(), seedValue),
                )
                assetsProtectEnabled.set(variantSettings.assetsProtectEnabled)
                assetsProtectFilePatterns.set(extension.assetsProtect.filePatterns)
                assetsProtectJunkFileCount.set(extension.assetsProtect.junkFileCount)
                assetsProtectExcludePatterns.set(extension.assetsProtect.excludePatterns)
                controlFlowEnabled.set(extension.dexControlFlow.enabled)
                controlFlowIntensity.set(extension.dexControlFlow.intensity)
                controlFlowPredicateTier.set(extension.dexControlFlow.predicateTier)
                controlFlowFlattenEnabled.set(
                    resolveControlFlowFlattenEnabled(project, extension.dexControlFlow),
                )
                controlFlowExcludeMethods.set(extension.dexControlFlow.excludeMethods)
                r8ConfigAnalysisFail.set(
                    project.providers.gradleProperty("molt.r8ConfigAnalysis.fail")
                        .map { value -> value.toBoolean() }
                        .orElse(false),
                )
                obfuscateAttrNames.set(extension.obfuscateAttrNames)
                expectedCertificateSha256.set(extension.expectedCertificateSha256)
                assetsEncryptEnabled.set(variantSettings.assetsEncryptEnabled)
                assetsEncryptFilePatterns.set(extension.assetsEncrypt.filePatterns)
                fogAssetsDescriptor.set(
                    io.github.amsonix.molt.internal.bundle.FogAssetsSource
                        .fogAssetsDescriptor(variant.applicationId.get(), seedValue),
                )
                // res/raw 加密开启时才给出 helper 描述符；否则为 null，调用点保持原样。
                if (extension.assetsEncrypt.includeRawResources.getOrElse(false)) {
                    rawAssetsHelperDescriptor.set(
                        io.github.amsonix.molt.internal.bundle.RawAssetsSource.descriptor(
                            io.github.amsonix.molt.internal.bundle.FogAssetsSource
                                .fogAssetsPackagePrefix(variant.applicationId.get()),
                        ),
                    )
                }
                wireIncrementalMappingInputs(
                    project = project,
                    collection = incrementalMappingFiles,
                    extension = extension,
                    defaultMappingFile = apkMappingDir.map { dir -> dir.file("resources-mapping.txt") },
                    legacyDefaultMappingFile = extension.outputRoot.map { dir ->
                        MoltOutputPaths.legacyOf(dir.asFile, "${variant.name}/apk-resource/resources-mapping.txt")
                    },
                )
                mappingOutputDirectory.set(apkMappingDir)
                aapt2Executable.set(Aapt2ExecutableResolver.resolve(project, sdkComponents))
                signing.storeFile?.let(signingStoreFile::set)
                signingStorePassword.set(signing.storePassword.orEmpty())
                signingKeyAlias.set(signing.keyAlias.orEmpty())
                signingKeyPassword.set(signing.keyPassword.orEmpty())
            }
            val apkTransformRequest = variant.artifacts.use(apkTask)
                .wiredWithDirectories(
                    MoltObfuscateTransformApkTask::inputApkDirectory,
                    MoltObfuscateTransformApkTask::outputApkDirectory,
                )
                .toTransformMany(SingleArtifact.APK)
            apkTask.configure {
                transformationRequest.set(apkTransformRequest)
            }
        }
    }

    fun wireVariantKeepFiles(
        project: Project,
        extension: MoltObfuscateExtension,
        variantName: String,
        capitalized: String,
    ): Pair<ConfigurableFileCollection, String?> {
        val keepFiles = project.objects.fileCollection()
        if (extension.autoDiscoverKeepXml.get()) {
            keepFiles.from(
                project.provider {
                    val discovered = KeepXmlDiscovery.discoverForVariant(project, variantName)
                    logDiscoveredKeepXml(project, variantName, discovered)
                    discovered
                },
            )
        }
        keepFiles.from(extension.keepXmlFiles)
        val shrinkGenerateTask = wireVariantShrinkKeepFiles(
            project,
            extension,
            variantName,
            capitalized,
            keepFiles,
        )
        return keepFiles to shrinkGenerateTask
    }

    private fun logDiscoveredKeepXml(project: Project, variantName: String, discovered: List<File>) {
        if (discovered.isEmpty()) {
            project.logger.lifecycle(
                "molt: autoDiscoverKeepXml: no keep.xml for variant=$variantName",
            )
            return
        }
        val paths = discovered.joinToString { file ->
            runCatching { file.relativeTo(project.rootProject.projectDir).path }
                .getOrElse { file.path }
        }
        project.logger.lifecycle(
            "molt: autoDiscoverKeepXml: ${discovered.size} file(s) for variant=$variantName: $paths",
        )
    }

    /** @return shrink generate task name when merge enabled and task exists, else null */
    private fun wireVariantShrinkKeepFiles(
        project: Project,
        extension: MoltObfuscateExtension,
        variantName: String,
        capitalized: String,
        keepFiles: ConfigurableFileCollection,
    ): String? {
        if (!extension.mergeShrinkKeepXml.get()) return null
        val keepRelativePath = MoltObfuscateDefaults.shrinkKeepRelativePath(
            variantName = variantName,
            pattern = extension.shrinkKeepRelativePath.get(),
        )
        keepFiles.from(project.layout.buildDirectory.file(keepRelativePath))
        val taskName = extension.shrinkKeepGenerateTaskName.get()
            .replace("{Variant}", capitalized)
        if (taskName !in project.tasks.names) {
            val message =
                "molt: mergeShrinkKeepXml enabled but task '$taskName' not found " +
                    "(will fail at end of configuration if failOnMissingShrinkKeepTask=true)"
            project.logger.warn(message)
            return null
        }
        return taskName
    }

    /** 首次构建时 incremental mapping 尚不存在；空 collection 合法，TaskAction 用 singleFileOrNull() 处理。 */
    fun wireIncrementalMappingInputs(
        project: Project,
        collection: ConfigurableFileCollection,
        extension: MoltObfuscateExtension,
        defaultMappingFile: Provider<RegularFile>,
        legacyDefaultMappingFile: Provider<File>? = null,
    ) {
        if (extension.bundleResourceObfuscate.reuseIncrementalMapping.get()) {
            val mappingProvider = extension.bundleResourceObfuscate.mappingFile.orElse(defaultMappingFile)
            collection.from(
                project.provider {
                    val explicit = extension.bundleResourceObfuscate.mappingFile.orNull?.asFile
                    if (explicit != null && explicit.isFile) {
                        project.files(explicit)
                    } else {
                        // 新路径优先；升级后首次构建新路径为空时回退旧路径，避免资源名重滚。
                        val newFile = mappingProvider.orNull?.asFile
                        val legacyFile = legacyDefaultMappingFile?.orNull
                        val chosen = if (newFile != null && legacyFile != null) {
                            MoltOutputPaths.preferExisting(newFile, legacyFile)
                        } else {
                            newFile ?: legacyFile
                        }
                        if (chosen != null && chosen.isFile) project.files(chosen) else project.files()
                    }
                },
            )
        } else if (extension.bundleResourceObfuscate.mappingFile.isPresent) {
            collection.from(extension.bundleResourceObfuscate.mappingFile)
        }
    }

    /**
     * @Optional @InputFile 在路径不存在时仍会触发 Gradle 校验失败；
     * 运行时 missing baseline-prof 已 warn+skip，此处仅在文件存在（或用户显式配置）时接线。
     */
    private fun wireBaselineProfileHumanReadableIfPresent(
        target: RegularFileProperty,
        extension: MoltObfuscateExtension,
        defaultBaselineProf: RegularFile,
    ) {
        if (extension.baselineProfileHumanReadable.isPresent) {
            target.set(extension.baselineProfileHumanReadable)
        } else if (defaultBaselineProf.asFile.isFile) {
            target.set(defaultBaselineProf)
        }
    }
}
