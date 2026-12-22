# molt 混淆能力调研汇总（2026-12）

> 中文 | English: [RESEARCH.md](RESEARCH.md)

> 这是调研结论的**唯一汇总**；决策票结论并入 §10。原首轮调研与两份竞品报告已并入本文件
> （§8/§9；原始来源链接集中在 §11）。
>
> 每条结论都标了**使用状态**（采纳 / 否决 / 待定）与**证据等级**：
> 【实测】本机或本仓库跑出来的、【文档】官方文档/源码明确写的、【论文】一手论文、
> 【二手】转述或厂商口径、【推断】我的分析未验证、【待核】来源未逐字核对。

## 0. 状态总表

| # | 结论 | 状态 | 等级 |
|---|---|---|---|
| 1 | AGP 默认 `proguard-android-optimize.txt` **不保留 `SourceFile`/`LineNumberTable`** | **采纳** | 【实测】 |
| 2 | 因此 `mapping.txt` 里绝大多数行号区间是 `0:0`（本仓库 686/699） | **采纳** | 【实测】 |
| 3 | CFF 在 class 阶段删 `LineNumberNode`，是行号丢失的第二层原因 | **采纳** | 【实测】 |
| 4 | DEX 阶段只能复用 R8 已写入的压缩行号，不能重编号、不能造 0 | **采纳** | 【文档】 |
| 5 | 门禁唯一可 fail 的判定 = 选择集内**整值精确匹配**，阈值 0 | **采纳** | 【文档】+【推断】 |
| 6 | 全池匹配只能做诊断，做 fail 必误报 | **采纳** | 【文档】 |
| 7 | **字符统计不能做门禁**（对 molt 恒判"未加密"） | **否决** | 【实测】+【推断】 |
| 8 | 日志计数不是证据（UP-TO-DATE 时不打印） | **采纳** | 【文档】 |
| 9 | `static final String` 完全没被加密（无 `visitField`） | **已解决**（12-14，见 §6.4：class 层 ConstantValue 通道 + 门禁） | 【实测】 |
| 10 | 加密粒度：per-class 独立随机 key 优于现状 per-app | **已实施**（12-15，见 §6.8） | 【实测】 |
| 11 | `d0..dN` 同体轮换没有实质收益 | **否决** | 【推断】 |
| 12 | 全量 per-site（+328 B/串）不划算 | **否决** | 【实测】 |
| 13 | 白盒 T-box 在字符串场景性价比差（752 KB 表 + code lifting） | **否决** | 【论文】+【二手】 |
| 14 | per-replica（3–10 副本；R4 数据已获得） | **待定（未排期）** | 【待核】 |
| 15 | R8 会把可折叠的字符串连根拔掉（只剩 816 B） | **采纳** | 【实测】 |
| 16 | `-keep,includecode` 被 R8 9.2.4 忽略 | **采纳** | 【实测】 |
| 17 | L1 不透明谓词是"常量条件"，DSE 0.112 s 秒解 | **采纳** | 【实测】 |
| 18 | post-R8 注入的谓词**不会**被 R8 删除 | **采纳** | 【文档】+【推断】 |
| 19 | FLT（`p=8191`, 64 位）让求解器 >120 s 超时 | **待定** | 【实测】 |
| 20 | hash/单向函数型谓词是**漏报**而非超时，不构成硬度 | **否决** | 【论文】+【实测】 |
| 21 | CaDeCFF 用数据流分析锁定 state 变量 | **采纳** | 【论文】 |
| 22 | 双 XOR share / 多 region dispatcher | **部分实施**（双 XOR share 已做，D2；多 region 待定） | 【二手】 |
| 23 | VMP / native / RASP / 反调试 / 动态加载 | **否决** | 【文档】 |
| 24 | LLM 驱动 CFF 去混淆正在出现 | **采纳** | 【论文】 |
| 25 | 最终产物应重解析校验（寄存器/分支/payload/handler/try range） | **已实施**（12-15：`DexStructureVerifier`，见 §6.1） | 【文档】 |
| 26 | AGP 9.0 `optimized resource shrinking` / 9.1 `repackageclasses` 与 molt 的交互 | **已验证**（`R6InteractionTest`，AGP 9.1.1 / 9.3.1） | 【实测】 |
| 27 | 公开证据不支持"商业工具普遍做 post-R8 DEX 平坦化"（class 层 CFF 才是被证据支持的路径） | **采纳**（§8.1） | 【文档】+【论文】 |
| 28 | 白盒不是字面量加密的缺失门槛（DexGuard 无白盒字符串加密证据；更高门槛是 native/动态加载） | **采纳**（§8.2） | 【文档】+【二手】 |
| 29 | 旧实现的默认 `seed` = `applicationId.hashCode()`、`deriveKey` 4×16-bit → 密钥可从包名推导 | **已解决**（12-15，见 §6.8） | 【实测】 |
| 30 | 字符串加密自检三态 + 报告 + 证据复用 | **已实施**（12-15：`leakGate` / `string-gate-report.txt`） | 【文档】 |
| 31 | retrace 辅助任务（复用 AGP 自带 R8 Retrace） | **已实施**（12-15：`retrace<Variant>DexStackTrace`） | 【实测】 |
| 32 | per-site key 选择（`stringEncrypt.perSitePatterns`） | **已实施**（12-15） | 【实测】 |

---

## 1. 行号与 retrace（R1）

### 1.1 【采纳】AGP 默认就不保留行号

从 R8 输出的**实际生效配置** `configuration.txt` 可见，AGP 8.0.2 的
`proguard-android-optimize.txt` 里 `-keepattributes` 只有：

```
AnnotationDefault, EnclosingMethod, InnerClasses,
RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations,
RuntimeVisibleTypeAnnotations, Signature
```

**没有 `SourceFile`，没有 `LineNumberTable`。**

实测本仓库 release 的 `mapping.txt`：699 条行号区间里 **686 条原始行号是 `0:0`**。

→ **即使不开 CFF，release 堆栈也没有行号可还原。** 这与"CFF 删了行号"是两个独立问题。

**落地**：给用户生成/建议 `-keepattributes SourceFile,LineNumberTable`，并在文档里说明理由。
这是本次调研里**唯一"用户现在就在承受、修复成本极低、且不需要真机验证"**的缺陷。

### 1.2 【采纳】CFF 删除行号是第二层原因

`CffClassTransformer.kt:175` 无条件 `iterator.remove()` 掉 `LineNumberNode`。
manifest 验证：pre-R8 jar 里被平坦化的方法已无 `LineNumberTable`，同类未平坦化的仍有。

**落地**：修 CFF 时保留语义边界上的行号；插入的 dispatcher/state 指令复用目标块行号。

### 1.3 【采纳】DEX 阶段的铁律

- 只能保留/复用 R8 已写入 DEX 的**压缩行号**，不能重编号、不能改回源码行号（R8 mapping
  左边就是这套值）。
- 插入的指令要么复用目标块行号，要么**不写**（ART 沿用上一个 position）。
  **绝不能造新行号或写 0**——否则 retrace 静默输出错误行号，比没有行号更坏。
- dexlib2 `DebugWriter` 要求地址非降序，插入后必须重算并按序写。

**直接影响**：`DexControlFlowFlattener` 目前**完全没有处理行号**，它插入大量指令会让行号
全部"挤"在原位置。这是 flatten 接线前必须补的一项。

### 1.4 【采纳】工业界参照

DexCfgObfuscator 走 **post-R8** 路线：保留输入 DEX 已有的最小 `LineNumber`，注册 retrace 任务
**复用原 R8 mapping**，不生成第二份 mapping；README 明确"不能凭空造缺失的源码位置"。

---

## 2. 明文泄露门禁（R2）

### 2.1 【采纳】唯一可 fail 的判定

以**变换自己的选择集**为基准，在最终 APK/AAB 的所有 `classes*.dex` 上做整值精确匹配，
命中数阈值 = **0**。按使用点定位（`const-string` 操作数 / `static_values` / 注解 / call-site）。

### 2.2 【采纳】全池匹配只做诊断

DEX 字符串池同时装类型描述符、成员名、`source_file`、debug 参数名、注解名与值、static 初值、
call-site 名——按"池里是否有这个值"判定**必然误报**。DexCfgObfuscator 也是这么分的。

### 2.3 【否决】字符统计不能做门禁

上一轮调研曾建议用"URL / 路径 / 单词 / base64 比例"做门禁维度。**这条被推翻**：

- molt 的 `shouldEncrypt` 明确跳过含 `/` 的字符串（`StringEncryption.kt:237`），URL 与路径
  本来就**故意不加密**，所以 triage 的"URL = 0"天然不成立；
- molt 密文是**非可打印 UTF-16**，triage 的 `[\x20-\x7e]{5,}` 窗口**采不到密文**，
  只会采到故意留下的明文，于是结论恒为"未加密"。

→ 字符统计只能做取证分诊，**不能当门禁指标**。

### 2.4 【采纳】日志计数不是证据

`encrypted=N` 只说明改动条数；而且该 task 有 `@OutputFile`，**UP-TO-DATE 时日志根本不打印**。

### 2.5 【采纳】失败语义要分层

| 语义 | 适用 |
|---|---|
| fail | site-scoped 精确命中、覆盖不全、证据缺失/解析失败（fail closed） |
| warn/report | 全池匹配、`resources.arsc` 与未命中清单的 assets、统计指标 |

逃生阀 `gate=fail\|warn\|off` 必须**显式**；warn 时报告写 `PASS_WITH_WARNINGS`，发布脚本检查该字段。

### 2.6 【采纳】增量按内容哈希，不靠 Gradle UP-TO-DATE

gate task 每次跑，key = `SHA256(排序后的各 dex 哈希 + 配置摘要 + 工具/gate 版本)`，
命中则复用报告并打印 `reused`；证据缺失/损坏/不匹配一律 fail closed。
**不要用整包 APK 字节做 key**（签名与对齐会变）。

### 2.7 【采纳】两个前置缺口（已本地核实）

| 缺口 | 事实 | 后果 |
|---|---|---|
| `static final String` 未加密 | `ClassTransformVisitors` 只有 `visitMethod`/`visitCode`/`visitLdcInsn`，**没有 `visitField`**（12-14 已补，见 §6.4） | 明文留在 `static_values`，门禁一扫就红 |
| URL/路径按策略不加密 | `StringEncryption.kt:237` | 报告**不得**声称"端点不可读" |

第一个最终就是靠 `visitField` 解决的——当初判断"不能靠补 `visitField`"是错的（见 §3.4 与 §6.4）。

---

## 3. 字符串加密的粒度与强度（R3）

### 3.1 【采纳】加密粒度：per-class 独立随机 key

实测（合成 app，600 条 / 平均 28.4 字符，R8 9.2.4）：

| 变体 | DEX 字节 | 每串增量 |
|---|---:|---:|
| per-app 单 key（调研时 molt 现状 / 基准） | 50,468 | **+29.4 B** |
| per-class 20 类各一套 key | 69,620 | **+61.3 B**（按实际串长裁剪约 +40 B） |
| per-site 每串一个方法 | 229,752 | **+328.2 B** |

**关键区分：秘密数量 vs 表示数量。**
per-class 若从同一个 seed 派生，秘密仍是 **1**（拿到 seed 全解）；只有"每类独立随机 key"
才真正把秘密拆成 C 份。调研时 molt 正是 `deriveKey(seed)` 派生单一 key；1.6 已改为 128-bit 主密钥 + 每类 key（§6.8）。

→ **默认 per-class 独立随机 key；≤5% 高价值字符串（token、密钥、协议字段）走 per-site。**

### 3.2 【否决】全量 per-site

+328 B/串，5,000 条约 +1.3–1.6 MB，且每串一个方法会推高 `method_ids`（上限 65,536）。
只适合字符串总量 <1,000 的加固 SDK。

### 3.3 【否决】`d0..dN` 同体轮换

