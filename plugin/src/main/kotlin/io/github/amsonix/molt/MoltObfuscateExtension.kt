package io.github.amsonix.molt

import io.github.amsonix.molt.internal.util.MoltOutputPaths

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import javax.inject.Inject
import org.gradle.api.model.ObjectFactory

abstract class MoltObfuscateExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {

    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)

    val enabledBuildTypes: ListProperty<String> = project.objects.listProperty(String::class.java).convention(
        listOf("release"),
    )

    /** 混淆随机种子；默认由 app 的 applicationId hash 推导。 */
    val seed: Property<Int> = project.objects.property(Int::class.java)

    /**
     * 是否连 `attr` 资源名一起改（默认 `false`）。
     *
     * `attr` 的名字会出现在运行时的 `AttributeSet.getAttributeName()` 里，按名分发的库
     * （自定义控件、三方 UI 框架）会因此失效；静态分析无法判断谁在按名读取。
     * 因此默认保留 attr 名字，只改 `style` / `styleable` / `drawable` 等按 id 访问的类型。
     *
     * 打开后 APK / AAB / AAR 三条通道都会改 attr 名；AAR 还会改写自身 layout 里的
     * `app:xxx=` 用法，但**消费方**工程里手写的 `app:原名=` 不会跟着改，跨模块引用会断裂。
     */
    val obfuscateAttrNames: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)

    /**
     * 期望的 APK 签名证书 SHA-256（可省略冒号/大小写）。设置后构建期会校验 APK 的实际签名证书，
     * 不匹配直接 fail；未设置时只验证签名有效并写 integrity-report.txt。
     */
    val expectedCertificateSha256: Property<String> =
        project.objects.property(String::class.java).convention("")

    val keepXmlFiles: ConfigurableFileCollection = project.objects.fileCollection()

    /**
     * 自动收集 app 与各 android.library 依赖模块中的 `res/raw/keep.xml`。
     * [keepXmlFiles] 仍可追加额外文件。
     */
    val autoDiscoverKeepXml: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)

    /** 自动合并外部 shrink keep.xml（按 [shrinkKeepRelativePath] 与 [shrinkKeepGenerateTaskName] 解析）。 */
    val mergeShrinkKeepXml: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)

    /**
     * shrink keep 相对路径模板，`{variant}` 替换为 variant 名。
     * 默认与常见 shrink-resources 插件输出布局兼容。
     */
    val shrinkKeepRelativePath: Property<String> = project.objects.property(String::class.java)
        .convention("generated/shrink-resources/{variant}/res/raw/keep.xml")

    /**
     * 依赖的 shrink keep 生成任务名模板，`{Variant}` 为 capitalized variant 名。
     * 任务不存在时按 [failOnMissingShrinkKeepTask] 处理。
     */
    val shrinkKeepGenerateTaskName: Property<String> = project.objects.property(String::class.java)
        .convention("generateShrinkKeepXml{Variant}")

    /** APK Transform 完成后校验 keep 资源名未被 shell 混淆改写（Firebase baseline + keep.xml 精确条目）。 */
    val verifyApkKeep: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)

    /** verifyApkKeep 发现缺失时 fail build。 */
    val failOnMissingApkKeep: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)

    /** AAB Transform 完成后校验 keep 资源名未被 shell 混淆改写（Firebase baseline + keep.xml 精确条目）。 */
    val verifyBundleKeep: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)

    /** verifyBundleKeep 发现缺失时 fail build。 */
    val failOnMissingBundleKeep: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)

    /** AAR 变换后校验 keep 资源名未被改名（读 R.txt / res 条目，不依赖 resources.arsc）。 */
    val verifyAarKeep: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)

    /** verifyAarKeep 发现缺失时 fail build。 */
    val failOnMissingAarKeep: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)

    /**
     * 使用内置 Firebase/google-services 验包 baseline（宿主集成 Firebase 时开启）。
     * 通用工程保持 false，由 keep.xml 自行声明关键资源。
     */
    val useFirebaseArtifactVerifyBaseline: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)

    /** 存在 Crashlytics upload 任务时，hook 其读取合成 mapping（无插件时自动跳过）。 */
    val hookCrashlyticsMappingUpload: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)

    /**
     * hookCrashlyticsMappingUpload 开启且 upload 任务存在但接线失败时 fail build（默认 warn）。
     */
    val failOnCrashlyticsHookFailure: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)

    /**
     * Release variant 未开启 R8（minifyEnabled=false）但 post-R8 能力（改类名 / arsc）仍开启时 fail build（默认 warn）。
     */
    val failOnReleaseMinifyDisabled: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)

    /**
     * verifyApkKeep/verifyBundleKeep 开启但未配置 Firebase baseline 且无 keep.xml 精确条目时 fail build。
     * 避免验包开关打开但实际跳过。
     */
    val failOnEmptyArtifactVerifyBaseline: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)

    /**
     * mergeShrinkKeepXml 开启但 shrink keep 生成任务不存在时 fail build。
     */
    val failOnMissingShrinkKeepTask: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)

    /** mergeJunkManifest 开启但 Manifest 合并失败时 fail build。 */
    val failOnJunkManifestMergeFailure: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)

    /**
     * 允许 Transform 输出未签名包（仅本地调试；默认 false）。
     * 为 true 时跳过 signingConfig 校验与 v2 签名。
     */
    val allowUnsignedOutput: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)

    /** AGP 与插件 pin 版本 major.minor 不一致时 fail build（默认 warn）。 */
    val failOnAgpToolchainMismatch: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)

    /** 非标准 binary XML 无法替换 View FQCN 时 fail（默认 warn + skip）；仅当仍含待改类名时 fail。 */
    val axmlStrictMode: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)

    /**
     * DEX synthetic 伴生类识别的工程包前缀（须以 `.` 结尾或会自动补全）。
     * 未配置时由插件按 defaultConfig.applicationId 推导。
     */
    val projectPackagePrefixes: ListProperty<String> = project.objects.listProperty(String::class.java)

    val junkCode: JunkCodeExtension = project.objects.newInstance(JunkCodeExtension::class.java)

    /** 按 variant 覆盖 junk 配置（对齐 AndroidJunkCode variantConfig）。 */
    val variantConfig: org.gradle.api.NamedDomainObjectContainer<MoltObfuscateVariantConfig> =
        project.objects.domainObjectContainer(MoltObfuscateVariantConfig::class.java)

    val componentRename: ComponentRenameExtension =
        project.objects.newInstance(ComponentRenameExtension::class.java)

    val resourceObfuscate: ResourceObfuscateExtension =
        project.objects.newInstance(ResourceObfuscateExtension::class.java)

    val bundleResourceObfuscate: BundleResourceObfuscateExtension =
        project.objects.newInstance(BundleResourceObfuscateExtension::class.java)

    val viewRename: ViewRenameExtension =
        project.objects.newInstance(ViewRenameExtension::class.java)

    /** post-R8 DEX 字符串加密（const-string → Fog 解密调用）。 */
    val stringEncrypt: StringEncryptExtension =
        project.objects.newInstance(StringEncryptExtension::class.java)

    /** APK/AAB assets 轻量扰动（假字段/注释 + seed 派生假文件）。 */
    val assetsProtect: AssetsProtectExtension =
        project.objects.newInstance(AssetsProtectExtension::class.java)

    /**
     * deprecated post-R8 DEX 扰动兼容 DSL。
     *
     * **1.6 起 legacy / deprecated；1.7.0 已移除实现**：`enabled`/`intensity` 仅为兼容
     * 保留，不改变产物、不进入反编译器 IR；请改用 [dexControlFlow]。
     */
    @Deprecated(
        "dexPerturb 的实现已在 1.7.0 移除；enabled/intensity 仅为兼容保留且不改变产物，请改用 dexControlFlow。",
    )
    val dexPerturb: DexPerturbExtension =
        project.objects.newInstance(DexPerturbExtension::class.java)

    /** post-R8 控制流混淆（指令替换 + 不透明谓词）。 */
    val dexControlFlow: DexControlFlowExtension =
        project.objects.newInstance(DexControlFlowExtension::class.java)

    /** class 文件阶段 CFF（ASM，R8 之前；实验性）。 */
    val cff: CffExtension =
        project.objects.newInstance(CffExtension::class.java)

    /** assets 文本加密（声明清单 + FogAssets 运行时解密，调用点改写）。 */
    val assetsEncrypt: AssetsEncryptExtension =
        project.objects.newInstance(AssetsEncryptExtension::class.java)

    /**
     * AAR 整包模式（fat AAR）：把本模块与依赖图里的工程依赖合并成一个 AAR 再统一保护。未开启时 library 模块只提供编译期能力（Junk Code / 资源 overlay / keep 发现），
     * 不产出「受保护的 AAR」——单模块改名无法与整条依赖图保持一致。
     */
    val aarPackage: AarPackageExtension =
        project.objects.newInstance(AarPackageExtension::class.java)

    /** 让 Groovy 与 Kotlin DSL 都支持 `aarPackage { ... }` 的块写法。 */
    fun aarPackage(action: org.gradle.api.Action<AarPackageExtension>) {
        action.execute(aarPackage)
    }

    /** post-R8 DEX 改写后按 HRF + 合成 mapping 重编 baseline.prof / baseline.profm。 */
    val syncBaselineProfile: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)

    /**
     * syncBaselineProfile 开启且 post-R8 rename 已执行时，profile **重编失败**则 fail build。
     * 缺少 baseline 源文件仅 warn+skip。
     */
    val failOnBaselineProfileSyncFailure: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)

    /** 覆盖 baseline-prof.txt；默认 app/src/&lt;variant&gt;/generated/baselineProfiles/baseline-prof.txt */
    val baselineProfileHumanReadable: RegularFileProperty = project.objects.fileProperty()

    internal val outputRoot: DirectoryProperty =
        project.objects.directoryProperty().convention(
            project.rootProject.layout.buildDirectory.dir(MoltOutputPaths.ROOT),
        )

}

