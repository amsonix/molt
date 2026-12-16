package io.github.amsonix.molt.internal.bundle

import io.github.amsonix.molt.internal.transform.StringEncryptionConfig

import io.github.amsonix.molt.internal.reschiper.android.JarSigner
import io.github.amsonix.molt.internal.reschiper.bundle.AppBundleAnalyzer
import io.github.amsonix.molt.internal.reschiper.bundle.AppBundlePackager
import io.github.amsonix.molt.internal.reschiper.bundle.AppBundleSigner
import io.github.amsonix.molt.internal.reschiper.obfuscation.ResourcesObfuscator
import io.github.amsonix.molt.internal.rename.RenameMapping
import io.github.amsonix.molt.internal.resource.ImagePatchRecord
import io.github.amsonix.molt.internal.resource.ZipImageEntryPatcher
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import io.github.amsonix.molt.internal.util.buildLogOf

/**
 * 封装 vendored ResChiper 核心，对已完成签名的 AAB 做 ResourceTable + 路径混淆并重签名。
 */
internal object BundleResourceObfuscateEngine {

    data class Config(
        val inputAab: File,
        val outputAab: File,
        val whiteList: Set<String>,
        val obfuscationMode: String = "default",
        val mappingFile: File? = null,
        val mappingOutputDir: File,
        val signing: SigningConfigSnapshot,
        val componentMapping: RenameMapping? = null,
        val viewMapping: RenameMapping? = null,
        val stringEncrypt: StringEncryptionConfig? = null,
        val axmlStrictMode: Boolean = false,
        val projectPackagePrefixes: List<String> = emptyList(),
        val excludeResXmlEntryPatterns: List<String> = emptyList(),
        val imageAntiDetectBundleFallback: Boolean = false,
        val imagePerceptualNoise: Boolean = false,
        val imageSeed: Int = 0,
        val metadataScope: String = "",
        val syncBaselineProfile: Boolean = false,
        val failOnBaselineProfileSyncFailure: Boolean = true,
        val baselineProfileHumanReadable: File? = null,
        val obfuscationMapping: File? = null,
        val assetsProtect: AssetsProtectionConfig? = null,
        val assetsEncrypt: AssetsEncryptConfig? = null,
        val dexPerturb: DexPerturbationConfig? = null,
        val controlFlow: DexControlFlowConfig? = null,
        /** Android boot jars used by the flatten type analysis. */
        val androidBootClasspath: List<File> = emptyList(),
        /** 构建期告警/信息回调（Gradle logger；java.util.logging 在 Gradle 不可见）。 */
        val onWarning: (String) -> Unit = {},
        val onInfo: (String) -> Unit = {},
    )

    data class Result(
        val outputAab: File,
        val resourcesMappingFile: File?,
        val dexFiles: Int = 0,
        val componentManifestFiles: Int = 0,
        val viewLayoutFiles: Int = 0,
        val imagePatchRecords: List<ImagePatchRecord> = emptyList(),
        val assetEncryptWarnings: List<String> = emptyList(),
        /** res/raw 加密的一行结论（无可加密条目 / 已加密 N 个），供任务按 lifecycle 输出。 */
        val rawEncryptSummary: String? = null,
    )

