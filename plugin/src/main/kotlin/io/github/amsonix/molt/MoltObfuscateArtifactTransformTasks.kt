package io.github.amsonix.molt

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import io.github.amsonix.molt.internal.util.R8ConfigAnalyzer
import com.android.build.api.artifact.ArtifactTransformationRequest
import com.android.build.api.variant.BuiltArtifact
import io.github.amsonix.molt.internal.bundle.ApkResourceObfuscateEngine
import io.github.amsonix.molt.internal.bundle.ZipAssetEncryptor
import io.github.amsonix.molt.internal.bundle.AssetsProtectionConfig
import io.github.amsonix.molt.internal.bundle.AssetsProtectionEngine
import io.github.amsonix.molt.internal.bundle.ApkSignerHelper
import io.github.amsonix.molt.internal.bundle.ApkZipAligner
import io.github.amsonix.molt.internal.bundle.BundleResourceObfuscateEngine
import io.github.amsonix.molt.internal.bundle.KeepWhitelistConverter
import io.github.amsonix.molt.internal.bundle.SigningConfigSnapshot
import io.github.amsonix.molt.internal.bundle.MoltObfuscateBaselineProfileSync
import io.github.amsonix.molt.internal.bundle.MoltObfuscateTransformVerify
import io.github.amsonix.molt.internal.bundle.IntegrityVerifier
import io.github.amsonix.molt.internal.bundle.NativeLibScanner
import io.github.amsonix.molt.internal.bundle.RawResourceFdScan
import io.github.amsonix.molt.internal.bundle.RawResourcePaths
import io.github.amsonix.molt.internal.bundle.ZipPostR8RenameProcessor
import io.github.amsonix.molt.internal.keep.KeepXmlParser
import java.io.File