abstract class JunkCodeExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)
    /**
     * 量级 preset：`light` / `medium` / `heavy` / `custom`。
     * `custom` 时使用下方 packageCount/classCount/methodsPerClass。
     */
    val profile: Property<String> = project.objects.property(String::class.java).convention("light")
    /** 子包数量；utility 类均分到各子包。profile=custom 时生效。 */
    val packageCount: Property<Int> = project.objects.property(Int::class.java).convention(5)
    /** utility 类总数（不含 Activity）。profile=custom 时生效。 */
    val classCount: Property<Int> = project.objects.property(Int::class.java).convention(30)
    val methodsPerClass: Property<Int> = project.objects.property(Int::class.java).convention(8)
    /**
     * 每个子包生成的 Activity 数；默认 0。
     * ponytail: 仅增加 DEX 方法数；配合 mergeJunkManifest 写入 Manifest。
     */
    val activityCountPerPackage: Property<Int> = project.objects.property(Int::class.java).convention(0)
    /**
     * 跳过 Activity .java，仍生成 layout 与 Manifest 条目（对齐 AJC excludeActivityJavaFile）。
     */
    val excludeActivityJavaFile: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)
    /** 将 junk Activity 合并进 merged manifest（需 activityCountPerPackage > 0）。 */
    val mergeJunkManifest: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)
    /** Activity layout 资源名前缀。 */
    val resPrefix: Property<String> = project.objects.property(String::class.java).convention("junk_")
    /** 未配置时由插件按 applicationId 推导为 `{applicationId}.shell.junk`。 */
    val packagePrefix: Property<String> = project.objects.property(String::class.java)
    /** 若修改 packagePrefix，插件会按 prefix 生成 -keep 规则（含子包）。 */
}

