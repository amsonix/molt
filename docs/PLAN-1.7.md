# molt 1.7.0 规划（草案）

> 状态：建议稿，待确认优先级与排期。
> **1.7.0 的主线是 DEX 层 `dexControlFlow.flatten` 生产化**；其他工作围绕它做安全验证和工程收敛。
> 定位不变：开放、构建期、可验证的 Android L2 混淆；不追 DexGuard/国内加固的 L3 运行时防护。
> 基础：1.6.0 tag 已推送；Maven Central/Portal 发布流程仍需完成。
> 外部定位依据：[竞品刷新（2026-12-16）](COMPETITIVE-REFRESH-2026-12-16.zh-CN.md)。
> 已确认决策（2026-12-16）：DEX flatten 仍在真机验证通过后保持 **opt-in**；try/catch/switch 等**能安全支持就尽量支持**；覆盖率**先测基线再定数字**；类型冲突以本页 §2.5 的专业评估结论为准；`dexPerturb` 1.7.0 **移除实现但保留 deprecated 开关**。

## 1. 1.6.0 留下的证据

2026-12-16 真实工程全功能验证（APK + AAB，Pixel 4 / Android 13 与 OnePlus / Android 16）：

| 观测 | 数值 | 对 1.7.0 的含义 |
|---|---|---|
| CFF（class 层） | 500 个方法（候选 5043，达到默认上限）；28 个含循环方法 | class CFF 的覆盖预算需要明确；**5043 是 class CFF 候选，不是 DEX flatten 的候选数** |
| DEX flatten | 内部开关 `molt.dexControlFlow.flatten` 默认关；真实工程尚未测；sample `flatprobe=ok`/`flatsem=ok` | 1.7.0 重启并作为主线，先建立自己的覆盖/跳过基线 |
| per-site | 9 个调用点 | 已有生产路径，但不默认全开 |
| attr | 2231 个改名 | 属性改名需要真实业务页面回归 |
| Junk Activity | 5 个 | 功能有效；需要全功能夹具防止空 Manifest 假通过 |
| 动态 `getIdentifier` | 扫描 57，保留 36，21 个无法反查类型 | 动态查找仍是真实工程兼容性边界 |
| typed raw | 1 处 `openRawResource(int, TypedValue)` 未改写；1 个 raw 文件被加密 | 需要支持或明确阻断这一类读取 |
| 字符串自检 | 6499 条已加密明文；141 条残留；3 条 ConstantValue 仍在 `static_values`；默认 `warn` | `fail` 门禁尚不能直接作为默认真相；要分类、修复三处通道失效 |
| R4 字符串重复 | 6499 distinct / 14964 次出现 / 8465 个重复条目；全部随机化约 +751–1102 KB | 不建议把 per-site/per-replica 全量默认化 |
| R8 / AGP | 18 行 AGP 矩阵中尚有 R6 未闭合 | `-applymapping × repackageclasses`、optimized resource shrinking × 资源改名需要实测 |

1.6.0 基线：454 单测 / 0 失败、73/0 回归、18 行 AGP 矩阵（6 probes）、全功能真实工程 APK/AAB 通过；这些数字只作为回归基线，不作为 1.7.0 已完成。

## 2. 1.7.0 主轴：DEX 层 flatten

详细设计见 [design/DEX-FLATTEN.md](design/DEX-FLATTEN.md)；D0 真实工程基线已采集（282,592 attempted / 3,969 flattened / 106,888 mixed-register-kinds 跳过），见设计文档 §9。D1 安全切片与 D2/D2L/D2M/D2N/D2O/D2R 覆盖已完成真实工程 full-feature APK 的冷启动/首屏运行和全类 ART 验证（282,592 attempted / **83,249 flattened**：共享 dispatcher 45,607 + 后继集合分组回退 37,642；D1 时为 4,576，D2A throw 时为 4,695，框架类层次后为 12,747，家族守卫收窄后为 27,191，放开已解析未初始化引用后为 28,897，基础类层次修复后为 38,482，try/catch 首版为 41,140，try/catch handler 修复后为 42,366，D2L 后为 75,107，D2M 后为 79,726，D2N 后为 81,027，D2O 后为 81,189），见设计文档 §10。D2 已支持普通 `throw`、try/catch（保留异常表，handler 可省略未使用的 `move-exception`）、monitor、packed/sparse switch（保留直接 case 边，case 目标为 GOTO 的 15 个方法跳过；switch-only 方法降级为 if-eq 链）、fill-array-data、细分 `type-conflict`，从 Android boot classpath 补入完整框架类层次（6,230 个类头，基础类也改用 Android 类头），类型族守卫仅对引用 float 字段/数组的方法保留；已解析的普通/未初始化引用混用交由逐指令比较。D2K 把 type-analysis 拆成 read-conflict/read-type 等子桶；D2L 在共享 dispatcher 被类型验证以 `type-conflict:type-analysis*` 拒绝后，按源块后继集合分组重试，保持目标块的前驱类型集合；D2M 放开 monitor，依赖保留的异常表维持进出/异常释放；D2N 保留 switch 与 payload，寄存器扩容时重建 selector 与元素目标；D2O 保留 fill-array-data/ArrayPayload；D2R 对 switch-only 方法降级并复用 dispatcher；D3F 把 dispatcher 改为 packed/sparse switch（类型验证拒绝时 if 链 fallback），共享 45,607 不变、分区 37,511→37,642；D3G 再加按方法种子的 state 排列与扩容调试信息保留，覆盖仍 83,249；D3I 用活跃性复用把安全口径提高到 83,321；D3M 对分区候选放宽 constant-precision guard 后达到 91,579（shared 45,672 + partitioned 45,907）。当前 type-conflict 10,557：read-conflict 5,410 / family-mix 1,848 / constant-precision 2,283 / reference-mix 530 / base-conflict 240 / register-shape 139 / read-type-ref 89 / read-type-int 16 / read-type-other 2。中间构建曾达到 2.4–4 万但被 ART 判定不安全，且有一次通过 ART verify 的构建因 dispatcher 入口标签错误在启动时 ANR（已修复）。D2J 的类型精度放宽（42,999 候选）被 ART 精确常量规则拒绝并已回退。完整 ART 常量模型与 if-chain/双寄存器活跃性扩展仍待补（D3M 用分区前驱保持恢复了 8,258 个 constant-precision 方法）；登录、播放、支付场景已实操：Pixel 4 有 Billing 付款成功、金币到账、native 播放器/MediaCodec 播放与 Google 登录流程日志，设备登录态有效；应用私有文件日志已确认 Google 登录成功（14:07、14:32、14:46）；成功记录不在 logcat（release 构建关闭控制台日志）；第二台 OnePlus Play 不完整，但不再作为 Pixel 4 的阻塞；D2R 的 AAB universal/split、Pixel 4、OnePlus Android 16 真机与 API 37.1 / 16KB 模拟器均已完成；D3F/D3G 本轮在 Pixel 4 完成 AAB universal 安装、全类 ART verify 与首页启动，split/OnePlus/API37 未重跑。

