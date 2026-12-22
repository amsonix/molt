# 验收标准（Acceptance Criteria）

English: [ACCEPTANCE.md](ACCEPTANCE.md)

**每个验收点都标注了执行方式与入口。** 每个条目都给出了可执行的入口命令与判定标准，
照着表格逐条跑即可完成验收，不依赖任何未入库的材料。

---

## 0. 放行规则

| 类型 | 含义 | 不满足时 |
|---|---|---|
| **A 类** | 自动化检查，必须全绿 | **不许发** |
| **B 类** | 依赖仓库外工程、真实设备或外部控制台的验收；可用 `scripts/m-acceptance.sh` 本地自动复跑，但默认 CI 不覆盖，结果须记录 | 不许发（除非在发版说明里写明豁免理由） |
| **S 类** | 半自动：主体逻辑可自动，但需要一次人工触发或阈值判定（临时夹具、adb 计时、外部账号） | 按 B 类记录：发版前完成并在验收表写明结果 |
| **C 类** | 一次性触发（首次真实执行） | 首次发布前必须做过一次 |

**跳过 ≠ 通过**：所有脚本用退出码 `3` 表示"跳过"（缺设备 / 缺工具），
回归会打印「（…跳过）」而不是 ✅。**A 类项出现跳过，按未验收处理。**

---

## 1. 验收矩阵

### 1.1 构建期（无需设备）