    /**
     * AAB 的 `base/res/raw` 下条目与 APK 同格式：`MAGIC + KEY + XOR`，运行期仍由
     * `RawAssets.open(res, id)` 探测解密（`base/dex` 的调用点已被改写）。
     *
     * 与 APK 的差异只在定位：AAB 映射的 `res id mapping` 用 `R.raw.x` 全限定名，
     * 路径段的**新路径缺模块前缀**（`res/c/x.xml`），`RawResourcePaths` 会从旧路径
     * `base/res/raw/x.xml` 取回前缀再拼成完整条目名。
     */
    private fun encryptRawResources(
        config: Config,
        assetsEncryptConfig: AssetsEncryptConfig,
        warnings: MutableList<String>,
    ): String {
        val mappingFile = File(config.outputAab.parentFile, "resources-mapping.txt")
        val entries = RawResourcePaths.entriesFromMapping(mappingFile, assetsEncryptConfig.filePatterns)
        if (entries.isEmpty()) {
            return "AAB res/raw 无可加密条目（清单未命中或路径映射缺失）"
        }
        val rawResult = ZipAssetEncryptor.patchZipInPlace(
            config.outputAab,
            assetsEncryptConfig,
            "base/res/raw/",
            rawCodec = true,
            explicitEntries = entries.mapTo(linkedSetOf()) { it.finalPath },
        )
        val summary = "AAB res/raw 加密 ${rawResult.encrypted} 个文件（命中 ${entries.size} 条）"
        rawResult.warnings.forEach { warning ->
            warnings.add(warning)
            config.onWarning(warning)
        }
        // 加密条目强制 DEFLATED，fd 读取必抛 IOException —— 构建期把冲突找出来告警。
        val conflicts = runCatching {
            RawResourceFdScan.fdConflicts(entries, config.outputAab) { it.startsWith("base/dex/") }
        }.getOrElse { error ->
            config.onWarning("AAB res/raw fd 冲突扫描失败（dex 不可解析？）: ${error.message}")
            return summary
        }
        if (conflicts.isNotEmpty()) {
            val warning = "AAB res/raw 有 ${conflicts.size} 个加密条目同时被 openRawResourceFd 读取" +
                "（加密条目为 DEFLATED，运行时必抛 IOException）：${RawResourceFdScan.describe(conflicts)}"
            warnings.add(warning)
            config.onWarning(warning)
        }
        return summary
    }

