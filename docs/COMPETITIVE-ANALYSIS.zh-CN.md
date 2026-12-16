# molt 多维度竞品分析与能力层级定位

> **数据来源声明**：2026-12-16 已对竞品做多维度外部刷新，见
> [最新竞品刷新](COMPETITIVE-REFRESH-2026-12-16.zh-CN.md)。本页保留此前的分层分析与历史快照；
> 竞品版本、维护状态和能力边界以最新刷新及其一手来源为准。
> molt 自身数据来自 `docs/CONFIG.md` / `docs/ACCEPTANCE.md` / `docs/PERFORMANCE.md` / `plugin/CHANGELOG.md`。

## 1. 竞品分层（先定赛道，再比能力）

混淆/加固不是一个赛道，混在一起比会得出"全面落后"的错误结论。按**防护发生的位置**分三层：

| 层 | 代表 | 本质 |
|---|---|---|
| **L3 运行期防护** | DexGuard(商业)、国内四代加固(梆梆/爱加密/360/乐固) | VMP / native 保护 / RASP / 反调试 / 反篡改，运行时对抗 |
| **L2 构建期深度混淆** | **molt**、DexGuard 的静态部分 | 编译期改写 DEX/class/resources，产物即防护，无运行时依赖 |
| **L1 单维度资源工具** | AndResGuard、AabResGuard | 只做资源名/arsc，不做代码 |
| **基线** | R8（AGP 内置） | shrink + 改名，是所有方案的地基 |

**molt 在 L2，且是 L2 里覆盖面最广的开源/免费实现之一。它不参与 L3——这是主动选择（ROADMAP「Explicitly not planned」），不是能力缺口被掩盖。**

## 2. 多维度能力矩阵

评级：**领先 / 同级 / 略弱 / 明显弱 / 不做**（"不做"= 定位外，非缺陷）。

| 维度 | molt | R8 | DexGuard | AndResGuard/AabResGuard | Obfuscapk | 备注 |
|---|:---:|:---:|:---:|:---:|:---:|---|
| 标识符混淆（类/方法/字段） | 同级 | 基线 | 同级 | 不做 | 同级 | molt 在 R8 之上叠加 post-R8 改名 |
| 组件 / View / Kotlin Metadata 改名 | 同级 | 不做 | 同级 | 不做 | 不做 | molt 少见的覆盖，尤其在 Kotlin Metadata |
| 资源名 / arsc / styleable / style 混淆 | 同级 | 部分 | 同级 | **同级（其核心）** | 不做 | molt 覆盖 APK/AAB；`getIdentifier` 常量自动保留（1.6）；attr 默认保留（opt-in） |
| 字符串加密 | 略弱 | 不做 | 同级 | 不做 | 同级 | 密钥在 DEX、每类/站点 key + ChaCha20 + ConstantValue；仍无白盒、抗动态有限 |
| assets / res/raw 加密 | 略弱 | 不做 | 同级 | 不做 | 部分 | 同上；molt 按资源 id 定位，覆盖 AGP 扁平化 |
| 控制流平坦化（CFF） | 略弱 | 不做 | **同级（全量）** | 不做 | 部分 | molt class 阶段 opt-in（循环默认处理 `skipLoops=false`；上限 1000/100）；DEX 层 flatten D1 安全切片与 D2 覆盖（throw + 框架类层次）已过真实工程 APK ART 验证，但覆盖保守、仍未暴露 |
| 不透明谓词 / DEX 扰动 | 同级 | 不做 | 同级 | 不做 | 部分 | L1/L2 语义严格等价、单测+真机验证 |
| 垃圾代码注入 | 同级 | 不做 | 同级 | 不做 | 部分 | seed 确定性 |
| AAB / APK / AAR / JAR 四通道 | **领先** | 部分 | 同级 | APK 或 AAB 单通道 | APK only | molt 共用 DSL 按项目类型分流；AAR 支持 single+merge，JAR 通道 1.5.0 新增 |
| AGP / Gradle 版本矩阵 | **领先** | 同级 | 未公开 | 滞后 | 不做 | molt 验过 8.0.2/8.5.1/8.13.2/9.3.1 |
| **可验证性** | **领先** | 部分 | 弱（黑盒） | 弱 | 弱 | 单测/断言/真机/矩阵/变异检验——molt 唯一明确领先项 |
| 构建开销可控 | 同级 | 基线 | 略高 | 同级 | 略高 | molt 1%–4%（低于同轮 23% 漂移） |
| 冷启动 / 运行开销 | 同级 | 基线 | 略高 | 同级 | 未公开 | molt −1.3%（噪声内） |
| VMP / 代码虚拟化 | **不做** | 不做 | 同级 | 不做 | 不做 | 定位外 |
| native `.so` 保护 | **不做** | 不做 | 同级 | 不做 | 不做 | 定位外 |
| 反调试 / 反篡改 / RASP | **不做** | 不做 | 同级 | 不做 | 不做 | 定位外 |

