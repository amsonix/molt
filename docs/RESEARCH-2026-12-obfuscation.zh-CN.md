# 混淆 / 加密 / 反逆向调研（2026-12）

> 目的：找出可以提升 molt 能力的**可落地**方法，而不是复述竞品。
> 方法：web 检索 + 一手来源（GitHub 仓库、论文、厂商文档）。
> 结论先行：**最有价值的不是"更强的算法"，而是三个工程缺口**——行号/retrace、明文泄露门禁、
> verifier 感知回退。算法侧真正值得改的是不透明谓词与 state 变量形态。

## 1. 最有价值的发现：DexCfgObfuscator

[仓库](https://github.com/w296488320/DexCfgObfuscator)（Android Gradle 插件，R8 后处理）

它和 molt 解决的问题几乎完全重合：`ALL` scope 的字符串加密（D8/R8 前）+ DEX 控制流平坦化
（D8/R8 后）。区别于 molt 的工程细节如下——**这些正是 molt 缺的**：

| 它做的 | molt 现状 | 性质 |
|---|---|---|
| 保留崩溃诊断所需的**最小行号程序**，并注册 `retrace<Variant>DexStackTrace` 任务 | **CFF 直接删掉 LineNumberTable**（`CffClassTransformer.kt:175`） | **生产可用性硬伤** |
| 重新解析最终 DEX，验证寄存器 / 分支 / payload / handler / try range | 只验证"能序列化" | 正确性 |
| **明文泄露门禁**：扫最终 DEX 的运行时字符串载荷，选中加密却仍可读就 fail | 无 | 可证明性 |
| `verifier-aware` 保守回退（verify 失败即回退并计数） | 有逐方法回退，但非 verifier 驱动 | 稳健性 |
| **2–4 个独立 sparse-switch dispatcher region** | 单一 if 链 dispatch | 抗模式识别 |
| state 存成**两个 XOR share**，只在短时 dispatch 内重建 | 单个寄存器明文存 state | 抗数据流分析 |
| 用**可达的等价 alias/trampoline 路径**，不只靠死分支 | L1 用死分支（`const/16 v,0; if-eqz`） | **抗符号执行** |
| switch key 随机 32 位编码 + padding；payload 重定位 | 不处理 payload；跳过 switch 方法 | 覆盖面 |
| 保留/重建 try range 与 catch handler | **跳过含 try/catch 的方法** | 覆盖面 |
| 增量证据 + checksum + 覆盖率/体积 CI gate | 有 mapping 与验证，无 leak gate | 工程化 |

## 2. 学术侧：攻击方法决定了该往哪加固

### 2.1 CFF 的去混淆：state 变量是主攻击面

CaDeCFF 的方法（[ACM](https://dl.acm.org/doi/pdf/10.1145/3545258.3545269)）：
**用数据流分析定位 state 变量** → 选择性符号执行恢复有用块 CFG → 二叉树代码生成回填。

**含义**：只要 state 是一个"被反复赋值、且值决定跳转"的单变量，就会被数据流分析锁定。
DexCfgObfuscator 的"双 XOR share + 短时重建"正是针对这一点——不是玄学，是被论文验证过的反制。

### 2.2 不透明谓词：molt 目前用的是**最简单**的形态

| 论文 | 方法 | 对 molt 的意义 |
|---|---|---|
| [Collberg 1998](https://dl.acm.org/doi/10.1145/268946.268962) | 不透明谓词开创性工作 | 我们的 `if-eqz` 是它列出的最初级形态 |
| [Bi-opaque predicates (IEEE 2018)](https://ieeexplore.ieee.org/abstract/document/8416525) | 抗符号执行的双不透明谓词 | 需要引入"求解器难以判定"的数学性质 |
| [Anti-DSE opaque predicates (2025)](https://www.sciencedirect.com/org/science/article/pii/S1546221825005065) | **单向函数**（hash + 对数变换）让约束求解器无法生成可行输入；**路径爆炸**谓词 | 可直接照搬思路：用 `Math.log`/hash 构造的恒真条件 |

### 2.3 新威胁：LLM 做去混淆

[Analyzing CoT in Control Flow Deobfuscation](https://arxiv.org/html/2604.15390)：用大模型
识别 dispatcher 构造、抽取 state 变量、识别不透明谓词模式。

**含义**：**单一 dispatcher + 简单谓词**这类"形状特征"正在变成 LLM 的免费午餐。多 region、
异构谓词、避免固定模式，重要性上升。

### 2.4 生产环境的确证：符号表/行号还原是刚需

[阿里云 RUM 符号表文档](https://www.alibabacloud.com/help/en/cms/cloudmonitor-2-0/symbole-table-file-overview)
明确：生产构建经压缩/混淆/去调试信息后，堆栈只剩混淆名或地址，必须上传符号表才能还原
文件/方法/行号。

**含义**：molt 的 mapping 文件只解决**类/方法名**，**不解决行号**。而 CFF 删行号表之后，
即使有 mapping 也无法还原到源码行——这是线上排障的实质损失。

## 3. 边界侧：Quarkslab 的实测印证了 molt 的定位

[Practical Android Software Protection in the Wild](https://blog.quarkslab.com/practical-android-software-protection-in-the-wild-an-appetizer.html)
（2025，32 页综述 + 约 250 万 app 实测）把保护分为：环境检查、混淆、程序加载滥用。
其技术清单包括 packers、反调试、反 VM、CAPTCHA、hash 完整性校验、签名校验、安装来源校验、
steganography 藏代码、动态 DEX 加载等。

**这些几乎全部落在 molt 的"明确不做"清单里**（VMP / native / RASP / 动态加载）。
调研结论**支持**既有定位：molt 不该去追这些，而应把构建期这一层做扎实。

---

## 4. 可落地到 molt 的改进（按性价比排序）

| # | 改进 | 来源 | 成本 | 风险 | 价值 |
|---|---|---|---|---|---|
| 1 | **保留行号 + retrace 支持** | DexCfgObfuscator / 阿里云 | 1–2 天 | 低 | **最高**：不给行号，混淆后线上崩溃不可诊断 |
| 2 | **明文泄露门禁** | DexCfgObfuscator | 0.5–1 天 | 低 | 高：能证明"加密真的生效"，而不是靠日志计数 |
| 3 | **L1 谓词改为抗 DSE 形态** | 2025 anti-DSE 论文 | 2–3 天 | 中 | 高：现有谓词是教科书级可破 |
| 4 | **state 改双 XOR share** | DexCfgObfuscator / CaDeCFF | 1–2 天 | 中 | 中高：直接对抗数据流分析 |
| 5 | **多 region dispatcher** | DexCfgObfuscator | 2–3 天 | 中 | 中：抗模式识别与 LLM |
| 6 | **支持 try/catch 方法的平坦化** | DexCfgObfuscator | 3–5 天 | **高** | 中：当前覆盖率损失大，但异常表重算极易出 VerifyError |
| 7 | payload 重定位（fill-array-data / switch） | DexCfgObfuscator | 3–5 天 | 高 | 中：扩大覆盖面 |

**建议顺序**：1 → 2 → 3 → 4 →（5/6/7 视需求）。

前两项是**工程缺口**，不改混淆强度也能立刻提升可用性与可信度；3、4 才是真正提高对抗
符号执行/数据流分析的强度。

## 4.1 第二轮调研补充（2026-12-11 晚）

### 4.1.1 常量隐藏：比"XOR 拆分"强一个维度

[cryptolux 论文](https://www.cryptolux.org/images/9/94/Alexandrina-thesis.pdf)描述的 opaque constant 手法：

- 去掉重复数值 → 随机打乱 → 变换隐藏真实值（XOR 一次、XOR 两次、线性映射）
- **同一个应用里生成 3–10 个副本**，每个副本重新选择打乱方式与变换组合

对照 molt：`A/B/C` 三段拆分是**单一份**，所有调用点共用。DexCfgObfuscator 的 per-site key
和这份材料指向同一件事——**按调用点/按类分化**才是关键，只换方法名不够。

更高一档是 [Moser 2007 的 3SAT 不透明常量](https://www.aspire-fp7.eu/sites/default/files/D2.08-ASPIRE-Offline-Code-Protection-Report.pdf)：
把常量变成"求解需要解 3SAT（NP-完全）"的形式。代价是运行时计算和体积，对 DEX 场景未必划算，
属于"知道有这条路，但大概率不选"。

### 4.1.2 R8 自身：我们可能没吃透基线

[R8 官方优化文档](https://developer.android.com/topic/performance/app-optimization/enable-app-optimization)与
[keep 规则指导](https://android-developers.googleblog.com/2025/11/configure-and-troubleshoot-r8-keep-rules.html)的关键事实：

| 事实 | 对 molt 的含义 |
|---|---|
| AGP **9.1** 起默认 `repackageclasses`（类移到顶层未命名包） | 与 molt 的类名混淆叠加，需要验证不冲突 |
| AGP **9.0** 起默认 optimized resource shrinking | 资源被纳入代码引用图，与资源名混淆有交互 |
| 库**不得**提供宽泛或整包 keep 规则，否则阻碍所有使用方优化 | molt 的 AAR 通道要自查 |
| 官方提供 **R8 配置分析器**统计过宽 keep 规则 | 我们没有接这个反馈回路 |
| full mode 要求移除 `android.enableR8.fullMode=false` | 需确认文档里没让用户保留该开关 |

### 4.1.3 自我纠正：两处我一度以为是问题，核实后不是

- **Kotlin `@Metadata` 泄露类名**：确实有这种攻击面（[火山引擎文章](https://www.volcengine.com/article/3398424)），
  但 molt 有 `KotlinMetadataRewriter`，是**重写**不是保留，类名会被替换。
- **AAR 的 `-keep class ...shell.fog.** { *; }` 是否过宽**：CLI 侧用的是
  `-keep,allowobfuscation`（正确）。fog 类需要保留结构以防 R8 内联掉解密逻辑，
  这条 wide keep 有其必要性，不属于违规。**我不该在没读实现前就断言"违规"。**

### 4.1.4 攻击者的检测手法可以直接变成我们的门禁

[apk-obfuscation-triage.sh](https://github.com/harshdhamaniya/android-security-handbook/blob/main/40-Obfuscation/scripts/apk-obfuscation-triage.sh)
的做法：对每个 dex 提取长度 ≥5 的可打印 ASCII，按类别统计（URL、路径、单词、base64 样、hex 样）。
若"完全提取不到可打印串"则判定已加密。

**这正好是明文泄露门禁应有的维度**：不只看"某个明文还在不在"，还要看
**残留的字符统计特征**是否仍能在不解密的情况下刻画应用行为（URL/路径/单词比例）。

## 5. 不建议跟进的（与既有定位一致）

- VMP / code virtualization：人年级投入，商业护城河
- native 保护 / `.so` 运行时解密：三方 SDK 加载路径不可控
- RASP / 反调试 / 反 VM / CAPTCHA：运行时对抗，与"构建期可验证"定位冲突
- 动态 DEX 加载 / 把代码藏进 assets：Play 审核风险 + 不可控

## 6. 参考链接

- DexCfgObfuscator — https://github.com/w296488320/DexCfgObfuscator
- Quarkslab, *Practical Android Software Protection in the Wild* — https://blog.quarkslab.com/practical-android-software-protection-in-the-wild-an-appetizer.html
- CaDeCFF（CFF 去混淆）— https://dl.acm.org/doi/pdf/10.1145/3545258.3545269
- Anti-DSE opaque predicates (2025) — https://www.sciencedirect.com/org/science/article/pii/S1546221825005065
- Bi-opaque predicates (IEEE 2018) — https://ieeexplore.ieee.org/abstract/document/8416525
- Collberg et al. 1998 — https://dl.acm.org/doi/10.1145/268946.268962
- CoT-based deobfuscation (arXiv) — https://arxiv.org/html/2604.15390
- Android 软件保护分类学（ACM）— https://dl.acm.org/doi/pdf/10.1145/3757735
- 阿里云 RUM 符号表说明 — https://www.alibabacloud.com/help/en/cms/cloudmonitor-2-0/symbole-table-file-overview
