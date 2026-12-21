# DEX 层控制流平坦化设计（1.7.0）

English: [DEX-FLATTEN.md](DEX-FLATTEN.md)

> 状态：已实现，并在 1.7.0 作为 opt-in 能力公开；发布状态见 [ROADMAP](../ROADMAP.zh-CN.md)。
> 本文保存设计、安全模型、验证与已测限制。验收条目见 [ACCEPTANCE](../ACCEPTANCE.zh-CN.md)；
> 当前数字见 [1.7.0 发布说明](../releases/1.7.0.zh-CN.md)。

## 1. 目标、非目标与发布定位

**目标**

1. 在 R8 之后平坦化 DEX 方法，处理 class 层 CFF 已经看不到的控制流：内联展开与合成方法。
2. 先建立安全边界再改写：寄存器类型与类层次处理必须遵循 ART/Dalvik verifier 规则，
   而不是 narrow/wide/reference 的粗分类。
3. 每次构建都输出候选数、成功数、跳过原因、块数与 dispatcher 形态；一个方法出错不得影响其他方法。
4. 在真实工程与真机上分别测量覆盖、运行行为、产物体积与反编译强度。

**非目标**

- 不保证每个 DEX 方法都能平坦化。方法大小、寄存器压力、try/catch、verifier 类型与 ART 行为
  都可能让方法不适合平坦化。
- 不替代 class 层 CFF；两者处于不同阶段，分别选择。
- 不做控制流加密、VMP、native 保护、RASP、反调试或运行时解包。
- 不承诺产物“不可读”。输出形态指标不能代替语义与真机验证。

**发布定位。** 公开开关是
`dexControlFlow { enabled.set(true); flatten.set(true) }`；两个开关默认都是 `false`。
内部 Gradle 属性 `-Pmolt.dexControlFlow.flatten=true` 仍作为 CI 覆盖保留。flatten 在 R8 后阶段
先于既有 L1/L2 改写执行。flatten 与 L1/L2 互斥：flatten 成功时该方法不再套用 L1/L2；
flatten 跳过时方法保持 flatten 前状态，仍可进入 L1/L2。失败的 flatten 绝不留下半改写方法。

**管线**

```text
DEX method
  -> 类型/classpath 分析与候选准入
  -> 基本块切分 + state/dispatcher 改写
  -> 结构与类型再校验
  -> 替换方法，或保留原方法并记录原因
```

实现包括 `DexControlFlowFlattener`、`DexFlattenTypeVerifier`、`DexRegisterRemapper`、
跨 DEX 的 `DexMappedClassProvider` 与 `AndroidFrameworkClassProvider`。

## 2. 安全模型

### 2.1 共享 dispatcher 为什么需要 verifier 级分析

所有分支都经过一个 dispatcher 后，每个块都可能成为每个目标的入口。ART 在 label 处合并
所有前驱的寄存器类型：

- narrow（int/boolean/byte/char/short）与 wide（long/double，两格）不能混用；
- 引用类型沿类层次合并，不相关的类可能变成 `Conflict`；
- 合并结果被当作更具体类型使用时，需要合法的 `check-cast`；
- 异常边、未初始化对象与数组组件类型都会影响合并。

只判断“这个寄存器曾经以两种类型使用”既不够（合并取决于每个 label 的前驱），
又太粗（会拒绝很多安全方法）。

### 2.2 Verifier 级类型检查

生产路径使用 dexlib2 的 `MethodAnalyzer`/`ClassPath`，并安装 ART 兼容的 merge table：

- 以原始方法为基准，用寄存器 offset 对齐扩容后的候选；对每条原始指令检查读写寄存器集合及其
  pre/post 类型。任何集合错位、类型变化、读取 Conflicted 类型，或生成的 dispatcher 指令读取
  非 int 的 state/temp，整方法拒绝；
