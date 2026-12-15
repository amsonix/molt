# molt 1.7.0 规划（草案）

> 状态：建议稿，待确认优先级与排期；主题是**把 1.6 的能力收敛成可交付的 L2 工程套件**。  
> 定位不变：开放、构建期、可验证的 Android L2 混淆；不追 DexGuard/国内加固的 L3 运行时防护。  
> 基础：1.6.0 tag 已推送；Maven Central/Portal 发布流程仍需完成。1.7.0 不新增 VMP、native、RASP、白盒加密或代码虚拟化。
> 外部定位依据：[竞品刷新（2026-12-16）](COMPETITIVE-REFRESH-2026-12-16.zh-CN.md)。

## 1. 1.6.0 留给 1.7.0 的证据

2026-12-16 真实工程全功能验证（APK + AAB，Pixel 4 / Android 13 与 OnePlus / Android 16）：

| 观测 | 数值 | 对 1.7.0 的含义 |
|---|---|---|
| CFF | 500 个方法（候选 5043，达到默认上限）；28 个含循环方法 | 需要明确覆盖预算/选取策略，而不是让默认上限静默截断 |
| per-site | 9 个调用点 | per-site 已有生产路径，但不应默认全开 |
| attr | 2231 个改名 | 属性改名需要真实业务页面回归 |
| Junk Activity | 5 个 | 功能有效；需要全功能夹具防止空 Manifest 假通过 |
| 动态 `getIdentifier` | 扫描 57，保留 36，21 个无法反查类型 | 动态查找仍是真实工程兼容性边界 |
| `getIdentifier` 之外 | 1 个 `openRawResource(int, TypedValue)` 未改写；1 个 raw 文件被加密 | 需要支持或明确阻断这一类读取 |
| 字符串自检 | 6499 条已加密明文；141 条残留；3 条 ConstantValue 仍在 `static_values`；默认 `warn` | `fail` 门禁尚不能直接作为默认真相；要分类、修复三处通道失效 |
| R4 字符串重复 | 6499 distinct / 14964 次出现 / 8465 个重复条目；全部随机化约 +751–1102 KB | **不建议**下一版把 per-site/per-replica 全量默认化 |
| R8 / AGP | 18 行 AGP 矩阵中尚有 R6 未闭合 | `-applymapping × repackageclasses`、optimized resource shrinking × 资源改名需要实测 |

1.6.0 基线：454 单测 / 0 失败、73/0 回归、18 行 AGP 矩阵（6 probes）、全功能真实工程 APK/AAB 通过；这些数字只作为回归基线，不作为 1.7.0 已完成。

## 2. P0：1.7.0 必须先收敛的四件事

### P0-1 字符串门禁变成可执行的严格门禁

目标：

- 修复 3 条 ConstantValue 仍留在 `static_values` 的通道失效。
- 把“本该加密的集合内的泄漏”和“工程包外同值副本”在报告中分开；`leakGate=fail` 只对前者为真失败，后者作为可审计诊断。
- 在真实工程上用 `leakGate=fail` 构建通过；报告列出剩余项及原因，而不是只给 `warn` 数字。
- 三态（`fail`/`warn`/`off`）继续兼容；不改变已有 `stringEncrypt.key`、per-class、per-site 语义。

验收：

- sample 的真实泄漏夹具在 `fail` 下变红；空清单/干净产物在 `fail` 下保持安静。
- 真实工程 full-feature APK/AAB 在 `leakGate=fail` 下通过，报告 `constantValueStillInStaticValues=0`，`inScopeLeaked=0`。
- 1.6.0 的 141 条残留逐项归因：3 条通道失败、8 条 static_values 副本、133 条其他位置；报告中给出可见的去向。

### P0-2 动态资源查找与 typed raw 读取闭环

目标：

- 分类 21 个未反查名称：平台/三方资源与应用自有资源；应用自有资源必须在扫描阶段保留原名。
- 增加/明确 typed raw 读取支持：`openRawResource(int, TypedValue)` 改为等价的解密入口，或在检测到已加密 raw 时让构建失败并给出 `keep`/排除指引。
- 不把所有动态字符串盲目保留；继续使用 `keep.xml` 作为需要时的明确兜底。

验收：

- 全功能真实工程不存在应用自有资源未保留；剩余项全部能归类为平台/三方并有日志。
- 没有“已加密 raw + 未改写 typed 读取”的组合；真机业务路径验证 raw 读取。
- 新增 regression fixture 覆盖 `getIdentifier` 和 `TypedValue` 两种调用形态。

### P0-3 CFF 在真实工程上的覆盖预算

目标：

- 记录并解释 `maxFlattenedMethods` 的截断；优先处理业务类，避免先到先得（或至少让截断可预期、可配置）。
- 基准真实工程的构建时间、DEX 体积、启动时间和 28 个含循环方法；再决定默认上限是否从 500 调整。
- 不重启 DEX 层 flatten；不承诺全量 5043 个方法。

验收：

- 明确写出默认上限/选取策略的理由，日志给出“候选/处理/因何跳过”。
- 真实工程在目标预算下通过；启动开销不超过 1.6.0 基线的约定阈值（建议先按实测噪声区间确定）。
- CFF 自动模式仍保留 R8 内联风险的说明，不新增无法验证的 keep 规则。