### 2.1 当前状态

- `DexControlFlowFlattener` 已能切块、改写 `goto`/条件跳转、追加共享 dispatcher，并在共享 dispatcher 被类型验证拒绝时按后继集合分组重试；sample 的 `FlattenProbe` 通过 `flatprobe=ok`/`flatsem=ok`。
- D1 安全切片已落地（并已有 D2 覆盖）：
  - 复用 dexlib2 `MethodAnalyzer`/`ClassPath` 做原始方法↔候选的读写寄存器类型比较，并补 ART merge table；
  - 跨 dex 类型表、寄存器扩容完整格式、fail-closed、state 寄存器避开参数和 wide 高半；
  - dispatcher 只检查真实分支目标，避免入口块回边；改写后重绑定最终块入口，并用 `MethodLocation` 抵抗 dexlib2 自动加宽替换指令对象；
  - dexlib2 不能完全复刻 ART 精确常量与 32 位 float 字段/数组读取；不可解析引用与常量/非恒定混用保留保守准入，类型族守卫仅对 float 字段/数组方法保留；框架/基础类层次已由 boot classpath 补齐，已解析的未初始化引用也交给逐指令比较；
  - 普通 `throw` 支持；try/catch 保留异常表、handler 作为额外入口块，允许 R8 省略未使用的 `move-exception`；handler 首指令为无条件 GOTO 的 1 个真实方法仍保守跳过；monitor 已按普通可抛错指令支持；packed/sparse switch 保留原指令与 payload、case 边为直接边，case 目标为 GOTO/共享 payload 时跳过；fill-array-data/ArrayPayload 作为普通直线指令保留；失败则回退；`type-conflict` 细分进入构建日志；
  - 从 AGP boot classpath 建框架类层次（含基础类），完整可解析的引用类型混用交由逐指令验证；
  - 已解析的未初始化引用不再整方法跳过；类型族守卫仅对引用 float 字段/数组的方法保留，其余类型族混用交给逐指令比较（D3M 后 91,579 个方法，其中 45,907 为分区派发回退）；
  - 真实工程 APK 冷启动/首屏与全类 ART verify 通过；AAB universal 和 split APK 在 Pixel 4 安装/启动/全类 verify 通过，在 OnePlus / Android 16 真机完成 split 覆盖安装、启动、guest 底部页面 smoke 和全类 ART verify，并在 API 37.1 / arm64 / 16KB 模拟器完成安装、启动和全类 ART verify；
  - 2026-12-16 类型精度首次尝试（D2J）把整数常量类别按整数族放宽，候选成功数 42,366→42,999，
    但真实启动被 ART 精确常量/Boolean 规则拒绝（Imprecise Constant: 127 vs boolean return）；
    已完全回退。D2K 仅拆分 type-analysis 诊断；D2L 改为后继集合分组 dispatcher，所有分支仍
    经 state dispatch，但目标块前驱类型集合与原 CFG 一致；安全口径达到 75,107（共享 42,366 +
    分区派发 32,741），全类 ART verify 与真实启动通过。分组派发弱于全局共享 dispatcher，
    且构建时间/代码体积上升，需在发布取舍中明确。D2M 进一步放开 monitor，保留原 try/catch
    异常表与异常释放路径，安全口径达到 79,726（共享 42,984 + 分区派发 36,742）；sample
    同步块夹具验证正常/异常返回后的锁释放。D2N 保留 packed/sparse switch 与直接 case 边，
    并把扩容/类型验证扩展到 switch payload；安全口径达到 81,027（共享 43,527 + 分区派发
    37,500），原 5,508 个 switch skip 中 1,301 个成功；sample 的 packed-switch 夹具在保留
    switch 的同时被平坦化。D2O 保留 fill-array-data/ArrayPayload 并重建扩容引用；安全口径
    达到 81,189（共享 43,678 + 分区派发 37,511），1,375 个原 fill-array skip 中 162 个成功、
    1,070 个为无分支 single-block；sample 的 fill-array 夹具被平坦化。D2R 对没有其他分支的
    switch-only 方法先降级为 if-eq 链（v0 selector 副本、v1 key 常量、64 块专门预算），再交给
    正式 dispatcher/类型验证；2,009 个原 no-dispatch 方法进入该路径，1,929 个成功。安全口径
    达到 83,118（共享 45,607 + 分区派发 37,511）；sample 的 16-case switch-only 夹具通过。
  - `dexPerturb` 实现已移除；deprecated `enabled`/`intensity` 保留为 no-op 并告警，sample 构建已验证；P1-4 完成。
  - D3 dispatcher 已改为 packed/sparse switch（按 payload code-unit 成本选择），默认路径显式自环；switch 候选被类型验证拒绝时用同 group if 链重试。D3 无 fallback 时真实工程 282,592 attempted / 80,406 success / 34,799 partitioned（共享 45,607 不变，仅分区损失 2,712）；D3F 加 fallback 后 282,591 / **83,249** / 37,642（比 D2R +131），type-conflict 18,818。D3G 加方法种子 state 排列和扩容时 line-number/local debug item 复制（local register +extra），覆盖保持 83,249 / 37,642；sample D3G：45 attempts / 17 success / 4 partitioned，DEX 中 flatten-on 24 packed + 15 sparse switch（off 3 packed + 0 sparse），24 项 StressProbe 差分在 Pixel 4 一致，单测 497（含 state permutation、line-number 与 local register 测试）。真实工程 D3G AAB 构建 6m51s；Pixel 4 安装 universal 后全类 ART verify 通过、冷启动 916ms 到首页 feed、无 FATAL/VerifyError/ANR。D3F/D3G 未重跑 split/OnePlus/API37；本地 debug register 平移的修复晚于 D3G 真实构建，由单测覆盖，最终 release 重建时复核。D3 的真实工程 DEX 中 packed/sparse switch 指令从 D2R 的 4,054/672 增至 149,973/28,006（counts 含原方法自带 switch）。
  - `StressProbe` stress corpus 已加入 sample：24 个结果标签，`scripts/flatten-stress.sh` 做关闭/开启 flatten 的差分；Pixel 4 与 API 37.1/16KB 模拟器均为 24 项一致（SHA-256 `5b4753b6…8c63`），stress-on 全类 ART verify 通过；sample flatten-on 45 attempts / 17 success / 4 partitioned。新增 too-large、too-many-blocks、invalid-register 拒绝单测。第二台 OnePlus 在 stress 运行时未连接；fixture 源码已放到公开目录 `fixtures/dex-flatten-stress/`，sample 作为 host。
  - D3H（2026-12-17）：switch dispatcher 只需 state 寄存器，第二寄存器仅用于 if-chain fallback。现在只有一个空闲寄存器时会先尝试单寄存器 switch，经候选类型验证成功则不 widen；否则保持原 widen/fallback 路径。真实工程 D14 full-feature 构建成功，覆盖 282,704 attempted / 83,246 success / 37,649 partitioned（invalid-register 未见下降，不声称覆盖提升）；Pixel 4 universal APK 全类 ART verify 通过、启动 ok、无 FATAL/VerifyError。单测覆盖 7 寄存器仅 v6 空闲的平坦化且寄存器数不增。
  - D3I（2026-12-17）：无空闲寄存器时增加带异常处理后继的活跃性数据流，只把“参数范围之外、所有观察类型为 INTEGER、在所有改写分支点 dead”的寄存器作为单寄存器 switch 的 state，经过候选类型验证后接受，失败仍回退 widening；if-chain/第二寄存器路径暂不复用。真实工程 D15 full-feature 构建成功，覆盖 282,705 attempted / 83,321 success / 37,649 partitioned；invalid-register 5,848→5,773（+75），其他 type-conflict 桶不变。Pixel 4 universal APK 全类 ART verify 通过、启动 ok（835ms）、无 FATAL/VerifyError。新增 `livenessReusesDeadIntRegisterWithoutWidening` 单测。
  - D3J（2026-12-17）：性能/强度实测。真实 full-feature 仅切 flatten：DEX 90,682,684→94,051,024 字节（+3.71%）、AAB +3.67%、APK +3.81%；全部 8 个 DEX 指令 +28.01%、基本块 +76.14%、if/goto 分支 +120.89%、switch 增量 169,614；83,321 个成功方法平均 +20.87 指令/方法、+10.25 指令/净 switch（dispatch 站点代理）；transform 任务 1m38.35s→2m11.26s。Pixel 4 冷启动合并中位 774.5ms off（n=10）vs 779ms on（n=15），无一致回退。sample 同轮对照：class CFF Δ块 +84/Δ分支 +61，flatten Δ块 +353/Δ分支 +314；flatten 的 jadx 有 6 个反编译错误、`if` 数下降（switch 化），需连同 switch/CFG/行数解读。D3J 当时未隔离方法级运行时间；D3M/D18 已补 FlattenProbe 微基准（§11.3）。详见设计 §11。
  - D3M（2026-12-17）：分区候选的常量精度准入。共享 dispatcher 仍执行 constant-precision guard；分区 dispatcher 保持目标块原后继集合、不增加 verifier 前驱，因此分区重试允许跳过该 guard，继续逐指令比较（其余 guard 不放宽）。D18 full-feature 成功 91,579 / 分区 45,907（共享 45,672 不变），constant-precision 10,540→2,283，+8,258 方法全部为分区派发；invalid-register 5,773→5,774、其他 type-conflict 桶不变。Pixel 4 全类 ART verify Success、启动 ok、Categories 页 ComposeView 可见、无 FATAL/VerifyError。完整 ART 常量模型仍未实现。
  - DEX flatten 产品化：已暴露 `dexControlFlow.flatten`（默认 false，必须 `enabled=true`；内部属性
    `molt.dexControlFlow.flatten` 保留为覆盖）。sample 分别用 `-PflattenDsl` 和内部属性构建，
    当时均 23 attempts / 9 flattened；加入 StressProbe 后当前 45 attempts / 17 flattened。仍保持 opt-in，未默认开启。
  - 未采纳的后续覆盖试验：D2S 把分区回退扩到全部 type-conflict，仅 +2（83,118→83,120），
    且扩大局部 dispatcher 使用，已回退；D2T 把普通块预算 24→48，成功仅 +157
    （83,118→83,275），但新增 3,146 个 type-conflict 和 169 个 type-analysis-failed，
    too-many-blocks 从 4,062 降到 590，仍不划算，已回退。当前默认块预算保持 24、
    switch-only 降级 64；分区回退用于 type-analysis 与 D3M 的 constant-precision guard。
  - D3K/D3L/D3N 实验（2026-12-17，均未保留）：D3K 在无空闲/单空闲路径把 liveness 候选用于
    if-chain fallback，并放宽单 state 失败后的低寄存器 pair 重试；D16 full-feature 成功
    仍 83,321、invalid-register 5,773→5,774，无覆盖增益，已回退。D3L 把空闲寄存器搜索从
    高到低改为从低到高，试图保住 if-chain 的 4-bit 编码空间；D17 成功 83,320、invalid-register
    5,774、type-conflict 18,816，未超过 D15（差异约 ±1，且伴随 R8 切分波动），无收益，已回退。
    D3N 针对双空闲寄存器且至少一个在 v16 以上、switch 回退 if-chain 时无法编码的情况，先用
    switch，再用低空闲/活跃性寄存器对重试 if-chain；D19 full-feature 成功 91,580（比 D18 +1）、
    invalid-register 5,773（-1），shared 45,672 不变，增益在 R8 切分波动范围且增加分支复杂度，
    已回退。当前保留 D3I 的单状态活跃性复用和高优先空闲寄存器分配。