@DisableCachingByDefault(because = "Final AAB output depends on signing credentials and external build tools")
abstract class MoltObfuscateTransformBundleTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputBundle: RegularFileProperty

    @get:OutputFile
    abstract val outputBundle: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val keepXmlFiles: ConfigurableFileCollection

    /** Android boot jars for resolving framework reference hierarchy in flatten analysis. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val androidBootClasspath: ConfigurableFileCollection

    @get:Input
    abstract val obfuscationMode: Property<String>

    @get:Input
    abstract val variantName: Property<String>

    @get:Optional
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val incrementalMappingFiles: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val mappingOutputDirectory: DirectoryProperty

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val signingStoreFile: RegularFileProperty

    // 密码不进入 build cache 指纹
    @get:Internal
    abstract val signingStorePassword: Property<String>

    @get:Input
    abstract val signingKeyAlias: Property<String>

    @get:Internal
    abstract val signingKeyPassword: Property<String>

    @get:Input
    abstract val viewRenameEnabled: Property<Boolean>

    @get:Input
    abstract val componentRenameEnabled: Property<Boolean>

    @get:Input
    abstract val allowUnsignedOutput: Property<Boolean>

    @get:Input
    abstract val axmlStrictMode: Property<Boolean>

    @get:Input
    abstract val verifyBundleKeep: Property<Boolean>

    @get:Input
    abstract val failOnMissingBundleKeep: Property<Boolean>

    @get:Input
    abstract val useFirebaseArtifactVerifyBaseline: Property<Boolean>

    @get:Input
    abstract val failOnEmptyArtifactVerifyBaseline: Property<Boolean>

    @get:Input
    abstract val imageAntiDetectBundleFallback: Property<Boolean>

    @get:Input
    abstract val imagePerceptualNoise: Property<Boolean>

    @get:Input
    abstract val metadataScope: Property<String>

    @get:Input
    abstract val bundleImageSeed: Property<Int>

    @get:Input
    abstract val verifyBundleImageAntiDetect: Property<Boolean>

    @get:Input
    abstract val failOnBundleImageAntiDetectFailure: Property<Boolean>

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val imageAntiDetectReport: RegularFileProperty

    @get:Optional
    @get:OutputFile
    abstract val imageAntiDetectReportOutput: RegularFileProperty

    @get:Input
    abstract val excludeResXmlEntryPatterns: org.gradle.api.provider.ListProperty<String>

    @get:Input
    abstract val projectPackagePrefixes: org.gradle.api.provider.ListProperty<String>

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

    @get:Input
    abstract val syncBaselineProfile: Property<Boolean>

    @get:Input
    abstract val failOnBaselineProfileSyncFailure: Property<Boolean>

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val baselineProfileHumanReadable: RegularFileProperty

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedObfuscationMapping: RegularFileProperty

    /**
     * 字符串加密任务写下的明文摘要清单。
     *
     * 用 `@Internal` 而不是 `@InputFile`：没开字符串加密时这个文件根本不存在，
     * 声明成输入会让 Gradle 因为"缺少输入文件"而报错。依赖顺序由 artifact 变换链保证——
     * APK 任务消费的是 R8 之后产物，而加密任务在更早的 CLASSES 阶段。
     */
    @get:Internal
    abstract val stringEncryptManifest: RegularFileProperty

    @get:Input
    abstract val failOnConstantValueLeak: Property<Boolean>

    @get:Input
    abstract val stringEncryptGate: Property<String>

    @get:Input
    abstract val stringEncryptEnabled: Property<Boolean>

    @get:Input
    abstract val stringEncryptExcludePatterns: org.gradle.api.provider.ListProperty<String>

    @get:Input
    abstract val stringEncryptKeepStrings: org.gradle.api.provider.ListProperty<String>

    @get:Input
    abstract val fogDescriptor: Property<String>

    @get:Input
    abstract val controlFlowEnabled: Property<Boolean>

    @get:Input
    abstract val controlFlowIntensity: Property<String>

    @get:Input
    abstract val controlFlowPredicateTier: Property<String>

    /** dex 层基本块平坦化（默认关闭；与 L1/L2 互斥）。 */
    @get:Input
    abstract val controlFlowFlattenEnabled: Property<Boolean>

    @get:Input
    abstract val controlFlowExcludeMethods: org.gradle.api.provider.ListProperty<String>

    /** 合并后的 R8 配置里 keep 规则过宽时是否让构建失败（默认只告警）。 */
    @get:Input
    abstract val r8ConfigAnalysisFail: Property<Boolean>

    @get:Input
    abstract val obfuscateAttrNames: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val expectedCertificateSha256: Property<String>

    @get:Input
    abstract val assetsEncryptEnabled: Property<Boolean>

    @get:Input
    abstract val assetsEncryptFilePatterns: org.gradle.api.provider.ListProperty<String>

    @get:Input
    abstract val fogAssetsDescriptor: Property<String>

    @get:Input
    @get:Optional
    abstract val rawAssetsHelperDescriptor: Property<String>

    @get:Input
    abstract val assetsProtectEnabled: Property<Boolean>

    @get:Input
    abstract val assetsProtectFilePatterns: org.gradle.api.provider.ListProperty<String>

    @get:Input
    abstract val assetsProtectJunkFileCount: Property<Int>

    @get:Input
    abstract val assetsProtectExcludePatterns: org.gradle.api.provider.ListProperty<String>

    init {
        group = "molt"
    }

    @TaskAction
    fun transform() {
        analyzeR8Configuration()
        val keepRules = KeepXmlParser.mergeKeepXmlFiles(keepXmlFiles.files) + attrKeepRules()
        val declaredKeepRules = KeepXmlParser.parseDeclaredKeepXmlFiles(keepXmlFiles.files)
        val inputAab = inputBundle.get().asFile
        // AAB 通道：与 APK 同样是"运行期按名查资源"——base/dex 里找 getIdentifier 的常量名，
        // 再在 base/resources.pb 里反查类型。命中的资源不改名，否则 getIdentifier 返回 0。
        val runtimeLookupKeep = collectRuntimeLookupKeepResourcesForAab(inputAab)
        val whiteList = KeepWhitelistConverter.fromKeepResources(keepRules + runtimeLookupKeep)
        val signing = resolveSigning()
        val mappingInput = incrementalMappingFiles.singleFileOrNull()
        val postR8Config = loadPostR8Config()
        val obfuscateResult = BundleResourceObfuscateEngine.obfuscate(
            BundleResourceObfuscateEngine.Config(
                inputAab = inputAab,
                outputAab = outputBundle.get().asFile,
                whiteList = whiteList,
                obfuscationMode = obfuscationMode.get(),
                mappingFile = mappingInput,
                mappingOutputDir = mappingOutputDirectory.get().asFile,
                signing = signing,
                componentMapping = postR8Config.componentMapping,
                viewMapping = postR8Config.viewMapping,
                stringEncrypt = postR8Config.stringEncrypt,
                axmlStrictMode = axmlStrictMode.get(),
                projectPackagePrefixes = projectPackagePrefixes.get(),
                excludeResXmlEntryPatterns = excludeResXmlEntryPatterns.get(),
                imageAntiDetectBundleFallback = imageAntiDetectBundleFallback.get(),
                imagePerceptualNoise = imagePerceptualNoise.get(),
                imageSeed = bundleImageSeed.get(),
                metadataScope = metadataScope.get(),
                syncBaselineProfile = syncBaselineProfile.get(),
                failOnBaselineProfileSyncFailure = failOnBaselineProfileSyncFailure.get(),
                baselineProfileHumanReadable = baselineProfileHumanReadable.orNull?.asFile,
                obfuscationMapping = mergedObfuscationMapping.orNull?.asFile,
                assetsProtect = if (assetsProtectEnabled.get()) {
                    AssetsProtectionConfig(
                        seed = bundleImageSeed.get(),
                        filePatterns = assetsProtectFilePatterns.get(),
                        junkFileCount = assetsProtectJunkFileCount.get(),
                        excludePatterns = assetsProtectExcludePatterns.get(),
                        assetsPrefix = "base/assets/",
                        onInfo = { info -> logger.info("$name: $info") },
                    )
                } else {
                    null
                },
                assetsEncrypt = PostR8ConfigFactory.assetsEncryptConfig(postR8Inputs(), bundleImageSeed.get()),
                controlFlow = postR8Config.controlFlow,
                androidBootClasspath = androidBootClasspath.files.toList(),
                onWarning = { warning -> logger.warn("$name: $warning") },
                onInfo = { info -> logger.info("$name: $info") },
            ),
        )
        obfuscateResult.rawEncryptSummary?.let { summary -> logger.lifecycle("$name: $summary") }
        MoltObfuscateTransformVerify.appendImagePatchRecords(
            overlayReport = imageAntiDetectReport.orNull?.asFile,
            outputReport = imageAntiDetectReportOutput.orNull?.asFile,
            records = obfuscateResult.imagePatchRecords,
        )
        verifyBundleKeepIfEnabled(
            declaredKeepRules = declaredKeepRules,
            inputAab = inputAab,
        )
        // AAB 同样跑字符串自检（报告名与 APK 的区分，避免两个任务写同一个文件）。
        warnIfStringEncryptionLeaks(
            apk = outputBundle.get().asFile,
            manifest = io.github.amsonix.molt.internal.bundle.StringEncryptionLeakCheck
                .readManifest(stringEncryptManifest.orNull?.asFile),
            logger = logger,
            failOnConstantValueLeak = failOnConstantValueLeak.get(),
            stringEncryptEnabled = stringEncryptEnabled.get(),
            gate = stringEncryptGate.get(),
            manifestFile = stringEncryptManifest.orNull?.asFile,
            reportFileName = "string-gate-report-aab.txt",
            scope = io.github.amsonix.molt.internal.bundle.StringEncryptionLeakCheck.scopeForDex(
                r8MappingFile.orNull?.asFile,
                projectPackagePrefixes.get(),
            ),
        )
        if (verifyBundleImageAntiDetect.get()) {
            MoltObfuscateTransformVerify.verifyBundleImageAntiDetect(
                taskName = name,
                logger = logger,
                bundleFile = outputBundle.get().asFile,
                reportFile = imageAntiDetectReportOutput.orNull?.asFile
                    ?: imageAntiDetectReport.orNull?.asFile,
                fail = failOnBundleImageAntiDetectFailure.get(),
            )
        }
    }

    private fun verifyBundleKeepIfEnabled(
        declaredKeepRules: List<KeepXmlParser.KeepResource>,
        inputAab: File,
    ) {
        if (!verifyBundleKeep.get()) return
        MoltObfuscateTransformVerify.verifyBundleKeep(
            taskName = name,
            logger = logger,
            inputAab = inputAab,
            outputAab = outputBundle.get().asFile,
            declaredKeepRules = declaredKeepRules,
            useFirebaseBaseline = useFirebaseArtifactVerifyBaseline.get(),
            failOnEmptyBaseline = failOnEmptyArtifactVerifyBaseline.get(),
            failOnMissingKeep = failOnMissingBundleKeep.get(),
        )
    }

    /** 默认保留 attr 名（见 [MoltObfuscateExtension.obfuscateAttrNames]）；用一条通配 keep 规则实现。 */
    private fun attrKeepRules(): List<KeepXmlParser.KeepResource> =
        if (obfuscateAttrNames.getOrElse(false)) {
            emptyList()
        } else {
            listOf(KeepXmlParser.KeepResource("attr", "*"))
        }

    private fun resolveSigning(): SigningConfigSnapshot {
        val signing = SigningConfigSnapshot(
            storeFile = signingStoreFile.orNull?.asFile,
            storePassword = signingStorePassword.orNull,
            keyAlias = signingKeyAlias.orNull,
            keyPassword = signingKeyPassword.orNull,
        )
        if (signing.isComplete) return signing
        check(allowUnsignedOutput.get()) {
            "${name}: signing config incomplete (storeFile/passwords/alias). " +
                "Refuse to emit unsigned AAB after molt transform."
        }
        logger.warn(
            "{}: AAB signing config is incomplete; allowUnsignedOutput=true, emitting an unsigned bundle.",
            name,
        )
        return signing
    }

    private fun postR8Inputs(): PostR8ConfigInputs = PostR8ConfigInputs(
        r8MappingFile = r8MappingFile,
        componentMappingJson = componentMappingJson,
        viewMappingJson = viewMappingJson,
        componentRenameEnabled = componentRenameEnabled,
        viewRenameEnabled = viewRenameEnabled,
        axmlStrictMode = axmlStrictMode,
        projectPackagePrefixes = projectPackagePrefixes,
        excludeResXmlEntryPatterns = excludeResXmlEntryPatterns,
        stringEncryptEnabled = stringEncryptEnabled,
        stringEncryptExcludePatterns = stringEncryptExcludePatterns,
        stringEncryptKeepStrings = stringEncryptKeepStrings,
        fogDescriptor = fogDescriptor,
        controlFlowEnabled = controlFlowEnabled,
        controlFlowIntensity = controlFlowIntensity,
        controlFlowPredicateTier = controlFlowPredicateTier,
        controlFlowFlattenEnabled = controlFlowFlattenEnabled,
        controlFlowExcludeMethods = controlFlowExcludeMethods,
        androidBootClasspath = androidBootClasspath,
        assetsEncryptEnabled = assetsEncryptEnabled,
        assetsEncryptFilePatterns = assetsEncryptFilePatterns,
        fogAssetsDescriptor = fogAssetsDescriptor,
        rawAssetsHelperDescriptor = rawAssetsHelperDescriptor,
    )

    private fun loadPostR8Config(): ZipPostR8RenameProcessor.Config =
        PostR8ConfigFactory.build(
            inputs = postR8Inputs(),
            seed = bundleImageSeed.get(),
            taskName = name,
            onWarning = { warning -> logger.warn(warning) },
            onInfo = { info -> logger.info("$name: $info") },
        )

    /**
     * keep 规则反馈回路：读取与 R8 mapping 同目录的 `configuration.txt`（R8 自己的
     * `-printconfiguration` 输出），统计过宽 keep 规则并写进构建日志；是否失败由
     * `molt.r8ConfigAnalysis.fail` 决定。文件不存在时静默跳过（旧 AGP 不产出）。
     */
    private fun analyzeR8Configuration() {
        val mapping = r8MappingFile.orNull?.asFile ?: return
        val configuration = mapping.parentFile?.resolve("configuration.txt")?.takeIf { it.isFile } ?: return
        val report = try {
            R8ConfigAnalyzer.analyze(configuration.readText())
        } catch (t: Throwable) {
            logger.warn("molt: 无法读取 R8 配置做 keep 规则分析：${t.message}")
            return
        }
        logger.lifecycle("molt: ${report.summary()}")
        if (r8ConfigAnalysisFail.getOrElse(false) && report.high.isNotEmpty()) {
            error("molt: R8 keep 规则过宽 ${report.high.size} 条；请收窄 keep 规则，或设 -Pmolt.r8ConfigAnalysis.fail=false")
        }
    }

    private fun collectRuntimeLookupKeepResourcesForAab(
        aab: File,
    ): List<io.github.amsonix.molt.internal.keep.KeepXmlParser.KeepResource> {
        return try {
            val scan = io.github.amsonix.molt.internal.bundle.RuntimeLookupResourceScanner.scanAabCalls(aab)
            val names = scan.names
            if (names.isEmpty()) {
                logger.info("molt: 未发现运行时按名查找的资源（AAB，扫描 ${scan.dexCount} 个 dex）")
                return emptyList()
            }
            val table = io.github.amsonix.molt.internal.keep.AabResourceKeepVerifier
                .readResourceTable(aab)
            val (resolved, unresolved) = io.github.amsonix.molt.internal.bundle.RuntimeLookupResourceScanner
                .resolveTypes(table, names)
            val rules = resolved.flatMap { (type, typeNames) ->
                typeNames.map { io.github.amsonix.molt.internal.keep.KeepXmlParser.KeepResource(type, it) }
            }
            val classification = if (unresolved.isEmpty()) null else
                io.github.amsonix.molt.internal.bundle.RuntimeLookupResourceScanner.classifyUnresolved(
                    calls = scan.calls,
                    unresolved = unresolved,
                    projectPackagePrefixes = projectPackagePrefixes.get(),
                    projectScope = io.github.amsonix.molt.internal.bundle.StringEncryptionLeakCheck.scopeForDex(
                        r8MappingFile.orNull?.asFile,
                        projectPackagePrefixes.get(),
                    ),
                )
            logger.lifecycle(
                "molt: 运行时按名查找的资源（AAB）${names.size} 个（扫描 ${scan.dexCount} 个 dex），" +
                    "已保留原名 ${rules.size} 条" +
                    if (classification == null) "" else
                        "；未保留 ${unresolved.size} 条：${classification.summary()}",
            )
            if (classification?.appOwned?.isNotEmpty() == true) {
                logger.warn(
                    "molt: 运行时按名查找中有 ${classification.appOwned.size} 个来自应用代码但未能反查类型 " +
                        "${classification.appOwned.sorted()}（可能是动态拼接名；若确认是应用资源，" +
                        "请写入 keep.xml 显式保留）",
                )
            }
            rules
        } catch (e: Exception) {
            logger.warn(
                "molt: AAB 运行时资源查找扫描失败，继续构建但不保留这些资源名" +
                    "（若运行时报 Resources\$NotFoundException，请把它们写入 keep.xml）: ${e.message}",
            )
            emptyList()
        }
    }

}