    fun obfuscate(config: Config): Result {
        require(config.inputAab.isFile) { "input AAB not found: ${config.inputAab.path}" }
        config.outputAab.parentFile?.mkdirs()
        if (config.outputAab.exists()) {
            config.outputAab.delete()
        }

        val bundlePath = config.inputAab.toPath()
        val outputPath = config.outputAab.toPath()
        val appBundle = AppBundleAnalyzer(bundlePath).analyze()
        ResourcesObfuscator(
            bundlePath,
            appBundle,
            config.whiteList,
            outputPath.parent,
            config.mappingFile?.toPath(),
            buildLogOf(warn = { config.onInfo(it) }),
        ).use { obfuscator ->
            obfuscator.withMode(obfuscator.getMode(config.obfuscationMode))
            val obfuscatedBundle = obfuscator.obfuscate()
            AppBundlePackager(obfuscatedBundle, outputPath).execute()
        }

        var dexFiles = 0
        var componentManifestFiles = 0
        var viewLayoutFiles = 0
        val postR8Config = ZipPostR8RenameProcessor.Config(
            componentMapping = config.componentMapping,
            viewMapping = config.viewMapping,
            axmlStrictMode = config.axmlStrictMode,
            projectPackagePrefixes = config.projectPackagePrefixes,
            excludeResXmlEntryPatterns = config.excludeResXmlEntryPatterns,
            stringEncrypt = config.stringEncrypt,
            dexPerturb = config.dexPerturb,
            controlFlow = config.controlFlow,
            androidBootClasspath = config.androidBootClasspath,
            assetsEncrypt = config.assetsEncrypt,
            onWarning = config.onWarning,
            onInfo = config.onInfo,
        )
        // dex 改写开关：改名/字符串加密/控制流扰动/资产加密都会改写 dex（与 APK 路径语义一致）。
        val dexWorkNeeded = postR8Config.componentMapping != null ||
            postR8Config.viewMapping != null ||
            postR8Config.stringEncrypt != null ||
            config.dexPerturb != null ||
            postR8Config.controlFlow != null ||
            config.assetsEncrypt != null
        // baseline profile 重编仅改名有意义（字符串加密不改变类名，空映射重编会让 profile 静默失效）。
        val postR8Ran = postR8Config.componentMapping != null ||
            postR8Config.viewMapping != null
        if (dexWorkNeeded) {
            val postR8Result = ZipPostR8RenameProcessor.processZipInPlace(config.outputAab, postR8Config)
            dexFiles = postR8Result.dexFiles
            componentManifestFiles = postR8Result.componentManifestFiles
            viewLayoutFiles = postR8Result.layoutFiles
        }

        MoltObfuscateBaselineProfileSync.maybeSync(
            logInfo = config.onInfo,
            zipFile = config.outputAab,
            syncEnabled = config.syncBaselineProfile,
            postR8Ran = postR8Ran,
            baselineProf = config.baselineProfileHumanReadable,
            obfuscationMapping = config.obfuscationMapping,
            failOnSyncFailure = config.failOnBaselineProfileSyncFailure,
        )

        val patchedRecords = ZipImageEntryPatcher.patchZipInPlace(
            zipFile = config.outputAab,
            seed = config.imageSeed,
            metadataScope = config.metadataScope,
            enabled = config.imageAntiDetectBundleFallback,
            perceptualNoise = config.imagePerceptualNoise,
        )
        if (patchedRecords.isNotEmpty()) {
            config.onInfo("AAB image metadata fallback patched=${patchedRecords.size}")
        }

        config.assetsProtect?.let { assetsConfig ->
            AssetsProtectionEngine.patchZipInPlace(config.outputAab, assetsConfig)
        }
        val assetEncryptWarnings = mutableListOf<String>()
        var rawEncryptSummary: String? = null
        config.assetsEncrypt?.let { assetsEncryptConfig ->
            val assetResult = ZipAssetEncryptor.patchZipInPlace(config.outputAab, assetsEncryptConfig, "base/assets/")
            assetResult.warnings.forEach { warning ->
                assetEncryptWarnings.add(warning)
                config.onWarning(warning)
            }
            if (assetsEncryptConfig.rawAssetsHelper != null) {
                rawEncryptSummary = encryptRawResources(config, assetsEncryptConfig, assetEncryptWarnings)
            }
        }

        val nativeScan = NativeLibScanner.scan(config.outputAab, listOf("base/lib/"))
        File(config.outputAab.parentFile, "native-scan.txt").writeText(nativeScan.report())
        if (nativeScan.findings.isEmpty()) {
            config.onInfo("so 明文扫描：${nativeScan.libs} 个 .so，未发现明文特征")
        } else {
            config.onWarning(
                "so 明文扫描：${nativeScan.libs} 个 .so，${nativeScan.findings.size} 处特征" +
                    "（详见 native-scan.txt）：" +
                    nativeScan.findings.take(3).joinToString("; ") { "${it.lib}(${it.kind})" },
            )
        }

        if (config.signing.isComplete) {
            val signer = AppBundleSigner(outputPath)
            signer.setBundleSignature(
                JarSigner.Signature(
                    config.signing.storeFile!!.toPath(),
                    config.signing.storePassword!!,
                    config.signing.keyAlias!!,
                    config.signing.keyPassword!!,
                ),
            )
            signer.execute()
        }

        val mappingInOutputDir = File(config.outputAab.parentFile, "resources-mapping.txt")
        val mappingTarget = File(config.mappingOutputDir, "resources-mapping.txt")
        config.mappingOutputDir.mkdirs()
        val resourcesMapping = when {
            mappingInOutputDir.isFile -> {
                Files.copy(
                    mappingInOutputDir.toPath(),
                    mappingTarget.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                mappingTarget
            }
            mappingTarget.isFile -> mappingTarget
            else -> null
        }
        return Result(
            assetEncryptWarnings = assetEncryptWarnings,
            rawEncryptSummary = rawEncryptSummary,
            outputAab = config.outputAab,
            resourcesMappingFile = resourcesMapping,
            dexFiles = dexFiles,
            componentManifestFiles = componentManifestFiles,
            viewLayoutFiles = viewLayoutFiles,
            imagePatchRecords = patchedRecords,
        )
    }
}