- 但它仍是原型：
  - DEX flatten 已通过 `dexControlFlow.flatten` DSL 暴露但默认关闭；需 `enabled=true`，失败逐方法回退；
  - 跳过 no-dispatch-target 4,696、构造器，以及 switch-goto-target 15 等边界；try/catch、monitor、switch、fill-array-data 已支持常规形态；switch-only 方法多数已降级成功，剩余 76 个不满足预处理；无分支 fill-array 方法仍落在 single-block；
  - 保守准入仍产生 type-conflict 10,557（read-conflict 5,410、family-mix 1,848、constant-precision 2,283、reference-mix 530 等）；D3M 已恢复 8,258 个 constant-precision 方法，剩余 read-conflict/family-mix 与完整 ART 常量模型是下一批覆盖恢复项；
  - dispatcher 主路径已改为 packed/sparse switch，类型验证拒绝时回退 if 链；state 已按方法种子排列并保留行号/debug item；更强 XOR share 尚未做；
  - 自动化未执行登录/付费/播放；用户在两台真机手工操作。Pixel 4 后续日志/界面补充了成功证据：14:07 Google Play Billing 流程进入付款页并显示“付款成功”，返回账户页后金币/奖励到账；播放有 native 播放器许可、MediaCodec/AAudio 与观看历史；登录流程有 Google/Facebook 登录日志，设备登录态有效（登录入口不显示、ID/余额可见；账户页顶部文案不作登录状态判据）。应用私有文件日志已确认 Google 登录成功：14:07、14:32、14:46 均有成功记录及随后的登录成功回调。release 构建关闭控制台日志，这些成功记录只在应用私有文件日志，不在 logcat。因此登录/播放/支付按“已实操”记录，不再列为外网复验阻塞；第二台 OnePlus Play 仍不完整。验证期间清过 logcat，更早记录可能丢失，当前界面与残留日志相互印证。D2O 的 guest 状态已 smoke 访问首页/Shorts/会员付费墙/AI Stories/My List/Profile 与顶部分类页，D2R 在 OnePlus / Android 16 真机上验证了启动到首页、AAB universal/split、底部页面 smoke 与全类 ART；
  - `DexControlFlowFlattenerTest` 更多是“不能乱动”的安全网，语义/形态覆盖不足。
