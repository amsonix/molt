package io.github.amsonix.molt
import io.github.amsonix.molt.internal.transform.StringEncryptor


import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.Variant
import io.github.amsonix.molt.internal.aar.AarPackageMode
import io.github.amsonix.molt.internal.util.variantCapitalizedName
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.tasks.TaskProvider
import java.io.File
import org.gradle.kotlin.dsl.register

/**
 * AAR 整包模式的接线。
 *
 * 入口 AAR 取 `SingleArtifact.AAR`（library 模块不再有单模块变换，这里拿到的是原始 AAR）；
 * embed 的 AAR 跨工程取 `bundle<Variant>Aar` 的输出，并显式建立任务依赖——embed 是用户显式
 * 声明的列表而不是隐式推断，所以可以接受 `evaluationDependsOn` 的代价。
 */
internal object MoltObfuscateAarPackageWiring {

    fun wire(
        project: Project,
        extension: MoltObfuscateExtension,
        variant: Variant,
        namespace: String,
        seed: Int,
        resourceKeepFiles: org.gradle.api.file.ConfigurableFileCollection,
        androidBootClasspath: org.gradle.api.provider.Provider<List<org.gradle.api.file.RegularFile>>,
        sdkComponents: com.android.build.api.dsl.SdkComponents,
    ): TaskProvider<MoltObfuscateAarPackageTask> {
        val capitalized = variantCapitalizedName(variant.name)
        val mode = resolveMode(project, extension)
        // 自动搜集工程依赖的传递闭包：工程依赖在 POM 里没有坐标，不合并消费方就会缺类和资源。
        val shouldMerge = mode == AarPackageMode.MERGE
        // 配置期**不能**碰 resolutionResult：在 AGP 8.0 / 8.5 / 9.3 上会打断它自己的变体创建
        // （Cannot create variant 'android-renderscript' after ... has been resolved）。
        // 这里只用"声明级"依赖（不触发解析）拼 dependsOn 参数，真正的传递闭包推迟到
        // 任务输入快照时求值。
        val declaredEmbedPaths = if (shouldMerge) declaredProjectDependencies(variant) else emptyList()
        val embedPaths = project.provider {
            if (shouldMerge) {
                resolveProjectDependencies(project, variant, extension.aarPackage.excludeDeps.get())
            } else {
                emptyList()
            }
        }

        val settings = extension.resolveVariantSettings(variant.name)
        val artifactId = extension.aarPackage.artifactId.getOrElse(project.name)
        val version = project.version.toString()
        // 版本没设时 Gradle 给 "unspecified"：本地 assemble 允许（产物名难看但能看），
        // 只有真正发布时才拦——那里才会污染仓库。
        if (isUnspecifiedVersion(version)) {
            project.logger.warn(
                "molt: aarPackage 的产物版本未设置（当前为 \"$version\"），产物会叫 " +
                    "$artifactId-$version.aar。本地构建允许；发布到 Maven 时会失败。" +
                    "在 build.gradle 里设置 version = \"1.0.0\" 即可消除本提示。",
            )
        }
        val bundleTaskName = "bundle${variantCapitalizedName(variant.name)}Aar"

        val packageTask = project.tasks.register<MoltObfuscateAarPackageTask>("moltAarPackage$capitalized") {
            description = "Merge ${namespace} and its embedded dependencies into one protected AAR"
            group = "molt"
            this.namespace.set(namespace)
            this.seed.set(seed)
            // 整包模式的核心价值就是在这个"唯一能看见全图"的包里做资源名混淆。
            resourceNameObfuscateEnabled.set(true)
            obfuscateAttrNames.set(extension.obfuscateAttrNames)
            this.resourceKeepFiles.from(resourceKeepFiles)
            entryLabel.set(project.path)
            conflictPolicy.set(extension.aarPackage.conflictPolicy)
            artifactFileName.set("$artifactId-$version.aar")
            pomGroupId.set(resolveGroupId(project, namespace))
            pomArtifactId.set(artifactId)
            pomVersion.set(version)
            pomDependencies.set(collectPomDependencies(project, variant))
            projectPackagePrefixes.set(extension.projectPackagePrefixes)
            stringEncryptEnabled.set(extension.stringEncrypt.enabled)
            keyHex.set(
                extension.stringEncrypt.key.map { it.lowercase() }.orElse(
                    project.provider {
                        io.github.amsonix.molt.internal.transform.StringEncryptor.randomKeyHex().also {
                            project.logger.warn(
                                "molt: stringEncrypt.key 未设置——本次构建随机生成 128-bit 字符串加密主密钥" +
                                    "（产物不可复现）；CI 请显式固定 stringEncrypt.key",
                            )
                        }
                    },
                ),
            )
            stringEncryptExcludePatterns.set(extension.stringEncrypt.excludePatterns)
            stringEncryptKeepStrings.set(extension.stringEncrypt.keepStrings)
            stringEncryptPerSitePatterns.set(extension.stringEncrypt.perSitePatterns)
            decryptVariants.set(extension.stringEncrypt.decryptVariants)
            if (project.providers.gradleProperty("molt.failOnConstantValueLeak")
                    .orNull?.toBoolean() == true
            ) {
                stringEncryptGate.set("fail")
            } else {
                stringEncryptGate.set(extension.stringEncrypt.leakGate)
            }
            fogDescriptor.set(
                io.github.amsonix.molt.internal.transform.StringEncryptor.fogDescriptor(namespace, seed),
            )
            dexPerturbEnabled.set(extension.dexPerturb.enabled)
            dexPerturbIntensity.set(extension.dexPerturb.intensity)
            assetsProtectEnabled.set(settings.assetsProtectEnabled)
            assetsProtectFilePatterns.set(extension.assetsProtect.filePatterns)
            assetsProtectJunkFileCount.set(extension.assetsProtect.junkFileCount)
            assetsProtectExcludePatterns.set(extension.assetsProtect.excludePatterns)
            assetsEncryptEnabled.set(settings.assetsEncryptEnabled)
            assetsEncryptFilePatterns.set(extension.assetsEncrypt.filePatterns)
            fogAssetsDescriptor.set(
                io.github.amsonix.molt.internal.bundle.FogAssetsSource.fogAssetsDescriptor(namespace, seed),
            )
            // `single` 明确单模块；`merge` 但没有工程依赖可合并时，等价于单模块
            // （此时包外资源引用合法——它们来自未内联的外部依赖）。
            // 单模块判定同样依赖上面的解析结果，所以也是延迟的。
            val singleModule = project.provider {
                mode == AarPackageMode.SINGLE || embedPaths.get().isEmpty()
            }
            this.singleModuleMode.set(singleModule)
            if (mode == AarPackageMode.SINGLE) {
                // 单模块模式不合并依赖，但要知道它们有什么——引用命中它们就是确定断裂。
                // 依赖发现推迟到输入快照时（配置期解析会打断 AGP 变体创建）。
                this.unmergedAars.from(
                    project.provider {
                        projectDependencyPaths(project, variant).mapNotNull { path ->
                            val embedded = project.project(path)
                            val task = embedded.tasks.findByName(bundleTaskName)
                            if (task == null) {
                                project.logger.info(
                                    "molt: $path 没有 $bundleTaskName 任务（纯 Java 模块？），跳过依赖归因。",
                                )
                                return@mapNotNull null
                            }
                            task.outputs.files
                        }
                    },
                )
            }
            if (mode == AarPackageMode.SINGLE && extension.aarPackage.excludeDeps.get().isNotEmpty()) {
                project.logger.warn(
                    "molt: ${project.path} 的 aarPackage.mode 是 single，excludeDeps 不生效（本来就不合并依赖）。",
                )
            }
            // 告警与"双重 R8"检查需要解析依赖；放到 taskGraph 就绪时做——那时配置阶段已结束，
            // AGP 的变体都建好了，解析是安全的。
            project.gradle.taskGraph.whenReady {
                verifyNoAgpMinify(project, variant, embedPaths.get())
                if (singleModule.get()) warnUndeclaredProjectDependencies(project, variant)
                warnCompileOnlyProjectDependencies(project, variant)
            }
            verifyResources.set(extension.aarPackage.verifyResources)
            if (extension.aarPackage.verifyResources.getOrElse(true)) {
                // 复用 app 通道那套解析：AGP 8.10.1+ 用 sdkComponents.aapt2，更早的退回 SDK build-tools
                this.aapt2Binary.set(
                    io.github.amsonix.molt.internal.util.Aapt2ExecutableResolver.resolve(project, sdkComponents),
                )
            }
            minifyEnabled.set(extension.aarPackage.minifyEnabled)
            if (extension.aarPackage.mappingFile.isPresent) {
                mappingFile.set(extension.aarPackage.mappingFile)
            }
            if (!extension.aarPackage.minifyEnabled.getOrElse(false)) project.provider {
                if (!singleModule.get()) {
                    logger.info(
                        "molt: 整包模式未开启 aarPackage.minifyEnabled——代码不会被 shrink，" +
                            "也不会混淆内部类名（资源名混淆不受影响）。",
                    )
                }
            }
            // 组件/View 改名默认开启，而且**proguard 规则管不住它**（那是 molt 自己的 ASM 阶段，
            // 只看 excludePatterns）。不声明公开面就产出 AAR，等于把宿主要按名引用的
            // Activity/View 改掉——实测 proguard-rules.pro 里写 -keep 也拦不住。
            // 「声明了公开面」= 组件或 View 配置了排除项（默认值不算）。
            // 两处都是默认值又要改名类时拦——否则宿主要按名引用的 Activity / View 会被改掉。
            val declaresPublicApi =
                extension.componentRename.excludePatterns.get() != DEFAULT_RENAME_EXCLUDE_PATTERNS ||
                    extension.viewRename.excludePatterns.get() != DEFAULT_RENAME_EXCLUDE_PATTERNS
            val renamesClasses = settings.componentRenameEnabled ||
                settings.viewRenameEnabled ||
                extension.aarPackage.minifyEnabled.getOrElse(false)
            if (!declaresPublicApi && renamesClasses) {
                throw GradleException(
                    "molt: ${project.path} 开启了 aarPackage 但没声明任何组件/View 排除项。" +
                        "组件/View 改名默认开启且 proguard 规则拦不住，宿主要按名引用的" +
                        " Activity / View 会被改掉。" +
                        "请设置 componentRename.excludePatterns / viewRename.excludePatterns，" +
                        "或显式关闭 componentRename / viewRename 并保持 r8Enabled = false。",
                )
            }
            val declaredProguardFiles = extension.aarPackage.proguardFiles.get()
            moduleProguardFiles.from(
                if (declaredProguardFiles.isNotEmpty()) {
                    declaredProguardFiles.map { project.file(it) }
                } else {
                    resolveModuleProguardFiles(project, variant)
                },
            )
            val junk = extension.resolveJunkConfig(variant.name, namespace)
            junkPackagePrefix.set(if (junk.enabled) junk.packagePrefix else "")
            verifyAarKeep.set(extension.verifyAarKeep)
            failOnMissingAarKeep.set(extension.failOnMissingAarKeep)
            componentRenameEnabled.set(settings.componentRenameEnabled)
            viewRenameEnabled.set(settings.viewRenameEnabled)
            axmlStrictMode.set(extension.axmlStrictMode)
            excludeResXmlEntryPatterns.set(extension.viewRename.excludeResXmlEntryPatterns)
            componentExcludePatterns.set(extension.componentRename.excludePatterns)
            viewExcludePatterns.set(extension.viewRename.excludePatterns)
            if (extension.aarPackage.minifyEnabled.getOrElse(false)) {
                // R8 由 AGP 内嵌（com.android.tools.build:builder），这里只需要 bootclasspath。
                this.androidBootClasspath.from(androidBootClasspath)
            }
            outputDirectory.set(project.layout.buildDirectory.dir("molt-aar/${variant.name}"))
            entryAar.set(variant.artifacts.get(SingleArtifact.AAR))
            // labels 与 files 必须来自**同一个有序源**，并且每个模块只取它的 .aar 产物——
            // 一旦某个任务的 outputs 里多出别的文件，标签就会错位：
            // 报告里模块名错、冲突时选错赢家。
            embedLabels.set(embedPaths)
            // 只交任务输出集合，不在这里 .files 取内容：文件要等 bundle 任务跑完才存在，
            // 图计算期读它会被当成"0 个 AAR"。数量校验放到任务里（那时文件已就位）。
            embedAars.from(
                project.provider {
                    embedPaths.get().map { path ->
                        project.project(path).tasks.getByName(bundleTaskName).outputs.files
                    }
                },
            )
            // dependsOn 用**声明级**路径（不解析 configuration）：传递依赖的 bundle 任务
            // 本来就是上游模块 bundle 任务的依赖，所以不必在这里列出闭包。
            dependsOn(declaredEmbedPaths.map { "$it:$bundleTaskName" })
        }
        project.tasks.register("retrace${capitalized}AarStackTrace", MoltRetraceTask::class.java) {
            description = "按 AAR package 的 R8 mapping 还原堆栈（含内联帧）；" +
                "输入 build/molt/retrace-aar/${variant.name}/stacktrace.txt 或 -Pmolt.aarStacktrace=<file>"
            mappingFile.set(project.layout.buildDirectory.file("molt-aar/${variant.name}/r8-mapping.txt"))
            stackTraceFile.set(
                project.layout.file(
                    project.provider {
                        val override = project.providers.gradleProperty("molt.aarStacktrace").orNull
                        if (override != null) {
                            java.io.File(override)
                        } else {
                            java.io.File(
                                project.layout.buildDirectory.get().asFile,
                                "molt/retrace-aar/${variant.name}/stacktrace.txt",
                            )
                        }
                    },
                ),
            )
            retracedFile.set(
                project.layout.buildDirectory.file("molt/retrace-aar/${variant.name}/retraced.txt"),
            )
        }
        return packageTask
    }

