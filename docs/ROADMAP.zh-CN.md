# Molt Roadmap / Backlog

记录已讨论的方向与状态（含 1.6.0 闭环、1.7.0 交付与 1.8.0 目标），按优先级排序。

> 1.7.0 发布说明：**[releases/1.7.0.zh-CN.md](releases/1.7.0.zh-CN.md)**；1.6.0：**[releases/1.6.0.zh-CN.md](releases/1.6.0.zh-CN.md)**；未完成项与调查见 [RESEARCH §12](RESEARCH.zh-CN.md)。

## 1.7.0 计划与交付状态

> 本节取代原先独立的 1.7 规划文件。规划输入、决策和交付状态放在这里；实现证据见 [1.7.0 发布说明](releases/1.7.0.zh-CN.md)、[ACCEPTANCE](ACCEPTANCE.zh-CN.md)、[RESEARCH §12](RESEARCH.zh-CN.md) 与 [DEX-FLATTEN](design/DEX-FLATTEN.zh-CN.md)。后续状态更新只改这些主题文档，不再新增按版本拆分的规划文件。

**规划基线（1.6.0，2026-12-16）。** 之前现有真实工程的全功能验证留下以下观测和驱动因素：

- class CFF 平坦化 500 个方法（候选 5043，默认上限），其中 28 个含循环；5043 是 CFF 候选，不是 DEX flatten 的候选数；
- DEX flatten 当时仍是内部开关、默认关闭，真实工程尚未测；sample 只有 `flatprobe=ok` / `flatsem=ok`；
- per-site：9 个调用点；attr 改名：2231 个；Junk Activity：5 个；
- 动态 `getIdentifier`：扫描 57 个，保留 36 个，21 个无法反查；仍有 1 处 typed `openRawResource` 未改写；
- 字符串自检：6499 条已加密明文、141 条残留、3 条 ConstantValue 仍在 `static_values`（默认 `warn`）；
- R4 字符串重复：6499 distinct / 14964 次出现 / 8465 个重复；全量 per-site 随机化约增加 0.75–1.1 MB；
- 18 行 AGP 矩阵中 R6 仍未闭合；
- 1.6.0 基线：454 项单测、73/0 回归、18 行矩阵（6 probes）、全功能真实工程 APK/AAB 通过。

**已交付范围**

| 规划项 | 结果 |
|---|---|
| DEX 层 flatten（P0 主轴） | opt-in DSL `dexControlFlow { enabled.set(true); flatten.set(true) }`；switch 优先 dispatcher 与 if 链回退、保留前驱的分区 dispatcher 回退、按方法种子的随机 state key、保留调试信息；支持 throw/try-catch/monitor/switch/fill-array-data/框架形态。当前 full-feature：91,579 个方法（45,672 shared + 45,907 partitioned）；D3M 恢复 8,258 个 constant-precision 方法。ART/启动/历史和边界见 [DEX-FLATTEN](design/DEX-FLATTEN.zh-CN.md)。 |
| P0-1 严格字符串门禁 | 拼接字符串 recipe/常量进入正常加密通道；清单记录 R8 前源残留（`resv:` / `res:`）；报告拆分 `inScopeLeaked` / `projectPackageLeaked` / `externalLeaked`；`leakGate=fail` 只对选择集生效。当前 full-feature AAB 通过，`inScopeLeaked=0`、`constantValueStillInStaticValues=0`。 |
| P0-2 动态查找与 typed raw | `getIdentifier` 名字按应用资源表解析分类；应用自有但反查失败的名字给出 `keep.xml` 提示。`openRawResource(int, TypedValue)` 改写到等价的 `RawAssets` overload，保留 framework 填写 `TypedValue` 的契约。 |
| P0-3 CFF 覆盖预算 | 确定性优先级（priority classes/packages → 含循环 → 顶层 → 嵌套 → 生成类），排除生成的 junk/fog/fogassets，统计未尝试候选，局部类型冲突预跳过并用 ASM `BasicVerifier` 回退。默认上限保持 500；500 方法 full-feature 构建通过；1000 方法试验达到 175 个含循环方法但更慢。 |
| P0-4 R8/AGP 9 交互 | R6 探针覆盖 AGP 9.1 默认 repackageclasses 下的 AAR `-applymapping`，以及 optimized resource shrinking 与资源改写同时开启；两项通过，`r6-probe` 进入 PR/release gate，AGP < 9.1 显式失败而不是跳过。 |
| P1-1 全功能 CI 夹具 | `full-feature` preset 与 F22/F23；一次构建组合 CFF、DEX flatten、per-site、attr、raw、Junk Activity/Manifest、图片检查、Baseline sync、Crashlytics hook；nightly 必跑并在 tag 门禁运行。它是构建/结构夹具，不替代真机业务路径验证。 |
| P1-2 形态准入 | Compose 与 JNI-heavy 形态已用现有真实工程验证（Compose BOM、192 个 Compose 源文件、全类 ART verify；每 ABI 25 个 `.so`、527 个 native 方法、native 库未变）；KMP 未单独覆盖。 |
| P1-3 CI/发布卫生 | F01/F06/AGP-smoke 的失败是 fixture 依赖解析的 Maven Central 429，不是插件逻辑；probe workflow 已优先使用 GCS Maven Central 镜像，并移除重复 setup-gradle。本地复跑通过；远端 CI 验证待推送。 |
| P1-4 移除 `dexPerturb` | 实现/注入链路已删除；deprecated 的 `enabled`/`intensity` 开关保留为 no-op 并告警，列入 breaking change。 |

