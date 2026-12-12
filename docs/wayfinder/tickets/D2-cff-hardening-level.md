---
id: D2
title: CFF 加固档位
type: grilling
status: closed
blocked_by: [R5]
blocks: []
---

## Question

控制流加固做到哪一档？现有 L1 谓词是教科书形态，state 单寄存器，单一 dispatcher。

候选（可组合）：
- A：只换更抗 DSE 的谓词
- B：A + state 双 XOR share
- C：B + 多 region dispatcher
- D：C + 支持 try/catch 方法（扩大覆盖，但风险最高）

约束：
- 每档都要能给"关闭后回到基线"的反向断言
- 运行时开销要可测（现有 CFF 对循环方法已有 ~4.7× 的担心）

**产出要求**：选定档位 + 每档的验收与回退方式。

## Resolution

**选 B：state 拆成两个 XOR share。A（FLT 谓词）推后，等寄存器配额解决。**

理由：D2 的真实瓶颈不是"选哪档"，而是**寄存器配额**。现有 flattener 用 `maxLocals` 扩两个槽位，
FLT 需要 4–6 个，在"只认从未被引用寄存器"的策略下拿不到。B 只需 2 个，与现状兼容。

已实施（提交见 git log）：
- `state` 拆成 `stateA` / `stateB`，满足 `stateA ^ stateB == 块号`；
- 每次跳转写两条 share，dispatch 处 `ILOAD A; ILOAD B; IXOR; TABLESWITCH`；
- `push` 扩到 SIPUSH（share 值超出 BIPUSH 范围）；
- 单测 13 例全过，含语义验证（正负输入）与形态验证（dispatch 前有 IXOR）。

**为什么这算提升**：单一 `state` 变量会被数据流分析直接锁定（CaDeCFF 的做法）；
拆成两条后必须同时跟踪两条链才能还原控制流。

**未做**：A（FLT 谓词）、C（多 region dispatcher）、D（try/catch 支持）。
A 的前置是寄存器配额（活跃性分析）；C/D 收益未经独立验证。
