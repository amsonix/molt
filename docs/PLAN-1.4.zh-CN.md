# 1.4.0 功能规划（草案，未提交）

> 状态：**草案**。基于 1.3.0 发布后的能力盘点与竞品评估（见 §1）。
> 本文只记录"做什么、为什么、怎么验"，不代表承诺排期。

---

## 1. 基线：1.3.0 站在哪里

### 1.1 已有能力

| 层次 | 能力 |
|---|---|
| 代码 | R8 类/成员改名（叠加）、字符串加密（Fog）、DEX nop 扰动 |
| 资源 | 资源名混淆（APK 走 `resources.arsc`、AAB 走 bundle、AAR 走整包） |
| 组件 | 组件/View 改名（manifest + 二进制 XML 回写） |
| 资产 | assets 文本加密（FogAssets + ContentProvider + post-R8 调用点改写） |
| 交付 | `aarPackage` 整包 AAR（fat AAR + POM + 两份 mapping + consumer rules + `-applymapping` 钉名） |
| 工程性 | 确定性可复现、增量正确、297 单测 / 27 项回归 / 4 档 AGP 矩阵 / release-gate 全绿 |

### 1.2 竞品对照结论（详见本轮评估）

| 竞品 | 生态状态 | 对 molt 的意义 |
|---|---|---|
| R8 | 活跃，AGP 内置 | **叠加对象**，不是对手 |
| DexGuard | 活跃（9.x） | 有 VMP / native / RASP / 资源内容加密；**商业授权，无公开报价** |
| AndResGuard | 官方停更，社区 fork 2.0.4（2026-09） | APK-only，**AAB 强制后对 Play 上架失效** |
| AabResGuard | 官方停更，社区 fork 支持 Gradle 9 | AAB-only |
| Promon Shield for SDKs | 2025-06 起有 Java VM 混淆 | **AAR 保护赛道直接对手**，商业 |
| 国产加固（梆梆/爱加密/360/乐固） | 活跃，第四代 VMP | 运行时加固，**不同赛道**；梆梆冷启动 +150–230ms |
| Obfuscapk | 2024-07 归档 | 无威胁 |

**molt 的定位**：构建期、免费、可验证。

**唯一确定领先的维度**：可验证性（单测 / 产物断言 / 真机断言 / 跨版本矩阵 / 变异检验，竞品全是黑盒）。

**明确不追的维度**：VMP、native so 保护、RASP。

---

## 2. 功能池与取舍

按"能补真实缺口 且 与定位不冲突"筛选后的五档。

> **P0′ 在产品能力一侧，不在保护能力一侧。** 它比 P0 更便宜，但对"能不能被别人采用"的影响更大——
> 见 §2.1。

| 档 | 功能 | 补哪个缺口 | 工程量（估） | 风险 |
|---|---|---|---|---|
| **P0′** | 发 Maven Central | 现在只发 Gradle Plugin Portal，`repo1.maven.org` 是 404 | 1 天 + 账号 | 低（**待账号/密钥**） |
| **P0′** | ~~Kotlin `@Metadata` 同步改名~~ | 组件已改名，但 `kotlin.Metadata` 里的旧类名原样残留——**现存缺陷** | 3–5 天 | 中 · ✅ **已完成** |
| **P0′** | ~~构建开销基准~~ | 文档没有任何"开了 molt 会慢多少"的数据 | 2–3 天 | 极低 · ✅ **已完成**（`docs/PERFORMANCE`） |
| **P0** | `res/raw` 纳入 assets 加密 | 资产加密只覆盖 `assets/**`，`res/raw` 是同一个 AssetManager 通道却漏了 | 1–2 周 | 低 |
| **P1** | 指令替换 + 不透明谓词（控制流 L1/L2） | `dexPerturb` 只是 nop 注入，**不是**控制流混淆 | 2–4 周 | 低 |
| **P2** | `declare-styleable` / `style` 名混淆 | 属性维度前进一小步（安全子集） | 2–3 周 | 低 |
| **P3** | CFF 控制流平坦化（opt-in、小方法） | 真正把 CFG 打散 | 1–2 月 | **高** |
| 可选 | `attr` 字面名混淆（opt-in） | 补 DexGuard 的"资源 XML 属性名" | 1 周 | **高**（见 §4） |
| 可选 | so 明文扫描告警 | 不做加密，但告诉用户 so 里有什么 | 3–5 天 | 低 |
| 可选 | 构建期完整性校验埋点 | 防二次打包（不需要 RASP） | 1–2 周 | 中 |
| 收尾 | `java.util.logging` → Gradle logger（8 处） | 告警可见性（ROADMAP 旧账） | 半天 | 极低 |
| 收尾 | cross-agp 9.3.0 探针行升 gate | 兼容性回归（ROADMAP 旧账） | 半小时 | 极低 |

