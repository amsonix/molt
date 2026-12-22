# Molt 配置参考

> 中文 | English: [CONFIG.md](CONFIG.md)

[`molt { }`](../README.zh-CN.md#常用配置) 扩展块**全部**公开配置项。日常接入只需 README 中的常用子块；验包、`failOn*`、图片 overlay 细项等在此查阅。

未列出的 `variantConfig` 可覆盖项见各表「variant 可覆盖」列及文末汇总表。

## 顶层

以下选项都是 `molt { }` 的直接子项；下方小标题只用于导航。只有 `seed` 可在 `variantConfig` 中覆盖；其他可覆盖项在各子块中。

### 执行与兼容性

| 选项 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `enabled` | `Boolean` | `true` | 插件总开关 |
| `enabledBuildTypes` | `List<String>` | `release` | 仅对列出的 buildType 生效；需要时可加入 `debug`、`alpha` 等自定义 buildType |
| `seed` | `Int` | app：`applicationId.hashCode()`；library：`namespace.hashCode()` | 混淆随机种子（类名/资源名等）；**不再决定字符串加密密钥**；同 identity 保持一致 |
| `obfuscateAttrNames` | `Boolean` | `false` | 是否连 `attr` 资源名一起改。默认保留：运行时 `AttributeSet.getAttributeName()` 与消费方 XML 都按名字引用，静态判定不了谁在按名分发；`style`/`styleable` 等按 id 访问的类型不受影响。打开后 APK/AAB/AAR 三条通道都会改，AAR 消费方手写的 `app:原名=` 不会跟着改 |
| `projectPackagePrefixes` | `List<String>` | 由 `applicationId` 推导 | DEX 伴生类识别的工程包前缀 |
| `allowUnsignedOutput` | `Boolean` | `false` | 允许输出未签名包（仅本地调试） |
| `failOnAgpToolchainMismatch` | `Boolean` | `false` | AGP 与插件 pin 版本不一致时 fail build |
| `axmlStrictMode` | `Boolean` | `false` | binary layout 无法改 View 类名时 fail build |

### Keep 与产物校验

| 选项 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `keepXmlFiles` | `FileCollection` | 空 | 额外 keep.xml 文件，与自动发现合并 |
| `autoDiscoverKeepXml` | `Boolean` | `true` | 自动扫描 app 与 library 的 keep 文件：`res/raw/keep.xml` 及 res/raw 下含 `tools:keep` / `tools:discard` 的 XML |
| `mergeShrinkKeepXml` | `Boolean` | `false` | 合并外部 shrink-resources 插件产出的 keep |
| `shrinkKeepRelativePath` | `String` | `generated/shrink-resources/{variant}/res/raw/keep.xml` | shrink keep 路径模板 |
| `shrinkKeepGenerateTaskName` | `String` | `generateShrinkKeepXml{Variant}` | shrink keep 生成任务名模板 |
| `expectedCertificateSha256` | `String` | 空 | 期望的 APK 签名证书 SHA-256（可省略冒号/大小写）。设置后构建期会校验实际签名证书，不匹配 fail；为空时只验证签名有效并写 `integrity-report.txt` |
| `useFirebaseArtifactVerifyBaseline` | `Boolean` | `false` | 启用 Firebase/google-services 内置验包 baseline |
| `verifyApkKeep` | `Boolean` | `false` | APK 构建后校验 keep 资源未被混淆 |
| `failOnMissingApkKeep` | `Boolean` | `true` | `verifyApkKeep` 发现缺失时 fail build |
| `verifyBundleKeep` | `Boolean` | `false` | AAB 构建后校验 keep 资源未被混淆 |
| `failOnMissingBundleKeep` | `Boolean` | `true` | `verifyBundleKeep` 发现缺失时 fail build |
| `verifyAarKeep` | `Boolean` | `false` | 整包产出后校验 keep 资源未被改名（读 `R.txt` / res 条目）；非 `aarPackage` 模式下无效果 |
| `failOnMissingAarKeep` | `Boolean` | `true` | `verifyAarKeep` 发现缺失时 fail build |
| `failOnEmptyArtifactVerifyBaseline` | `Boolean` | `true` | 验包开启但 baseline 为空时 fail build |
| `failOnMissingShrinkKeepTask` | `Boolean` | `true` | `mergeShrinkKeepXml` 开启但任务不存在时 fail |

### 发布与构建集成

| 选项 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `hookCrashlyticsMappingUpload` | `Boolean` | `true` | hook Crashlytics 上传任务读取合成 mapping |
| `failOnCrashlyticsHookFailure` | `Boolean` | `false` | Crashlytics upload 接线失败时 fail build |
| `failOnReleaseMinifyDisabled` | `Boolean` | `false` | post-R8 能力开启但 `minifyEnabled=false` 时 fail build |
| `failOnJunkManifestMergeFailure` | `Boolean` | `true` | Junk Manifest 合并失败时 fail build |
| `syncBaselineProfile` | `Boolean` | `true` | 按合成 mapping 重编 baseline profile |
| `failOnBaselineProfileSyncFailure` | `Boolean` | `true` | profile 重编失败时 fail build |
| `baselineProfileHumanReadable` | `File` | variant 默认路径 | 覆盖 `baseline-prof.txt` 输入 |

## `junkCode { }`

编译期在独立源码目录生成 Junk 代码，参与 Java 编译并打进 DEX。

| 选项 | 类型 | 默认值 | 说明 | variant 可覆盖 |
|------|------|--------|------|----------------|
| `enabled` | `Boolean` | `true` | Junk Code 开关 | ✓ |
| `profile` | `String` | `light` | utility 类量级 preset | ✓ |
| `packageCount` | `Int` | `5` | 子包数量（`custom` 时生效） | ✓ |
| `classCount` | `Int` | `30` | utility 类总数，**不含** Activity（`custom` 时生效） | ✓ |
| `methodsPerClass` | `Int` | `8` | 每类方法数（`custom` 时生效） | ✓ |
| `activityCountPerPackage` | `Int` | `0` | 每子包生成的 Activity 数；`0` = 不生成组件 | ✓ |
| `excludeActivityJavaFile` | `Boolean` | `false` | 跳过 Activity `.java`，仍生成 layout / Manifest 片段 | ✓ |
| `mergeJunkManifest` | `Boolean` | `false` | 合并 Junk Activity 到 app Manifest（需 `activityCountPerPackage > 0`） | ✓ |
| `resPrefix` | `String` | `junk_` | Activity layout 资源名前缀 | ✓ |
| `packagePrefix` | `String` | `{applicationId}.shell.junk` | Junk 类包名前缀 | — |

### `profile` preset（仅 utility 类）

| profile | 子包数 | utility 类数 | 每类方法数 |
|---------|--------|--------------|------------|
| `light` | 5 | 30 | 8 |
| `medium` | 10 | 100 | 12 |
| `heavy` | 30 | 1500 | 20 |
| `custom` | 使用 `packageCount` / `classCount` / `methodsPerClass` | | |

## `componentRename { }`

R8 完成后，将 Manifest / layout / navigation 等引用的组件完整类名（FQCN）映射为随机短名，并 patch DEX。

```
com.example.app.SplashActivity       →  a.b.c
com.example.app.MainService          →  z0.re4.hu6
```

类名 simple name **也会变**，不是「只换包名」。

| 选项 | 类型 | 默认值 | 说明 | variant 可覆盖 |
|------|------|--------|------|----------------|
| `enabled` | `Boolean` | `true` | Activity / Service / Receiver / Provider 改类名 | ✓ |
| `excludePatterns` | `List<String>` | `*.debug.*`, `*Hilt_*`, `*_HiltModules*` | 不参与改名的 FQCN glob | — |

## `viewRename { }`

R8 完成后，替换 layout / navigation XML 中**自定义 View** 的类名（系统 / AndroidX 控件不改）。

| 选项 | 类型 | 默认值 | 说明 | variant 可覆盖 |
|------|------|--------|------|----------------|
| `enabled` | `Boolean` | `true` | 自定义 View 改类名 | ✓ |
| `excludePatterns` | `List<String>` | `*.debug.*`, `*Hilt_*`, `*_HiltModules*` | 不参与改名的类名 glob | — |
| `excludeResXmlEntryPatterns` | `List<String>` | 内置广告 SDK layout 规则 | 跳过改写的 layout 路径 glob | — |

## `resourceObfuscate { }`

编译期资源 overlay（图片改写、XML 注入等）。

| 选项 | 类型 | 默认值 | 说明 | variant 可覆盖 |
|------|------|--------|------|----------------|
| `enabled` | `Boolean` | `true` | 资源 overlay 开关 | ✓ |
| `renameXmlFiles` | `Boolean` | `false` | **已废弃，设置无效。** 仅保留以兼容旧脚本；开启会告警，不在编译期改资源名。资源名混淆在产物阶段进行（APK `resources.arsc`，library `aarPackage`） | ✓ |
| `renameResourceNames` | `Boolean` | `false` | **library 通道不提供**。AAR 的 `res/` 保存的是符号名，其有效性要到消费方 `aapt2 link` 时才检验，逐模块改名会破坏跨模块引用；在 library 上该设置被忽略并给出告警。资源名混淆只在最终 app 的 `resources.arsc` 阶段做 | — |
| `injectXmlJunk` | `Boolean` | `false` | 在 layout 末尾注入注释占位 | ✓ |
| `imageAntiDetect` | `Boolean` | `true` | 编译期图片 metadata 改写 | ✓ |
| `imageMarkerPrefix` | `String` | `shell-obfuscate-` | 图片 metadata 标记前缀；设置中性字符串可避免固定变换指纹 | ✓ |
| `imageMicroCompress` | `Boolean` | `true` | 图片微压缩总开关 | — |
| `imagePngMicroCompress` | `Boolean` | `false` | PNG 微压缩 | ✓ |
| `imageJpegMicroCompress` | `Boolean` | `true` | JPEG 微压缩 | ✓ |
| `imageMicroCompressQuality` | `Float` | `0.97` | 微压缩质量（0~1） | — |
| `imageJpegMetadataMode` | `String` | `both` | JPEG metadata 注入模式：`com` / `exif` / `both` | — |
| `imagePngExtraChunks` | `Boolean` | `true` | PNG 追加 extra chunk | — |
| `imagePerceptualNoise` | `Boolean` | `false` | LSB 微扰动（抗感知哈希比对） | — |
| `verifyImageAntiDetect` | `Boolean` | `true` | overlay 阶段校验图片改写生效 | — |
| `failOnUnchangedImageAntiDetect` | `Boolean` | `true` | 图片未改写时 fail build | — |
| `imageAntiDetectApkFallback` | `Boolean` | `true` | APK 产物变换阶段图片 metadata 兜底 | — |
| `verifyApkImageAntiDetect` | `Boolean` | `false` | APK 构建后 decode 校验全部 res 图片 | — |
| `failOnApkImageAntiDetectFailure` | `Boolean` | `true` | APK 图片校验失败时 fail build | — |
| `failOnSkippedUnsupportedImageAntiDetect` | `Boolean` | `false` | overlay 无法处理 PNG/JPEG 时 fail build | — |
| `imageAntiDetectBundleFallback` | `Boolean` | `true` | AAB 产物变换阶段图片 metadata 兜底 | — |
| `verifyBundleImageAntiDetect` | `Boolean` | `false` | AAB 构建后 decode 校验全部 res 图片 | — |
| `failOnBundleImageAntiDetectFailure` | `Boolean` | `true` | AAB 图片校验失败时 fail build | — |
| `overlayParallelism` | `Int` | `0` | overlay 并行度；`0` = min(4, CPU) | — |
| `incrementalOverlay` | `Boolean` | `true` | 按 res 目录 fingerprint 增量 skip | ✓ |
| `maxWebpExtendedSkipRatio` | `Double` | `0.05` | WebP 扩展格式 skip 占比阈值；`0` = 不校验 | — |

> **崩溃堆栈还原（行号）。** 如果 release 的 ProGuard 配置里没有
> `-keepattributes SourceFile,LineNumberTable`，产出的 `mapping.txt` 行号区间几乎全是 `0:0`，
> retrace 只能还原类名/方法名，**还原不到源码行**。AGP 默认的
> `proguard-android-optimize.txt` **不含**这两项，所以这是常见情况。
> molt 会从产物 DEX 检测出来，每次构建告警一次并给出修复方式。在 `proguard-rules.pro` 中加：
>
> ```
> -keepattributes SourceFile,LineNumberTable
> ```
>
> 代价约 +1–2% 体积。不加则崩溃堆栈无法还原到源码行。

> **运行时查找的资源自动保留（APK 与 AAB 通道）。** 改名之前，molt 会扫描 dex 中
> `Resources.getIdentifier("...")` 的调用点，并把对应的资源名加入保留列表（APK 用 `resources.arsc`、
> AAB 用 `base/resources.pb` 反查类型）。没有这一步，这些查找在改名后返回 0，调用方抛
> `Resources$NotFoundException`（见 releases/1.6.0.zh-CN.md）。扫描器会记录 name、defType、defPackage 与
> 调用方，并解析文档支持的 `package:type/name` 形态（仅当包名在应用资源表中）。未反查的名字不会
> 被盲目保留：显式 `android` 包记为平台/框架，普通三方类调用记为三方，来自应用类但未反查的作为
> `keep.xml` 告警候选。范围：只认得出**编译期常量**参数；扫描失败降级为告警而不阻塞构建。
>
> **注意（运行时按名查找）：** 资源名混淆会重写最终 `resources.arsc` 里的条目名。
> 在运行时**按名字**查找资源的库（`Resources.getIdentifier("...")`）会因此失效，
> 除非把它们的资源加入 keep：写进 `keep.xml` 并通过 `keepXmlFiles` 传入。
> 某次真实工程验证中，这类库在资源名被改写后抛出 `Resources$NotFoundException`；
> 把该库的资源名加入 keep 后恢复。

## `bundleResourceObfuscate { }`

APK / AAB 内 `resources.arsc` 与 res 路径混淆。

| 选项 | 类型 | 默认值 | 说明 | variant 可覆盖 |
|------|------|--------|------|----------------|
| `enabled` | `Boolean` | `true` | AAB 资源表混淆 | ✓ |
| `obfuscateApk` | `Boolean` | `true` | APK 资源表混淆 | ✓ |
| `obfuscationMode` | `String` | `default` | 混淆模式：`default` / `dir` / `file` | — |
| `mappingFile` | `File` | 自动生成 | 增量复用的 `resources-mapping.txt` | — |
| `reuseIncrementalMapping` | `Boolean` | `true` | 自动复用上次 Transform 的 mapping。**注意**：开启时修改 `seed` **不会**重新随机化资源名（已有条目保留旧名，仅 junk / 组件 / View 名跟随新 seed）；删除 `build/molt/<variant>/{apk,bundle}-resource/resources-mapping.txt` 可强制全量重滚。**keep 规则优先于旧 mapping**：把某个资源加进 `keep.xml` 后，即使旧 mapping 里有它的改名记录，也会恢复原名 | — |

## `assetsProtect { }`

产物阶段对 `assets/` 做轻量扰动（APK `assets/`、AAB `base/assets/`）：JSON 对象注入假字段、XML 形态文本追加注释、注入 seed 派生的假文件（`assets/molt_junk_<seed>/`）。**无运行时改动、不加密**——破坏内容/结构指纹同时保证读取方零影响。二进制与非文本文件一律不动；JSON 注入仅对结构合法对象生效（子串级操作，不解析）。

| 选项 | 类型 | 默认值 | 说明 | variant 可覆盖 |
|------|------|--------|------|----------------|
| `enabled` | `Boolean` | `false` | assets 扰动开关 | ✓ |
| `filePatterns` | `List<String>` | `*.json`, `*.txt`, `*.properties`, `*.html`, `*.js`, `*.xml` | 参与扰动的文件名 glob；含 `/` 的 pattern 按完整 entry 路径匹配 | — |
| `junkFileCount` | `Int` | `3` | 注入的假文件数量 | — |
| `excludePatterns` | `List<String>` | 空 | 跳过的文件名/路径 glob | — |

## `assetsEncrypt { }`

产物阶段对 `assets/` 命中清单的文件**加密**：清单命中且非媒体扩展名的条目加密为密文，并把字节码中所有 `AssetManager.open` 常量调用点改写为 `FogAssets.open()` 解密调用（ContentProvider 自动初始化，无需手动注册）。**运行时路径判定**：FogAssets 内置编译后的 `filePatterns` glob + AAPT no-compress 媒体扩展名列表（jpg/mp4/mp3/ttf 等 35 个），"路径命中清单且非媒体 → 解密，否则透传"——动态参数读取（如 `loadJSONFromAsset(fileName)` 封装）的加密文件也能解密。

**内置安全过滤：** openFd 常量调用自动排除（fd 无解密层）；媒体扩展名意图层排除（openFd 直读路径不经 Java 解密层）；加密条目强制 DEFLATED（openFd 遇压缩必抛 IOException，杜绝密文 fd）。动态拼接路径、反射读取的文件不加密（构建期告警提示）；WebView `file:///android_asset/` 建议迁移 `WebViewAssetLoader`（其 `open()` 调用点被自动覆盖）。

| 选项 | 类型 | 默认值 | 说明 | variant 可覆盖 |
|------|------|--------|------|----------------|
| `enabled` | `Boolean` | `false` | assets 加密开关 | ✓ |
| `filePatterns` | `List<String>` | 空 | 声明清单（文件名 glob，如 `*.json`）；命中的 assets 文件加密并走 FogAssets 解密 | — |
| `includeRawResources` | `Boolean` | `false` | 把 `res/raw/` 下命中 `filePatterns` 的文件一并加密（APK 与 AAB 均支持）；运行期由生成的 `RawAssets.open(res,id)` 探测文件头解密。`openRawResource(int)` 与 `openRawResource(int, TypedValue)` 都会改写到 `RawAssets` overload；两参 overload 先让 framework 填好 TypedValue，再返回解密流。`openRawResourceFd(int)` 不在改写范围，后者若指向加密条目，构建期会扫描并告警 | — |

## `stringEncrypt { }`

class 文件阶段（R8 之前）ASM 字符串加密：`LDC` 字符串替换为 `LDC`(密文) + `INVOKESTATIC Fog.d`。默认仅加密**工程包**（`projectPackagePrefixes`）内的字符串；自动生成的 `{applicationId}.shell.fog.Fog` 解密类由生成的 ProGuard keep 规则保活。因为发生在 **R8 之前**，新增解密调用会参与 dex 拆分计算，不会触发 65535 method index 上限；使用 AGP `Scope.ALL` class artifact，依赖库 class 也可覆盖。

**密文格式：`[4 char nonce][密文 char]`。** 前 4 个 char 是 **nonce**（由类 key、明文 hash、通道 domain 派生），不是密钥。明文 UTF-16 code unit 拆成 2 字节，经 **ChaCha20** 流异或后再做**流式扩散** `c[i] = p[i] ^ ks[i] ^ c[i-1]`（改一个密文字节，后面全崩），最后拼回 char——总长度不变。解密入口签名是 `dN(String 密文, String 类keyHex)`。

**密钥模型（12-15 起）。**
- `stringEncrypt.key` 是 128-bit 主密钥（32 位十六进制）；**未设置时每次构建随机生成**（打 warning，产物不可复现）。以前密钥由 `seed` 派生——`seed` 默认是 `applicationId.hashCode()`（公开），且 `deriveKey` 只有 4×16-bit 熵，等于密钥可由包名算出。
- 每个类一份 key：`类key = SHA-256(主密钥 ‖ 类名)` 的前 16 字节，再 SHA-256 展开成 32 字节 ChaCha20 key。调用点传入展开后的 key（64 位 hex 常量），**主密钥不进入 dex**；拿到一个类的 key 推不出另一个类或主密钥。
- `seed` 仍影响 Fog 类名与其它随机化，但不再决定加密密钥。
- 代价：同一明文在不同类会得到不同密文，**跨类字符串池去重失效**（类内仍去重）。R4 的测量工具见 `scripts/dedup-cost.py`。

**`static final String` 走第二条通道。** 它的 `ConstantValue` 也会被加密：字段初值替换为密文，
并在 `<clinit>` 开头还原（`字段 = Fog.dK("<密文>")`，没有 `<clinit>` 就新建）。常量值的密文使用
独立的 nonce 域，因此在 `<clinit>` 之外看到该密文，就意味着 R8 把常量传播到了读取点。
无调用点的探针字段在 sample release 里明文 0 次，并在真机上验证解回明文。

**`invokedynamic` 拼接（P0-1）。** Java 17 / Kotlin 会把 `"..." + x` 编译成
`StringConcatFactory.makeConcatWithConstants`，字面量片段在 bootstrap recipe 里，而不是 LDC。
插件在每个站点生成同类的私有静态 StringBuilder helper，让每个被选中的片段走正常的 LDC 加密路径；
原 recipe 被移除，片段也记入清单，所以自检覆盖这条通道。

> > JVM（jar）通道同样使用 per-class key 与 `(String, String)` 解密器；`decryptVariants` 对两条通道都生效。

**自检（P0-1）。** 加密任务在改写后扫描选择集内的类，把仍留下的字符串常量以 `resv:1` / `res:`
记录到清单。`inScopeLeaked` 统计这些**源残留**：加密选择集内的明文在 R8 之前仍留在选择集类里。
`projectPackageLeaked` 统计 R8 之后工程包类里的同值副本、但没有源残留的条数（通常是 R8 内联依赖
代码或被 `excludePatterns` 排除的类）；`externalLeaked` 是只在工程包外出现的副本。只有源残留和
原有通道级发现（空清单、工程范围内的 ConstantValue 明文仍在 `static_values`、ConstantValue
密文出现在 `<clinit>` 之外）会让 `fail` 失败，另外两类只作审计诊断。报告仍单独标出 ConstantValue：
带标记明文还在 `static_values` 说明通道没运行；带标记密文在 `<clinit>` 之外说明 R8 做了常量传播。
没有 `resv:1` 的旧清单退回工程包归因。运行时注解值与 Kotlin metadata 也是字符串常量，但无法被
加密；如果它同时是被加密的明文，需要把它加入 `keepStrings`，否则门禁会报源残留。

**能挡什么、挡不住什么。** 能挡住 `strings` / grep / 无目标搜索的批量离线解密。它**不是密码学强度的加密**：主密钥不在 dex，但每个类的 key 常量与解密函数都在 dex 里——定向分析把类 key 找出来一样能解；应把它当作"防 grep + 提高类间隔离"，而不是"抗有意分析"。白盒与 native 方案明确不做（见 `releases/1.6.0.zh-CN.md`）。

**内置安全过滤：** 类全名、dex 描述符（`L...;`）、纯标识符、含 `/` 的字符串（路径/URL）一律不加密——反射、Intent 组件名等不受影响。真实工程请结合 `keepStrings` 迭代并做运行时验证。

| 选项 | 类型 | 默认值 | 说明 | variant 可覆盖 |
|------|------|--------|------|----------------|
| `enabled` | `Boolean` | `true` | 字符串加密开关 | ✓ |
| `excludePatterns` | `List<String>` | `*.debug.*` | 类 FQCN glob（按 original 名匹配），命中的类整体不加密 | — |
| `keepStrings` | `List<String>` | 空 | 字符串内容正则白名单，命中的字符串保持明文 | — |
| `decryptVariants` | `Int` | `4` | 解密入口数量（`d0..dN-1`），调用点按密文哈希分配。hook 单个入口最多拿到最大一档（sample 观测：33 条去重明文的 30–36%，随随机 key 变动） | — |
| `key` | `String` | 未设置 → 每次构建随机 | 128-bit 主密钥（32 位十六进制）。显式设置才能在 CI 复现产物；未设置会打 warning | — |
| `perSitePatterns` | `List<String>` | 空 | 命中正则的每个**站点**用独立 key（KDF(类 key, 站点序号)）；密文互不相同、失去该串的跨站点/跨类去重。只给少量高价值串用 | — |
| `leakGate` | `String` | `warn` | 自检门禁：`fail` / `warn` / `off`。APK/AAB 的 `fail` 只对源残留与 ConstantValue 通道级发现失败；工程包内/R8 内联与包外同值副本只作诊断。报告含 status、evidence 与拆分计数；证据未变时跳过重扫。旧的 `molt.failOnConstantValueLeak=true` 等价 `fail`；AAR/JAR class-file 自检保留原有 evidence 复用与通道级失败语义 | — |

密钥由 `stringEncrypt.key` 派生（每类一份）；同明文同类同密文、跨类不同密文。**复现产物需显式设置 `stringEncrypt.key`**（未设置时每次构建随机）。`seed` 只影响类名/其它随机化。注意：开启 Crashlytics 时每次构建的 mapping file id 不同，产物不可字节级复现（见 README 注意事项 8）。

**per-site key。** `perSitePatterns` 命中的字符串按**站点**用独立 key（`KDF(类 key, 站点序号)`）：
每个站点的密文都不同、跨站点/跨类去重消失；建议只给少数高价值串（token、协议字段）用。
未命中的仍用类 key，保留类内去重。

**门禁与证据。** `leakGate` 控制字符串自检：`fail`（源残留与通道级发现让构建失败）、`warn`（默认，
只告警）、`off`（跳过）。报告写到 manifest 同目录的 `string-gate-report.txt`（AAB 为
`string-gate-report-aab.txt`），含 `status=PASS|PASS_WITH_WARNINGS|FAIL`、各项计数和
`evidence=<sha256>`；manifest 与最终 `classes*.dex` 哈希未变时复用证据（跳过重扫）。APK/AAB 的
报告同时拆出 `inScopeLeaked`（源残留；门禁）、`projectPackageLeaked`（R8 内联或排除类产生的
工程包内副本；诊断）与 `externalLeaked`（仅工程包外副本；诊断）。AAR/JAR 的 class-file 门禁仍以
class 条目摘要为 evidence（AAR 会跨 outputDir 清理保留上一轮报告），保留原有通道级失败语义。
`molt.failOnConstantValueLeak=true` 等价于 `fail`。

## `cff { }`（opt-in，默认关闭）

class 文件阶段（R8/D8 之前）的基本块控制流平坦化。支持 try/catch 与 switch（异常
handler 入口按栈深与帧可计算性单独把关，失败即逐方法回退）；跳过构造器、monitor、
JSR/RET 与超限方法。局部变量在入口按 ASM Analyzer 推断的类型
（int/float/long/double/null）初始化，保证 dispatcher 目标块的栈图合法。默认关闭。

> **行号已保留**：平坦化会把每条原指令的源码行跟着它走，并在行号变化处重新插入
> `LineNumberNode`，因此 retrace 仍能把被平坦化方法的栈帧还原到源码行（旧版本会整体删除调试信息）。

**覆盖哪些类**：`includeClasses` 非空时只处理这些内部名（精确匹配）。**留空时**回退到
`projectPackagePrefixes` 作为包前缀（`com/example/app/`），真实工程因此不必逐个列举业务类。
前缀匹配遵守 `/` 边界，且会排除插件自己生成的包（`{applicationId}.shell.junk/`、
`.shell.fog/`、`.shell.fogassets/`）——平坦化垃圾代码或加解密 helper 零收益，只白耗构建时间。

**方法预算与选择顺序**：`maxFlattenedMethods` 限制的是平坦化的**方法数**，不是类数。达到上限后，
后续候选计为 `因上限未尝试`（`skippedBudget`），日志里的 `候选` 包含这部分。类处理顺序固定为：
`priorityClasses`（列表顺序）→ `priorityPackages`（列表顺序）→ 含循环的非生成类 → 顶层非生成类 →
嵌套/合成类 → 生成类（`R`、`BuildConfig`、`ComposableSingletons`、Hilt/Databinding/合成类等），最后按类名排序。
是否含循环由一次低成本预扫描判断，让控制流密集的业务类排在简单 accessor/DTO 之前。
生成类只降权、不排除。这替代了旧的输入 jar 顺序，让截断可预期、可配置；需要优先处理哪些业务包时
用 `priorityPackages` 明确指定。构建日志同时打印类选择分档统计（`CFF 类选择顺序 ... loop-bearing=...`）
和方法级的候选/跳过原因。同一个局部变量槽在不同位置承载不同种类类型的方法会在平坦化前跳过，
计入 `局部类型冲突`：扁平化后的 dispatcher 会让原本类型流分离的块互相可达。真正进入平坦化的方法
还会用 ASM `BasicVerifier` 校验；若判定类型/栈数据无效，则恢复原方法并计入 `帧校验失败`，不输出
损坏的栈帧——这两道保护都是在 1.7.0 真实工程构建暴露 R8 拒绝栈映射后加入的，没有新增 keep 规则。

**关于 keep 规则**：显式模式下插件为每个列出的类生成 `-keep,allowobfuscation`。自动模式下
具体类集合只有任务执行期才知道，因此不生成精确 keep，R8 可能内联掉部分状态机
（已知限制，见 releases/1.6.0.zh-CN.md）。

| 选项 | 类型 | 默认 | 说明 |
|------|------|------|------|
| `enabled` | `Boolean` | `false` | 开关 |
| `includeClasses` | `List<String>` | 空 | 内部名（`com/example/Foo`）。**留空 = 用 `projectPackagePrefixes` 做包前缀覆盖** |
| `excludeMethods` | `List<String>` | 空 | 匹配 `com/example/Foo#method` 的正则；用于热点或校验方法 |
| `maxInstructions` | `Int` | `1000` | 超过该指令数则跳过（1.6.0 前为 120，几乎跳过全部真实业务方法） |
| `maxBlocks` | `Int` | `100` | 超过该基本块数则跳过（1.6.0 前为 12） |
| `skipLoops` | `Boolean` | `false` | **1.6.0 起默认值由 `true` 改为 `false`。** 业务方法几乎都有循环，跳过它们等于让 CFF 在真实工程上趋近于没开。代价：循环体每轮都要穿过 dispatcher。若无法接受该开销，设回 `true` 或用 `excludeMethods` |
| `maxFlattenedMethods` | `Int` | `500` | 每次构建最多平坦化的方法数；达到上限会记录未尝试候选数，并按类选择顺序截断 |
| `priorityClasses` | `List<String>` | 空 | 优先处理的类（内部名，也接受点分）；只影响方法上限下的顺序 |
| `priorityPackages` | `List<String>` | 空 | 优先处理的包（内部 `com/example/home/` 或点分 `com.example.home`）；只影响方法上限下的顺序 |

## `dexControlFlow { }`

R8 完成后对 DEX 做控制流混淆（`dexPerturb` 的实现已在 1.7.0 移除，这里真正改变指令序列）：

- **L2 指令替换**：`add-int` / `sub-int`（23x）→ `not-int` + `sub/add-int` + `add-int/lit8` 三条等价指令；目标兼作第一个源时用活跃性选出的死寄存器作临时寄存器，没有死寄存器则保留原指令。所有有 23x 等价形态的 `/2addr` 算术指令都转换为 23x；其他 23x 算术指令没有单临时寄存器的三指令恒等式，保持不变。
- **L1 不透明谓词**：在「只写不读」的常量指令前插入恒真的谓词，不改变任何结果。默认 `flt`（费马小定理的 long 展开）；`xorShare` 是更便宜的旧形态（双 share 恒真分支 + 等价别名路径）。
- 默认跳过 `<init>` / `<clinit>`、`move-result` 邻接点、带标签的汇合点（避免 ART 寄存器类型 merge 冲突）。

| 选项 | 类型 | 默认值 | 说明 |
|------|------|--------|------|
| `enabled` | `Boolean` | `false` | 控制流混淆开关 |
| `intensity` | `String` | `light` | `light`：每方法 1 个谓词点 + 约一半可替换指令；`full`：最多 3 个谓词点 + 全部可替换指令 |
| `predicateTier` | `String` | `flt` | L1 谓词形态：`flt`（默认，费马小定理；真机已验证）或 `xorShare`（更便宜的旧谓词） |
| `excludeMethods` | `List<String>` | 空 | 正则列表，匹配完整签名（如 `Lcom/x/Hot;->run()V`）；用于排除热点/校验/签名相关方法 |
| `flatten` | `Boolean` | `false` | opt-in 的 post-R8 DEX 基本块平坦化；需同时开启 `enabled`，候选经 ART 类型验证，失败逐方法回退 |

> 只在 post-R8 阶段生效，`minifyEnabled=false` 时意义有限。sample 全开档实测：L1 896 处 / L2 298 处，`classes.dex` +16%。

> **dex 层基本块平坦化（`flatten`）** 是 opt-in 能力，由
> `dexControlFlow { enabled.set(true); flatten.set(true) }` 控制；内部 Gradle 属性
> `-Pmolt.dexControlFlow.flatten=true` 仍作为 CI 覆盖保留。候选先经过 ART verifier 类型检查，
> 支持普通 throw、try/catch、monitor、保留直接 case 边与 switch-only 降级的 packed/sparse
> switch、fill-array-data、Android 框架/基础类头与保留前驱的分区派发，并在失败时逐方法回退。
> 1.8.0 复跑：282,678 次尝试 / 92,343 个成功（分区 25,857）；Pixel 4 全类 ART verify 与冷启动
> 通过。主要剩余失败：too-many-blocks 5,736、no-free-register 2,928、invalid-register 约 830；
> type-conflict 仍限制覆盖。见 [design/DEX-FLATTEN.zh-CN.md](design/DEX-FLATTEN.zh-CN.md) §4。

## `dexPerturb { }`（1.7.0 已移除实现）

> **nop 注入实现已在 1.7.0 移除。** deprecated 的 `dexPerturb` 开关仅为源码兼容保留：
> 设置 `enabled` 会输出告警，产物不变；`intensity` 只为兼容接受，不再生效（1.6 取值为
> `light`/`medium`/`heavy`）。需要反编译阻力请改用 `dexControlFlow`。

| 选项 | 类型 | 默认值 | 说明 | variant 可覆盖 |
|------|------|--------|------|----------------|
| `enabled` | `Boolean` | `false` | deprecated no-op；开启时告警 | ✓ |
| `intensity` | `String` | `light` | deprecated no-op；仅为兼容接受 | — |

## `aarPackage { }`

library 模块的整包（fat AAR）模式：把模块与运行时闭包里的工程依赖合并成一个受保护的 AAR 并发布。
**这是 library 唯一的产物保护通道**——不开时 library 只享有编译期能力（Junk / 资源 overlay / keep.xml / Fog）。

完整使用说明见 [Library / SDK 独立交付](LIBRARY.zh-CN.md)。

| 选项 | 类型 | 默认值 | 说明 |
|------|------|--------|------|
| `mode` | `String` | `off` | `off` = 不启用；`merge` = 合并运行时闭包里的工程依赖（含传递）；`single` = 单模块模式。写错值直接失败 |
| `excludeDeps` | `List<String>` | `[]` | 不合并的工程模块，如 `[":shared"]` |
| `artifactId` | `String` | `project.name` | 产物 artifactId；groupId / version 用 Gradle 的 `group` / `version` |
| `proguardFiles` | `List<String>` | `[]` | 给整包 R8 的规则文件；空则由 `buildTypes.<variant>.proguardFiles` 反射读取 |
| `mappingFile` | `File` | 未设置 | 上一版 `r8-mapping.txt`，走 `-applymapping` 钉住已分配的名字 |
| `conflictPolicy` | `String` | `fail` | 合并冲突策略：`fail` / `firstWins`（旧值 `hostWins` 仍接受） |
| `minifyEnabled` | `Boolean` | `false` | 在合并后的全图上跑 AGP 内嵌的 R8（shrink + 类名混淆）。**不能与 AGP 的 `minifyEnabled` 同时开** |
| `verifyResources` | `Boolean` | `true` | 用 aapt2 link 校验资源引用闭合，并取其 `--proguard` 规则 |

相关任务：

```bash
./gradlew :library:moltAarPackageRelease                      # 产出 build/molt-aar/<variant>/
./gradlew :library:moltPublishAarPackageReleaseToMavenLocal   # 发布 AAR + POM + 两份 mapping
```

## 构建期扫描

APK/AAB transform 末尾固定执行、只告警/写报告，不改变产物：

- `native-scan.txt`：扫描 `lib/**/*.so` / `base/lib/**/*.so` 的可打印字符串，命中 URL、`api_key`、`secret`、Bearer token 时 warn。
- `integrity-report.txt`：用 SDK `apksigner verify --print-certs` 验证签名并记录证书 SHA-256；配合 `expectedCertificateSha256` 可钉死证书。

## Retrace 栈还原任务

每个 app variant 注册一个 `retrace<Variant>DexStackTrace` 任务（如 `retraceGoogleReleaseDexStackTrace`）：
读该 variant 的 R8 mapping，把崩溃堆栈还原（含内联帧）。实现复用 AGP 运行时里自带的 R8 Retrace，
不额外引入 r8 依赖。

用法：把堆栈放进 `build/molt/retrace/<variant>/stacktrace.txt`（或 `-Pmolt.stacktrace=<file>`），
运行 `./gradlew :app:retrace<Variant>DexStackTrace`；输出在 `build/molt/retrace/<variant>/retraced.txt`。
AAR package 变体另注册 `retrace<Variant>AarStackTrace`（如 `retraceReleaseAarStackTrace`），
输入 `build/molt/retrace-aar/<variant>/stacktrace.txt`（或 `-Pmolt.aarStacktrace=<file>`），
输出 `build/molt/retrace-aar/<variant>/retraced.txt`；使用 `build/molt-aar/<variant>/r8-mapping.txt`。
未开 `minifyEnabled`（没有 mapping）或输入缺失时任务给出明确错误。

## `variantConfig { create("<variant>") { } }`

按 variant 名（如 `googleRelease`）覆盖全局配置。variant 名 = flavor + buildType 拼接（全小写）。在 variant 覆盖内，两个顶层 keep 校验开关归入 `verify { }` 子块。

```kotlin
variantConfig {
    create("googleRelease") {
        seed.set(42)
        junkCode { profile.set("heavy") }
        resourceObfuscate { imageAntiDetect.set(false) }
        bundleResourceObfuscate { obfuscateApk.set(false) }
        componentRename { enabled.set(false) }
        viewRename { enabled.set(false) }
        verify {
            verifyApkKeep.set(true)
            verifyBundleKeep.set(true)
        }
    }
}
```

| 子块 | 可覆盖项 |
|------|----------|
| （顶层） | `seed` |
| `junkCode` | `enabled`, `profile`, `packageCount`, `classCount`, `methodsPerClass`, `activityCountPerPackage`, `excludeActivityJavaFile`, `mergeJunkManifest`, `resPrefix` |
| `componentRename` | `enabled` |
| `viewRename` | `enabled` |
| `resourceObfuscate` | `enabled`, `renameXmlFiles`（已废弃 no-op）, `injectXmlJunk`, `imageAntiDetect`, `imageMarkerPrefix`, `imagePngMicroCompress`, `imageJpegMicroCompress`, `incrementalOverlay` |
| `bundleResourceObfuscate` | `enabled`, `obfuscateApk` |
| `assetsProtect` | `enabled` |
| `assetsEncrypt` | `enabled` |
| `stringEncrypt` | `enabled` |
| `dexPerturb` | `enabled`（deprecated no-op） |
| `verify` | `verifyApkKeep`, `verifyBundleKeep` |