| 编号 | 验收点 | 判定标准 | 方式 | 执行入口 |
|---|---|---|---|---|
| **G1** | 单元测试 | 570 条全绿、0 失败（16 skipped） | **自动** | `./gradlew :plugin:test :resource-keep:test` |
| **G2** | AGP E2E 探针 | APK / AAB 变换 + AAR 合并 8 条全过 | **自动** | `regression.sh`（`--fast` 会跳过） |
| **G3** | app 通道产物 | APK 与 AAB 都能构建出来 | **自动** | `regression.sh` |
| **G4** | APK 资源名混淆 | 原资源名 `color_2E79B8` 在 arsc 里消失 | **自动** | `regression.sh` |
| **G5** | keep.xml 资源原名 | `lib_name` / `library_drawable` 保持原名 | **自动** | `regression.sh` |
| **G6** | 类名混淆 | 原名 `LibraryActivity` 在 dex 里消失 | **自动** | `regression.sh` |
| **G7** | APK 签名 | `apksigner verify` 通过 | **自动** | `regression.sh` |
| **G8** | APK 对齐 | `zipalign -c -v 4` 通过 | **自动** | `regression.sh` |
| **G9** | 可复现性 | 同一输入两次构建 APK **字节一致** | **自动** | `regression.sh` |
| **G10** | AAB 往返 | bundletool 能把转换后的 AAB 还原成 APK，且 arsc 无原名 | **自动** | `regression.sh --aab` |
| **G11** | 整包 AAR 产物 | AAR / POM / r8-mapping / resource-mapping / merge-report 齐全 | **自动** | `regression.sh` |
| **G12** | 整包资源名混淆 | 资源名已改、keep 资源保留原名 | **自动** | `regression.sh` |
| **G13** | 增量正确性 | 输入未变时任务 `UP-TO-DATE` | **自动** | `regression.sh` |
| **G14** | consumer rules 落盘 | 合并后的 AAR 里有 `proguard.txt` | **自动** | `regression.sh` |
| **G15** | 单模块通道 | AAR 构建通过 + 资源名混淆生效 | **自动** | `regression.sh` |
| **G16** | 单模块负向 | 跨模块引用**必须失败**并指名到资源 | **自动** | `regression.sh` |
| **G17** | 宿主消费（编译） | 独立宿主工程依赖 AAR 能编译，keep 资源可解析 | **自动** | `regression.sh --consumer` |
| **G18** | 宿主开 R8（构建） | 宿主 `isMinifyEnabled=true` 能构建成功 | **自动** | `regression.sh --consumer` |
| **G19** | consumer rules 生效 | SDK 公开 API 类在宿主 R8 后仍在 dex（只能靠 AAR 的 proguard.txt 活） | **自动** | `regression.sh --consumer` |
| **G20** | 变异检验 | 8 个变异全部被测试杀死（0 存活） | **自动** | `scripts/mutation-check.sh` |
| **G21** | 升级连续性 | 用上一版 mapping 重建后已分配名字不变；对照无 mapping 时不钉名 | **自动** | `scripts/upgrade-continuity.sh` |
| **G22** | 控制流 A/B | 关开关两次构建 `classes.dex` SHA 相同；打开后改变，`--info` 有 L1/L2 计数（sample 896/298） | **A 类·自动**（`regression.sh`；CI `runtime-smoke`） | `-PnoControlFlow` 对照 |
| **G23** | attr/style 策略 | APK `attr/*` 保留原名、`style/*` 已改短；AAB 映射 `R.attr` 0 条、`R.styleable` 已改短 | **A 类·自动**（`regression.sh`；CI `runtime-smoke`） | `aapt2 dump` + mapping |
| **G24** | res/raw 密文 | APK/AAB 命中条目以 `MOLTRAW` 开头（40 字节 = 12 头 + 原长） | **A 类·自动**（`regression.sh`；CI `runtime-smoke`） | `unzip` + `xxd` |
| **G25** | fd 冲突告警 | 加密条目被 `openRawResourceFd` 常量读取时构建输出明确告警 | **A 类·自动**（`regression.sh`；CI `runtime-smoke`） | 见 §1.3 |
| **G26** | Central 元数据 | `publishToMavenLocal -PcentralPublish` 产出 sources/javadoc，POM 含 licenses/developers/scm（sources/javadoc 只在 centralPublish 时附加，避免与 Plugin Portal 重复） | **A 类·自动**（本地；真实上传见 M6） | `~/.m2/.../1.7.0/` |
| **G27** | AAB 控制流 | AAB 构建日志同样出现 L1/L2 计数 | **A 类·自动**（`regression.sh`；CI `runtime-smoke`） | `:app:bundleGoogleRelease` 日志 |
| **G28** | 控制流启动开销 | 开/关控制流的冷启动中位数退化 ≤5% | **S 类·半自动**（`am start -W` 采样，阈值人工判定） | 见 §1.3 命令块；复测见 §6.4 |
| **G29** | 反混淆成本（CFG） | 开控制流后 DEX 基本块数必须增加（sample 2026-12-18：2,177→3,896，+79.0%；jadx `if (` 230→837） | **A 类·自动**（`regression.sh`；CI `runtime-smoke`） | `scripts/bench-control-flow.sh` |
| **G30** | so 明文扫描 | APK/AAB 生成 `native-scan.txt`；命中 URL/key/token 时构建期 warn | **A 类·自动**（transform 内置） | 报告 + `regression.sh` |
| **G31** | 构建期完整性 | 生成 `integrity-report.txt`，含签名证书 SHA-256；可用 `expectedCertificateSha256` 钉死 | **A 类·自动**（transform 内置） | 报告 + `regression.sh` |
| **G32** | ASM CFF（opt-in 稳定；1.7 P0-3 预算） | 1.6 起默认 `skipLoops=false`、`maxInstructions=1000`、`maxBlocks=100`、`includeClasses` 可留空；sample 当前默认：候选 10、实平坦化 8、跳过循环 0（旧默认 `skipLoops=true` 时候选 6、实平坦化 5、跳过循环 1，CffProbe.sum）；日志区分不支持/指令超限/块超限/分析失败/其他；DEX 基本块 3,453→3,480（+27）；keep-only 基线逐类比较：3 个类 top2 同时增加（代表 9/3→26/14），不再依赖 mapping 类名选类；连续两次构建 DEX SHA-256 一致；Pixel 4 微基准：compute+clamp 2M 调用 12ms→23ms（约 1.9×），sum 200k 调用 3ms→14ms（约 4.7×）；AGP 矩阵 4/4 通过；真机 `cff=`/`cffsum=` 正确、无 `VerifyError`；1.7 P0-3：预算按 `priorityClasses`/`priorityPackages` → 含循环非生成类 → 顶层 → 嵌套 → 生成类排序（自动排除 junk/fog/fogassets），日志给出候选/因上限未尝试/跳过原因，局部类型冲突 128 个跳过并加 BasicVerifier 回退；真实 full-feature 500 方法/93 含循环无 R8 栈映射错误；CFF-off→on 冷启动中位 957→958ms、AAB +7KB、DEX +0.05%；class 层 CFF 支持 switch 与 try/catch；try/catch 于 2026-12-22 真机验证通过（sample 平坦化 8 个方法，`cffguarddiv=5:-1`，全类 ART verify Success） | **S 类·半自动**（sample 夹具 + 真机） | 见 [ROADMAP](ROADMAP.zh-CN.md)（1.7.0 计划与交付状态）、§1.3；复测见 §6.4 |
| **G33** | JVM/JAR 通道（三项能力全覆盖） | `java-library` 应用统一 id `io.github.amsonix.molt` 自动分流到 `moltObfuscateJar`。CFF 平坦化 ≥1 个方法；字符串加密、`molt/jvm/StringFog.class` 打进 jar、jar 内无明文；类名改名 `SecretFixture`→`Xf3`（旧类名消失、新类名存在、引用同步改写）；`java -cp <jar> com.example.molt.jvm.Main` 仍输出原文明文；发布 POM 零 Android 依赖（无 bundletool/AGP）；连接真机时 Android 宿主（jvm-consumer，不应用 molt）引用混淆 jar 并打出解密后的明文 | **A 类·自动**（`regression.sh` 3c + 真机段 7/7，18 条断言，含进阶 CFF 参数） | `sample/jvm`、`sample/jvm-consumer` |
| **G34** | 运行时按名查找保留（1.6/1.7 P0-2） | 构建日志出现 `运行时按名查找的资源 N 个（扫描 M 个 dex），已保留原名 K 条`；`getIdentifier` 常量名保留（真机 R13）；AAB 扫 `base/dex` + `base/resources.pb`；仅当包名在资源表中时才保留全限定 `package:type/name`；未反查名字按平台/三方/应用自有分类记入日志且不盲目保留；`RuntimeLookupResourceScannerTest` 覆盖 name/type/package/caller、全限定解析与分类；sample `lookupfull=ok` | **A 类·自动** | sample 构建日志 + `runtime-acceptance.sh --app` |
| **G35** | 发布产物敏感扫描（1.6） | `./gradlew :plugin:verifyPublishArtifacts` 通过；`-PmoltSensitivePatterns=<jar 中存在的词>` 时 FAILED（退出码语义 0/1/2） | **A 类·自动** | `plugin/build.gradle.kts` / `scripts/scan_publish_artifacts.py` |
| **G36** | 字符串密文算法（1.6） | ChaCha20 流 + 流式扩散；`StringFogStrengthTest` 断言错误 key 解不出、改任一密文字节即解不回；真机 `fogbench=` 有值（约 3.1µs） | **A 类·自动**（单测）+ 设备 | `:plugin:test`；`runtime-acceptance.sh --app` |
| **G37** | `static final String` ConstantValue 通道（1.6） | 字段初值换密文 + `<clinit>` 还原；`StaticConstantRuntimeTest`；真机 `const=ok:constant-field-value-24680`；AAB `base/dex` 无明文（`verify-aab.sh`） | **A 类·自动**（单测）+ 设备 | `:plugin:test`；`runtime-acceptance.sh --app` |
| **G38** | 字符串自检门禁 `leakGate`（1.6/1.7 P0-1） | `fail\|warn\|off`；报告 `string-gate-report.txt`（AAB 为 `-aab.txt`、AAR 为 `string-gate-report-aar.txt`、JAR 为 `string-gate-report-jar.txt`）含 `status=PASS/PASS_WITH_WARNINGS/FAIL` 与 `evidence`；证据未变跳过重扫；APK/AAB 的 `fail` 对源残留与原有通道级发现失败，工程包内/R8 内联（`projectPackageLeaked`）与包外（`externalLeaked`）同值副本只作诊断；报告拆出 `inScopeLeaked`/`projectPackageLeaked`/`externalLeaked` 与 `sourceResidualChecked`；单测含 gate、源残留归属与清单 parser；sample 回归覆盖注解源残留/空清单/三态，AAB 报告由 `verify-aab.sh` 断言；AAR/JAR 保留 class-file 报告、evidence 复用与通道级失败语义；旧 `molt.failOnConstantValueLeak=true` 等价 fail | **A 类·自动** | sample 构建报告 + `:plugin:test` |
| **G39** | 密钥模型（1.6 P0+P1；per-site 可选） | `stringEncrypt.key` 未设时随机 128-bit 并告警；显式 key 可复现；Fog 源码无 A/B/C/KEY；每类 key = KDF(主密钥, 类名)，主密钥不入 dex；`perSitePatterns` 给站点独立 key（sample `PerSiteFixture` + 真机 `perseite=ok`；AAR/JAR 也有夹具）；`-PnoSampleKey` 回归验证未设置告警 | **S 类·半自动**（日志/源码检查 + 单测） | sample 构建日志 + `StringFogStrengthTest` |
| **G40** | 输出 DEX 结构重解析校验（1.6） | 构建日志 `DEX 结构校验通过（N 个方法）`；寄存器越界/分支目标/payload/try/handler 结构错误抛异常；`DexStructureVerifierTest` 4 例；AGP 矩阵每档 `smoke_1_6StringEncryptionAgainstConfiguredAgp` 断言该日志 | **A 类·自动** | sample 构建日志 + `:plugin:test` + AGP 矩阵 |
| **G41** | 栈还原任务（1.6） | app：`retrace<Variant>DexStackTrace` 用 `sample/retrace-probe.txt` 断言 `ShapeFixture` 内联帧；AAR package：`retrace<Variant>AarStackTrace` 用 `sample/library-retrace-probe.txt` 断言被改名方法 `a` 还原为 `readStyleable` | **A 类·自动** | `regression.sh` |
| **G42** | `dexPerturb` 兼容开关（1.6；1.7.0 移除实现） | 1.6 开启时构建日志有 legacy 告警并保留 nop 注入一个版本；1.7.0 移除实现，deprecated `enabled`/`intensity` 仅为兼容，开启时告警且产物不变 | **A 类·自动** | sample 构建日志 |
| **G43** | 门禁真实泄漏/通道失效（1.6/1.7 P0-1） | `-PleakProbe` 在选择集类上放一个运行时注解值（不可加密）且与已加密 per-site 明文字面量同值：`gate=fail` 构建失败并写 `status=FAIL`、`inScopeLeaked>0`、`sourceResidualChecked=true`；`warn` 构建成功写 `PASS_WITH_WARNINGS`；`-PleakGateEmpty` 的 `fail` 失败、`warn` 成功；`off` 跳过。干净构建 `status=PASS`、`inScopeLeaked=0`、`constantValueStillInStaticValues=0` | **A 类·自动** | `regression.sh`（见 §1.3.1） |
| **G44** | R6 R8/AGP 9 交互（1.7 P0-4） | `R6InteractionTest` @ AGP 9.1.1：带 `mappingFile`（`-applymapping`）的 AAR 包把私有方法钉成哨兵；消费该 AAR 的 app 构建成功，app R8 mapping 把 `allowobfuscation` 探针类放进默认包（默认 repackageclasses 生效）。`shrinkResources` + `android.r8.optimizedResourceShrinking` + bundle 资源混淆下 APK 构建成功，mapping 中被引用字符串改名、未引用字符串被收缩。任务 `moltObfuscateAgpCompatR6Test`；CI feature-probe `r6-probe` job 是 `release-gate` 依赖；本地 AGP 矩阵自 9.1 起加 R6 列 | **A 类·自动** | `R6InteractionTest`；`tools/agp-compat.sh`；见 [ROADMAP](ROADMAP.zh-CN.md)（1.7.0 计划与交付状态） |
| **G45** | 全功能集成夹具（1.7 P1-1） | `full-feature` preset + F22/F23：所有主要 opt-in 开关一次构建；断言 CFF、DEX flatten、per-site、raw 单参/两参改写与 `MOLTRAW` 加密、attr 改名、图片报告、Junk Manifest `<activity>`、keep verification、Baseline sync、Crashlytics mapping hook。nightly 行 `required=1`；仅 tag 的 `full-feature-probe` job 进入 `release-gate`；单项 preset 保留。探针是 build/structure 级，不等于真机启动 | **A 类·自动**（结构） | `moltObfuscateFeatureProbeTest -PmoltFeature=F22-full-feature-apk` / `F23-full-feature-aab`；CI nightly + tag；见 [ROADMAP](ROADMAP.zh-CN.md)（1.7.0 计划与交付状态） |
| **G46** | DEX 层 flatten（1.7 主轴） | opt-in `dexControlFlow { enabled; flatten }`；F22/F23 要求尝试数**和**成功数 > 0；sample 用 `-PflattenDsl` 构建并输出 `flatprobe=ok` / `flatsem=ok`，真机用 `scripts/flatten-stress.sh` 做 off/on 差分；真实工程 D18 full-feature：282,703 次尝试 / 91,579 个成功（共享 45,672 + 分区 45,907），全类 ART verify 与冷启动通过；构建日志有跳过原因和类型冲突计数。1.8.0 复跑：282,678 尝试 / 92,343 成功（分区 25,857），invalid-register 5,774→约 830；Pixel 4 全类 ART verify 与冷启动（790 ms，基线 824 ms）通过。ART 精确常量模型仍不完整，保守准入仍是边界 | **S 类·半自动**（feature probe + stress；真机 ART/启动记录） | F22/F23；`./gradlew -p sample :app:assembleGoogleRelease -PflattenDsl`；`scripts/flatten-stress.sh`；见 [DEX-FLATTEN](design/DEX-FLATTEN.zh-CN.md) 与 [1.7.0 发布说明](releases/1.7.0.zh-CN.md) |
| **G47** | 多 region dispatcher（1.8.0） | 目标数 ≥4 的 dispatch group 拆成两个 region（可证伪指标：单 region 最大目标数 ≤ `ceil(N/2)`）；read-conflict 时按“每目标一个 region”重试（≤8 目标）。单测覆盖；真实工程：成功 92,262→92,343、分区回退 42,278→25,857、APK +49 KB，真机启动无 VerifyError | **A 类·自动**（单测）+ 真机 | `DexControlFlowFlattenerTest`；真实工程构建日志 |
| **G48** | XOR share state（1.8.0） | switch dispatcher 的块号由两个寄存器 `state ^ share` 表示，默认自环回到 switch 而不是 xor。sample：成功数不变、DEX +776 B、APK 不变、体积预算通过；Pixel 4 `flatprobe=ok`/`flatsem=ok`/stress `run=ok`、全类 ART verify Success | **A 类·自动** + 真机 | `DexControlFlowTest`；sample 构建 + `runtime-acceptance.sh` |
| **G49** | FLT 默认启用（1.8.0） | `predicateTier` 默认 `flt`；临时寄存器取方法内从未被引用的寄存器，含 try/catch 的方法不扩容。A/B（同源、固定字符串 key）：APK 94,474,801→94,589,489 B（+0.12%）、冷启动中位 779→786 ms（+0.9%，门槛 5%）、真机 0 FATAL/0 VerifyError | **S 类·半自动**（`am start -W` 采样） | `scripts/startup_gate.py`；`DexControlFlowTest` |
| **G50** | concat helper 不得悬空（1.8.0） | helper 名带类名盐，keep 规则保留 `$$molt_concat_*`；成品 APK 静态扫描：2,626 个定义、2,576 个调用点、0 悬空引用（修复前 `q3b.$$molt_concat_0` 有 3 处悬空，会员积分页必崩） | **A 类·自动** | `scripts/concat_ref_check.py`（含 `--self-test`，已接入 `regression.sh`） |
| **G51** | L2 替换完整性（1.8.0） | `everyTwoAddressArithmeticFormIsConverted`：每一种有 23x 等价形式的 `/2addr` 算术指令都必须被转换（32 种），少一条就是可指纹识别的原样指令；目标兼源时的死寄存器拆分另有 `splitsReusedDestinationWithDeadScratch` 等用例 | **A 类·自动**（单测） | `DexControlFlowTest` |

