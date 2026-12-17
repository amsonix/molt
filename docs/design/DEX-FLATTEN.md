# DEX 层控制流平坦化设计（1.7.0）

> 状态：设计草案；交付状态见 [ROADMAP](../ROADMAP.zh-CN.md) 的 1.7.0 节。
> 目标不是“把现有内部开关放出来”，而是把 post-R8 的 DEX flatten 做成**可证明安全、可解释覆盖、可验证收益**的能力。
> 安全原则：不能证明 safe 的方法保持原样；任何一步异常或不支持都逐方法回退，不产出半成品。

## 1. 目标和边界

目标：

1. 在 R8 之后对真实 DEX 方法做 class 层 CFF 看不到的平坦化（内联展开、合成方法、R8 后才成形的控制流）。
2. 用 ART/Dalvik verifier 的寄存器类型规则做前置安全判定，替换当前 narrow/wide/ref 三分类粗守卫。
3. 让 flatten 的候选、成功、跳过原因、块数和 dispatch 形态可观察；失败不影响其他方法。
4. 用真实工程和真机验证，量化它与 class 层 CFF 的增量关系和性能代价。

非目标：

- 不承诺“每个 DEX 方法都平坦化”。方法大小、寄存器、try/catch、verifier 类型、ART 版本都会限制可安全平坦化的集合。
- 不改变 `dexPerturb`/`dexControlFlow` 的 L1/L2 语义；不在本设计里做控制流加密、VMP、native、RASP。
- 不以“反编译后看起来更乱”代替语义验证；强度指标必须和语义/真机验证分开记录。

## 2. 1.6.0 起点审计（历史；1.7.0 现状见 §10）

`DexControlFlowFlattener` 已能：

- 以跳转目标和 fallthrough 切块；
- 改写无条件 `goto` 与条件跳转（taken/fall 两条 state 赋值）；
- 追加共享 if 链 dispatcher；
- 用“从未被引用”的寄存器或整体平移 2 个寄存器作为 state 寄存器；
- 支持遍历循环形态（`FlattenProbe`），并在 sample 上通过 `flatprobe=ok`/`flatsem=ok`。

关键限制（也是 1.7.0 的工作面）：

| 限制 | 当前行为 | 影响 |
|---|---|---|
| 寄存器类型 | 只按 narrow/wide/ref 分类，任何混用即跳过 | 过度跳过；仍不是 ART verifier 的完整类型格 |
| 共享 dispatcher | 所有块都能从所有块进入，label 处合并所有路径的寄存器类型 | 引用类型层次、int/float、wide 低半等都可能 Conflict |
| try/catch | 不碰 | 真实方法中 try/catch 比例高，覆盖率受损 |
| switch | 不碰 | 有状态分派的方法被跳过 |
| throw / fill-array-data / monitor | 不碰 | 保守但限制覆盖 |
| 构造器 / `<clinit>` | 不碰 | 合理，未初始化 `this`/static 类型不宜处理 |
| dispatcher | if 链 | 每块 O(块数) 条比较/跳转，代码和运行开销都高；注释中的“packed-switch”尚未兑现 |
| state 寄存器 | 只用完全未被引用的寄存器；最多扩 2 个 | 真实方法常没有空闲寄存器；需要证明扩容后的编码合法 |
| 预算 | maxBlocks=24 / maxInstructions=400 | 真实方法容易被静默跳过；没有按收益排序 |
| 入口 | 只有内部 Gradle 属性 `molt.dexControlFlow.flatten` | DSL 未暴露、不可发现、不能明确配置 |
| 测试 | 多为“危险形态不能动”的安全网 + 少量形态断言 | 语义/组合形态覆盖不足；测试注释也落后于实现 |

已知真机失败：共享 dispatcher 让生成 ChaCha helper 的 `v11` 在不同块中同时作为 int 和 wide 低半，ART 在 label 处合并成 Conflict 后抛 `VerifyError`；加生成包排除后只成功覆盖简单 `FlattenProbe`。

## 3. 核心风险模型

### 3.1 共享 dispatcher 的类型合并

当前 `goto dispatch` 和条件跳转让所有块都经过 dispatcher 再进入目标 label。ART verifier 在 label 上对所有前驱的寄存器类型做合并：

- narrow（int/float/boolean/byte/char/short）与 wide（long/double 两格）不能混用；
- 引用类型按类层次合并；不兼容的类可能变 Conflict；
- 合并后作为更具体类型使用，没有合法 `check-cast` 就是 VerifyError；
- 异常边、未初始化对象、数组 component type 都会影响类型。

因此，“当前方法里某寄存器曾以两种类型使用”不等于“合并后一定不安全”，但“全局只允许一种种类”又太保守。需要真正的 verifier 级别分析，而不是在块内做粗略标记。

### 3.2 当前寄存器的“空闲”定义

现在只使用完全未被任何指令引用的寄存器。真实方法常把寄存器用满，虽然 `DexRegisterRemapper` 可以整体平移，但：

- 平移会让原本合法的 4 位寄存器指令越界；
- 需要保证参数寄存器、宽寄存器对、range/invoke 指令、异常 handler、debug info 都一致；
- state 需要两个同类型 narrow 寄存器；扩容后还需重新进行指令合法性检查。

### 3.3 覆盖/强度的混淆

- 块数、指令数、try/catch、switch 边界、寄存器限制会把大多数真实方法挡在门外；
- 如果把强度只定义为“方法数”，可能选择容易但无业务价值的生成代码；
- 必须先收集真实工程的候选/跳过分布，再决定增加哪类支持，不以一个总数掩盖形态差异。

## 4. 建议架构

### 4.1 分阶段管线

```
DEX method
  → DexVerifierAnalyzer（前置类型/活跃性分析）
  → eligibility（安全 + 预算 + 形态）
  → block split + state/dispatcher rewrite
  → 结构/类型再校验
  → 成功（逐方法替换）或原样回退
```

任何阶段失败都返回原方法，并记录原因；不得让失败方法半改。

### 4.2 Verifier 级别类型分析

需要为 flatten 使用的最小实现：

- 类型域：undefined/conflict、int 类、float、long-low/long-high、double-low/double-high、reference（类、数组、null、未初始化对象）；
- merge：按 ART/Dalvik verifier 规则求 join；引用按类层次求共同父类/接口；无法解析则保守 conflict；
- 传输：对 `move-*`、`const-*`、字段读写、数组读写、`invoke-*`（参数/返回值）、`new-instance`、`new-array`、`filled-new-array`、`check-cast`、`instance-of`、`array-length`、`throw`/`move-exception`、`fill-array-data` 等按指令语义传播；
- 控制流：分支/fallthrough，以及 try/catch 异常边；handler 是额外入口块，正常分支仍走共享 dispatcher；
- 类层次：从全部 dex class 读取，至少区分 final/接口/数组；不能解析时不猜具体类型；
- 入口：方法参数类型 + `this` 类型；未知/未初始化状态宁可跳过。

用途：

1. 判断 flatten 后的 label 是否会出现类型 Conflict；
2. 找出真正的“死寄存器”，而不是只找“从未引用”的寄存器；
3. 决定何时需要 `check-cast`/保守跳过；
4. 给日志提供可审计的 reason。

实现建议：先写独立 `DexVerifierAnalyzer`，用合成 dex 增量和 ART 真机验证；不直接把分析逻辑塞进 flattener。分析器必须能返回每个失败点的寄存器、块、前驱类型，便于定位。

**D1 安全切片实现状态（2026-12-16）**：没有从零写类型格，而是复用 dexlib2 2.5.2 的
`MethodAnalyzer` + `ClassPath` 做类型比较：对平坦化候选，以原始方法（含扩容前寄存器编号 + 平移量）
为基准，逐条比较每个原始指令的读写寄存器集合与类型；任何读写集合错位、类型改变，或新插入的
dispatcher 读取非 narrow-integer / Conflicted 类型，整方法 skip。类型表由所有 dex 的 class 懒加载
构建（`DexMappedClassProvider`，跨 dex superclass/interface 可解析）。