1.8.0 的承诺目标仍是下方「1.8.0 目标」中的两项；其他可实施项已纳入「其他已纳入的规划项」，按优先级推进，但不承诺全部随 1.8.0 交付。范围外事项仍保留在下方 roadmap 章节。

**已确认的规划决策**

1. DEX flatten 在真机验证通过后仍保持 opt-in。
2. try/catch、switch 等形态在能证明安全时尽量支持，并按实际跳过分布排序。
3. 先建立 DEX flatten 自己的候选/成功/跳过基线，再定覆盖数字；不拿 class CFF 的 5043 当 DEX 指标。
4. `skip` 永久保留为安全兜底。用 verifier 级分析替代粗守卫；类型归一化或分区 dispatcher 只有在可证明安全时才使用。
5. 1.7.0 删除 `dexPerturb` 实现，但保留 deprecated 的 no-op DSL 形状与告警。
6. 1.6.0 与 1.7.0 的中央仓库/Portal 发布已由 CI 完成。
7. 1.8.0 承诺两个目标：DEX flatten 覆盖模型、完整 L2 控制流替换；其他可实施项已纳入规划范围、按优先级排队，不承诺全部随 1.8.0 交付。

**未决项**

- KMP 形态未单独验证（未列入 1.8.0 承诺目标）。
- ART 精确常量模型仍未完成；DEX flatten 保留保守跳过（read-conflict、family-mix、invalid-register、too-many-blocks）。已列为 1.8.0 目标 1；最近的活跃性/寄存器实验没有实质覆盖增益，已回退。
- 远端 CI 镜像修复已随 tag 工作流验证通过。
- 规划退出标准第 6 条（版本/文档/发布记录同步）已随 2026-12-18 的 1.7.0 tag 闭合；第 1–5 条的证据在发布说明、ACCEPTANCE、DEX-FLATTEN 与 RESEARCH。

## 1.8.0 规划与目标（2026-12-18 确认）

1.8.0 承诺以下两个目标；其他可实施项见「其他已纳入的规划项」，不自动视为 1.8.0 交付。

### 目标 1：DEX flatten 覆盖模型

- 现状：full-feature 282,703 次尝试 / 91,579 个成功；主要跳过/失败桶为 read-conflict、family-mix、invalid-register、too-many-blocks。D3K/D3L/D3N 寄存器启发式已证明无覆盖增益并回退。
- 已完成第一步：`scripts/flatten_report.py` 聚合失败语料并校验 `成功 + 跳过 + 失败 == 尝试`（D18 快照 282,703 = 91,579 + 181,329 + 9,795）。
- 目标：在语料上实现精确类型/常量模型，按桶提升可证明安全的覆盖；不重复无收益的寄存器启发式。
- 验收：每个新增支持形态有反向/回归测试；full-feature 成功数提升且跳过分类可解释；全类 ART verify、冷启动退化 ≤5%；默认仍 opt-in。
- 进展（未验收）：已实现“扩容插入点位于窄编码空间之上”（低位平移会推出 v15 时，从窄编码最高操作数 + 1
  起向上搜索安全插入点，上限为参数区起点），用来回收 invalid-register 失败；已加反向测试
  （窄编码落在参数区时仍失败回退），正向路径也由完整类型验证器覆盖。精确类型/常量模型尚未实现，覆盖数与全类 ART verify
  仍待在 full-feature 语料与真机上复验。sample release（`-PflattenDsl`，AGP 8.0.2）
  构建通过：46 次尝试 / 20 成功 / 分区 6。该 APK 已在 Pixel 4（API 33）上安装启动，
  全部 acceptance/stress 探针输出正确，`cmd package compile -m verify -f` 返回 Success，
  无 FATAL/VerifyError。the real project release 上的 A/B（9 个 dex 合计）：接收者类型准入开启时
  81,411 个成功方法，关闭时 91,665；关闭检查的 APK 在 Pixel 4 上通过全类 ART verify，
  因此该准入已回退（`DexFamilyAnalysis` 与单测保留）。