**运行入口（本地一条命令）**：

```bash
./scripts/regression.sh --consumer --aab    # G1–G19（约 8 分钟，含网络解析）
./scripts/mutation-check.sh                 # G20（约 6 分钟）
./scripts/upgrade-continuity.sh             # G21（约 1 分钟）
```


### 1.2 运行期（需要设备/模拟器）

| 编号 | 验收点 | 判定标准 | 方式 | 执行入口 |
|---|---|---|---|---|
| **R1** | app 通道启动 | 装包后能起，crash buffer 无 `FATAL`，进程存活 | **自动**（需设备） | F19 探针 / CI `runtime-smoke` |
| **R2** | 字符串加密运行时 | 日志出现解密后的 marker（说明解密链路通） | **自动**（需设备） | F19 |
| **R3** | 加密 asset 运行时 | 读到明文 `molt-asset-plain:asset-probe-ok` | **自动**（需设备） | F19 |
| **R4** | 反射入口 | `reflect=ok:reflective-entry-ok` | **自动**（需设备） | F19（夹具）/ `runtime-acceptance.sh --app`（sample） |
| **R5** | ServiceLoader 入口 | `spi=ok:service-loader-ok` | **自动**（需设备） | 同上 |
| **R6** | 非 launcher 组件 | 改名后的第二个 Activity 能被 `am start` 实例化 | **自动**（需设备） | F19 |
| **R7** | AAR keep 资源 | 宿主运行中 `getIdentifier("lib_name")` 非 0 | **自动**（需设备） | `runtime-acceptance.sh` |
| **R8** | AAR 改名组件 | 宿主能 `startActivity` 到 AAR 里改名后的组件（`sdk-start=ok`） | **自动**（需设备） | `runtime-acceptance.sh` |
| **R9** | provider 初始化 | AAR 的 `ContentProvider`（解密入口）随进程启动初始化，无 `ClassNotFoundException` | **自动**（需设备） | `runtime-acceptance.sh`（崩溃即失败） |
| **R10** | 宿主 release 运行时 | 装宿主 **release**（开 R8）包，R7–R9 与 debug 一致 | **自动**（需设备） | `regression.sh --runtime`（含 debug + release 两段） |
| **R16** | 全类 ART verify + 运行期验证日志 | `cmd package compile -m verify -f <pkg>` 返回 `Success`，**且** logcat 无 `Rejecting class` / `VerifyError` / `failed to verify`（该命令会容忍 soft failure） | **自动**（需设备） | `runtime-acceptance.sh`（每次真机验收与 CI `runtime-smoke` 都会跑） |
| **R11** | 控制流真机 | 装包启动无 `VerifyError`/FATAL，R4/R5 仍 ok | **A 类·自动**（需设备；CI `runtime-smoke` 模拟器） | `runtime-acceptance.sh --app` + `adb logcat` |
| **R12** | res/raw 运行时 | 日志 `raw=ok:molt-raw-plain:raw-probe-ok` 与 `rawtyped=ok:...:molt-raw-plain:raw-probe-ok`；TypedValue 由 framework 填充 | **A 类·自动**（需设备；CI `runtime-smoke` 模拟器） | 同 R11 |
| **R13** | 运行时按名查找（1.6 真机） | 日志 `lookup=ok` | **A 类·自动**（设备） | `runtime-acceptance.sh --app` |
| **R14** | ConstantValue 真机解密（1.6） | 日志 `const=ok:constant-field-value-24680` | **A 类·自动**（设备） | 同上 |
| **R15** | 解密成本基准（1.6，信息项） | 日志 `fogbench=<n>ns`（sample 约 3.1µs；只记录、不设阈值） | **A 类·自动**（设备，信息项） | 同上 |
| **R16** | per-site key 真机（1.6） | 日志 `perseite=ok`（同一明文的三处站点各自解密一致） | **A 类·自动**（设备） | `runtime-acceptance.sh --app` |
| **R17** | AAB 还原 APK 运行时（1.6） | `verify-aab.sh` 在有设备时安装 bundletool 还原的 universal APK，`lookup=ok`/`const=ok`/`perseite=ok`/`fogbench=` 通过；无设备跳过 | **A 类·自动**（设备） | `verify-aab.sh` |

**真机执行记录**：2026-11-29，两台设备 R1–R10 全部通过——Pixel 4（Android 13 / API 33，原生）与 OnePlus（Android 16 / API 36，非原生 ROM）。首次执行发现并修复了整包 AAR 的 `VerifyError`（详见 §6）。

**1.6 复验（Pixel 4，`runtime-acceptance.sh --app`）**：`lookup=ok`、`const=ok:constant-field-value-24680`、
`flatsem=ok`、`flatprobe=ok`、`raw=ok`，`fogbench≈3.1µs`（R13–R15；见 G34/G37）。

**运行入口**：

```bash
./scripts/regression.sh --consumer --runtime   # R1–R10（debug 段 + release 段）
./scripts/runtime-acceptance.sh --release      # 只跑 R10（需先 --consumer 构建 release 宿主）
```

> 无设备时这些步骤**跳过**（退出码 3），回归会显示「（…跳过）」，**不算通过**。

### 1.3 1.4.0 专项验收（G22–G29 / R11–R12）