abstract class MoltObfuscateVariantConfig @Inject constructor(
    @get:org.gradle.api.tasks.Internal
    val name: String,
    objects: ObjectFactory,
) {
    /** 覆盖全局 [MoltObfuscateExtension.seed]。 */
    val seed: Property<Int> = objects.property(Int::class.java)

    val junkCode: JunkCodeVariantOverrideExtension =
        objects.newInstance(JunkCodeVariantOverrideExtension::class.java)

    val resourceObfuscate: ResourceObfuscateVariantOverrideExtension =
        objects.newInstance(ResourceObfuscateVariantOverrideExtension::class.java)

    val verify: VerifyVariantOverrideExtension =
        objects.newInstance(VerifyVariantOverrideExtension::class.java)

    val bundleResourceObfuscate: BundleResourceObfuscateVariantOverrideExtension =
        objects.newInstance(BundleResourceObfuscateVariantOverrideExtension::class.java)

    val componentRename: ComponentRenameVariantOverrideExtension =
        objects.newInstance(ComponentRenameVariantOverrideExtension::class.java)

    val viewRename: ViewRenameVariantOverrideExtension =
        objects.newInstance(ViewRenameVariantOverrideExtension::class.java)

    val stringEncrypt: StringEncryptVariantOverrideExtension =
        objects.newInstance(StringEncryptVariantOverrideExtension::class.java)

    val assetsProtect: AssetsProtectVariantOverrideExtension =
        objects.newInstance(AssetsProtectVariantOverrideExtension::class.java)

    @Deprecated("dexPerturb 的实现已在 1.7.0 移除；请改用 dexControlFlow。")
    val dexPerturb: DexPerturbVariantOverrideExtension =
        objects.newInstance(DexPerturbVariantOverrideExtension::class.java)

    val assetsEncrypt: AssetsEncryptVariantOverrideExtension =
        objects.newInstance(AssetsEncryptVariantOverrideExtension::class.java)
}

/** variantConfig { create("googleRelease") { junkCode { profile.set("heavy") } } } */
abstract class JunkCodeVariantOverrideExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val profile: Property<String> = project.objects.property(String::class.java)
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java)
    val packageCount: Property<Int> = project.objects.property(Int::class.java)
    val classCount: Property<Int> = project.objects.property(Int::class.java)
    val methodsPerClass: Property<Int> = project.objects.property(Int::class.java)
    val activityCountPerPackage: Property<Int> = project.objects.property(Int::class.java)
    val excludeActivityJavaFile: Property<Boolean> = project.objects.property(Boolean::class.java)
    val mergeJunkManifest: Property<Boolean> = project.objects.property(Boolean::class.java)
    val resPrefix: Property<String> = project.objects.property(String::class.java)
}

abstract class ResourceObfuscateVariantOverrideExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java)

    /** **已废弃，设置无效**（见 [ResourceObfuscateExtension.renameXmlFiles]）。 */
    @Deprecated("编译期改名已移除；资源名混淆改由产物阶段完成")
    val renameXmlFiles: Property<Boolean> = project.objects.property(Boolean::class.java)

    val injectXmlJunk: Property<Boolean> = project.objects.property(Boolean::class.java)
    val imageAntiDetect: Property<Boolean> = project.objects.property(Boolean::class.java)
    /** 1.5.0 F4：产物标记前缀，默认兼容值；设中性字符串可去指纹。 */
    val imageMarkerPrefix: Property<String> = project.objects.property(String::class.java)
    val imagePngMicroCompress: Property<Boolean> = project.objects.property(Boolean::class.java)
    val imageJpegMicroCompress: Property<Boolean> = project.objects.property(Boolean::class.java)
    val incrementalOverlay: Property<Boolean> = project.objects.property(Boolean::class.java)
}

abstract class VerifyVariantOverrideExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val verifyApkKeep: Property<Boolean> = project.objects.property(Boolean::class.java)
    val verifyBundleKeep: Property<Boolean> = project.objects.property(Boolean::class.java)
}

abstract class BundleResourceObfuscateVariantOverrideExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java)
    val obfuscateApk: Property<Boolean> = project.objects.property(Boolean::class.java)
}

abstract class ComponentRenameVariantOverrideExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java)
}

abstract class ViewRenameVariantOverrideExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java)
}

/** post-R8 DEX 字符串加密 DSL。 */
abstract class StringEncryptExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    /** 总开关；默认 true。默认仅加密工程包（projectPackagePrefixes）内的类。 */
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)

    /** 类名 glob（按 original 名匹配）；匹配的类整体不加密。默认 `*.debug.*`。 */
    val excludePatterns: ListProperty<String> = project.objects.listProperty(String::class.java).convention(
        listOf("*.debug.*"),
    )

    /** 字符串内容正则白名单；匹配的字符串不加密（如反射目标、SDK 约定格式）。 */
    val keepStrings: ListProperty<String> = project.objects.listProperty(String::class.java)

    /**
     * 走 **per-site key** 的字符串内容正则（R3：≤5% 高价值串）。
     *
     * 匹配的每个**站点**用独立 key（KDF(类 key, 站点序号)），密文互不相同，跨站点/跨类去重
     * 都消失；不匹配的仍用类 key（保留类内去重）。默认空 = 不启用。代价是每站多一份 key 常量。
     */
    val perSitePatterns: ListProperty<String> = project.objects.listProperty(String::class.java)

    /**
     * 字符串加密**主密钥**（32 位十六进制 = 16 字节，128-bit）。
     *
     * 不设置时每次构建随机生成——**产物不可复现**。CI 里要可复现请显式固定它。
     * 之前密钥是从 `seed` 派生的：`seed` 默认 `applicationId.hashCode()` 是公开值，
     * 等于把密钥写在包名里（而且只有 32 bit 熵）。这个属性把「混淆随机种子」与「加密密钥」
     * 分开：seed 仍可保持稳定（改名可复现），密钥必须另行提供。
     */
    val key: Property<String> = project.objects.property(String::class.java)

    /**
     * 解密入口数量。默认 4：生成 `d0..d3`，调用点按密文哈希分配。
     *
     * 目的：hook 一个解密方法只拿到约 1/N 的调用点与密文，而不是全部。
     * 代价：每个入口一份方法体；入口名由 `decryptMethodName()` 生成，**生成端（Fog 源码）
     * 与调用端必须同一个值**，算错就是全应用 `NoSuchMethodError`——已真机验证。
     */
    val decryptVariants: Property<Int> = project.objects.property(Int::class.java).convention(4)

    /**
     * 字符串加密自检的**门禁档位**：`fail` | `warn` | `off`（默认 `warn`）。
     *
     * `fail`：通道级失败（空清单、ConstantValue 失效、密文被传播到 `<clinit>` 外）让构建失败；
     * `warn`：只告警；`off`：完全跳过自检。报告写到 `string-gate-report.txt`
     * （`PASS` / `PASS_WITH_WARNINGS` / `FAIL`），发布脚本可检查该字段。
     * 旧的 `molt.failOnConstantValueLeak=true` 等价于 `fail`。
     */
    val leakGate: Property<String> = project.objects.property(String::class.java).convention("warn")
}

abstract class StringEncryptVariantOverrideExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java)
}

internal data class ResolvedStringEncryptSettings(
    val enabled: Boolean,
)

/** APK/AAB assets 轻量扰动 DSL。 */
abstract class AssetsProtectExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    /** 总开关；默认 false（需显式开启并配置 [filePatterns]）。 */
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(false)

    /** 参与扰动的文件名 glob（`*.json` 等）；含 `/` 的 pattern 按完整 entry 路径匹配。 */
    val filePatterns: ListProperty<String> = project.objects.listProperty(String::class.java).convention(
        listOf("*.json", "*.txt", "*.properties", "*.html", "*.js", "*.xml"),
    )

    /** 注入的假文件数量。 */
    val junkFileCount: Property<Int> = project.objects.property(Int::class.java).convention(3)

    /** 跳过扰动的文件名/路径 glob。 */
    val excludePatterns: ListProperty<String> = project.objects.listProperty(String::class.java)
}

abstract class AssetsProtectVariantOverrideExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java)
}

/** deprecated post-R8 DEX 扰动 DSL；1.7.0 起实现已移除，字段仅为兼容保留且 no-op。 */
@Deprecated("dexPerturb 的实现已在 1.7.0 移除；请改用 dexControlFlow。")
abstract class DexPerturbExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    /** 兼容保留；1.7.0 起 no-op。 */
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(false)

    /** 兼容保留；1.7.0 起 no-op（历史取值：`light` / `medium` / `heavy`）。 */
    val intensity: Property<String> = project.objects.property(String::class.java).convention("light")
}

/**
 * post-R8 控制流混淆（P1）：L2 指令替换 + L1 不透明谓词。
 *
 * 与已在 1.7.0 移除实现的 `dexPerturb` 不同，这里真正改变指令序列与分支结构：
 * - `light`：每方法 1 个不透明谓词点、约一半的 `add-int`/`sub-int` 被替换
 * - `full`：每方法最多 3 个谓词点、全部可替换算术指令
 *
 * 默认关闭。`excludeMethods` 是匹配 `L类;->方法名(参数)返回` 的正则列表，
 * 用于排除热点方法或与校验/签名相关的方法。
 */
