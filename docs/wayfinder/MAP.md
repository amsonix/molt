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

**既有结论（不是本图的产出，作为背景）**：
- 2026-12 两轮调研：`docs/RESEARCH-2026-12-obfuscation.md`
- 已实施：CFF 上限放宽 + 包覆盖 + `skipLoops` 默认 false（6f95789）；字符串密钥三段拆分（5b96dcc）；
  解密入口轮换已实现但默认关（4e2c9b8）；dex 平坦化已实现但默认关、未验证（e364e7d）
- 已知定位：与 DexGuard 差在 VMP/白盒/全量 CFF；与开源同赛道持平

## Decisions so far

- [常量分化的实现与代价](tickets/R3-constant-differentiation.md)：**默认 per-class 独立随机 key，≤5% 高价值字符串走 per-site**。实测每串增量：per-app +29 B、per-class +40~61 B、per-site +328 B。三条硬结论：per-class 若从同一 seed 派生则秘密仍是 1；**`d0..dN` 同体轮换没有实质收益**（否定 molt 已实现的 `decryptVariants`）；白盒在字符串场景性价比很差（752 KB 表 + code lifting）。R8 实测：不内联长 helper，但会把可折叠的字符串连根拔掉（只剩 816 B），且 `-keep,includecode` 被忽略。
- [明文泄露门禁的检测维度](tickets/R2-plaintext-leak-gate.md)：唯一可 fail 的是"选择集内的整值精确匹配、阈值 0"；全池匹配只做诊断；**字符统计不能当门禁**（molt 密文不可打印、URL 又故意不加密，统计恒判"未加密"）；日志计数不是证据（UP-TO-DATE 时不打印）；增量用内容哈希而非 Gradle UP-TO-DATE。暴露两个前置缺口：`static final String` 未加密、URL/路径按策略不加密。

## Not yet specified

- **资源与 assets 的边界**：AAB 时代的 arsc 混淆能做到哪一步、assets 加密的运行时读取完备性——
  要等"R8 9.x 与混淆的交互风险"有结论后才能问准。
- **flatten 的真机验证方案**：依赖设备可用性，属于 task 而非决策，形态待定。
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