- classpath 覆盖全部输入 DEX 以及 Android boot-class 类头。使用当前 `compileSdk` 的父类/接口，
  而不是宿主 JDK 的层次，避免带入 Android 不存在的接口；
- 如果 ART merge table 无法安装，或 classpath 完全无法构建，方法按 fail-closed 拒绝
  （`art-merge-table` / `type-analysis-failed`），不会退回粗守卫。

在 dexlib2 推断与 ART 不一致的地方，保留保守守卫：

- **constant-precision**：同一寄存器既接收数值常量又接收非恒定定义，随后用于 float/wide。
  共享 dispatcher 保留该守卫；D3M 的分区回退（见 §3.2）可放宽，因为该路径保留每个目标原有的
  前驱集合；
- **family-mix**：方法触及 float 字段或 float 数组。dexlib2 的 `IGET`/`SGET`/`AGET` 对这类
  32 位读取仍推断为 INTEGER，ART 则按字段/数组声明类型处理。§2.5 的精确族分析现在先做判断：
  候选方法所有读取处都是单族时，跳过这条一刀切拒绝；
- **reference-mix**：引用层次无法完整解析，或源类型无法从可用 classpath 闭合。

能完整解析的普通与未初始化引用混用交由逐指令比较裁决；verifier 不允许对无法解析的类做猜测。

### 2.3 寄存器分配

- switch dispatcher 需要 1 个 state 寄存器；if 链还需要第 2 个临时寄存器。flattener 先找真正
  空闲的寄存器，排除方法参数和 live 宽值的高半。没有空闲寄存器时尝试扩 2 个；switch-only 降级
  路径单独使用扩 5 个的形式。
- 只有能重建所有受影响指令与异常/debug 记录时，`DexRegisterRemapper` 才平移寄存器。
  做不到就跳过该方法（`invalid-register`），不做半扩容。扩容点默认在最低位；若低位平移会把
  4 位编码的操作数（12x/11n/22c/22t/35c/45cc）推出 v15，则从「全部窄编码操作数的最高寄存器 + 1」
  起向上搜索第一个安全插入点（不超过参数区起点），使这些操作数的编号保持不变。插入点不得
  切开 register range 或宽值的两半，否则继续向上找；直到参数区起点仍无安全点时按失败回退。
- 地址与行号保留。line number、local 等 debug item 随寄存器平移一起复制；dispatcher 指令不会
  继承任意源码行。dexlib2 自动加宽会替换分支指令对象，因此分支位置用 `MethodLocation` 追踪。
- D3I 在没有空闲寄存器时，可用活跃性已死的 `INTEGER` 寄存器作 switch dispatcher 的唯一 state：
  它必须在参数范围外、读写类型都只有 INTEGER，并且在所有被改写分支点都非 live-out；之后仍需
  完整类型验证。if 链的第二个寄存器不会用这种方式取得。
- state 编号是按配置 seed 与方法身份生成、互不相同的随机 15 位 key（可存入 `const/16`），不再是 0..n-1 的排列。switch selector 为 int；
  其他临时寄存器由 verifier 选择。

### 2.4 Fail-closed 规则与原因码

任何异常路径都不得留下半改写方法。主要原因族：

- **type-conflict**，子原因包括 constant-precision、read-conflict、family-mix、reference-mix、
  base-conflict、register-shape、read-type-int/ref/other、dispatch-read；
- **结构/预算**：invalid-register、too-many-blocks、too-large、no-dispatch-target、single-block、
  try-catch-layout、switch-goto-target、type-analysis-failed、art-merge-table。

`single-block` 等不适用形态记为 skip，不是方法失败；只有真正的改写错误才记为失败。
给定 seed 与输入时，候选选择是确定性的。

### 2.5 精确类型/常量模型（设计，未实现）

当前的逐指令比较复用了 dexlib2 的推断，它在三处比 ART 粗：

1. 32 位 float 字段/数组读取被推断为 INTEGER；
2. 合并会丢失引用类型（`REFERENCE` 不带描述符）；
3. 常量精度没有建模（ART 区分精确常量与普通 INTEGER）。

