package io.github.amsonix.molt

import io.github.amsonix.molt.internal.util.MoltOutputPaths

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import io.github.amsonix.molt.internal.util.MoltObfuscateDefaults
import io.github.amsonix.molt.internal.util.ObfuscationMappingFileResolver
import io.github.amsonix.molt.internal.aar.AarPackageMode
import io.github.amsonix.molt.internal.util.variantCapitalizedName
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register

class MoltObfuscatePlugin : Plugin<Project> {

    override fun apply(target: Project) {
        // 插件被应用到哪个模块，哪个模块就是 opt-in；无需额外的 library 开关 DSL。
        val extension = target.extensions.findByName("molt") as? MoltObfuscateExtension
            ?: target.extensions.create("molt", MoltObfuscateExtension::class.java)

        target.plugins.withId("com.android.library") {
            if (extension.enabled.get()) {
                configureLibrary(target, extension)
            } else {
                target.logger.info("molt: ${target.path} skipped (enabled=false)")
            }
        }

        target.plugins.withId("com.android.application") {
            target.afterEvaluate {
                io.github.amsonix.molt.internal.util.AgpToolchainCompatibility
                    .logWarnings(
                        target.logger,
                        extension.failOnAgpToolchainMismatch.get(),
                    )
            }
            configureApplication(target, extension)
        }
    }