上一轮已实现 `decryptVariants`（提交 `0b91f5f`），并声称"hook 一个只拿到 1/N"。
**这个说法在方法体相同时不成立**：攻击者取任意入口即可；反而增加方法数与维护面。

→ 要么删除，要么改造成 per-class 独立 key 的载体（每类一个入口、各自密钥）。

### 3.4 `static final String` 的加密策略（D4，最终已解决）

不能简单补 `visitField`：javac 与 R8 都会把 `static final String` **内联到使用处**。
只把 `ConstantValue` 换成密文、在 `<clinit>` 里解密赋值，使用处拿到的仍是常量折叠后的
**密文但没有解密**，行为直接错。最终方案见 §6.4 / §10：class 层 ConstantValue 通道（初值换密文 + `<clinit>` 还原）。

### 3.5 【否决】白盒 T-box

Chow 白盒 AES-128 表约 **752 KB**、每轮约 205 次查表、约 **10×** 慢（二手数据）；
而且存在 **code lifting**——解密器本身可被整体搬走，攻击者不需要 key。只适合少量高价值密钥。

### 3.6 【待定】per-replica（3–10 副本）

cryptolux 的 Alexandrina 论文描述的 opaque data structure 是针对 **4/16-bit 数值常量**：
去重、打乱、XOR 一次/两次/线性映射，多个 packer 副本各自重选变换。
"3–10 个副本"这一数字来自转述，**未能逐字核对原文**（PDF 直连超时）。

把该手法用于字符串 key 属于**外推**；收益主要是抗常量搜索与模式匹配，不是抗解密。

### 3.7 【采纳】R8 的结构性风险（实测）

- R8 **不会**"破解"加密（不理解循环语义），但会：删掉反射可达的入口、内联 helper、
  把 key 引用复制到调用点、shrink 掉未使用的副本。
- 实测：把用途改成 `"str".hashCode()` 后，R8 把整个字符串池折掉，DEX 只剩 **816 B**。
  → 只要结果可折叠，加密会被连根拔掉。
- 实测：R8 9.2.4 **没有**内联 600 次调用的 helper，也**没有**内联 600 个只调用一次的方法
  （方法体含数组初始化/循环）。**但不能依赖这个结果**，内联是启发式的。
- 实测：`-keep,includecode` **被 R8 9.2.4 忽略**（输出 `Ignoring modifier: includecode`）。

→ 防线只能靠**产物验证**：构建后检查 helper 是否还在、调用点是否仍是 `invoke-static`、
字符串池是否还有明文。

---

## 4. 控制流加固（R5）

### 4.1 【采纳】L1 不是"弱谓词"，是常量条件

`const/16 v,0` + `if-eqz v,:live` + 分支路径——常量传播/DCE 仍能看穿（1.8.0 已把死分支换成等价 alias 路径，收益未验证），**不需要 SMT**。
实测 Z3 5.5.0 证明教科书数值恒真 `x(x+1)%2 != 0`（32-bit）只要 **0.112 s**。

### 4.2 【采纳·纠正】post-R8 注入不会被编译器删

molt 在 **R8 之后**改 DEX，R8 根本看不见插入的指令。所以 L1 的问题不是"被编译器删"，
而是"被符号执行看穿"。（此前调研报告里写"会被 R8 优化掉"是错的。）

### 4.3 【待定】FLT 费马小定理谓词

| 参数 | 求解耗时 |
|---|---|
| `p=3 / 7 / 31`（32-bit） | 0.01 / 0.03 / 0.21 s（太弱） |
| `p=8191`（32-bit, urem） | 40.4 s |
| `p=8191`（64-bit） | **> 120 s 超时** |
| `p=8191`（64-bit）但 **base 取常量** | **0.0003 s**（秒解） |

**代价**：约 110–130 条指令、450–500 B/站点，**需要 4–6 个空闲寄存器**。

**待定的原因**：瓶颈仍在寄存器。DEX flatten 现在能用活跃性复用一个分支点已死的整数寄存器作 switch state（D3I），
但没有面向 FLT 4–6 个寄存器的通用分配或溢出策略。要么补寄存器压力处理，要么退到更省寄存器的构造。

**Caveat**：FLT 是**已知定理**，有人写一条 `a^p mod p → a` 的重写规则就能绕过 solver；
它抗自动化 DSE，不抗有领域知识的分析者。Z3 数据是本机单查询，未在真实 DEX DSE 工具上复测。

### 4.4 【否决】hash / 单向函数型谓词

论文里 hash 在 Angr 上是 48/48 **漏报**（不是超时），而 Fermat 才是 48/48 timeout。
说明起作用的是"**不可建模的调用**"，不是单向性——换个建模就失效。

### 4.5 【待定】双 XOR share / 多 region dispatcher

来自 DexCfgObfuscator 的工程实践（state 存两个 XOR share、2–4 个独立 sparse-switch region）。
**没有独立验证**其收益，标为待定。

### 4.6 【采纳】CaDeCFF 的威胁模型

论文做法：**用数据流分析定位 state 变量** → 选择性符号执行恢复有用块 CFG → 二叉树代码生成回填。
含义：只要 state 是一个"被反复赋值、且值决定跳转"的单变量，就会被数据流分析锁定。
这是"state 用双 share"的动机来源。

### 4.7 【采纳】LLM 去混淆是新增威胁

已有工作用大模型识别 dispatcher 构造、抽取 state 变量、识别谓词模式。
**单一 dispatcher + 固定谓词形状**正在变成模式识别的免费午餐。

---

## 5. 定位与边界（Quarkslab 综述）

### 5.1 【否决】VMP / native / RASP / 反调试 / 动态加载

Quarkslab《Practical Android Software Protection in the Wild》（2025，约 **250 万** app 实测）
归纳的技术几乎全部落在这几类：packer、反调试、反 VM、CAPTCHA、hash 完整性校验、签名校验、
安装来源校验、steganography 藏代码、动态 DEX 加载。

**这些与 molt"构建期、可验证、无运行时依赖"的定位冲突，明确不做。**
调研结论**支持**既有定位，不需要调整。

---

## 6. 被推翻的旧结论（自我纠正记录）

| 旧说法 | 实际 | 出处 |
|---|---|---|
| "CFF 删行号是根因" | 更基础的是 AGP 默认不保留行号，CFF 只是第二层 | §1.1 |
| "字符统计可做门禁维度" | 对 molt 恒判"未加密"，不可用 | §2.3 |
| "`d0..dN` 轮换让 hook 只拿到 1/N" | 方法体相同时不成立 | §3.3 |
| "L1 谓词会被 R8 优化掉" | post-R8 注入，R8 看不见 | §4.2 |
| "Kotlin `@Metadata` 会泄露类名" | 有 `KotlinMetadataRewriter`，是重写 | 已核实 |
| "AAR 的 fog 类 wide keep 违规" | 必要，防 R8 内联掉解密 | 已核实 |
| "`-repackageclasses` 违规" | 用在库构建规则，非 consumer rules | 已核实 |

---

### 6.1 【采纳】产物结构验证

DexCfgObfuscator 在改写后**重新解析最终 DEX**，校验寄存器、分支、payload、handler、try range。
molt 当时只验证"能序列化成 dex"，粒度偏粗。dex 层改写（尤其 flatten）必须补这一层，
否则错误只会在 ART 校验期暴露。

**12-15 已落地**：`DexStructureVerifier` + `DexBinaryPatchWriter` 写出后重新解析——
寄存器 < registers_size、分支/switch/fill-array-data 目标在指令边界、switch payload 4 字节对齐、
switch 元素目标、try/handler 边界、registers_size ≥ 参数寄存器数。sample（604 个方法）通过、
真机验收通过。**它不替代 ART 类型验证**：汇合点的类型合并仍只能在真机暴露。

---

## 6.2 一次失败的排查：二分实验被配置文件覆盖

FLT 谓词接进 `DexControlFlow` 的 L1 之后，sample 的 release 构建报
`Invalid register: v24. Must be between v0 and v15`。我做了四次二分，方向全错：

| 尝试 | 结果 |
|---|---|
| 怀疑 L2 的 `not-int` 越界 → 加检查 | 无效 |
| 怀疑 `35c`（方法调用）也限 4 位 → 扩大检查 | 无效 |
| 怀疑 `widen` 本身 → 检查前移 | 无效 |
| 关掉 `dexControlFlow.enabled` → 仍失败 | **结论错误** |

**真相**：`sample/app/build.gradle` 第 114 行本来就有

```groovy
dexControlFlow.enabled.set(!project.hasProperty('noControlFlow'))   // 默认 true
```

它在我临时加的那行**之后**，直接覆盖。所以我"关掉开关"从未生效，探针的
`rewriteClass was called` 是**正常现象**，不是 bug。

**教训**：在别人的工程里做二分时，先确认开关的**最终生效值**，而不是假设自己那行有效。
三行 `grep` 就能发现的事，我花了四轮构建。

**当前状态**：接线已回退；`v24` 确实来自 FLT 路径，但具体是哪条指令越界仍未定位
（`has12xOverflow` 的守卫没能拦住）。要重做接线，第一步是在插入后立刻序列化验证，
而不是等 dexlib2 在写整个 dex 时才报错。

## 6.3 FLT 谓词的代价（sample 实测）

接线确认生效后，量了一下代价（`classes.dex` 的**未压缩**大小）：

| 构建 | classes.dex |
|---|---:|
| 开 `dexControlFlow` | 100,664 B |
| 关 `dexControlFlow` | 93,512 B |
| **差异** | **+7,152 B（+7.65%）** |

对应 10,928 条 `mul-long/2addr` ≈ 910 个站点（每站点 12 轮平方展开）。

**结论**：+7.65% 对 dex 来说是可以接受的量级——但这是 sample（规模小、方法少），
真实工程的比例会不同。而且**运行时开销完全没测**：每站点 12 轮幂模加 12 次取模，
热路径上可能很贵。

**一处没对上的账**：910 站点 × 56 条指令 ≈ 51k 条指令，却只涨了 7.1KB（约 0.14 B/指令）。
可能的解释是 R8 之后 dex 压缩、或者部分指令被复用/优化。这个差值没有细查——如果要
精确评估体积，得按方法粒度统计而不是看总量。

## 6.4 D4 的演进：从"不加密"到补上 ConstantValue 通道

**原来的结论（已撤回）**：`static final String` 不加密，理由是"javac/R8 会把它内联到
调用点，改字段初值没用"。

**撤回理由**：查竞品后发现这个判断只对了一半——
- DexGuard 的 `-encryptstrings` 明确支持字段模式，**加密 final String 常量**；
- Codename One 把 "ConstantValue attribute of static final String fields" 列为必须
  处理的**第二条通道**；
- St3ix-Obfuscator 把它当 bug 报（issue #40）。

它们不是"绕过内联"，而是**同时处理两条通道**：字段初值（`static_values`）+ 调用点
（`const-string`）。我们只做了后者。

**现在的实现**：字段初值换成密文，`<clinit>` 末尾插入 `字段 = d("<密文>")`，
类没有 `<clinit>` 就新建。

**第一版实现是错的（12-14 当天撤回）**：它被写进了 post-R8 的 dex 层
（`StaticStringValueEncryptor`），而字符串加密在 12-09 就迁到了 R8 之前的 class 层——
那个入口的 `stringConfig` 被硬写 `null`，**整段代码从未执行过**。6 个单测全绿，
`sample` 里探针明文也确实消失了，但那是另一条通道（`const-string`）的功劳。

**现在的位置**：class 层的 `StringEncryptVisitor.visitField` —— 字段初值换密文，
`<clinit>` 里插 `字段 = d("<密文>")`，类没有 `<clinit>` 就新建。