拟议的分析（仍然只做 fail-closed 准入）：

- 在方法 CFG 上做一次前向数据流，状态是每个寄存器的族位集
  `{int, float, wide-lo, wide-hi, ref}`，引用另带可能的类型集合；
- 传输函数用指令自身的引用信息修正推断：`iget`/`sget` 按字段描述符、`aget` 按数组元素类型、
  `move-result` 按匹配 `invoke` 的返回类型；float 存储读取记为 float 而不是 int；
- 合并取并集；任何读取处族位集大于 1、或引用公共父类无法解析时拒绝；
- 只有该分析在所有读取处都给出单一族、并且全类 ART verify 通过时，才允许放宽现有保守守卫。

未决问题：ART 精确常量对 float/wide 使用的影响；未初始化引用与异常边的交互；
类层次缺失时的保守边界；以及如何用 sample 与 full-feature 语料证明收益。

实现状态（2026-12-18）：`DexFamilyAnalysis` 已实现族位集传播、float 存储读取修正，以及
引用描述符集合 + `invoke-*` 接收者的可赋值性检查（数组、接口、无法解析的类保守不报）。
常量切片（2026-12-20）也实现了常量传播格 `bottom < constant < non-constant`。用它放宽
`constant-precision` 守卫在 the real project 上只增加 42 个方法，且真机出现
`ar4.p`: register v2 has type Integer but expected Float 的 VerifyError，因此该放宽已回退：
ART 在 float 使用点要求 FLOAT，普通 INTEGER 并不可接受，模型必须同时建模 int/float 合并，
而不只是常量性。
随后按 ART 源码实现精确的 float 使用点检查。`reg_type.h` 里
`IsFloatTypes(kind) = kind == kFloat || IsConstant(kind)`，而
`AssignabilityFrom(kFloat, rhs)` 要求 rhs 是 float 类型：因此 float 使用点接受 FLOAT
或**任意常量种类**，非恒定 INTEGER 会被硬性拒绝。第一版把“两个不同常量的合并”当成非恒定，
多拒了 217 个方法；改为 `CONST_ANY`（ART 合并不同常量后仍是常量种类）后，the real project 成功
92,262（仅比基线少 2），真机启动正常、全类 ART verify 返回 Success，该检查保留。
接收者检查曾接入类型验证做 A/B：the real project release（9 个 dex 合计）上它拒绝 13,393 个候选；
关闭后平坦化 91,665 个方法（开启时 81,411），且关闭检查的 APK 在 Pixel 4 上通过全类 ART verify。
ART 接受这些合并，说明该规则目前过度拒绝，**已回退、未接入准入**。基于族位集的保守
守卫放宽同样未接入：需要能更贴近 ART 合并语义的模型。

## 3. 改写与支持的形态

### 3.1 字节码形态

| 形态 | 行为 |
|---|---|
| 无条件 GOTO 与条件分支 | 改写为 state 赋值加 dispatcher 入口；只给真正的分支目标块加 state 检查 |
| `throw` | 作为终端指令支持 |
| try/catch、try/finally | 保留异常表；handler 是额外入口块，handler 内分支先设置 state 再进 dispatcher。R8 可能省略未使用的 `move-exception`，这类 handler 支持；handler 首指令为无条件 GOTO 时保守跳过 |
| `monitor-enter` / `monitor-exit` | 按普通可抛错指令处理；保留的异常表维持正常退出与异常释放路径 |
| packed/sparse `switch` | 保留指令与 payload；case 边仍是直接边（弱于 state 派发）。case 目标是 GOTO 时跳过，因为该块现在需要先设置 state。寄存器扩容会重建 selector、payload 目标与 switch→payload 引用 |
| switch-only 方法 | 只有 switch、没有其他分支的方法降级为 `move/from16` + `const` + `if-eq` 链，扩 5 个寄存器后走正常 dispatcher/verifier；该路径块预算 64，普通方法为 24。扩容同样优先低位；窄编码越界时在不超过 v14 的插入点扩容（`if-eq` 是 22t，selector/key 只能用 v0–v15） |
| `fill-array-data` | 保留指令与 `ArrayPayload`，作为直线指令处理；多指令共享的 payload 在寄存器扩容时重新绑定 |
| 构造器与 `<clinit>` | 不处理；未初始化的 `this`/静态状态不值得冒险 |