- 已知根因：共享 dispatcher 使所有块互为可能前驱，ART verifier 会在 label 处合并寄存器类型；narrow/wide/ref 甚至不同引用类型合并成 Conflict 后即 `VerifyError`。首次真机失败就是生成的 ChaCha helper 上这个形态。

### 2.2 1.7.0 的目标

把 DEX 层 flatten 从“实验开关”做成**可开启、可解释、可验证的正式能力**：

1. 以 ART/Dalvik verifier 的类型规则为中心做安全判定，不再只靠 narrow/wide/ref 粗分类；只有安全的方法才改，失败必须逐方法回退。
2. 在安全前提下提高覆盖：
   - 用精确类型/活跃性分析替代全局 `mixed-register-kinds` 粗守卫；
   - 评估并支持 try/catch、switch、throw、fill-array-data 等所有主要跳过形态；能安全支持就尽量支持，按真实跳过分布排序，不以成本或数字为由跳过评估；
   - 让寄存器分配、扩容和 dispatch 选择有明确算法与日志。
3. 改造 dispatcher：
   - 使用 packed/sparse switch，而不是逐块 if 链；
   - 明确状态编号、寄存器、行号、try/catch 边界和异常路径的规则；
   - 后续再评估状态编码/双 XOR share，不把强度改造放在正确性之前。
4. 真实工程验证：
   - 在真实工程的 full-feature 构建里启用 flatten，记录候选数、成功数、跳过原因、构建时间、DEX 体积、启动时间；
   - Pixel 4 / Android 13 与 OnePlus / Android 16 真机零 `VerifyError`/FATAL；
   - 与 class 层 CFF 对比增量收益（覆盖的 R8 内联/合成形态、CFG/反编译成本）。
5. 产品化：DSL 暴露 `flatten` 选项；**1.7.0 在真机验证通过后仍保持 opt-in，不改为默认**。

### 2.3 技术路线（详见设计文档）

| 阶段 | 内容 | 产物 |
|---|---|---|
| P0 | 类型/活跃性分析引擎：ART verifier 类型格、DEX 指令传输、分支/汇合、类层次、失败原因 | `DexVerifierTypes` 与冲突报告；替换粗守卫 |
| P1 | 覆盖率：try/catch、switch、throw、fill-array-data、寄存器分析/扩容、最大块/指令预算 | 可解释的覆盖/跳过统计 |
| P2 | dispatcher：packed/sparse switch、状态编号、行号与异常表、类型安全；强度增强后置 | 新的 flatten 输出与差分语义测试 |
| P3 | 验证：stress corpus、ART/真机矩阵、real-project full-feature、性能/CFG 指标、文档/DSL | stress corpus 已补；性能/CFG/启动、方法级微基准与 sample 强度实测已补（§11）；D3M 恢复 8,258 个 constant-precision 方法；完整 ART 常量模型、if-chain/双寄存器仍为已知缺口 |

安全原则：

- 任何一步不能证明 safe → 原方法不动；严禁产出半成品。
- 类型分析与变换都必须有失败用例；ART 真机是最终裁判。
- 先正确性，后覆盖，再做强度优化；不以“反编译看起来更乱”替代可验证语义。

### 2.4 验收指标

- **语义/安全**：生成 corpus 中每个支持形态都有语义差分测试；全部 flat 方法在 ART 上无 `VerifyError`；真实工程 full-feature（APK/AAB）启动无回归。
- **覆盖**：先测真实工程的 DEX flatten 自己的候选/成功/跳过基线，再给出目标；不把 class CFF 的 5043 当作 DEX flatten 的指标口号。
- **可解释**：每次构建输出 flattened/skipped 按原因分类；不得因默认小上限静默截断。
- **性能/体积**：量化构建时间、DEX 增量、启动时间和每个 dispatch 站点开销；设定回归阈值后再考虑默认开启。
- **强度**：用 jadx/CFG 指标记录相对 class CFF 的增量；不承诺“不可还原”。

### 2.5 类型冲突的长期策略（专业评估结论）

评估问题：类型冲突的方法是否长期直接跳过？评估依据：共享 dispatcher 会让所有块互为前驱，ART 在 label 处合并所有路径的寄存器类型；类型冲突不是理论洁癖，而是会变成真实的 `VerifyError`。能做的选择只有：忽略（不安全）、粗守卫（安全但过度跳过）、精确 verifier 分析（安全且可解释）、更复杂的结构改造（分区/嵌套 dispatcher、typed spill）。

结论：

1. **`skip` 必须永久保留为最终安全兜底**；任何不能证明 safe 的方法都不做，绝不为覆盖率牺牲正确性。
2. **但当前 `mixed-register-kinds` 粗守卫不是长期覆盖策略**。1.7.0 必须用 ART verifier 级别的类型/活跃性分析替换它，并按真实跳过原因提高覆盖。
3. 对引用类型冲突，优先评估可证明安全的 `check-cast`/公共父类归一化；对根本不适合平坦化的窄/宽混合、异常路径、寄存器压力，保持跳过并如实报告。
4. 如果精确分析后类型冲突仍是主要跳过来源，再做**分区/嵌套 dispatcher**的设计实验；typed spill 成本高，不作为首选。任何结构改造仍要先过真机语义与性能验证。
5. 因此“跳过冲突方法”在 1.7.0 是安全策略，不是覆盖目标；不能拿它替代覆盖率数据。

