package io.github.amsonix.molt

import io.github.amsonix.molt.internal.transform.AarAssetsCallSiteConfig
import io.github.amsonix.molt.internal.bundle.AarClassRenamer
import io.github.amsonix.molt.internal.bundle.ClassStringEncryptionLeakCheck
import io.github.amsonix.molt.internal.bundle.warnIfClassStringEncryptionLeaks
import io.github.amsonix.molt.internal.bundle.AssetsEncryptConfig
import io.github.amsonix.molt.internal.bundle.AssetsProtectionConfig
import io.github.amsonix.molt.internal.bundle.AssetsProtectionEngine
import io.github.amsonix.molt.internal.bundle.DexPerturbationConfig
import io.github.amsonix.molt.internal.transform.StringEncryptor
import io.github.amsonix.molt.internal.transform.StringEncryptionConfig
import io.github.amsonix.molt.internal.transform.StringEncryptConfigFactory
import io.github.amsonix.molt.internal.bundle.ZipAssetEncryptor
import io.github.amsonix.molt.internal.bundle.ZipPostR8RenameProcessor
import io.github.amsonix.molt.internal.bundle.AarResourceRenamer
import io.github.amsonix.molt.internal.bundle.AarZipEntries
import io.github.amsonix.molt.internal.keep.AarResourceKeepVerifier
import io.github.amsonix.molt.internal.keep.KeepXmlParser
import io.github.amsonix.molt.internal.rename.RenameMapping
import io.github.amsonix.molt.internal.aar.AarPackageMerger
import io.github.amsonix.molt.internal.aar.AarR8Mapping
import io.github.amsonix.molt.internal.aar.AarPackageSelfCheck
import io.github.amsonix.molt.internal.aar.AarPackageSource
import io.github.amsonix.molt.internal.aar.AarAapt2LinkCheck
import io.github.amsonix.molt.internal.aar.AarComponentRename
import io.github.amsonix.molt.internal.aar.AarPackageBuildException
import io.github.amsonix.molt.internal.aar.AarPomWriter
import io.github.amsonix.molt.internal.aar.AarR8Rules
import io.github.amsonix.molt.internal.aar.AarResourceConflictPolicy
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import javax.inject.Inject
import java.util.jar.JarInputStream
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * AAR 整包模式（fat AAR）：把入口模块与 embed 的工程依赖合并成一个自包含 AAR。
 *
 * 整条依赖链合成的一个包。合并之后所有资源名/类名都在同一个 namespace 下，
 * 改名不再有跨模块一致性问题——这也是资源名混淆唯一能安全启用的形态。
 *
 * 产物只写入 library 的 build 输出目录；mapping 等中间文件不进入 AAR。
 */
@CacheableTask
abstract class MoltObfuscateAarPackageTask : DefaultTask() {

    /** 资源名混淆产出的 R 字段映射，供 classes.jar 改写复用。 */
    private var resourceFieldMapping: Map<String, String> = emptyMap()

    /** 合并时收集到的 keep 规则里，确实存在于包内的精确限定名。 */
    private var keepQualifiers: List<String> = emptyList()

    @get:Input
    abstract val projectPackagePrefixes: ListProperty<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val entryAar: RegularFileProperty

    /** embed 的 raw AAR，顺序即优先级（越靠前越优先）。 */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val embedAars: ConfigurableFileCollection

    /** 与 [embedAars] 一一对应的工程路径，仅用于报告；顺序变化需要让任务失效。 */
    @get:Input
    abstract val embedLabels: ListProperty<String>

    /** 入口模块的 namespace（整包唯一的命名空间）。 */
    @get:Input
    abstract val namespace: Property<String>

    /** 入口模块的工程路径，仅用于报告。 */
    @get:Input
    abstract val entryLabel: Property<String>

    /** 单模块模式：`embed` 为空，包里只有入口模块自己。 */
    @get:Input
    abstract val singleModuleMode: Property<Boolean>

    /** 合并阶段发现的依赖 namespace；混淆后自检沿用同一份，"已被合并掉"仍然是违规。 */
    private var mergedNamespaces: Set<String> = emptySet()

    @get:Input
    abstract val conflictPolicy: Property<String>

    @get:Input
    abstract val artifactFileName: Property<String>

    /** 资源名混淆的 seed（与 app/library 通道同一套命名派生）。 */
    @get:Input
    abstract val seed: Property<Int>

    /** AAR 整包默认开启资源名混淆——这正是整包模式存在的理由。 */
    @get:Input
    abstract val resourceNameObfuscateEnabled: Property<Boolean>

    @get:Input
    abstract val obfuscateAttrNames: Property<Boolean>

    /** 工程里显式声明/发现的 keep 文件；合并包内 res/raw 下的 XML 也会被解析。 */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val resourceKeepFiles: ConfigurableFileCollection

    @get:Input
    abstract val stringEncryptEnabled: Property<Boolean>

    /** 字符串加密主密钥（32 位十六进制）；未设置时回退到旧的 seed 派生。 */
    @get:Optional
    @get:Input
    abstract val keyHex: Property<String>

    @get:Input
    abstract val stringEncryptExcludePatterns: ListProperty<String>

    @get:Input
    abstract val stringEncryptKeepStrings: ListProperty<String>

    @get:Input
    abstract val stringEncryptPerSitePatterns: ListProperty<String>

    /** 解密入口数量；必须与生成 Fog helper 的任务一致（默认 4）。 */
    @get:Input
    abstract val decryptVariants: Property<Int>

    /** 字符串自检门禁：fail / warn / off（AAR 的 class-file 产物，1.6）。 */
    @get:Input
    abstract val stringEncryptGate: Property<String>