真机与全类 ART verify 证明 dexlib2 对 ART 的**精确常量**、**框架引用类型层次**和 **32 位
float 字段/数组读取**不等价，因此当前生产路径仍叠加准入：无法完整解析超类/接口闭包的引用
混用、数值常量与非恒定定义混用后用于 float/wide、以及引用 float 字段/数组的方法，继续使用
保守守卫。D2 从 AGP boot classpath 补入 Android 框架类层次后，能完整解析的普通引用
类型混用改由逐指令类型比较裁决；类型族守卫则收窄到 float 字段/数组来源的方法。它还要求 state
寄存器避开方法参数和 wide 高半；dispatcher 只检查确实被原始分支引用的块（入口块 0 仅在原始分支
指向它时加入）。改写完成后还必须把 dispatcher 的入口标签重绑定到最终块入口（GOTO 起始块要指向
新插入的 state 赋值），并用 `MethodLocation` 而不是旧指令对象追踪被 dexlib2 自动加宽的分支。
D3F/D3G 历史安全口径为 83,249 个方法（共享 dispatcher 45,607 + 后继集合分组回退 37,642）；
D3I 的 D15 full-feature 为 83,321（共享 45,672 + 分区 37,649）；D3M 的 D18 full-feature
达到 91,579（共享 45,672 + 分区 45,907），并再次通过全类 ART verify 和冷启动/首屏运行。
D1 为 4,576，D2A 为 4,695，框架类层次后为 12,747，
try/catch 首版为 41,140。D2R 将没有其他分支的 switch-only 方法降为 if-eq 链，
复用正式 dispatcher/类型校验；该类方法在正常路径下使用专门放宽到 64 的块预算（普通方法仍为
24），并保留 v0/v1 做 selector 副本和 key 临时寄存器。try/catch 保留异常表并把 handler 作为额外入口块；
handler 可省略未使用的 `move-exception`。monitor 已按普通可抛错指令支持，依赖保留的异常表
维持进入/退出及异常释放路径。packed/sparse switch 保留原指令与 payload，case 边仍是直接
边（不经过 state dispatch），因此这是比普通分支更弱的一种形态；case 目标是 GOTO 时跳过。
fill-array-data 保留指令和 ArrayPayload，作为普通直线指令处理。共享 dispatcher 被类型验证
拒绝时，按分支源块的精确后继集合分组重试，避免全前驱类型合并；这使覆盖明显提高，但分区
派发是比共享 dispatcher 更弱的形态。D3M/D18 当前最大瓶颈是 read-conflict 5,410、
constant-precision 2,283、family-mix 1,848、reference-mix 530、too-many-blocks 4,021
和 no-dispatch-target 4,698；下一阶段应做精确常量/活跃性模型与剩余形态，而不是继续
放宽类型族。实现与真机数据见 §10/§11。

### 4.3 覆盖率工程

按真实工程的跳过分布排序，不要平均用力：

1. **精确类型/活跃性**：`mixed-register-kinds` 已被 D1 类型比较替换；D2K 诊断与 D2L 分组回退已消化大部分全前驱合并冲突；下一步用活跃性/常量模型处理剩余 constant-precision 10,540 与 read-conflict 5,505，并允许更合理地分配 state 寄存器。
2. **预算**：测量 maxBlocks/maxInstructions 的真实分布；缺省预算只在有证据后调整，并明确日志。
3. **try/catch**：D2 已支持（异常表、handler 入口、无 `move-exception` handler）；仅剩 handler 首指令为 GOTO 或布局不符的边界。
4. **switch**：D2N 已保留 packed/sparse switch 与 payload；case 边保持直接（不经过 state dispatch），case 目标为 GOTO 的 15 个方法仍跳过。D2R 对没有其他分支的 switch-only 方法降级为 if-eq 链，再走正常 dispatcher；该路径单独使用 64 块上限。仍有 76 个 switch-only 方法处于 no-dispatch-target（预处理不满足）。
5. **fill-array-data**：D2O 已保留指令和 ArrayPayload；它们是普通直线指令，不影响块边界。无分支的 fill-array 方法仍只会成为 single-block；有分支的方法进入正常平坦化与类型验证。
7. **monitor**：D2M 已支持常规形态（monitor-enter/exit 按可抛错指令保留，依赖异常表与同步夹具验证）；构造器/`<clinit>` 仍不碰。
8. **寄存器扩容**：评估 remapper 对大方法、宽类型对、参数和异常表的完整性；不满足就不改。

### 4.4 Dispatcher 设计

已实现（2026-12-17）：

- 用 **packed/sparse switch** 替换 if 链；按 payload code-unit 成本选择 packed 或 sparse；
- switch 候选被类型验证拒绝时，用同一 group 的 if 链重试，避免丢失分区覆盖；
- 保持标签和行号/debug item；新增 line-number、扩容 local register 与异常表测试；
- dispatcher 的 state 寄存器类型固定为 int；state 之外只使用经 verifier 分析证明安全的寄存器；
- state 编号是由 config seed 与方法身份确定的 Fisher-Yates 排列，并在 if-chain fallback 中复用。

仍待补：

- 是否加 XOR share/更强的状态编码放到正确性和覆盖稳定之后；
- 逐 block 行号的端到端测试目前覆盖到“行号保留、地址仍指向指令起点、dispatcher 无新行号”。

中期研究：

- **分区/嵌套 dispatcher**：D2L 已实现后继集合分组回退（仅在共享 dispatcher 被类型拒绝时使用，见 §10），保留了全局合并时的强度优先；更一般的有界多 region 设计仍未做。
- **typed spill**：把混合类型 live 值落入类型化存储再恢复；DEX 没有栈，实现代价和性能风险高，不优先；
- **不做** 未知的“激进重排”/字节码粉饰。

### 4.5 输出校验

- 每个方法变换后用 `MutableMethodImplementation` 重新写回 DEX，做结构/编码合法性检查；
- 生产构建先做类型分析，再变换；不要在 R8/ART 阶段才第一次发现 VerifyError；
- sample/真机阶段对齐 ART verifier 与 dex serialization 的错误报告（不能只依赖 JVM 单测）。

### 4.6 类型冲突的长期策略（专业评估结论）

共享 dispatcher 会让所有块互为前驱，ART 在 label 处合并所有路径的寄存器类型；类型冲突不是理论洁癖，而是会变成真实的 `VerifyError`。可选方案只有：忽略（不安全）、粗守卫（安全但过度跳过）、精确 verifier 分析（安全且可解释）、更复杂的结构改造（分区/嵌套 dispatcher、typed spill）。

结论：

1. **`skip` 永久保留为最终安全兜底**；不能证明 safe 的方法不做。
2. **当前 `mixed-register-kinds` 粗守卫不是长期覆盖策略**。1.7.0 用 ART verifier 级别类型/活跃性分析替换它，并按真实跳过原因提高覆盖。
3. 引用类型冲突优先评估可证明安全的 `check-cast`/公共父类归一化；根本不适合平坦化的窄/宽混合、异常路径、寄存器压力，保持跳过并如实报告。
4. 如果精确分析后类型冲突仍是主要跳过来源，再评估分区/嵌套 dispatcher；D2L 已用后继集合分组实现前驱类型保持的回退（弱于全局共享），typed spill 成本高，不作为首选。
5. 因此“跳过冲突方法”在 1.7.0 是安全策略，不是覆盖目标；0 VerifyError 优先于覆盖率。

## 5. 验证计划

### 5.1 方法 corpus（已实现 sample `StressProbe` + 拒绝形态单测）

建立独立 DEX/Java fixture，覆盖：

