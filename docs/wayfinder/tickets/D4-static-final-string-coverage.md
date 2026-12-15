---
id: D4
title: static final String 的加密策略
type: grilling
status: closed
blocked_by: []
blocks: [D3]
---

## Question

`static final String` 的 ConstantValue 目前**完全没被加密**（`ClassTransformVisitors` 没有
`visitField`），明文留在 `static_values`。要怎么处理？

难点：javac 与 R8 都会把 `static final String` **内联到使用处**。
如果只把 ConstantValue 换成密文、在 `<clinit>` 里解密赋值，使用处拿到的仍是常量折叠后的
密文而**没有解密**，行为直接错。所以这不是"补个 visitField"那么简单。

候选：
- **A**：改 ConstantValue 为密文 + `<clinit>` 解密，同时**去掉 `final`**（或加 `-keepclassmembers`
  阻止常量折叠），让使用处改为读字段。代价：破坏内联优化，字段读本身也成了线索。
- **B**：不动 class 层，改在 **R8 之后**的 dex 层处理 `static_values`：把值替换为密文，
  并把所有读该字段的指令改为"读字段 + 解密调用"。代价：dex 层改动面大。
- **C**：明确不加密，门禁把它标为"已知未覆盖"，报告里写清 claim 的 scope。
- **D**：A 与 B 的组合（class 层阻折叠、dex 层补漏）。

约束：
- 必须给出"关闭后回到基线"的反向断言
- 不能让门禁因为这个已知缺口而永久红（否则门禁会被关掉）
- 需要评估：真实工程里 `static final String` 承载敏感值的比例有多高

**产出要求**：选定路线 + 与保密声明（claim scope）的对应关系 + 验收标准。

## Resolution

**选 C：明确不加密 `static final String`，把它记为已知限制。**

理由：加密它需要同时阻止常量内联（去 `final` 或 keep），会破坏 R8 的常量折叠与体积优化；
而收益取决于"真实工程里 static final String 承载敏感值的比例"——**这个数据还没有**。
sample 里只有 1 个，不具代表性。

在数据到手之前选 A/B 属于凭感觉投入。选 C 是诚实的：不声称覆盖，也不假装没有这个缺口。

已落地：
- 字符串加密自检（`634c651`）会在命中时说明"static final String 的 ConstantValue 是已知缺口"；
- CONFIG 两版写明该限制。

**解阻条件**：在真实工程上统计 `static final String` 的比例与敏感性。
- < 1% → 保持 C，结案；
- 10%+ → 重新评估 A（改 ConstantValue + `<clinit>` 解密 + 阻止内联）或 B（R8 后 dex 层处理）。

## 后续（2026-12-14，本决策已被推翻并落地）

**C 已不成立**：竞品（DexGuard / Codename One / St3ix）都做了 ConstantValue 通道，
"内联解决不了"只对一半——调用点由 `const-string` 通道覆盖，字段初值单独处理。

最终实现放在 **class 层**（R8 之前，`StringEncryptVisitor.visitField`）：初值换密文 +
`<clinit>` 还原，没有 `<clinit>` 就新建。

中途踩的坑：第一版写进了 **post-R8 的 dex 层**，而字符串加密在 12-09 已迁到 class 层，
那个入口的 `stringConfig` 被硬写 `null`——**代码从未执行**。6 例单测全绿、探针明文也
"消失"，但那是 `const-string` 通道的功劳。详见 `docs/RESEARCH.zh-CN.md` §6.4。

现状：`CffProbe.ORPHAN_CONSTANT`（无调用点）明文 **0 次**；产物级门禁
`molt.failOnConstantValueLeak=true` 会在该通道失效时让构建失败。
