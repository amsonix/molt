# molt 多维度竞品分析与能力层级定位

> **数据来源声明**：本轮联网工具（web_search / web_fetch）端点失效、curl 外网不通，**无法更新竞品最新状态**。
> 本文竞品能力来自 ① `docs/ROADMAP.md` 的 competitive positioning（源自 PLAN-1.4 §1.2），
> ② 上一次联网核实后沉淀的对比结论（记忆 `mem_1796322835406_3de3bb`），均为**此前快照**；
> molt 自身数据来自 `docs/CONFIG.md` / `docs/ACCEPTANCE.md` / `docs/PERFORMANCE.md` / `plugin/CHANGELOG.md`。
> 因此本文回答"能力层级"是可靠的，竞品版本号/活跃度可能已过时，需联网恢复后复核。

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
| 资源名 / arsc / styleable / style 混淆 | 同级 | 部分 | 同级 | **同级（其核心）** | 不做 | molt 覆盖 APK/AAB；attr 默认保留（opt-in） |
| 字符串加密 | 略弱 | 不做 | 同级 | 不做 | 同级 | molt 密钥在 DEX、同明文同密文 → 抗动态弱 |
| assets / res/raw 加密 | 略弱 | 不做 | 同级 | 不做 | 部分 | 同上；molt 按资源 id 定位，覆盖 AGP 扁平化 |
| 控制流平坦化（CFF） | **明显弱** | 不做 | **同级（全量）** | 不做 | 部分 | molt 仅 class 阶段小方法、`skipLoops` 默认 true |
| 不透明谓词 / DEX 扰动 | 同级 | 不做 | 同级 | 不做 | 部分 | L1/L2 语义严格等价、单测+真机验证 |
| 垃圾代码注入 | 同级 | 不做 | 同级 | 不做 | 部分 | seed 确定性 |
| AAB / APK / AAR 三通道 | **领先** | 部分 | 同级 | APK 或 AAB 单通道 | APK only | molt 三通道共用 DSL，AAR 支持 single+merge |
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
- **略弱**：字符串与资产加密（密钥在 DEX、同明文同密文，抗动态分析弱）；CFF 深度（仅 class 阶段、小方法、默认跳循环）
- **明显弱于 DexGuard**：全量 CFF、类加密、VMP、native、RASP
- **molt 明确领先**：可验证性、AGP 版本矩阵、三通道（AAB/APK/AAR）、Kotlin Metadata 改名
- **不做（定位外）**：VMP / code virtualization / 反调试 / RASP / `.so` 运行时解密

### 为什么"可验证性"是真正的差异化

竞品大多是黑盒：你不知道关掉某个开关产物变了多少、是否引入 VerifyError、跨 AGP 版本是否稳定。molt 把每条能力做成**可反驳的断言**：

- 单测 ~356 条 / 0 失败；回归 45 项；变异检验（改坏实现看测试是否变红，验证断言有效性）
- AGP 四档矩阵 + 双真机（Pixel 4 Android 13 / OnePlus Android 16）+ DEX SHA-256 确定性
- 每条新功能准入硬门 = **反向断言**：关掉必须恢复基线，否则不算功能

这解决的是"混淆工具是否可信"的问题，是 molt 相对商业黑盒**唯一明确领先**的维度，也是 Open Source 竞品（AndResGuard/Obfuscapk 等）普遍缺失的。

## 4. 与"全面防护"的边界（必须诚实）

如果你要的是**对抗专业逆向/动态调试/Frida/重打包检测**，molt 不是那一层，需要 DexGuard 或国内加固。原因不是"还没做"，而是 ROADMAP 明确否决：

- VMP：人年级投入，商业护城河
- `.so` 加密 + 运行时解密加载：三方 SDK 的 so 加载路径不可控 + Play 审核风险
- 透明 AssetManager hook：AOSP 三个时代入口偏移不同、12+ ART Mainline 使机型行为不可预测、政策灰区 + 不可恢复 native 崩溃

molt 的价值主张是**免费、构建期、可验证、工程化友好**——在这四点上有明确位置，不该被拿来和 VMP 比"谁更强"。

## 5. 需要联网复核的点（本轮无法完成）

联网恢复后应核实并更新：

1. DexGuard 当前版本与新增特性（9.x 之后是否有变化）
2. AndResGuard / AabResGuard 的维护状态与最新 commit（历史快照为"upstream dormant + community fork"）
3. Obfuscapk 归档状态（历史快照 2024-07 archived）
4. 国内四代加固的最新能力边界

这些只影响"竞品当前状态"，不影响上文的层级判断（层级基于位置与能力类型，不基于版本号）。