### 2.1 为什么 P0′ 排在能力前面

判断一个构建期工具"算不算完整"，用四个问题检验：

| # | 问题 | 现在 |
|---|---|---|
| 1 | 没看过文档的人，10 分钟内能接入跑通吗 | 🟡 App 可以；AAR 门槛明显 |
| 2 | 构建失败时只凭错误信息能定位吗 | 🟡 在"看源码"与"看文档"之间 |
| 3 | 升级版本能让产物语义不变吗 | 🟡 `-applymapping` 有，但**靠用户自己存 mapping** |
| 4 | 企业环境能用吗 | ❌ **不能**——只发了 Plugin Portal |

第 4 条是硬伤。P0′ 的三项加起来约 1 周，比 P1（2–4 周）便宜，
但直接决定"别人敢不敢用"。**能力再多，装不上也没有意义。**

---

## 3. 逐项设计

### P0′ — 发 Maven Central

**问题**（实测）：

```
repo1.maven.org/maven2/io/github/amsonix/molt/  → 404
plugins.gradle.org/m2/io/github/amsonix/molt/   → 200（有 1.3.0）
```

后果不只是"少一个渠道"：

| 场景 | 结果 |
|---|---|
| `pluginManagement { repositories { mavenCentral() } }` | ❌ 解析不到 |
| 企业内网只镜像 Central | ❌ 用不了 |
| 作为普通依赖 `implementation("io.github.amsonix.molt:plugin:1.3.0")` | ❌ 不存在 |
| Dependabot / Snyk / OWASP Dependency-Check | ❌ 扫不到 |
| mvnrepository 等索引站 | 🟡 抓取延迟，长期不稳定 |

**做法**：

1. 在 `plugin/build.gradle.kts` 增加 `maven-publish` 的 Central 发布（`MavenPublication` + sources/javadoc jar）
2. 签名：`signing` 插件，GPG key 走 CI secrets
3. 托管：Sonatype Central Portal（新发布入口，替代旧 OSSRH staging）
4. CI：新增 `publish-central` workflow，`workflow_dispatch` + tag 触发，**失败不影响 Plugin Portal 发布**
5. 文档：`README` / `plugin/README` 补两种引入方式的差异说明

**需要用户提供**（我做不了）：

- Sonatype 账号 + Central Portal token
- GPG 私钥与口令
- 对应 4 个 CI secrets

**验收**：

| # | 判据 |
|---|---|
| 1 | `repo1.maven.org/maven2/io/github/amsonix/molt/plugin/<version>/` 返回 200 |
| 2 | `maven-metadata.xml` 里包含该版本 |
| 3 | 一个**只配 `mavenCentral()`** 的最小工程能 `plugins { id(...) version ... }` 解析成功（这是真正的判据，不是 URL 200） |
| 4 | GPG 签名校验通过（`gpg --verify` 或 Central 的校验状态） |
| 5 | Plugin Portal 仍可解析（两种渠道并存，不互相破坏） |

判据 3 是关键：URL 存在不代表能解析，依赖解析还要求 POM / module metadata / 校验和都对。

---

### P0′ — Kotlin `@Metadata` 同步改名

**问题**（真机产物实测）：

```
组件已改名：AccountDeleteActivity → a9.uz9.u6
dex 里仍残留：<Lcom/example/app/accountdelete/AccountDeleteActivity;
```

残留就在 `kotlin.Metadata` 注解里。后果两条：

1. **混淆不彻底**——旧类名从注解原样泄漏，等于这次改名白做
2. **可能崩**——基于 Kotlin 反射 / 注解处理 / 序列化的框架会读到旧名

代码里 `grep` 不到任何处理 `kotlin.Metadata` 的逻辑，这块**从来没做过**。

> 这属于"做了 90%、最后一角漏了"，比完全没做更危险：用户以为已经保护了。