    /**
     * library 通道：复用与 app 完全相同的 descriptor / junk / 资源 overlay / keep / mapping 任务，
     * 并额外注册 AAR 产物变换（Channel B）。identity 为 namespace。
     * 不注册 APK/AAB transform、签名、验包与 Crashlytics 接线。
     *
     * 改类名默认关闭（SDK 公共 API 保护优先），需在 library 显式开启 componentRename/viewRename。
     */
    private fun configureLibrary(project: Project, extension: MoltObfuscateExtension) {
        val androidComponents = project.extensions.getByType(LibraryAndroidComponentsExtension::class.java)
        val android = project.extensions.getByType(LibraryExtension::class.java)
        // app 的 outputRoot 在 rootProject/build/molt；若 app 与 library 都有同名
        // variant（如无 flavor 的 release），两边会写同一个 mapping 文件。library 改用自己的 build 目录。
        extension.outputRoot.convention(project.layout.buildDirectory.dir(MoltOutputPaths.ROOT))
        // SDK 的公共 API 不能被改类名：默认关闭，用户显式开启后才改 classes.jar。
        extension.componentRename.enabled.convention(false)
        extension.viewRename.enabled.convention(false)
        // 字符串加密目前只实现了 DEX 路径；library 默认关闭，避免生成没人用的 Fog 类。
        extension.stringEncrypt.enabled.convention(false)
        // library 通道不再产出受保护的 AAR：产物改写只发生在 aarPackage 整包模式下。
        // 这里把"设了但不会生效"的开关逐个告警，避免用户以为保护已经生效。
        project.afterEvaluate {
            warnDeprecatedRenameXmlFiles(project, extension)
            warnDeprecatedDexPerturb(project, extension)
            if (aarPackageMode(project, extension) != AarPackageMode.OFF) return@afterEvaluate
            val unused = buildList {
                if (extension.componentRename.enabled.getOrElse(false)) add("componentRename")
                if (extension.viewRename.enabled.getOrElse(false)) add("viewRename")
                if (extension.stringEncrypt.enabled.getOrElse(false)) add("stringEncrypt")
                if (extension.assetsEncrypt.enabled.getOrElse(false)) add("assetsEncrypt")
                if (extension.assetsProtect.enabled.getOrElse(false)) add("assetsProtect")
                if (extension.dexPerturb.enabled.getOrElse(false)) add("dexPerturb")
                if (extension.verifyAarKeep.getOrElse(false)) add("verifyAarKeep")
                if (extension.aarPackage.minifyEnabled.getOrElse(false)) add("aarPackage.minifyEnabled")
                // aarPackage 的其它选项在 mode = off 时同样不生效；不点名的话用户会以为已经配上。
                if (extension.aarPackage.artifactId.isPresent) add("aarPackage.artifactId")
                if (extension.aarPackage.excludeDeps.get().isNotEmpty()) add("aarPackage.excludeDeps")
                if (extension.aarPackage.proguardFiles.get().isNotEmpty()) add("aarPackage.proguardFiles")
                if (extension.aarPackage.mappingFile.isPresent) add("aarPackage.mappingFile")
                if (extension.aarPackage.conflictPolicy.getOrElse("fail") != "fail") add("aarPackage.conflictPolicy")
                if (!extension.aarPackage.verifyResources.getOrElse(true)) add("aarPackage.verifyResources")
                if (extension.verifyApkKeep.getOrElse(false)) add("verifyApkKeep")
                if (extension.verifyBundleKeep.getOrElse(false)) add("verifyBundleKeep")
                if (extension.syncBaselineProfile.getOrElse(false)) add("syncBaselineProfile")
                if (extension.hookCrashlyticsMappingUpload.getOrElse(false)) add("hookCrashlyticsMappingUpload")
            }
            if (unused.isNotEmpty()) {
                project.logger.warn(
                    "molt: ${project.path} 启用了 ${unused.joinToString()}，但 library 模块不再产出受保护的 AAR；" +
                        "这些开关只在 molt { aarPackage { mode.set(\"single\") 或 mode.set(\"merge\") } } 下生效。",
                )
            }
            if (extension.resourceObfuscate.renameResourceNames.getOrElse(false)) {
                project.logger.warn(
                    "molt: ${project.path} sets resourceObfuscate.renameResourceNames=true, " +
                        "but the library channel does not provide AAR resource-name obfuscation; " +
                        "the setting is ignored. AAR res XML stores symbolic names whose validity is " +
                        "only checked by the consumer's aapt2 link, so renaming per module breaks " +
                        "cross-module references. Resource-name obfuscation happens either in the " +
                        "app's resources.arsc stage or on a merged SDK package (aarPackage mode).",
                )
            }
        }
        wireIdentityDefaults(project, android, extension, project.provider {
            android.namespace?.takeIf { it.isNotBlank() } ?: project.path
        })

        // 必须在 onVariants 回调里即时收集，不能放进 task 的延迟配置块：
        // app 的 evaluationDependsOn 会强制提前评估 library，届时再注册 onVariants 已太晚。
        val plans = mutableListOf<MoltVariantPlanEntry>()
        androidComponents.onVariants { variant ->
            plans += MoltVariantPlanEntry(
                variantName = variant.name,
                identity = android.namespace ?: "",
                buildType = variant.buildType.orEmpty(),
                minifyEnabled = android.buildTypes.findByName(variant.buildType.orEmpty())
                    ?.isMinifyEnabled ?: false,
            )
        }
        project.tasks.register("moltPrintVariantPlan", MoltPrintVariantPlanTask::class.java) {
            this.variantPlans.addAll(plans)
        }

        androidComponents.onVariants(androidComponents.selector().all()) { variant ->
            if (!shouldRegister(extension, variant.buildType)) return@onVariants
            // 用 DSL 的 String namespace，不读 variant.namespace Provider：
            // app 侧 scheduleLibraryAutoWire 会 evaluationDependsOn 强制提前评估 library，
            // 此时读 AGP 的 variant.namespace 会触发 "configuration has not completed"。
            val identity = android.namespace?.takeIf { it.isNotBlank() } ?: project.path
            val seed = extension.resolveSeed(variant.name, identity)
            val prepareTask = MoltObfuscateVariantWiring.registerPrepareMappingTask(
                project,
                extension,
                variant.name,
                seed,
            )
            val inputResDirsProvider = MoltObfuscateDescriptorWiring.wireVariantDescriptor(
                project,
                android,
                variant,
                prepareTask,
            )
            MoltObfuscateVariantWiring.registerVariant(
                project = project,
                extension = extension,
                variant = variant,
                variantName = variant.name,
                variantIdentity = identity,
                seed = seed,
                inputResDirsProvider = inputResDirsProvider,
            )
            val (resourceKeepFiles, _) = MoltObfuscateVariantWiring.wireVariantKeepFiles(
                project,
                extension,
                variant.name,
                variantCapitalizedName(variant.name),
            )
            if (aarPackageMode(project, extension) != AarPackageMode.OFF) {
                // 整包模式下产物是"入口 + embed"合并后的一个 AAR，不再注册单模块变换，
                // 否则同一份内容会被两套流程各处理一遍（两套 Fog 类 / 两个 ContentProvider）。
                val sdkTask = MoltObfuscateAarPackageWiring.wire(
                    project = project,
                    extension = extension,
                    variant = variant,
                    namespace = identity,
                    seed = seed,
                    resourceKeepFiles = resourceKeepFiles,
                    androidBootClasspath = androidComponents.sdkComponents.bootClasspath,
                    sdkComponents = androidComponents.sdkComponents,
                )
                MoltObfuscateAarPackageWiring.registerPublishToMavenLocal(
                    project, extension, variant, sdkTask, identity,
                )
                project.logger.lifecycle(
                    "molt: library ${project.path} variant ${variant.name} uses SDK package mode " +
                        "(${sdkTask.name} -> build/molt-aar/${variant.name})",
                )
            } else {
                project.logger.lifecycle(
                    "molt: library ${project.path} variant ${variant.name} enabled (compile-time only); " +
                        "set molt { aarPackage { mode.set(\"merge\") } } to produce a protected AAR",
                )
            }
        }
    }

