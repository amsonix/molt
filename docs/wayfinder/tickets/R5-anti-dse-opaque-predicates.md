---
id: R5
title: 抗 DSE 不透明谓词的可行构造
type: research
status: open
blocked_by: []
blocks: [D2]
---

## Question

现有 L1 不透明谓词是 `const/16 v,0` + `if-eqz v,:live` + 死分支的教科书形态，符号执行可秒破。
在 DEX 上能**低成本**实现哪种抗符号执行的谓词？

需要确认：
1. 候选构造：单向函数型（hash + 对数变换）、路径爆炸型、基于数值性质的恒真条件。
2. 在 DEX 字节码上的可实现性：寄存器约束、指令集限制、是否需要调用 `Math` 等。
3. 性能与体积代价：每次执行多几条指令、对启动时间的影响。
4. **会不会被 R8 优化掉**（常量折叠、死代码消除）——这是成败关键。
5. Julian/其他工具对这类谓词的检测能力。

**参考**：2025 anti-DSE opaque predicates 论文；Bi-opaque predicates (IEEE 2018)；
Collberg 1998 原始工作。

**产出要求**：给出 2–3 个可在 DEX 落地的构造，含伪代码、代价估算、抗 R8 优化措施。
