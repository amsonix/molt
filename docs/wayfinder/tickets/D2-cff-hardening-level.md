---
id: D2
title: CFF 加固档位
type: grilling
status: open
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