## 3. 其余 P0：工程收敛

### P0-1 字符串门禁变成可执行的严格门禁

目标：

- 复核 1.6 的 3 条 ConstantValue 仍留在 `static_values` 的怀疑：通道失效要修复，外部同值副本要正确归因。
- 把“本该加密的集合内的泄漏”和“工程包外同值副本”在报告中分开；`leakGate=fail` 只对前者为真失败，后者作为可审计诊断。
- 在真实工程上用 `leakGate=fail` 构建通过；报告列出剩余项及原因，而不是只给 `warn` 数字。
- 三态（`fail`/`warn`/`off`）继续兼容；不改变已有 `stringEncrypt.key`、per-class、per-site 语义。

验收：

- sample 的真实泄漏夹具在 `fail` 下变红；空清单/干净产物在 `fail` 下保持安静。
- 真实工程 full-feature APK/AAB 在 `leakGate=fail` 下通过，报告 `constantValueStillInStaticValues=0`，`inScopeLeaked=0`。
- 1.6.0 的 141 条残留逐项归因：复核后 3 条 ConstantValue 都是工程包外同值副本；修复 16 条 invokedynamic 源残留；报告拆分 `inScopeLeaked` / `projectPackageLeaked` / `externalLeaked`。

**状态（2026-12-17）：已实现，真实 full-feature AAB 验收通过。**

- **Concat 修复。** `StringConcatFactory.makeConcatWithConstants` 的 recipe 字面量与 `\u0002` 常量改为同类的私有静态 StringBuilder helper，片段经正常 LDC/Fog 通道加密；原 recipe 不再留在类里。真实工程最终 `sourceResiduals=0`。因所有被选中的拼接片段现在都进入清单，加密去重明文从 6,499 增至 10,830（distinct）。
- **ConstantValue 归因。** 1.6 基线中 3 条“仍留在 `static_values`”的嫌疑经产物级归因都是工程包外同值副本，不是通道失效；最终报告 `constantValueStillInStaticValues=0`、`constantValueExternalCopies=3`。
- **源残留语义。** 加密任务在 class 输出上扫描字符串常量（含注解值，排除类/方法/字段/局部变量名），把仍命中的选择集写入清单的 `resv:1` / `res:` 记录；APK/AAB 的 `inScopeLeaked` 只统计这些 R8 之前的源残留。`projectPackageLeaked` 是 R8 后工程包内、没有源残留的同值副本（R8 内联或排除类），`externalLeaked` 只在工程包外；两者仅作审计诊断。旧清单没有源残留记录时退回工程包归因。`fail` / `warn` / `off` 兼容。
- **sample 回归。** `-PleakProbe` 改为选中类上的运行时注解值（不能加密，但与已加密的 per-site 明文字面量同值）：`fail` 失败并写 `status=FAIL` / `inScopeLeaked=1` / `sourceResidualChecked=true`；`warn` 写 `PASS_WITH_WARNINGS`；`off` 跳过；`-PleakGateEmpty` 的 fail/warn 与默认干净构建保持原行为。
- **真实工程 AAB。** `leakGate=fail`（旧开关等价）构建通过：manifestEntries=10,830、leaked=294、inScopeLeaked=0、projectPackageLeaked=48、externalLeaked=246、constantValueStillInStaticValues=0、cipherOutsideClinit=0；构建 5m55s。验证配置为 4 个同时出现在 Kotlin Metadata / Gson / Kotlin `@Deprecated` 注解中的值加了 `keepStrings`——注解值不可加密，否则它们会成为源残留并触发 fail。
- **真机。** Pixel 4 安装项目签名的 AAB universal 后 `cmd package compile -m verify -f` 成功；冷启动到首页 feed `TotalTime: 998ms`，无 FATAL / VerifyError / ANR。
- **DEX flatten 未回退。** 最终真实 AAB 的 flatten 统计：282,684 attempted / 83,250 success / 37,639 partitioned（D3G 为 282,592 / 83,249 / 37,642）。最终单测 505（`:plugin:test` 497 + `:resource-keep:test` 8）。

### P0-2 动态资源查找与 typed raw 读取闭环

目标：

- 分类 21 个未反查名称：平台/三方资源与应用自有资源；应用自有资源必须在扫描阶段保留原名。
- 增加/明确 typed raw 读取支持：`openRawResource(int, TypedValue)` 改为等价的解密入口，或在检测到已加密 raw 时让构建失败并给出 `keep`/排除指引。
- 不把所有动态字符串盲目保留；继续使用 `keep.xml` 作为需要时的明确兜底。

验收：

- 全功能真实工程不存在应用自有资源未保留；剩余项全部能归类为平台/三方并有日志。
- 没有“已加密 raw + 未改写 typed 读取”的组合；真机业务路径验证 raw 读取。
- 新增 regression fixture 覆盖 `getIdentifier` 和 `TypedValue` 两种调用形态。

**状态（2026-12-17）：实现完成；真实 full-feature AAB 与 sample 真机 fixture 通过。**

- **动态资源查找。** 扫描器记录 `getIdentifier` 的 name、defType、defPackage 与调用方，支持 `package:type/name`；仅当包在应用资源表中时才解析并保留。真实 AAB 57 个名字、36 个保留、21 个未反查，日志完整分类为平台/框架 12 个、三方/外部 9 个、应用自有/动态 0 个；未反查的名字不会被盲目保留，应用调用方的未反查名字会 warning 并指向 `keep.xml`。
- **Two-arg raw。** `openRawResource(int, TypedValue)` 改写为 `RawAssets.open(Resources, int, TypedValue)`；helper 先让 framework 自身填好 TypedValue，再关闭原始流并返回解密/透传流。真实 AAB 构建日志确认 1 处改写，不再出现“无法同形替换”告警；`openRawResourceFd` 仍只扫描告警。
- **Sample 真机 fixture。** `MainActivity` 增加全限定名查找（`lookupfull`）和 TypedValue raw 读取（`rawtyped`）；Pixel 4 实测 `lookupfull=ok`、`raw=ok`、`rawtyped=ok`（TypedValue type=3）。
- **真实工程。** 最终 full-feature AAB 构建 5m58s；Pixel 4 universal 安装后全类 ART verify 成功，冷启动到首页 feed 863ms，无 FATAL/VerifyError/ANR。DEX flatten 为 282,680 attempted / 83,248 success / 37,637 partitioned。
- **未观察项。** 真实工程唯一的两参 raw 调用点在通用图片库的 `AssetUriFetcher` 内，当前业务路径未触发它；等价的并写/两参 helper 已由 sample 真机 fixture 验证。真实业务路径对这条通用库路径的触发仍是手工观察项。
- **测试。** 最终 509 项通过（`:plugin:test` 501 + `:resource-keep:test` 8），0 失败、14 skipped。