```bash
# 0. sample 通过 mavenLocal 解析 1.4.0，先发当前插件
./gradlew :plugin:publishToMavenLocal

# 1. 控制流 A/B（G22/G27）：关两次必须同哈希，打开必须变
cd sample
./gradlew :app:moltObfuscateTransformApkGoogleRelease -PnoControlFlow \
    --rerun-tasks --no-build-cache
unzip -p app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk \
    classes.dex | shasum -a 256          # A
./gradlew :app:moltObfuscateTransformApkGoogleRelease -PnoControlFlow \
    --rerun-tasks --no-build-cache
# 再取一次，仍应等于 A
./gradlew :app:moltObfuscateTransformApkGoogleRelease \
    --rerun-tasks --no-build-cache --info | grep 控制流混淆
# 打开后哈希必须 ≠ A；sample 期望 L1=896 / L2=298
./gradlew :app:bundleGoogleRelease --rerun-tasks --no-build-cache --info | grep 控制流混淆

# 2. attr / style / styleable（G23）
AAPT2=$(ls "$ANDROID_HOME"/build-tools/*/aapt2 | tail -1)
"$AAPT2" dump resources app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk \
    | grep -E "attr/|style/"
# 期望：attr/fullscreenBackgroundColor、attr/moltProbeColor 保留原名；style 是短名
grep -c "R.attr" ../build/molt/googleRelease/bundle-resource/resources-mapping.txt   # 期望 0
grep "R.styleable.MoltProbe" ../build/molt/googleRelease/bundle-resource/resources-mapping.txt
# 期望：MoltProbeView -> R.styleable.b（已改短）
# 反向：-PobfuscateAttrNames 打开后，以上 attr 应变成短名

# 3. res/raw 密文（G24）
unzip -l app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk | grep " res/"
# 命中条目的尺寸 = 原文 + 12；再取前 8 字节
unzip -p ...app-google-release.apk <命中的最终路径> | head -c 8 | xxd   # 期望 MOLTRAW.
unzip -p app/build/outputs/bundle/googleRelease/app-google-release.aab base/res/c/molt_raw_probe.txt \
    | head -c 8 | xxd

# 4. fd 冲突告警（G25）：-PfdProbe 生成探针类，CI 与本地同一条命令
./gradlew :app:moltObfuscateTransformApkGoogleRelease -PfdProbe \
    --rerun-tasks --no-build-cache
# 期望：res/raw 有 ... openRawResourceFd ... molt_raw_probe.txt(0x7f070004)
# 验完再跑一次默认构建恢复产物：
./gradlew :app:moltObfuscateTransformApkGoogleRelease --rerun-tasks --no-build-cache

# 5. 真机（R11/R12）
adb install -r -t app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk
scripts/runtime-acceptance.sh --app --keep        # 期望 raw=ok / reflect=ok / spi=ok
adb logcat -d | grep -i VerifyError               # 期望为空

# 6. AAB 往返（G10/G24）
scripts/verify-aab.sh                             # 期望“还原出的 APK 里 res/raw 密文条目：1 个”

# 7. Central 产物（G26）
./gradlew :plugin:publishToMavenLocal -PcentralPublish
ls ~/.m2/repository/io/github/amsonix/molt/plugin/1.7.0/   # 应有 -sources.jar / -javadoc.jar
grep -A3 "<licenses>" ~/.m2/repository/io/github/amsonix/molt/plugin/1.7.0/plugin-1.7.0.pom

# 8. 启动开销（G28，半自动）
# 分别装“开控制流 / 关控制流”两个包，各跑 7 次冷启动取中位数，差异 ≤5%
ACT=$(adb shell cmd package resolve-activity --brief com.example.shell.sample | tail -1 | tr -d '\r')
for i in 1 2 3 4 5 6 7; do
  adb shell am force-stop com.example.shell.sample
  adb shell am start -W -n "$ACT" 2>/dev/null | awk '/TotalTime:/{print $2}'
  sleep 0.5
done

# 9. 反混淆成本（G29）
scripts/bench-control-flow.sh --jadx
# 期望：blocks 增加；jadx 行数/if 对照（sample 2026-12-18：2,177→3,896，if 230→837）

# 11. ASM CFF（G32，opt-in 默认关）
cd sample
./gradlew :app:moltObfuscateTransformApkGoogleRelease -Pcff --rerun-tasks --no-build-cache
# 期望：molt: CFF 平坦化方法数=1；dexdump 里 compute 是 if-eq 状态机
adb install -r -t app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk
adb logcat -d -s molt-acceptance | grep "cff="     # 期望 cff=10（或正数）
adb logcat -d | grep -i VerifyError                # 期望空

# 10. so 扫描 + 完整性（G30/G31）
cat app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/native-scan.txt
cat app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/integrity-report.txt
# 期望：native-scan 有 libs/findings；integrity 有 verified=true 与 certificateSha256
```

### 1.3.1 1.6.0 专项验收（G34–G42 / R13–R15）

```bash
# 0. 单测（G36–G40 的自动断言；当前 570 条）
./gradlew :plugin:test

# 1. 发布产物敏感扫描（G35）：正常通过；注入一个 jar 里存在的词应 FAILED
./gradlew :plugin:verifyPublishArtifacts
./gradlew :plugin:verifyPublishArtifacts -PmoltSensitivePatterns=StringEncryptor   # 期望 FAILED

# 2. sample 构建（G34/G38/G40/G42 的日志与报告）
cd sample
./gradlew :app:assembleRelease --rerun-tasks
# 期望日志：运行时按名查找的资源 …；DEX 结构校验通过（N 个方法）；
#           dexPerturb 兼容弃用开关（sample 开着它；1.7.0 起 no-op）
# G38 报告：app/build/intermediates/molt-strenc/<variant>/string-gate-report.txt
# G39：stringEncrypt.key 未设置时出现随机 key 告警；显式设置后消失

# 3. AAB 自检（G38）
./gradlew :app:bundleGoogleRelease --rerun-tasks
# 报告：…/string-gate-report-aab.txt

# 4. retrace（G41；app + AAR）
# AAR：./gradlew -p sample :library:retraceReleaseAarStackTrace -Pmolt.aarStacktrace=sample/library-retrace-probe.txt
#     输出 sample/library/build/molt/retrace-aar/release/retraced.txt
mkdir -p app/build/molt/retrace/googleRelease
printf 'java.lang.RuntimeException: boom\n\tat com.example.shell.sample.MainActivity.onCreate(MainActivity.java:23)\n' \
  > app/build/molt/retrace/googleRelease/stacktrace.txt
./gradlew :app:retraceGoogleReleaseDexStackTrace
cat app/build/molt/retrace/googleRelease/retraced.txt
# 期望：还原出 ShapeFixture.lambda$lambdaAdder$0 / probe / MainActivity.onCreate（含内联帧）

# 5. 真机（G34/G37/R13–R16）
../scripts/runtime-acceptance.sh --app --keep
# 断言：lookup=ok / const=ok / fogbench= / perseite=ok / flatsem=ok / flatprobe=ok / raw=ok

# 6. 通道补充断言（大多已进 regression；可单独跑）
./scripts/regression.sh --fast        # key 未设置告警 / leakGate warn|off / retrace / AAR 反射
./scripts/verify-aab.sh               # AAB 报告 + ConstantValue/per-site 明文消失；有设备时还原 APK 跑运行时
./scripts/regression.sh --agp-matrix  # 4 档 AGP；每档含 1.6 字符串门禁 smoke
# 18 行 AGP 矩阵（6 probes；AGP 9.1+ 另有 R6 列）：AGP_COMPAT_MATRIX=... ./tools/agp-compat.sh

# 6.1 leakGate 真实场景（regression 自动跑）
./gradlew -p sample :app:moltObfuscateTransformApkGoogleRelease -PleakProbe --rerun-tasks
# 期望：构建失败，报告 gate=fail / status=FAIL / inScopeLeaked>0
./gradlew -p sample :app:moltObfuscateTransformApkGoogleRelease -PleakGateEmpty --rerun-tasks
# 期望：构建失败，日志含“自检清单为空”，报告 status=FAIL
./gradlew -p sample :app:moltObfuscateTransformApkGoogleRelease -PleakGateEmpty \
    -Pmolt.failOnConstantValueLeak=false -PmoltLeakGate=warn --rerun-tasks
# 期望：构建成功，报告 gate=warn / status=PASS_WITH_WARNINGS
./gradlew -p sample :app:moltObfuscateTransformApkGoogleRelease -PleakProbe \
    -Pmolt.failOnConstantValueLeak=false -PmoltLeakGate=off --rerun-tasks
# 期望：日志出现 gate=off——跳过

# 7. Feature probe 的 1.6 断言（F16/F17 构建期；F19 需设备）
RUN_SHELL_TRANSFORM_E2E=1 MOLT_FEATURE_PROBE=F16-string-fog-assets \
  ./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F16-string-fog-assets
RUN_SHELL_TRANSFORM_E2E=1 MOLT_FEATURE_PROBE=F19-runtime-smoke \
  ./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F19-runtime-smoke
```
F16/F17 现在断言 `feature-probe-constant-24680` 与 `feature-per-site-probe-value` 不在 APK/AAB 的 dex；
F19 真机断言 `const=ok`、`perseite=ok`；除 `assets-encrypt`/`dex-perturb` 外的所有 F 行都会断言
`string-gate-report*.txt` 存在且不是 FAIL（`FeatureProbeAssertions.assertStringGateReport`）。`verify-aab.sh` 在有设备时把 AAB 还原的 universal APK
安装并跑 1.6 运行时探针（R17），无设备时明确跳过。

G39 的检查是**半自动**：看 sample 构建日志与生成的 `Fog.java`（应无 A/B/C/KEY），并配合
`StringFogStrengthTest` 的 `generatedSourceDoesNotContainAnyKey` / `perClassKeysAreCompartmentalized`。
sample 显式固定了 `stringEncrypt.key`（G9/G22 的可复现依赖它；未设置时的随机 key 告警不在
正常 sample 构建里，按 S 类人工检查）。per-site 的**运行时**覆盖来自 sample 的 `PerSiteFixture`
（两处相同明文 + `perseite=` 探针，R16）；“密文确实不同”仍由单测断言
（`perSiteKeysAreDistinctAndDeterministic` / `perSitePatternGivesEachOccurrenceItsOwnKey`）。
通道补充：AAR 由 `LibraryEncryptProbe` + 反射断言（per-site/ConstantValue/LDC），JAR 由
`JarStringEncryptTest` + sample/jvm 夹具，AAB 由 `verify-aab.sh` 的明文消失与报告断言覆盖。