**做法**：

1. 在 post-R8 DEX 改写阶段，遍历被改名的类，读它的 `Lkotlin/Metadata;` 注解
2. 注解里的 `d1`（protobuf 编码的元数据）包含类名与签名信息；需要：
   - 直接替换可读的类名字符串（部分版本 `d1` 是明文可达）
   - 或对 `d2`（字符串表）做同样映射
3. **保守策略**：无法安全解析时**保持原样并告警**，不做猜测性改写

**风险与限制（必须先说清）**：

| 风险 | 说明 |
|---|---|
| Kotlin 元数据格式随版本变化 | 需要按 `mv`（metadata version）分支处理，不可能一次覆盖所有版本 |
| 改坏会直接影响反射 | Kotlin reflection / `kotlinx.serialization` 依赖元数据，改错会运行期崩 |
| 可能改不动 | 若 `d1` 是被压缩的 protobuf，就必须实现解析器，工程量会从 3–5 天涨到 2 周+ |

**允许的结论**：如果做到第三步发现必须实现完整 protobuf 解析器，**降级为"检测 + 告警"**
（告诉用户"AAR 里 N 个类的 Kotlin 元数据仍含旧名"），而不是硬改。
**告警也比静默泄漏好。**

**验收**：

| # | 判据 |
|---|---|
| 1 | 单测：构造一个带 `@Metadata` 的类，改名后 `d1/d2` 里不再出现原始全限定名 |
| 2 | 反向：关掉该处理 → 原始名必须重新出现（证明断言真的在看那个位置） |
| 3 | 真机：Kotlin data class / `kotlinx.serialization` 场景跑通（新增专项用例） |
| 4 | 降级路径：遇到无法解析的 `mv` 版本 → 构建成功 + 明确告警，**不静默** |

---

### P0′ — 构建开销基准

**问题**：文档里搜不到任何"开了 molt 构建会慢多少"的数字。用户的实际问题是：

> "我 200 个模块的工程，开了 molt CI 会从 8 分钟变成多少？"

现在答不上来。这既是**信任问题**，也是**选型障碍**。

**做法**：

1. 在 `sample` 上做对照测量（同一台机器、清缓存、`--rerun-tasks`）：

   | 配置 | 测量项 |
   |---|---|
   | 不开 molt | `assembleRelease` 冷/热耗时 |
   | 只开 junk + 资源 overlay | 同上 |
   | 全开（资源名 + 组件改名 + 字符串 + assets + 扰动） | 同上 |
   | `aarPackage` 整包 + R8 | 同上 |

2. 记录指标：总耗时、各阶段耗时（`--profile` 或 `--scan` 的 task 级时间）、峰值内存
3. 与环境绑定写清：机器 CPU 核数、JDK 版本、`-Xmx`、AGP/Gradle 版本
4. 结果写进 `docs/PERFORMANCE.zh-CN.md` + `.md`（新建）

**验收**：

| # | 判据 |
|---|---|
| 1 | 四组配置各有冷/热两档读数，附机器信息 |
| 2 | 给出"相对不开 molt 的倍数"，而不是只有绝对秒数 |
| 3 | 说明哪一阶段最贵（用户据此决定关哪个开关） |
| 4 | 数据可复现：脚本入库（`scripts/bench-build-overhead.sh`），别人能跑出同量级 |

判据 4 很重要——**没有脚本的基准数据半年后就没人信**。

### P0 — `res/raw` 纳入 assets 加密

> **进度：1/3 与 2/3 已完成，3/3 未做。功能当前不可用——开 `assetsEncrypt` 不会加密任何
> `res/raw` 文件，行为与 1.3.0 一致。**

| 步 | 内容 | 状态 |
|---|---|---|
| 1 | DEX 调用点改写：`Resources.openRawResource(I)` → `RawAssets.open(Resources,I)`（同形参静态替换） | ✅ `RawResourceOpenRewriter` |
| 2 | 从改写后的 `resources.arsc` 生成 `id → 最终文件路径` | ✅ `RawResourceIndex` |
| 3 | 运行时 `RawAssets` 类 + 打包阶段加密 + 接进 DEX 改写链 | ❌ |

#### 第 3 步的设计决定（已定，未实现）

**问题**：运行时怎么知道某个 `id` 对应的文件被加密了？