## 3. 能力层级结论

**一句话**：molt 是**构建期深度混淆层（L2）的第一梯队**，在"覆盖广度 + 可验证性 + 工程化"三个维度上处于**领先**位置；在纯对抗强度（VMP/native/RASP、CFF 深度）上**明确低于商业 L3**，但那是赛道差异。

分维度归类（沿用此前核实的口径）：

- **接近同级**：标识符 / 组件 / View / Kotlin Metadata 改名；资源 arsc / 名字 / styleable / style
- **略弱**：字符串与资产加密（主密钥不在 dex，但每类 key 与解密器仍在 dex；per-site 默认关；类内同明文仍同密文）；CFF 深度（class 文件层 CFF 已生产化；DEX 层 flatten 有内部 D1 安全切片与 D2 覆盖（throw + 框架类层次），真实工程 APK ART 验证通过但保守准入、覆盖仍低且未发布）
- **明显弱于 DexGuard**：全量 CFF、类加密、VMP、native、RASP
- **molt 明确领先**：可验证性、AGP 版本矩阵、四通道（AAB/APK/AAR/JAR）、Kotlin Metadata 改名
- **不做（定位外）**：VMP / code virtualization / 反调试 / RASP / `.so` 运行时解密

### 1.6.0 能力变化（最终）

上文"略弱"那两条的实际内容已经变了，逐项对齐当前代码：

| 维度 | 1.5.0 及之前 | 现在 | 对竞品差距的影响 |
|---|---|---|---|
| 字符串密钥位置 | **密文前缀里**（照抄即解，强度 0） | 128-bit 主密钥 + 每类派生 key（主密钥不进 dex）；ChaCha20 + 流式扩散；per-site 可选 | 从"远弱于任何竞品"回到"与 StringFog 同级"；仍弱于 DexGuard 白盒 |
| 同明文同密文 | 是 | 同层同类同密文（类内保留去重）；跨类因 per-class key 不同，命中 per-site 的站点间不同 | 跨类/站点已分化；类内频率分析仍可见 |
| 解密入口 | 单一 `d()` | **默认 4 个 `d0..d3`**（`decryptVariants` 可配，JAR 同步）；轮换只减轻单入口 hook，不拆分秘密 | 有改善但不等同白盒；hook 单入口上限 sample 约 36% |
| CFF 方法上限 | 120 指令 / 12 块 | **1000 / 100** | 旧值让真实业务方法几乎全跳过，这是差距的主要来源 |
| CFF 类覆盖 | 必须逐个列内部名 | **留空按 `projectPackagePrefixes` 覆盖** | sample 显式 5 方法 / 自动 77 方法（排除 junk 后 5 方法/30 候选） |
| CFF 循环方法 | **默认跳过** | **默认处理**（会告警） | 业务方法几乎都有循环，旧默认使覆盖率趋近 0 |
| dex 层平坦化 | 无 | 已实现（goto + 条件跳转），但**暂停（shelved）**、默认关闭、DSL 未暴露 | 尚未形成实际差距 |

**诚实结论**：

- 字符串加密现在**与开源同赛道持平**（per-class key + ChaCha20 + ConstantValue + 可选 per-site），
  仍**明显弱于 DexGuard 的白盒方案**；per-site 默认关，抗动态分析仍有限。
- 控制流的差距主要来自**旧默认值**，不是缺能力。把三个默认值修掉之后，class 层 CFF
  的覆盖面已经接近"能用了"；DEX 层 flatten 的 D1 安全切片与 D2 覆盖（throw + 框架类层次）已在真实工程 APK 上通过全类 ART
  验证，但保守准入覆盖仍低，不计入已发布能力。
- 与商业 L3（DexGuard / 国内加固）的本质差距**没变**：VMP、native、RASP 仍然不做。

### 为什么"可验证性"是真正的差异化

竞品大多是黑盒：你不知道关掉某个开关产物变了多少、是否引入 VerifyError、跨 AGP 版本是否稳定。molt 把每条能力做成**可反驳的断言**：

- 单测 **454 条 / 0 失败**（14 skipped）；`regression.sh --fast --aab` **73 / 0**；变异检验（改坏实现看测试是否变红，验证断言有效性）
- AGP 四档矩阵 + 18 行 AGP 1.6 smoke + 双真机（Pixel 4 Android 13 / OnePlus Android 16）+ DEX SHA-256 确定性
- 每条新功能准入硬门 = **反向断言**：关掉必须恢复基线，否则不算功能