    /** 把整包产物拷进本地 Maven 仓库（`~/.m2/repository` 或 `-Dmaven.repo.local`）。 */
    fun registerPublishToMavenLocal(
        project: Project,
        extension: MoltObfuscateExtension,
        variant: Variant,
        sdkTask: TaskProvider<MoltObfuscateAarPackageTask>,
        namespace: String,
    ): TaskProvider<org.gradle.api.tasks.Copy> {
        val capitalized = variantCapitalizedName(variant.name)
        val artifactId = extension.aarPackage.artifactId.getOrElse(project.name)
        val version = project.version.toString()
        val publicationGroup = resolveGroupId(project, namespace)
        val repoRoot = File(
            System.getProperty("maven.repo.local")
                ?: File(System.getProperty("user.home"), ".m2/repository").path,
        )
        return project.tasks.register<org.gradle.api.tasks.Copy>(
            "moltPublishAarPackage${capitalized}ToMavenLocal",
        ) {
            group = "molt"
            description = "Copy the SDK package AAR, POM and mappings into the local Maven repository"
            if (isUnspecifiedVersion(version)) {
                throw GradleException(
                    "molt: 发布需要明确版本，当前是 \"$version\"。" +
                        "请在 build.gradle 里设置 version = \"1.0.0\"。",
                )
            }
            val source = sdkTask.map { it.outputDirectory }
            from(source) {
                include("*.aar", "*.pom")
            }
            // mapping 作为 classifier 附件发布：使用方解崩溃栈时需要它，
            // 留在 build/ 里等于发出去就丢了。
            from(source) {
                include("r8-mapping.txt")
                rename { "$artifactId-$version-r8-mapping.txt" }
            }
            from(source) {
                include("resource-mapping.txt")
                rename { "$artifactId-$version-resource-mapping.txt" }
            }
            into(File(repoRoot, publicationGroup.replace('.', '/') + "/" + artifactId + "/" + version))
        }
    }