### P0-4 R8 / AGP 9 交互矩阵（R6）

目标：

- 实测 `-applymapping × AGP 9.1 默认 repackageclasses`。
- 实测 `optimizedResourceShrinking × 资源名/资源表改写`。
- 将相关组合加入 AGP 矩阵/CI；失败时给出明确降级/禁用策略，而不是静默跳过。

验收：

- R6 两个组合有可重复的 probe 结果并进 gate。
- 真实工程或等价大 fixture 在 AGP 9.x 下 release 构建、启动无回归。

## 3. P1：工程化与验证

### P1-1 全功能集成夹具进入 CI

把“所有 opt-in 开关同时打开”的构建从临时真实工程手工验证变成可重复的 CI 夹具：

- 断言 CFF、per-site、attr、raw、junk Activity、Junk Manifest、图片校验、Baseline sync、Crashlytics mapping hook 同时存在；
- 明确断言 Junk Manifest 非空且含 `<activity>`（防止 F04 的空 Manifest 再次被误判通过）；
- 提供 APK/AAB 两个产物，并至少做启动/结构检查。

验收：全功能 fixture 在 push/PR 或 nightly 稳定运行；单项 preset 仍保留。集成夹具不能替代真实工程和真机验收。

### P1-2 第三个真实工程（Compose，优先）

- 目标是 Compose / JNI-heavy / KMP 形态中的至少一种，优先 Compose；按 `ROADMAP` 五条准入条件执行。
- 记录动态资源、反射、R8、lambda/嵌套类、Baseline/Crashlytics 的实际结果。
- 不把第三工程当成“全功能开关默认开启”的背书；每个结论回到产物和真机证据。

验收：工程应用插件后全功能 APK/AAB 构建、启动与指定业务路径通过；发现的 bug 回填单元/回归测试。

### P1-3 CI 稳定性与发布卫生

- 定位 F06-arsc-aab 与 AGP Smoke 的间歇失败；在本地不能复现时，保留失败日志和最小差异，不用 retry 掩盖。
- 完成 1.6.0 的 Maven Central / Portal 发布；1.7.0 发版前确认双渠道产物可解析。
- 统一版本号、CHANGELOG、README、发布说明；确保 1.7.0 的 tag/CI 流程符合既有发布规范。

### P1-4 移除 1.6.0 已 deprecated 的 `dexPerturb`

- 1.6.0 已明确标为 legacy；1.7.0 移除 DSL 与实现，保留迁移说明。
- 这是 1.7.0 的 breaking change，需要写入升级注意和 CHANGELOG。

## 4. P2 / 明确不做

- **不默认化** per-site/per-replica：R4 数据表明全量随机化约增加 0.75–1.1 MB；保留 per-class 默认、per-site 显式 opt-in。
- **Full L2 substitution**：需活跃变量分析；不在 1.7.0。
- **DEX 层 flatten**：继续 shelved；共享 dispatcher 的 ART 类型/生命周期风险未解。
- **3SAT 不透明常量**、**PNG lossless 压缩**：低收益/高风险，不占 1.7.0 主线。
- **VMP / native / RASP / 白盒**：产品边界外；不作为 1.7.0 承诺。
- **新产物通道**：四通道已足够，1.7.0 优先提高现有通道可信度。

## 5. 退出标准与建议排期

退出标准：

1. 四个 P0 全部有可失败的反向断言和 CI/回归覆盖；
2. 真实工程 full-feature APK/AAB 在 `leakGate=fail` 下通过，剩余边界有明确报告；
3. R6 两个组合有 gate 结果；
4. 第三个工程（若取得）完成准入验证；
5. 单测/回归/AGP 矩阵无已知回归，1.7.0 文档/版本/发布记录同步。

建议按 4–5 周单人排期（不是承诺日期）：

| 阶段 | 内容 |
|---|---|
| 第 1 周 | 收集 21 个资源名/3 条 ConstantValue/typed raw 的复现材料；确定 strict gate 口径；R6 两个 probe |
| 第 2 周 | 字符串门禁 + 动态/raw 修复；全功能 CI fixture |
| 第 3 周 | CFF 预算/性能测试；R6 与 AGP 矩阵接入 |
| 第 4 周 | 第三个工程；CI 稳定性；移除 dexPerturb |
| 第 5 周 | 文档、验收、RC、1.7.0 发布准备 |

## 6. 需要确认的决策

1. **`leakGate` 默认**：1.7.0 仍保持 `warn` 默认，只把 `fail` 做成真实工程可用路径；还是改为默认 `fail`？
2. **CFF 默认上限**：维持 500 并把选取策略做对，还是提高上限（以真实工程基准决定）？
3. **第三个工程**：是否有可用的 Compose/JNI-heavy 工程？没有的话是否以现有真实工程的 Compose 页面子集代替？
4. **移除 `dexPerturb`**：确认在 1.7.0 移除（1.6.0 已给一个版本的迁移期）？
5. **M6/发布**：1.6.0 的中央仓库 Portal 发布何时由人工完成？它是否作为 1.7.0 启动的前置？