普通方法的预算为 24 块、400 条指令；switch-only 降级把块预算提高到 64。
`too-many-blocks` 与 `too-large` 会明确报告，不静默截断。

### 3.2 Dispatcher 形态及相对强度

从强到弱：

1. **共享 switch dispatcher**：所有分支经同一个 packed/sparse switch；目标数 ≥4 时拆成两个
   region，每个 region 只含目标集的一半（可证伪指标：单 region 最大目标数 ≤ `ceil(N/2)`），
   因此单个 region 入口的前驱集合比整组更小；若仍因读取处类型冲突被拒，会在目标数 ≤8 时
   重试“每个目标一个 region”，此时每个入口恰好只有该目标原来的前驱；
2. **共享 if 链 dispatcher**：语义相同，当类型验证拒绝 switch 候选或 switch payload 处理不可用时
   回退到 if 链；
3. **分区 dispatcher 回退**：共享候选被类型验证拒绝时，按源块的精确后继集合分组。每组的 dispatcher
   只包含该集合；分组不增加原 CFG 之外的前驱关系。分支仍使用 state 赋值 + dispatcher，
   但 dispatcher 是局部的，强度低于单一共享 dispatcher；
4. **直接 switch case 边**：支持的 switch 方法保留直接 case 边，弱于 state 派发；
5. **本层之外**：保留原控制流的方法。

D2L 引入了分区回退。D3F 按 payload code-unit 成本选择 packed 或 sparse switch；同一组内如果
switch 候选被拒绝，则用 if 链重试。state 编号采用 method seed 生成的随机 key，扩容后重新绑定标签。

当前安全口径在数量上由较弱的分区形态主导：D18 的 91,579 个成功方法中，45,907 个（50.1%）
使用分区派发，45,672 个使用共享 dispatcher。报告覆盖时必须同时给出这两个数字，不能合并成
一个“已平坦化方法数”。

### 3.3 State 编码与输出校验

- state 赋值/加载使用整数寄存器；switch dispatcher 使用 XOR share（两个寄存器，`state ^ share`
  才等于块号），默认自环回到 switch 而不是 XOR。更强的动态 state 编码仍未实现。
- 所有扩容与分支改写完成后，label 会重新绑定到最终块入口。只有原始分支确实指向的入口块
  才会被派发，避免人造的 dispatcher 入口回边。GOTO 起始块必须指向插入的 state 赋值。
- 每个改写方法通过 `MutableMethodImplementation` 写回，并再次校验。每个候选在改写前后都由
  类型 verifier 检查。设备上的全类 ART 验证（`compile -m verify -f`）是最终运行门禁，
  也能发现静态检查看不到的失败。

## 4. 当前覆盖

**D18 真实工程 full-feature**（打开所有 opt-in 能力，APK/AAB；2026-12-17）：

| 计数 | 数值 |
|---|---:|
| attempted | 282,703 |
| flattened | **91,579** |
| 共享 dispatcher | 45,672 |
| 分区 dispatcher | 45,907 |
| type-conflict 合计 | 10,557 |
| — read-conflict | 5,410 |
| — family-mix | 1,848 |
| — constant-precision | 2,283 |
| — reference-mix | 530 |
| — base-conflict | 240 |
| — register-shape | 139 |
| — read-type-ref / int / other | 89 / 16 / 2 |
| invalid-register | 5,774 |
| too-many-blocks | 4,021 |
| no-dispatch-target | 4,698 |