    /**
     * POM 的 `<dependencies>`：只保留**未内联**的外部模块依赖。
     * 工程依赖（embed 的那些）已经被合并进整包，不能再出现在 POM 里，否则消费方会重复引入。
     */

    /**
     * 从运行时类路径的解析结果里取**工程依赖的传递闭包**（不含自己）。
     *
     * 必须用 `runtimeConfiguration` 而不是 `compileConfiguration`：
     * 上游模块用 `implementation project(":x")` 声明的依赖**不在**下游的编译类路径上，
     * 只在运行时类路径上。样例实测（library -> resources -> core -> base）：
     * compile 闭包只有 `[:library, :resources]`，runtime 闭包才是
     * `[:base, :core, :library, :resources]`——用错会把子模块漏在包外。
     *
     * 另外用 `resolutionResult` 而不是 `dependencies`：后者在某些 AGP 版本上传回空集。
     */
    private fun resolveProjectDependencies(
        project: Project,
        variant: Variant,
        excluded: List<String>,
    ): List<String> = runCatching {
        variant.runtimeConfiguration.incoming.resolutionResult.allComponents
            .mapNotNull { component ->
                (component.id as? org.gradle.api.artifacts.component.ProjectComponentIdentifier)?.projectPath
            }
            .filter { it != project.path && it !in excluded }
            .distinct()
            .sorted()
    }.getOrElse { failure ->
        project.logger.warn(
            "molt: 无法解析 ${project.path} 的依赖图，按单模块处理（${failure.message}）",
        )
        emptyList()
    }

