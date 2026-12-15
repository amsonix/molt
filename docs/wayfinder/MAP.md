---
label: wayfinder:map
title: molt 能力提升调研
---

## Destination

一份**可执行的改进清单**：覆盖字符串加密、控制流、资源与 assets、构建期工程化四个方向。
每项含依据来源、成本、风险、验收标准，拿到就能排期开工。

## Notes

**领域**：Android 构建期混淆（molt）。定位是"编译期改写 DEX/class/resources，产物即防护，
无运行时依赖"。因此反调试、RASP、VMP、native、动态加载一律不在范围内。

**硬约束**：
- 仓库是 **public**。地图与 ticket 里**不得出现**真实工程名、包名、内部路径、设备序列号。
- 调研结论必须附来源 URL；区分"一手事实"与"二手推断"。
- 一条结论若来自未经核实的个人项目，要标注可信度。

**结论汇总**：`docs/RESEARCH.zh-CN.md`（每条标了采纳/否决/待定与证据等级，是本图的单一入口）。

**既有结论（不是本图的产出，作为背景）**：
- 2026-12 两轮调研：`docs/RESEARCH-2026-12-obfuscation.zh-CN.md`
- 已实施：CFF 上限放宽 + 包覆盖 + `skipLoops` 默认 false（6f95789）；字符串密钥三段拆分（5b96dcc）；
  解密入口轮换已实现但默认关（4e2c9b8）；dex 平坦化已实现但默认关、未验证（e364e7d）
- 已知定位：与 DexGuard 差在 VMP/白盒/全量 CFF；与开源同赛道持平

## Decisions so far

- [行号与 retrace 的可行方案](tickets/R1-line-numbers-and-retrace.md)：问题**有两层**。层一更基础：AGP 默认 `proguard-android-optimize.txt` 的 `-keepattributes` **不含 `SourceFile`/`LineNumberTable`**，实测 mapping 699 条区间里 **686 条原始行号是 `0:0`**——**即使不开 CFF，release 堆栈也没有行号可还原**。层二才是 CFF 在 class 阶段删 `LineNumberNode`。修复顺序：先补 keepattributes，再修 CFF 的 LNT 保留。DEX 阶段铁律：只能复用 R8 已写入的压缩行号，插入指令必须复用目标块行号或干脆不写，**绝不能造新行号或 0**（否则 retrace 静默输出错误行号，比没有更坏）。
- [抗 DSE 不透明谓词的可行构造](tickets/R5-anti-dse-opaque-predicates.md)：**纠正前提**——molt 在 R8 之后改 DEX，R8 看不见插入的指令，L1 的问题是"被符号执行看穿"而非"被编译器删"。实测 Z3：教科书 `x(x+1)%2!=0` 仅 **0.112 s**；FLT `p=8191`（64 位）**>120 s 超时**，但 **base 若取常量则 0.0003 s 即解**；纯 hash 在论文里是 48/48 **漏报**（不是超时），起作用的是"不可建模调用"不是单向性。推荐主力 FLT，约 110–130 条指令、450–500 B/站点，**需要 4–6 个空闲寄存器**——与 flattener"只认从未被引用的寄存器"正面冲突。
- [常量分化的实现与代价](tickets/R3-constant-differentiation.md)：**默认 per-class 独立随机 key，≤5% 高价值字符串走 per-site**。实测每串增量：per-app +29 B、per-class +40~61 B、per-site +328 B。三条硬结论：per-class 若从同一 seed 派生则秘密仍是 1；**`d0..dN` 同体轮换没有实质收益**（否定 molt 已实现的 `decryptVariants`）；白盒在字符串场景性价比很差（752 KB 表 + code lifting）。R8 实测：不内联长 helper，但会把可折叠的字符串连根拔掉（只剩 816 B），且 `-keep,includecode` 被忽略。
- [明文泄露门禁的检测维度](tickets/R2-plaintext-leak-gate.md)：唯一可 fail 的是"选择集内的整值精确匹配、阈值 0"；全池匹配只做诊断；**字符统计不能当门禁**（molt 密文不可打印、URL 又故意不加密，统计恒判"未加密"）；日志计数不是证据（UP-TO-DATE 时不打印）；增量用内容哈希而非 Gradle UP-TO-DATE。暴露两个前置缺口：`static final String` 未加密、URL/路径按策略不加密。

- [CFF 加固档位](tickets/D2-cff-hardening-level.md)：**选 B——state 拆成两个 XOR share**。A（FLT 谓词）推后，因为它的真实瓶颈是寄存器配额（需要 4–6 个），不是档位选择。已实施：`stateA ^ stateB == 块号`，dispatch 处 IXOR 合并。
- [static final String 的加密策略](tickets/D4-static-final-string-coverage.md)：**选 C——明确不加密，记为已知限制**。加密它会破坏 R8 常量内联，而收益取决于真实工程里这类常量的比例（数据未测）。解阻条件：比例 < 1% 保持 C，10%+ 再评估 A/B。

## Not yet specified

- **资源与 assets 的边界**：AAB 时代的 arsc 混淆能做到哪一步、assets 加密的运行时读取完备性——
  要等"R8 9.x 与混淆的交互风险"有结论后才能问准。
- **flatten 的真机验证方案**：依赖设备可用性，属于 task 而非决策，形态待定。
- **寄存器配额**：R5 的 FLT 档要 4–6 个空闲寄存器，R3 的 per-class 方案要在类级插入密钥数据。
  现有"只认从未被引用的寄存器"策略在多处同时插入时可能都拿不到寄存器，是否引入活跃性分析待定。
- **"轮换入口"的处置**：R3 证明 `d0..dN` 同体轮换无收益。是直接删除，还是改造成 per-class
  独立 key 后再复用这套入口机制，取决于 D1 的选择。
- **跨通道覆盖的边界**：门禁要覆盖 `resources.arsc` 与 assets 到什么程度——取决于 D3 的范围选择。
- **"可刻画性"的度量**：R2 否掉了字符统计，那么是否需要另一个指标（密文重复度/长度分布）来
  描述"产物仍可被刻画"的程度，待定。

## Out of scope

- **反调试 / RASP / 反 VM**：需要改运行时行为，与"构建期可验证"定位冲突。
- **VMP / 代码虚拟化**：人年级投入，属另一个产品。
- **native 保护 / `.so` 运行时解密加载**：三方 SDK 加载路径不可控，Play 审核风险。
- **动态 DEX 加载 / 把代码藏进 assets**：审核风险与不可控的 native 崩溃。