    @get:Input
    abstract val fogDescriptor: Property<String>

    @get:Input
    abstract val dexPerturbEnabled: Property<Boolean>

    @get:Input
    abstract val dexPerturbIntensity: Property<String>

    @get:Input
    abstract val assetsProtectEnabled: Property<Boolean>

    @get:Input
    abstract val assetsProtectFilePatterns: ListProperty<String>

    @get:Input
    abstract val assetsProtectJunkFileCount: Property<Int>

    @get:Input
    abstract val assetsProtectExcludePatterns: ListProperty<String>

    @get:Input
    abstract val assetsEncryptEnabled: Property<Boolean>

    @get:Input
    abstract val assetsEncryptFilePatterns: ListProperty<String>

    @get:Input
    abstract val fogAssetsDescriptor: Property<String>

    @get:Input
    abstract val minifyEnabled: Property<Boolean>

    @get:Input
    abstract val verifyResources: Property<Boolean>

    /** aapt2 可执行文件；解析不到时 link 检查自动跳过。 */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val aapt2Binary: RegularFileProperty

    @get:Inject
    abstract val execOperations: org.gradle.process.ExecOperations

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val androidBootClasspath: ConfigurableFileCollection

    /**
     * 单模块模式下**没有合并进包**的工程依赖 AAR。
     *
     * 用途：判断"某个引用到底是不是断了"。整包模式所有工程依赖都在包里，
     * 找不到就是真断；单模块模式下找不到可能来自外部 Maven 依赖，无法区分。
     * 但这些依赖的资源与类我们拿得到——所以只要引用命中它们，就**确定**是跨模块引用断了，
     * 可以直接 fail，不必降级成提示。
     */
    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val unmergedAars: ConfigurableFileCollection

    /** 沿用的 r8-mapping（`-applymapping`）；没设置就不写这条。 */
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mappingFile: RegularFileProperty

    /** 工程自己在 buildType 里声明的 proguard 规则（`proguard-rules.pro` 等）。 */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val moduleProguardFiles: ConfigurableFileCollection

    /** Junk Code 的包前缀；非空时整包 R8 要 keep 住它，否则会被全部收缩掉。 */
    @get:Input
    abstract val junkPackagePrefix: Property<String>

    @get:Input
    abstract val verifyAarKeep: Property<Boolean>

    @get:Input
    abstract val failOnMissingAarKeep: Property<Boolean>

    @get:Input
    abstract val componentRenameEnabled: Property<Boolean>

    @get:Input
    abstract val viewRenameEnabled: Property<Boolean>

    @get:Input
    abstract val axmlStrictMode: Property<Boolean>

    @get:Input
    abstract val excludeResXmlEntryPatterns: ListProperty<String>

    /** 组件改名时排除的类（同 app 通道的 componentRename.excludePatterns）。 */
    @get:Input
    abstract val componentExcludePatterns: ListProperty<String>

    /** View 改名时排除的类（同 app 通道的 viewRename.excludePatterns）。 */
    @get:Input
    abstract val viewExcludePatterns: ListProperty<String>

    @get:Input
    abstract val pomGroupId: Property<String>

    @get:Input
    abstract val pomArtifactId: Property<String>

    @get:Input
    abstract val pomVersion: Property<String>