    /**
     * 工程自己在 `buildTypes.<variant>.proguardFiles` 里声明的规则。
     *
     * AGP 的公开 DSL（`PostProcessing`）只有 setter 且在 9.0 被移除，
     * 真正的存储是内部 `BuildType.getProguardFiles()`——用反射读，读不到就当没有。
     */
    private fun resolveModuleProguardFiles(project: Project, variant: Variant): List<File> {
        val buildType = variant.buildType ?: return emptyList()
        val extension = project.extensions
            .findByType(com.android.build.gradle.LibraryExtension::class.java)
            ?: return emptyList()
        val dslBuildType = extension.buildTypes.findByName(buildType) ?: return emptyList()
        return runCatching {
            (dslBuildType.javaClass.getMethod("getProguardFiles").invoke(dslBuildType) as? List<*>)
                .orEmpty()
                .filterIsInstance<File>()
        }.getOrElse { failure ->
            // 不要在读取失败时静默跳过——规则没生效等于这次混淆是错的
            project.logger.warn(
                "molt: 读不到 ${buildType} 的 proguardFiles（${failure.javaClass.simpleName}）；" +
                    "整包 R8 不会应用工程里的 proguard 规则。" +
                    "可用 aarPackage.proguardFiles.set([...]) 显式声明。",
            )
            emptyList()
        }
    }

