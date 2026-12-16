# 验证覆盖矩阵（app 回归 + library 验收）

> 对应 main（2026-12-15）。当前自动化测试：**454 项，0 失败（14 skipped）**（AGP 8.13.2 / Gradle 8.13 默认矩阵）。
> 1.6.0 新增功能另有验收条目（G34–G42 / R13–R15），见 `ACCEPTANCE.zh-CN.md` §1.3.1。

## 1. 能力 × 测试覆盖

| 能力 | app 侧覆盖 | library 侧覆盖 | 缺口 |
|------|-----------|---------------|------|
| Junk Code | `JunkCodeGeneratorTest`、`JunkConfigResolverTest`、`JunkManifestMergerTest`；feature probe F04 | `smoke_libraryAarTransformAgainstConfiguredAgp` 断言 classes.jar 含 `shell/junk/` | 无 |
| 资源 Overlay | `ResourceObfuscatorTest`、`ImageMetadataAntiDetectProcessorTest`、`ResDirOverlayCacheTest` 等；F01–F04 | 上述 smoke 断言 `:library:moltObfuscateResourcesRelease` 执行；demo 产出 overlay 缓存 | 无 |
| 资源表/资源名混淆 | `ApkResourceTableRewriterTest`、`ResourcesObfuscatorLifecycleTest`；F05–F08 | `AarResourceRenamerTest` + `smoke_libraryAarResourceNameObfuscation`（含 keep 资源保留、mapping 发布） | 无 |
| Component 改类名 | `ComponentScannerTest`、`RenameMappingTest`、`DexBinaryPatchWriterTest`；F09 | `AarClassRenamerTest` + `smoke_libraryAarTransformAgainstConfiguredAgp`（Manifest + classes.jar + mapping） | 无 |
| View 改类名 | `ViewClassScannerTest`、`TextXmlViewClassReplacerTest`；F09 | **新增** smoke 断言：自定义 View 的 layout XML 引用与 classes.jar 条目均改名、view-mapping 生成 | 无 |
| 字符串加密 | `StringEncryptorTest`；F16 / F17 | `AarClassTransformVisitorsTest`（密文可还原）+ `smoke_libraryAarStringEncryptionAndPerturb` | 无 |
| 控制流扰动 | `DexPerturberTest`；F21 | 单测 + **新增** smoke 断言 AAR class 中注入 nop | 无 |
| assets 扰动 | `AssetsProtectionEngineTest` | **新增** `smoke_libraryAarAssetsEncryptCallSiteRewrite` 断言注入假 txt 条目 | 无 |
| assets 加密 | `AssetsEncryptTest`；F20 | `AarAssetsCallSiteVisitor` 单测 + smoke（明文消失、调用点变 FogAssets.open） | 无 |
| Mapping 合成 | `MappingMergerTest`、`R8MappingAliasExpanderTest`；F00 | smoke 断言 mapping 只在 build 输出目录、AAR 内无 `META-INF/molt/`；demo 实测 | 无 |
| Baseline Profile | `MoltObfuscateBaselineProfileSyncTest`、`ZipArtProfilePatcherTest`；F13 | 不适用（宿主 app 生成） | N/A |
| Keep 验包 | `ApkResourceKeepVerifierTest`、`AabResourceKeepVerifierTest`、`MoltObfuscateArtifactVerifyTest`；F11 / F12 | `AarResourceKeepVerifierTest` + smoke 开启 `verifyAarKeep` | 无 |
| 增量/缓存 | Gradle up-to-date 全量覆盖 | `smoke_libraryAarTransformIsCacheable`（二次构建 UP-TO-DATE / FROM-CACHE） | 无 |
| app+library 同构建 | — | `smoke_libraryAndAppBothApplyMoltPlugin`、`smoke_appBuildDoesNotTriggerLibraryAarTransform`（APK/AAB 均验） | 无 |
| 运行时按名查找保留（1.6/1.7 P0-2） | `RuntimeLookupResourceScannerTest`（8）；sample `lookup=ok`/`lookupfull=ok`；AGP 矩阵每档构建 | AAB 扫描（`base/dex` + `base/resources.pb`） | 真实工程全功能：57 个名字，36 保留，21 未反查已分类为平台 12 / 三方 9 / 应用自有 0；TypedValue raw helper 在 sample 真机 `rawtyped=ok` |
| 字符串密文算法（1.6） | `StringFogStrengthTest`（ChaCha20、篡改、错误 key）；真机 `fogbench` | AAR 通道同引擎 | — |
| ConstantValue 通道（1.6） | `StaticConstantRuntimeTest`；真机 `const=ok` | AAR 的 `visitField` 通道 | 真实工程里 `static final String` 比例未测 |
| 字符串自检门禁（1.6/1.7 P0-1） | `StringLeakGateTest`、`ClassStringLeakGateTest`、源残留归属/清单 parser 与 `ClassStringConstantsTest`；sample 注解源残留（`-PleakProbe`）+ 空清单（`-PleakGateEmpty`）回归覆盖 fail/warn/off；AAB 报告由 `verify-aab.sh` 断言；AAR/JAR 有 class-file 报告与 evidence 复用；旧 `molt.failOnConstantValueLeak` 等价 fail；所有 F 行断言 gate 报告 | AAR/JAR class-file 扫描保留原有语义 | 真实工程 full-feature AAB：`inScopeLeaked=0`、`constantValueStillInStaticValues=0`，Pixel 4 universal 安装/ART verify/首页启动通过；AAR sample 一处 `hello` 残留；注解/metadata 值需要 `keepStrings` |
| 字符串密钥模型（1.6） | `StringFogStrengthTest`（per-class、per-site、无内嵌 key）；`StringEncryptorTest`；`AarClassTransformVisitorsTest`（per-site）；sample `PerSiteFixture` + 真机 `perseite=ok`；`-PnoSampleKey` 回归覆盖未设置告警 | AAR `LibraryEncryptProbe` 反射；JVM `JarStringEncryptTest` | 密钥提取仍是已知边界 |
| 输出 DEX 结构校验（1.6） | `DexStructureVerifierTest`（4）；sample 构建日志；AGP 矩阵每档断言日志 | — | 不覆盖 ART 类型验证（见 RESEARCH） |
| retrace 任务（1.6） | `regression.sh`：app `sample/retrace-probe.txt` 断言内联帧；AAR `sample/library-retrace-probe.txt` 断言 a→readStyleable | AAR 通过 `retraceReleaseAarStackTrace` | JAR 无 R8 mapping，不适用 |
| 发布产物敏感扫描（1.6） | `verifyPublishArtifacts` + `scripts/scan_publish_artifacts.py`（注入词实测 FAILED） | — | 真实标识需外部注入才验证 |
| Feature probe F 行（1.6） | F16/F17 断言 APK/AAB dex 无 `feature-probe-constant-24680` / `feature-per-site-probe-value`；F19 真机断言 `const=ok`、`perseite=ok`；除 assets-encrypt/dex-perturb 外所有 F 行断言 gate 报告存在且非 FAIL | F17 走 AAB 断言 | F11/F12 keep-verify 仍受既有 layout 断言问题影响（与 1.6 无关，待查） |
| AGP 矩阵 1.6 smoke（1.6） | `smoke_1_6StringEncryptionAgainstConfiguredAgp`：4 档 CI 矩阵 + 18 行矩阵全部通过（18/18 只跑 1.6 probe）；断言 perSite、gate 报告 PASS、DEX 结构校验日志 | — | 18 行矩阵的其余 5 个 probe 仍为历史基线，未在本轮重跑 |
| AAB 1.6 断言（1.6） | `verify-aab.sh` 断言报告 PASS、ConstantValue/per-site 明文消失；有设备时安装 universal APK 跑 `const/lookup/perseite/fogbench`（R17） | AAB 往返走 bundletool | CI extra-checks 无设备时跳过 R17；`runtime-smoke` 已跑 |
| AAR 1.6 夹具（1.6） | `LibraryEncryptProbe` + JVM 反射读回 per-site/ConstantValue/LDC；classes.jar 明文消失 | AAR package（merge） | AAR 无运行时宿主断言 |
| JAR per-site（1.6） | `JarStringEncryptTest.perSiteKeyGivesEachOccurrenceItsOwnCiphertextAndDecrypts`；sample/jvm 夹具；`-PjvmKey` 决定性 | — | 无 per-site 的 JVM 运行时专用探针（greeting 覆盖路径） |