    private fun configureApplication(project: Project, extension: MoltObfuscateExtension) {
        // DSL 块在 apply 之后才执行，必须延后到 afterEvaluate 才能读到用户设置
        project.afterEvaluate {
            warnDeprecatedRenameXmlFiles(project, extension)
            warnDeprecatedDexPerturb(project, extension)
            if (aarPackageMode(project, extension) != AarPackageMode.OFF) {
                project.logger.warn(
                    "molt: ${project.path} 是 application 模块，aarPackage 在这里不生效（它只产出 AAR）。" +
                        "该配置被忽略——app 的产物保护由 app 通道自身完成。",
                )
            }
        }
        val androidComponents = project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
        // AGP 9 移除了旧 com.android.build.gradle.AppExtension 注册；统一走稳定新 DSL。
        val android = project.extensions.getByType(ApplicationExtension::class.java)
        wireIdentityDefaults(project, android, extension, project.provider {
            android.defaultConfig.applicationId?.takeIf { it.isNotBlank() } ?: "com.example.app"
        })
        wireJunkProguardKeep(project, android, extension)
        wireShrinkKeepValidation(project, extension, androidComponents)
        wireReleaseMinifyValidation(project, extension, android, androidComponents)

        // 与 library 侧一致：onVariants **即时注册**，任务块里只做 addAll。
        // 之前把 onVariants 放进任务配置块：任务一旦被 realize（例如跑 `./gradlew tasks`）
        // 就已经在 AGP 9 的变体回调之后，直接抛
        // "It is too late to add actions as the callbacks already executed"。
        val plans = mutableListOf<MoltVariantPlanEntry>()
        androidComponents.onVariants { variant ->
            plans += MoltVariantPlanEntry(
                variantName = variant.name,
                identity = variant.applicationId.orNull ?: "",
                buildType = variant.buildType.orEmpty(),
                minifyEnabled = android.buildTypes.findByName(variant.buildType.orEmpty())
                    ?.isMinifyEnabled ?: false,
            )
        }
        project.tasks.register("moltPrintVariantPlan", MoltPrintVariantPlanTask::class.java) {
            this.variantPlans.addAll(plans)
        }

        androidComponents.onVariants(androidComponents.selector().all()) { variant ->
            if (!shouldRegister(extension, variant.buildType)) return@onVariants
            val applicationId = variant.applicationId.get()
            // fog keep 规则按精确 appId 前缀生成（见 MoltObfuscateGenerateJunkKeepTask）。
            project.tasks.named<MoltObfuscateGenerateJunkKeepTask>("moltObfuscateGenerateJunkKeep")
                .get().applicationIds.add(applicationId)
            val seed = extension.resolveSeed(variant.name, applicationId)
            val prepareTask = MoltObfuscateVariantWiring.registerPrepareMappingTask(
                project,
                extension,
                variant.name,
                seed,
            )
            val inputResDirsProvider = MoltObfuscateDescriptorWiring.wireVariantDescriptor(
                project,
                android,
                variant,
                prepareTask,
            )
            MoltObfuscateDescriptorWiring.scheduleLibraryAutoWire(project, variant.name, prepareTask)
            MoltObfuscateVariantWiring.registerVariant(
                project = project,
                extension = extension,
                variant = variant,
                variantName = variant.name,
                variantIdentity = variant.applicationId.get(),
                seed = seed,
                inputResDirsProvider = inputResDirsProvider,
                registerApplicationOutputs = {
                    val r8Mapping = ObfuscationMappingFileResolver.resolve(project, variant)
                    val mergeTask = MoltObfuscateVariantWiring.wirePrepareMapping(
                        project,
                        extension,
                        variant,
                        prepareTask,
                        r8Mapping,
                    )
                    MoltObfuscateVariantWiring.wireBundleAndApkTransforms(
                        project = project,
                        extension = extension,
                        variant = variant,
                        prepareTask = prepareTask,
                        mergeTask = mergeTask,
                        r8Mapping = r8Mapping,
                        sdkComponents = androidComponents.sdkComponents,
                        resolveProjectPackagePrefixes = { applicationId ->
                            resolveProjectPackagePrefixes(extension, applicationId)
                        },
                    )
                    // 栈还原任务：复用 AGP 运行时里的 R8 retrace，不引入额外 r8 依赖。
                    project.tasks.register(
                        "retrace${variantCapitalizedName(variant.name)}DexStackTrace",
                        MoltRetraceTask::class.java,
                    ) {
                        description = "按 R8 mapping 还原堆栈（含内联帧）；" +
                            "输入放 build/molt/retrace/${variant.name}/stacktrace.txt 或用 -Pmolt.stacktrace=<file>"
                        mappingFile.set(r8Mapping)
                        stackTraceFile.set(
                            project.layout.file(
                                project.provider {
                                    val override = project.providers.gradleProperty("molt.stacktrace").orNull
                                    if (override != null) {
                                        java.io.File(override)
                                    } else {
                                        java.io.File(
                                            project.layout.buildDirectory.get().asFile,
                                            "molt/retrace/${variant.name}/stacktrace.txt",
                                        )
                                    }
                                },
                            ),
                        )
                        retracedFile.set(
                            project.layout.buildDirectory.file("molt/retrace/${variant.name}/retraced.txt"),
                        )
                    }
                },
            )
        }
    }