这解决的是"混淆工具是否可信"的问题，是 molt 相对商业黑盒**唯一明确领先**的维度，也是 Open Source 竞品（AndResGuard/Obfuscapk 等）普遍缺失的。

## 4. 与"全面防护"的边界（必须诚实）

如果你要的是**对抗专业逆向/动态调试/Frida/重打包检测**，molt 不是那一层，需要 DexGuard 或国内加固。原因不是"还没做"，而是 ROADMAP 明确否决：

- VMP：人年级投入，商业护城河
- `.so` 加密 + 运行时解密加载：三方 SDK 的 so 加载路径不可控 + Play 审核风险
- 透明 AssetManager hook：AOSP 三个时代入口偏移不同、12+ ART Mainline 使机型行为不可预测、政策灰区 + 不可恢复 native 崩溃

molt 的价值主张是**免费、构建期、可验证、工程化友好**——在这四点上有明确位置，不该被拿来和 VMP 比"谁更强"。

## 5. 竞品状态复核（2026-12-16 部分完成）

2026-12-16 的外部刷新结果见
[COMPETITIVE-REFRESH-2026-12-16.zh-CN.md](COMPETITIVE-REFRESH-2026-12-16.zh-CN.md)。
DexGuard 的商业能力、AabResGuard/Obfuscapk 的归档状态、AndResGuard 社区 fork、
StringFogPro 的字符串加密和 Codename One Hardening 的覆盖范围已更新到该笔记；
仍未完整核实的是 DexGuard 当前版本号/报价/内部实现、国内四代加固的最新边界，以及跨产品同工程基准。

---

## 6. 字符串加密切入点调研（2026-12-09）

### 背景

某真实工程（AGP 9.3.1 / Gradle 9.5，R8 后 7 个 dex，部分 dex method_ids 已达 65535/65536）在全功能接入时，molt 的字符串加密失败：
`InstructionWriter.writeUshort` 抛 `Unsigned short value out of range: 65536`。R8 拆分 dex 时允许 method_ids 贴到 65535，molt 在 post-R8 阶段新增 `Fog.d` method reference 把已贴顶的 dex 推过上限，16 位 method index 装不下。DEX 没有 method-jumbo 指令，无法在 dex 层修补。

### 开源/商业实现怎么做（网络调研，外部资料按数据看待）