| 项 | 状态 |
|---|---|
| 字段初值通道 | ✅ 在 class 层，R8 之前处理 |
| 单独归因 | ✅ `CffProbe.ORPHAN_CONSTANT`（无调用点）明文 **0 次** |
| 运行时正确性 | ✅ 单测里真正加载改写后的类、反射读回明文（`StaticConstantRuntimeTest`） |
| 产物级门禁 | ✅ 清单用 `sv:` 标记该通道；仍留在 `static_values` 里即失败（`molt.failOnConstantValueLeak`） |
| 启动开销 | ❌ `<clinit>` 多 N 次解密，未测 |
| 真机 | ❌ 未验 |

**为什么会有这次事故**：两条通道、两个层、三次迁移，任何一个断点都不会让测试变红。
控制成本的不是"多写测试"，而是**一条通道只允许有一个实现处**——所以旧的 dex 层实现
连同零调用方的 `buildStringEncryptConfig()` 一起删了，只留 class 层这一份。

## 6.5 明文残留指标的分母：39 条噪音

自检一直报"58 条已加密明文中 39 条仍能在产物中找到明文"，早期把它解释成"同一字符串出现在
加密范围外的类里"。**这个解释没错，但太笼统，没告诉我们该怎么办**。逐条比对回产物后：

| 类别 | 条数 | 例子 |
|---|---|---|
| 媒体扩展名 | 35 | `.jpg` `.mp3` `.3gp` |
| 生成器文案 | 4 | `Time travelling, woo hoo!`、`FogAssets not initialized` |

没有一条是业务字符串。它们的共同点是**插件自己生成的固定字面量**，且同时出现在
app 模块（已加密）与 lib/res 模块的生成类里（这两个模块在 sample 配置下不产出受保护的
AAR，`stringEncrypt` 开关不生效），于是被算成"残留"。

更亏的是第二条通道：媒体扩展名表被加密后，每个生成类的 `<clinit>` 要多做 35 次 `d()`
解密——加密 `".jpg"` 没有保密收益，却实打实付了启动开销。

**已改**：`GeneratedLiterals` 直接引用生成器的同一份常量（`AAPT_NO_COMPRESS_EXTENSIONS`、
junk 文案、FogAssets 错误文案），`shouldEncrypt` 默认跳过它们。sample 上
`distinct` 从 63 降到 24，自检残留归零，`<clinit>` 少 35 次解密。

**教训**：指标给的是数字，归因才能给出动作。同样是"39"，"分布在 39 个人人都会用的库类里"
和"35 个是插件自己生成的扩展名表"会导致完全相反的决策。

## 6.6 解密入口轮换：默认开启前的判定口径

`decryptVariants` 从 1 改成**默认 4**（生成 `d0..d3`，调用点按密文哈希分配）。开之前先定义了
"怎么算有效"，否则又是一个"能跑就算过"的结论：

- **判定口径**：build 日志打印每个入口的调用点数和**去重明文数**；最大一档的占比就是单点 hook 的上限。
- **sample 实测**：41 个调用点 → 7/2/24/8（最大 58%）；27 条去重明文 → 6/2/11/8（最大 **40%**）。
  不是理想化的 1/4，因为分配按密文哈希，小样本天然偏斜。
- **真机**：Pixel_4 验收通过（`const=ok`、`raw=ok`、无 FATAL）——入口名算错会是全应用
  `NoSuchMethodError`，这是这条改动唯一的硬风险。
- **代价**：dex 100120 → 103644 字节（+3.5%，3 个额外方法体），APK 大小不变（仍在 42474）。
- **边界**：当时 JVM（jar）通道仍是单入口 `d`；后续 JAR 通道也接了 `decryptVariants`（默认 4）。

## 6.7 P0-4 第三步：ChaCha20 + 流式扩散（已实施）

原来的逐字节 XOR：`c[i] = p[i] ^ ks[i]`，keystream 只由 key/nonce/位置派生，逐字节独立。
已知一对明密文即可恢复该长度的 keystream；改一个密文字节只错一个字节。

改成 **ChaCha20 流 + 扩散**：明文 UTF-16 拆 2 字节，`c[i] = p[i] ^ ks[i] ^ c[i-1]`，
再拼回 char（总长度不变）。生成端 Kotlin 与解密端生成的 Java 实现同一份算法（逐位），
key 由 `K` 经 SHA-256 派生（Fog 的 `<clinit>` 算一次）。每个解密入口自带一套
`qr/cb/ks` helper（不共用；共用等于让 hook 一处看到全部入口）。

验证：
- 单测 434 全绿（新增篡改断言：改一个密文字节解不回原文；`buildFogSource` 断言 ChaCha20 常量与独立 helper）
- 真机 Pixel_4：`const=ok`、`raw=ok`、无 FATAL；`fogbench=2570ns`（单次 LDC + d()，4 万次循环稳态）
- sample `encrypted distinct=27`、自检残留 0、入口分布调用点 5/25/11/5（最大 54%）/ 去重明文 5/10/11/4（最大 36%）
- JVM：`java -cp` 两条明文照常打印（两通道同一算法）

**启动开销**（D4 遗留的"未测"项，现在有数）：Fog 的 `<clinit>` 多了 1 次 SHA-256；
每个 ConstantValue 字段在类初始化时 1 次 d()，sample 上 4 个字段 ≈ 4 × 2.6µs ≈ 10µs，
相对冷启动可忽略（这是量级估计，不是冷启动基准）。

**新引入的字面量**：`MessageDigest.getInstance("SHA-256")` 的算法名出现在每个 Fog 类里，
会与 app 里同名明文组成一条假残留——已加入 `GeneratedLiterals` 跳过名单。

## 6.8 12-15：P0+P1 密钥模型（主密钥与 seed 解耦、每类一份 key）

**发现（调研 + 读代码）**：`stringEncrypt` 的 key 由 `seed` 派生，而 `seed` 默认是
`applicationId.hashCode()`（library 是 `namespace.hashCode()`，JVM 通道默认 7）；`deriveKey`
只产出 4 个 16-bit 值（`SeedRandom(seed)`，共 32-bit 种子熵）。所以默认配置下，密钥可以只凭
包名推出来，A/B/C 拆分只是障眼法。

**P0（已实施）**
- 新增 `stringEncrypt.key`（32 位 hex = 128-bit 主密钥）。未设置 → 每次构建随机生成 128-bit
  并打 warning（产物不可复现）；CI 要复现就显式固定。
- 四条通道都接：Android class 层加密、GenerateFog、AAR 打包、JVM jar。`seed` 仍决定
  Fog 类名与其它随机化，但不再决定密钥。
- Android/JAR 侧未显式设置时的旧行为（从 seed 派生）只在直接构造任务的测试路径保留。

**P1（已实施）**
- `类key = SHA-256(主密钥 ‖ 类名)` 前 16 字节 → `chachaKeyHex`（再 SHA-256 展开的 32 字节）。
- Fog 解密入口签名从 `dN(String)` 改成 `dN(String 密文, String keyHex)`；Fog 里不再有
  A/B/C/KEY。主密钥不进 dex。
- 代价：同明文跨类密文不同 → 跨类字符串池去重丢失（类内保留）。

**测量（Pixel 4，`fogbench` 4 万次循环）**
- P1 初版（每次解密做一次 SHA-256，传 16-byte key）：**7837ns**
- 改传展开后的 32-byte key（Fog 不再 hash）：**5710ns**
- 再把 `Integer.parseInt(substring)` 换成无分配的 hex 解码：**3105ns**
  → 与 6.7 的 2570ns 同一量级；剩余差值是 64 位 hex 解析的固定成本。

**验证**
- `:plugin:test` 435 通过（删掉 3 条 post-R8 死代码测试）
- 真机 Pixel 4：安装成功，`const=ok`、`lookup=ok`、`flatsem=ok`、
  `flatprobe=ok`、`raw=ok`、`fogbench=3105ns`、无 FATAL
- JVM 样例两条明文照常打印
- 清理：post-R8 的 DexBinaryPatchWriter 字符串加密是死代码（`PostR8ConfigFactory`
  早已 `stringEncrypt = null`），其单参 `d(String)` 与新签名不兼容；删除实现与相关测试。

## 7. 待定项与解阻条件

| 项 | 状态 / 解阻条件 |
|---|---|
| D1 字符串加密分化 | **per-class/per-site 已落地**（12-15，§6.8）；R4 的真实工程去重数据已获得；per-replica 未做 |
| D2 CFF 加固档位 | **已关闭**（选 B：双 XOR share 已实施）。FLT 已实现但默认关（`predicateTier=flt`）；通用 4–6 寄存器分配未解，默认启用仍待定 |
| D3 工程化三项顺序 | **已由 1.7 范围解决**（R1/R2 已落地，P0-1..P0-4 已执行，R6 已实测） |
| D4 `static final String` | **已解决**：class 层 ConstantValue 通道 + 门禁，真机 `const=ok`（§6.4 / §6.8） |
| AGP 9.x 交互（#26） | **已验证**：AAR 的 `-applymapping` 在 AGP 9.1 默认 DEX repackaging 下仍被消费；`optimizedResourceShrinking` + APK 资源改写构建通过且未引用探针被收缩移除 |

### 7.1 推荐但尚未实现（2026-12-17 核对）

按"调研已采纳/明确推荐、代码里还没有"筛（已核对代码路径）。**12-15 已补**：产物 DEX 结构重解析校验（§6.1）、
门禁三态 + 报告 + 证据复用（`leakGate`）、retrace 任务、per-site key（`perSitePatterns`）。以下只剩未做项。

**工程化 / 可证明性**
- **覆盖率 / 体积 CI gate**——首轮调研（§9.2）；未做。
- **R8 配置分析器反馈回路 / full mode 开关自查**——full mode 文档自查已完成（COMPATIBILITY 两版）；分析器反馈回路仍未做（依赖 R8 内部报告格式）。

**控制流（class 层 CFF / DEX 层）**
- **多 region dispatcher**——D2 的 C 项；已实现（块数足够时拆两组 dispatch，单测覆盖）。
- **try/catch 方法的平坦化**——DEX 层 flatten 已支持常规形态（保留异常表、handler 入口、R8 省略未使用异常对象的 handler）；class 层 CFF 曾实现但全功能外部工程真机报 `VerifyError`，现已退回保守跳过。仅 handler 首指令为无条件 GOTO 的真实方法仍保守跳过（1 个）。
- **payload 重定位**（switch / fill-array-data）——DEX 层 flatten 已保留 switch 指令/payload 和 fill-array-data/ArrayPayload；寄存器扩容会重建这些引用，switch 的 case 边保持直接。class 层 CFF 也已支持 switch（1.8.0 开发中）；`fill-array-data` 不在 ASM tree 模型内。
- **alias/trampoline 等价路径**替代死分支（L1 抗 DSE）——§9.2；未做。
- **switch key 随机化 + padding**——§9.2；未做。
- **FLT 默认启用**——已实现、opt-in；需要通用寄存器压力处理（D3I 只覆盖单个 switch state 寄存器）。
- **DEX 层 flatten 覆盖扩展**——DEX flatten 已作为 opt-in 生效（当前 full-feature 91,579 个方法：共享 45,672 + 分区 45,907）；ART 精确常量/活跃性模型、read-conflict/family-mix 跳过与更多 API 覆盖仍待做。见 [design/DEX-FLATTEN.zh-CN.md](design/DEX-FLATTEN.zh-CN.md)。

**待定 / 低优先**
- per-replica（3–10 副本；R4 数据已获得；1.7 不排期）、3SAT 不透明常量（判断大概率不选）。

---

## 8. 竞品调研与能力定位

> 本节汇总 CFF/密钥专题、能力定位、2026-12-16 能力刷新和加密切入点调研（原先分散的报告已并入；来源见 §11）。后续更新请直接修改本节，不要新增带日期的快照文件。
> P=一手（文档/源码/AOSP/论文原文），S=二手（独立分析）。
> 都是文档/源码/论文的桌面研究，没有运行商业工具、也没有做当前版本的独立基准。

### 8.1 DEX 级 / class 级控制流平坦化