- 2026-12-19 最终代码复跑（the real project Google release，9 dex）：尝试 282,678 / 成功 91,663 /
  分区派发 45,856（D18 基线为 282,703 / 91,579 / 分区 45,907）。invalid-register 失败从
  5,774 降到约 830，但 too-many-blocks（5,736）与 no-free-register（2,928）成为主要失败。
  Pixel 4：全类 ART verify 返回 Success、启动后无 FATAL/VerifyError、冷启动中位数 790 ms
  （基线 824 ms，未退化）。flatten 与 FLT 仍默认关闭（`flatten=false`、`predicateTier=xorShare`）。
- 2026-12-19 精确族守卫接入：候选方法经 `DexFamilyAnalysis` 证明所有读取处单族时，跳过
  base 级 `family-mix` 粗守卫（constant-precision / reference 守卫保留）。the real project 复跑：
  成功 91,663 → 92,264（+601），family-mix 1,849 → 1,109；Pixel 4 安装启动正常、20 秒内
  无 VerifyError/Rejecting class，全类 ART verify 返回 Success。

### 目标 2：完整 L2 控制流替换

- 现状：1.4.0 只做无需额外寄存器的等价替换；`2addr` 算术拆分需要活跃变量分析找临时寄存器，尚未排期。
- 目标：补齐完整 L2 替换（含 `2addr` 算术形态），以活跃变量分析找临时寄存器，无法证明安全时保守回退。
- 验收：单测/负对照、真机无 `VerifyError`/FATAL、启动性能门槛；不满足则回退，不强行开启。
- 进展（2026-12-19）：“完整”定义为——所有有 23x 等价形态的 `/2addr` 算术指令都转换；`add-int`/`sub-int`
  在目标兼作源时用活跃性死寄存器拆成三条等价指令；其余 23x 算术形态没有单临时寄存器的三指令
  恒等式，明确不替换并在 CONFIG 文档记录。启动门槛由 `scripts/startup_gate.py` 提供
  （`am start -W` 冷启动中位数对比基线，5% 容差，含 `--self-test`）；真机验收仍需在设备上跑一次基线。

### 其他已纳入的规划项

以下项按调研 §7.1 / §9.2 与当前源码核对（纳入时均未实现）后纳入规划；优先级按风险与收益排序，不承诺全部随 1.8.0 交付。