D3M 只对分区候选放宽 constant-precision 守卫，恢复 8,258 个方法；共享派发保持 45,672，
constant-precision 从 10,540 降到 2,283。新增的 8,258 个成功全部使用分区派发。这是基于前驱
集合保持的准入放宽，不是完整的 ART 常量模型。剩余跳过集中在 read-conflict（5,410）、
family-mix（1,848）与 invalid-register（5,774）。

**2026-12-19 复跑（最终代码，含扩容插入点与多 region dispatcher；the real project Google release，9 dex）：**
282,678 尝试 / 91,663 成功（共享 45,807 + 分区 45,856）；跳过 181,524（single-block 164,375、
read-conflict 5,374、no-dispatch-target 4,726、constant-precision 2,283、family-mix 1,849…）；
失败 9,491（too-many-blocks 5,736、no-free-register 2,928、invalid-register 约 830）。
相对 D18：成功 +84，invalid-register 下降约 85%，但块预算与寄存器耗尽成为新的主因。

接入精确族守卫后（2026-12-19，同一工程）：成功 92,264、分区 42,279、family-mix 1,109；
Pixel 4 安装启动正常，20 秒内无 VerifyError/Rejecting class，全类 ART verify 返回 Success。

**sample 与 stress 夹具。** 当前 sample：45 次尝试、17 个成功、4 个分区派发；其中有一个
16-case switch-only 降级夹具运行正确。公开的 `fixtures/dex-flatten-stress/` 中 `StressProbe`
覆盖 int/float/wide 混用、引用、字段、数组、new/instanceof/check-cast、invoke、switch、throw、
多 catch、try/finally、循环与 fill-array-data。其排序输出在 Pixel 4（API 33）与 API 37.1 /
16KB 页模拟器上关闭/开启 flatten 一致。真实工程 full-feature 才是覆盖基线，不是这个小样本。

覆盖进展（选定检查点）：D0 3,969 → D1 4,576 → D2R 83,118 → D3F 83,249 →
D3I 83,321 → D3M 91,579。D1/D2 历史见 §7；不支持或不安全的形态从不计入交付能力。

## 5. 验证

- **单测/TestKit：** 当前 **563 项，0 失败，16 skipped**（2026-12-21）。覆盖类型 verifier 的
  merge 测试、ART merge-table 安装、寄存器扩容格式、dispatcher 标签与行号、try/catch/monitor/
  switch/fill-array 形态、生成类排除、跳过原因计数、字节/指令/寄存器上限回归，以及 stress 夹具
  驱动。门禁见 [ACCEPTANCE](../ACCEPTANCE.zh-CN.md)。
- **覆盖失败语料：** `scripts/flatten_report.py` 从构建日志聚合 `DEX flatten 尝试/成功/跳过/失败` 各桶，并校验 `成功 + 跳过 + 失败 == 尝试`。2026-12-18 对 D18 日志：282,703 尝试 / 91,579 成功；跳过 181,329（single-block 164,170、read-conflict 5,410、no-dispatch-target 4,698、constant-precision 2,283、family-mix 1,848…）；失败 9,795（invalid-register 5,774 = v16 4,307 + v17 1,467、too-many-blocks 4,021）。脚本自带 `--self-test`。
- **语义 stress 夹具：** `StressProbe` 的 24 个标签必须在关闭/开启时一致；第二台设备与
  16KB 页模拟器也参与验证。它补充而不是替代真实工程。
- **sample release 集成：** 2026-12-18 用 `-PflattenDsl`（AGP 8.0.2）构建
  `assembleGoogleRelease`：46 次尝试 / 20 成功 / 分区 6；跳过 no-dispatch-target 2、
  single-block 21、too-large 1、constant-precision 1；失败 too-many-blocks 1。APK 正常产出，
  未上真机。