    /** 解析 `aarPackage.mode`；写错值直接失败，避免静默退化成默认模式。 */
    internal fun resolveMode(project: Project, extension: MoltObfuscateExtension): AarPackageMode {
        val raw = extension.aarPackage.mode.getOrElse("off")
        return AarPackageMode.from(raw) ?: throw GradleException(
            "molt: ${project.path} 的 aarPackage.mode 无法识别：\"$raw\"。可选值是 off / single / merge。",
        )
    }

    /** 版本是否还是 Gradle 的占位值。 */
    private fun isUnspecifiedVersion(version: String): Boolean =
        version.isBlank() || version == "unspecified"

    /**
     * groupId 优先用 Gradle 的 `project.group`，但它没显式配置时只是根工程名
     * （样例里是 `molt-sample`），作为发布坐标没意义——那种情况退回 namespace。
     */
    private fun resolveGroupId(project: Project, namespace: String): String {
        val configured = project.group.toString().trim()
        return if (configured.isEmpty() || configured == project.rootProject.name) {
            namespace.trim().trimEnd('.')
        } else {
            configured
        }
    }

    /**
     * 参与合并的模块不能开 AGP 的 `minifyEnabled`：
     * AGP 会在合并**之前**对单模块跑一次 R8，看不见同工程消费者，
     * 轻则二次 shrink，重则直接 `Missing class` 构建失败。
     */
    private fun verifyNoAgpMinify(
        project: Project,
        variant: Variant,
        embedPaths: List<String>,
    ) {
        val buildType = variant.buildType.orEmpty()
        if (buildType.isEmpty()) return
        val offenders = mutableListOf<String>()
        if (isMinifyEnabled(project, buildType)) offenders += project.path
        embedPaths.forEach { path ->
            if (isMinifyEnabled(project.project(path), buildType)) offenders += path
        }
        if (offenders.isNotEmpty()) {
            throw GradleException(
                "molt: ${offenders.joinToString()} 开启了 isMinifyEnabled，但它参与 aarPackage 合并。" +
                    "AGP 会在合并前先对这些模块单独跑一次 R8（看不见同工程消费者），" +
                    "结果是二次混淆或 Missing class 构建失败。请把它们设为 isMinifyEnabled = false，" +
                    "代码混淆改由 aarPackage.r8Enabled 统一控制。",
            )
        }
    }