| 优先级 | 项 | 现状 | 规划判据 |
|---|---|---|---|
| P1 | class 层 CFF：try/catch | ⏸ 已实现过，但全功能外部工程在真机报 `VerifyError`；现退回 `unsupported` 保守跳过，待异常边安全证明 | 真机无 `VerifyError`/FATAL |
| P1 | class 层 CFF：payload 重定位 | ✅ switch 已实现（case/default 走 trampoline，payload 随指令重定位）；`fill-array-data` 不在 ASM tree 模型内，未覆盖 | 同上 |
| P1 | L1 alias/trampoline 等价路径替代死分支 | ✅ 1.8.0 开发中已实现：fallthrough 经可达 alias 块汇合，不再写显式死分支；sample CFG 基本块增量 1,146→1,719（+79.0% on vs off）；DSE 收益仍未验证 | 关掉回到基线（已由 off/on 基准覆盖） |
| P2 | switch key 随机化 + payload padding | ✅ 1.8.0 开发中已实现：state key 为互不相同的随机 15 位值（`const/16` 上限），switch payload 前有 0–2 条确定性 NOP padding；531 单测 / 0 失败，sample 回归 74/0 | DEX 确定性与真机语义一致（已有 off/on 基准与真机 runtime） |
| P2 | 覆盖率 / 体积 CI gate | ✅ 体积半已实现（1.8.0 开发中）：`regression.sh` 断言 APK/DEX ≤ 基线 +3%，`scripts/artifact_budget.py` 含 `--self-test` / `--update`；测试覆盖率 gate 已实现：`jacocoTestCoverageVerification` 行覆盖率下限 55%（2026-12-18 实测 57.63%），进入 `regression.sh` | 阈值进 CI；失败不静默 |
| P2 | R8 config analyzer 反馈回路 | ✅ 已实现：读取 R8 的 `configuration.txt`，按来源统计过宽 keep 规则并写入构建日志；`-Pmolt.r8ConfigAnalysis.fail=true` 时高危规则让构建失败 | keep 规则过宽时可告警/失败 |
| P3 | 多 region dispatcher | ✅ 已实现：目标数 ≥4 的 dispatch group 拆成两个 switch region。可证伪指标：单 region 最大目标数 ≤ `ceil(N/2)`。read-conflict 时还会按“每个目标一个 region”重试（≤8 目标）：the real project 成功 92,262→92,343，分区回退 42,278→25,857，APK +49 KB，Pixel 4 全类 ART verify 通过 | 指标可测且不劣化覆盖/体积 |
| 条件 | FLT 默认启用 | 仍为 opt-in；活跃性临时寄存器分配已实现。2026-12-19 the real project A/B：FLT APK +131 KB（+0.14%），但启动即 `VerifyError`（`Flze2.qr0`: Undefined as arg to if-eqz）；`cmd package compile -m verify -f` 却仍返回 Success，说明它会漏掉 soft verification 失败。排除生成类的 FLT、修复活跃性读集合、加 L1/L2 类型安全网之后**复验仍崩溃**，根因未定。xorShare 基线冷启动中位数 824 ms | 根因未明前不能默认启用；需要能复现 Flze2 的最小用例，并改用能捕获运行时 VerifyError 的门禁 |
| 低优先 | per-replica（3–10 副本） | 数据已有、未排期 | 体积收益 vs 去重损失 |
| 低优先 | PNG 无损压缩 | 未做 | 纯体积收益，不改变像素 |

**非目标**：KMP/动态特性、3SAT 不透明常量仍为未排期候选；VMP/native/RASP 等继续明确不做。调研已否决的方向（hash/单向函数谓词、白盒 T-box、全量 per-site、`d0..dN` 同体轮换、字符统计门禁）不重新立项。

## 已完成（历史 Backlog 闭环）

| 方向 | 落地 |
|------|------|
| assets 文本加密档（声明清单 + FogAssets 解密 + ContentProvider 初始化） | ✅ 已完成（4 个提交迭代）：调用点改写（`open`/`open(String,int)`）、openFd 常量调用自动排除、AAPT no-compress 媒体扩展名意图层排除、加密条目强制 DEFLATED（openFd 遇压缩必抛 IOException 免疫）、构建期告警经 Gradle logger 输出 |
| DEX nop 扰动（junk nop 注入） | ⚠️ 已实现（`dexPerturb`，seed 派生确定性），但**不改变控制流**——`nop` 不进反编译器 IR，买到的是字节指纹与体积，不是反编译成本。1.6.0 已完成：`dexPerturb` 标记 legacy 并告警，真正的扰动由 `dexControlFlow` 承担；1.7.0 移除实现，只保留 no-op 兼容开关（见 releases/1.6.0.zh-CN.md） |
| Fog/FogAssets 类名随机化（防自动化提取靶子） | ✅ 已完成（1.2.0）：解密类名由 seed 派生（`fogClassName` / `fogAssetsClassName`），每次构建不同；keep 规则按精确 applicationId 前缀生成 |
| 字符串加密迁移到 class 层（post-R8 dex 改写 → R8 前 ASM） | ✅ 已完成（1.5.0）：`MoltObfuscateStringEncryptTask` 挂在 `Scope.ALL` class 产物上，新增解密调用参与 R8 的 dex 拆分计算，从架构上避开 65535 method index 上限；post-R8 字符串加密已关闭 |

## Backlog / 1.6.0 闭环记录（按价值排序）