| 方案 | 结论 |
|---|---|
| 内置 `id → 路径` 静态表 | ❌ 走不通：类在**编译期**生成，此时资源 id 尚未分配 |
| 表写进 assets 运行时读 | ❌ 引入额外文件，且表本身要保护，绕回原点 |
| **文件头魔数 + 每文件密钥** | ✅ 采用 |

**格式**：`MAGIC(8 字节) + KEY(4 字节) + XOR(数据)`，密钥按文件派生（seed ^ path.hashCode()），
运行时读前 12 字节判断：

- 命中魔数 → 用头里的 KEY 解密剩余字节
- 未命中 → `reset()` 后原样返回该流（保证明文文件行为不变）

**为什么这样最稳**：不需要任何 build→runtime 的元数据传递；`BufferedInputStream` 的 mark/reset
足以完成探测；每条记录自带密钥，避免全包同一 keystream。

**必须验证的三件事**（未验证前不得接线）：

1. `openRawResource` 返回的流在 `BufferedInputStream` 包装下 mark/reset 可靠
2. aapt2 对这些条目的压缩策略不影响读取（密文压缩率低，但不影响正确性）
3. 端到端：sample 加一个 `res/raw` 夹具 → 构建 → 产物是密文 → 装到设备 → 运行时读回明文

**风险**：这是唯一一处"运行期解密"新路径。1.3.0 的 `VerifyError` 教训是
——字节码层面的改动只有真机能证伪，所以第 3 步必须配真机三段验收，不能只看构建期断言。


**问题**：`res/raw/xxx` 运行时确实走 `Resources.openRawResource()`，底层仍是 AssetManager，但 molt 目前只处理 `assets/**`。同一个包里一半资产加密了、一半没加密，是可被识别的不一致。

**做法**：

1. 从 `resources.arsc` 生成 `resId → 文件名` 表（`ApkResourceTableRewriter` 已有读 arsc 能力）
2. 把 `res/raw/**` 条目纳入 `AssetsEncryptConfig.filePatterns` 的加密范围
3. post-R8 改写调用点：
   - `Resources.openRawResource(int)` → 按 resId 查表 → `FogAssets.open(name)`
   - `Resources.openRawResource(int, TypedValue)` 同理
   - **`openRawResourceFd(int)` 必须排除**（与 `AssetManager.openFd` 同一理由：加密条目强制 DEFLATED，fd 一定抛 IOException）
4. 保持既有排除：AAPT no-compress 媒体扩展名（`.mp3/.mp4/.png/...`）不加密

**验收（可证伪）**：

| # | 判据 |
|---|---|
| 1 | 单测：`res/raw` 命中的条目在产物里是密文，`openRawResource` 调用点被改写 |
| 2 | 单测：`openRawResourceFd` 调用点**不**被改写 |
| 3 | 反向：把改写关掉 → 同一 APK 里 `res/raw` 条目必须是明文（证明断言真的在检查） |
| 4 | 真机：`runtime-acceptance.sh` 新增一段，从 `res/raw` 读回明文 |
| 5 | 回归：媒体扩展名排除仍然生效（有既有断言） |

**风险**：`openRawResource` 可能被反射调用（静态看不到）→ 与现有 assets 加密同一个已知限制，文档写明。

---

### P1 — 控制流混淆 L1 + L2

**问题**：`dexPerturb` 只插 nop，jadx 反编译出来的控制流图和原始代码**一模一样**。这是当前"看起来加了混淆、其实没加"的最大落差。

**L2 指令替换（先做，最安全）**：

```
a + b     →  a - (~b) - 1
a - b     →  a + (~b) + 1
x ^ y     →  (x | y) - (x & y)
```

- 语义严格等价，**不改控制流** → 不会触发 VerifyError
- 涉及类型：int / long（long 要注意宽寄存器对）

**L1 不透明谓词 + 死分支（后做）**：

```
if (((x * x) & 1) == 0) { 原代码 } else { 垃圾块 }
```

- 只**插入**指令，原有基本块不动 → 栈图不变
- 垃圾块里的指令必须自洽（不引用未定义寄存器）
- 必须在 **post-R8** 执行，否则被 R8 优化掉（molt 恰好在这个阶段，是优势）