    private fun isMinifyEnabled(project: Project, buildType: String): Boolean =
        runCatching {
            project.extensions
                .findByType(com.android.build.gradle.LibraryExtension::class.java)
                ?.buildTypes
                ?.findByName(buildType)
                ?.isMinifyEnabled == true
        }.getOrElse { false }

    /**
     * `compileOnly project(":x")` 这类依赖：只在编译期可见。
     *
     * 它既不在运行时闭包里（所以不会被合并进 AAR），POM 也表达不了工程依赖，
     * 消费方拿到的包在编译期就缺这些类。只能提示——合法场景是"消费方自己提供"。
     */
    private fun warnCompileOnlyProjectDependencies(project: Project, variant: Variant) {
        fun projectPaths(configuration: org.gradle.api.artifacts.Configuration): Set<String> =
            runCatching {
                configuration.incoming.resolutionResult.allComponents
                    .mapNotNull { component ->
                        (component.id as? org.gradle.api.artifacts.component.ProjectComponentIdentifier)?.projectPath
                    }
                    .toSet()
            }.getOrElse { emptySet() }

        val compileOnly = projectPaths(variant.compileConfiguration) -
            projectPaths(variant.runtimeConfiguration) -
            project.path
        if (compileOnly.isEmpty()) return
        project.logger.warn(
            "molt: ${project.path} 的工程依赖 ${compileOnly.sorted().joinToString()} 只出现在编译期" +
                "（compileOnly），既不会被合并进 AAR，POM 也无法声明它们。" +
                "消费方在编译期会缺这些类——需要自包含请改用 api/implementation；" +
                "若确实由消费方提供，忽略本提示。",
        )
    }

    /**
     * 单模块模式（`mode = single` 或全部 exclude）下，运行时依赖里仍有
     * 工程模块：POM 无法声明它们，交付出去会缺类和资源。这里提前提示，
     * 而不是等到消费方 link / 运行时才炸。
     */
    private fun warnUndeclaredProjectDependencies(project: Project, variant: Variant) {
        val projectDeps = runCatching {
            variant.runtimeConfiguration.incoming.resolutionResult.allComponents
                .mapNotNull { component ->
                    (component.id as? org.gradle.api.artifacts.component.ProjectComponentIdentifier)?.projectPath
                }
                .filter { it != project.path }
                .distinct()
                .sorted()
        }.getOrElse { emptyList() }
        if (projectDeps.isEmpty()) return
        project.logger.warn(
            "molt: ${project.path} 按单模块模式产出，但它（含传递）依赖工程 ${projectDeps.joinToString()}。" +
                "POM 无法声明工程依赖，交付出去会缺类和资源；" +
                "需要自包含请把 aarPackage.mode 设为 merge。",
        )
    }