- **Pixel 4 真机（2026-12-18，API 33）：** 上述 sample release（全部 opt-in 功能开启）安装并
  启动正常；`molt-acceptance` 探针（`flatprobe=ok`、`flatsem=ok`、`cff*`、`lookup=ok`、
  `const=ok` 等）与 `molt-stress` 压力夹具（try/catch、switch、wide、引用、循环、
  fill-array）全部输出正确；`cmd package compile -m verify -f` 返回 Success，logcat 无
  FATAL/VerifyError。`shape=false` 来自 sample 的代码形态探针，其 `@Marker` 运行时注解值
  未出现在 dex 中（推断为 R8 优化移除），与 DEX flatten / CFF 无关。
- **Pixel 4 语义差分（2026-12-18）：** `scripts/flatten-stress.sh` 对同一 sample 的
  flatten 关/开 APK 各跑一次 StressProbe：24 条结果完全一致（排序后 SHA-256 相同）。
- **真实工程与 ART：** 在 D2R/D3M 各检查点，full-feature APK/AAB 在可用时安装到 Pixel 4
  （Android 13/API 33）、OnePlus（Android 16/API 36）和 API 37.1/16KB 页模拟器上验证；
  D18 的最终验证在 Pixel 4，全类 ART 验证与冷启动通过，无 FATAL/VerifyError/ANR。
  各阶段设备数、AAB split 检查、手工登录/播放/支付检查与发布阻塞见发布说明与 ACCEPTANCE。
- **CI：** F22/F23 full-feature 探针在构建/结构层断言 opt-in 组合可构建；这不替代真实工程与
  真机运行。release gate 复用同一份 feature-probe 证据。
- **回归策略：** 修改 verifier 守卫、寄存器分配、classpath 或 dispatcher 形态时，必须同时有单测、
  stress 关闭/开启等价性、真实 full-feature 构建与全类 ART 验证，才计入覆盖。

## 6. 性能与体积

D18 相对同一真实 full-feature 工程的 flatten-off：

| 指标 | 变化 |
|---|---:|
| 未压缩 DEX 字节 | +3.99%（94,302,804 vs 90,682,684） |
| AAB 字节 | +4.08% |
| universal APK 字节 | +4.24% |
| 全部 8 个 DEX 的指令数 | +31.49% |
| 基本块 | +85.62% |
| if/goto 分支 | +135.76% |
| packed+sparse switch 指令 | +192,294 |
| 平坦化方法 | 91,579 |

D15（83,321 个方法）的 Gradle `--profile` 中，transform 任务为 1m38.35s → 2m11.26s（+33.5%）；
完整 profile 构建为 5m39.87s → 6m44.06s，但 R8 同时重跑，包含其自身波动。D15 冷启动中位为
off 774.5ms（n=10）与 on 779ms（n=15）；序列间方差大于差值。D18 的 685ms 中位（n=5）不是
受控的 off/on 对照。所有运行都通过全类 ART 验证。

sample D18 中，`sum` 与 `classify` 各 1,000,000 次调用（2M 次）在 flatten-off 中位 15ms、
flatten-on 中位 60ms，累计值一致——这是紧凑夹具上的约 4×，不是应用启动或所有方法的通用比例。
sample 上 class CFF 与 DEX flatten 的强度对照还会改变 jadx 输出，并有 6 个类反编译错误，
因此必须同时报告指令、块、分支、Java 行、`if` 计数、switch 计数与反编译错误。这些成本是
1.7.0 默认保持 opt-in 的原因。

## 7. 决策、被否决的工作与实现历史

**决策**

- **opt-in。** 该能力随 DSL 开关发布；即使真机验证通过，默认仍为 false。内部属性保留给 CI。
- **安全先于覆盖。** 不能证明安全的方法保持原样。`skip` 是永久兜底；任何覆盖目标都不能凌驾于
  `VerifyError` 之上。
- **谓词/类型冲突处理。** 使用 ART 兼容的 verifier 分析、跨 DEX 与 Android boot-class 类头，并在
  回退到分区派发时保留每个目标的前驱集合；不做粗粒度整数族精度放宽。