## 2. 三层验证命令

### 第一层：单元 + TestKit 集成（PR 必跑）

```bash
./gradlew :plugin:test
```

覆盖 454 项：引擎单测 + library AAR 端到端 smoke + app/library 同构建行为回归。

### 第二层：app 回归（feature probe / E2E）

```bash
# APK/AAB transform E2E（需显式打开开关）
RUN_SHELL_TRANSFORM_E2E=1 ./gradlew :plugin:test

# feature probe 矩阵（gate 档为 PR 必跑）
FEATURE_PROBE_TIER=gate ./gradlew :plugin:moltObfuscateFeatureProbeMatrix

# 跨 AGP 版本
./gradlew :plugin:test -PtestAgp=8.0.2 -PtestGradle=8.0
./gradlew :plugin:test -PtestAgp=9.3.1 -PtestGradle=9.5.0
```

app 侧功能点 F00–F21 在 `tools/feature-probe-matrix.txt` 中逐行定义，gate 档覆盖 baseline、overlay-rename、arsc-apk/aab、rename-apk、string-fog-assets；nightly 档覆盖其余。1.6.0 没有新增 F 行：新功能的断言由单测 + `runtime-acceptance.sh --app`（const/lookup/fogbench/flatsem）承担，见 ACCEPTANCE §1.3.1。