abstract class DexControlFlowExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    /** 总开关；默认 false。 */
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(false)

    /** `light` / `full`。 */
    val intensity: Property<String> = project.objects.property(String::class.java).convention("light")

    /**
     * L1 谓词档位：`xorShare`（默认，双 XOR 共享，几乎无代价）或 `flt`（费马小定理）。
     *
     * `flt` 现在默认开启：2026-12-22 在真机验证通过（启动约 1.0 s，无 FATAL/VerifyError），
     * 体积 +0.12%、冷启动 +0.9%（5 次中位数）。临时寄存器优先取“方法内从未被引用”的寄存器，
     * 不再必然扩容；含 try/catch 的方法不扩容以保住异常表。
     * 设为 `xorShare` 可回到较便宜的旧谓词。
     */
    val predicateTier: Property<String> =
        project.objects.property(String::class.java).convention("flt")

    /** 方法签名正则（匹配 `Lcom/x/A;->run()V` 这类完整签名）。 */
    val excludeMethods: ListProperty<String> =
        project.objects.listProperty(String::class.java).convention(emptyList())

    /**
     * post-R8 DEX 基本块平坦化（DEX 层 flatten）。默认关闭，仍为 opt-in。
     *
     * 开启后对满足类型/结构准入的方法做 post-R8 基本块平坦化，失败逐方法回退。需要
     * [enabled] 同时为 true；可通过内部属性 `-Pmolt.dexControlFlow.flatten` 覆盖（CI 用途）。
     * 当前只支持普通分支、try/catch、monitor、switch、fill-array-data 等可用类型验证的形态。
     */
    val flatten: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)
}

/**
 * class 文件阶段的控制流平坦化（ASM，R8 之前）。
 *
 * 只处理 [includeClasses] 里的 project classes；不处理依赖、不处理 try/catch/switch 方法。
 * 默认关闭，先用在 1 个类上做真机验证。
 */
abstract class CffExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(false)

    /**
     * 内部名，如 `com/example/shell/sample/MainActivity`。
     *
     * **留空时**自动取 `projectPackagePrefixes` 转成包前缀（`com/example/app/`）做覆盖，
     * 不需要逐个列举业务类；显式列表始终叠加在包前缀之上。
     */
    val includeClasses: ListProperty<String> =
        project.objects.listProperty(String::class.java).convention(emptyList())

    /** 正则，匹配 `com/example/Foo#method`；用于排除热点/校验方法。 */
    val excludeMethods: ListProperty<String> =
        project.objects.listProperty(String::class.java).convention(emptyList())

    /**
     * 单个方法的上限。120 条指令在真实业务方法上几乎必然超限，`skippedTooLarge`
     * 会吃掉绝大多数候选——功能默认等于不生效。1000 让中等方法也能被平坦化。
     */
    val maxInstructions: Property<Int> =
        project.objects.property(Int::class.java).convention(
            io.github.amsonix.molt.internal.cff.CffClassTransformer.DEFAULT_MAX_INSTRUCTIONS,
        )

    val maxBlocks: Property<Int> =
        project.objects.property(Int::class.java).convention(
            io.github.amsonix.molt.internal.cff.CffClassTransformer.DEFAULT_MAX_BLOCKS,
        )

    /** 含循环的方法跳过（循环每轮过一次 dispatcher，实测约 4.7×）。 */
    /**
     * 是否跳过含循环的方法。
     *
     * **1.6.0 起默认 false**：业务方法几乎都有循环，跳过它们等于把 CFF 的覆盖率砍掉大半
     * （旧默认值让"开了 CFF"在真实工程上趋近于没开）。代价是循环法每轮都要穿过
     * dispatcher，运行时开销明显更高——构建会列出这些方法，供按需排除。
     */
    val skipLoops: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)

    /**
     * 全工程最多平坦化多少个方法；0 表示不限制。
     *
     * 达到上限时按 [priorityClasses] → [priorityPackages] → 含循环的非生成业务类 → 顶层业务类 →
     * 嵌套/合成类 → 生成类（R / BuildConfig / Compose / Hilt / Databinding）的顺序截断，
     * 同组内按类名排序；不再依赖输入 jar 的遍历顺序。
     */
    val maxFlattenedMethods: Property<Int> =
        project.objects.property(Int::class.java).convention(500)

    /**
     * 优先平坦化的类（内部名 `com/example/Foo`；也接受点分写法）。
     * 不影响是否包含，只影响 `maxFlattenedMethods` 上限下的处理顺序。
     */
    val priorityClasses: ListProperty<String> =
        project.objects.listProperty(String::class.java).convention(emptyList())

    /**
     * 优先平坦化的包（内部写法 `com/example/home/` 或点分 `com.example.home`）。
     * 泛化于类名匹配，同样只影响上限下的顺序。
     */
    val priorityPackages: ListProperty<String> =
        project.objects.listProperty(String::class.java).convention(emptyList())
}

@Deprecated("dexPerturb 的实现已在 1.7.0 移除；请改用 dexControlFlow。")
abstract class DexPerturbVariantOverrideExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java)
}