### P0-3 CFF（class 层）覆盖预算

目标：

- 记录并解释 `maxFlattenedMethods` 的截断；优先处理业务类，避免先到先得（或至少让截断可预期、可配置）。
- 基准真实工程的构建时间、DEX 体积、启动时间和 28 个含循环方法；再决定默认上限是否从 500 调整。
- 本项只度量 class 层 CFF；DEX 层 flatten 是独立 P0 主轴，不拿 5043 当作 DEX 目标。

验收：

- 明确写出默认上限/选取策略的理由，日志给出“候选/处理/因何跳过”。
- 真实工程在目标预算下通过；启动开销不超过 1.6.0 基线的约定阈值（建议先按实测噪声区间确定）。
- CFF 自动模式仍保留 R8 内联风险的说明，不新增无法验证的 keep 规则。

**状态（2026-12-17）：实现完成；真实 full-feature 500-method 构建通过；默认上限保持 500。**

- **选择顺序与截断。** 自动模式按 `priorityClasses` → `priorityPackages` → 含循环的非生成类 → 顶层非生成类 → 嵌套/合成类 → 生成类排序（同类按类名稳定排序），并排除插件自己生成的 `junk` / `fog` / `fogassets` 包。`maxFlattenedMethods` 限制方法数；现在 `候选` 包含 `因上限未尝试` 且单独计数，旧日志漏记的块超限/栈非空计数已补全。真实 D13 日志：目标类 6438、含循环类 454、平坦化 500、候选 38022、因上限未尝试 34741、含循环方法 93。
- **安全性。** 同一局部变量槽跨帧混用基本类型/引用类型的方法在平坦化前跳过（`局部类型冲突`，真实 128 个）；平坦化后用 ASM `BasicVerifier` 校验，失败则回退原方法（`帧校验失败`）。这两项是在新的选择顺序暴露 R8 栈映射拒绝后加入的，没有新增 keep 规则；自动模式的 R8 内联风险说明保留。
- **真实完整构建。** D13 full-feature CFF-on 500 build 通过（5m11s，无 R8 栈映射错误），字符串门禁仍为 `PASS_WITH_WARNINGS`（`inScopeLeaked=0`）。对比同配置 CFF-off 基准：AAB 95,330,532 vs 95,323,216 字节；DEX 未压缩 99,800,696 vs 99,747,888 字节；universal APK 91,532,843 vs 91,500,075 字节；CFF 任务本体约 1.3s。
- **启动。** CFF-on 500 的 5 次冷启动为 897 / 958 / 947 / 1046 / 1163 ms，中位数 958ms；CFF-off 为 957 / 915 / 1161 / 960 / 957 ms，中位数 957ms，差约 +0.1%，满足 ≤5% 阈值。该组 on 测量来自 D12；D12 与最终 D13 的 97 个平坦化类集合逐字节一致。D13 最终包随后补测 4 次冷启动（887 / 791 / 753 / 797 ms，中位数 794ms），第 5 次因无线 adb 断开未采集。
- **上限决定。** 保持默认 500。临时 CFF-only 试验显示 1000 可把含循环方法从 93 提高到 175（排除生成包后），但 1000 全量试验（当时尚未排除生成的 fog/fogassets）冷启动中位数 1144ms，明显高于 CFF-off 957ms；要调整默认上限需在生成包排除后重新复验。用户可在接受风险时显式提高。
- **测试。** `:plugin:test` 514 + `:resource-keep:test` 8 = 522，0 失败、14 skipped；新增类优先级/截断、生成包排除、循环优先、局部类型冲突与校验回退覆盖。

### P0-4 R8 / AGP 9 交互矩阵（R6）

目标：

- 实测 `-applymapping × AGP 9.1 默认 repackageclasses`。
- 实测 `optimizedResourceShrinking × 资源名/资源表改写`。
- 将相关组合加入 AGP 矩阵/CI；失败时给出明确降级/禁用策略，而不是静默跳过。

验收：

- R6 两个组合有可重复的 probe 结果并进 gate。
- 真实工程或等价大 fixture 在 AGP 9.x 下 release 构建、启动无回归。

**状态（2026-12-17）：两个组合均已实测通过；探针进入 PR/release gate；无需降级或静默跳过。**

- **`-applymapping × AGP 9.1 默认 repackageclasses`。** 在 AGP 9.1.1 上构建 AAR package；第一次 mapping 的私有方法 `r6ProbeSeed` 在第二次通过 `mappingFile` 钉成哨兵并出现在 AAR `classes.jar`；随后 app 消费该 AAR 构建，app R8 mapping 把 `RepackageProbe` 放进默认包（默认 repackageclasses 生效）。AAR 自身的显式 `-repackageclasses` 仍只作用于库构建期，没有发现与消费方 R8 的冲突。
- **`optimizedResourceShrinking × 资源名/资源表改写`。** 打开 `shrinkResources true`、`android.r8.optimizedResourceShrinking=true`、`bundleResourceObfuscate.enabled/obfuscateApk`；release APK 构建成功，`resources-mapping.txt` 中 `string/r6_keep_me` 被保留并改名，未引用的 `r6_unused` 被资源收缩移除。
- **探针。** `R6InteractionTest` 的两个测试由 `moltObfuscateAgpCompatR6Test` 执行；AGP 9.1.1/Gradle 9.3.1 与 AGP 9.3.1/Gradle 9.5.0 均通过。`moltObfuscateAgpCompatR6Test` 自身拒绝 `-PtestAgp<9.1`（避免 gate 静默跳过）；AGP < 9.1 只在普通单元测试中按版本跳过，gate 固定使用 9.1.1。
- **Gate/矩阵。** `.github/workflows/feature-probe.yml` 新增 `r6-probe` job（无 `continue-on-error`）并加入 `release-gate` 依赖；`tools/agp-compat.sh` 在 AGP 9.1+ 的矩阵行运行并报告 R6 列，`tools/agp-compat-matrix.txt` 注释同步。
- **真实工程。** AGP 9.3.1 的 full-feature 真实工程 release 构建/启动数据见 P0-3（D13 补测 4 次冷启动中位数 794ms）；R6 两个组合本身是构建级探针，未声称额外真机业务路径。
- **测试。** 全量 524 项（`:plugin:test` 516 + `:resource-keep:test` 8），0 失败、16 skipped；R6 两个测试在默认 AGP 8.13.2 的普通单测中按版本跳过，但在 `moltObfuscateAgpCompatR6Test`（AGP 9.1.1/Gradle 9.3.1 与 AGP 9.3.1/Gradle 9.5.0）中均通过。