| 实现 | 切入点 | 证据 | 65535 处理 |
|---|---|---|---|
| **StringFog / StringFogPro** | **class 层**：`AsmClassVisitorFactory` + `onVariants`，R8 生成 dex **之前** | [StringFogPro README](https://github.com/pangu-immortal/stringfogpro/blob/fac890a09d5a47c485e4ef56ad3f85b531353a5f/README_EN.md) 明确"ASM 字节码层，Application/Library 共用一套 ASM 变换核心"；现代版用 `AsmClassVisitorFactory`（AGP 8.7/9.2 验证） | 无此问题——R8 负责 dex 拆分，新增解密调用一并纳入计算 |
| **Codename One Hardening** | **class 层**：ASM `ClassNode` / `LdcInsnNode` | [StringEncryptTransform.java](https://github.com/codenameone/CodenameOne/blob/40a71a5f47469c4183311745c7c1450734388946/maven/cn1-hardening/src/main/java/com/codename1/hardening/StringEncryptTransform.java) 有 `countOversizedLiterals` / `isOversized`，超限字符串主动跳过并报 warning | 主动跳过 + 警告，不让构建崩 |
| **DexGuard**（闭源） | 混淆流水线内（基于 R8/ProGuard 规则体系，推断 R8 前/中） | [DexGuard 文档](https://www.nets.eu/supplier/Documents/GL-016%20.pdf)、[SO 40217563](https://stackoverflow.com/questions/40217563) 报 `ldc_w #65536` 索引溢出，官方建议只加密敏感字符串、缩小范围 | 限制加密范围 |
| **专利 CN114741715A / CN111400736A** | **class 层**：Transform API 拦截编译后 class 字节码 | [CN114741715A](http://patentimages.storage.googleapis.com/cb/8a/38/fb74871ffb48e3/CN114741715A.pdf)、[CN111400736A](https://patentimages.storage.googleapis.com/5d/05/f9/ef44ac909141d5/CN111400736A.pdf) | R8 接管拆分 |
| **molt 当前实现** | **post-R8 dex**（`MoltObfuscateTransformApkTask` artifact transform） | 本仓 `MoltObfuscateVariantWiring` | 溢出——本次失败根因 |

### 结论

1. **molt 的切入点与其他实现相反**：所有主流开源（StringFog / Codename One）和商业（DexGuard）实现都在 **class 层 / R8 前** 做字符串加密，**唯独 molt 在 post-R8 dex 层**。这是它踩 65535 坑而别人不踩的根本原因。
2. **class 层是正解**：R8 生成 dex 时会把新增的解密调用一起纳入 65535 拆分计算，从根本上避开 method index 溢出；molt 的 JAR 通道字符串加密（`AarStringEncryptVisitor` + ASM）已经在做 class 层实现，可复用。
3. **竞品也有同类问题但靠"限制范围"规避**：DexGuard 全开 `-encryptstrings` 同样报索引溢出，官方建议缩小加密范围；Codename One 对超限字符串主动跳过 + warning。这条是短期降级方案。
4. **不是 1.5.0 回归**：post-R8 字符串加密从 1.1.0 就有，之前在某真实工程没开全包范围所以未触发。

### 后续动作

- 短期（已完成 2026-12-09，commit 360acac）：app 通道字符串加密已从 post-R8 dex 迁到 class 层
  （`MoltObfuscateStringEncryptTask`，复用 ASM `StringEncryptVisitor`，AGP `Scope.ALL`），R8 接管 dex 拆分；
  post-R8 的字符串加密已关闭。因此上文"唯独 molt 在 post-R8 dex"描述的是调研当时的状态，现已不成立。
- 兜底（已实施 2026-12-09）：`DexBinaryPatchWriter` 读 dex header 的 method_ids_size，
  贴顶（≥65535）时跳过该 dex 的字符串加密并打 warning（"method_ids 已达上限，缩小 stringEncrypt 范围可避免"），
  保证超大工程不因全开加密而构建失败；其余 dex 与其余功能照常。代价是贴顶 dex 的字符串保留明文。
  代价是贴顶 dex 的字符串保留明文；根治仍是架构迁移到 class 层。

### 补充发现（2026-12-10，真实工程 DoKit 实测）

资源混淆（ResChiper 重写 `resources.arsc` 的资源名）与"运行时按名查找资源"的库天然冲突：
DoKit 用 `getIdentifier(名字)` 找工具面板条目，资源名被改名后 `getString(0)` 抛
`Resources$NotFoundException`，面板打不开。这不是 bug 而是混淆的固有代价，标准解法是 keep：
把这类库的资源写进 `keep.xml`（molt 的 `keepXmlFiles`）。实测 keep 全量 `dk_*` 资源后面板恢复。
1.6 P0-1 已加入 `getIdentifier` 常量自动扫描保留（APK/AAB）；需要更强保证的库仍可写 `keep.xml`。

### 补充：12-15 复核（本次会话之后）

| 维度 | 变化 | 证据/位置 |
|---|---|---|
| 字符串加密算法 | 逐字节 XOR → ChaCha20 流 + 流式扩散；一对已知明密文不再能恢复 keystream | `RESEARCH.zh-CN.md` §6.7 |
| 解密入口 | 默认 4 个 `d0..d3`；hook 单入口的上限（sample 去重明文）36% | `RESEARCH.zh-CN.md` §6.6 |
| `static final String` | ConstantValue 通道在 class 层落地，真机验过 | `4ec5fc4` / `bad1787` |
| 字符串自检 | 清单 `sv:`/`cv:` 标记 + `leakGate` 三态 + 报告/evidence 复用（APK/AAB/AAR/JAR）；真实泄漏/空清单夹具 | 同上 / ACCEPTANCE §1.3.1 |
| 启动开销 | 实测：`d()` 1.3–2.6µs/次（不同真机）；4 个 ConstantValue 的 `<clinit>` ≈10µs | `fogbench` 日志 / RESEARCH §6.7 |
| CFF | class 层是生产路径；dex 层 flatten 有内部 D1 安全切片与 D2 覆盖（throw + 框架类层次；真实工程 APK ART 验证通过、覆盖保守、未发布） | [design/DEX-FLATTEN.md](design/DEX-FLATTEN.md) |
| 真机验收 | 进 push/PR CI（api 36）；tag / nightly 仍 30+36 | `.github/workflows/feature-probe.yml` |
| R4 / D1 | 测量工具就位（清单 `cnt:` 行 + `scripts/dedup-cost.py`），真实工程数据未到 | 工单 R4 / D1 |

**仍未变**：无白盒（主密钥不在 dex，但每类 key 与解密器可 dump）、无 VMP / native / RASP、类内同明文仍同密文（保留类内去重，频率分析可见）；P0-1 已于 2026-12-16 完成真实工程全功能构建/启动复验；21 个动态资源名仍需按业务路径抽测。