    /** 未内联的外部依赖，写成 `group:artifact:version`；embed 的工程依赖不会出现在这里。 */
    @get:Input
    abstract val pomDependencies: ListProperty<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun run() {
        val outputDir = outputDirectory.get().asFile
        // 保留上一轮的 class-file 门禁报告：outputDir 会被清空，而 evidence 复用需要读旧报告。
        val previousGateReport = File(outputDir, "string-gate-report-aar.txt")
            .takeIf { it.isFile }?.readText(Charsets.UTF_8)
        outputDir.deleteRecursively()
        outputDir.mkdirs()

        val stage = File(outputDir, "work/stage")
        val sources = collectSources()
        val policy = AarResourceConflictPolicy.from(conflictPolicy.get())
        val merged = AarPackageMerger.merge(
            sources = sources,
            namespace = namespace.get(),
            policy = policy,
            workDir = File(outputDir, "work"),
        )
        val selfCheck = AarPackageSelfCheck.verify(
            stageDir = merged.stageDir,
            namespace = merged.namespace,
            resourceNames = merged.resourceNames,
            mergedNamespaces = merged.mergedNamespaces,
            externalResourcePolicy = externalRefPolicy(),
            unmergedResourceNames = unmergedDependencyResources(),
            unmergedClassNames = unmergedDependencyClasses(),
        )
        mergedNamespaces = merged.mergedNamespaces
        if (singleModuleMode.get() && minifyEnabled.get()) {
            logger.warn(
                "molt: 单模块模式下 R8 只看得见本模块的类；被宿主按名引用的类" +
                    "（组件/View/反射入口）靠 keep 规则保住，漏一个就会在消费方断。",
            )
        }
        warnConsumerRulesGap(merged.stageDir)
        val linkResult = runLinkCheck(merged.stageDir, outputDir)
        val linkErrors = linkResult.errors
        if (linkErrors.isNotEmpty()) {
            if (singleModuleMode.get()) {
                logger.warn(
                    "molt: aapt2 link 报告 ${linkErrors.size} 条资源引用问题（单模块模式：仅提示）。" +
                        "详见 ${File(outputDir, "link-check.txt").absolutePath}",
                )
            } else {
                throw AarPackageBuildException(
                    "AAR 整包 aapt2 link 失败（${linkErrors.size} 条）：\n" +
                        linkErrors.take(20).joinToString("\n") { "  - $it" } +
                        "\n合并后的包必须自包含：把缺失的资源所属模块放进合并范围（aarPackage.mode = merge，用 excludeDeps 排除已单独发布的模块）。",
                )
            }
        }
        writeReports(outputDir, sources, merged.report, selfCheck)
        val outputAar = File(outputDir, artifactFileName.get())
        zipStage(merged.stageDir, outputAar)
        merged.stageDir.deleteRecursively()
        val workDir = File(outputDir, "work")
        runR8(outputAar, workDir, outputDir, linkResult.keepRules)

        // 1) 收集改名计划（都在"名字还是原样"的时候算）
        // r8Enabled 时就沿用 R8 给的名字（同一次混淆、同一个 __molt 前缀），
        // 否则用 seed 派生（组件改名可以独立于 R8 开启）。
        val r8ClassMapping = if (minifyEnabled.get()) {
            AarR8Mapping.parse(File(outputDir, "r8-mapping.txt"))
        } else {
            emptyMap()
        }
        val componentPlan = AarComponentRename.plan(
            aar = outputAar,
            seed = seed.get(),
            renameComponents = componentRenameEnabled.get(),
            renameViews = viewRenameEnabled.get(),
            componentExcludePatterns = componentExcludePatterns.get(),
            viewExcludePatterns = viewExcludePatterns.get(),
            targetPackagePrefix = if (r8ClassMapping.isEmpty()) "${namespace.get()}.__molt" else null,
            r8Mapping = r8ClassMapping,
        )
        val resourceResult = if (resourceNameObfuscateEnabled.get()) {
            applyResourceNameObfuscation(outputAar, outputDir)
        } else {
            null
        }

        // 2) 一次 classes.jar 改写：类名 + R 字段 + 字符串加密 + 扰动 + assets 调用点
        applyCodeAndAssetProtections(outputAar, workDir, componentPlan?.merged(), previousGateReport)

        // 3) manifest / res XML 里的全类名引用
        if (componentPlan != null) rewriteFqcnReferences(outputAar, componentPlan)

        // 4) 资源名（路径 / values / R.txt）
        if (resourceResult != null) AarResourceRenamer.patchZipInPlace(outputAar, resourceResult)
        writePom(outputDir)
        verifyKeep(outputAar, outputDir)
        reVerify(outputAar, workDir, outputDir)
        logger.lifecycle(
            "molt: aar package renamed ${resourceResult?.entries?.size ?: 0} resources, " +
                "${componentPlan?.merged()?.entries()?.size ?: 0} classes",
        )
        logger.lifecycle(
            "molt: aar package ${namespace.get()} <- ${sources.joinToString(" + ") { it.label }} " +
                "(${merged.resourceNames.size} resources)",
        )
    }

    private fun collectSources(): List<AarPackageSource> {
        val entryFile = entryAar.get().asFile
        val labels = embedLabels.get()
        // 这里才把"任务输出集合"变成具体文件：执行期文件已就位，可以安全过滤与校验。
        // 顺序必须与 embedLabels 一致：文件集合按 provider 给出的模块顺序插入，
        // 这里只过滤、不排序（排序会按绝对路径重排，标签就错位了）。
        val embedFiles = embedAars.files
            .filter { it.isFile && it.extension.equals("aar", ignoreCase = true) }
        require(labels.size == embedFiles.size) {
            "molt: 待合并模块与 AAR 数量不一致：标签 ${labels.size} 个（${labels.joinToString()}），" +
                "AAR ${embedFiles.size} 个（${embedFiles.joinToString { it.name }}）。" +
                "每个被合并的模块应恰好产出一个 .aar；请确认它们是 com.android.library 且变体名一致。"
        }
        val sources = mutableListOf(
            AarPackageSource(
                label = entryLabel.get(),
                aar = entryFile,
                namespace = readNamespace(entryFile),
                priority = 0,
            ),
        )
        embedFiles.forEachIndexed { index, file ->
            sources += AarPackageSource(
                label = labels[index],
                aar = file,
                namespace = readNamespace(file),
                priority = index + 1,
            )
        }
        return sources
    }