## 4. P1：工程化与验证

### P1-1 全功能集成夹具进入 CI

把“所有 opt-in 开关同时打开”的构建从临时真实工程手工验证变成可重复的 CI 夹具：

- 断言 CFF、DEX flatten、per-site、attr、raw、junk Activity、Junk Manifest、图片校验、Baseline sync、Crashlytics mapping hook 同时存在；
- 明确断言 Junk Manifest 非空且含 `<activity>`（防止 F04 的空 Manifest 再次被误判通过）；
- 提供 APK/AAB 两个产物，并至少做启动/结构检查。

验收：全功能 fixture 在 push/PR 或 nightly 稳定运行；单项 preset 仍保留。集成夹具不能替代真实工程和真机验收。

**状态（2026-12-17）：已实现并进入 CI（nightly required + release tag gate）。**

- 新增 `full-feature` preset，在一个构建中组合 CFF、DEX flatten、per-site、attr、`res/raw` 加密（单参/两参调用点）、assetsProtect/assetsEncrypt、Junk Activity + Junk Manifest、图片 anti-detect/压缩/噪声、keep verification、Baseline sync、Crashlytics hook、组件/View 改名和资源混淆；单项 preset 未删除。
- APK 行 `F22-full-feature-apk` 与 AAB 行 `F23-full-feature-aab` 都断言 CFF 平坦化、DEX flatten 尝试/成功、per-site、两参 raw 改写、raw `MOLTRAW` 密文与明文消失、attr 改名、图片报告、非空 Junk Manifest（含 `<activity>`）、keep verification、Baseline sync，以及已有 Crashlytics 合成 mapping 任务断言；AAB 还断言 `BUNDLE-METADATA` 中的 `.prof/.profm` 和 `bundle-resource` mapping。
- 两行在 nightly 为 `required=1`；nightly job 会因此变红。release tag 另有 `full-feature-probe` job 跑同一对行，并加入 `release-gate` 的依赖。
- 探针是 build/structure 级，不声称 CI 自动启动 APK/AAB；真实工程的启动证据在本文件其他 P0 记录中保留。
- 验证：`moltObfuscateFeatureProbeTest -PmoltFeature=F22-full-feature-apk` 与 `F23-full-feature-aab` 本地通过；新增 `FeatureProbeProfilesTest.fullFeaturePresetCombinesAllAssertedSwitches` 单测。全量 525 项（`:plugin:test` 517 + `:resource-keep:test` 8），0 失败、16 skipped。

### P1-2 Compose / JNI-heavy / KMP 形态准入（既有真实工程含 Compose + JNI-heavy）

- 原计划寻找第三个工程；实际现有验证用真实工程本身就是 Compose-heavy + JNI-heavy：
  Compose BOM、activity-compose、navigation-compose、Material3，192 个源码文件出现
  `@Composable` / `setContent`；AAB 含 25 个 `.so`/ABI（2 ABI 共 50 个条目），DEX 有
  527 个 native 方法声明。Compose 与 JNI-heavy 形态因此使用该工程完成，无需另找第三个工程；
  KMP 仍未单独覆盖。
- 记录动态资源、反射、R8、lambda/嵌套类、Baseline/Crashlytics 的实际结果。
- 不把现有工程当成“全功能开关默认开启”的背书；每个结论回到产物和真机证据。

验收：工程应用插件后全功能 APK/AAB 构建、启动与指定业务路径通过；发现的 bug 回填单元/回归测试。

**状态（2026-12-17）：Compose 与 JNI-heavy 形态已完成（使用现有真实工程）；KMP 未单独覆盖。**

- 现有真实工程（含 Compose/JNI-heavy）full-feature APK/AAB 构建通过；Pixel 4 全类 ART verify
  `Success`，冷启动到首页 `Status: ok`，无 FATAL/VerifyError/ANR。
- Compose 证据：依赖含 Compose BOM / activity-compose / navigation-compose / Material3；
  源码有 192 个文件出现 `@Composable` / `setContent`；D18 构建在 Pixel 4 上进入 Categories
  页，UI 层级包含 `androidx.compose.ui.platform.ComposeView`。
- JNI-heavy 证据：AAB 有 25 个 `.so`/ABI（`arm64-v8a`/`armeabi-v7a` 共 50 个条目），
  DEX 有 527 个 `native` 方法声明；与 D15-off 基线对照，native 方法数同为 527，`.so`
  集合与内容完全一致。应用代码显式加载 native 日志库；日志有 native 播放器
  license 与 MediaCodec 播放，启动/运行日志无 UnsatisfiedLinkError/JNI crash。
- P0/P1 里的动态资源、字符串、R8/R6、Baseline 与 Crashlytics 结果均由同一真实工程覆盖；
  本轮未观察到 Compose 或 JNI 专项回归。

### P1-3 CI 稳定性与发布卫生

- 定位 F06-arsc-aab 与 AGP Smoke 的间歇失败；在本地不能复现时，保留失败日志和最小差异，不用 retry 掩盖。
- 完成 1.6.0 的 Maven Central / Portal 发布；1.7.0 发版前确认双渠道产物可解析。
- 统一版本号、CHANGELOG、README、发布说明；确保 1.7.0 的 tag/CI 流程符合既有发布规范。

**状态（2026-12-17）：版本/README/release notes 已推进；CI 偶发根因已定位并提交镜像修复；外部发布仍开放。**

- 已补齐 `plugin/CHANGELOG.md` 的 P0-1/P0-2/P0-3 与 DEX flatten 条目，并新建
  `docs/releases/1.7.0.md` 候选发布说明。**源码版本已统一到 1.7.0**（`gradle.properties`、
  plugin 默认版本、sample 插件版本、README 安装示例、ROADMAP 链接）；CHANGELOG 仍标
  `(unreleased)`、release notes 为候选稿，1.7.0 tag 尚未创建。