| 方向 | 服务定位 | 成本 | 状态 |
|------|----------|------|------|
| ~~配置内联化~~（已否决：保护强度不增——解密函数同在 dex 可提取；字符串常量常驻内存 GC 不回收、dex 膨胀。assets 加密按需解密内存可控，保留为唯一方案） | — | — | 已否决 |
| ~~全插件 java.util.logging → Gradle logger 收编~~ | 告警可见性 | 半天 | ✅ 1.4.0 完成（`BuildLog` 显式注入，5 处 JUL 清零） |
| ~~cross-agp 9.3.0 探针行升 gate~~ | 兼容性回归 | 半小时 | ✅ 1.4.0 完成（`feature-probe-cross-agp` 纳入 PR） |
| **资源名混淆的运行时查找安全**（扫描 dex 里 `getIdentifier` 的常量，自动保留对应资源名） | 真实工程兼容性 | 2–3 天（自动推导）/ 半天（预设 + 告警） | **1.6.0 已完成 P0-1**（2026-12-16 真实工程全功能构建/启动通过）；1.7.0 P0-2 将 21 个未反查名字分类为平台 12 / 三方 9 / 应用自有 0，见 releases/1.6.0.zh-CN.md 与 [1.7.0 发布说明](releases/1.7.0.zh-CN.md)；用于消除 `Resources$NotFoundException: String resource ID #0x0` 这类运行时崩溃 |
| **发布产物敏感信息门禁**（发布前扫 `jar` / `sources.jar`） | 发版安全 | 半天 | **1.6.0 已完成 P0-2**，见 releases/1.6.0.zh-CN.md |
| **CFF 覆盖率修复**（`includeClasses` 缺省取工程包；`maxInstructions` 120→1000；`maxBlocks` 12→100） | 真实工程的控制流覆盖 | 0.5–1 天 | **1.6.0 已完成 P0-3**，见 releases/1.6.0.zh-CN.md |
| **字符串加密强度**（当前 key 随密文一起输出，任意字符串可自解；先把 key 移到 dex 侧，再跨类隐藏，可选 ChaCha20 + 流式扩散） | 安全 | 0.5 + 1–2 + 1–2 天 | **1.6.0 已完成 P0-4**，见 releases/1.6.0.zh-CN.md |
| **下线 `dexPerturb`**（标记废弃；有了 `dexControlFlow` 后它没有独立价值）+ 修正 README/CONFIG 措辞 | 能力描述诚实性 | 1 小时 | **1.6.0 已完成（legacy）**，见 releases/1.6.0.zh-CN.md |
| **`dexControlFlow` 增加 `flatten` 档**（dex 层 CFG 切块 + 状态 dispatch，逐方法回退）——补上与 pre-R8 `cff` 的差距，而不是再造一个扰动器 | dex 层的真实反编译成本 | 1–2 周 | **1.6.0 暂停（shelved）；1.7.0 重启并以 opt-in `dexControlFlow.flatten` 交付；当前 full-feature 282,703 次尝试 / 91,579 个成功（共享 45,672 + 分区 45,907），D3M 恢复 8,258 个 constant-precision 方法；Pixel 4 全类 ART verify 与冷启动通过；保守准入仍限制覆盖**，见 [DEX-FLATTEN](design/DEX-FLATTEN.zh-CN.md) 与 [1.7.0 发布说明](releases/1.7.0.zh-CN.md) |
| CI 稳定性：`runtime-smoke` 模拟器 + `agp-matrix` 冷缓存耗时 | CI 可靠性 | 1–2 天 | **1.6.0 部分完成；1.7.0 根因已定位（2026-12-17）**：F06/AGP smoke 是 fixture 依赖解析时 Maven Central 返回 429（kotlin-stdlib-jdk8，经 firebase-crashlytics-gradle 传递），不是插件断言失败；probe workflow 已改用 GCS Maven Central 镜像，等待远端 CI 复验，见 RESEARCH §12.3 |
| 额外工程形态（Compose/JNI-heavy/KMP） | 补齐未验证形态 | 约 1 周 | **1.7.0 已由现有真实工程覆盖 Compose 与 JNI-heavy 形态**（Compose BOM、192 个 `@Composable`/`setContent` 源文件、Compose 页面、全类 ART verify；每 ABI 25 个 `.so`、527 个 native 方法、native 库未变）；KMP 未单独覆盖，见 RESEARCH §12.4 |
| L2 控制流替换的完整形态（`2addr` 算术拆分） | 控制流混淆覆盖 | 1 周 | **1.8.0 目标 2**：需要活跃变量分析找临时寄存器；1.4.0 只做不需要额外寄存器的等价替换，避免寄存器分配风险 |