@DisableCachingByDefault(because = "Final APK output depends on signing credentials and external build tools")
abstract class MoltObfuscateTransformApkTask : DefaultTask() {

    /** AGP SingleArtifact.APK 输入目录。 */
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputApkDirectory: DirectoryProperty

    @get:OutputDirectory
    abstract val outputApkDirectory: DirectoryProperty

    /** Android boot jars for resolving framework reference hierarchy in flatten analysis. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val androidBootClasspath: ConfigurableFileCollection

    @get:Internal
    abstract val transformationRequest: Property<ArtifactTransformationRequest<MoltObfuscateTransformApkTask>>

    @get:Input
    abstract val seed: Property<Int>

    @get:Input
    abstract val obfuscationMode: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val keepXmlFiles: ConfigurableFileCollection

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val signingStoreFile: RegularFileProperty

    @get:Internal
    abstract val signingStorePassword: Property<String>

    @get:Input
    abstract val signingKeyAlias: Property<String>

    @get:Internal
    abstract val signingKeyPassword: Property<String>

    @get:Input
    abstract val viewRenameEnabled: Property<Boolean>

    @get:Input
    abstract val componentRenameEnabled: Property<Boolean>

    @get:Input
    abstract val verifyApkKeep: Property<Boolean>

    @get:Input
    abstract val failOnMissingApkKeep: Property<Boolean>

    @get:Input
    abstract val useFirebaseArtifactVerifyBaseline: Property<Boolean>

    @get:Input
    abstract val failOnEmptyArtifactVerifyBaseline: Property<Boolean>

    @get:Input
    abstract val imageAntiDetectApkFallback: Property<Boolean>

    @get:Input
    abstract val imagePerceptualNoise: Property<Boolean>

    @get:Input
    abstract val metadataScope: Property<String>

    @get:Input
    abstract val verifyApkImageAntiDetect: Property<Boolean>

    @get:Input
    abstract val failOnApkImageAntiDetectFailure: Property<Boolean>

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val imageAntiDetectReport: RegularFileProperty

    @get:Optional
    @get:OutputFile
    abstract val imageAntiDetectReportOutput: RegularFileProperty

    @get:Input
    abstract val allowUnsignedOutput: Property<Boolean>

    @get:Input
    abstract val axmlStrictMode: Property<Boolean>

    @get:Input
    abstract val excludeResXmlEntryPatterns: org.gradle.api.provider.ListProperty<String>

    @get:Input
    abstract val projectPackagePrefixes: org.gradle.api.provider.ListProperty<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val aapt2Executable: RegularFileProperty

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
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val incrementalMappingFiles: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val mappingOutputDirectory: DirectoryProperty

    @get:Input
    abstract val syncBaselineProfile: Property<Boolean>

    @get:Input
    abstract val failOnBaselineProfileSyncFailure: Property<Boolean>

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val baselineProfileHumanReadable: RegularFileProperty

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedObfuscationMapping: RegularFileProperty

    /**
     * 字符串加密任务写下的明文摘要清单。
     *
     * 用 `@Internal` 而不是 `@InputFile`：没开字符串加密时这个文件根本不存在，
     * 声明成输入会让 Gradle 因为缺少输入文件而报错。依赖顺序由 artifact 变换链保证——
     * APK 任务消费的是 R8 之后产物，而加密任务在更早的 CLASSES 阶段。
     */
    @get:Internal
    abstract val stringEncryptManifest: RegularFileProperty