### 1.3.2 1.7.0 专项验收（G43–G46 / R6）

```bash
# 0) 当前单测（G1）
./gradlew :plugin:test :resource-keep:test

# 1) feature gate 与两条全功能探针（G45/G46）
FEATURE_PROBE_TIER=gate ./tools/feature-probe.sh
./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F22-full-feature-apk \
  -PtestAgp=8.13.2 -PtestGradle=8.13 --no-daemon
./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F23-full-feature-aab \
  -PtestAgp=8.13.2 -PtestGradle=8.13 --no-daemon

# 2) R6（G44）
./gradlew :plugin:moltObfuscateAgpCompatR6Test -PtestAgp=9.1.1 -PtestGradle=9.3.1 --no-daemon
./gradlew :plugin:moltObfuscateAgpCompatR6Test -PtestAgp=9.3.1 -PtestGradle=9.5.0 --no-daemon

# 3) DEX flatten off/on 与压力夹具（G46；stress 需要设备）
./gradlew -p sample :app:assembleGoogleRelease
cp sample/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk /tmp/flatten-off.apk
./gradlew -p sample :app:assembleGoogleRelease -PflattenDsl
cp sample/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk /tmp/flatten-on.apk
./scripts/flatten-stress.sh /tmp/flatten-off.apk /tmp/flatten-on.apk

# 4) 真机运行时与 AAB 报告
./scripts/runtime-acceptance.sh --app --keep
./scripts/verify-aab.sh   # 需要先由 regression.sh --consumer --aab 构建出的 AAB

# 5) 全量 AGP 矩阵（发版窗口；包含 AGP 9.1+ R6）
./tools/agp-compat.sh
```

期望：单测 570 / 0；F22/F23 通过且报告 DEX flatten 尝试数与成功数 > 0；R6 在 AGP 9 两行通过；
24 个 StressProbe 结果 off/on 一致；运行时日志有 `flatprobe=ok` / `flatsem=ok`；18 行矩阵
及其 R6 列通过。严格门禁的 fail/warn/off 场景仍是 §1.3.1 的 G43。真实工程 D18 数字与
Compose/JNI-heavy 形态核查（KMP 未覆盖）是 [releases/1.7.0.zh-CN.md](releases/1.7.0.zh-CN.md)
和 [ROADMAP.zh-CN.md](ROADMAP.zh-CN.md) 中的 B 类证据。1.7.0 tag 触发的 CI 已通过 release-gate 与
Publish Maven Central & Gradle Plugin Portal；1.6.0/1.7.0 的 Central 与 Plugin Portal 产物均可访问。

### 1.4 跨版本与发布流程

| 编号 | 验收点 | 判定标准 | 方式 | 执行入口 |
|---|---|---|---|---|
| **V1** | AGP 兼容矩阵 | CI 四档（8.0.2 / 8.5.1 / 8.13.2 / 9.3.1）各跑：整包合并 + library/app 装配 + arsc 改名边界 + **single 模式跨模块拦截** + CFF + 1.6 字符串门禁 smoke（固定 key/per-site/报告/DEX 校验）；`tools/agp-compat.sh` 18 行矩阵也已加第 6 个 probe（2026-12-16 本地复验 18 行 × 6 probes 全通过（108/108）） | **自动**（本地/定时/发版 tag） | `regression.sh --agp-matrix` / `tools/agp-compat.sh` |
| **V2** | 发版闸门 | `release-gate` 绿（unit + feature-probe-gate + r6-probe + full-feature-probe + runtime-smoke + mutation-check + extra-checks + agp-matrix）；runtime-smoke 自 12-15 起也在 push/PR 跑（api 36 单档） | **自动**（CI） | 打版本 tag（如 `1.7.0`） |
| **V3** | 打包版本号 | `moltVersion` / sample 插件版本 / CHANGELOG 三处一致 | **S 类·半自动**（三处 grep，脚本未做） | `grep moltVersion gradle.properties` |

### 1.5 外部工程与真机专项（B 类）

> 2026-12-22 本地复验（设备 A = Pixel 4 / API 33，设备 B = OnePlus / API 36）：M1 PASS（`verify 681 ms → speed-profile 593.5 ms`，−12.85%）、M2 上传任务成功（需绕过当时未运行的系统代理 `127.0.0.1:7897`）、M3 PASS（APK 94.5 MB + AAB 97.9 MB）、M4/M5 PASS（两台设备冷启动均无 FATAL/VerifyError）、M7 PASS、M8 PASS（两台设备 `flatprobe/flatsem/raw=ok`）。M6 由 tag 触发的 CI 发布，不在本地复验范围。
> 最近一次复验（本地）：**2026-12-18**（M1–M8 全部通过；M6 由 tag 触发的 CI 发布）。本轮把 Molt 1.7.0 接入一份外部真实 Android 工程，用 `scripts/m-acceptance.sh` 在本地自动复跑；项目根、变体、APK/AAB、设备序列号都由调用方通过环境变量传入，仓库不记录项目名、包名、设备标识或凭据。该入口依赖外部工程和真机，默认 CI 不覆盖。

| 编号 | 验收点 | 最近复验（2026-12-18） | 复跑入口 |
|---|---|---|---|
| **M1** | Baseline Profile **实际收益** | **通过**：设备 A，同构建 10 次/态 `verify 759.5 → speed-profile 736.0 ms（−3.09%）`，`speed 688.0 ms`；同日重复读数有波动，见 §6.2。 | `scripts/m-acceptance.sh m1` |
| **M2** | Crashlytics **上传成功** | **上传链路通过**：`uploadCrashlyticsMappingFile*` 在合并 mapping 后执行，`molt-mapping.txt` 约 259 MB；控制台回读沿用 §6.3 的 2026-12-16 记录，本轮未重开控制台。 | `scripts/m-acceptance.sh m2`（读 M3 构建日志） |
| **M3** | **真实工程**跑通 | **通过**：外部多模块工程以全功能配置构建 `googleRelease` APK + AAB；CFF 500、per-site 9、字符串源残留 0、`getIdentifier` 57/36/21、图片 1488/1488、keep 73；两台设备安装/启动无 FATAL。 | `scripts/m-acceptance.sh m3` |
| **M4** | 真机 ROM 差异 | **通过**：设备 B，Android 16 / API 36（非原生 ROM），外部工程 APK 安装、冷启动成功；app、AAR debug、AAR release、JAR 运行时通道通过。 | `scripts/m-acceptance.sh m4,m8` |
| **M5** | 首次真实执行 | **通过**：设备 A，Android 13 / API 33；外部工程 APK 安装、冷启动成功；首页→分类页真机交互无 FATAL；app runtime 通过。 | `scripts/m-acceptance.sh m5,m8` |
| **M6** | Maven Central 上传 + release | **2026-12-18 通过（CI）**：tag `1.7.0` 触发 `Publish Maven Central & Gradle Plugin Portal` 成功；Central staging、Portal deployment、Plugin Portal 步骤均 success；Maven Central 的 `plugin:1.7.0` 与 Plugin Portal marker 可访问。本地无密钥是预期，不作为失败。 | CI：`publish-central`（tag 触发） |
| **M7** | jadx CFG 反混淆成本（P1 判据 4） | **通过**：DEX 基本块 2,177→3,896（+79.0%），指令 9,678→11,995，jadx 行 6,284→7,893，jadx `if (` 230→837。 | `scripts/m-acceptance.sh m7` |
| **M8** | 真机控制流验证（第二运行环境） | **通过**：设备 A/B 的 app 通道均通过：`flatprobe=ok`、`flatsem=ok`、`raw=ok`、无 FATAL/`VerifyError`。 | `scripts/m-acceptance.sh m8` |

**1.4.0 分布**：A 类 = G1–G31（其中 R1–R12 需设备）；S 类 = G28、V3、G32；B 类 = M1–M8（2026-12-18 全部通过；M6 由 CI 发布）。G22–G25/G27/G29–G32 已进 `regression.sh`（CI `runtime-smoke` / `extra-checks`），R11/R12 已进 `runtime-smoke`。

**1.6.0 追加**：A 类 = G34–G38、G40–G43；S 类 = G39；R13–R17 需设备（`runtime-acceptance.sh --app` / `verify-aab.sh`）。

**1.7.0 追加**：A 类 = G44–G45；S 类 = G46；G43 仍是 1.6/1.7 严格门禁失败场景行。R6 也纳入 `release-gate`（`r6-probe`）。

---

## 2. 自动检查 ↔ 命令 ↔ CI 索引