/** assets 文本加密 DSL。 */
abstract class AssetsEncryptExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    /** 总开关；默认 false。 */
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(false)

    /** 声明清单（文件名 glob，如 `*.json`）；命中的 assets 文件加密并走 FogAssets 解密。 */
    val filePatterns: ListProperty<String> = project.objects.listProperty(String::class.java)

    /**
     * 把 `res/raw/` 下命中 [filePatterns] 的文件也纳入加密（默认 false）。
     *
     * `res/raw` 走 `Resources.openRawResource(int)`，与 assets 不是同一条调用路径，
     * 因此需要额外的运行期 helper；开启后调用点会被改写到该 helper。
     */
    val includeRawResources: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)
}

abstract class AssetsEncryptVariantOverrideExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java)
}

abstract class ComponentRenameExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)

    val excludePatterns: ListProperty<String> = project.objects.listProperty(String::class.java).convention(
        DEFAULT_RENAME_EXCLUDE_PATTERNS,
    )
}

abstract class ResourceObfuscateExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)
    /**
     * **已废弃，设置无效**。
     *
     * 编译期只能往 source set 里加副本（删不掉原作者的文件），而且改不到 values 资源名、
     * 也改不到代码里的 `R.xxx` 引用——它从来没能真正完成"资源名混淆"。
     * 资源名混淆现在在产物阶段做：app 走 `resources.arsc`，library 走 `aarPackage` 的合并包。
     *
     * 保留这个属性只为让旧构建脚本不报 "unknown property"；设成 true 会在构建期告警。
     */
    @Deprecated(
        "编译期改名已移除；资源名混淆改由产物阶段完成（app: resources.arsc，library: aarPackage）",
    )
    val renameXmlFiles: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)

    /**
     * AAR 资源名混淆：改 res 条目名 + XML 引用 + R.txt + R 类字段。
     * 作用在 library 的最终 AAR 上；默认关闭。
     */
    val renameResourceNames: Property<Boolean> = project.objects.property(Boolean::class.java).convention(false)
    /** 默认关闭；开启后在 layout 末尾注入注释占位（不影响 aapt）。 */
    val injectXmlJunk: Property<Boolean> = project.objects.property(Boolean::class.java).convention(false)
    val imageAntiDetect: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)
    /** 1.5.0 F4：产物标记前缀，默认 "shell-obfuscate-"。 */
    val imageMarkerPrefix: Property<String> = project.objects.property(String::class.java).convention("shell-obfuscate-")
    /** master 开关；false 时 PNG/JPEG 微压缩均关闭。 */
    val imageMicroCompress: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)
    val imagePngMicroCompress: Property<Boolean> = project.objects.property(Boolean::class.java).convention(false)
    val imageJpegMicroCompress: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)
    val imageMicroCompressQuality: Property<Float> = project.objects.property(Float::class.java).convention(0.97f)
    val imageJpegMetadataMode: Property<String> = project.objects.property(String::class.java).convention("both")
    val imagePngExtraChunks: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)
    /** 可选 LSB 微扰动；默认关，防 pHash 场景按需开。 */
    val imagePerceptualNoise: Property<Boolean> = project.objects.property(Boolean::class.java).convention(false)
    val verifyImageAntiDetect: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)
    val failOnUnchangedImageAntiDetect: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)
    /** APK arsc 混淆时对 res 图片 entry 做 metadata 兜底。 */
    val imageAntiDetectApkFallback: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)
    val verifyApkImageAntiDetect: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)
    /** verifyApkImageAntiDetect 校验失败时 fail build（默认 true）。 */
    val failOnApkImageAntiDetectFailure: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)
    /** overlay 阶段 PNG/JPEG 等无法注入 metadata 时 fail build（WebP 扩展格式除外）。 */
    val failOnSkippedUnsupportedImageAntiDetect: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)
    /** AAB Transform 完成后 decode 校验全部 res 图片。 */
    val verifyBundleImageAntiDetect: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)
    val failOnBundleImageAntiDetectFailure: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)
    /** AAB Transform 阶段对 res 图片 metadata 兜底。 */
    val imageAntiDetectBundleFallback: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)
    /**
     * overlay 并行度；0 = min(4, CPU)。仅影响图片 anti-detect 与多 res 目录 cache miss。
     */
    val overlayParallelism: Property<Int> =
        project.objects.property(Int::class.java).convention(0)
    /**
     * 编译期 overlay 按 res 源目录增量：未变目录复用缓存，缩短增量构建。
     * ponytail: fingerprint 为 path+内容 hash；超大 res 目录首次扫描略慢，仍远快于全量图片处理。
     */
    val incrementalOverlay: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)

    /** WebP extended skip 占比 CI 阈值（0~1）；超过则 overlay 构建期 fail。0 = 不校验占比。 */
    val maxWebpExtendedSkipRatio: Property<Double> =
        project.objects.property(Double::class.java).convention(0.05)
}

abstract class BundleResourceObfuscateExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    /** 对最终 AAB 做 ResourceTable 混淆（官方 SingleArtifact.BUNDLE Transform）。 */
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)

    /** 对最终 APK 做 resources.arsc + res 路径混淆（SingleArtifact.APK Transform）。 */
    val obfuscateApk: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)

    /** ResChiper 模式：default / dir / file */
    val obfuscationMode: Property<String> = project.objects.property(String::class.java).convention("default")

    /** 增量复用的 resources-mapping.txt；未指定时默认读 [outputRoot]/&lt;variant&gt;/bundle-resource/resources-mapping.txt。 */
    val mappingFile: RegularFileProperty = project.objects.fileProperty()

    /** 为 true 时自动复用上次 Transform 输出的 resources-mapping（AAB 增量 arsc）。 */
    val reuseIncrementalMapping: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(true)
}