- **必须报告 dispatcher 强度。** 共享、分区与直接 switch 形态不等价；构建日志与每份总结都报告
  分区计数。
- **只使用能证明安全的状态寄存器。** D3I 的活跃性复用仅限分支点 dead、类型为 `INTEGER` 的
  寄存器，且只用于单个 switch state。

**被否决或回退的实验**

| 实验 | 结果 | 决定 |
|---|---|---|
| D2J：把所有整数常量视为同一族 | 42,366→42,999 成功，但 ART 拒绝一个 boolean 返回方法（`Imprecise Constant: 127`）；已回退 | 保留精确常量比较 |
| D2S：所有 type-conflict 都使用分区回退 | +2 成功；更弱的派发形态面积扩大 | 已回退 |
| D2T：普通块预算 24→48 | +157 成功，但 +3,146 type-conflict，复杂度不值 | 已回退；switch-only 路径保留 64 |
| D3K/D3L：if 链 pair 的活跃性 / 低寄存器优先 | 没有覆盖收益（83,321 / 83,320） | 已回退 |
| D3N：低空闲寄存器 pair 回退 | 91,580（+1，视为噪声） | 已回退 |
| typed spill / 激进块重排 | 成本与风险高，收益未验证 | 不采用 |
| XOR share | 已实现：双寄存器 state，`state ^ share` 选择块；sample 真机验证通过 | 更强动态 state 编码仍延后 |

**选定实现检查点**

| 检查点 | 结果 |
|---|---:|
| D0 基线（2026-12-16） | 282,592 次尝试中 3,969 成功 |
| D1 安全切片 | 4,576 |
| D2A 普通 throw | 4,695 |
| 框架类头 | 12,747 |
| 已解析引用与类型族守卫收窄 | 27,191 → 28,897 |
| Android boot 类头与 try/catch | 38,482 → 42,366 |
| D2L 分区 dispatcher | 75,107 |
| D2M monitor | 79,726 |
| D2N switch | 81,027 |
| D2O fill-array-data | 81,189 |
| D2R switch-only 降级 | 83,118 |
| D3F switch dispatcher + if 链回退 | 83,249 |
| D3I 活跃性复用 state 寄存器 | 83,321 |
| D3M 分区 constant-precision 放宽 | 91,579 |

一些中间构建达到约 2.4 万–4 万成功，但被 ART 验证拒绝；一次通过全类 ART 的中间构建仍因
dispatcher 入口标签错误在启动时 ANR。这些数字从未计入交付能力。教训是：类型验证与实际启动
验证缺一不可，任何覆盖结论都必须保留形态（共享/分区/直接 switch）与设备证据。

## 8. 已知限制与后续工作

- **类型覆盖：** ART 精确常量模型仍未实现。read-conflict、family-mix、invalid-register 与块预算
  跳过仍在；D3M 的分区 constant-precision 恢复不是通用模型。
- **Dispatcher 强度：** state 已改为 XOR share；分区 dispatcher 仍占相当比例，部分方法保留
  直接 switch 边。更强的动态 state 编码仍未实现。
- **寄存器压力：** 没有寄存器溢出；if 链活跃性/第二寄存器路径与低寄存器 pair 实验没有带来
  有用的覆盖。
- **环境：** 最近受控矩阵没有覆盖低 API（24–28）与第二台设备的 stress 复测。真实工程的全类 ART
  验证仍是手工步骤，不是脚本化 CI 门禁。
- **形态：** Compose 与 JNI-heavy 工程已单独验证；dynamic-feature 与 KMP 形态仍需各自验证。
- **明确不做：** VMP、native 运行时保护、RASP、反调试、运行时 `.so` 解密，以及激进字节码
  重排/粉饰。

当前未决工作是：在不削弱 fail-closed 保证的前提下改进精确类型/常量模型与 dispatcher 强度，
并把全类 ART 验证步骤自动化。