**结论**：公开证据不支持"商业 Android 工具普遍在 R8 之后平坦化 DEX"。DexGuard 的
"control-flow obfuscation" 历史手册描述的是 class 文件流水线（shrink/optimize/obfuscate →
转 DEX）；独立分析（Deoptfuscator，IEEE Access 2022）把它描述为 level-3 不透明变量/不透明谓词，
没有 dispatcher/state-machine 的描述，也没有 post-R8 DEX flatten 的公开证据。2018 年对
DashO / Allatori / Zelix 的系统研究同样把 CFF 归为"文献里有、工具没落地"。

| 工具 | 层级/时机 | 机制 | 公开的边界 |
|---|---|---|---|
| **DexGuard** | class 文件（R8 前）为主；后续版本对 Dalvik 的处理未说明阶段 | "control flow obfuscation"；独立分析为 level-3 不透明变量 + 不透明谓词 | 无 dispatcher 证据、无 post-R8 flatten 证据；覆盖/限制不公开 |
| **BlackObfuscator** | DEX 级（成品 dex，经改过的 dex2jar IR） | 方法级 flatten：`lookup-switch` 分派 + String 状态（hash 后 XOR 常量） | 含 try/异常处理器或 `<init>` 的方法直接跳过；无类型分析；公开 issue #24 是引用类型 VerifyError（`Object` 当 `a.c6` 用） |
| **DexCfgObfuscator** v0.1.2 | post-R8 DEX | 2–4 个独立 sparse-switch 区、双 XOR state、可选 verifier 类型/生命周期分离 | 强路径要求类型分离或静态纯 int/void 白名单；try/switch 只做块重排；类型分离拒绝 try/switch/monitor/`new-instance`/`check-cast`/`<init>` invoke/wide/float/long；分析器是 dexlib2 的 `MethodAnalyzer`（NOT_ART），无 ART/coverage 验证 |
| **Obfuscapk** | APK（smali） | 无 CFF（ArithmeticBranch/Goto/Reorder/CallIndirection） | 已归档；无 flatten |
| **商业 Java 工具**（2018 研究） | class 文件 | 不透明谓词、try/catch 插入、指令替换、条件扩展、块/语句重排 | 2018 版本未实现 CFF；当前版本未测 |

**关键约束（AOSP 源码确认）**：共享 dispatcher 让所有块两两互为前驱，ART verifier 在每个
汇合点用 `RegType::Merge` 合并寄存器类型。引用类型合并为公共父类（BlackObfuscator #24），
primitive/wide 冲突就是 molt 看到的 `v11` Conflict。switch 还是 if 链不改变这个性质；
class 层的 `COMPUTE_FRAMES` 只重算栈图，不会拆局部变量槽。可用的 DEX 级方案需要
verifier 级类型/生命周期分析 + 寄存器分离 + definite assignment + try/catch 策略 + 保守回退
（DexCfgObfuscator 的形状）。学术侧 Balachandran 2016 已指出 Dalvik verifier 的寄存器类型冲突
并提出 type separation（仅摘要可得）；CaDeCFF 是**二进制** CFF 反混淆器；Deoptfuscator 打的是
DexGuard 的不透明谓词，不是 flatten。

**对 molt**：`v11` 是共享 dispatcher 的预期后果，不是某个守卫的疏漏；窄/宽/引用 kind 守卫
覆盖不了类层次合并。class 层 CFF 是商业证据支持的生产路径。
**1.7.0 更新：** DEX 层 flatten 已在 D1–D3M 验证后作为 opt-in 能力公开（`dexControlFlow { enabled; flatten }`），
设计与边界见 [DEX-FLATTEN](design/DEX-FLATTEN.zh-CN.md)。公开商业证据的观察不变。

### 8.2 字符串加密的密钥保护

**结论**：白盒不是字面量加密的缺失门槛。Guardsquare 自己的文档说字符串加密用于挡
"trivial searches"，并称其按定义"完全可逆"；2023 的演示显示运行时解密后的字符串能被 Frida
读取；2024 fact sheet 列的是 code virtualization / RASP，没有"白盒字符串加密"。独立分析
（Check Point 2018、Lexfo 2022）看到的是 **per-class 解密器变体** + 类级密钥材料 / 拆分逻辑。
XTD Whitebox（2026-02 被 Guardsquare 收购）与 DexProtector CryptoModule 是给**密码学密钥/数据**
用的独立产品，不是字面量保护。商业工具比 per-class 更进一步靠的是"解密器放在哪"：
DexProtector 用 native String 引擎（2023 论文观察到 `native String s(String)` 与 `se.dat`），
LIAPP 用动态加载 DEX。

| 产品 | 字符串技术（公开证据） | 密钥 | 每类 key / native / 白盒 |
|---|---|---|---|
| **DexGuard** | 构建期字符串加密；2018/2022 样本见类级解密器变体、部分逻辑拆到调用方 | 类级常量/密钥材料（观测）；KDF/长度未公开 | 每类：观测到；native：未文档化（另有 NDK 字符串插件）；白盒：未文档化 |
| **DexProtector** | native String Encryption Engine（2020） | 未公开（2023 分析怀疑 `se.dat`，未证实） | native：是；白盒：CryptoModule 独立 |
| **LIAPP** | 动态加载 DEX 里的解密方法 | 未公开 | 动态 DEX + native loader |
| **DashO** | Java 注入解密器；2023 样本为简单位运算，调用时传 int key | 常量与调用点相邻，无公开 KDF | 每类：无证据；白盒：无 |
| **Codename One** | 每类合成一个解码器（XOR），覆盖 LDC + ConstantValue | 每类 16-bit base（seed 哈希类名） | 每类：是；白盒：无；源码说 split/scatter 仍待做 |
| **StringFog** | 通用 `decrypt(cipher, key)`，默认循环 XOR | 每串 8 字节随机 key，作为字面量参数与密文并列 | 每类：否；白盒：否 |
| **StringFogPro** | 每串随机 key；XOR/AES/自定义 | 内嵌；自己说"key 不是密码学秘密" | 每类：否；白盒：否 |
| **DexCfgObfuscator** | per-site key + 可插拔 cipher SPI | 内嵌；自己说"字符串阶段不是密钥存储" | per-site：是；白盒：否 |
| **360 / iJiami 等** | 功能列表含字符串加密 | 无公开细节 | "密钥白盒保护"是单独功能，页面未说用于字符串加密 |

**白盒为什么不是正确目标**：白盒保护的是密码算法内部使用的密钥，不阻止解密器**返回明文**；
调用/hook 解密器就能恢复（ASTANA / Check Point / 2023 的 hook 研究）。要抬高的门槛是：
密钥本身不是公开值、密钥分隔（每类/每点）、运行时对抗（RASP/反 hook）、native/动态加载，
以及最根本的——不要把秘密放在客户端。

**内部发现（P0，已修）**：本次调研顺手读代码发现——旧实现的默认 `seed` 是
`applicationId.hashCode()`，`deriveKey(seed)` 只产出 4×16-bit（源熵 32-bit）；A/B/C 拆分不能
阻止"从包名推密钥"。已在 §6.8 用 P0+P1 处理（128-bit 主密钥、每类 key、主密钥不进 dex，
真机 `fogbench=3105ns`）。

**对 molt 的排序**：(1) 修密钥熵（已完成）；(2) per-class/per-site key（per-class 已完成；
per-site 只值得给少数高价值字符串）；(3) native 只在威胁模型升级时考虑（DexProtector 也挡不住
hook）；(4) 不要把白盒当字符串保护目标；若做，作为独立的"密码学密钥保护"功能。

### 8.3 竞品分层与能力定位

能力比较只有在同一层内才有意义。molt 是 L2 构建期改写工具，不是运行时防护产品。按防护发生的位置分层：

| 层 | 代表 | 本质 |
|---|---|---|
| **L3 运行期防护** | DexGuard（商业）、国内四代加固 | VMP / native 保护 / RASP / 反调试 / 反篡改；运行期对抗 |
| **L2 构建期深度混淆** | **molt**、DexGuard 的静态流水线 | 构建期改写 DEX/class/resources；产物即防护，无运行时依赖 |
| **L1 单维度资源工具** | AndResGuard、AabResGuard | 只做资源名/arsc，不做代码 |
| **基线** | R8（AGP 内置） | shrink + 改名，是所有方案的地基 |

molt 在 L2，且是这一层中覆盖面较广的开源实现之一。它不参与 L3——这是主动选择（ROADMAP「明确不做」），不是隐藏的能力缺口。
构建开销与冷启动开销分开测量；最近的结果没有一致回退（见 [PERFORMANCE](PERFORMANCE.zh-CN.md)）。

**能力矩阵。** 符号：● 有明确官方能力；◐ 部分/有限或受配置约束；○ 不做或不在产品定位内；? 官方资料未能确认。
外部产品列为 2026-12-16 的官方来源快照（来源见 §11）；molt 列更新到 1.7.0。

| 维度 | molt 1.7.0 | DexGuard | Codename One Hardening | StringFogPro | AndResGuard | AabResGuard | Obfuscapk | R8 |
|---|---|---|---|---|---|---|---|---|
| 类/方法/字段改名 | ● | ● | ● | ○ | ○ | ○ | ◐ | ●（基线） |
| 组件 / View / Kotlin Metadata 改名 | ● | ? | ? | ○ | ○ | ○ | ? | ○ |
| 资源名 / arsc / styleable / style | ● APK+AAB | ● 资源名/资源文件/XML attr | ? | ○ | ● APK | ● AAB（已归档） | ◐ | ◐ resource shrink |
| 字符串加密 | ● class 层、ChaCha20、每类 key、可选 per-site、ConstantValue | ● data encryption / strings | ● | ● class 层 AES/XOR/自定义、ConstantValue、每串 key | ○ | ○ | ◐ | ○ |
| assets / res-raw 加密 | ● assets + res/raw（边界见下） | ● asset/resource/native encryption | ○ | ○ | ○ | ○ | ? | ○ |
| 控制流 / CFF | ◐ class 层 CFF 生产化；DEX flatten 为 opt-in，当前真实 full-feature 91.6k 个方法，默认上限 500 | ● control flow / code virtualization | ● control-flow transforms | ○ | ○ | ○ | ? | ○ |
| VMP / 代码虚拟化 | ○ | ● | ○ | ○ | ○ | ○ | ? | ○ |
| RASP / 反调试 / 反篡改 | ○ | ● | ○ | ○ | ○ | ○ | ? | ○ |
| native `.so` 保护 | ○ | ●（NDK add-on） | ○ | ○ | ○ | ○ | ? | ○ |
| 产物通道 | APK/AAB/AAR/JAR | APK/AAB（AAR/JAR 本次未逐项确认） | 跨平台应用产物 | APK/AAR | APK | AAB | APK | APK/AAB |
| 工程化 / AGP 兼容 | ● 8.0.2–9.3.1 矩阵、Baseline/Crashlytics、真实工程验证 | ● 商业工具链 | ● 企业框架 | ◐ 字符串插件 | ◐ 社区 fork | ○ 归档 | ○ | ● 官方 |
| 可验证性 / 公开测试证据 | ● 单测/TestKit、产物断言、真机、矩阵、真实工程验证 | ○ 商业黑盒，公开细节有限 | ? | ◐ README 自述 24/24 | ○ | ○ | ○ | ● 官方测试 |
| 维护与许可 | 活跃，Apache-2.0 | 商业，付费支持 | 企业框架 | 活跃，开源 | 社区 fork 活跃；上游旧 | 归档 | 归档 | 官方 |

**1.5.0 以来的能力变化**