## 低优先（记录在案）

- **PNG 无损压缩**（`imagePngLosslessCompress`，纯 Java：filter 重选 + Deflater level 9）
  - 定位：**纯体积优化**，与差异化/抗指纹正交（无损不改变像素 hash；确定性压缩下同源图字节 hash 包间仍一致，不构成差异化手段）
  - 收益：图片体积 -5~15%；对整体 APK 影响有限（图片通常非大头）
  - 依赖：无（构建期纯 Java）；执行顺序需在 anti-detect metadata 注入**之前**
  - 不做 JPEG 无损（收益 <5%，需 native 工具链，现有有损微压缩已覆盖）

## 明确不做的方向

- 代码虚拟化（数人年工作量，商业护城河，非自研范围）
- so 加密 + 运行时解密加载（第三方 SDK 的 so 解密流程不受控，Play 审查风险）
- 透明 AssetManager hook（ArtMethod 替换——AOSP 实证：entry_point 偏移在 7.0 / 8.0-11 / 12+ 三个时代为 44 / 28 / 24 三套，且 12+ ART Mainline 化使设备实际 ART 版本不可预测；政策灰色 + native crash 不可恢复，属商业产品预算）
- 7z 二次压缩（Play 禁用 LZMA 增量更新，且是强指纹特征）
- PNG/JPEG 有损微压缩之外的重度图片变换（由 WebP/资源收紧等构建配置承担）

## 竞品定位

| 竞品 | 生态状态 | 对 molt 的意义 |
|---|---|---|
| R8 | 活跃，AGP 内置 | **叠加对象**，不是对手 |
| DexGuard | 活跃商业产品 | 有 VMP / code virtualization / native / RASP / 资源加密；支持 app bundles；商业授权，无公开报价 |
| AndResGuard | 上游较旧，社区 fork 2.0.4 活跃 | APK-only；AAB 强制后对 Play 上架失效 |
| AabResGuard | 官方已归档（2025-04-08） | AAB-only；不再维护 |
| Obfuscapk | 2024-07 归档 | 研究型，无威胁 |
| StringFogPro | 活跃（2026-11） | class 层字符串加密；资源/CFF 不在定位内 |
| 国产加固（梆梆/爱加密/360/乐固） | 活跃，第四代 VMP | 运行时加固，不同赛道 |

**定位**：构建期、免费、可验证。**唯一确定领先的维度**：可验证性（单测 / 产物断言 / 真机断言 / 跨版本矩阵 / 变异检验，竞品基本是黑盒）。**明确不追**：VMP、native so 保护、RASP（见上节）。

## 新功能准入条件

任何新能力进入版本前必须满足：

| # | 条件 | 说明 |
|---|---|---|
| 1 | **反向断言** | 关掉功能后产物必须回到基线（字节级或指标级）；做不到就不算功能，只是"看起来更乱" |
| 2 | **真机三段** | 接入 `runtime-acceptance.sh`（反射 / SPI / 组件 / provider） |
| 3 | **性能不退化** | 用 `am start -W` 中位数测量，退化阈值写进验收标准 |
| 4 | **文档同步** | `docs/CONFIG`、`docs/ACCEPTANCE`、`CHANGELOG` 三处同时更新 |
| 5 | **CI 覆盖** | 能挂 `release-gate` 就挂；只有真机项允许留在人工 |

**第 1 条是硬门槛。** 1.3.0 的教训：`dexPerturb` 有单测、有开关，但没人能回答"它到底让逆向变难了多少"——因为没有可证伪的指标。

## 完整度的边界

- 保护覆盖面在**已知形态上完整**；差的 5% 是明确不做的方向（VMP / native / RASP）。
- **Compose 与 JNI-heavy 形态**已由现有真实工程验证（full-feature 构建、全类 ART verify、Compose 页面、每 ABI 25 个 native 库、527 个 native 方法）；**动态特性、KMP** 形态仍未验证。
- 1.3.0 的事实：sample 跑几个月全绿，接第一个真实工程一天内暴露 3 个问题（AGP 9 配置失败、AAR `VerifyError`、package-private 跨包）。所以"sample 全绿"不等于"工程可用"。