    /** 读 `aarPackage.mode`；app 通道只关心"有没有设"，library 通道直接用返回值。 */
    private fun aarPackageMode(project: Project, extension: MoltObfuscateExtension): AarPackageMode =
        MoltObfuscateAarPackageWiring.resolveMode(project, extension)

    /** `resourceObfuscate.renameXmlFiles` 已废弃：留着只为不炸旧脚本，设了就提示一次。 */
    @Suppress("DEPRECATION")
    private fun warnDeprecatedRenameXmlFiles(project: Project, extension: MoltObfuscateExtension) {
        if (!extension.resourceObfuscate.renameXmlFiles.getOrElse(false)) return
        project.logger.warn(
            "molt: ${project.path} 的 resourceObfuscate.renameXmlFiles 已废弃且不生效。" +
                "编译期改名只能加副本（改名文件与原文件同时进入产物），也改不到 values 资源名与" +
                "代码里的 R 引用。资源名混淆现在在产物阶段完成：app 走 resources.arsc，" +
                "library 走 molt { aarPackage } 的合并包。请删除该配置。",
        )
    }

    /** `dexPerturb` implementation was removed in 1.7.0; the compatibility switches are no-ops. */
    @Suppress("DEPRECATION")
    private fun warnDeprecatedDexPerturb(project: Project, extension: MoltObfuscateExtension) {
        val globalEnabled = extension.dexPerturb.enabled.getOrElse(false)
        val variantEnabled = extension.variantConfig.any {
            it.dexPerturb.enabled.getOrElse(false)
        }
        if (!globalEnabled && !variantEnabled) return
        project.logger.warn(
            "molt: ${project.path} 的 dexPerturb 在 1.7.0 已移除实现；enabled/intensity 仅为兼容保留，" +
                "不改变产物、不进入反编译器 IR；请改用 dexControlFlow。",
        )
    }

    private fun shouldRegister(extension: MoltObfuscateExtension, buildType: String?): Boolean {
        if (!extension.enabled.get()) return false
        if (buildType == null) return false
        return extension.enabledBuildTypes.get().contains(buildType)
    }

    /** app 用 applicationId、library 用 namespace 作为 identity 默认值；其余逻辑共用。 */
    private fun wireIdentityDefaults(
        project: Project,
        android: CommonExtension<*, *, *, *, *, *>,
        extension: MoltObfuscateExtension,
        identityProvider: Provider<String>,
    ) {
        extension.junkCode.packagePrefix.convention(
            identityProvider.map(MoltObfuscateDefaults::junkPackagePrefix),
        )
        extension.projectPackagePrefixes.convention(
            identityProvider.map(MoltObfuscateDefaults::projectPackagePrefixes),
        )
    }