    /**
     * POM 的 `<dependencies>`：只列**直接的外部模块依赖**。
     *
     * - 工程依赖没有坐标，写不进 POM（它们已经被合并进 AAR）
     * - 传递依赖交给 Maven 解析，不重复声明
     * - 用运行时类路径：与合并范围保持一致，`implementation` 依赖也算消费方需要的东西
     * - 用解析结果而不是 `dependencies`：后者在样例上实测为 0 条，会把 POM 清空
     */
    private fun collectPomDependencies(project: Project, variant: Variant): List<String> =
        runCatching {
            variant.runtimeConfiguration.incoming.resolutionResult.root.dependencies
                .mapNotNull { dependency ->
                    (dependency as? org.gradle.api.artifacts.result.ResolvedDependencyResult)
                        ?.selected?.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier
                }
                .map { "${it.group}:${it.module}:${it.version}" }
                .distinct()
                .sorted()
        }.getOrElse { error ->
            // 这里吞掉异常会让 POM 静默变空：消费方拿不到外部依赖，运行时才 ClassNotFound。
            throw GradleException(
                "molt: ${project.path} 解析运行时依赖失败，无法写出正确的 POM：" +
                    "${error.message}。请先修复依赖解析（mvn/gradle 报错通常是仓库或版本冲突）。",
            )
        }



    /**
     * 声明级工程依赖路径（不解析 configuration）。
     *
     * 只用于 `dependsOn`：多写少写都不影响正确性——传递依赖的 bundle 任务本来就是
     * 上游 bundle 任务的依赖，列全闭包反而会让配置期解析 configuration。
     */
    private fun declaredProjectDependencies(variant: Variant): List<String> =
        runCatching {
            variant.runtimeConfiguration.dependencies
                .filterIsInstance<org.gradle.api.artifacts.ProjectDependency>()
                .map { it.path }
                .distinct()
                .sorted()
        }.getOrElse { emptyList() }

    /** 运行时闭包里的工程依赖路径（不含自己）。 */
    private fun projectDependencyPaths(project: Project, variant: Variant): List<String> =
        runCatching {
            variant.runtimeConfiguration.incoming.resolutionResult.allComponents
                .mapNotNull { component ->
                    (component.id as? org.gradle.api.artifacts.component.ProjectComponentIdentifier)?.projectPath
                }
                .filter { it != project.path }
                .distinct()
                .sorted()
        }.getOrElse { emptyList() }

    /**
     * @param skipNonAndroidProjects 纯 java-library 模块没有 `bundle<Variant>Aar`。
     *   整包模式要合并它们，只能失败；单模块模式根本不合并，跳过即可（只是拿不到它们的
     *   资源/类名做引用归因，不影响产物）。
     */
    private fun resolveEmbedAarTasks(
        project: Project,
        paths: List<String>,
        variantName: String,
        skipNonAndroidProjects: Boolean = false,
    ): List<Pair<Project, TaskProvider<Task>>> {
        if (paths.isEmpty()) return emptyList()
        val taskName = "bundle${variantCapitalizedName(variantName)}Aar"
        return paths.mapNotNull { path ->
            val embedProject = project.project(path)
            project.evaluationDependsOn(path)
            if (embedProject.tasks.findByName(taskName) == null) {
                if (skipNonAndroidProjects) {
                    project.logger.info(
                        "molt: $path 没有 $taskName 任务（纯 Java 模块？），单模块模式下跳过依赖归因。",
                    )
                    return@mapNotNull null
                }
                val available = embedProject.tasks.names
                    .filter { it.startsWith("bundle") && it.endsWith("Aar") }
                    .sorted()
                throw GradleException(
                    "molt: 合并范围内的 $path 没有 $taskName 任务。" +
                        "整包模式只能合并 com.android.library 模块；纯 Java 模块（java-library / kotlin-jvm）" +
                        "目前不能合并进去。变体名同样要与入口模块（$variantName）一致。" +
                        "可用的 AAR 任务：${available.ifEmpty { listOf("（无，检查是否应用了 com.android.library）") }}",
                )
            }
            embedProject to embedProject.tasks.named(taskName)
        }
    }
}