abstract class ViewRenameExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    /**
     * R8 之后在 APK/AAB Transform 里联动重命名 DEX 类型与 layout 二进制 tag。
     */
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)

    val excludePatterns: ListProperty<String> = project.objects.listProperty(String::class.java).convention(
        DEFAULT_RENAME_EXCLUDE_PATTERNS,
    )

    val excludeResXmlEntryPatterns: ListProperty<String> =
        project.objects.listProperty(String::class.java).convention(
            io.github.amsonix.molt.internal.bundle.ViewRenameSdkExcludes.defaultResXmlPatterns(),
        )
}

internal fun org.gradle.api.Project.moltExtension(): MoltObfuscateExtension =
    extensions.getByType(MoltObfuscateExtension::class.java)

internal fun MoltObfuscateExtension.resolveJunkConfig(
    variantName: String,
    applicationId: String,
): io.github.amsonix.molt.internal.junk.ResolvedJunkConfig {
    val override = variantConfig.findByName(variantName)?.junkCode
    fun <T> Property<T>.optional(): T? = if (isPresent) get() else null
    val packagePrefix = if (junkCode.packagePrefix.isPresent) {
        junkCode.packagePrefix.get()
    } else {
        io.github.amsonix.molt.internal.util.MoltObfuscateDefaults.junkPackagePrefix(applicationId)
    }
    return io.github.amsonix.molt.internal.junk.JunkConfigResolver.resolve(
        globalEnabled = junkCode.enabled.get(),
        globalProfile = junkCode.profile.get(),
        globalPackageCount = junkCode.packageCount.get(),
        globalClassCount = junkCode.classCount.get(),
        globalMethodsPerClass = junkCode.methodsPerClass.get(),
        globalActivityCountPerPackage = junkCode.activityCountPerPackage.get(),
        globalExcludeActivityJavaFile = junkCode.excludeActivityJavaFile.get(),
        globalMergeJunkManifest = junkCode.mergeJunkManifest.get(),
        globalResPrefix = junkCode.resPrefix.get(),
        globalPackagePrefix = packagePrefix,
        variantProfile = override?.profile?.optional(),
        variantEnabled = override?.enabled?.optional(),
        variantPackageCount = override?.packageCount?.optional(),
        variantClassCount = override?.classCount?.optional(),
        variantMethodsPerClass = override?.methodsPerClass?.optional(),
        variantActivityCountPerPackage = override?.activityCountPerPackage?.optional(),
        variantExcludeActivityJavaFile = override?.excludeActivityJavaFile?.optional(),
        variantMergeJunkManifest = override?.mergeJunkManifest?.optional(),
        variantResPrefix = override?.resPrefix?.optional(),
    )
}

internal fun MoltObfuscateExtension.resolveSeed(variantName: String, applicationId: String): Int {
    val variantSeed = variantConfig.findByName(variantName)?.seed
    if (variantSeed?.isPresent == true) return variantSeed.get()
    if (seed.isPresent) return seed.get()
    return applicationId.hashCode()
}

internal fun MoltObfuscateExtension.resolveResourceObfuscateSettings(
    variantName: String,
): io.github.amsonix.molt.internal.util.ResolvedResourceObfuscateSettings {
    val override = variantConfig.findByName(variantName)?.resourceObfuscate
    fun <T> Property<T>.optional(): T? = if (isPresent) get() else null
    return io.github.amsonix.molt.internal.util.ResourceObfuscateSettingsResolver.resolve(
        globalInjectXmlJunk = resourceObfuscate.injectXmlJunk.get(),
        globalImageAntiDetect = resourceObfuscate.imageAntiDetect.get(),
        globalImagePngMicroCompress = resourceObfuscate.imagePngMicroCompress.get(),
        globalImageJpegMicroCompress = resourceObfuscate.imageJpegMicroCompress.get(),
        globalIncrementalOverlay = resourceObfuscate.incrementalOverlay.get(),
        variantInjectXmlJunk = override?.injectXmlJunk?.optional(),
        variantImageAntiDetect = override?.imageAntiDetect?.optional(),
        variantImagePngMicroCompress = override?.imagePngMicroCompress?.optional(),
        variantImageJpegMicroCompress = override?.imageJpegMicroCompress?.optional(),
        variantIncrementalOverlay = override?.incrementalOverlay?.optional(),
    )
}

