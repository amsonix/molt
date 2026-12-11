---
id: R1
title: 行号与 retrace 的可行方案
type: research
status: open
blocked_by: []
blocks: [D3]
---

## Question

DEX 混淆（尤其 CFF 改写控制流）之后，如何保留**足以定位崩溃**的最小行号信息，并让 retrace
能把混淆后的堆栈还原到源码行？

需要确认：
1. class 阶段用 ASM 改写时，保留哪些 debug 信息（LineNumberTable / LocalVariableTable）
   才不会明显削弱混淆效果；哪些必须丢弃。
2. DEX 阶段（dexlib2）改写控制流时，行号如何维护——插入了大量指令后，原有行号还能否
   对应到语义边界。
3. 混淆后的 R8 mapping 是否能覆盖行号；还是必须依赖保留下来的原行号表。
4. 业界做法与代价：DexGuard、DexCfgObfuscator（"保留最小行号程序 + retrace 任务"）、
   R8 自身分别怎么做，代价多大。

**已知现状**：molt 的 CFF 在 `CffClassTransformer` 里直接 `iterator.remove()` 掉
LineNumberNode；开启 CFF 后线上崩溃堆栈没有行号，mapping 只能还原类/方法名。

**产出要求**：给出可选方案（至少 2 个），每个含实现难度、对混淆强度的影响、验证方式。