**必须的开关**：`dexControlFlow.enabled`（默认关）、`intensity`（`light` / `full`）、
`excludeMethods`（正则，允许用户排除热点/加密相关方法）。

**验收（可证伪，这条是本项的核心）**：

| # | 判据 |
|---|---|
| 1 | 关掉开关 → 产物 dex 的指令序列与基线**逐字节相同**（证明是这段代码在改） |
| 2 | 打开 → 方法体指令数增加 ≥ N%，且 `dex` 仍通过 verifier（真机启动无 `VerifyError`） |
| 3 | 语义等价：同一输入构建两次、跑同一组真机三段验收，日志断言逐条一致 |
| 4 | **反混淆成本指标**：取一组固定样例方法，用 `jadx` 反编译后统计 CFG 节点数；关掉开关必须回到基线数 |
| 5 | 性能：`am start -W` 冷启动中位数，相对 1.3.0 基线退化 **≤ 5%**（用 M1 的同一套方法测） |

判据 4 是关键 —— 没有它就无法区分"真混淆"和"只是变长了"。

---

### P2 — `declare-styleable` / `style` 名混淆

**问题**：资源名混淆已覆盖 `drawable/string/color/layout` 等，但 `declare-styleable` / `style` 本身的名字仍然暴露自定义控件的 API 形态。

**为什么安全**：代码里访问走 `R.styleable.MyView[0]` —— **int 数组**，与名字无关。

**做法**：在 `ApkResourceTableRewriter` / `AarResourceRenamer` 的类型白名单里加入 `styleable` 与 `style`（`attr` 除外，见 §4），同步改写二进制 XML 里的 `style="@style/X"` 引用。

**验收**：

| # | 判据 |
|---|---|
| 1 | 产物 `resources.arsc` 里 `styleable` 名已是短名 |
| 2 | 二进制 XML 里的 `@style/X` 引用同步改名 |
| 3 | 反向：把这些类型从白名单移除 → 名字恢复原名 |
| 4 | 真机：宿主用 `obtainStyledAttributes` 读自定义属性仍正常（三段验收扩一条） |

---

### P3 — CFF 控制流平坦化（opt-in）

**为什么放最后**：这是唯一会重排基本块的改动，dex verifier 对寄存器类型极严。

**先决条件**（缺一不做）：

- 方法筛选器：仅"指令数 < N + 无 try/catch + 无 monitor-enter/exit + 无宽寄存器跨块"的方法
- 必须有 `light` 默认档与显式 opt-in
- 必须在 P1 的真机 + 性能验收全套通过之后再动

**验收**：同 P1 的 1–5 条，外加：

| # | 判据 |
|---|---|
| 6 | 被平坦化的方法在真机上**全部**跑通（用 `excludeMethods` 圈定一小批做专项用例） |
| 7 | 性能退化 ≤ 10%（如果超过，说明只该用于非热点路径） |

**如果验收 6 反复失败 → 直接放弃 P3，保留 P1。** 这是允许的结论，不是失败。

---

## 4. 明确不做 / 需谨慎

| 项 | 决定 | 理由 |
|---|---|---|
| **VM 虚拟化 / VMP** | ❌ 不做 | 数人年；需要 ndk + 每 ABI 的 `.so`；进入 Play"动态执行"灰区；native 崩溃不可复现 → 摧毁"可验证"这个唯一领先维度 |
| **native so 保护** | ❌ 不做 | 同上 |
| **RASP / 反调试** | ❌ 不做 | 同上；那是加固厂商的赛道 |
| **`res/layout` / `drawable` 内容加密** | ❌ 不做 | 只能靠运行时 hook AssetManager；ROADMAP 已论证 ArtMethod 偏移三时代三套 + 政策灰色 |
| **`attr` 字面名混淆默认开** | ⚠️ 仅 opt-in | 运行时 `AttributeSet.getAttributeName(i)` 返回字面名，任何按名分发的库（含三方）会崩，静态判定不了 |
| **7z 二次压缩** | ❌ 不做 | Play 禁用 LZMA 增量更新，且是强指纹 |

---

## 5. 建议排期

