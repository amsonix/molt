---
id: R1
title: 行号与 retrace 的可行方案
type: research
status: closed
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

## Resolution

**问题有两层，且比"CFF 删行号"更基础。只修一层都不够。**

### 层一（更基础）：AGP 默认就不保留行号

- `sample` 用的是 AGP 默认 `proguard-android-optimize.txt`。
- 从 R8 输出的**实际生效配置** `app/build/outputs/mapping/samsungRelease/configuration.txt` 可见，
  AGP 8.0.2 该文件里的 `-keepattributes` 只有：
  `AnnotationDefault, EnclosingMethod, InnerClasses, RuntimeVisibleAnnotations,
  RuntimeVisibleParameterAnnotations, RuntimeVisibleTypeAnnotations, Signature`
  —— **没有 `SourceFile`，没有 `LineNumberTable`**。
- 后果：`mapping.txt` 里 699 条行号区间中 **686 条原始行号是 `0:0`**（实测本仓库）。
  retrace 对这些帧直接丢行号；越界行号（如 999）会被原样输出且**不报错**。
- 所以**即使不开 CFF，release 堆栈也没有行号可还原**。

### 层二：CFF 在 class 阶段删 `LineNumberNode`

`CffClassTransformer.kt:175` 直接 `iterator.remove()`。manifest 验证：pre-R8 jar 里
`CffProbe.compute/sum` 已无 `LineNumberTable`，而同类 `<init>`、`LibraryView` 仍有。

### 修复顺序（不可颠倒）

1. **先补 `-keepattributes SourceFile,LineNumberTable`**，验证"非 CFF 类"的行号恢复。
   这一步只改配置，不改代码，风险最低，且能立刻验证 mapping 是否出现真实行号区间。
2. **再修 CFF 的 LNT 保留**，验证"被平坦化的方法"行号恢复。
   修法：`LineNumberNode` 不再无条件删除；对每个保留下来的语义边界（原指令位置）保留其行号，
   插入的 dispatcher/state 指令**复用目标块的行号**。

### DEX 阶段的铁律（对 `DexControlFlowFlattener` 直接适用）

- 只能**保留/复用** R8 已写入 DEX 的那套"压缩行号"，**不能重编号、不能改回源码行号**——
  R8 mapping 左边就是这套值。
- 插入的指令要么显式复用目标块的行号，要么**不写**（ART 会沿用上一个 position）。
  **绝不能造新行号或写 0**；否则 retrace 会静默输出错误行号，比没有行号更坏。
- dexlib2 的 `DebugWriter` 要求地址非降序，插入指令后必须重算地址并按序写。

**当前 `DexControlFlowFlattener` 完全没有处理行号**——它插入大量指令，ART 会沿用上一个
position，导致被平坦化方法的行号全部"挤"在原位置。这与上面的铁律冲突，是 flatten 接线前
必须补的一项。

### 业界参照

DexCfgObfuscator 是 **post-R8** CFF：保留输入 DEX 中已有的最小 `LineNumber`，注册 retrace
任务复用**原 R8 mapping**，不生成第二份 mapping；其 README 明确"不能凭空造缺失的源码位置"。

**验收**：构造一个会抛异常的方法，release 构建后触发崩溃，retrace 能把堆栈还原到**源码行**；
CFF 开与关两种情况都要通过。