| 维度 | 1.5.0 及之前 | 现在（1.6.0/1.7.0） | 对差距的影响 |
|---|---|---|---|
| 字符串密钥位置 | **密文前缀里**（照抄即解，强度 0） | 128-bit 主密钥 + 每类派生 key（主密钥不进 dex）；ChaCha20 + 流式扩散；可选 per-site key | 从「远弱于任何竞品」回到「与 StringFog 同级」；仍弱于 DexGuard 白盒 |
| 同明文同密文 | 是 | 同层同类同密文（类内保留去重）；跨类因 per-class key 不同；per-site 站点间不同 | 跨类/站点已分化；类内频率分析仍可见 |
| 解密入口 | 单一 `d()` | **默认 4 个 `d0..d3`**，可配置；JAR 同步；轮换只减轻单入口 hook，不拆分秘密 | 有改善但不等同白盒；hook 单入口的上限（sample 去重明文）约 36% |
| CFF 方法上限 | 120 指令 / 12 块 | **1000 / 100** | 旧值让真实业务方法几乎全跳过，是差距的主要来源 |
| CFF 类覆盖 | 必须逐个列内部名 | **留空按 `projectPackagePrefixes` 覆盖** | sample 显式 5 方法 / 自动 77 方法（排除 junk 后 5 方法/30 候选） |
| CFF 循环方法 | **默认跳过** | **默认处理**（会告警） | 业务方法几乎都有循环，旧默认使覆盖率趋近 0 |
| DEX 层平坦化 | 无 | 1.7.0 opt-in，真实 full-feature 91,579 个方法，保守准入；见 [DEX-FLATTEN](design/DEX-FLATTEN.zh-CN.md) | 在开启时补上 class 与 post-R8 的差距，但默认关闭且仍跳过多种形态 |

**诚实结论**

- 字符串加密现在**与开源同赛道持平**（per-class key + ChaCha20 + ConstantValue + 可选 per-site），
  仍**明显弱于 DexGuard 的白盒方案**；per-site 默认关，抗动态分析仍有限。
- 控制流的差距很大一部分来自**旧默认值**，不是缺能力。修掉默认值后 class 层 CFF 已经可用；
  1.7.0 进一步把 DEX 层 flatten 作为 opt-in 能力公开，但保守准入仍会跳过很多形态，不是每个方法的保证。
- 与商业 L3（DexGuard / 国内加固）的本质差距**没变**：VMP、native、RASP 仍然不做。

**为什么「可验证性」是真正的差异化。** 竞品大多是黑盒：不容易知道关掉某个开关后产物是否变化、
是否引入 VerifyError、跨 AGP 版本是否稳定。molt 把每条能力做成**可反驳的断言**：

- 当前单测/TestKit 套件 **570 项**（2026-12-22 快照，0 失败、16 skipped），另有产物断言、真机、
  AGP 矩阵和真实工程验证；
- 每条新能力都有反向断言：关掉必须恢复基线，否则不算交付；
- DEX 输出确定性（SHA-256）与跨 AGP 运行让回退可见。

这解决的是「混淆工具是否可信」的问题，是 molt 相对商业黑盒**明确领先**的维度，也是
AndResGuard/Obfuscapk 等开源竞品普遍缺失的。

**边界。** 如果需求是对抗专业逆向、动态调试、Frida 或重打包检测，molt 不是那一层，
应使用 DexGuard 或国内 L3 加固。这不是「还没做」，而是 ROADMAP 的明确决定：

- VMP：人年级投入，商业护城河；
- `.so` 加密 + 运行时解密：三方 SDK 的加载路径不可控，且有 Play 审核风险；
- 透明 AssetManager hook：AOSP 三个时代的入口偏移不同，12+ ART Mainline 使机型行为不可预测，
  政策灰区且会造成不可恢复的 native 崩溃。

molt 的价值主张是**免费、构建期、可验证、工程化友好**；不该拿它和 VMP 比「谁更强」。

### 8.4 外部能力刷新（2026-12-16）

> 本小节保留 2026-12-16 的官方来源刷新。产品能力会变化；来源见 §11。molt 当前交付状态见
> 1.7.0 发布说明。

| 产品 | 2026-12-16 官方状态 | 关键能力（官方口径） |
|---|---|---|
| **DexGuard** | 商业产品，持续发布 | 官方页面列出 data encryption、control-flow obfuscation、code virtualization 和 name obfuscation；发现页还有 reflection/virtualization 与 RASP checks（模拟器/root/证书/hook 检测等）。官方资料还描述了资源名、资源文件、asset、XML attribute 和 native library 保护；app bundles 自 8.3 起支持，9.1 继续改进 |
| **AndResGuard** | 原 WeChat 项目处于旧状态；当前活跃实现是社区 fork `lalakii/AndResGuard` | APK 资源混淆；社区 fork 2.0.4（2026-09-24）适配 Gradle 8.14.5 / AGP 8.13.2，支持 v3/v4 签名。AAB 不在其主定位 |
| **AabResGuard** | **已归档**（2025-04-08） | AAB 资源混淆/体积优化；原项目只读；没有 class/string/CFF 能力 |
| **Obfuscapk** | **已归档**（2024-07-27） | 研究型黑盒 Android APK 混淆工具；不是 AAB 或现代 AGP 方案 |
| **StringFogPro** | 活跃（官方 README 更新于 2026-11） | class 层 ASM 字符串字面量加密；APK/AAR、Java/Kotlin、AES/XOR/自定义算法、ConstantValue、per-string key、包范围过滤；README 自述 24/24 tests。当前不是资源/CFF 套件 |
| **Codename One Hardening** | Codename One 企业能力层，官方文档持续维护 | 官方文档称其在跨平台构建前统一做类/成员改名、字符串加密和控制流转换。不是 Android 资源/四通道工具 |
| **R8** | Google/AGP 内置，活跃 | shrink、优化、类/成员改名、资源收缩；不是资源名/字符串/资产加密或 CFF 产品 |

**1.6.0 时代的全功能真实工程证据。** 2026-12-16 在真实多模块工程上开启全部 opt-in 能力
（APK + AAB；Pixel 4 / Android 13 与 OnePlus / Android 16）：

- CFF：500 个方法平坦化（候选 5043，达到默认上限）；28 个含循环方法。
- per-site：9 个调用点；`obfuscateAttrNames`：2231 个 attr 改名。
- Junk Activity：5 个，并合并 Manifest。
- 字符串自检：6499 条已加密明文中 141 条仍有残留；3 条 ConstantValue 仍在 `static_values`（默认 `warn`）。
- 动态 `getIdentifier`：扫描 57 个资源名，保留 36 个，21 个无法反查并已分类。
- res/raw：1 个文件加密；仍有 1 处 `openRawResource(int, TypedValue)` 未改写。
- Crashlytics 合并 mapping 的 upload task 接线、Baseline Profile `.prof/.profm` 同步均已确认。
- APK/AAB 都在真机启动；AAB universal APK 在 Pixel 4 启动；没有 FATAL/VerifyError。上述边界仍需按业务路径抽测。

这说明 molt 的「可验证性」不是宣传语，也说明它当前仍不是「所有运行时路径都已证明安全」的白盒产品。
**该快照之后，1.7.0 已关闭严格字符串门禁（P0-1）、动态查找与 typed raw（P0-2）以及 CFF 预算（P0-3）；**
当前记录见发布说明，剩余限制也在其中列出。

**按需求选择**

| 需求 | 更合适的工具 |
|---|---|
| 运行期对抗专业逆向、Frida/动态调试、重打包、VMP/native/RASP | DexGuard 或国内 L3 加固 |
| Android APK/AAB/AAR/JAR 统一构建期混淆，把资源/字符串/assets/控制流和验证放在一起 | **molt** |
| 只做字符串加密，需要 class 层 AES/ConstantValue | StringFogPro |
| 跨平台应用统一改名/字符串/控制流 | Codename One Hardening（需评估其商业/企业方案） |
| 只做 APK 资源混淆 | AndResGuard 社区 fork（注意上游维护风险） |
| 新 AAB 资源混淆 | 不建议新项目使用 AabResGuard（已归档） |
| 研究或历史样本 | Obfuscapk 已归档，不适合生产 |

**当时的建议**

1. **定位**：强调「L2 覆盖 + 工程化 + 可验证」，不要用「比 DexGuard 更强」或「防动态」做标题。
2. **当时的技术优先级**：CFF 全局覆盖率/默认上限、动态资源查找与 TypedValue raw 读取、字符串自检残余、
   全 flavor/业务路径验证。1.7.0 已处理其中多项；当前未决项见发布说明。
3. **仍然不做**：VMP、native 运行时保护、RASP、反调试。这些是产品边界，不是隐藏缺陷。
4. **支持风险**：商业产品有支持合同；molt 是 Apache-2.0 社区项目。商业发布需要在团队内明确维护者与升级责任。

### 8.5 字符串加密切入点调研（历史）

2026 年 12 月，某真实工程（AGP 9.3.1 / Gradle 9.5，R8 后 7 个 dex，部分 dex 的 method_ids 已达
65535/65536）在全功能接入字符串加密时失败：`InstructionWriter.writeUshort` 抛出
`Unsigned short value out of range: 65536`。R8 允许 method_ids 贴到 65535；molt 的 post-R8 阶段
新增解密器引用，把已经贴顶的 dex 推过 16-bit method index 上限。DEX 没有 method-jumbo 指令，
无法在 dex 层修补。

主流开源与商业实现都在 **class 层 / R8 前** 加密字符串字面量，使新增解密调用一起进入 R8 的
dex 拆分计算：StringFog/StringFogPro 用 class 层 ASM；Codename One 用 class 层 ASM 并主动跳过
超限字符串；DexGuard 历史上在 class/R8 流水线内，并在触发上限时建议缩小范围；专利
CN114741715A / CN111400736A 描述 class 层 Transform API 拦截。调研当时，molt 是唯一在 post-R8
阶段做这件事的，因此踩坑。

**处理结果。** class 层才是正确架构。2026-12-09 app 通道的字符串加密已迁移到 class 层（ASM，
`Scope.ALL`）；R8 会在 dex 拆分时计算新增的解密调用，post-R8 字符串加密随之关闭。1.6.0 的密钥模型、
ConstantValue 通道与 1.7.0 的严格泄露门禁都建立在这套 class 层实现之上。详见 §3 与 §6。

**相关的运行时按名查找问题。** 资源名混淆与「运行时按名字查资源」的库天然冲突。某真实工程里
一个第三方调试面板库调用 `getIdentifier`；资源改名后 `getString(0)` 抛出
`Resources$NotFoundException`，面板打不开。这是资源名混淆的固有代价，不是 bug；标准解法是
把这类资源写进 `keep.xml`（molt 的 `keepXmlFiles`）。1.6.0 P0-1 已加入 `getIdentifier` 常量的
自动扫描保留（APK/AAB）；需要更强保证的库仍可写 `keep.xml`。

### 8.6 不确定性与未核实项

- DexGuard / DexProtector / LIAPP 等闭源产品的当前内部实现（KDF、密钥长度、native 参与、是否整合 WBC）无公开资料；
  2018–2023 的分析是特定版本样本，不是产品文档。
- 没找到商业工具做 post-R8 DEX flatten 的证据——「没有证据」不等于「不存在」。
- DexCfgObfuscator 的类型分析是 dexlib2 的，没有 ART 侧验证或 coverage 数据；BlackObfuscator 的覆盖/稳定性统计也没有。
- 这些结论来自文档/源码/论文的桌面研究：没有运行任何商业工具，也没有对当前版本做独立基准。
- 大多数公开技术细节早于 2024；当前版本可能不同。
- DexGuard 当前版本号、报价、AAR/JAR 支持和内部实现本次未独立核实；AndResGuard 上游历史未单独确认；
  StringFogPro 的 JAR 支持与测试证据以其 README 为限；Codename One 的控制流强度和 Android 资源覆盖没有官方说明；
  没有与任何竞品在同一业务工程、同一构建、同一设备上的横向基准。

## 9. 首轮调研（2026-12-11）的结论与去向

> 原过程记录已并入本文 §1–§7 与本节（行号、门禁、双 share、FLT、边界、自我纠正等）。
> 这里只补两类：**七项改进的落地现状**，以及**当时提出、尚未被其他章节吸收**的条目。

### 9.1 首轮七项改进的现状