    private fun readNamespace(aar: File): String {
        ZipFile(aar).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml")
                ?: throw io.github.amsonix.molt.internal.aar.AarPackageBuildException(
                    "$aar 内没有 AndroidManifest.xml",
                )
            val bytes = zip.getInputStream(entry).use { it.readBytes() }
            val document = io.github.amsonix.molt.internal.aar.AarXml.parse(bytes)
            return document.documentElement?.getAttribute("package").orEmpty()
        }
    }

    /**
     * manifest 的 `android:name` 与 res XML 里的全类名标签，跟着类名一起改。
     * 复用 app/AAR 通道同一个 zip XML 改写器。
     */
    private fun rewriteFqcnReferences(aar: File, plan: AarComponentRename.Plan) {
        ZipPostR8RenameProcessor.processZipInPlace(
            aar,
            ZipPostR8RenameProcessor.Config(
                componentMapping = plan.components,
                viewMapping = plan.views,
                axmlStrictMode = axmlStrictMode.get(),
                projectPackagePrefixes = projectPackagePrefixes.get(),
                excludeResXmlEntryPatterns = excludeResXmlEntryPatterns.get(),
                onWarning = { logger.warn("sdk package: $it") },
                onInfo = { logger.info("sdk package: $it") },
            ),
        )
    }


    /**
     * 在合并后的完整类图上跑一次 R8——这是整包模式的核心价值。
     *
     * AGP 在 AAR 场景做不到：库变体的 R8 看不到消费方，app 的 R8 又看不到独立的 AAR。
     * keep 规则由 [AarR8Rules] 生成（对外 API + manifest 组件 + res XML 里的自定义 View + Fog 运行时）。
     *
     * 直接调用 **AGP 内嵌的 R8**。
     *
     * `com.android.tools.build:builder` 里带着完整的 R8（不是独立 Maven 依赖），
     * 所以插件 `compileOnly(AGP)` 之后就能直接用，无需额外下载、无需 fork 进程。
     * 代价是 R8 版本跟随 AGP（8.0.2 → 8.0.46，9.3.x → 9.3.16），
     * 同一份 keep 规则在不同 AGP 上产出可能略有差异。
     */
    private fun runEmbeddedR8(
        inputJar: File,
        outputJar: File,
        mapping: File,
        rules: File,
        workDir: File,
    ) {
        try {
            val command = com.android.tools.r8.R8Command.builder()
                .addProgramFiles(inputJar.toPath())
                .addLibraryFiles(androidBootClasspath.files.map { it.toPath() })
                .addProguardConfigurationFiles(rules.toPath())
                .setMode(com.android.tools.r8.CompilationMode.RELEASE)
                .setOutput(outputJar.toPath(), com.android.tools.r8.OutputMode.ClassFile)
                .setProguardMapOutputPath(mapping.toPath())
                .build()
            com.android.tools.r8.R8.run(command)
        } catch (e: com.android.tools.r8.CompilationFailedException) {
            throw AarPackageBuildException(
                "AAR 整包 R8 失败：${e.message}\n" +
                    "常见原因：keep 规则漏了被 manifest / res XML / 反射按名引用的类，或缺少 library jar。\n" +
                    "输入 jar 与规则保留在 ${workDir.absolutePath}（r8-input.jar / r8-rules.pro）。",
            )
        } catch (e: NoClassDefFoundError) {
            throw AarPackageBuildException(
                "找不到 AGP 内嵌的 R8（${e.message}）。整包模式依赖 com.android.tools.build:builder " +
                    "自带的 R8；请确认 AGP 在插件的运行时 classpath 上。",
            )
        }
    }

    private fun runLinkCheck(stageDir: File, outputDir: File): AarAapt2LinkCheck.Result {
        if (!verifyResources.get()) {
            return AarAapt2LinkCheck.Result(false, emptyList(), "", "# molt aapt2 link check\ndisabled\n")
        }
        val result = AarAapt2LinkCheck.analyze(
            stageDir = stageDir,
            namespace = namespace.get(),
            androidJar = androidBootClasspath.files.firstOrNull { it.name == "android.jar" },
            // aapt2 拿不到（旧 AGP + 没装 build-tools）时不让构建失败，只是跳过这项检查
            aapt2 = aapt2Binary.orNull?.asFile,
            workDir = File(outputDir, "work"),
            exec = execOperations,
        )
        File(outputDir, "link-check.txt").writeText(result.report, Charsets.UTF_8)
        if (!result.executed) {
            logger.info("molt: aapt2 link 检查跳过（aapt2 不可用）")
        } else {
            logger.lifecycle("molt: aar package aapt2 link check done (${result.errors.size} errors)")
        }
        return result
    }


    /**
     * aapt2 的 `--proguard` 会给「layout 里出现的 View」生成 `-keep class X { <init>(...); }`，
     * 这条比我们的 `-keep,allowobfuscation` 更严，会把 R8 改名挡掉。
     * 决定让 R8 改名 View 时，把这几个类的 `-keep` 放宽成 `-keep,allowobfuscation`。
     */
    private fun relaxAaptKeepForRenamedViews(
        aar: File,
        aaptKeepRules: String,
        allowR8RenameViews: Boolean,
    ): String {
        if (!allowR8RenameViews) return aaptKeepRules
        val views = AarR8Rules.xmlViewClasses(aar)
        if (views.isEmpty()) return aaptKeepRules
        return aaptKeepRules.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("-keep class ") && views.any { trimmed.contains(" $it ") }) {
                line.replaceFirst("-keep class ", "-keep,allowobfuscation class ")
            } else {
                line
            }
        }
    }

    private fun runR8(aar: File, workDir: File, outputDir: File, aaptKeepRules: String = "") {
        if (!minifyEnabled.get()) return
        workDir.mkdirs()
        val inputJar = File(workDir, "r8-input.jar")
        val outputJar = File(workDir, "r8-output.jar")
        val rules = File(workDir, "r8-rules.pro")
        extractEntry(aar, "classes.jar", inputJar)
        // 合并后 AAR 里的 proguard.txt 是各模块 consumer-rules.pro 的并集 +
        // 我们自己生成的公开 API 规则。它也喂给整包自己的 R8——
        // 否则用户按 AGP 标准通道声明的 keep（反射 / ServiceLoader 入口）在整包里不生效。
        val consumerRules = readEntryText(aar, "proguard.txt")
        // 组件/View 改名如果走 R8 的名字，就先让 R8 允许给它们改名（但别删掉）。
        // R8 没开时只能自己派生名字，此时保持严格 keep。
        val renameViaR8 = minifyEnabled.get()
        val allowR8RenameComponents = componentRenameEnabled.get() && renameViaR8
        val allowR8RenameViews = viewRenameEnabled.get() && renameViaR8
        rules.writeText(
            buildString {
                mappingFile.orNull?.asFile?.takeIf { it.isFile }?.let { mapping ->
                    appendLine("-applymapping ${mapping.absolutePath}")
                }
                append(AarR8Rules.build(
                    aar = aar,
                    namespace = namespace.get(),
                    junkPackagePrefix = junkPackagePrefix.getOrElse(""),
                    allowObfuscateComponents = allowR8RenameComponents,
                    allowObfuscateViews = allowR8RenameViews,
                ))
                val moduleRules = moduleProguardFiles.files
                    .filter { it.isFile }
                    .joinToString("\n") { file ->
                        "# from ${file.name}\n" + file.readText(Charsets.UTF_8).trim()
                    }
                if (moduleRules.isNotBlank()) {
                    appendLine()
                    appendLine("# --- project proguard files (buildTypes.*.proguardFiles) ---")
                    appendLine(moduleRules)
                }
                if (consumerRules.isNotBlank()) {
                    appendLine()
                    appendLine("# --- packaged consumer rules (consumer-rules.pro) ---")
                    appendLine(consumerRules.trim())
                }
                if (aaptKeepRules.isNotBlank()) {
                    appendLine()
                    appendLine("# --- aapt2 link --proguard ---")
                    appendLine(relaxAaptKeepForRenamedViews(aar, aaptKeepRules, allowR8RenameViews).trim())
                }
            },
            Charsets.UTF_8,
        )
        val mapping = File(outputDir, "r8-mapping.txt")
        runEmbeddedR8(inputJar, outputJar, mapping, rules, workDir)
        replaceEntry(aar, "classes.jar", outputJar.readBytes())
        inputJar.delete()
        outputJar.delete()
        logger.lifecycle("molt: aar package R8 shrink+rename done (${mapping.length() / 1024}KB mapping)")
    }

    private fun extractEntry(aar: File, name: String, target: File) {
        ZipFile(aar).use { zip ->
            val entry = zip.getEntry(name) ?: throw AarPackageBuildException("$aar 内没有 $name")
            zip.getInputStream(entry).use { stream ->
                target.outputStream().buffered().use { stream.copyTo(it) }
            }
        }
    }

    /** 替换（或新增）AAR 内的一个条目。 */
    /**
     * 消费方规则的覆盖检查。
     *
     * `proguard-rules.pro` 只保护**我们自己**跑的 R8；保护消费方的规则要放在
     * `consumer-rules.pro`（AGP 会把它打进 AAR 的 `proguard.txt`）。两处写漏一处，
     * 构建照样是绿的，坏在消费方打包时——所以这里主动点出来。
     */
    private fun warnConsumerRulesGap(stageDir: File) {
        val moduleSpecs = moduleProguardFiles.files
            .filter { it.isFile }
            .flatMap { keepClassSpecs(it.readText(Charsets.UTF_8)) }
            .distinct()
        if (moduleSpecs.isEmpty()) return
        val packagedText = File(stageDir, "proguard.txt")
            .takeIf { it.isFile }?.readText(Charsets.UTF_8).orEmpty()
        val packagedSpecs = keepClassSpecs(packagedText)
        val uncovered = moduleSpecs.filterNot { spec -> packagedSpecs.any { covers(it, spec) } }
        if (uncovered.isEmpty()) return
        logger.warn(
            "molt: 这些 -keep class 只写在了工程的 proguard 规则里，AAR 的 proguard.txt" +
                "（消费方 R8 会读）没有覆盖它们：\n" +
                uncovered.take(10).joinToString("\n") { "  - $it" } +
                "\n消费方打包时仍可能删掉/改名它们。请把它们同步写进 consumer-rules.pro，" +
                "并确认 buildTypes 里声明了 consumerProguardFiles。",
        )
    }

    /** `cover` 这条 packged 规则是否能覆盖 `spec`（同名或更宽的包前缀）。 */
    private fun covers(cover: String, spec: String): Boolean {
        if (cover == spec) return true
        val coverPkg = cover.removeSuffix(".**").removeSuffix(".*")
        val specPkg = spec.removeSuffix(".**").removeSuffix(".*")
        if (coverPkg.isEmpty()) return false
        return specPkg == coverPkg || specPkg.startsWith("$coverPkg.")
    }

    /** 从 proguard 规则里抽 `-keep ... class <spec>` 的类名部分。 */
    private fun keepClassSpecs(text: String): List<String> =
        text.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("-keep") && it.contains(" class ") }
            .mapNotNull { line ->
                line.substringAfter(" class ").trim().substringBefore('{').trim().takeIf { it.isNotEmpty() }
            }
            .toList()

    /**
     * 未合并的工程依赖里的资源名（`type/name`）。
     *
     * 只在单模块模式非空：这些资源不在包里、也不在 POM 里，所以本模块引用到它们就是**确定断裂**，
     * 可以直接 fail，不必像"无法归因的包外引用"那样降级成提示。
     */
    private fun unmergedDependencyResources(): Set<String> {
        val files = unmergedAars.files.filter { it.isFile }
        if (files.isEmpty()) return emptySet()
        val names = linkedSetOf<String>()
        files.forEach { aar ->
            ZipFile(aar).use { zip ->
                val entry = zip.getEntry("R.txt") ?: return@use
                val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                text.lineSequence().forEach { line ->
                    // int string foo 0x0 / int[] styleable Bar { ... }
                    val parts = line.trim().split(Regex("\\s+"))
                    if (parts.size >= 3 && (parts[0] == "int" || parts[0] == "int[]")) {
                        names += "${parts[1]}/${parts[2]}"
                    }
                }
            }
        }
        return names
    }

    /** 未合并的工程依赖里的类名（点分）。 */
    private fun unmergedDependencyClasses(): Set<String> {
        val files = unmergedAars.files.filter { it.isFile }
        if (files.isEmpty()) return emptySet()
        val classes = linkedSetOf<String>()
        files.forEach { aar ->
            ZipFile(aar).use { zip ->
                val entry = zip.getEntry("classes.jar") ?: return@use
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                JarInputStream(bytes.inputStream()).use { jar ->
                    while (true) {
                        val next = jar.nextJarEntry ?: break
                        if (next.name.endsWith(".class")) {
                            classes += next.name.removeSuffix(".class").replace('/', '.')
                        }
                    }
                }
            }
        }
        return classes
    }

    /** 读 AAR 里某个文本条目；条目不存在返回空串，读取失败则抛出（不静默当成空）。 */
    private fun readEntryText(aar: File, name: String): String {
        java.util.zip.ZipFile(aar).use { zip ->
            val entry = zip.getEntry(name) ?: return ""
            return zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
        }
    }

    private fun replaceEntry(aar: File, name: String, bytes: ByteArray) {
        val temp = File(aar.parentFile, aar.name + ".tmp")
        var replaced = false
        val written = linkedSetOf<String>()
        ZipFile(aar).use { zipIn ->
            ZipOutputStream(temp.outputStream().buffered()).use { zipOut ->
                zipIn.entries().asSequence().forEach { entry ->
                    if (entry.isDirectory) return@forEach
                    if (!written.add(entry.name)) return@forEach
                    val content = if (entry.name == name) {
                        replaced = true
                        bytes
                    } else {
                        zipIn.getInputStream(entry).use { it.readBytes() }
                    }
                    zipOut.putNextEntry(AarZipEntries.entry(entry.name))
                    zipOut.write(content)
                    zipOut.closeEntry()
                }
                if (!replaced) {
                    zipOut.putNextEntry(AarZipEntries.entry(name))
                    zipOut.write(bytes)
                    zipOut.closeEntry()
                }
            }
        }
        temp.copyTo(aar, overwrite = true)
        temp.delete()
    }

    /**
     * 在**合并后的单一 AAR** 上做资源名混淆。
     *
     * 这是整包模式的核心价值：改名时所有引用都在同一个包里，不存在跨模块一致性问题。
     * R 类字段名由 [AarClassRenamer] 改写 classes.jar 完成（AAR 里没有 R.class，
     * 消费方按 R.txt 重新生成，所以只需保证字节码里的字段名与 R.txt 一致）。
     */
    private fun applyResourceNameObfuscation(aar: File, outputDir: File): AarResourceRenamer.Result? {
        val keepRules = mergedKeepRules(aar)
        val presentBefore = AarResourceKeepVerifier.readQualifiers(aar)
        keepQualifiers = keepRules
            .filter { !it.name.contains('*') && !it.name.contains('?') }
            .map { "${it.type}/${it.name}" }
            .filter { it in presentBefore }
            .distinct()
        val result = AarResourceRenamer.buildMapping(
            aar = aar,
            seed = seed.get(),
            keepRules = keepRules,
            namePrefix = io.github.amsonix.molt.internal.util.ObfuscateNaming.namespaceFingerprint(
                namespace.get(),
            ),
        )
        if (result.entries.isEmpty()) return null
        resourceFieldMapping = result.fieldMapping
        File(outputDir, "resource-mapping.txt").writeText(result.mappingText(), Charsets.UTF_8)
        return result
    }

    /** keep 规则来自两处：工程里声明/发现的 keep 文件，以及合并包内 res/raw 下的 XML。 */
    private fun mergedKeepRules(aar: File): List<KeepXmlParser.KeepResource> {
        val rules = linkedSetOf<KeepXmlParser.KeepResource>()
        rules += KeepXmlParser.mergeKeepXmlFiles(resourceKeepFiles.files)
        if (!obfuscateAttrNames.getOrElse(false)) {
            // 默认保留 attr 名：AttributeSet.getAttributeName() 与消费方 XML 都按名字引用。
            rules += KeepXmlParser.KeepResource("attr", "*")
        }
        ZipFile(aar).use { zip ->
            zip.entries().asSequence()
                .filter { it.name.startsWith("res/raw/") && it.name.endsWith(".xml") }
                .forEach { entry ->
                    val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    if (text.contains("tools:keep") || text.contains("tools:discard")) {
                        rules += KeepXmlParser.parseKeepXml(text)
                    }
                }
        }
        return rules.toList()
    }

    /**
     * 一次 ASM 通过完成 classes.jar 的全部改写：R 字段名、字符串加密、nop 扰动、assets 调用点。
     * 与单模块 AAR 变换同一套引擎，只是作用在合并后的包上。
     */
    private fun rewriteClasses(aar: File, workDir: File, codeMapping: RenameMapping?): AarClassRenamer.Result? {
        val fieldMapping = resourceFieldMapping
        val encryptConfig = if (stringEncryptEnabled.get()) {
            val prefixes = projectPackagePrefixes.get()
            StringEncryptionConfig(
                fogDescriptor = fogDescriptor.get(),
                key = keyHex.orNull?.let(StringEncryptor::keyFromHex) ?: StringEncryptor.deriveKey(seed.get()),
                encryptableR8Types = StringEncryptConfigFactory.buildEncryptableR8Types(
                    r8MappingFile = null,
                    projectPackagePrefixes = prefixes,
                    excludeClassPatterns = stringEncryptExcludePatterns.get(),
                ),
                projectPackagePrefixes = prefixes,
                excludeClassPatterns = stringEncryptExcludePatterns.get(),
                keepStrings = stringEncryptKeepStrings.get().map(::Regex),
                perSitePatterns = stringEncryptPerSitePatterns.getOrElse(emptyList()),
                decryptVariants = decryptVariants.get(),
            )
        } else {
            null
        }
        val perturbConfig = if (dexPerturbEnabled.get()) {
            DexPerturbationConfig(seed.get(), dexPerturbIntensity.get())
        } else {
            null
        }
        // 只有合并包里确实存在入口的 FogAssets 类时才改写调用点，否则会引用到不存在的类。
        val assetsCallSite = if (assetsEncryptEnabled.get() &&
            assetsEncryptFilePatterns.get().isNotEmpty() &&
            containsClass(aar, fogAssetsDescriptor.get())
        ) {
            AarAssetsCallSiteConfig(fogAssetsDescriptor.get())
        } else {
            null
        }
        val hasCodeMapping = codeMapping != null && codeMapping.entries().isNotEmpty()
        if (fieldMapping.isEmpty() && !hasCodeMapping && encryptConfig == null &&
            perturbConfig == null && assetsCallSite == null
        ) {
            return null
        }
        workDir.mkdirs()
        val inputJar = File(workDir, "classes.jar")
        val outputJar = File(workDir, "classes-renamed.jar")
        ZipFile(aar).use { zip ->
            val entry = zip.getEntry("classes.jar") ?: return null
            zip.getInputStream(entry).use { stream ->
                inputJar.outputStream().buffered().use { stream.copyTo(it) }
            }
        }
        val rewritten = AarClassRenamer.rewriteJar(
            inputJar,
            outputJar,
            codeMapping ?: RenameMapping.fromForward(emptyMap()),
            fieldMapping,
            encryptConfig,
            perturbConfig,
            assetsCallSite,
        )
        val temp = File(workDir, "aar-with-renamed-classes.aar")
        ZipFile(aar).use { zipIn ->
            ZipOutputStream(temp.outputStream().buffered()).use { zipOut ->
                zipIn.entries().asSequence().forEach { entry ->
                    if (entry.isDirectory) return@forEach
                    val bytes = if (entry.name == "classes.jar") {
                        outputJar.readBytes()
                    } else {
                        zipIn.getInputStream(entry).use { it.readBytes() }
                    }
                    zipOut.putNextEntry(AarZipEntries.entry(entry.name))
                    zipOut.write(bytes)
                    zipOut.closeEntry()
                }
            }
        }
        temp.copyTo(aar, overwrite = true)
        inputJar.delete()
        outputJar.delete()
        temp.delete()
        return rewritten
    }

    private fun applyCodeAndAssetProtections(
        aar: File,
        workDir: File,
        codeMapping: RenameMapping?,
        previousGateReport: String? = null,
    ): AarClassRenamer.Result? {
        val rewritten = rewriteClasses(aar, workDir, codeMapping)
        if (assetsProtectEnabled.get() && assetsProtectFilePatterns.get().isNotEmpty()) {
            AssetsProtectionEngine.patchZipInPlace(
                aar,
                AssetsProtectionConfig(
                    seed = seed.get(),
                    filePatterns = assetsProtectFilePatterns.get(),
                    junkFileCount = assetsProtectJunkFileCount.get(),
                    excludePatterns = assetsProtectExcludePatterns.get(),
                    assetsPrefix = "assets/",
                    onInfo = { logger.info("sdk package: $it") },
                ),
            )
        }
        if (assetsEncryptEnabled.get() && assetsEncryptFilePatterns.get().isNotEmpty()) {
            val result = ZipAssetEncryptor.patchZipInPlace(
                aar,
                AssetsEncryptConfig(seed.get(), assetsEncryptFilePatterns.get(), fogAssetsDescriptor.get()),
                "assets/",
            )
            result.warnings.forEach { logger.warn("sdk package: $it") }
        }
        if (stringEncryptEnabled.get()) {
            val manifest = ClassStringEncryptionLeakCheck.manifestOf(
                plaintexts = rewritten?.plaintexts ?: emptySet(),
                constants = rewritten?.constants ?: emptySet(),
                constantCiphers = rewritten?.constantCiphers ?: emptySet(),
            )
            val classesJar = File(workDir, "classes-leak-check.jar")
            ZipFile(aar).use { zip ->
                val entry = zip.getEntry("classes.jar")
                if (entry != null) {
                    zip.getInputStream(entry).use { input ->
                        classesJar.outputStream().buffered().use { input.copyTo(it) }
                    }
                }
            }
            if (classesJar.isFile) {
                val reportFile = File(aar.parentFile, "string-gate-report-aar.txt")
                if (!reportFile.isFile && previousGateReport != null) {
                    reportFile.writeText(previousGateReport, Charsets.UTF_8)
                }
                warnIfClassStringEncryptionLeaks(
                    artifact = classesJar,
                    manifest = manifest,
                    logger = logger,
                    stringEncryptEnabled = true,
                    gate = stringEncryptGate.get(),
                    reportFile = reportFile,
                )
                classesJar.delete()
            }
        }
        return rewritten
    }

    private fun containsClass(aar: File, descriptor: String): Boolean {
        val entryName = descriptor.removePrefix("L").removeSuffix(";") + ".class"
        ZipFile(aar).use { zip ->
            val classesEntry = zip.getEntry("classes.jar") ?: return false
            val bytes = zip.getInputStream(classesEntry).use { it.readBytes() }
            java.util.jar.JarInputStream(java.io.ByteArrayInputStream(bytes)).use { jar ->
                while (true) {
                    val entry = jar.nextJarEntry ?: break
                    if (entry.name == entryName) return true
                    val buffer = ByteArray(8 * 1024)
                    while (jar.read(buffer) >= 0) Unit
                }
            }
        }
        return false
    }

    /**
     * 生成 POM：整包已经把 embed 的依赖内联进来了，所以这里**不再声明**它们；
     * 仍有外部 Maven 依赖时需要人工补 `<dependencies>`（P3 再自动生成）。
     */
    private fun writePom(outputDir: File) {
        val artifact = pomArtifactId.get()
        val version = pomVersion.get()
        val pom = AarPomWriter.write(
            groupId = pomGroupId.get(),
            artifactId = artifact,
            version = version,
            dependencies = pomDependencies.get(),
        )
        File(outputDir, "$artifact-$version.pom").writeText(pom, Charsets.UTF_8)
    }

    /**
     * keep 验包：keep.xml 声明的资源必须仍在（原名）。
     *
     * 与合并/改名后的自检互补——自检验的是"引用是否闭合"，
     * 这里验的是"声明要保留的资源有没有被误改名"。
     */
    private fun verifyKeep(aar: File, outputDir: File) {
        if (!verifyAarKeep.get()) return
        if (keepQualifiers.isEmpty()) {
            // 单模块模式下，keep 声明的资源很可能全部来自未内联的依赖 → 本包看不到，属正常。
            if (singleModuleMode.get()) {
                logger.info(
                    "molt: aar package 单模块模式下 keep 声明的资源都不在本包内（可能来自未内联的依赖），跳过 keep 验包",
                )
                File(outputDir, "keep-verify.txt").writeText(
                    "# molt aar package keep verification\nrequired: 0\n" +
                        "note: 单模块模式；keep 声明的资源均不在本包内\n",
                    Charsets.UTF_8,
                )
                return
            }
            val message = "molt: aar package verifyAarKeep enabled but no exact keep resource found in the package"
            if (failOnMissingAarKeep.get()) error(message)
            logger.warn("$message; skip")
            return
        }
        val result = AarResourceKeepVerifier.verify(aar, keepQualifiers)
        File(outputDir, "keep-verify.txt").writeText(
            buildString {
                appendLine("# molt aar package keep verification")
                appendLine("required: ${keepQualifiers.size}")
                appendLine("present: ${result.present.size}")
                result.missing.forEach { appendLine("missing: $it") }
                appendLine(if (result.success) "ok" else "FAILED")
            },
            Charsets.UTF_8,
        )
        if (result.success) {
            logger.lifecycle("molt: aar package keep verification passed (${result.present.size} resources)")
            return
        }
        val message = "molt: aar package keep verification failed, kept resources renamed or removed: " +
            result.missing.joinToString()
        if (failOnMissingAarKeep.get()) error(message)
        logger.warn(message)
    }

    /** 混淆之后再跑一次自检：改完名字的包同样必须引用闭合。 */
    /** 整包：包外引用必炸 → FAIL；单模块：包外引用可能是未内联依赖 → WARN。 */
    private fun externalRefPolicy(): AarPackageSelfCheck.ExternalRefPolicy =
        if (singleModuleMode.get()) {
            AarPackageSelfCheck.ExternalRefPolicy.WARN
        } else {
            AarPackageSelfCheck.ExternalRefPolicy.FAIL
        }

    private fun reVerify(aar: File, workDir: File, outputDir: File) {
        val dir = File(workDir, "verify")
        dir.deleteRecursively()
        dir.mkdirs()
        ZipFile(aar).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                if (entry.isDirectory) return@forEach
                val target = File(dir, entry.name)
                target.parentFile?.mkdirs()
                zip.getInputStream(entry).use { stream ->
                    target.outputStream().buffered().use { stream.copyTo(it) }
                }
            }
        }
        val resourceNames = AarPackageSelfCheck.collectResourceNames(dir)
        val report = AarPackageSelfCheck.verify(
            stageDir = dir,
            namespace = namespace.get(),
            resourceNames = resourceNames,
            mergedNamespaces = mergedNamespaces,
            externalResourcePolicy = externalRefPolicy(),
            unmergedResourceNames = unmergedDependencyResources(),
            unmergedClassNames = unmergedDependencyClasses(),
        )
        File(outputDir, "self-check-after-rename.txt").writeText(report, Charsets.UTF_8)
        dir.deleteRecursively()
    }

    private fun writeReports(
        outputDir: File,
        sources: List<AarPackageSource>,
        mergeReport: String,
        selfCheck: String,
    ) {
        val header = buildString {
            appendLine("# sources (priority high -> low)")
            sources.forEach { appendLine("${it.priority}: ${it.label} (${it.namespace}) -> ${it.aar.name}") }
            appendLine()
        }
        File(outputDir, "merge-report.txt").writeText(header + mergeReport, Charsets.UTF_8)
        File(outputDir, "self-check.txt").writeText(selfCheck, Charsets.UTF_8)
    }

    private fun zipStage(stage: File, outputAar: File) {
        outputAar.parentFile?.mkdirs()
        val files = stage.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(stage).invariantSeparatorsPath to it }
            .sortedBy { it.first }
            .toList()
        if (files.isEmpty()) {
            throw io.github.amsonix.molt.internal.aar.AarPackageBuildException("合并结果为空，拒绝产出 AAR")
        }
        ZipOutputStream(outputAar.outputStream().buffered()).use { zip ->
            for ((path, file) in files) {
                zip.putNextEntry(AarZipEntries.entry(path))
                // 流式拷贝：大 asset（几百 MB）整块 readBytes 会让峰值内存翻倍
                file.inputStream().buffered().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }
}