### 第三层：library 验收（独立 AAR 交付）

```bash
# 指定 library 端到端用例
./gradlew :plugin:test --tests "io.github.amsonix.molt.AgpCompatibilityTest.smoke_library*"

# 跨版本验收（sample 为 AGP 8.0.2）
./gradlew :plugin:test --tests "io.github.amsonix.molt.AgpCompatibilityTest.smoke_libraryAarTransformAgainstConfiguredAgp" -PtestAgp=8.0.2 -PtestGradle=8.0
./gradlew :plugin:test --tests "io.github.amsonix.molt.AgpCompatibilityTest.smoke_libraryAarTransformAgainstConfiguredAgp" -PtestAgp=9.3.1 -PtestGradle=9.5.0

# 真实 demo（sample，AGP 8.0.2）
./gradlew :plugin:publishToMavenLocal
# 按 sample/library/build.gradle 开启 molt 后：
./gradlew -p sample :library:assembleRelease
```

demo 验收产物：
- `sample/library/build/outputs/aar/library-release.aar`
- `sample/library/build/molt/release/aar-mapping/`（component/view/resource/mapping）
- AAR 内**不含**任何 mapping / seed 元数据（防逆向泄露）

## 3. 关键边界（已回归，不要误判）

- `./gradlew :app:assembleRelease` / `:app:bundleRelease` **不会**触发 library AAR transform（AGP 8.0.2 / 8.13.2 / 9.3.1 实测）；library 的编译期任务会执行。
- 因此 library 的 AAR 保护只在显式构建 library AAR（`:library:assembleRelease` / `bundleReleaseAar` / 发布）时生效。
- library 侧 `componentRename` / `viewRename` / `renameResourceNames` / `stringEncrypt` / `assetsEncrypt` 默认关闭，验收时必须显式开启。