    /**
     * ConstantValue 通道的**产物级**门禁：清单里走 `static final String` 初值加密的明文，
     * 如果还能在产物的 `static_values` 里读到，就让构建失败。
     *
     * 为什么要单独一个开关：这条通道最容易"看起来做了、其实没跑"——D4 的上一版把实现写在
     * 一个十二天前就不再执行的层里，单测全绿、明文也确实消失（那是另一条通道的功劳），
     * 直到加探针才发现通道根本没运行。默认关闭（对真实工程可能误伤：依赖库里有同值常量），
     * 由 CI/回归夹具用 `molt.failOnConstantValueLeak=true` 打开。
     */
    @get:Input
    abstract val failOnConstantValueLeak: Property<Boolean>

    /** 字符串加密自检门禁档位：fail / warn / off（见 stringEncrypt.leakGate）。 */
    @get:Input
    abstract val stringEncryptGate: Property<String>

    @get:Input
    abstract val stringEncryptEnabled: Property<Boolean>

    @get:Input
    abstract val stringEncryptExcludePatterns: org.gradle.api.provider.ListProperty<String>

    @get:Input
    abstract val stringEncryptKeepStrings: org.gradle.api.provider.ListProperty<String>

    @get:Input
    abstract val fogDescriptor: Property<String>

    @get:Input
    abstract val controlFlowEnabled: Property<Boolean>

    @get:Input
    abstract val controlFlowIntensity: Property<String>

    @get:Input
    abstract val controlFlowPredicateTier: Property<String>

    /** dex 层基本块平坦化（默认关闭；与 L1/L2 互斥）。 */
    @get:Input
    abstract val controlFlowFlattenEnabled: Property<Boolean>

    @get:Input
    abstract val controlFlowExcludeMethods: org.gradle.api.provider.ListProperty<String>

    /** 合并后的 R8 配置里 keep 规则过宽时是否让构建失败（默认只告警）。 */
    @get:Input
    abstract val r8ConfigAnalysisFail: Property<Boolean>

    @get:Input
    abstract val obfuscateAttrNames: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val expectedCertificateSha256: Property<String>

    @get:Input
    abstract val assetsEncryptEnabled: Property<Boolean>

    @get:Input
    abstract val assetsEncryptFilePatterns: org.gradle.api.provider.ListProperty<String>

    @get:Input
    abstract val fogAssetsDescriptor: Property<String>

    @get:Input
    @get:Optional
    abstract val rawAssetsHelperDescriptor: Property<String>

    @get:Input
    abstract val assetsProtectEnabled: Property<Boolean>

    @get:Input
    abstract val assetsProtectFilePatterns: org.gradle.api.provider.ListProperty<String>

    @get:Input
    abstract val assetsProtectJunkFileCount: Property<Int>

    @get:Input
    abstract val assetsProtectExcludePatterns: org.gradle.api.provider.ListProperty<String>

    init {
        group = "molt"
    }

    @TaskAction
    fun transform() {
        analyzeR8Configuration()
        val keepRules = KeepXmlParser.mergeKeepXmlFiles(keepXmlFiles.files) + attrKeepRules()
        val declaredKeepRules = KeepXmlParser.parseDeclaredKeepXmlFiles(keepXmlFiles.files)
        val signing = resolveSigning()
        val postR8Config = loadPostR8Config()
        val postR8Ran = postR8Config.componentMapping != null || postR8Config.viewMapping != null
        val dexWorkNeeded = postR8Config.stringEncrypt != null ||
            postR8Config.controlFlow != null ||
            postR8Config.assetsEncrypt != null
        val mappingInput = incrementalMappingFiles.singleFileOrNull()
        val outputDir = outputApkDirectory.get().asFile
        val inputDir = inputApkDirectory.get().asFile
        cleanStaleApkTransformArtifacts(outputDir)
        outputDir.mkdirs()
        copyApkOutputSidecars(inputDir = inputDir, outputDir = outputDir)
        syncApkOutputMetadata(inputDir = inputDir, outputDir = outputDir)
        transformationRequest.get().submit(this) { builtArtifact ->
            val inputApk = File(builtArtifact.outputFile)
            val outputApk = File(outputDir, inputApk.name)
            transformSingleApk(
                inputApk = inputApk,
                outputApk = outputApk,
                keepRules = keepRules,
                declaredKeepRules = declaredKeepRules,
                signing = signing,
                postR8Config = postR8Config,
                postR8Ran = postR8Ran,
                dexWorkNeeded = dexWorkNeeded,
                mappingInput = mappingInput,
            )
            outputApk
        }
    }