| # | 当时建议（2026-12-11） | 现状 |
|---|---|---|
| 1 | 保留行号 + retrace 支持 | **已落地**：CFF 保留行号（行号随原指令走）；产物缺调试信息时提示加 `-keepattributes SourceFile,LineNumberTable` |
| 2 | 明文泄露门禁 | **已落地**：自检 + `molt.failOnConstantValueLeak`（R2） |
| 3 | L1 谓词改为抗 DSE 形态 | **已实现，opt-in**：`predicateTier=flt`（需 4–6 空闲寄存器；默认仍 `xorShare`） |
| 4 | state 改双 XOR share | **已实施**（D2） |
| 5 | 多 region dispatcher | 未做（D2 的 C 项，收益未验证） |
| 6 | 支持 try/catch 方法平坦化 | **已落地**：DEX 层 flatten 保留异常表并支持 handler 入口，包括 R8 省略 `move-exception` 的 handler；class 层 CFF 在 1.8.0 开发中也已支持 |
| 7 | payload 重定位（fill-array-data / switch） | **已落地**：DEX 层保留 switch/fill-array payload，扩容时重建引用；switch case 边保持直接。class 层 CFF 在 1.8.0 开发中也已支持 switch；fill-array-data 不在 ASM tree 模型内 |

### 9.2 尚未被其他章节吸收的条目

- **alias/trampoline 路径**：DexCfgObfuscator 用"可达的等价 alias/trampoline 路径"替代死分支；
  molt 的 L1 在 1.8.0 开发中已改为 alias 路径（两条路径写入同一个值）。收益仍未验证。
- **switch key 随机化 + padding**：DexCfgObfuscator 对 switch key 做 32 位随机编码并加 padding；
  molt 在 1.8.0 开发中已实现：state key 为互不相同的随机 15 位值（受 `const/16` 限制），payload 前加确定性 NOP padding。
- **3SAT 不透明常量**（Moser 2007）：把常量变成"求解需要解 3SAT"的形式；当时判断是
  "知道有这条路，但大概率不选"（运行时计算 + 体积）。
- **R8 配置分析器**：官方提供 config analyzer 统计过宽 keep 规则；molt 没接这个反馈回路。
- **R8 full mode**：已确认文档未引导用户保留 `android.enableR8.fullMode=false`，并在 COMPATIBILITY 两版写明不要关闭。
- **增量证据 + checksum + 覆盖率/体积 CI gate**：其中自检/泄露门禁已有；覆盖率/体积 gate 还没有。
- **攻击者 triage 的字符统计**：首轮建议把它当门禁维度；已被 R2 否定（对 molt 恒判"未加密"），
  只保留为取证分诊（见 §2.3 / §6.2）。

## 10. 决策票记录

> 本节保留调研地图约束、10 张决策票的结论与关键证据；原始来源 URL 见 §11。

### 10.1 地图约束与范围

- **领域**：Android 构建期混淆——编译期改写 DEX/class/resources，产物即防护，无运行时依赖。
  反调试 / RASP / 反 VM / VMP / native 保护 / 动态 DEX 加载均在范围外。
- **硬约束**：仓库 public，票里不得出现真实工程名、包名、内部路径、设备序列号；结论必须带来源 URL，
  区分一手事实与二手推断；未经核实的个人项目标可信度。
- **产物**：可执行改进清单（依据、成本、风险、验收标准），并汇总为 §10 的决策记录。

### 10.2 票状态与结论摘要

| 票 | 状态 | 结论 |
|---|---|---|
| R1 行号与 retrace | 关闭（1.6 落地） | 两层问题：AGP 默认 keepattributes 不含 `SourceFile`/`LineNumberTable`（实测 mapping 699 条里 686 条原始行号 0:0）——即使不开 CFF 也没行号；CFF 又删 `LineNumberNode`。修复顺序：先补 keepattributes，再修 CFF 保留 LNT。DEX 阶段只能复用 R8 已写入的压缩行号，插入指令复用目标块行号，**不能造新行号/0** |
| R2 明文泄露门禁 | 关闭（1.6 落地） | 唯一可 fail：以变换自己的选择集为基准，在最终 APK/AAB 的所有 `classes*.dex` 上整值精确匹配，阈值 0。全池匹配只能诊断；**字符统计不能当门禁**；日志计数不是证据（UP-TO-DATE 不打印）；失败语义分层；增量用内容哈希；两个前置缺口（ConstantValue、URL 故意不加密） |
| R3 常量分化 | 关闭（1.6 落地） | 默认 per-class 独立随机 key，≤5% 高价值串 per-site；实测每串增量 +29 / +40–61 / +328 B；`d0..dN` 同体轮换无收益；白盒性价比差；R8 会把可折叠字符串连根拔掉，`-keep,includecode` 被忽略 |
| R5 抗 DSE 不透明谓词 | 关闭（D2 采用 B） | 纠正前提：post-R8 注入不会被 R8 删，问题是被符号执行看穿。Z3 5.5.0：`x(x+1)%2!=0` 0.112 s；FLT p=8191（64-bit）>120 s 超时；FLT base 取常量 0.0003 s 即解；hash 型是 48/48 漏报。FLT 约 110–130 指令、450–500 B/站点，需 4–6 个空闲寄存器 |
| R4 放弃去重代价 | 已测量 | 工具已就位（清单 `cnt:` 行 + `scripts/dedup-cost.py`）；sample：30 条明文 / 53 次出现 / 重复 23 → 约 +1.0–1.4 KB。真实工程 1.6 full-feature 基线：6499 distinct / 14964 次出现 / 8465 个重复；全量随机化约增加 0.75–1.1 MB |
| R6 R8 交互 | 关闭（1.7 P0-4） | 带 `-applymapping` 的 AAR 包把私有方法名钉住；AGP 9.1.1 下消费该 AAR 的 app 构建成功，app R8 mapping 把 `allowobfuscation` 探针类放进默认包（默认 repackageclasses 生效）。`shrinkResources` + `optimizedResourceShrinking` + bundle 资源改写构建成功：被引用字符串改名、未引用字符串被收缩。探针：`R6InteractionTest` / `moltObfuscateAgpCompatR6Test`；gate：feature-probe `r6-probe` job。未需要降级 |
| D2 CFF 加固档位 | 关闭（已实施） | 选 B：state 拆成两个 XOR share；FLT 谓词后来作为 opt-in（`predicateTier=flt`，默认关）实现；C/D 未验证 |
| D4 static final String | 关闭（决定已推翻） | 原选 C（明确不加密并记为限制）；12-14 推翻并落地：class 层 ConstantValue 通道 + 门禁，真机 `const=ok`（见 §6.4、§6.8） |
| D1 字符串加密分化 | 已解决（1.7 范围，per-class/per-site） | 每类 key、可选 per-site 与 `decryptVariants` 默认 4 已落地；R4 数据已获得；per-replica 仍未排期 |
| D3 工程化三项 | 已解决 | 1.7 范围已确定；R1/R2 在 1.6 落地，R8 交互体检（R6）现由 P0-4 探针关闭 |

**票状态**：R4 数据已获得；D1 的 per-class/per-site 部分已落地，per-replica 分支仍未排期；R6 与 D3 随 1.7 P0-4 关闭。
**D4 的旧决定已被实现推翻**，以 §6.4 / §6.8 为准。

### 10.3 关键证据

**R1 行号与 retrace。** AGP 8.0.2 默认 `proguard-android-optimize.txt` 的 `-keepattributes` 不含
`SourceFile` / `LineNumberTable`；实际映射 699 条区间里 686 条原始行号是 `0:0`。CFF 另外删除
`LineNumberNode`。修复顺序不可颠倒：先补 keepattributes，再保留 CFF 行号。DEX 阶段插入指令必须复用
目标块行号或干脆不写，不能造新行号/0（否则 retrace 静默输出错误行号）；`DebugWriter` 要求地址非降序。
业界 DexCfgObfuscator 复用原 R8 mapping，不生成第二份 mapping。1.6 已落地 debug-info 覆盖率告警、
CFF 行号保留、app/AAR 两个 retrace 任务。

**R2 明文泄露门禁。** 可 fail 的只有选择集内整值精确匹配（阈值 0）；全池匹配只做诊断；字符统计不能做
门禁（molt 策略会跳过 URL/路径和纯标识符，且密文不可打印，统计恒判"未加密"）；日志计数不是证据
（任务 UP-TO-DATE 时不打印）。失败语义分层：site-scoped 精确命中/覆盖不全/证据缺失或解析失败 → fail；
全池匹配、资源表与未命中清单的 assets、统计 → warn/report；`gate=fail|warn|off` 显式，warn 写
`PASS_WITH_WARNINGS`。白名单必须复用变换的同一决策函数。增量用排序后的 dex 哈希 + 配置摘要 +
工具/gate 版本，不用整包 APK 字节（签名/对齐会变），命中则复用报告，证据缺失/损坏 fail closed。
门禁一上线就会暴露两个前置缺口：`static final String` 未加密、URL 故意不加密。1.6 已按此落地
APK/AAB 与 AAR/JAR class-file 两套检查、证据复用与真实泄漏/空清单夹具。

**R3 常量分化。** 实测（R8 9.2.4 合成 app，600 条字符串 / 总 17,031 字符 / 平均 28.4 字符）：
PerApp 单 key + 共享 helper 50,468 B（+29.4 B/串）；PerClass 20 类各一套 key 69,620 B（+61.3 B/串，
按串长归一化约 +40 B）；PerSite 每串一个方法 + 3 个 int 数组 229,752 B（+328.2 B/串）；外推到
5,000 条/100 类约 per-app +145 KB、per-class +200 KB、per-site +1.3–1.6 MB。关键判断：
per-class 若从同一 seed 派生，秘密仍是 1 份；`d0..dN` 同体轮换没有实质收益；per-site 卡的是工程量，
它阻止"一份 key 通吃"而不是阻止解密；白盒在字符串场景性价比差（Chow 白盒 AES-128 表约 752 KB、
约 10× 慢、存在 code lifting）。R8 风险：不会"破解"加密，但会删反射入口/内联 helper/复制 key 引用/
shrink 未用副本；可折叠字符串会被连根拔掉（实测 DEX 只剩 816 B），`-keep,includecode` 被 R8 9.2.4
忽略；只能靠产物验证或 R8 之后处理。证据边界：3–10 副本数字未逐字核对、论文针对数值常量、
DEX 数字来自合成 app。1.6 已落地每类独立 key、per-site、主密钥不进 dex 与产物自检。

**R4 放弃字符串池去重。** 工具：清单 `cnt:<digest>:<count>:<length>` + `scripts/dedup-cost.py`。
sample googleRelease：30 条去重明文、53 次出现、重复 23 次，全部随机化估算 +1.0–1.4 KB；最大重复
串出现 19 次（长度 15）。支持 `--keep-high N` 只随机化低频串。真实工程 1.6 full-feature 基线：6499 distinct / 14964 次出现 / 8465 个重复；全量随机化约增加 0.75–1.1 MB。

**R5 抗 DSE 不透明谓词。** Z3 5.5.0 实测：`x(x+1)%2 != 0` 0.112 s；FLT p=3/7/31 为 0.01/0.03/0.21 s；
FLT p=8191（32-bit）40.4 s、（64-bit）>120 s；FLT base 取常量 0.0003 s 即解；纯 hash 是 48/48 漏报。
推荐主力 FLT（p=8191、64 位、13 轮 square-and-multiply，约 110–130 指令/450–500 B 每站）；
B 位循环 popcount（约 150 指令/600 B）；C 时间/identity 种子只对静态符号执行有效。
DEX 硬约束：`const-wide` 10 B、`const/16` 4 B、`if-eqz` 偏移仅 ±32K code units；long 算术无立即数；
最大工程约束是寄存器（FLT 需 4–6 个空闲寄存器；DEX flatten 可复用一个已死整数寄存器作 switch state，但没有面向 4–6 个寄存器的通用分配或溢出策略）。
检测工具：DeBogus/CaDeCFF 对 L1 秒删、FLT 大概率超时；Julian 无一手来源，不采信。
Caveat：FLT 已知定理可被领域性重写绕过，Z3 数据是本机单查询、未在真实 DEX DSE 工具上复测。