    private fun resolveProjectPackagePrefixes(
        extension: MoltObfuscateExtension,
        applicationId: String,
    ): List<String> {
        val configured = extension.projectPackagePrefixes.get()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val resolved = if (configured.isNotEmpty()) {
            configured.map { prefix ->
                MoltObfuscateDefaults.normalizePackagePrefix(prefix.trimEnd('.'))
            }
        } else {
            MoltObfuscateDefaults.projectPackagePrefixes(applicationId)
        }
        require(resolved.isNotEmpty()) {
            "molt.projectPackagePrefixes resolved empty (applicationId=$applicationId)"
        }
        return resolved
    }

    private fun wireReleaseMinifyValidation(
        project: Project,
        extension: MoltObfuscateExtension,
        android: ApplicationExtension,
        androidComponents: ApplicationAndroidComponentsExtension,
    ) {
        androidComponents.onVariants { variant ->
            if (!extension.enabled.get()) return@onVariants
            val buildTypeName = variant.buildType.orEmpty()
            if (!shouldRegister(extension, buildTypeName)) return@onVariants
            val minifyEnabled =
                android.buildTypes.findByName(buildTypeName)?.isMinifyEnabled ?: false
            if (minifyEnabled) return@onVariants
            val settings = extension.resolveVariantSettings(variant.name)
            val needsMinify = settings.componentRenameEnabled ||
                settings.viewRenameEnabled ||
                settings.bundleResourceObfuscateEnabled ||
                settings.obfuscateApk
            if (!needsMinify) return@onVariants
            val message =
                "molt: variant '${variant.name}' has minifyEnabled=false but post-R8 features are enabled " +
                    "(componentRename=${settings.componentRenameEnabled}, " +
                    "viewRename=${settings.viewRenameEnabled}, " +
                    "bundleResourceObfuscate=${settings.bundleResourceObfuscateEnabled}, " +
                    "obfuscateApk=${settings.obfuscateApk}). " +
                    "Enable R8 on release or disable rename/arsc for this variant."
            if (extension.failOnReleaseMinifyDisabled.get()) {
                error(message)
            } else {
                project.logger.warn(message)
            }
        }
    }

    private fun wireShrinkKeepValidation(
        project: Project,
        extension: MoltObfuscateExtension,
        androidComponents: ApplicationAndroidComponentsExtension,
    ) {
        // 在 onVariants 捕获 variant 列表，afterEvaluate 再校验任务存在性
        // （旧 AppExtension.applicationVariants 在 AGP 9 已移除）。
        val variants = mutableListOf<Pair<String, String>>()
        androidComponents.onVariants { variant ->
            variants += variant.name to variant.buildType.orEmpty()
        }
        project.afterEvaluate {
            if (!extension.enabled.get() || !extension.mergeShrinkKeepXml.get()) return@afterEvaluate
            if (!extension.failOnMissingShrinkKeepTask.get()) return@afterEvaluate
            variants.forEach { (variantName, buildTypeName) ->
                if (!shouldRegister(extension, buildTypeName)) return@forEach
                val capitalized = variantCapitalizedName(variantName)
                val taskName = extension.shrinkKeepGenerateTaskName.get()
                    .replace("{Variant}", capitalized)
                check(taskName in project.tasks.names) {
                    "molt: mergeShrinkKeepXml enabled but task '$taskName' not found " +
                        "(configure shrinkKeepGenerateTaskName or set failOnMissingShrinkKeepTask=false)"
                }
            }
        }
    }

    private fun wireJunkProguardKeep(
        project: Project,
        android: ApplicationExtension,
        extension: MoltObfuscateExtension,
    ) {
        val keepTask = project.tasks.register<MoltObfuscateGenerateJunkKeepTask>(
            "moltObfuscateGenerateJunkKeep",
        ) {
            junkEnabled.set(extension.junkCode.enabled)
            packagePrefix.set(extension.junkCode.packagePrefix)
            fogEnabled.set(extension.stringEncrypt.enabled)
            fogAssetsEnabled.set(extension.assetsEncrypt.enabled)
            outputFile.set(project.layout.buildDirectory.file("${MoltOutputPaths.ROOT}/molt-junk-keep.pro"))
        }
        android.buildTypes.configureEach {
            proguardFiles(keepTask.flatMap { task -> task.outputFile })
        }
        project.tasks.matching { task ->
            task.name.startsWith("minify") && task.name.endsWith("WithR8") ||
                task.name.contains("lintVital", ignoreCase = true)
        }.configureEach {
            dependsOn(keepTask)
        }
    }

    private fun applicationIdProvider(project: Project, android: ApplicationExtension) = project.provider {
        android.defaultConfig.applicationId?.takeIf { it.isNotBlank() } ?: "com.example.app"
    }
}