| 自动检查 | 本地命令 | CI job |
|---|---|---|
| G1 单元测试 | `./gradlew :plugin:test :resource-keep:test` | `unit` |
| G2 AGP E2E 探针 | `regression.sh`（不加 `--fast`） | `feature-probe-gate` / `feature-probe-gate-agp802` |
| G3–G16 产物断言 | `./scripts/regression.sh` | `runtime-smoke`（其中一步） |
| G17–G19 宿主消费 | `./scripts/regression.sh --consumer` | `runtime-smoke` |
| G10 AAB 往返 | `./scripts/regression.sh --aab` | `extra-checks` |
| G20 变异检验 | `./scripts/mutation-check.sh` | `mutation-check` |
| G21 升级连续性 | `./scripts/upgrade-continuity.sh` | `extra-checks` |
| R1–R6 app 运行时 | F19 探针 | `runtime-smoke` |
| R7–R9 AAR 运行时 | `runtime-acceptance.sh` | `runtime-smoke` |
| V1 AGP 矩阵 | `regression.sh --agp-matrix` | `agp-matrix`（定时/手动 + `v*`/数字 tag，并纳入 `release-gate`） |
| V2 发版闸门 | — | `release-gate`（tag；含 r6-probe、full-feature-probe、extra-checks、agp-matrix） |
| G22–G24/G27 1.4 构建断言 | `./scripts/regression.sh`（`3b/6` 段） | `runtime-smoke` / `extra-checks` |
| G25 fd 冲突 | `./scripts/regression.sh`（`3b/6` 段，`-PfdProbe`） | `runtime-smoke` / `extra-checks` |
| G26 Central 元数据 | `:plugin:publishToMavenLocal -PcentralPublish` | `publish-central`（有 secrets 时；真实上传见 M6） |
| G28 启动性能 | `adb shell am start -W` × N | —（本地/人工判定） |
| G29 反混淆成本 | `./scripts/bench-control-flow.sh [--jadx]`；`regression.sh` 内为 dexdump 版 | `runtime-smoke` / `extra-checks` |
| G30 so 明文扫描 | APK/AAB transform 自动生成 `native-scan.txt` | `runtime-smoke` / `extra-checks` |
| G31 构建期完整性 | APK transform 自动生成 `integrity-report.txt` | `runtime-smoke` / `extra-checks` |
| G32 ASM CFF | `./gradlew ... -Pcff`；`regression.sh` 断言方法数与单方法基本块 | `runtime-smoke` / `extra-checks` |
| R11–R12 控制流/raw 真机 | `./scripts/runtime-acceptance.sh --app --keep` | `runtime-smoke`（API 30/36 模拟器） |
| G34/G37/G38/G40/G42 1.6 构建断言 | sample 构建日志/报告；`./gradlew :plugin:test`；AGP 矩阵；`verify-aab.sh`；AAR/JAR 回归 | `runtime-smoke` / `extra-checks` |
| G35 发布敏感扫描 | `./gradlew :plugin:verifyPublishArtifacts` | `publish` 前置 |
| G36/G39/G41 1.6 单测与任务 | `./gradlew :plugin:test`；`./gradlew :app:retrace<Variant>DexStackTrace` | `unit` / 本地 |
| R13–R15 1.6 真机 | `./scripts/runtime-acceptance.sh --app --keep` | `runtime-smoke`（push/PR api36；tag/nightly 30+36） |
| G43 真实字符串门禁失败 | `./scripts/regression.sh --fast`（`-PleakProbe` / `-PleakGateEmpty`） | `runtime-smoke` / `extra-checks` |
| G44 R6 | `./gradlew :plugin:moltObfuscateAgpCompatR6Test -PtestAgp=9.1.1 -PtestGradle=9.3.1 --no-daemon`；`./tools/agp-compat.sh` | `r6-probe` / `agp-matrix` |
| G45/G46 全功能 / DEX flatten | F22/F23；`./tools/feature-probe.sh`；`scripts/flatten-stress.sh` | `full-feature-probe`（tag）/ feature-probe nightly |
| M1–M8 外部工程 / 真机专项 | `scripts/m-acceptance.sh all`（调用方提供外部工程与设备） | —（本地；默认 CI 不覆盖） |

---

## 3. 发版前执行顺序（1.7.0，建议）

```bash
# 0) 单测
./gradlew :plugin:test :resource-keep:test

# 1) 构建期全量（约 10 分钟）
./scripts/regression.sh --consumer --aab
./scripts/upgrade-continuity.sh
./scripts/mutation-check.sh

# 2) feature gate 与全功能探针
FEATURE_PROBE_TIER=gate ./tools/feature-probe.sh
./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F22-full-feature-apk -PtestAgp=8.13.2 -PtestGradle=8.13 --no-daemon
./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F23-full-feature-aab -PtestAgp=8.13.2 -PtestGradle=8.13 --no-daemon

# 3) 跨 AGP（约 10 分钟，可选但发大版本建议跑）
./scripts/regression.sh --agp-matrix
./tools/agp-compat.sh
./gradlew :plugin:moltObfuscateAgpCompatR6Test -PtestAgp=9.1.1 -PtestGradle=9.3.1 --no-daemon

# 4) 运行期（有设备时；否则交给 CI）
./scripts/regression.sh --consumer --runtime
./scripts/runtime-acceptance.sh --release

# 5) 外部工程 M1–M8（§1.5；环境变量由调用方提供，不写真实项目名）
# 6) 打 tag，等 release-gate 绿
git tag 1.7.0
git push origin 1.7.0
```

---

## 4. 已知问题与未验收项（诚实记录）

| 项 | 状态 | 影响 |
|---|---|---|
| 整包 AAR 的 `VerifyError` | **已修复**（`1e1e70d`）：资产改写守卫漏掉依赖模块的 FogAssets 副本，且 `POP` 弹错操作数 | 本次真机首跑才发现；已加两条单测防回归 |
| F19 预设曾有配置期 bug | 已修（`assetsEncrypt` 闭包写法 → 点号写法），由新增的 build-only 行 `F20` 抓到 | 说明"CI 绿 ≠ 运行时可用" |
| AGP 矩阵不进 PR | 只在定时/手动/发版 tag 跑（冷缓存 20–30 分钟，进 PR 太慢） | 提交级跨版本覆盖缺失，但发版当次有覆盖 |

---

## 5. 判定口径速查

| 问题 | 口径 |
|---|---|
| 检查显示「（…跳过）」算不算过？ | **不算**，按未验收处理 |
| 单元测试全绿能不能发？ | 不能，G1 只是其中一项 |
| 模拟器上跑通能不能代表真机？ | 代表"没写死某个 API"，**不代表** ROM 兼容（M4 外部工程/真机专项） |
| sample 上通过能不能代表你的工程？ | 不能，sample 只能覆盖形态（M3 仍需外部工程复验） |
| 断言会不会红，怎么证明？ | G20 变异检验；它进 `release-gate` 才算持续保证 |

---

## 6. 真机验证记录

| 项 | 设备 A | 设备 B（M4：非原生 ROM） |
|---|---|---|
| 日期 | 2026-11-29 | 2026-11-29 |
| 设备 | Pixel 4 | OnePlus |
| 系统 | Android 13（API 33），Google 原生 | Android 16（API 36），非原生 ROM |
| 命令 | `./scripts/regression.sh --fast --runtime` | 同左 |
| 结果 | 23 项通过 · 0 失败 | 23 项通过 · 0 失败 |

| 阶段 | Pixel 4 / Android 13 | OnePlus / Android 16 |
|---|---|---|
| app 通道：反射入口（`Class.forName` + `invoke`） | ✅ | ✅ |
| app 通道：ServiceLoader 入口（`META-INF/services`） | ✅ | ✅ |
| AAR 通道 debug：keep 资源 / 改名组件 / provider 初始化 | ✅ | ✅ |
| AAR 通道 release：宿主开 R8 + consumer rules 下同样三段 | ✅ | ✅ |
| 回归汇总 | 23 项通过 · 0 失败 | 23 项通过 · 0 失败 |
| 单元测试 | 529 条 · 0 失败 · 16 跳过 | 同左（与设备无关） |

**首次执行发现的问题**（都已修复并带回归）：

1. 整包 AAR 启动即 `VerifyError`：`com...shell.fogassets.Fvnp1.open(String)` 的栈类型不匹配
   —— 资产改写守卫只认入口模块的 FogAssets 类，依赖模块的副本被自递归改写；
   且改写时 `POP` 弹掉的是参数而不是 receiver。修复见 `1e1e70d`。
2. 验收脚本自身三处假设错误：launcher 名硬编码、等日志用 `sdk-` 判停、只清 main buffer
   —— 均改为从设备/全量 buffer 读取。
3. 宿主成功启动组件时不打日志，断言永远等不到 `sdk-start=ok`。

---

## 6.1 真实工程接入记录（M3，项目信息脱敏）