**R6 R8 交互。** 已核实：`-repackageclasses` 在库构建期规则而非 consumer 规则、不违规。
`R6InteractionTest` 实测 AGP 9.1.1：AAR 包经 `aarPackage.mappingFile`（`-applymapping`）钉住私有方法名；
消费该 AAR 的 app 构建成功，其 mapping 把 `allowobfuscation` 探针类放进默认包，确认默认 repackaging 生效。
资源侧在 `shrinkResources=true`、`android.r8.optimizedResourceShrinking=true` 下构建 release APK 成功；
被引用字符串在 `resources-mapping.txt` 中保留并改名，未引用字符串被收缩移除。两个探针在 AGP 9.1.1 与 9.3.1
通过；`moltObfuscateAgpCompatR6Test` 已接入 feature-probe 的 `r6-probe` job（release-gate 依赖），
`tools/agp-compat.sh` 为 AGP 9.1+ 输出 R6 列。无需降级或静默跳过。

### 10.4 决策票（D1–D4）

- **D2（CFF 加固档位）**：选 B——`state` 拆成 `stateA`/`stateB`，`stateA ^ stateB == 块号`；
  每次跳转写两条 share，dispatch 处 `ILOAD/ILOAD/IXOR/TABLESWITCH`；`push` 扩到 SIPUSH。
  已实施，13 例单测含语义与形态验证。FLT 谓词后来已实现为 opt-in（默认关）；C（多 region）已在 class 层实现（块数足够时拆两组 dispatch，单测覆盖），
  D（try/catch）也已在 1.8.0 开发中支持（DEX 层 flatten 早已支持）。
- **D4（static final String）**：原选 C（不加密并记为限制）被推翻。最终在 class 层实现
  ConstantValue 通道（初值换密文 + `<clinit>` 还原），带产物门禁；踩坑记录见 §6.4。
- **D1（字符串加密分化）**：R3 方向已落地 per-class 独立 key + per-site；R4 真实工程数据已获得，
  `decryptVariants`（默认 4）仍作为入口轮换存在；per-replica 未排期。
- **D3（工程化三项）**：R1/R2 已在 1.6 落地；R6 已由 1.7 P0-4 关闭；1.7 范围已记录在 roadmap 中。

### 10.5 尚未指定 / Out of scope（原地图）

- 未指定：AAB 时代 arsc 混淆能做到哪一步、assets 加密的运行时读取完备性；
  flatten 真机验证方案（属 task，依赖设备）；寄存器配额（R5 的 4–6 个与 per-class 密钥插入的冲突）；
  "入口轮换"的处置；门禁对资源表与 assets 的跨通道覆盖边界；R2 否掉字符统计后是否需要"可刻画性"指标。
- 范围外：反调试/RASP/反 VM；VMP/代码虚拟化；native 保护与 `.so` 运行时解密加载；
  动态 DEX 加载/把代码藏进 assets（审核风险与不可控 native 崩溃）。

## 11. 引用

**官方文档**
- DEX 格式 — https://source.android.google.cn/docs/core/runtime/dex-format
- Dalvik 字节码 — https://source.android.google.cn/docs/core/runtime/dalvik-bytecode
- AAB 格式 — https://developer.android.google.cn/guide/app-bundle/app-bundle-format
- R8 keep rules — https://developer.android.com/topic/performance/app-optimization/keep-rules-overview
- R8 full mode — https://developer.android.com/topic/performance/app-optimization/full-mode
- R8 优化（含 64K）— https://developer.android.com/build/multidex
- keepattributes 全局选项 — https://developer.android.com/topic/performance/app-optimization/global-options
- 库作者优化要求 — https://developer.android.com/topic/performance/app-optimization/library-optimization
- retrace — https://developer.android.com/topic/performance/app-optimization/troubleshoot-the-optimization
- Gradle 增量构建 — https://docs.gradle.org/current/userguide/incremental_build.html

**工具与实现**
- DexCfgObfuscator — https://github.com/w296488320/DexCfgObfuscator
- DexCfgObfuscator 中文文档 — https://github.com/w296488320/DexCfgObfuscator/blob/main/doc/README_CN.md
- StringFog — https://github.com/MegatronKing/StringFog
- android-security-handbook（含 triage 脚本）— https://github.com/harshdhamaniya/android-security-handbook
- smali / dexlib2 — https://github.com/google/smali
- ProGuard 配置与优化 — https://www.guardsquare.com/manual/configuration/usage

**论文**
- Quarkslab, *Practical Android Software Protection in the Wild* — https://blog.quarkslab.com/practical-android-software-protection-in-the-wild-an-appetizer.html
- CaDeCFF — https://dl.acm.org/doi/pdf/10.1145/3545258.3545269
- Anti-DSE opaque predicates (2025) — https://www.sciencedirect.com/org/science/article/pii/S1546221825005065
- Bi-opaque predicates (IEEE 2018) — https://ieeexplore.ieee.org/abstract/document/8416525
- Collberg et al. 1998 — https://dl.acm.org/doi/10.1145/268946.268962
- Kovacheva, *Efficient Code Obfuscation for Android* — https://www.cryptolux.org/images/9/94/Alexandrina-thesis.pdf
- IAIT 2013 会议版 — https://link.springer.com/chapter/10.1007/978-3-319-03783-7_10
- CoT-based deobfuscation — https://arxiv.org/html/2604.15390
- Android 软件保护分类学 — https://dl.acm.org/doi/pdf/10.1145/3757735
- Hybrid Code Lifting on Space-Hard Block Ciphers — https://tches.iacr.org/index.php/ToSC/en/article/view/9861

**其他**
- R8 retrace 文档 — https://r8.googlesource.com/r8/+/refs/heads/main/doc/retrace.md
- 阿里云 RUM 符号表说明 — https://www.alibabacloud.com/help/en/cms/cloudmonitor-2-0/symbole-table-file-overview
- 白盒 code lifting 专利 — https://patents.google.com/patent/US20150312042A1/en

**竞品与首轮调研的原始来源**（原分散报告已并入 §8/§9 后删除；链接取自原报告）

*竞品调研 · 控制流平坦化（原 research/2026-12-control-flow-flattening-competitors.md）*
- reference card 6.0.24 — http://ftp.icm.edu.pl/packages/Hacked%20Team.git/core-android/RCSAndroid/antlibs/DexGuard6.0.24/docs/refcard.html
- DexGuard manual — http://ftp.icm.edu.pl/packages/Hacked%20Team.git/core-android/RCSAndroid/antlibs/historic/DexGuard5.5.72/docs/introduction.html
- Zelix flow obfuscation — http://www.zelix.com/klassmaster/featuresFlowObfuscation.html
- Allatori flow obfuscation — https://allatori.com/features/flow-obfuscation.html
- method_verifier.cc — https://android.googlesource.com/platform/art/+/refs/heads/main/runtime/verifier/method_verifier.cc
- reg_type.cc — https://android.googlesource.com/platform/art/+/refs/heads/main/runtime/verifier/reg_type.cc
- register_line.cc — https://android.googlesource.com/platform/art/+/refs/heads/main/runtime/verifier/register_line.cc
- Kumar and Kurian — https://arxiv.org/abs/1809.11037
- ASM ClassWriter — https://asm.ow2.io/javadoc/org/objectweb/asm/ClassWriter.html
- d8 — https://developer.android.com/tools/d8
- SMA 2020 — https://dl.acm.org/doi/10.1145/3426020.3426089
- JVMS 4.7.4 — https://docs.oracle.com/javase/specs/jvms/se25/html/jvms-4.html#jvms-4.7.4
- 10.1016/j.cose.2016.05.003 — https://doi.org/10.1016/j.cose.2016.05.003
- Deoptfuscator — https://doi.org/10.1109/ACCESS.2022.3181373
- CaDeCFF — https://doi.org/10.1145/3545258.3545269
- Obfuscapk README — https://github.com/ClaudiuGeorgiu/Obfuscapk
- BlackObfuscator README — https://github.com/CodingGay/BlackObfuscator
- FlowObfuscator — https://github.com/CodingGay/BlackObfuscator/blob/master/dex-obfuscator/src/main/java/top/niunaijun/obfuscator/chain/FlowObfuscator.java
- IfObfuscator.java — https://github.com/CodingGay/BlackObfuscator/blob/master/dex-obfuscator/src/main/java/top/niunaijun/obfuscator/chain/IfObfuscator.java
- issue #24 — https://github.com/CodingGay/BlackObfuscator/issues/24
- DexCfgObfuscator docs — https://github.com/w296488320/DexCfgObfuscator/blob/main/doc/README_EN.md
- CfgFlattener — https://github.com/w296488320/DexCfgObfuscator/blob/main/src/main/groovy/com/hunter/dexcfgobf/CfgFlattener.java
- ControlFlowFlattener.java — https://github.com/w296488320/DexCfgObfuscator/blob/main/src/main/groovy/com/hunter/dexcfgobf/ControlFlowFlattener.java
- DexFileObfuscator.java — https://github.com/w296488320/DexCfgObfuscator/blob/main/src/main/groovy/com/hunter/dexcfgobf/DexFileObfuscator.java
- config — https://github.com/w296488320/DexCfgObfuscator/blob/main/src/main/groovy/com/hunter/dexcfgobf/ObfuscatorConfig.java
- VerifierTypeSeparator.java — https://github.com/w296488320/DexCfgObfuscator/blob/main/src/main/groovy/com/hunter/dexcfgobf/VerifierTypeSeparator.java
- IEEE, 2016 — https://ieeexplore.ieee.org/document/7790231
- IEEE, 2018 — https://ieeexplore.ieee.org/document/8650141
- abstract — https://oar.a-star.edu.sg/communities-collections/articles/13552
- DashO control flow obfuscation — https://preemptive.com/dasho/pro/10.0/userguide/en/understanding_obfuscation_control.html
- PyPI — https://pypi.org/project/deoptfuscator/
- AOSP — https://source.android.com/docs/core/runtime/dalvik-bytecode
- DEX format — https://source.android.com/docs/core/runtime/dex-format
- DEX optimization — https://www.guardsquare.com/blog/dexguard-82-released
- Dalvik support statement — https://www.guardsquare.com/blog/dexguard-protecting-kotlin-apps-2016
- factsheet — https://www.guardsquare.com/hubfs/Website/Resources/Fact%20sheets/NEW_factsheet-DexGuard-2024.pdf