- 纯 int 分支/循环/多返回；
- int+float 混合、long/double 宽寄存器、窄/宽边界；
- 引用参数、字段、数组、`check-cast`、`instance-of`、`new-instance`、`new-array`；
- invoke 的参数/返回值（含 J/D/L/[）、`move-result*`、`filled-new-array`；
- `switch`（packed/sparse）、`throw`、`fill-array-data`、try/catch；
- try/catch 中抛异常的类型、多个 handler、handler 作为 join 点；
- 大方法（块数/指令数/寄存器数上界）和极端寄存器压力。

每个方法都要有“未 flatten / flatten”语义对比；拒绝形态要断言原样返回。测试不能只断言“有变化”。

### 5.2 真机/ART

- Pixel 4（Android 13/API 33）与 OnePlus（Android 16/API 36）至少两台；如果条件允许，加 API 24/30 模拟器或真机；
- sample 的 `FlattenProbe` 和扩展的 stress fixture 全部运行，检查 `flatprobe`/`flatsem` 与业务语义；
- 真实工程 full-feature APK/AAB 开启 flatten，冷启动、日志检查；安装/强制 verifier 路径；
- 若出现 `VerifyError`/`FATAL`，必须回退到最后一个安全版本并保留 DEX/方法/寄存器现场。

### 5.3 性能/强度指标

- 构建：flatten 方法数/块数/调度指令数、构建耗时变化；
- 运行：冷启动中位数、相关方法执行时间、DEX 体积；
- 反编译：jadx CFG/`if` 计数（用既有 G29 记录方式），和 class CFF 的增量；
- 重要原则：先测 class CFF 与 DEX flatten 的增量，不把两者数字混在一起。
- 2026-12-17 实测记录见 §11（真实工程 DEX 增量/构建 task/冷启动，以及 current sample 对 class CFF 的强度对照）。

## 6. API 和发布策略

- 1.7.0 暴露 DSL：`dexControlFlow.flatten`，**始终 opt-in（默认 false）**；真机验证通过后也不改默认，并保留内部属性兼容；**2026-12-17 已实现，sample `-PflattenDsl` 与内部属性路径均验证通过**；
- `enabled=false` 时 flatten 不运行；`enabled=true, flatten=true` 时先尝试 flatten，失败/不适用再按既有 L1/L2 路径处理；
- 构建日志至少输出：flattened 方法数、失败/跳过原因、块/指令上限、state 寄存器扩容次数；
- 1.7.0 发布前由真实工程数据和真机结果决定 opt-in 形态；即使验证通过，也不把 flatten 改为默认；
- 文档新增 `CONFIG` 项、性能数字、已知不支持和真实工程剩余边界；
- 需要回归测试保证 flatten 与 L1/L2 的互斥、打包流程顺序和 `dexControlFlow.enabled` 的语义不变。

## 7. 里程碑（建议）

| 阶段 | 目标 | 退出条件 |
|---|---|---|
| D0 基线（已完成） | 打开内部 flatten；sample + 真实工程统计候选/跳过/耗时 | 2026-12-16 得到独立于 class CFF 的基线，见 §9 |
| D1 类型引擎（安全第一切片） | verifier 类型/活跃性分析、冲突定位、替换粗守卫 | dexlib2 前后读写类型比较 + 跨 dex ClassPath + 保守准入守卫；真实工程 APK 冷启动/首屏与全类 ART verify 通过，安全口径 4,576 方法；运行期暴露的 dispatcher 标签循环已修复；精确常量、活跃性、AAB/第二设备仍待补（框架类层次在 D2 补齐） |
| D2 覆盖（已完成） | 按真实跳过分布支持 try/catch/switch/throw/monitor/fill-array 等 | 已支持普通 throw、try/catch、monitor、packed/sparse switch（保留直接 case 边并支持 switch-only 降级）、fill-array-data、框架/基础类层次、条件化类型族守卫、未初始化引用和后继集合分组 dispatcher 回退；真实工程 4,576→83,118（共享 45,607 + 分区派发 37,511）；剩余 constant-precision 10,540、read-conflict 5,505、too-many-blocks 4,062、no-dispatch-target 4,696 是下一目标 |
| D3 dispatcher | packed/sparse switch、state 编码、行号/异常表规则 | packed/sparse switch（含类型冲突 if-chain fallback）、方法种子 state 排列、行号/local debug item 保留与异常表测试均实现；真实工程 83,249，Pixel 4 universal 全类 ART/首页通过；最终多设备/split 回归见 D4 |
| D4 验收 | stress corpus、两台真机、真实工程 full-feature、性能/强度指标 | 1.7.0 发布门槛通过 |
| D5 发布 | DSL、文档、版本、CI | 1.7.0 可回滚发布 |

预计 D0–D4 约 5–7 周（单人），这是 1.7.0 的主线投入；其他工程项可并行但不得挤掉 D0–D4 的安全门槛。

## 8. 已确认决策（2026-12-16）

1. **opt-in**：真机验证通过后，1.7.0 仍以 opt-in 形式发布。
2. **支持范围**：try/catch、switch 等能安全支持就尽量支持；不预设只支持某一种。
3. **覆盖目标**：接受先测真实工程候选/跳过基线，再定数字。
4. **类型冲突**：采用 §4.6 的专业评估结论；`skip` 作为最终安全兜底，粗守卫必须替换。
5. **公开 stress fixture**：纳入 1.7.0 验证计划（见 §5.1），不只扩展 sample；当前公开目录
   `fixtures/dex-flatten-stress/` 提供 `StressProbe`，sample 只作为 host，差分脚本为
   `scripts/flatten-stress.sh`。

## 9. D0 基线（2026-12-16）

条件：

- 使用 D0 统计插桩的 `1.7.0-SNAPSHOT` 插件；
- sample：`-Pmolt.dexControlFlow.flatten=true`，Google release APK 构建；
- 真实工程：全功能开关 + `-Pmolt.dexControlFlow.flatten=true`，Google release APK 构建；
- 当前没有连接设备，因此本轮只有构建期基线，不做真机结论。

### sample

- `L1=540`、`L2=427`、flatten 成功 `1`。
- `DEX flatten 尝试=18 成功=1`。
- 跳过：`mixed-register-kinds=5`、`try-catch=2`。
- 失败：`no-free-register=1`、`single-block=9`。
- 结论：sample 只能验证链路，不能代表真实覆盖率；18 个尝试中 9 个是单块方法（当前实现记在 failed，语义上属于不适用）。

### 真实工程（9 个 DEX）

| 口径 | 数量 |
|---|---:|
| attempted | 282,592 |
| flattened | 3,969 |
| skipped | 149,620 |
| failed | 129,003 |

跳过原因：

| 原因 | 数量 |
|---|---:|
| `mixed-register-kinds` | 106,888 |
| `try-catch` | 28,167 |
| `throw` | 8,114 |
| `switch` | 4,573 |
| `fill-array-data` | 1,280 |
| `too-large` | 542 |
| `monitor` | 56 |

失败原因：

| 原因 | 数量 |
|---|---:|
| `single-block` | 128,034 |
| `no-free-register` | 936 |
| `exception:IllegalArgumentException:Invalid register` | 30 |
| `too-many-blocks` | 3 |

同一构建的既有控制流统计：`L1=56,033`、`L2=19,610`、`flattened=3,969`。

解读：

1. 当前原型在真实工程上能成功 flatten 3,969 个方法；以 attempted 计约 1.4%，扣除 `single-block`（不是候选）后约 2.6%。数量不是最终目标，但它证明真实工程确实存在可被 R8 后平坦化的形态。
2. 当前覆盖的第一大阻塞不是 try/catch，而是粗 `mixed-register-kinds`（106,888）；第二是 try/catch（28,167），第三是 throw（8,114）和 switch（4,573）。D1 的类型分析直接针对这一主瓶颈。
3. 30 个 `Invalid register` 发生在真实 `width`/寄存器布局上，说明宽化后的寄存器编码仍是实际风险；这支持“先做精确寄存器/类型分析，再推广”的路线。
4. `single-block=128,034` 被记为 failed，当前实现把“不适用”和“失败”混在一起；D1 先把统计语义拆开，否则成功率口径会失真。
5. 本轮真实工程 **构建通过但未做真机验证**；不得把它理解为“已证明可运行”。


## 10. D1 安全切片与 D2/D2L/D2M/D2N/D2O/D2R 覆盖（2026-12-16/17）

> 本轮结论：D1 已从“只靠 sample/单测”推进到真实工程 full-feature APK 的真机启动、首屏加载和
> 全类 ART 验证通过。D2 已纳入普通 `throw`、try/catch（保留异常表，handler 作为额外入口块）、
> 细分 `type-conflict`，补全 Android 框架类层次，并把类型族守卫收窄到真正受 dexlib2 32 位
> float 字段/数组推断缺口影响的方法；已解析的未初始化引用和基础类 Android 类层次也纳入了
> 正确模型。D2L 针对共享 dispatcher 的全前驱合并问题加入“后继集合分组 dispatcher”回退：
> 仅当共享 dispatcher 候选被类型验证拒绝时，按源块的精确后继集合分组；每组源块原本都指向
> 组内所有目标，因此不新增前驱类型合并。D2M 进一步把 monitor 纳入支持，用保留的异常表维持
> monitor 进出与异常释放。D2N 支持 packed/sparse switch，保留原指令与 payload，case 边仍是
> 直接边；只有 case 目标为 GOTO、payload 共享/布局异常时跳过。D2O 支持 fill-array-data，
> 保留指令和 ArrayPayload，作为普通直线指令。D2R 对没有其他分支的 switch-only 方法先降级
> 为 if-eq 链，再进入正式 dispatcher/类型验证；这类方法单独使用 64 块预算，普通方法仍为
> 24。D2R 安全口径 **83,118** 个方法（共享 dispatcher 45,607 + 分区派发 37,511；D1 为
> 4,576，D2A throw 为 4,695，引用层修复后为 12,747，基础类层次修复后为 38,482，try/catch
> 首版为 41,140，try/catch handler 修复后为 42,366，D2L 后为 75,107，D2M 后为 79,726，
> D2N 后为 81,027，D2O 后为 81,189），仍保持 opt-in；大部分分支仍经 state dispatch，但
> 分区派发和直接 switch 边都弱于单一共享 dispatcher。
> 中间构建曾达到约 2.4 万–4 万成功，均被 ART 找出新的 VerifyError；一次通过全类 ART
> verify 的中间构建还因 dispatcher 入口标签错误在启动时 ANR。类型验证与真实运行验证必须同时做。

### 实现

- **类型验证器**：复用 dexlib2 2.5.2 的 `MethodAnalyzer` / `ClassPath`。以原始方法（未扩容）为基准，
  用 register offset 对齐到扩容后候选，逐条比较每个原始指令的 opcode、读写寄存器集合与
  pre/post 类型；任何读写集合错位、类型改变、读取 Conflicted，或新插入的 dispatcher 读取
  非 narrow-integer，整方法 skip。
- **ART merge table 补丁**：dexlib2 的 primitive merge 与 ART 不一致（float 与运行时整数、
  long/double 两半的合并）。构建期用反射装载 ART 兼容矩阵；装不上则 fail-closed 为
  `art-merge-table`，不产出未验证候选。
- **跨 dex ClassPath 与框架类层次**：`ZipPostR8RenameProcessor` 在 flatten 开启时从全部输入
  dex 建全局 `DexMappedClassProvider`；同时用 AGP 的 `sdkComponents.bootClasspath` 建
  `AndroidFrameworkClassProvider`，只读取类头（access/superclass/interfaces），把 Android
  框架与 JDK 类挂进同一个 `ClassPath`。真实工程载入 6,230 个框架类（2 个 boot jar）。
  包括 Object/String/Class/Throwable 等基础类在内的全部框架类都使用 boot jar 的类头；
  不再让宿主 JDK 的反射层次混入 Android 不存在的接口（例如 `Constable`、`ConstantDesc`、
  `TypeDescriptor$OfField`）。每个任务把框架类数量写入 build log。
- **保守准入守卫**：数值常量与非恒定定义混用后用于 float/wide 的方法仍跳过；无法完整
  解析超类/接口闭包的引用混用仍跳过。**能完整解析的普通引用类型变化（包括未初始化引用）**
  由逐指令读写类型比较裁决；解析不了的类仍走保守 skip。
- **类型族守卫按 dexlib2 能力收窄**：dexlib2 的 `IGET`/`SGET`/`AGET` 对 32 位通用读取固定
  推断为 INTEGER，ART 却按字段/数组的声明类型处理 float。方法只要引用 float 字段或 float
  数组（方法签名、字段/方法/类型引用、调用点，或 AGET/APUT 的数组类型），就仍使用家族守卫；
  其余方法不再仅因寄存器曾跨类型族而整方法跳过，交给逐指令比较裁决。
- **D2 第一切片**：普通 `throw` 作为终端指令支持。`type-conflict` 跳过键已细分：
  `constant-precision`、`family-mix`、`reference-mix`、`base-conflict`、`register-shape`，以及
  `type-analysis:read-conflict`、`read-type-int/ref/other`、`write-type-*`、`dispatch-read`。
- **try/catch 支持**：异常 handler 作为额外的块入口，正常控制流仍走共享 dispatcher；异常入口
  直接进入 handler，handler 内的分支在改写时先设置 state 再进入 dispatcher（handler 入口本身
  不需要 state）。异常表通过 dexlib2 builder 的 label 保留；寄存器扩容只平移寄存器时，
  `flattenInternal` 先验证逐指令 code units 布局不变，再把原异常表包装到扩容实现上，布局不符
  则按 `try-catch-layout` 跳过。R8 在异常对象未使用时省略 `move-exception`，因此 handler 可以
  从任意指令开始；只有 handler 首指令是无条件 GOTO 时当前保守跳过（真实工程仅 1 个）。
  try/catch 方法现在进入正常 flatten 及类型验证流程，不再整体跳过。
- **D2K 类型冲突诊断**：把 `type-conflict:type-analysis` 落盘为 read-conflict、read-type-int/ref/
  other、write-type、dispatch-read 等子桶。D2K 只改统计不改变接受集合；D2I 口径下
  read-conflict 30,231、read-type-ref 6,208、read-type-int 657、read-type-other 95，
  说明主因是共享 dispatcher 的全前驱类型合并，而不是整数类别精度（D2J 失败后回退）。
- **monitor 支持**：移除 `MONITOR_ENTER`/`MONITOR_EXIT` 的整方法跳过。monitor 指令本身按普通
  可抛错指令处理，保留原 try/catch 异常表和 handler 入口，因此正常的 enter/exit 路径以及编译器
  生成的异常释放路径都被原样保留；类型验证仍保证 monitor 对象为合法引用。真实工程新增
  4,619 个 monitor 方法成功平坦化；sample 增加了同步块 + try/catch 夹具，并检查正常/异常
  返回后 `Thread.holdsLock(lock) == false`。剩余 monitor 方法按 no-dispatch-target、类型冲突、
  invalid-register 等常规原因继续跳过。
- **switch 支持（D2N）**：保留 packed/sparse switch 指令和 payload，不做 if 链降级。switch 的
  case 边仍是直接边，不经过 state dispatch；只有 case 目标是 GOTO 时跳过（该 GOTO 被改写后
  需要先设置 state，直接跳入会绕过赋值），共享 payload/布局异常也跳过。寄存器扩容路径会
  重新绑定 switch selector、payload 元素目标和 switch→payload 引用，并保持指令索引一一对应。
  `type-conflict` 仍由验证器逐指令检查（payload 也在 base/candidate 映射内）。真实工程原
  5,508 个 switch skip 的去向为：1,301 成功、2,085 no-dispatch-target、662 too-many-blocks、
  890 类型冲突、524 invalid-register、15 switch-goto-target、8 fill-array-data、
  23 type-analysis-failed；其中 1,301 个成功，使总成功数从 79,726 增至 81,027。switch-only
  方法因为没有任何可改写分支，仍归入 no-dispatch-target。
- **fill-array-data 支持（D2O）**：保留 FILL_ARRAY_DATA 与 ArrayPayload，作为普通直线指令，
  不产生块边界；payload 仍可为多个 fill-array 指令共享。寄存器扩容会重建 array 寄存器与
  fill-array→payload 引用。原 1,375 个 fill-array skip 的去向为：162 成功、1,070 single-block
  （本来没有任何可改写分支，仍在随后走 L1/L2）、92 类型冲突、37 invalid-register、
  7 too-many-blocks、5 type-analysis-failed、2 no-dispatch-target。因此本步净增 162。
- **switch-only 降级（D2R）**：对只含 switch（以及可能的 fill-array）而没有 GOTO/条件跳转的
  方法，先把 switch 降成 `move/from16` + `const` + `if-eq` 链：selector 复制到 v0、key 常量
  放 v1，v3/v4 留给 dispatcher（寄存器扩容 5；`usedRegisters` 会把每个操作数的高半邻居也
  标成已用，所以多留一个）。降级后的方法以自身为类型验证基准，不保留原始 switch/payload。
  这类方法使用 64 块预算；普通方法仍是 24。D2O→D2R 的 no-dispatch-target 从 6,705 降到
  4,696：2,009 个方法进入此路径，1,929 个成功、74 个类型冲突、6 个 too-many-blocks。
  新增成功全部是共享 dispatcher。仍然没有其他分支可用的 4,696 个方法继续 no-dispatch-target
  （其中 76 个 switch-only 方法不满足降级预处理）。
- **D2L 后继集合分组 dispatcher（fallback）**：共享 dispatcher 候选被
  `type-conflict:type-analysis*` 拒绝时，按分支源块的**精确后继块集合**分组重试。每个 group
  的 dispatcher 只包含该集合，组内源块只跳到自己的 group。因为同组源块原本都对组内所有目标
  有边，组内合并不产生新的前驱关系；所有 group dispatcher 的目标并集加直接 fallthrough，
  正好等于原始 CFG 的各目标前驱集合。所有分支仍改写为 state 赋值 + dispatcher（不是恢复直接
  跳转），但强度低于单一共享 dispatcher。结果用 `Ok.partitioned` 标记，统计单独计入
  `partitionedFlattened`（build log `分区派发=`）。D2L 当时 32,741 个真实工程方法走该回退，
  剩余 type-analysis 4,450（D2M 后为 36,742、D2N 后为 37,500、D2O 后为 37,511 个分区派发
  方法，见下方数据）。
- **寄存器扩容**：补齐 `const/high16`(21ih)、`const-wide/high16`(21lh)、`move/from16`(22x)、
  `invoke-polymorphic`(45cc/4rcc)、10x 等格式；任何仍带寄存器但未支持的 builder 指令
  让扩容失败，而不是静默保留旧编号。新增格式测试。
- **空闲寄存器**：修正旧 `usedRegisters` 漏掉 ThreeRegisterInstruction、方法参数和 wide 高半
  的问题；否则 state/temp 会覆盖参数或 long/double 高半。方法入口块不作为 free register
  来源。参数全量保留，宽值低半显式出现时高半也保留。
- **dispatcher 目标与入口标签**：只给确实被原始 goto/条件跳转引用的块生成 state 检查；入口块 0
  只在被原始分支指向时加入，避免通过 state 0 形成入口回边。GOTO_16/GOTO_32 一并纳入改写。所有
  分支改写完成后，dispatcher 的 GOTO 重新指向最终块入口；GOTO 起始块指向插入的 state 赋值，
  避免跳到改写后的 GOTO 形成无 state 变化的死循环。自动加宽会替换分支指令对象，因此用
  `MethodLocation` 追踪内部 branch 位置，不保存旧 BuilderInstruction 对象。
- **无类型上下文 fail-closed**：如果全局和局部 ClassPath 都构建失败，flatten 直接按
  `type-analysis-failed` 跳过并继续走 L1/L2，不再退回旧的 narrow/wide/ref 粗守卫。
- `single-block` 等不适用原因归 skip；只开 `dexControlFlow.flatten` 也会进入 DEX 改写。

### 真实工程 full-feature APK（9 个 DEX，D2R 历史安全版本；D3F 见前文 switch 条目）

条件：真实工程全功能开关 + 内部 `flatten=true`，Google release APK，Pixel 4 / Android 13。

- attempted 282,592，成功 **83,118**（共享 dispatcher 45,607 + 分区派发 37,511）；
- skip：single-block 164,066、constant-precision 10,540、read-conflict 5,505、
  no-dispatch-target 4,696、family-mix 1,841、type-analysis-failed 990、too-large 892、
  reference-mix 530、base-conflict 239、register-shape 141、switch-goto-target 15、
  read-type-ref 92、read-type-int 16、read-type-other 2、try-catch-layout 1；
- type-conflict 共 18,906：constant-precision 10,540、read-conflict 5,505、family-mix 1,841、
  reference-mix 530、base-conflict 239、register-shape 141、read-type-ref 92、read-type-int 16、
  read-type-other 2；
- failed：invalid-register 5,846、too-many-blocks 4,062；
- 控制流汇总：L1 32,670 处、L2 13,632 处；
- 本轮 full-feature APK 构建 10m，APK 91,939,916 字节（较 D2O 增加 81,920 字节）。
  其中 37,511 个方法（45.1%）是分区派发回退，强度低于共享 dispatcher；另有 1,301 个
  D2N 新成功方法保留直接 switch 边。报告覆盖时必须同时说明共享/分区和直接 switch 两个
  强弱口径。D2O→D2R 的 no-dispatch-target 减少 2,009，全部由 switch-only 降级路径处理；
  其中 1,929 个新成功都走共享 dispatcher。
- **真机与多环境验证**：D2R APK 安装和冷启动成功，Pixel 4 上出现首页 feed；设备上强制
  ART 全类 verify 无 `VerifyError`，logcat 无 ANR/FATAL。AAB build 也通过（本次 AAB 为
  282,591 attempted / 83,118 flattened / 37,511 partitioned，构建 7m14s）。D2R AAB
  universal APK 使用项目签名构建；在 Pixel 4（API 33）覆盖安装、启动到首页 feed、全类 ART
  verify 通过。另在 API 37.1 / arm64 / 16KB 页大小模拟器上安装同一 D2R universal APK，
  启动并完成全类 ART verify，无 FATAL/ANR。D2O 曾以 guest 状态 smoke 访问首页、Shorts、
  会员付费墙、AI Stories、My List、Profile，以及 Popular/New/Ranking/Anime/Categories 页；
  D2R 本轮未重复整套页面遍历。AAB split APK 也已验证：从 D2R AAB 用 bundletool 生成默认
  split 集合并安装到 Pixel 4 与 API 37.1 模拟器，实际安装集合含 base、arm64_v8a 和 xxhdpi；
  Pixel 4 冷启动到首页 feed，API 37.1 启动到通知权限提示；两者全类 ART verify 通过，无
  FATAL/ANR。第二台物理真机（OnePlus / Android 16 / API 36，4KB 页）也完成同一 D2R AAB
  split 集合的覆盖安装（base + arm64_v8a + xxxhdpi，原应用签名一致）；启动后关闭欢迎/
  签到弹窗进入首页 feed，guest 状态访问 Shorts、会员付费墙、AI Stories、My List、Profile，
  全类 ART verify 通过，无 FATAL/ANR/VerifyError。本轮自动化没有执行登录、购买和播放，
  顶部标签页也未在 D2R 重跑。用户随后在两台设备上手工操作了登录、付费、播放相关页面；
  后续 Pixel 4 日志/界面确认 Billing 付款成功、金币到账、native 播放器/MediaCodec 播放与登录流程；
  第二台 OnePlus Play 仍不完整。核对见下条。stress corpus 已补（见后文 Stress corpus 条目）。

- **用户手工业务路径核对（2026-12-17，后续日志/界面更新）**：用户在两台物理真机上手工
  操作了登录、播放、支付。后续 Pixel 4 的残留日志与当前界面补充了成功和状态证据：
  - 播放：Pixel 4 日志出现视频播放器、MediaCodec 视频解码和 AAudio 播放，另有 native
    播放器许可下载日志；两台设备的观看历史都有最近几分钟的记录。播放链路有实际
    执行证据。
  - 付费：早先 01:09–01:14 的 Billing 产品查询曾因当时无外网返回 12/6；后续 14:07
    日志出现 Google Play Billing 流程，当前 Play 界面显示“付款成功”，返回后账户页
    金币/奖励余额到账。因此确认购买流程成功；早先
    12/6 是环境问题，不作为插件或应用缺陷证据。
  - 登录：Pixel 4 14:07 日志出现 Google/Facebook 登录流程；当前设备登录态有效（登录入口
    不显示、用户 ID/余额可见；账户页顶部文案不作登录状态判据）。应用私有文件日志已确认
    Google 登录成功：14:07、14:32、14:46 均有成功记录及随后的登录成功回调。release 构建
    关闭控制台日志，这些成功记录只在应用私有文件日志，不在 logcat；登录流程已实操，不再
    列为外网阻塞项。
  - 本阶段验证过程中多次清过 logcat；更早的手工操作记录可能因此丢失。上述结论以当前
    界面、余额、观看历史和残留日志相互印证。

- **Stress corpus（2026-12-17）**：sample 新增 public `StressProbe` 夹具，覆盖 int/float/wide、
  引用/字段/数组、new/instanceof/check-cast、invoke/wide 参数、packed/sparse switch、throw、
  多 catch、try/finally、循环、fill-array-data、较大的局部变量与寄存器压力；24 个结果标签
  在 `molt-stress` 日志输出。`scripts/flatten-stress.sh` 对同一工程关闭/开启 flatten 的两个
  APK 分别安装运行并按标签比较。Pixel 4（API 33）与 API 37.1/16KB 模拟器上 24 项完全一致
  （排序输出 SHA-256 `5b4753b656d9af60481e010be9abba1b83688c885d1c06d2570a8634adda8c63`），
  stress-on APK 全类 ART verify 通过。sample flatten-on：45 attempts / 17 success / 4 partitioned；
  新增拒绝形态单测（too-large、too-many-blocks、invalid-register）及 state/line-number/debug 测试；单测总数 497。
  本轮 stress 运行时第二台 OnePlus 未连接；D2R 真机验证仍保留之前的双机记录。fixture 源码
  已拆到公开目录 `fixtures/dex-flatten-stress/`，sample 仅作为 Android host/driver。

- **D3 switch dispatcher（2026-12-17）**：每组 dispatcher 改用 packed/sparse switch（按
  payload code-unit 成本选择），默认路径进入显式自环；switch 候选被类型验证拒绝时以
  同一 group 的 if 链重试。D3 无 fallback 的真实工程：282,592 attempted / 80,406 success /
  34,799 partitioned，共享 dispatcher 仍为 45,607（仅分区回退减少 2,712）；D3F 加入
  if-chain fallback 后 282,591 / 83,249 / 37,642（比 D2R +131，共享 45,607 不变；
  type-conflict 18,906→18,818）。sample D3F 仍 45/17/4，DEX 中 flatten-on 26 packed +
  13 sparse switch（off 3 packed + 0 sparse）；24 项 StressProbe off/on 差分在 Pixel 4
  通过（SHA-256 同前）。真实工程 AAB 构建 6m19s；Pixel 4 安装 universal APK 后全类 ART
  verify 通过、冷启动 955ms 到首页 feed、无 FATAL/VerifyError/ANR。D3F 本轮未重复 AAB
  split、OnePlus 和 API 37.1 模拟器验证（D2R 时的记录仍在）；stress 的 API 37.1 差分也
  早于本次 switch 改动。

- **未采纳的后续覆盖试验（D2S/D2T）**：
  - D2S 把分区回退从 `type-conflict:type-analysis*` 扩到所有 `type-conflict*`。真实工程
    83,118→83,120（+2 成功，均为分区派发），分区派发 37,511→37,513；register-shape 141→139。
    constant-precision、read-conflict、family-mix、reference-mix 等 bucket 均无变化。收益不足以
    扩大较弱的局部 dispatcher 形态，已回退。
  - D2T 把普通方法块预算从 24 提到 48（switch-only 降级仍 64）。成功 83,118→83,275（+157），
    too-many-blocks 4,062→590，但 type-conflict 增加 3,146（constant-precision +910、
    read-conflict +1,930、family-mix +209、base-conflict +48、reference-mix +10、
    register-shape +33、read-type-int +2、read-type-ref +4），type-analysis-failed 990→1,159
    （+169），分区派发 37,511→37,661。绝大多数预算放开后的方法仍被类型验证挡住；仅 +157
    的收益不足以承担额外的复杂方法分析成本，已回退。当前默认仍为 24（switch-only 降级 64），
    分区回退仍仅用于 `type-conflict:type-analysis*`。

中间构建的教训：在加入保守准入前，D1 曾成功平坦化 24,068 和 39,697 个方法；但真机启动出现
VerifyError，后续全类 ART verify 又找出更多。这些数字不是交付口径。即使后来某次构建通过了
全类 ART verify，仍在真实启动时因 dispatcher 入口错误发生 ANR——类型验证和运行验证必须同时做。
D1 最终安全口径为 4,576；D2A 加入普通 throw 后为 4,695；补全框架类层次后为 12,747。
去掉家族守卫的对照构建达到 27,332，但全类 ART verify 发现 1 个 float 字段方法的 VerifyError；
当前版本只在 float 字段/数组来源处分保留家族守卫，随后放开已解析的未初始化引用达到 28,897。
基础类改用 Android boot 类头后，因宿主 JDK 假接口导致的 reference-mix 进一步降到 457，
安全口径达到 38,482。加入 try/catch 后首先达到 41,140；发现 R8 会省略未使用的
`move-exception`，去掉该错误限制后达到 42,366，全部通过 ART 验证。D2J 的类型精度放宽
一度达到 42,999，但被真实启动的 ART 校验拒绝，已回退；它没有改变安全交付口径。
D2K 只把 type-analysis 拆成更细的子桶，接受集合不变（42,366）。D2L 改为保留前驱类型的
后继集合分组 dispatcher，覆盖达到 75,107（其中 32,741 为分区派发回退），剩余
type-analysis 4,450；这一路径同样经过全类 ART verify 和真实启动验证。D2M 放开 monitor
后达到 79,726（共享 42,984 + 分区派发 36,742），4,619 个 monitor 方法成功；仍通过全类
ART verify 和真实启动验证。D2N 保留 packed/sparse switch 与 payload、直接 case 边，达到
81,027（共享 43,527 + 分区派发 37,500）；5,508 个原 switch 跳过中 1,301 个成功，其余进入
no-dispatch-target、类型冲突、预算失败等；全类 ART verify 与真实启动通过。D2O 保留
fill-array-data/ArrayPayload，达到 81,189（共享 43,678 + 分区派发 37,511）；1,375 个原
fill-array 跳过中 162 个成功，1,070 个没有可改写分支而成为 single-block，其余进入类型/
预算失败；全类 ART verify 与真实启动通过。D2R 将 2,009 个 switch-only 方法降为 if-eq 链
再平坦化，达到 83,118（共享 45,607 + 分区派发 37,511）；其中 1,929 个成功、74 个类型
冲突、6 个 too-many-blocks；全类 ART verify 与真实启动通过。

### 真机、全类 ART 与运行期验证发现并修复的问题

1. float 与运行时整数合并：dexlib2 把 `FLOAT+BYTE` 合成 Float，ART 需要 Conflict。通过 ART
   merge table 补丁修复；首个真机崩溃就是该类形态。
2. 寄存器扩容遗漏 `const/high16`：builder 指令被静默透传，float 常量留在旧寄存器，真机崩溃。
   现补齐格式并改为 fail-closed；同时验证器改为对原始方法 + register offset 比较，扩容错位
   会被直接拒绝。
3. state/temp 寄存器复用参数和 wide 高半：旧 free-generation 只看了部分显式操作数，导致 long
   参数被 state 覆盖。现保留全部参数、宽值高半，并覆盖 ThreeRegisterInstruction。
4. dispatcher 人为制造入口回边：所有块都进入 if 链时，入口块通过 state 0 成为可回跳目标，ART
   在入口合并参数/宽类型。现只派发真实分支目标块。
5. GOTO 起始块被 dispatch 时旧标签仍指向改写后的 GOTO，state 未设置就回到 dispatcher，形成
   死循环并导致真实启动 ANR；全类 ART 类型验证无法发现。所有分支改写完成后按最终块入口重绑
   dispatcher 标签，并增加语义解释器回归测试。dexlib2 自动加宽分支还会替换 BuilderInstruction
   对象，造成真实工程 5,709 个方法误报 “Cannot get the location…”，改用 `MethodLocation`
   追踪后消除，并增加长 dispatcher 回归测试。
6. 上述修复后仍有 ART 与 dexlib2 的常量精度差异（例如 int 常量参与 float 操作、宽寄存器
   低/高半在汇合点被重新归类）；当前仍以保守准入拒绝，而不是继续放宽到“大部分方法能过”。
   框架类层次缺失曾让引用合并只能靠粗守卫，现已通过 boot classpath 类头提供；无法完整解析
   超类/接口闭包的引用混用仍跳过，已解析的未初始化引用已交给逐指令比较。
7. dexlib2 的 `IGET`/`SGET`/`AGET` 对 32 位通用读取固定推断 INTEGER，即使字段/数组元素是
   float。去掉家族守卫的对照构建因此让一个 float 字段方法通过验证，但真实 ART verify 失败。
   现对引用 float 字段/数组的方法保留家族守卫，其余方法使用逐指令比较。
8. 基础类的类层次曾由宿主 JDK 反射提供，宿主 JDK 17 的 `String`/`Class` 会报告 `Constable`、
   `ConstantDesc`、`TypeDescriptor$OfField` 等 Android 不存在的接口；这使“完整解析超类/接口
   闭包”失败，reference-mix 被过度跳过。现包括基础类在内全部使用 boot jar 类头；真实工程
   reference-mix 30,401→457，安全口径 27,191→38,482，ART verify 通过。未初始化引用也已在
   描述符可完整解析时交由逐指令比较，不再因该标志整方法跳过。
9. 真实 R8 在异常对象未被使用时省略 `move-exception`，handler 直接从其他指令开始。最初要求
   handler 首指令必须是 `move-exception`，导致 5,333 个真实方法按 `try-catch-layout` 跳过，
   sample 的异常夹具也无法平坦化。现允许这类 handler，仅保留 handler 首指令为无条件 GOTO 的
   保守跳过；真实工程该跳过类别 5,333→1，成功 41,140→42,366。sample 的 try/catch 夹具现在
   同时经验证正常解析路径和 catch 异常路径。
10. 类型精度放宽的失败尝试（D2J，已回退）：为减少 type-analysis，曾把 dexlib2 的整数常量类别
   在 base/candidate 比较中按“同属整数族”视为兼容；单元测试与 sample 通过，真实工程的
   候选成功数从 42,366 提高到 42,999。但 APK 启动被 ART 拒绝：一个 boolean 返回方法的
   寄存器类型为 `Imprecise Constant: 127`，而 `return` 期望布尔值。说明 ART 的精确常量/
   Boolean 类型不能按粗整数族放宽。该改动已完全回退，安全口径仍为 42,366；不能把
   42,999 作为覆盖口径。后续要解决 type-analysis，必须保留前驱类型精度（dispatcher 分区/
   局部平坦化）或实现更精确的 ART 常量模型。D2K 分解了 type-analysis 子桶；D2L 用后继集合
   分组实现了前一种路线（见下一条）。
11. 分组回退（D2L）：D2K 的分桶显示 D2I 口径下 type-analysis 37,191 中 read-conflict 30,231、
   read-type-ref 6,208、read-type-int 657、read-type-other 95，主因不是整数类型精度。D2L 对
   共享 dispatcher 的类型拒绝候选，按源块的精确后继集合分组重试；同组源块都原本指向组内
   所有目标，所以不会把无关块加入目标的前驱集合。真实工程覆盖从 42,366 提高到 75,107，
   其中 32,741 是分区派发回退；剩余 type-analysis 4,450（read-conflict 4,387、read-type-ref 52、
   read-type-int 10、read-type-other 1）。全部方法通过全类 ART verify 和真实启动验证。
   代价是 43.6% 的已平坦化方法使用局部 group dispatcher，不是全局共享 dispatcher；构建从
   上一验证版的 8m26s 升到本轮 13m44s（包含失败重试，未做严格控制变量计时），APK 增大 1.0%。
12. monitor 支持（D2M）：移除 monitor 整方法跳过，把 monitor-enter/exit 当作普通可抛错指令，
   原 try/catch 异常表和 handler 保留；正常返回和异常释放 monitor 的路径不变。sample 增加
   synchronized + try/catch 夹具（正常/异常各一次，并检查 `Thread.holdsLock(lock)==false`），
   该夹具在 DEX 中保留 monitor-enter/exit 且确实被平坦化。真实工程 4,619 个方法由
   monitor 跳过转为成功（共享 42,984、分区派发 36,742，总 79,726），全类 ART verify 和
   真实启动通过；其余 monitor 方法进入 no-dispatch-target、类型冲突、invalid-register 等类别。
13. switch 支持（D2N）：保留 packed/sparse switch 和 payload，不做 if 链降级；case 边仍是
   直接边。case 目标是 GOTO 时跳过——该 GOTO 被改写后会要求先设置 state；共享 payload、布局
   异常、payload 指向数据同样跳过。`DexRegisterRemapper` 现在能重建 switch selector、payload
   元素目标与 switch→payload 引用；sample 的 `switchProbe` 保留 packed-switch（插入了
   `if-gez` 作为可平坦化的普通分支）、从 1 个寄存器扩到 3 个并成功平坦化，运行期逐个 case
   返回正确。原 5,508 个 switch skip 的去向为：1,301 成功、2,085 no-dispatch-target、
   662 too-many-blocks、890 类型冲突、524 invalid-register、15 switch-goto-target、
   8 fill-array-data、23 type-analysis-failed。switch-only 方法仍因没有可改写分支而跳过。
14. fill-array-data 支持（D2O）：保留 `FILL_ARRAY_DATA` 与 `ArrayPayload`，作为普通直线指令，
   不产生块边界；payload 可由多个指令共享，寄存器扩容时重建 array 寄存器与 payload 引用。
   1,375 个原 fill-array 跳过中只有 162 个成功；1,070 个本来没有可改写分支而成为
   single-block（继续走 L1/L2），92 个类型冲突、37 个 invalid-register、7 个 too-many-blocks、
   5 个 type-analysis-failed、2 个 no-dispatch-target。说明 fill-array 多数是直线数组初始化，
   本身没有可平坦化的控制流；这一步主要补齐形态准入语义，而不是大幅提升覆盖。
15. 发布产物/多环境验证（2026-12-16）：从 D2O AAB 构建并签名 universal APK，使用与
   release APK 相同的签名在 Pixel 4 覆盖安装成功；启动、首屏、全类 ART verify 通过。
   使用 API 37.1 / arm64 / 16KB 页大小模拟器做干净安装：启动成功，首次引导/全屏广告受
   模拟器部分网络影响，关闭广告后进入首页；全类 ART verify 通过。guest 状态访问首页、
   Shorts、会员付费墙、AI Stories、My List 和 Profile，并切换 Popular/New/Ranking/Anime/
   Categories；无 FATAL/ANR/VerifyError。这是自动化验证，没有执行登录、付费、播放；
   当时第二台物理真机、stress corpus 仍未完成（第二台真机和用户手工路径在 D2R 补齐）。
   后续 Pixel 4 日志/界面确认支付成功（Billing 流程 + 金币到账）与 Google 登录成功（应用私有文件日志中的成功记录与登录成功回调），见 D2R 业务路径核对。
16. switch-only 降级（D2R）：对只含 switch（可带 fill-array）且没有 GOTO/IF 的方法，先扩充
   寄存器 5 个（v0 selector 副本，v1 key 常量，v3/v4 留作 dispatcher；v2 被保守 used-register
   规则标成 v1 的高半邻居），将 switch 降为 `move/from16` + `const` + `if-eq` 链并删除 switch
   payload，再交给现有 dispatcher/类型验证器；该路径单独允许 64 块（普通方法仍为 24）。真实
   工程 2,009 个原 no-dispatch 方法进入该路径：1,929 成功、74 类型冲突、6 too-many-blocks；
   no-dispatch-target 从 6,705 降到 4,696，仍有 76 个 switch-only 方法不满足预处理。sample
   的 16-case switch-only 夹具在降级后成功平坦化并通过运行期语义检查；新增单测覆盖单 case
   与 16-case 的降级/预算路径。

- **Debug item 保留（D3G）**：`DexRegisterRemapper.widen` 原先重建 MMI 时不复制 debug item，
  扩容方法会静默丢失行号/local 调试信息。D3G 按原代码地址复制 line-number/local/prologue 等
  debug item，并把 local register 号随 `extra` 平移；新增的 line-number 测试同时覆盖扩容路径、
  地址有效性、重复与 dispatcher 不继承源码行号。D3G 真实构建中覆盖/ART 与 D3F 相同。

- **D3H 单空闲寄存器 switch 分配（2026-12-17）**：packed/sparse switch dispatcher 只需要
  state 寄存器，第二寄存器只在 if-chain fallback 时使用。此前即使 switch 能通过类型验证，
  也必须先找到两个空闲寄存器，只剩一个时会直接 widen（不少 widen 被 4-bit 寄存器编码拒绝）。
  现在先枚举空闲寄存器：有两个时保持原路径；只有一个时先用它尝试 switch，经过同一候选
  类型验证后才接受，需要 if-chain 时再回退到原 widen 路径。新增单测 `singleFreeRegisterUsesSwitchWithoutWidening`
  构造 7 个寄存器、仅 v6 空闲的方法，断言平坦化后寄存器数仍为 7。真实工程 D14 full-feature
  构建成功，DEX flatten 282,704 attempted / 83,246 success / 37,649 partitioned，invalid-register
  桶未见下降（D13/D14 逐 dex 统计基本一致，不声称覆盖提升）；Pixel 4 universal APK 安装后
  全类 ART verify 通过、启动 `Status: ok`（840ms）、进程存活、无 FATAL/VerifyError。

- **D3I 状态寄存器活跃性复用（2026-12-17）**：此前只有"完全未被引用"的寄存器才算空闲；
  无空闲寄存器的方法会先 widen，再被 4-bit 寄存器编码拒绝。D3I 在 `firstFree == null` 时对
  原方法做带 dexlib2 异常处理后继的活跃性数据流：候选必须不属于参数范围、所有读写类型观察
  都是 `RegisterType.INTEGER`，且在每一个会被改写的 GOTO/IF 分支点都不 live-out。只把它作为
  单寄存器 switch 的 state 尝试（仍然经过完整候选类型验证），失败则回退原 widening；
  if-chain/第二寄存器路径暂不复用活跃性候选。新增单测
  `livenessReusesDeadIntRegisterWithoutWidening` 构造 3 个寄存器且无空闲寄存器、v0 在分支后
  死亡的方法，断言不需要 widen。真实 D15 full-feature：282,705 attempted / 83,321 success /
  37,649 partitioned，invalid-register 5,848→5,773（+75 success），其他 type-conflict 桶不变；
  Pixel 4 universal APK 安装后全类 ART verify 通过、启动 `Status: ok`（835ms）、进程存活、
  无 FATAL/VerifyError。

- **D3M 分区候选的常量精度准入（2026-12-17）**：`constant-precision` guard（同一寄存器既有
  数值常量定义又有非恒定定义、随后用于 float/wide）在共享 dispatcher 上保持不变。D2L 的
  分区 dispatcher 对每个目标块只保留原始后继集合、不增加 verifier 前驱，因此分区重试时
  允许跳过这一 guard，继续由逐指令 `typeKey` 比较和真机 ART 裁决；family-mix/reference-mix
  等其余 guard 不放宽。新增 `partitionedDispatcherCanRecoverConstantPrecisionGuard` 单测
  （带 guard 的 long 局部；shared-only 仍返回 `type-conflict:constant-precision`，默认分区
  配置则成功）。真实 D18 full-feature：282,703 attempted / 91,579 success / 45,907
  partitioned（shared 45,672 不变），constant-precision 10,540→2,283，+8,258 方法全部
  为分区派发，其余 type-conflict 桶不变。Pixel 4 全类 ART verify `Success`、启动
  `Status: ok`（878ms 首测）、Compose Categories 页显示 `AndroidComposeView`、无
  FATAL/VerifyError。这是分区前驱保持的准入放宽，不是完整的 ART 常量模型；remaining
  constant-precision 2,283 仍跳过。

### 单元测试

- 当前：**528 通过 / 0 失败 / 16 skipped**（含非 DEX 测试；D3I/D3M 各新增 1 项）。
- 覆盖：ART merge table 安装与补丁；原方法↔候选的寄存器平移/读写类型比较；
  `const/high16` 扩容；21lh/22x/45cc/4rcc；空寄存器/参数/宽高半安全；dispatcher 目标过滤；
  GOTO 起始块的语义解释器回归；长 dispatcher 自动加宽回归；普通 throw 形态；try/catch 异常表
  保留、handler 起始标签及无 `move-exception` handler；共享 dispatcher 拒绝与后继集合分组
  dispatcher 接受的分界；分组回退的语义解释器回归；monitor 方法不再被整方法跳过且可通过
  类型验证；packed/sparse switch 的 selector 平移、payload 重建与可序列化；switch 方法通过
  类型验证并平坦化；case 目标为 GOTO 时的保守跳过；switch-only 方法降级为 if-eq 链后
  通过类型验证和平坦化，以及 16-case 降级路径使用 64 块预算；fill-array-data 的寄存器平移、
  payload 重建与类型验证；Android 框架类头解析；基础类使用 boot 类头；已解析/未解析引用
  混用的保守准入；已解析的未初始化引用可通过；float 数组参数保留家族守卫；跨 dex superclass 映射；
  常量精度和引用类型保守守卫；type-analysis 诊断分桶；too-large、too-many-blocks、
  invalid-register 的拒绝路径；状态寄存器活跃性复用（无空闲寄存器、分支点 dead、不 widen）。
- 临时跟踪真机失败方法的调试测试未纳入版本库。

### sample 数据（当前安全版本）

条件：sample `-Pmolt.dexControlFlow.flatten=true`，Google release APK；含新增 StressProbe。

- 关闭 flatten 对照：0 flattened（L1=571、L2=481）；DEX switch 指令 3 packed、0 sparse。
- flatten-on：L1=550、L2=467、flattened=17（分区派发=4）；DEX switch 指令 24 packed、15 sparse（含原方法自带 switch）；
- `DEX flatten 尝试=45 成功=17 分区派发=4 跳过={no-dispatch-target=2, single-block=21, too-large=1, type-conflict:constant-precision=3} 失败={invalid-register=1}`；
- build log 显示 `Android framework hierarchy classes=5282, jars=2`；
- `FlattenProbe.tryCatch` 的正常解析路径和异常 catch 路径、`monitorCatch` 的正常/异常返回
  与 monitor 释放路径、`switchProbe` 的 packed-switch 正常/default/负值路径，以及
  `fillProbe` 的 fill-array-data+ArrayPayload 数组初始化与读取路径都在 flattened 方法中验证；
  `switchOnlyProbe` 的 16-case switch-only 方法被降级并平坦化，正常 case 与 default 路径
  运行正确；
- `StressProbe` 的 24 个结果标签在关闭/开启 flatten 两次运行中完全一致（Pixel 4 与 API 37.1
  模拟器，排序 SHA-256 同上），`flatprobe=ok`、`flatsem=ok`、`stress run=ok`、无 FATAL、
  进程存活；sample 新构建全类 ART verify 通过。

### 尚缺

1. **type-conflict 仍是主要覆盖瓶颈**：D3M 后 D18 安全口径 91,579 个方法，type-conflict
   10,557；read-conflict 5,410、family-mix 1,848、constant-precision 2,283、reference-mix
   530、base-conflict 240、register-shape 139、read-type-ref 89、read-type-int 16、
   read-type-other 2。D3M 用分区前驱保持绕过 constant-precision guard，额外恢复 8,258 个
   方法，但没有实现完整的 ART 常量模型；read-conflict 5,410、family-mix 1,848 仍是主要
   后续项。D2J 也证明粗粒度整数精度放宽不可行。
2. **框架类层次的 API 版本边界**：层次来自 compileSdk 的 boot classpath；除 Pixel 4
   (API 33) 外，D2R 已在 API 37.1 / arm64 / 16KB 页大小模拟器上完成安装、启动和全类 ART
   验证，AAB universal 和 split 集合也都已完成安装/启动；第二台物理真机（OnePlus /
   Android 16 / API 36）也已完成 D2R split 安装、启动、guest 页面 smoke 和全类 ART。
   低 API（24–28）仍需验证。登录/播放/支付已在 Pixel 4 实操：Billing 付款成功、金币到账；
   播放有 native 播放器许可/MediaCodec；应用私有文件日志确认 Google 登录成功；账户页顶部文案不作判据。
   第二台 OnePlus Play 不完整，但不再是 Pixel 4 的验收阻塞。StressProbe 已在 Pixel 4 与
   API 37.1 模拟器完成 off/on 差分，第二台真机当时未连接。
3. D3I 已实现单状态寄存器的基础活跃性复用（只复用分支点 dead 的 `INTEGER` 寄存器作
   switch state）。后续 D3K 尝试把 liveness 候选用于 if-chain 双寄存器、D3L 尝试低寄存器
   优先，两者在 D16/D17 均未提高覆盖（success 83,321/83,320），已回退。D3N 针对双空闲高
   寄存器、4-bit if-chain 回退不可编码的场景，用低空闲/活跃性 pair 重试；D19 full-feature
   success 91,580（+1）、invalid-register 5,773（-1）、shared 45,672 不变，视为噪声并已回退。
   寄存器分裂、完整的 ART 常量模型仍未实现；D3M 的分区 constant-precision 例外补上了其中
   8,258 个方法。
   dispatcher 已改为 packed/sparse switch（类型验证拒绝时 if-chain fallback）并加入方法
   种子 state 排列。分区派发回退使部分方法使用局部 group dispatcher（弱于全局共享），
   另有 1,301 个方法保留直接 switch 边；XOR share/更强状态强度仍待补，需要评估强度/覆盖/
   构建时间折中；性能、CFG 与 sample 对 class CFF 的强度实测见 §11。
4. try/catch、monitor、switch、fill-array-data 已支持常规方法（真实工程按 `try-catch-layout`
   仅跳过 1 个 handler 首指令为 GOTO 的方法；switch-goto-target 15）。D2R 已将 2,009 个
   switch-only 方法降级并进入 dispatcher，其中 1,929 个成功；no-dispatch-target 4,696 仍是
   显式 skip，其中含 76 个不满足降级预处理的 switch-only 方法。无分支 fill-array 方法
   仍落入 single-block。普通 throw 已在 D2A 支持。
5. 用户已手工操作登录、付费、播放路径。Pixel 4 后续日志/界面显示：Play Billing 流程
   完成且付款成功、金币到账；播放有 native 播放器许可与 MediaCodec 证据；登录流程
   （Google/Facebook 登录）已拉起，设备登录态有效（登录入口不显示、ID/余额
   可见；账户页顶部文案不作判据，应用私有文件日志已确认 Google 登录成功）。因此不再把登录/播放/支付
   列为外网复验阻塞；第二台 OnePlus Play 仍不完整。验证期间清过 logcat，
   更早记录可能丢失；当前界面与残留日志相互印证。StressProbe 已补齐；D2O 的 guest 状态已 smoke 访问首页、
   Shorts、会员付费墙、AI Stories、My List、Profile 和顶部分类页；D2R 在第二台 Android 16
   真机上访问了底部页面，顶部标签页没有重跑。`invalid-register` 5,773 与 `too-many-blocks`
   4,021 仍是可解释的失败（D15）。
6. 全类 ART verify 目前是手工验证步骤，需要 CI 或可复现脚本；`type-conflict` 细分已进入
   构建日志。

## 11. 性能/强度实测（2026-12-17，D15–D18）

### 11.1 真实工程 full-feature（仅切换 flatten）

同一个真实工程，`-PmoltFullValidation=true`；on 额外加 `-Pmolt.dexControlFlow.flatten=true`，
其余 CFF、资源与字符串开关相同。比较 8 个 DEX 与最终产物：

| 指标 | flatten off | flatten on | Δ |
|---|---:|---:|---:|
| DEX 未压缩字节 | 90,682,684 | 94,051,024 | +3,368,340（+3.71%） |
| AAB 字节 | 92,019,922 | 95,392,883 | +3,372,961（+3.67%） |
| universal APK 字节 | 88,551,150 | 91,926,254 | +3,375,104（+3.81%） |
| 全部 DEX 指令数 | 6,208,355 | 7,947,431 | +1,739,076（+28.01%） |
| 基本块* | 1,437,160 | 2,531,398 | +1,094,238（+76.14%） |
| if/goto 分支* | 763,738 | 1,687,011 | +923,273（+120.89%） |
| packed + sparse switch | 6,615 | 176,229 | +169,614 |

`*` 由 `scripts/dex_cfg.py` 解析；该脚本暂不把 switch payload 的 case 目标计入基本块/分支，
因此 CFG 增量是下界。两边方法总数均为 328,698。

- DEX flatten 统计：282,705 attempted / 83,321 success / 37,649 partitioned；
  `invalid-register` 5,773，其他 type-conflict 桶与 D14 相同。
- 静态开销归一化：每个 flatten 成功方法平均 +20.87 指令、+13.13 块、+11.08 if/goto
  分支、+2.04 个 switch；以净 switch 增量（169,614）作为 dispatch 站点的近似计数，平均
  每个站点 +10.25 指令。
- 构建开销：Gradle `--profile` 的 `:app:moltObfuscateTransformBundleGoogleRelease` 任务
  1m38.35s（off）→ 2m11.26s（on），+32.91s（+33.5%）。两边完整 profile 构建为
  5m39.87s / 6m44.06s；R8 任务同时重跑且本身波动，因此不把完整差值全部归因于 flatten。
- 启动：Pixel 4，保留应用数据，`force-stop` 后 `am start -W` 的 TotalTime。off 两组
  fresh-install 序列中位 775ms / 774ms（n=10）；on 三组 665ms / 809ms / 793ms（n=15）。
  合并中位数 off 774.5ms、on 779ms（+4.5ms，+0.6%）；序列间方差大于差值，未观察到
  一致启动回退。on/off 都通过全类 ART verify、启动 `Status: ok`、无 FATAL/VerifyError。
- D3J 这一轮没有隔离单 dispatch 的运行期成本；方法级微基准与 D3M/D18 增量见 §11.3。

### 11.2 强度：current sample 上 class CFF vs DEX flatten

插件 1.7.0-D15、同一样本；baseline 为默认 DEX L1/L2，分别打开 class CFF（`-Pcff`）或
DEX flatten（`-PflattenDsl`）。DEX 指标来自 `dexdump`/`scripts/dex_cfg.py`，反编译指标来自
jadx `--no-res --no-debug-info`。

| 配置 | 方法数 | 指令数 | 基本块* | if/goto 分支* | jadx Java 行 | jadx `if (` | jadx `switch (` |
|---|---:|---:|---:|---:|---:|---:|---:|
| baseline DEX L1/L2 | 692 | 11,927 | 3,313 | 2,072 | 7,901 | 837 | 3 |
| + class CFF | 703 | 12,149 | 3,397 | 2,133 | 8,118 | 874 | 3 |
| + DEX flatten | 692 | 12,472 | 3,666 | 2,386 | 8,506 | 810 | 25 |

- class CFF 增量：+222 指令（+1.86%）、+84 块（+2.54%）、+61 分支（+2.94%）、+217 Java
  行、+37 个 `if (`；DEX flatten 增量：+545 指令（+4.57%）、+353 块（+10.65%）、
  +314 分支（+15.15%）、+605 Java 行、-27 个 `if (`、+22 个 `switch (`。
- class CFF 构建比 baseline 多 11 个方法，因此该增量包含 keep/R8 组成变化，不能全归因于
  CFF；两种机制的数字不相加。
- flatten 构建的 jadx 运行报告 6 个类反编译错误（rc=3；baseline/CFF 为 0），但仍产出
  102 个 Java 文件。对 switch dispatcher 而言，`if (` 计数本身不是充分强度指标，需与
  switch 数、反编译错误、CFG/Java 行一起报告。

### 11.3 D3M/D18 增量与方法级微基准

- D3M 仅放宽分区候选的 `constant-precision` guard。与 D15-on 相比，D18 full-feature：
  success 83,321→91,579，partitioned 37,649→45,907（shared 45,672 不变），
  constant-precision 10,540→2,283，其余 type-conflict 桶不变；+8,258 方法全部为分区派发。
  invalid-register 5,773→5,774、too-many-blocks 4,021（运行间噪声/不变）。
- 体积：D18 DEX 94,302,804 字节（D15-off 90,682,684，+3.99%；D15-on 94,051,024，+0.27%），
  AAB 95,772,959、universal APK 92,303,086（相对 D15-off 分别 +4.08% / +4.24%）。
- 全部 8 DEX 的指令/块/分支/switch：D18 为 8,163,509 / 2,667,681 / 1,800,589 / 198,909；
  相对 D15-off 为 +31.49% / +85.62% / +135.76% / +192,294。D3M 新增的 8,258 个方法带来
  +216,078 指令、+136,283 块、+113,578 分支、+22,680 switch，约 +26.16 指令/方法。
- Pixel 4 上 D18 全类 ART verify `Success`；启动 `Status: ok`。D18 安装后的 5 次冷启动
  TotalTime 为 685/674/690/654/694ms（中位 685ms）；不是受控的同版本 off/on 对照，不能直接
  与 D3J 的 D15 数值混比。
- 方法级微基准（sample，插件 1.7.0-D18）：`FlattenProbe.sum(6)` 与
  `FlattenProbe.classify((i&15)-8)` 各 1,000,000 次（共 2M 次方法调用）。默认 off 中位
  15ms（14/15/15/15/14），flatten-on 中位 60ms（61/60/60/60/61）；两侧累计值均为
  -3062500。绝对增量 +45ms、约 4×（+22.5ns/调用）。这是紧凑夹具上的开销，不是应用启动
  或所有方法的通用比例；也说明默认保持 opt-in 是必要的。