| 项 | 值 |
|---|---|
| 工程形态 | 大型多模块 App：AGP 9.3.1 / Gradle 9.5、NDK、多 flavor、Baseline Profile、Crashlytics |
| 接入方式 | 插件从本地仓库引入，仅对 release 变体启用（`enabledBuildTypes = ["release"]`） |
| 配置阶段 | ✅ 通过（`:app:tasks` 可执行，molt 任务全部注册） |
| release 构建 | ❌ 被拦下，见下 |

**发现 1（已修复）**：`onVariants` 被写在 `moltPrintVariantPlan` 的任务配置块里。
任务一旦被 realize（例如用户跑 `./gradlew tasks`），AGP 9 会抛
`It is too late to add actions as the callbacks already executed`，**整个构建无法配置**。
已改为与 library 侧一致的即时注册；并把 `:app:moltPrintVariantPlan` 加进 smoke 探针，
反向验证（还原成旧写法）会红。

**发现 2（历史记录；后续构建已通过）**：release 构建曾在 `moltObfuscateTransformApk*` 失败：

```
IllegalStateException: Package-private DEX member access crosses packages after rename:
  <caller> -> <defining>;-><member>
```

真实工程的 R8 产物里存在**同包内的 package-private 成员访问**；molt 的改名把两个类分到不同包后，
该访问不再合法，于是 `DexClassPublicizeCollector` 主动抛错（这是安全护栏，不是崩溃）。
sample 规模太小，构造不出这种形态。

**发现 3（已修复）**：修完上面两条后，release 构建在 `moltObfuscateTransformApk*` 失败于

```
IllegalStateException: Package-private DEX member access crosses packages after rename
```

根因：`R8MappingAliasExpander` 用 `RenameMapping.resolve`（带「嵌套类跟随外层」回退）为 R8 短名建别名，
把某个组件内部的 lambda 也从默认包搬进了组件的新包；该 lambda 跨包访问 `kotlin.jvm.internal.CallableReference`
（R8 名 `k11`，未被改名）的 protected 成员，被 `DexClassPublicizeCollector` 拦下。
修法：post-R8 路径只对**精确条目**建别名（`resolveExact`）——组件/View 候选照常改名，
其嵌套类（lambda/内部类，已被 R8 改短名）不再跟随；未混淆路径的跟随行为保持不变。

**最终结果（2026-11-30）**：

| 阶段 | 结果 |
|---|---|
| 配置（`:app:tasks`） | ✅ |
| release 构建（`:app:assembleGoogleRelease`，排除 Firebase 上传） | ✅ 通过 |
| 组件改名生效 | ✅ launcher 已变为短随机名 |
| 安装并启动 | ✅ `am start -W` 成功，无 FATAL，进程存活 |
| 单测 | 297 条 / 0 失败 |

**遗留（已记录，不影响结论）**：产物 dex 里仍残留 1 处旧组件名的字符串（Kotlin `@Metadata` 未随类改名同步），
属既有行为，未被本次修改放大。

### 2026-12-16 全功能复验（历史；最新见 §6.5）

在同一个真实工程上以 `-PmoltFullValidation=true` 打开所有 opt-in 能力，构建 `googleRelease` APK 与 AAB，并在 Pixel 4（Android 13/API 33）和 OnePlus（Android 16/API 36，非原生 ROM）上安装启动：

| 项 | 结果 |
|---|---|
| 构建 | APK + AAB 均成功；AAB 经 bundletool 生成 universal APK 后在 Pixel 4 启动 |
| 已启用能力 | `dexControlFlow`、`cff`、`obfuscateAttrNames`、per-site、res/raw 加密、PNG/JPEG 压缩、图片噪声、Junk Activity + Manifest 合并，以及既有的 stringEncrypt/assetsEncrypt/assetsProtect/资源混淆/组件改名/keep 校验/Baseline sync |
| 构建期统计 | CFF 500 个方法（候选 5043，达默认上限）；per-site 9；Junk Activity 5 个；attr 改名 2231 个；keep 校验 73 项；图片 anti-detect 1488/1488 |
| Backend 对接 | Crashlytics 上传任务使用合成 `molt-mapping.txt`（`mergedMappingFile` 已接线）；Baseline Profile 在 APK/AAB 的 `.prof/.profm` 均被同步重写 |
| 启动 | 两台真机均无 FATAL/`VerifyError`；AAB universal 在 Pixel 4 启动 |
| 已知剩余边界 | 动态 `getIdentifier` 扫描 57 个、保留 36 个、21 个未反查类型；1 处 `openRawResource(int, TypedValue)` 未改写且 1 个 raw 文件已加密；字符串自检 141 条残留、3 条 ConstantValue 仍在 `static_values`（默认 `warn`）；CFF 只到默认 500 上界 |

**结论**：1.6.0 真实工程全功能构建与启动链路通过；剩余边界需按具体业务路径继续抽测，不把它们算作已证实的运行时保证。

> 1.7.0 P0-2 补充（2026-12-17）：两参 raw 调用已改写到 RawAssets overload；21 个未反查 `getIdentifier` 名字已分类（平台 12 / 三方 9 / 应用自有 0）并完整记入日志。真实工程的两参调用点在通用图片库内，当前业务路径未触发；等价 helper 已由 sample 真机 fixture 覆盖。见 [ROADMAP](ROADMAP.zh-CN.md) 的 1.7.0 计划与交付状态，以及 [1.7.0 发布说明](releases/1.7.0.zh-CN.md)。

---

## 6.2 Baseline Profile 实测（M1，2026-11-30）

| 项 | 值 |
|---|---|
| 设备 | OnePlus，Android 16（API 36） |
| 方法 | 关动画；每次 `am force-stop` + `am start -W`，10 次取中位数；用 `cmd package compile -m <filter> -f` 显式控制编译状态 |
| 两种构建 | 带 molt（组件/资源改名 + R8 产物后处理）与不带 molt，各测三种编译状态 |

| 编译状态 | 带 molt | 不带 molt |
|---|---|---|
| `verify`（无 AOT） | 818 ms | 881 ms |
| `speed-profile`（profile 引导） | **798 ms** | **812.5 ms** |
| `speed`（全量 AOT，参考上界） | 714.5 ms | 722 ms |

**结论**：

1. **profile 生效且方向一致**：两种构建里 `speed-profile` 都明显快于 `verify`
   （带 molt −2.4%，原包 −7.8%）。
2. **收益是个位数百分比**：这个 App 的启动时间主要不在 profile 覆盖的代码路径上
   （网络初始化、三方 SDK、native 库），profile 只覆盖其中一小段。
3. **molt 没有引入启动开销**：`speed-profile` 下 798 vs 812.5 ms、`speed` 下 714.5 vs 722 ms，
   差异在噪声内（甚至略微更快）。
4. **口径限制（必须写明）**：跨安装比较有噪声——两次构建的 `verify` 基线本身差 63 ms（818 vs 881），
   所以"profile 收益"的两个百分比不能直接互相比较；同一构建内部的 `speed-profile vs verify` 才是可靠口径。

**2026-12-16 历史签收**：沿用以上 2026-11-30 实测数据；当时确认 APK/AAB 的 baseline `.prof/.profm` 均被同步重写并保留在最终产物中。

**2026-12-18 自动复验（设备 A，Android 13 / API 33）**：`scripts/m-acceptance.sh m1` 在 Molt 全功能构建上以 10 次/态重测，最近一次完整 `all` 复跑读数 **verify 759.5 → speed-profile 736.0 ms（−3.09%）**，全量 AOT `speed` 688.0 ms；重装后另测得 786→768 ms（−2.29%）；APK/AAB 均含 baseline `.prof/.profm`（2/2 APK）。本轮只测同一个 Molt 全功能构建的三种编译状态，没有重做无 Molt 对照。同一设备、同一构建在这一天的重复读数跨度较大（−20.16%、−17.84%、−2.82%、−2.29%，也出现过反向的 700→760 ms），与 §6.2 第 4 条的"该 App 启动时间有明显噪声"一致；不要把某一次百分比当成稳定收益。

---

## 6.3 Crashlytics 上传实测（M2，2026-11-30）

| 项 | 值（已脱敏） |
|---|---|
| 构建 | 真实工程 release（bundletool 无关），带 molt，`uploadCrashlyticsMappingFile` 正常执行 |
| 上传的 mapping | `app/build/outputs/mapping/<variant>/molt-mapping.txt`（约 246 MB，含 molt 改名与行号） |
| 触发方式 | 在宿主 Activity 的 `onCreate` 里调用 `recordException(new Throwable("API 错误测试"))`（**非致命**） |
| 控制台回读 | 类名与行号都被还原 |

控制台返回的栈（**已脱敏**，真实包名与类名已隐去）：

```
Non-fatal Exception: java.lang.Throwable: API 错误测试
    at <真实工程>.<Activity>.onCreate(<Activity>.java:341)
    at android.app.Activity.performCreate(...)
    ...
```

**判据成立**：