```
1.4.0
  ├─ 收尾：logging 收编（0.5d）+ cross-agp 9.3.0 升 gate（0.5d）      ← 先清旧账
  ├─ P0′ 产品完整度（合计约 1 周）
  │    ├─ Kotlin @Metadata 同步改名（3–5d）  ← 现存缺陷，优先
  │    ├─ 构建开销基准 + 脚本（2–3d）
  │    └─ 发 Maven Central（1d + 等账号/密钥）
  ├─ P0  res/raw 纳入加密（1–2 周）
  ├─ P1  L2 指令替换（1 周）→ L1 不透明谓词（1–2 周）
  └─ P2  styleable/style 名混淆（2–3 周）

1.5.0（视 1.4.0 真机表现再定）
  ├─ P3 CFF（opt-in，可能放弃）
  ├─ so 明文扫描告警
  └─ 完整性校验埋点
```

**排序理由**：

| 顺序 | 为什么在这个位置 |
|---|---|
| 收尾两项 | 半天清掉旧账，避免和新功能混在一起排查 |
| `@Metadata` | **是缺陷不是功能**，越晚修，用的人越多、影响面越大 |
| 开销基准 | 纯测量，但它决定别人问"值不值得开"时有没有答案 |
| Maven Central | 便宜，但**卡在外部账号/密钥**，随时可以先挂上去等 |
| P0–P2 | 真正的能力增量，放最后 |


---

## 6. 每个新功能必须满足的准入条件

任何一项进 1.4.0 之前，必须先具备：

| # | 条件 | 说明 |
|---|---|---|
| 1 | **反向断言** | 关掉功能后，产物必须回到基线（字节级或指标级）。做不到就不算功能，只是"看起来更乱" |
| 2 | **真机三段** | 接入现有 `runtime-acceptance.sh`（反射 / SPI / 组件 / provider） |
| 3 | **性能不退化** | 用 M1 的 `am start -W` 中位数方法测，退化阈值写进验收标准 |
| 4 | **文档同步** | `docs/CONFIG`、`docs/ACCEPTANCE`（新增 G 项）、`CHANGELOG` 三处同时更新 |
| 5 | **CI 覆盖** | 能挂在现有 `release-gate` 里的就挂；只有真机项允许留在人工 |

**第 1 条是硬门槛。** 1.3.0 的经验：`dexPerturb` 有单测、有开关，但没人能回答"它到底让逆向变难了多少" —— 因为没有可证伪的指标。新功能不再重复这个问题。

---

## 7. 待定问题

| # | 问题 | 需要谁定 |
|---|---|---|
| 1 | **Sonatype 账号 + Central Portal token + GPG 密钥**（P0′ 发 Central 的前置） | 你 |
| 2 | `@Metadata` 若必须实现完整 protobuf 解析器（工期 2 周+），改成"只告警"是否可接受 | 你 |
| 3 | 1.4.0 是否要包含一次破坏性 DSL 调整（还是只做加法） | 产品决策 |
| 4 | CFF 若性能退化超阈值，是调阈值还是放弃 | 按 §3 P3 判据 7 直接放弃 |

**第 2 条说明**：`@Metadata` 的改法取决于 Kotlin 元数据是否可安全解析。
如果只能"检测 + 告警"，那 1.4.0 交付的是"让用户知道有泄漏"，而不是"消除泄漏"——
这个取舍需要你认可，因为它影响要不要把这条写进 release note 的"已知限制"。

---

## 8. 完整度自评（写这份规划的起点）

| 维度 | 分数 | 依据 |
|---|---|---|
| 保护覆盖面 | **85%** | 1.4.0 后到 95%；差的 5% 是明确不做的 |
| 产品完成度 | **55%** | Central 缺失、metadata 泄漏、无开销数据（P0′ 补的就是这三项） |
| 工程可靠性 | **90%** | 297 单测 / release-gate 全绿 / 4 档 AGP 矩阵，竞品无法对比 |
| 生态与背书 | **20%** | 无第三方审计、无公开用户量、单人维护 |

**保留**：以上判断基于**一个真实工程**和 sample。1.3.0 的事实是
——sample 跑了几个月全绿，接第一个真实工程**一天内暴露 3 个问题**
（AGP 9 配置失败、AAR `VerifyError`、package-private 跨包）。

所以"保护面完整"只敢说到 **"已知形态上完整"**。真正的完整度测试是
第二个、第三个真实工程：JNI 多的、用 Compose 的、有动态特性的、用 KMP 的——
这些形态**一个都还没验证过**。这可能是 1.5.0 最该做的事，比再加一层混淆更有价值。