internal fun MoltObfuscateExtension.resolveVariantSettings(
    variantName: String,
): io.github.amsonix.molt.internal.util.ResolvedVariantSettings {
    val override = variantConfig.findByName(variantName)
    fun <T> Property<T>.optional(): T? = if (isPresent) get() else null
    return io.github.amsonix.molt.internal.util.VariantSettingsResolver.resolve(
        globalResourceObfuscateEnabled = resourceObfuscate.enabled.get(),
        globalVerifyApkKeep = verifyApkKeep.get(),
        globalVerifyBundleKeep = verifyBundleKeep.get(),
        globalBundleResourceObfuscateEnabled = bundleResourceObfuscate.enabled.get(),
        globalObfuscateApk = bundleResourceObfuscate.obfuscateApk.get(),
        globalComponentRenameEnabled = componentRename.enabled.get(),
        globalViewRenameEnabled = viewRename.enabled.get(),
        globalStringEncryptEnabled = stringEncrypt.enabled.get(),
        globalAssetsProtectEnabled = assetsProtect.enabled.get(),
        globalAssetsEncryptEnabled = assetsEncrypt.enabled.get(),
        variantResourceObfuscateEnabled = override?.resourceObfuscate?.enabled?.optional(),
        variantVerifyApkKeep = override?.verify?.verifyApkKeep?.optional(),
        variantVerifyBundleKeep = override?.verify?.verifyBundleKeep?.optional(),
        variantBundleResourceObfuscateEnabled = override?.bundleResourceObfuscate?.enabled?.optional(),
        variantObfuscateApk = override?.bundleResourceObfuscate?.obfuscateApk?.optional(),
        variantComponentRenameEnabled = override?.componentRename?.enabled?.optional(),
        variantViewRenameEnabled = override?.viewRename?.enabled?.optional(),
        variantStringEncryptEnabled = override?.stringEncrypt?.enabled?.optional(),
        variantAssetsProtectEnabled = override?.assetsProtect?.enabled?.optional(),
        variantAssetsEncryptEnabled = override?.assetsEncrypt?.enabled?.optional(),
    )
}

/**
 * AAR 整包模式（fat AAR）配置。
 *
 * 开启后，本模块不再是"一个单模块 AAR"，而是"本模块 + 依赖图里的工程依赖"合并成的一个 AAR。
 * 合并之后所有资源名、类名都在同一个包内，改名不再有跨模块一致性问题。
 */
abstract class AarPackageExtension @Inject constructor(
    private val project: org.gradle.api.Project,
) {
    /**
     * 模式：`off`（默认）、`single`、`merge`。这是 library 模块唯一会改写产物的开关。
     *
     * - **`off`**：不启用。library 只享受编译期能力（Junk / 资源 overlay / keep.xml / Fog），
     *   产物不被触碰
     * - **`single`**：只处理本模块自己，其余依赖留给 POM
     * - **`merge`**：把运行时闭包里的工程依赖（含传递）合并成一个自包含 AAR
     *
     * `merge` 会从 `runtimeConfiguration` 的解析结果里取所有工程模块，逐个用
     * `bundle<Variant>Aar` 合并——工程依赖在 POM 里没有坐标，不合并的话消费方会缺类和资源。
     * 已经单独发布的模块用 [excludeDeps] 排除；外部 Maven 依赖从不合并（保持 POM 声明）。
     *
     * 写错值会直接失败，不会静默退化成默认模式。
     */
    val mode: Property<String> =
        project.objects.property(String::class.java).convention("off")

    /** 不参与合并的工程依赖路径，例如 `[":shared"]`（该模块已单独发布）。 */
    val excludeDeps: ListProperty<String> =
        project.objects.listProperty(String::class.java).convention(emptyList())

    /**
     * 沿用上一次的 `r8-mapping.txt`（R8 的 `-applymapping`）。
     *
     * 作用：让已经分配过的名字保持不变——同一个版本重新构建、或小版本迭代时，
     * 已发布产物里的类名不会漂移。没出现在这份 mapping 里的类仍由 R8 正常分配。
     */
    val mappingFile: org.gradle.api.file.RegularFileProperty =
        project.objects.fileProperty()

    /**
     * 显式声明给整包 R8 用的规则文件（相对工程目录）。
     *
     * 不声明时自动读工程自己的 `buildTypes.<variant>.proguardFiles`；
     * 声明后**只用这里列的**，便于把规则固定下来、不依赖 AGP 内部实现。
     */
    val proguardFiles: ListProperty<String> =
        project.objects.listProperty(String::class.java).convention(emptyList())


    /** 产物 AAR 的 artifactId，默认取 `project.name`。 */
    val artifactId: Property<String> = project.objects.property(String::class.java)

    /**
     * 合并冲突策略：
     * - `fail`（默认）：同名资源 / 路径 / class 内容不同即构建失败
     * - `firstWins`：按优先级保留第一个（入口模块优先），被覆盖的记入 merge-report
     *   （旧值 `hostWins` 仍接受）
     */
    val conflictPolicy: Property<String> =
        project.objects.property(String::class.java).convention("fail")

    /**
     * 在合并后的完整类图上跑一次 R8（整包是唯一能看见全图的形态）。
     * 默认关闭：它会真正做 shrink/改名，公开 API 需要你在 proguard-rules.pro（自己的 R8）
     * 与 consumer-rules.pro（消费方的 R8）里各声明一次。
     */
    val minifyEnabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(false)

    /**
     * 用 aapt2 link 当引用分析器：比正则准（注释里的引用不会误报），
     * 并能生成 R8 需要的 "被资源按名引用的类" keep 规则。
     * aapt2 不可用时自动跳过，不影响构建。
     */
    val verifyResources: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)
}

/**
 * 组件 / View 改名的默认排除项（Hilt 生成类与 debug 变体）。
 *
 * 单独抽成常量是为了让 aarPackage 的前置校验能区分「用户显式配置了排除项」
 * 与「只是拿到了默认值」——否则该校验永远通过。
 */
internal val DEFAULT_RENAME_EXCLUDE_PATTERNS: List<String> =
    listOf("*.debug.*", "*Hilt_*", "*_HiltModules*")