1. 构建产物里该 Activity 是混淆名（mapping 里 `<Activity> -> <短随机名>`）；
2. 上传的 mapping 是 molt **合并后**的那份（含组件/View 改名与 `sourceFile`）；
3. 控制台显示的是**可读类名 + 行号 341**，不是 `<短随机名>.java`。

**结论**：molt 的 `hookCrashlyticsMappingUpload` 在真实工程上端到端成立——
改映射 → 上传 → 控制台解混淆。

**2026-12-16 手动复跑**：mapping 上传成功（历史记录）。

**2026-12-18 自动复验（M2）**：M3 的构建日志显示 `uploadCrashlyticsMappingFile*` 在 `moltObfuscateMergeMapping*` 之后执行，`molt-mapping.txt` 存在（259,339,180 B）。本轮没有重新打开 Firebase Console，控制台解混淆结果沿用 §6.3 的 2026-12-16 记录。

---

## 6.4 G28/G32 S 类复测（2026-12-16，Pixel 4）

代码版本：`f8d5aaa`（1.6.0 sample）。设备：Pixel 4，Android 13 / API 33。
构建命令为 `./gradlew -p sample :app:moltObfuscateTransformApkGoogleRelease --rerun-tasks --no-build-cache`，分别取默认、`-PnoControlFlow`、`-Pcff`。

### G28 控制流冷启动

每个配置 `am force-stop` 后执行 `am start -W`，取 7 次 `TotalTime`：

| 配置 | 7 次样本（ms） | 中位数 |
|---|---|---:|
| 控制流关（`-PnoControlFlow`） | 340, 264, 232, 237, 226, 236, 216 | 236 |
| 控制流开（默认） | 284, 255, 218, 213, 233, 225, 223 | 225 |

开启相对关闭 **−4.66%**，满足 ≤5% 退化阈值。**判定：通过。**

### G32 ASM CFF

`-Pcff` 构建日志：`CFF 平坦化方法数=6（候选=8 跳过循环=0 不支持=0 指令超限=0 块超限=0 分析失败=0 栈非空=0 其他=2 output=classes.jar）`。

默认（dexControlFlow 开、CFF 关）与 `-Pcff` 各重启采样 5 次：

| 指标 | 默认中位数 | `-Pcff` 中位数 | 倍率 |
|---|---:|---:|---:|
| `cffbench`（compute+clamp 2M 调用） | 17 ms（30,14,17,16,18） | 27 ms（30,27,23,23,27） | **1.59×** |
| `cffsums`（sum 200k 调用） | 4 ms（13,4,4,4,4） | 13 ms（14,14,13,11,13） | **3.25×** |

- 两组固定循环累计值一致（`acc=8687500` / `-100000`），日志有 `cff=` / `cffsum=`；无 `FATAL` / `VerifyError`。
- 与 G32 行历史记录（`12→23ms`，约 1.9×；`3→14ms`，约 4.7×）相比，绝对基线不一致，但 CFF 相对开销低于历史值。
- **判定：语义正确性通过；性能项记录为 2026-12-16 实测数据，未严格复现历史绝对数字，待按 S 类阈值确认（或后续静置复测）。**

> 1.7.0 P0-3 补充（2026-12-17）：CFF 现在按固定优先级选类（用户 `priorityClasses`/`priorityPackages` → 含循环业务类 → 顶层 → 嵌套 → 生成类，自动排除生成的 junk/fog/fogassets），达到方法上限后统计未尝试候选，并在平坦化前跳过局部类型冲突（真实 128 个）/对校验失败回退原方法。最终 full-feature 平坦化 500 个方法，其中 93 个含循环，无 R8 栈映射拒绝；CFF-off→on 冷启动中位 957→958ms；1000 方法试验达到 175 个含循环但实测中位 1144ms，故默认保持 500。详见 [ROADMAP](ROADMAP.zh-CN.md) 与 [1.7.0 发布说明](releases/1.7.0.zh-CN.md)。

> 1.7.0 P0-4 补充（2026-12-17）：R6 探针通过 `moltObfuscateAgpCompatR6Test` 在 AGP 9.1.1 上执行（CI `r6-probe`，`release-gate` 依赖；本地 AGP 矩阵自 9.1 起输出 R6 列）。AAR 的 `-applymapping` 在 AGP 9.1 默认 `repackageclasses` 下仍可被消费，`optimizedResourceShrinking` 与 APK 资源表/名称改写可同时工作。详见 [ROADMAP](ROADMAP.zh-CN.md) 与 [1.7.0 发布说明](releases/1.7.0.zh-CN.md)。

## 6.5 2026-12-18 外部工程 M 类自动复验

把 Molt 1.7.0 接入一份真实外部多模块 Android 工程（AGP 9.3.1 / Gradle 9.5，NDK、flavors、
Baseline Profile、Crashlytics）后，以
`-PmoltFullValidation=true -Pmolt.dexControlFlow.flatten=true` 构建 `googleRelease` APK/AAB，
再由 `scripts/m-acceptance.sh` 自动复验。脚本的汇总只写 A/B 标签、API level 与数值；原始命令
日志只留在本地输出目录，不入库。设备标记为 A（Android 13 / API 33）和 B（Android 16 / API 36，非原生 ROM）。

| 项 | 2026-12-18 结果 |
|---|---|
| M3 构建 | APK 92,349,516 B、AAB 95,781,751 B，`BUILD SUCCESSFUL`；`moltObfuscateTransformApk/Bundle`、APK/AAB keep verify 通过；`verifyProfilePackaging` 确认 2/2 APK 含 baseline `.prof/.profm`。CFF 500、per-site 9、字符串源残留 0、`getIdentifier` 57 个中保留 36 个且 21 个未反查、图片 1488/1488、keep 73。 |
| M1 | 同构建、10 次/态：verify 759.5 → speed-profile 736.0 ms（−3.09%），speed 688.0 ms；同期其他读数为 −20.16% / −17.84% / −2.82% / −2.29% 且出现过反向，收益不稳定，见 §6.2。 |
| M4 / M5 | 设备 A/B 均安装、冷启动外部工程 APK 成功，进程存活、无 FATAL/`VerifyError`；设备 B 的 app、AAR debug、AAR release、JAR 四通道通过；设备 A 上实际点了首页与分类页。 |
| M8 | 设备 A/B 的 `runtime-acceptance.sh --app` 均通过：`flatprobe=ok`、`flatsem=ok`、`raw=ok`、无 FATAL/`VerifyError`。 |
| M2 | 构建日志显示 Crashlytics mapping upload 在合并 mapping 后执行；`molt-mapping.txt` 存在；控制台回读未重开，沿用 §6.3。 |
| M7 | 见 §1.5：DEX blocks 2,177→3,896、jadx `if (` 230→837（2026-12-18）。 |
| M6 | 通过（CI）：tag `1.7.0` 触发的 Publish workflow success；Maven Central 与 Plugin Portal 的 1.7.0 产物可访问。 |

**自动化入口**：`scripts/m-acceptance.sh`（`all` = M1–M5、M7、M8；M6 由 tag 触发的 CI 发布工作流验收，本地无密钥是预期）。
调用方本地提供 `MOLT_M_PROJECT`、`MOLT_M_VARIANT`、`MOLT_M_GRADLE_ARGS`、`MOLT_M_APK`、`MOLT_M_AAB`、
`MOLT_M_MAPPING`、`MOLT_M_DEVICE_A/B`（`--help` 有完整说明，`MOLT_M_SKIP_BUILD=1` 可复用已有构建）；
这些值不写进入库文档。输出只含 A/B 标签、API level 与数值；仓库不保存真实项目标识或凭据。

## 7. 验证覆盖矩阵（2026-12-15 快照）

> 2026-12-15 快照。快照时自动化测试 **454 项，0 失败（14 skipped）**（AGP 8.13.2 / Gradle 8.13 默认矩阵）；当前单测总数见 §6.4 与发布说明，1.6.0 功能验收条目见 §1.3.1，当前 1.7.0 新增项（G43–G46 / R6）见 §1.3.2。

### 7.1 能力 × 测试覆盖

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

### 7.2 三层验证命令

#### 第一层：单元 + TestKit 集成（PR 必跑）

```bash
./gradlew :plugin:test
```

覆盖 454 项：引擎单测 + library AAR 端到端 smoke + app/library 同构建行为回归。

#### 第二层：app 回归（feature probe / E2E）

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

#### 第三层：library 验收（独立 AAR 交付）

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

### 7.3 关键边界（已回归，不要误判）

- `./gradlew :app:assembleRelease` / `:app:bundleRelease` **不会**触发 library AAR transform（AGP 8.0.2 / 8.13.2 / 9.3.1 实测）；library 的编译期任务会执行。
- 因此 library 的 AAR 保护只在显式构建 library AAR（`:library:assembleRelease` / `bundleReleaseAar` / 发布）时生效。
- library 侧 `componentRename` / `viewRename` / `renameResourceNames` / `stringEncrypt` / `assetsEncrypt` 默认关闭，验收时必须显式开启。