    private fun transformSingleApk(
        inputApk: File,
        outputApk: File,
        keepRules: List<io.github.amsonix.molt.internal.keep.KeepXmlParser.KeepResource>,
        declaredKeepRules: List<io.github.amsonix.molt.internal.keep.KeepXmlParser.KeepResource>,
        signing: SigningConfigSnapshot,
        postR8Config: ZipPostR8RenameProcessor.Config,
        postR8Ran: Boolean,
        dexWorkNeeded: Boolean,
        mappingInput: File?,
    ) {
        warnIfCrashDebugInfoMissing(inputApk, logger)
        outputApk.parentFile.mkdirs()
        val workDir = File(temporaryDir, inputApk.nameWithoutExtension).apply { mkdirs() }
        val unsignedOut = File(workDir, "unsigned.apk")
        // 运行时按名字查找的资源必须保留原名，否则 getIdentifier 返回 0、
        // getString(0) 抛 Resources$NotFoundException（1.5.0 真实工程即此）。
        // 扫描失败不阻塞构建——新功能不能变成新故障源，只降级为告警。
        val runtimeLookupKeep = collectRuntimeLookupKeepResources(inputApk)
        val apkObfuscateResult = ApkResourceObfuscateEngine.obfuscate(
            ApkResourceObfuscateEngine.Config(
                inputApk,
                unsignedOut,
                aapt2Executable.get().asFile,
                seed.get(),
                keepRules + runtimeLookupKeep,
                obfuscationMode.get(),
                imageAntiDetectApkFallback.get(),
                imagePerceptualNoise.get(),
                metadataScope.get(),
                mappingInput,
                mappingOutputDirectory.get().asFile,
            ),
        )
        MoltObfuscateTransformVerify.appendImagePatchRecords(
            overlayReport = imageAntiDetectReport.orNull?.asFile,
            outputReport = imageAntiDetectReportOutput.orNull?.asFile,
            records = apkObfuscateResult.imagePatchRecords,
        )
        if (postR8Ran || dexWorkNeeded) {
            ZipPostR8RenameProcessor.processZipInPlace(
                unsignedOut,
                postR8Config.copy(
                    onWarning = { warning -> logger.warn("$name: $warning") },
                    onInfo = { info -> logger.info("$name: $info") },
                ),
            )
        }
        MoltObfuscateBaselineProfileSync.maybeSync(
            logInfo = { info -> logger.info("$name: $info") },
            zipFile = unsignedOut,
            syncEnabled = syncBaselineProfile.get(),
            postR8Ran = postR8Ran,
            baselineProf = baselineProfileHumanReadable.orNull?.asFile,
            obfuscationMapping = mergedObfuscationMapping.orNull?.asFile,
            failOnSyncFailure = failOnBaselineProfileSyncFailure.get(),
        )
        if (assetsProtectEnabled.get()) {
            AssetsProtectionEngine.patchZipInPlace(
                unsignedOut,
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
        val assetsEncryptConfig = PostR8ConfigFactory.assetsEncryptConfig(postR8Inputs(), seed.get())
        assetsEncryptConfig?.let { assetsEncryptConfig ->
            val assetResult = ZipAssetEncryptor.patchZipInPlace(unsignedOut, assetsEncryptConfig, "assets/")
            assetResult.warnings.forEach { logger.warn("$name: $it") }
            // res/raw：同一条 AssetManager 通道的另一个入口，用带 MAGIC 头的格式加密，
            // 运行时由 RawAssets.open(res, id) 探测并解密。
            //
            // 关键：不能用 "res/raw/" 前缀匹配 —— molt 自己的资源名混淆会把
            // res/raw/x.txt 改名并搬出该目录（实测变成 res/ajb6/rblv2.txt），前缀一条都命中不了。
            // 必须按资源映射文件里的「旧路径 → 新路径」定位。
            if (assetsEncryptConfig.rawAssetsHelper != null) {
                val rawEntries = RawResourcePaths.entriesFromMapping(
                    mappingOutputDirectory.get().asFile.resolve("resources-mapping.txt"),
                    assetsEncryptConfig.filePatterns,
                )
                if (rawEntries.isEmpty()) {
                    logger.lifecycle("$name: res/raw 无可加密条目（清单未命中或路径映射缺失）")
                } else {
                    val rawResult = ZipAssetEncryptor.patchZipInPlace(
                        unsignedOut,
                        assetsEncryptConfig,
                        "res/raw/",
                        rawCodec = true,
                        explicitEntries = rawEntries.mapTo(linkedSetOf()) { it.finalPath },
                    )
                    logger.lifecycle("$name: res/raw 加密 ${rawResult.encrypted} 个文件（命中 ${rawEntries.size} 条）")
                    rawResult.warnings.forEach { logger.warn("$name: $it") }
                    warnOnEncryptedFdConflicts(rawEntries, unsignedOut)
                }
            }
        }
        val alignedOut = File(workDir, "aligned.apk")
        ApkZipAligner.align(unsignedOut, alignedOut)
        alignedOut.copyTo(outputApk, overwrite = true)
        if (signing.isComplete) {
            ApkSignerHelper.sign(outputApk, signing)
        } else {
            logger.warn("$name: allowUnsignedOutput=true, skip APK signing")
        }
        scanNativeLibs(outputApk, "lib/")
        if (signing.isComplete) {
            val integrity = IntegrityVerifier.verify(
                outputApk,
                expectedCertificateSha256.orNull?.takeIf { it.isNotBlank() },
            )
            File(outputApk.parentFile, "integrity-report.txt").writeText(integrity.report())
            logger.lifecycle(
                "$name: 完整性校验通过（cert SHA-256=${integrity.certificateSha256}，${integrity.schemes}）",
            )
        } else {
            logger.warn("$name: allowUnsignedOutput=true, skip integrity verification")
        }
        if (verifyApkKeep.get()) {
            MoltObfuscateTransformVerify.verifyApkKeep(
                taskName = name,
                logger = logger,
                inputApk = inputApk,
                outputApk = outputApk,
                aapt2Executable = aapt2Executable.get().asFile,
                declaredKeepRules = declaredKeepRules,
                useFirebaseBaseline = useFirebaseArtifactVerifyBaseline.get(),
                failOnEmptyBaseline = failOnEmptyArtifactVerifyBaseline.get(),
                failOnMissingKeep = failOnMissingApkKeep.get(),
            )
        }
        if (verifyApkImageAntiDetect.get()) {
            MoltObfuscateTransformVerify.verifyApkImageAntiDetect(
                taskName = name,
                logger = logger,
                apkFile = outputApk,
                reportFile = imageAntiDetectReportOutput.orNull?.asFile
                    ?: imageAntiDetectReport.orNull?.asFile,
                fail = failOnApkImageAntiDetectFailure.get(),
            )
        }
        warnIfStringEncryptionLeaks(
            apk = outputApk,
            manifest = io.github.amsonix.molt.internal.bundle.StringEncryptionLeakCheck
                .readManifest(stringEncryptManifest.orNull?.asFile),
            logger = logger,
            failOnConstantValueLeak = failOnConstantValueLeak.get(),
            stringEncryptEnabled = stringEncryptEnabled.get(),
            gate = stringEncryptGate.get(),
            manifestFile = stringEncryptManifest.orNull?.asFile,
            scope = io.github.amsonix.molt.internal.bundle.StringEncryptionLeakCheck.scopeForDex(
                r8MappingFile.orNull?.asFile,
                projectPackagePrefixes.get(),
            ),
        )
        logger.lifecycle("$name: apk=$outputApk")
    }

    /** .so 明文扫描：只告警并写报告，不改产物。 */
    /**
     * 收集需要保留原名的资源：dex 里 `Resources.getIdentifier("...")` 的常量参数，
     * 与 arsc 求交后转成 keep 规则。
     *
     * 任一步失败都只告警并返回空列表——扫描是**增强**，不能因为解析不出资源表
     * 就让整个构建失败（那会把"可能有资源被改名"变成"一定构建不过"）。
     */
    private fun collectRuntimeLookupKeepResources(
        apk: File,
    ): List<io.github.amsonix.molt.internal.keep.KeepXmlParser.KeepResource> {
        return try {
            val scan = io.github.amsonix.molt.internal.bundle.RuntimeLookupResourceScanner.scanApkCalls(apk)
            val names = scan.names
            if (names.isEmpty()) {
                logger.info("molt: 未发现运行时按名查找的资源（扫描 ${scan.dexCount} 个 dex）")
                return emptyList()
            }
            val table = io.github.amsonix.molt.internal.keep.ApkResourceKeepVerifier
                .readResourceTable(apk, aapt2Executable.get().asFile)
            val (resolved, unresolved) = io.github.amsonix.molt.internal.bundle.RuntimeLookupResourceScanner
                .resolveTypes(table, names)
            val rules = resolved.flatMap { (type, typeNames) ->
                typeNames.map { io.github.amsonix.molt.internal.keep.KeepXmlParser.KeepResource(type, it) }
            }
            val classification = if (unresolved.isEmpty()) null else
                io.github.amsonix.molt.internal.bundle.RuntimeLookupResourceScanner.classifyUnresolved(
                    calls = scan.calls,
                    unresolved = unresolved,
                    projectPackagePrefixes = projectPackagePrefixes.get(),
                    projectScope = io.github.amsonix.molt.internal.bundle.StringEncryptionLeakCheck.scopeForDex(
                        r8MappingFile.orNull?.asFile,
                        projectPackagePrefixes.get(),
                    ),
                )
            logger.lifecycle(
                "molt: 运行时按名查找的资源 ${names.size} 个（扫描 ${scan.dexCount} 个 dex），" +
                    "已保留原名 ${rules.size} 条" +
                    if (classification == null) "" else
                        "；未保留 ${unresolved.size} 条：${classification.summary()}",
            )
            if (classification?.appOwned?.isNotEmpty() == true) {
                logger.warn(
                    "molt: 运行时按名查找中有 ${classification.appOwned.size} 个来自应用代码但未能反查类型 " +
                        "${classification.appOwned.sorted()}（可能是动态拼接名；若确认是应用资源，" +
                        "请写入 keep.xml 显式保留）",
                )
            }
            rules
        } catch (e: Exception) {
            logger.warn(
                "molt: 运行时资源查找扫描失败，继续构建但不保留这些资源名" +
                    "（若运行时报 Resources\$NotFoundException，请把它们写入 keep.xml）: ${e.message}",
            )
            emptyList()
        }
    }

    private fun scanNativeLibs(zip: File, prefix: String) {
        val result = NativeLibScanner.scan(zip, listOf(prefix))
        val report = File(zip.parentFile, "native-scan.txt")
        report.writeText(result.report())
        if (result.findings.isEmpty()) {
            logger.lifecycle("$name: so 明文扫描：${result.libs} 个 .so，未发现明文特征")
        } else {
            val sample = result.findings.take(3).joinToString("; ") { "${it.lib}(${it.kind})" }
            logger.warn(
                "$name: so 明文扫描：${result.libs} 个 .so，${result.findings.size} 处特征" +
                    "（详见 ${report.name}）：$sample",
            )
        }
    }

    /**
     * 加密条目在 zip 里被强制 DEFLATED，而 `openRawResourceFd(int)` 依赖未压缩条目 + 文件偏移；
     * 两者叠加运行时必抛 IOException，构建期却一切正常。DEX 侧不改写 fd 调用（语义不同），
     * 所以这里把冲突找出来告警，让用户把条目移出清单或改用 `openRawResource`。
     */
    private fun warnOnEncryptedFdConflicts(entries: List<RawResourcePaths.Entry>, apk: File) {
        val conflicts = runCatching {
            RawResourceFdScan.fdConflicts(entries, apk) { name ->
                name.endsWith(".dex") && !name.startsWith("assets/")
            }
        }.getOrElse { error ->
            logger.warn("$name: res/raw fd 冲突扫描失败（dex 不可解析？）: ${error.message}")
            return
        }
        if (conflicts.isNotEmpty()) {
            logger.warn(
                "$name: res/raw 有 ${conflicts.size} 个加密条目同时被 openRawResourceFd 读取" +
                    "（加密条目为 DEFLATED，运行时必抛 IOException）：${RawResourceFdScan.describe(conflicts)}",
            )
        }
    }

    /** 默认保留 attr 名（见 [MoltObfuscateExtension.obfuscateAttrNames]）；用一条通配 keep 规则实现。 */
    private fun attrKeepRules(): List<KeepXmlParser.KeepResource> =
        if (obfuscateAttrNames.getOrElse(false)) {
            emptyList()
        } else {
            listOf(KeepXmlParser.KeepResource("attr", "*"))
        }

    private fun resolveSigning(): SigningConfigSnapshot {
        val signing = SigningConfigSnapshot(
            storeFile = signingStoreFile.orNull?.asFile,
            storePassword = signingStorePassword.orNull,
            keyAlias = signingKeyAlias.orNull,
            keyPassword = signingKeyPassword.orNull,
        )
        if (signing.isComplete) return signing
        check(allowUnsignedOutput.get()) {
            "${name}: signing config incomplete (storeFile/passwords/alias). " +
                "Refuse to emit unsigned APK after molt transform."
        }
        return signing
    }

    private fun postR8Inputs(): PostR8ConfigInputs = PostR8ConfigInputs(
        r8MappingFile = r8MappingFile,
        componentMappingJson = componentMappingJson,
        viewMappingJson = viewMappingJson,
        componentRenameEnabled = componentRenameEnabled,
        viewRenameEnabled = viewRenameEnabled,
        axmlStrictMode = axmlStrictMode,
        projectPackagePrefixes = projectPackagePrefixes,
        excludeResXmlEntryPatterns = excludeResXmlEntryPatterns,
        stringEncryptEnabled = stringEncryptEnabled,
        stringEncryptExcludePatterns = stringEncryptExcludePatterns,
        stringEncryptKeepStrings = stringEncryptKeepStrings,
        fogDescriptor = fogDescriptor,
        controlFlowEnabled = controlFlowEnabled,
        controlFlowIntensity = controlFlowIntensity,
        controlFlowPredicateTier = controlFlowPredicateTier,
        controlFlowFlattenEnabled = controlFlowFlattenEnabled,
        controlFlowExcludeMethods = controlFlowExcludeMethods,
        androidBootClasspath = androidBootClasspath,
        assetsEncryptEnabled = assetsEncryptEnabled,
        assetsEncryptFilePatterns = assetsEncryptFilePatterns,
        fogAssetsDescriptor = fogAssetsDescriptor,
        rawAssetsHelperDescriptor = rawAssetsHelperDescriptor,
    )

    private fun loadPostR8Config(): ZipPostR8RenameProcessor.Config =
        PostR8ConfigFactory.build(
            inputs = postR8Inputs(),
            seed = seed.get(),
            taskName = name,
            onWarning = { warning -> logger.warn(warning) },
            onInfo = { info -> logger.info("$name: $info") },
        )

    /**
     * keep 规则反馈回路：读取与 R8 mapping 同目录的 `configuration.txt`（R8 自己的
     * `-printconfiguration` 输出），统计过宽 keep 规则并写进构建日志；是否失败由
     * `molt.r8ConfigAnalysis.fail` 决定。文件不存在时静默跳过（旧 AGP 不产出）。
     */
    private fun analyzeR8Configuration() {
        val mapping = r8MappingFile.orNull?.asFile ?: return
        val configuration = mapping.parentFile?.resolve("configuration.txt")?.takeIf { it.isFile } ?: return
        val report = try {
            R8ConfigAnalyzer.analyze(configuration.readText())
        } catch (t: Throwable) {
            logger.warn("molt: 无法读取 R8 配置做 keep 规则分析：${t.message}")
            return
        }
        logger.lifecycle("molt: ${report.summary()}")
        if (r8ConfigAnalysisFail.getOrElse(false) && report.high.isNotEmpty()) {
            error("molt: R8 keep 规则过宽 ${report.high.size} 条；请收窄 keep 规则，或设 -Pmolt.r8ConfigAnalysis.fail=false")
        }
    }
}

private fun ConfigurableFileCollection.singleFileOrNull(): File? =
    files.singleOrNull()?.takeIf { it.isFile }

private val STALE_APK_TRANSFORM_PREFIXES = listOf(
    "unsigned-",
    "aligned-",
    "mapping-rewrite-",
    "shell-post-r8-rename",
)

/** 清理历史版本误写入 outputs/apk 的临时产物，避免 AGP 误判目录状态。 */
internal fun cleanStaleApkTransformArtifacts(outputDir: File) {
    outputDir.listFiles()?.forEach { entry ->
        if (STALE_APK_TRANSFORM_PREFIXES.any { entry.name.startsWith(it) }) {
            entry.deleteRecursively()
        }
    }
}

/** 将 staging 中的最终 APK 与侧车文件发布回 package 输出目录，供 assemble 与 listing 消费。 */
internal fun publishTransformedApks(stagingDir: File, releaseDir: File) {
    releaseDir.mkdirs()
    stagingDir.listFiles()?.forEach { entry ->
        when {
            entry.isFile && entry.extension.equals("apk", ignoreCase = true) ->
                entry.copyTo(File(releaseDir, entry.name), overwrite = true)
            entry.name == "output-metadata.json" ->
                entry.copyTo(File(releaseDir, entry.name), overwrite = true)
            entry.isDirectory ->
                entry.copyRecursively(File(releaseDir, entry.name), overwrite = true)
            entry.isFile ->
                entry.copyTo(File(releaseDir, entry.name), overwrite = true)
        }
    }
}

/** 同步 package 中间产物的 output-metadata.json，供 ListingFileRedirect 指向最终 APK。 */
internal fun syncApkOutputMetadata(inputDir: File, outputDir: File) {
    val metadata = File(inputDir, "output-metadata.json")
    if (metadata.isFile) {
        metadata.copyTo(File(outputDir, "output-metadata.json"), overwrite = true)
    }
}

/** 复制 baselineProfiles 等非 APK 侧车文件，供 AGP 写 output-metadata.json。 */
internal fun copyApkOutputSidecars(inputDir: File, outputDir: File) {
    if (!inputDir.isDirectory) return
    inputDir.listFiles()?.forEach { entry ->
        when {
            entry.name == "output-metadata.json" || entry.name.endsWith(".apk") -> Unit
            entry.isDirectory -> entry.copyRecursively(File(outputDir, entry.name), overwrite = true)
            else -> entry.copyTo(File(outputDir, entry.name), overwrite = true)
        }
    }
}

/**
 * 构建产物若没有调试信息，线上崩溃就无法还原到源码行——而这不影响构建成功，
 * 用户往往在出事之后才发现。这里直接检查产物里的 dex，并在日志里给出修复方式。
 *
 * 只读 APK、不改变任何产物，因此不影响构建结果。
 */
internal fun warnIfCrashDebugInfoMissing(
    apk: File?,
    logger: org.gradle.api.logging.Logger,
) {
    val result = io.github.amsonix.molt.internal.bundle.DebugInfoPresenceCheck.inspect(apk)
    if (!result.shouldWarn()) return
    logger.warn(
        "molt: 产物里 ${result.methods} 个方法中只有 ${result.withDebugInfo} 个带调试信息" +
            "（${(result.ratio * 100).toInt()}%），retrace 只能还原类名/方法名，还原不到源码行。\n" +
            "      原因：AGP 默认的 proguard-android-optimize.txt 不含 " +
            "-keepattributes SourceFile,LineNumberTable。\n" +
            "      修复：在 proguard-rules.pro 中加入：\n" +
            "        -keepattributes SourceFile,LineNumberTable\n" +
            "      代价：约 +1–2% 体积；若确实不需要行号可忽略本条。",
    )
}

/**
 * 统计"确实被加密过的明文"里，还有多少副本以明文留在产物中。
 *
 * **输出为信息，不是告警。** 实测 sample 上 54 条已加密明文里有 39 条仍能在产物中找到——
 * 根因不是加密失效，而是同一字符串常常出现在**多个类**里，而加密只覆盖工程包内的类；
 * 未覆盖类里的副本按设计就保持明文。这类"覆盖率损耗"是系统性的，按 warn 输出会变成噪音，
 * 反而会把真正的缺陷埋掉（门禁被关掉的老问题）。
 *
 * 数字本身仍有价值：它反映字符串加密的**实际覆盖率**，而不是"加密了多少条"这种自我汇报。
 * `static final String` 的 ConstantValue 是其中一类真实缺口（见 D4）。
 */
internal fun warnIfStringEncryptionLeaks(
    apk: File,
    manifest: io.github.amsonix.molt.internal.bundle.StringEncryptionLeakCheck.Manifest,
    logger: org.gradle.api.logging.Logger,
    failOnConstantValueLeak: Boolean = false,
    stringEncryptEnabled: Boolean = false,
    gate: String = "warn",
    manifestFile: File? = null,
    reportFileName: String = "string-gate-report.txt",
    scope: io.github.amsonix.molt.internal.bundle.ProjectScope? = null,
) {
    val requested = gate.lowercase()
    if (requested == "off") {
        logger.lifecycle("molt: 字符串加密自检 gate=off——跳过")
        return
    }
    if (requested != "warn" && requested != "fail") {
        logger.warn("molt: 未知的 leakGate=$gate（应为 fail|warn|off），按 warn 处理")
    }
    val mode = if (requested == "fail") "fail" else "warn"
    val shouldFail = failOnConstantValueLeak || mode == "fail"
    val reportFile = manifestFile?.absoluteFile?.parentFile?.resolve(reportFileName)
    val evidence = if (manifestFile != null && manifestFile.isFile) {
        stringGateEvidence(apk, manifestFile, shouldFail, scope)
    } else {
        null
    }
    // 证据复用：manifest 与最终 classes*.dex 都没变时跳过重扫。上一次是 FAIL 时不复用
    // （否则同一组输入第二次会被静默放过）。
    if (evidence != null && reportFile != null && reportFile.isFile) {
        val lines = reportFile.readLines(Charsets.UTF_8)
        val previousEvidence = lines.firstOrNull { it.startsWith("evidence=") }?.removePrefix("evidence=")
        val previousStatus = lines.firstOrNull { it.startsWith("status=") }?.removePrefix("status=")
        if (previousEvidence == evidence && previousStatus != "FAIL") {
            logger.lifecycle("molt: 字符串加密自检证据复用（manifest 与 classes*.dex 未变），跳过重扫")
            return
        }
    }

    val failures = ArrayList<String>()
    val warnings = ArrayList<String>()
    var result: io.github.amsonix.molt.internal.bundle.StringEncryptionLeakCheck.Result? = null
    var hasFindings = false

    if (manifest.isEmpty) {
        // 盲区：门禁比的正是这份清单。任务没跑、或包前缀一个类都没匹配上时，清单为空，
        // 门禁无从判断——却是"字符串加密开着但什么都没发生"最典型的样子。
        if (stringEncryptEnabled) {
            hasFindings = true
            val message = "molt: 字符串加密已启用，但自检清单为空——加密任务可能没执行，" +
                "或 projectPackagePrefixes 没匹配到任何类。\n" +
                "      这种状态下门禁无从判断（它比对的是清单里的明文摘要），构建不会报错。\n" +
                "      排查：确认构建输出里有 moltObfuscateStringEncrypt* 任务的 " +
                "visited/encrypted 日志且 encrypted 非 0；确认 projectPackagePrefixes 覆盖你的包名。"
            failures += message
            warnings += message
        }
    } else {
        val computed = io.github.amsonix.molt.internal.bundle.StringEncryptionLeakCheck.inspect(apk, manifest, scope)
        result = computed
        if (computed.isClean) {
            logger.lifecycle(
                "molt: 字符串加密自检：${manifest.size} 条已加密明文均未在产物中残留" +
                    "（扫描 ${computed.scanned} 条字符串）",
            )
        } else {
            hasFindings = true
            val scopeLine = if (manifest.sourceResidualChecked) {
                "      加密选择集内的源残留 ${computed.inScopeLeaked} 条；" +
                    "工程包内同值副本 ${computed.projectPackageLeaked} 条；" +
                    "工程包外同值副本 ${computed.externalLeaked} 条。\n"
            } else {
                "      工程范围内 ${computed.inScopeLeaked} 条；工程包外同值副本 ${computed.externalLeaked} 条。\n"
            }
            logger.lifecycle(
                "molt: 字符串加密自检：${manifest.size} 条已加密明文中，${computed.leakedDigests.size} 条仍能在产物" +
                    "中找到明文（扫描 ${computed.scanned} 条）。\n" +
                    scopeLine +
                    "      其中 ${computed.leakedFromStaticValues} 条来自 static_values，" +
                    "${computed.leakedFromOther} 条来自其他位置。\n" +
                    "      走 ConstantValue 通道的 ${computed.constantValueLeaks} 条有副本" +
                    "（工程包内仍留在 static_values 的 ${computed.constantValueStillInStaticValues} 条是通道失效；" +
                    "工程包外 ${computed.constantValueExternalCopies} 条）。",
            )
            if (manifest.sourceResidualChecked && computed.projectPackageLeaked > computed.inScopeLeaked) {
                logger.lifecycle(
                    "      另有 ${computed.projectPackageLeaked - computed.inScopeLeaked} 条只在工程包类中出现、" +
                        "但没有加密时的源残留——通常是 R8 内联的依赖同值串，或被 excludePatterns 排除的类。",
                )
            }
            // 只有数字看不出该不该扩加密范围：39 条散在 39 个类，和堆在 2 个类，处理方式完全不同。
            if (computed.leakedByClass.isNotEmpty()) {
                val top = computed.leakedByClass.entries.joinToString("，") { "${it.key}×${it.value}" }
                logger.lifecycle("      残留分布（出现次数最多的 ${computed.leakedByClass.size} 个类）：$top")
            }
            warnings += "molt: 字符串加密自检：${computed.leakedDigests.size} 条已加密明文仍在产物中" +
                "（工程范围内 ${computed.inScopeLeaked} 条，工程包外同值副本 ${computed.externalLeaked} 条）"
        }
        // 新通道引入的新风险：R8 若把 ConstantValue 传播到读取点，运行时读到的是密文。
        // 正常这里必须一直是 0（密文只该出现在字段初值和 <clinit> 的解密入参里）。
        if (computed.cipherOutsideClinit > 0) {
            val message = "molt: ConstantValue 的密文出现在 <clinit> 之外的 ${computed.cipherOutsideClinit} 处——" +
                "R8 很可能把字段初值传播到了读取点，运行时会读到密文而不是明文。\n" +
                "      出现位置：" + computed.cipherLocations.entries.joinToString("，") { "${it.key}×${it.value}" } + "\n" +
                "      排查：确认这些位置是 R8 的常量传播（读到的会是密文）还是类合并把 <clinit> 搬了地方；" +
                "必要时对相关字段加 keep 规则阻止常量传播。"
            failures += message
            warnings += message
        }
        // 这条不是覆盖率问题：加密端已经认定该字段的初值要被换掉，产物里却还能按初值读到——
        // 只能是通道没运行。D4 上一版就是这样绿着过的，所以给它一个能拦住构建的判定。
        if (computed.constantValueStillInStaticValues > 0) {
            val message = "molt: ConstantValue 通道没有生效——${computed.constantValueStillInStaticValues} 条" +
                "本该被加密的 `static final String` 初值仍留在产物的 static_values 里。\n" +
                "      常见原因：实现写在了不再执行的层、类被过滤掉、或 R8 把字段又还原成了常量。\n" +
                "      排查：在产物 dex 里找该字段的 ConstantValue；确认它有 <clinit> 且调用了 Fog.d。"
            failures += message
            warnings += message
        }
        if (computed.inScopeLeaked > 0) {
            val message = "molt: 字符串加密自检发现 ${computed.inScopeLeaked} 条加密选择集内的源残留——" +
                "这些明文在加密后的类里仍然存在（R8 之前）。\n" +
                "      常见原因：字符串经过 invokedynamic/StringConcatFactory、注解值、" +
                "或其他未改写的类文件字符串通道；请查看上面的类分布和加密任务日志。"
            failures += message
            warnings += message
        }
    }
    if (!shouldFail) warnings.forEach { logger.warn(it) }

    val failing = shouldFail && failures.isNotEmpty()
    val status = when {
        failing -> "FAIL"
        hasFindings || failures.isNotEmpty() -> "PASS_WITH_WARNINGS"
        else -> "PASS"
    }
    if (reportFile != null) {
        reportFile.parentFile?.mkdirs()
        reportFile.writeText(buildString {
            appendLine("status=$status")
            appendLine("gate=$mode")
            appendLine("evidence=${evidence ?: "unknown"}")
            appendLine("stringEncryptEnabled=$stringEncryptEnabled")
            appendLine("manifestEntries=${manifest.size}")
            result?.let { r ->
                appendLine("scanned=${r.scanned}")
                appendLine("leaked=${r.leakedDigests.size}")
                appendLine("inScopeLeaked=${r.inScopeLeaked}")
                appendLine("projectPackageLeaked=${r.projectPackageLeaked}")
                appendLine("externalLeaked=${r.externalLeaked}")
                appendLine("sourceResidualChecked=${manifest.sourceResidualChecked}")
                appendLine("constantValueLeaks=${r.constantValueLeaks}")
                appendLine("constantValueExternalCopies=${r.constantValueExternalCopies}")
                appendLine("cipherOutsideClinit=${r.cipherOutsideClinit}")
                appendLine("constantValueStillInStaticValues=${r.constantValueStillInStaticValues}")
            }
        })
    }
    if (failing) throw org.gradle.api.GradleException(failures.joinToString("\n"))
}

/** 门禁证据 key：manifest 内容 + 最终 classes*.dex 内容 + 失败档位 + 工具版本。 */
private fun stringGateEvidence(
    apk: File,
    manifestFile: File,
    shouldFail: Boolean,
    scope: io.github.amsonix.molt.internal.bundle.ProjectScope?,
): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    digest.update("molt-string-gate-v2".toByteArray(Charsets.UTF_8))
    digest.update("scope:".toByteArray(Charsets.UTF_8))
    scope?.finalClassTypes?.sorted()?.forEach { digest.update(it.toByteArray(Charsets.UTF_8)) }
    digest.update("prefixes:".toByteArray(Charsets.UTF_8))
    scope?.packagePrefixes?.sorted()?.forEach { digest.update(it.toByteArray(Charsets.UTF_8)) }
    digest.update((if (shouldFail) "fail" else "warn").toByteArray(Charsets.UTF_8))
    digest.update(manifestFile.readBytes())
    val dexPattern = Regex("""classes[0-9]*\.dex""")
    java.util.zip.ZipFile(apk).use { zip ->
        val names = zip.entries().asSequence()
            .filter { !it.isDirectory && dexPattern.matches(it.name.substringAfterLast('/')) }
            .map { it.name }
            .sorted()
            .toList()
        for (name in names) {
            digest.update(name.toByteArray(Charsets.UTF_8))
            zip.getInputStream(zip.getEntry(name)).use { digest.update(it.readBytes()) }
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