- **本地发布校验**：当前 `:plugin:test :resource-keep:test` 528/0/16；
  `:plugin:publishToMavenLocal -PcentralPublish` 生成 1.7.0 的 jar/sources/javadoc/POM
  （licenses/developers/scm 存在）；sample `help` 确认解析到 1.7.0；F22/F23 两个
  full-feature 探针在 1.7.0 版本下重新本地通过。sample 完整 assemble
  在配置后因外网无法下载 `com.android.tools.lint:lint-gradle:31.0.2` 失败（TLS/代理
  握手），这是依赖网络问题，不是版本解析失败；未绕过 lint 伪造构建通过。
- **Maven Central / Plugin Portal**：1.6.0 仍需外部凭据与 Portal 人工 release；1.7.0 双渠道
  产物可解析性未确认。
- **CI 偶发根因（2026-12-17）**：REST job-logs API 需要管理员权限，但失败 job 的 artifacts
  可通过公开 artifact 镜像下载（本次用 nightly.link）；从 `probe-results-F01-overlay-rename`、`probe-results-F06-arsc-aab`、
  `agp-compat-results-8.13.2` 的嵌套构建日志/test XML 中，F01、F06 与 AGP Smoke 的失败点
  完全相同：fixture 在配置阶段解析 `org.jetbrains.kotlin:kotlin-stdlib-jdk8:1.8.0`
  （`com.google.firebase:firebase-crashlytics-gradle:3.0.3` 的传递依赖）时，Maven Central
  `repo.maven.apache.org` 返回 **429 Too Many Requests**。因此不是 molt 逻辑或单行断言失败。
  TestKit 的每个 fixture 使用隔离的 Gradle user home，workflow cache 覆盖不到；既有 gate
  网络重试也不能跨过持续限流。
- 修复已写入：两个 probe workflow 顶层设置
  `MOLT_PROBE_MAVEN_MIRROR=https://maven-central.storage-download.googleapis.com/maven2/`
  （与 publish-central 同源），fixture 将其置于 google()/mavenCentral() 之前；同时移除
  feature-probe-gate 重复的 setup-gradle 步骤。断言与既有网络重试逻辑未放宽；本地用该 env
  重跑 F06 与 AGP smoke 均通过（50s/27s）。提交尚未推送，远端 CI 复验待推送后执行。
- 1.6.0 的 tag/CI 规范保持不变；1.7.0 tag 等 Maven Central/Portal 发布阻塞与 CI 镜像修复的
  远端复验后创建。

**当前外部阻塞（2026-12-17 复核）**：KMP 工程形态未单独覆盖（Compose 与 JNI-heavy 已由现有
真实工程覆盖）；1.6.0 Maven Central/Portal 发布与 1.7.0 双渠道产物校验依赖外部凭据/人工操作；
Pixel 4 登录/播放/支付已实操并留有日志/界面证据（应用私有文件日志已确认 Google 登录成功及登录成功回调；账户页顶部文案不作判据），
第二台 OnePlus Play 不完整但不再是 Pixel 4 验收阻塞。

### P1-4 移除 1.6.0 已 deprecated 的 `dexPerturb`（已完成，2026-12-17）

- 1.6.0 已明确标为 legacy；1.7.0 已移除实现代码/注入链路，只保留 deprecated 的 `dexPerturb` 开关（`enabled` 和 `intensity`）；启用时输出无效果告警，不改变产物。
- 这是 1.7.0 的 breaking change（行为不再存在），已写入 CHANGELOG。
- 验证：删除 DexPerturber 及其 DEX/AAR class 注入路径与单测；兼容开关保留。单测 497 通过；sample 构建输出兼容告警，flatprobe/flatsem 仍通过；F21-dex-perturb feature probe 断言告警并通过。

## 5. P2 / 明确不做

- **不默认化** per-site/per-replica：R4 数据表明全量随机化约增加 0.75–1.1 MB；保留 per-class 默认、per-site 显式 opt-in。
- **Full L2 substitution**：需活跃变量分析；不在 1.7.0。
- **3SAT 不透明常量**、**PNG lossless 压缩**：低收益/高风险，不占 1.7.0 主线。
- **VMP / native / RASP / 白盒**：产品边界外；不作为 1.7.0 承诺。
- **新产物通道**：四通道已足够，1.7.0 优先提高现有通道可信度。

> DEX 层 flatten 不再是“不重启”；它是 1.7.0 的 P0 主轴，见 §2。

## 6. 退出标准与建议排期

退出标准：

1. DEX flatten 的 verifier 安全模型、支持形态、覆盖/跳过统计、真机与真实工程验证完成；
2. 其余 P0 全部有可失败的反向断言和 CI/回归覆盖；
3. 真实工程 full-feature APK/AAB 在 `leakGate=fail` 下通过，剩余边界有明确报告；
4. R6 两个组合有 gate 结果；
5. Compose 与 JNI-heavy 形态随现有真实工程完成准入验证；KMP 若取得再补；
6. 单测/回归/AGP 矩阵无已知回归，1.7.0 文档/版本/发布记录同步。

建议按 6–8 周单人排期（不是承诺日期；DEX flatten 占最大块）：

| 阶段 | 内容 |
|---|---|
| 第 1 周 | DEX flatten 基线（sample + 真实工程）、类型/跳过统计、corpus；3 条 ConstantValue/typed raw 复现材料 |
| 第 2–3 周 | verifier 类型引擎；替换粗守卫；语义测试 |
| 第 4 周 | 覆盖扩展（try/catch/switch/throw 等按基线取舍）；dispatcher 重做 |
| 第 5 周 | ART/真机/真实工程性能与强度验证；CFF/R6 与 gate |
| 第 6 周 | KMP 工程（若可用）、CI 稳定性、移除 dexPerturb、文档/RC |
| 第 7–8 周 | 剩余收口、验收与 1.7.0 发布准备 |

## 7. 已确认决策（2026-12-16）

1. **DEX flatten 默认**：真机验证通过后，1.7.0 仍以 **opt-in** 形式发布。
2. **支持范围**：try/catch、switch 等能安全支持就尽量支持；按真实跳过分布排序，不预设只做某一种。
3. **覆盖目标**：接受先测真实工程候选/跳过基线，再定数字；不拿 class CFF 的 5043 充当 DEX flatten 指标。
4. **类型冲突**：采用 §2.5 的专业评估结论——`skip` 永久保留为安全兜底；用精确 verifier 分析替代粗守卫；在安全前提下通过类型归一化/结构方案提高覆盖。
5. **`dexPerturb`**：1.7.0 移除实现代码，但保留 switches/DSL 形状并 deprecated、无效果并告警。
6. **M6/发布**：1.6.0 中央仓库 Portal 发布仍需人工完成；是否作为 1.7.0 启动前置由发布窗口决定。