*竞品调研 · 字符串加密密钥保护（原 research/2026-12-string-encryption-key-protection.md）*
- ASTANA — https://arxiv.org/abs/2104.02612
- product page — https://b.360.net/product-center/360-mobile-security/android
- Lexfo 2022 — https://blog.lexfo.fr/dexguard.html
- Android Keystore — https://developer.android.com/privacy-and-security/keystore
- DexProtector 11 — https://dexprotector.com/blog/dexprotector-11-released
- LIAPP analysis — https://doi.org/10.34726/hss.2023.113493
- DCA, 2015/CHES 2016 — https://eprint.iacr.org/2015/753
- Banik et al. 2017 — https://eprint.iacr.org/2017/183
- BlackObfuscator README — https://github.com/CodingGay/BlackObfuscator
- RandomKeyGenerator — https://github.com/MegatronKing/StringFog/blob/master/stringfog-core/src/main/java/com/github/megatronking/stringfog/plugin/kg/RandomKeyGenerator.java
- XOR implementation — https://github.com/MegatronKing/StringFog/blob/master/stringfog-ext/xor/src/main/java/com/github/megatronking/stringfog/xor/StringFogImpl.java
- embedded key literal — https://github.com/codenameone/CodenameOne/blob/master/maven/cn1-hardening/src/main/java/com/codename1/hardening/StringEncryptTransform.java#L1477-L1490
- key derivation — https://github.com/codenameone/CodenameOne/blob/master/maven/cn1-hardening/src/main/java/com/codename1/hardening/StringEncryptTransform.java#L1601-L1608
- transform source — https://github.com/codenameone/CodenameOne/blob/master/maven/cn1-hardening/src/main/java/com/codename1/hardening/StringEncryptTransform.java#L58-L62
- README — https://github.com/pangu-immortal/stringfogpro/blob/fac890a09d5a47c485e4ef56ad3f85b531353a5f/README_EN.md
- String Encryption guide — https://liapp.lockincomp.com/features/obfuscation
- DexProtector CryptoModule — https://licelus.com/products/dexprotector/cryptomodule
- docs — https://licelus.com/products/dexprotector/docs/android/introduction-to-dexprotector
- Stringer — https://licelus.com/products/stringer-java-obfuscator/docs/introduction-to-stringer
- XTD Whitebox — https://protectmyapp.com/cybersecurity/whitebox-cryptography/
- Google Play Help — https://support.google.com/googleplay/android-developer/answer/10183279
- config docs — https://support.preemptive.com/hc/en-us/articles/32026836485393-Configuring-String-Encryption
- Bangcle — https://www.bangcle.com/news/detail/24/1541.html
- App Hardening guide — https://www.codenameone.com/developer-guide/app-hardening/
- Guardsquare 2023 — https://www.guardsquare.com/blog/android-security-misconceptions
- NDK add-on — https://www.guardsquare.com/blog/dexguard-ndk-add-on-20
- Guardsquare 2017 — https://www.guardsquare.com/blog/gdpr-and-mobile-application-protection
- DexGuard page — https://www.guardsquare.com/dexguard
- factsheet — https://www.guardsquare.com/hubfs/Website/Resources/Fact%20sheets/NEW_factsheet-DexGuard-2024.pdf
- ProGuard FAQ — https://www.guardsquare.com/manual/faq
- acquisition announcement — https://www.guardsquare.com/press-release/guardsquare-acquires-verimatrix-xtd
- pluggable encryption — https://www.guardsquare.com/press-release/guardsquare-introduces-pluggable-encryption
- iJiami — https://www.ijiami.cn/enwhiteBox
- UI guide — https://www.preemptive.com/dasho/pro/10.3/userguide/en/ui_main_string_encryption.html
- Check Point, VB2018 — https://www.virusbulletin.com/uploads/pdf/magazine/2018/VB2018-Moses-Mordekhay.pdf

*首轮调研（原 RESEARCH-2026-12-obfuscation.zh-CN.md）*
- keep 规则指导 — https://android-developers.googleblog.com/2025/11/configure-and-troubleshoot-r8-keep-rules.html
- R8 官方优化文档 — https://developer.android.com/topic/performance/app-optimization/enable-app-optimization
- apk-obfuscation-triage.sh — https://github.com/harshdhamaniya/android-security-handbook/blob/main/40-Obfuscation/scripts/apk-obfuscation-triage.sh
- Moser 2007 的 3SAT 不透明常量 — https://www.aspire-fp7.eu/sites/default/files/D2.08-ASPIRE-Offline-Code-Protection-Report.pdf
- 火山引擎文章 — https://www.volcengine.com/article/3398424

**并入 §8.3/§8.4 的竞品刷新来源（2026-12-16）**
- Discover DexGuard — https://www.guardsquare.com/discover-dexguard
- Guardsquare Android/iOS 更新（app bundle 支持）— https://www.guardsquare.com/blog/guardsquare-announces-updates-to-android-and-ios-mobile-app-security-solutions
- DexGuard 8.7 / NDK Add-on 4.0 — https://www.guardsquare.com/blog/dexguard-87-and-ndk-addon-40-released
- DexGuard 数据表 — https://www.entrust.cn/sites/default/files/documentation/datasheets/iam-dexguard-ds.pdf
- AabResGuard（已归档）— https://github.com/bytedance/AabResGuard
- Codename One App Hardening 产品说明 — https://beta.codenameone.com/blog/app-hardening-cross-platform/
- DexGuard method-index 溢出讨论 — https://stackoverflow.com/questions/40217563

---

## 12. 1.6.0 工程记录

> 1.6.0 的实现/升级/验证说明在 [releases/1.6.0.zh-CN.md](releases/1.6.0.zh-CN.md)；
> 这里保留规划中仍有价值的背景、调查与未完成项。

### 12.1 背景：真实工程暴露的问题

1.3.0 的经验是 "sample stayed green for months; the first real project exposed 3 problems in one day"。
1.5.0 又暴露四条未修问题，它们构成本版目标：

| # | 版本 | 问题 | 性质 | 1.6.0 结果 |
|---|---|---|---|---|
| 1 | 1.5.0 | 资源名混淆 → 运行时按名查找失败，调试面板崩溃 | 兼容性 | P0-1 已修（APK/AAB）；2026-12-16 真实工程全功能构建/启动通过；1.7.0 P0-2 将 21 个未反查名字分类为平台 12 / 三方 9 / 应用自有 0 |
| 2 | 1.4.0 | 源码注释含真实接入工程标识，随 sources jar 永久发布 | 工程治理 | P0-2 已修（publish 前置扫描） |
| 3 | 1.3.0~1.5.0 | 控制流三功能的能力边界与文档描述不一致 | 能力/文档 | P0-3：CFF 默认值修正；`dexPerturb` legacy；flatten 暂停 |
| 4 | 1.3.0~1.5.0 | 字符串加密把 key 嵌在密文里，强度实际为 0 | 安全 | P0-4 已修（密钥模型 + ChaCha20 + ConstantValue + per-site + 自检） |

### 12.2 DEX 层 flatten 调查与 1.7.0 重启

- 1.6.0 末期，实现接在内部开关 `molt.dexControlFlow.flatten`（默认关）之后，DSL 未暴露；`goto` 与条件跳转均可改写，
  有逐方法回退与 7 类 skip 计数。
- 第一次真机验收失败：平坦化作用到插件生成的 ChaCha20 helper，ART 报
  `VerifyError ... register v11 has type Conflict but expected Integer`。
- 加生成包排除（`shell/fog` / `shell/fogassets` / `shell/junk`）后 sample 上平坦化=0；
  加 keep 住的 `FlattenProbe` 后 `flatprobe=ok`、`flatsem=ok`，首次在 ART 上跑通简单方法。
- 根因确认：共享 dispatcher 让所有块互为前驱，ART 在 label 处合并寄存器类型——
  narrow 与 wide 混用会 Conflict。已加 `mixed-register-kinds` 守卫，并把 `invoke-*` 改为按签名判参数种类
  （J/D 占两格、L/[ 为引用）加 `move-exception`。守卫后真机复验全绿。
- **1.6.0 暂停状态（历史）**：剩余风险是引用类型的类层次合并未覆盖（String vs Integer 合并后当具体类型用），
  重启需要 verifier 级类型/生命周期分析或换设计（寄存器溢出 / 仅原语方法）。
- 1.6.0 末期，价值侧同样没有数据支撑：class 层 CFF 已提供平坦化能力且真机验过，DEX 层 flatten 的增量收益未测。
- **2026-12-16 决策：1.7.0 重启并作为 P0 主轴**。用户明确要求把 DEX 层 flatten 深入做；
  设计、类型分析路线、覆盖和真机验收见 [ROADMAP](ROADMAP.zh-CN.md) 与
  [design/DEX-FLATTEN.zh-CN.md](design/DEX-FLATTEN.zh-CN.md)。
- **当前状态（1.7.0）：** flatten 已作为 opt-in 的 `dexControlFlow.flatten` 公开；当前 full-feature 覆盖
  91,579 个方法（共享 45,672 + 分区 45,907）。见 [DEX-FLATTEN](design/DEX-FLATTEN.zh-CN.md)
  与 [1.7.0 发布说明](releases/1.7.0.zh-CN.md)。

### 12.3 CI 稳定性（P1-1）

- **runtime-smoke 长期红已定位并修复（12-15）**：失败点是 `regression.sh --consumer`
  （74 通过 / 3 失败），不是模拟器或插件逻辑。`scripts/regression.sh` 的 G32 系列把
  `DEXDUMP` 硬编码成 `$HOME/Library/Android/sdk/build-tools/*/dexdump`（macOS 路径）；
  Linux runner 上为空，连锁导致 G32 / G32b / G32c 三项失败。同处的 `AAPT2` 也改成
  `android_tool` 查找（`ANDROID_HOME` / `ANDROID_SDK_ROOT` / `PATH`）。
  修复：`4933b27`。验证：本地 `regression.sh --consumer` 76/0；CI Feature Probe 与
  AGP Compatibility Probe 均 success（run 49561754602 / 49561754526）。
- 1.5.0 发版时四个 job 同时红：publish / extra-checks 的 Maven Central 429 已用 GCS 镜像 + 瞬态重试修复；
  `agp-matrix` 冷缓存偶尔耗时偏长。
- 2026-12-17 CI artifact 复核：job-logs REST 接口需要管理员权限，但失败 job 的 artifacts 可通
  过公开 artifact 镜像下载（本次用 nightly.link）。`probe-results-F01-overlay-rename`、`probe-results-F06-arsc-aab`、
  `agp-compat-results-8.13.2` 都显示同一个嵌套 Gradle 失败：解析
  `org.jetbrains.kotlin:kotlin-stdlib-jdk8:1.8.0`（`com.google.firebase:firebase-crashlytics-gradle:3.0.3`
  的传递依赖）时，`repo.maven.apache.org` 返回 HTTP 429 Too Many Requests。失败发生在 fixture
  配置阶段、任何 molt 逻辑之前。TestKit fixture 使用隔离的 per-project Gradle user home，
  setup-gradle cache 覆盖不到这些下载；既有 gate 网络重试也无法越过持续 429。
  AGP Compatibility Probe 在 `062daf1` 的 unit 单次失败在下一提交同代码通过，仍是独立的偶发。
- 修复（本地，尚未推送）：两个 probe workflow 将 `MOLT_PROBE_MAVEN_MIRROR` 指向 Google GCS
  的 Maven Central 镜像（与 publish-central 同源），使 fixture 在 google()/mavenCentral()
  之前尝试该镜像；同时移除 feature-probe-gate 重复的 setup-gradle 步骤。断言与既有网络重试
  行为不变。带该 env 的 F06 与 AGP smoke 本地复跑通过；远端 CI 待推送后验证。
- 诊断：job logs API 需要管理员权限；失败 artifacts 保留嵌套构建日志（本次根因即从中确认）。
  `4f12bb8` 让 runtime-smoke 各子命令日志落盘并写
  annotation，`12a72b0` 让失败项单独写入 annotation（并在 artifact 保留日志）。
  `continue-on-error` 掩盖 conclusion 的问题已由 probe gate 打印 outcome 补齐。
- 决策：**不加重试、不把 runtime-smoke/agp-matrix 移出 release-gate**；F06/AGP smoke 已定位为 fixture 依赖解析的 Maven 429，并已改用 GCS 镜像，远端 CI 复验仍待执行。

### 12.4 P1-2 与 backlog

- **Compose 与 JNI-heavy 形态**（ROADMAP「完整度的边界」）：已用现有真实工程验证
  （Compose BOM、192 个 `@Composable`/`setContent` 源文件；full-feature 构建、全类 ART
  verify、Compose 页面；每 ABI 25 个 `.so`、527 个 native 方法声明、native 库
  未变且日志无 JNI 失败）。KMP 仍未验证；验收沿用 ROADMAP「新功能准入条件」的五条门槛。
- **P2 backlog（未排期）**：Full L2 substitution（需活跃变量分析）、PNG lossless 压缩（纯体积）、
  per-replica（R4 数据已获得；未排期）、3SAT 不透明常量（大概率不选）。
- **不在 1.6 范围**：VMP / native / RASP 等新混淆类别（见 ROADMAP「明确不做的方向」）。
