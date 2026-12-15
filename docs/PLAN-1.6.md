# PLAN-1.6：真实工程兼容性 + 控制流能力补强

> 状态：规划中（未开工）
> 上一版：1.5.0（class 层字符串加密迁移 + 发布链路修复）
> 本文只定方向与验收，不写实现细节。

## 1. 为什么 1.6 以"补短板"为主

ROADMAP 自己记着一条事实：

> 1.3.0: sample stayed green for months; the first real project exposed 3 problems in one day.
> "sample green" ≠ "usable in a project".

这句话在 1.5.0 又验证了一次。真实工程接入暴露的问题，清单如下：

| # | 版本 | 问题 | 性质 | 状态 |
|---|---|---|---|---|
| 1 | 1.3.0 | AGP 9 配置期崩溃（`onVariants` 注册过晚） | 兼容性 | 已修 |
| 2 | 1.3.0 | 整包 AAR `VerifyError` | 兼容性 | 已修 |
| 3 | 1.3.0 | package-private 成员跨包访问非法 | 兼容性 | 已修 |
| 4 | 1.4.0→1.5.0 | 字符串加密在 post-R8 层撞 65535 method index | 架构 | 1.5.0 已修 |
| 5 | 1.5.0 | 资源名混淆 → 运行时按名查找失败，调试面板崩溃 | 兼容性 | **未修** |
| 6 | 1.4.0 | 源码注释含真实接入工程标识，随 sources jar 永久发布 | 工程治理 | **未修** |
| 7 | 1.3.0~1.5.0 | 控制流三功能的能力边界与文档描述不一致 | 能力/文档 | **未修** |
| 8 | 1.3.0~1.5.0 | 字符串加密把 key 嵌在密文里，强度实际为 0 | 安全 | **未修** |

第 5–8 条是本版目标。**在真实工程"开箱即用"且功能名实相符之前，加新能力的边际价值低于补短板。**

## 2. 目标（可度量）

1. 真实工程开启全功能后，**不需要用户手写 keep 规则**即可跑通主要功能；确实需要手写时，molt 必须**在构建期明确告警并给出清单**，而不是运行时崩溃。
2. 发布产物（`jar` / `sources.jar` / `aar` / `apk` / `aab`）**零敏感标识**，由 CI 门禁保证。
3. 控制流相关能力**名实相符**：文档描述的效果与实际对反编译成本的影响一致，且可度量。

## 3. P0-1：资源名混淆 × 运行时按名查找

### 3.1 问题

`bundleResourceObfuscate` 用 ResChiper 重写 `resources.arsc` 的条目名之后，任何在运行时按**名字**查资源的库都会失效：

```
Resources.getIdentifier("dk_category_platform", ...)  →  0
                                                          ↓
DoKitCommUtil.getString(0)  →  Resources$NotFoundException: String resource ID #0x0
```

真实工程实测的调用链（1.5.0）：

```
MainIconDoKitView.onClick
  → DoKit.showToolPanel
    → DoKitReal.showToolPanel
      → DoKitViewManager.attachToolPanel
        → ToolPanelDoKitView.onViewCreated
          → generateKits
            → DoKitCommUtil.getString(DoKitCommUtil.getStringId(group.key))
              → Resources$NotFoundException: String resource ID #0x0
```

这是资源名混淆的**固有代价**（商业混淆器同样存在），但工具目前的处理方式是"什么都不说"，用户只能在崩溃后自己反推。

### 3.2 方案

**方案 A（首选）：静态推导 + 自动 keep**

1. 扫描 dex 常量池，收集传给 `Resources.getIdentifier(...)` / `getIdentifier(...)` 的**字符串常量**；
2. 反查 `resources.arsc`，把这些名字对应的资源条目加入 keep 白名单（不改名）；
3. 构建日志输出：`molt: 运行时按名查找的资源 N 个，已自动保留原名`。

前提是两者都能静态拿到——dex 常量池可读，arsc 条目可读，属于可做的范围。

**方案 B（降级，半天）：预置 + 告警**

1. 内置一份已知"运行时按名查找"的库清单（DoKit 及同类调试/插件化 SDK），命中包名即保留其资源前缀；
2. 无法识别的场景打 warning，列出**被改名且可能被运行时查找**的资源名清单，指明加进 `keepXmlFiles` 的方法。

**先做 B 保底，再做 A。** B 上线后，本次 DoKit 这类问题从"静默崩溃"变成"构建期可见"。

### 3.2.1 实施记录（方案 A 的核心已落地，APK 通道）

- 新增 `RuntimeLookupResourceScanner`：扫 APK 内所有 dex，找 `Resources.getIdentifier` 的
  **实参寄存器**，向前回溯写入它的 `const-string`；再读 `resources.arsc`（aapt2 proto，
  复用 `ApkResourceKeepVerifier.readResourceTable`）把名字反查成 `type -> names`。
- 命中项以 `KeepXmlParser.KeepResource(type, name)` 追加进 APK 引擎的 keep 列表，
  资源不再被改名。
- 构建日志：`运行时按名查找的资源 N 个（扫描 M 个 dex），已保留原名 K 条`；
  反查不到类型的会单独列出（可能是动态字符串）。
- **降级策略**：扫描或 arsc 解析抛异常时只告警、返回空列表，不让新功能变成新故障源。
- 测试：`RuntimeLookupResourceScannerTest` 5 例（35c/3rc 两种调用形态、夹参数准备指令、
  非 getIdentifier 不误报、空方法）。写测试时发现并修掉一个真 bug：`getIdentifier` 是实例
  方法，`registerC` 是 receiver，资源名在 `registerD`——按"取第一个寄存器"会拿到 `this`。
- 已知边界：只认编译期常量；AAB 通道已接线（扫 `base/dex/classes*.dex`，用 `base/resources.pb`
  反查类型；日志前缀带（AAB））；sample 新增 `getIdentifier("app_name")` 探针 + 验收断言
  `lookup=ok`——Pixel_4 实测通过（APK，46570 bytes），APK 与 AAB 的构建日志都会打印保留条数。
  真实工程（DoKit 那类 SDK）的端到端仍未验。

### 3.3 反向断言（ROADMAP §6 第 1 条，硬门槛）

| 开关 | 期望 |
|---|---|
| `bundleResourceObfuscate.enabled = true` | 白名单内资源名不变；白名单外资源名变短名 |
| `= false` | 所有资源名恢复原名 |

可度量指标：`resources.arsc` 中保留原名的条目数、被改名条目数。构建日志必须打印这两个数字。

### 3.4 验收

- **DoKit 面板在 molt 全功能包下点击可正常打开**（本次真实案例直接作为回归用例）；
- 单测覆盖"dex 常量 → 资源名 → 白名单"的推导；
- 真实工程三种状态可复现：开启（面板正常）／关闭（面板正常）／只开资源混淆（面板正常且日志有保留计数）。

### 3.5 成本

A：2–3 天；B：0.5 天。

## 4. P0-2：发布产物敏感信息门禁

### 4.1 问题

1.4.0 的 `KotlinMetadataRewriter.kt` 注释里写了真实接入工程的包名，这个注释同时进了：

- `plugin-1.4.0-sources.jar`（源码，任何人可下载）
- `plugin-1.4.0.jar`（内嵌 Java 代码模板字符串，`strings` 可见）

而 Maven Central 的 release **不可撤回**，所以这条泄露是永久的。更糟的是 commit message 当时也直接写了"脱敏真实工程标识"，等于给泄露打了告示牌。

### 4.2 方案

在 publish 之前增加一道**产物扫描**：

1. 输入：待发布的 `jar` / `sources.jar`（以及 AAR/APK/AAB 如适用）；
2. 规则：可配置的敏感模式（真实包名前缀、内部域名、内部标识格式等）；
3. 命中即 fail build，并打印命中文件 + 行/位置；
4. 规则文件随仓库维护，**不得**在仓库里写死真实值——用占位符 + 环境变量或本地未跟踪文件注入；
5. 同时扫描**提交信息**（`git log`），避免 commit message 本身成为告示牌。

### 4.3 反向断言

- 在注释中故意注入一条测试包名 → CI 必须红（并指出文件位置）；
- 移除后 → 绿；
- 扫描不得对正常构建产生超过数秒的额外耗时。

### 4.4 成本

0.5–1 天（扫描器 + 一处 CI 挂载）。

### 4.6 实施记录（✅ 已完成）

- 扫描器：`scripts/scan_publish_artifacts.py` — 逐 entry 读 jar（也支持 aar/apk/aab/zip/class/目录），
  先按文本匹配、失败再按原始字节匹配（覆盖 UTF-16 等编码）；`--scan-messages` 顺带扫 `git log`。
- Gradle 门禁：`verifyPublishArtifacts`，扫描 `build/libs`。
  - 挂在 `PublishToMavenRepository`（Central）与 `publishPlugins` / `publishMoltToGradlePortal`（Portal）上；
  - **不挂** `publishToMavenLocal`（本地发布无外泄风险）。
- 规则来源：内置结构性规则（绝对 home 路径、RFC1918 私网、AWS/GitHub/Slack 令牌形态）+
  `-PmoltSensitivePatterns`（优先）/ `MOLT_SENSITIVE_PATTERNS`（回退）/ `--patterns FILE`。
  真实标识不进仓库，仓库只存 `.molt-sensitive-patterns.example`（`gitignore` 掉本地文件）。
- 未配置注入规则时打印 `no injected patterns configured` 告警；`--require-patterns` 时直接失败。
- 反向断言（实测）：
  - 注入 `StringEncryptor`（jar 内真实存在的词）→ **38 findings，Task FAILED**；
  - 注入不存在的词 → clean；
  - 内置规则在真实历史上曾误报 `/home/runner/`（GitHub Actions 公开路径），已用负向前瞻排除——
    误报会让门禁被人关掉，这是必须处理的一类"缺陷"。
- `--require-patterns` 的退出码语义：0 干净 / 1 有发现 / 2 配置错误。

### 4.5 边界

这条只防**未来版本**。1.4.0 已在 Central 永久存在，只能走 Sonatype 删除申请（另行处理，不属于本版本范围）。

## 5. P0-3：控制流能力补强

### 5.1 现状：三个功能的真实边界（更正：此前漏了 `dexControlFlow`）

| 功能 | 阶段 | 实际行为 | 对反编译的影响 | 默认 |
|---|---|---|---|---|
| `dexPerturb` | post-R8 dex | 在方法体注入 `nop`，**不改变控制流** | 无。`nop` 不进反编译器 IR，jadx 输出与未注入一致 | 关 |
| `dexControlFlow` | post-R8 dex | **L2 指令替换**（`add-int` → `not-int`+`sub`+`add-int/lit8` 等）+ **L1 不透明谓词**（`const/16 v,0; if-eqz v,:live; <dead block>`） | 有。真正改动指令序列与分支；sample 全开时 896 个 L1 点 / 298 个 L2 点，`classes.dex` +16% | 关 |
| `cff` | pre-R8 class | 基本块平坦化（state 变量 + `switch` dispatch） | 有。实测 basic blocks +108.5%、branches +270%、jadx `if` +510% | 关 |

**关键事实**：`CONFIG.md` 在 `dexControlFlow` 一节里自己写着 *"unlike `dexPerturb`'s nop injection, this actually changes the instruction stream"* —— 说明作者当时已经清楚 `dexPerturb` 不提供反编译阻力，并用 `dexControlFlow` 做了替代。

因此 `dexPerturb` 与 `dexControlFlow` **功能重叠且更弱**：前者只加 `nop`，后者真改指令。`dexPerturb` 是历史遗留，README 仍把它与 `dexControlFlow` 并列展示，构成能力描述失真。

### 5.2 处置（按"能力"而非"功能"重排）

原拟的"把 `dexPerturb` 重做成 dex 层真扰动"**部分已被 `dexControlFlow` 满足**，所以正确做法不是再写一个扰动器，而是三件事：

**A. `dexPerturb` 下线（1.6.0）**
它没有独立价值：`nop` 既不改变控制流也不进 IR。选项：删除，或标记 `@Deprecated` 保留一个版本（推荐后者，给用户迁移时间），README/CONFIG/CHANNEL-MATRIX 同步降级为"legacy，等价于字节指纹扰动"。

> **12-15 已做**：`DexPerturbExtension` / `dexPerturb` 属性标记 `@Deprecated`，开启时构建期告警建议迁移到 `dexControlFlow`；README/CONFIG/CHANNEL-MATRIX 降级为 legacy；行为保留一个版本。

**B. `dexControlFlow` 增加 `flatten` 档（1.6.0，进行中）**

> **状态：`goto` 与条件跳转均已实现、接入 `dexControlFlow` 但**默认关闭**且未暴露 DSL——语义未在真机验证前不给用户打开。**
>
> 已完成（`DexControlFlowFlattener`）：跳过判定（构造器 / try-catch / monitor / switch /
> throw / 不支持的跳转形态 / 超限）、块边界推导、**空闲寄存器选择**（只认"从未被任何指令
> 引用"的寄存器——`getRegisterCount()` 只读、无法扩栈，因此不能靠活跃性分析挪活值，保守
> 但严格安全），以及 `Ok(blocks=0)` / `Failed(reason)` 的语义分离。
>
> 已实现（仅 `goto`）：把 `goto T` 改写成 `const/16 state, T的块号` + `goto dispatch`，
> 方法尾部追加 if 链分派表。两个关键 API 事实（都经过实验验证）：
> - `MutableMethodImplementation.newLabelForIndex(i)` 绑定的 label 在**插入指令后仍跟随
>   原指令**（index 0 → 1），这是整条实现路径成立的前提；
> - `OffsetInstruction.codeOffset` 是**代码单元**偏移、不是指令条数偏移，必须建
>   地址↔索引映射，否则块切分整体错位（写第一版时踩到并修正）。
>
> 已实现（条件跳转）：`if-xx T` 展开为
> `if-xx taken_label; const fall; goto dispatch; taken_label: const taken; goto dispatch`。
> 两条分支**都必须**显式 goto dispatch——taken 那条漏掉就会顺着执行 fall 的代码（第一版踩到，
> 已由测试断言锁住）。
>
> 已接入（默认关闭）：`DexControlFlowConfig.flattenEnabled`，与 L1/L2 **互斥执行**
> （平坦化已重写整个控制流，再插谓词只会互相破坏）；`Outcome` 增加 `flattenedMethods` 计数。
> DSL **暂不暴露**——未验证的功能不该给用户打开。
>
> **12-15 真机验收（第一次）：失败。** 打开 flatten 后 sample 启动即崩：
> `VerifyError: Fog.ks0(byte[],int,int,int,int,int) ... register v11 has type Conflict but expected Integer`。
> 平坦化作用到了插件自己生成的 helper 类（ChaCha20 的 `ks0..ks3`）。
> 加了排除（`/shell/fog/`、`/shell/fogassets/`、`/shell/junk/` 不参与平坦化）后不再崩，
> 但 sample 上 **平坦化=0 个方法**——之前那 148 个全部落在这几个生成包里。
> 也就是说：它目前还没在任何业务方法上跑通过。DSL 未暴露；开关只认内部
> Gradle 属性 `molt.dexControlFlow.flatten`（默认关）。**仍然不能给用户打开。**
> 下一步：查 `flattenCore` 的类型合并（跨块 label 的寄存器类型在 ART 上是
> Conflict）与业务方法的跳过原因。
>
> **12-15 第二次真机验收（加了 FlattenProbe 夹具后）：简单方法通过。** sample 之前
> "平坦化=0"是因为候选方法全被 R8 内联了，新增 keep 住的 `FlattenProbe` 后有
> `平坦化=1 个方法`，Pixel_4 上 `flatprobe=ok`、`flatsem=ok`——这是 flatten 第一次在
> ART 上真跑。但复杂方法（Fog 的 ChaCha20 helper，数组+循环）仍会 VerifyError，
> 生成包已排除；DSL 仍未暴露。
>
> **12-15 第三次：根因确认 + 守卫。** dexdump 里 Fog.ks0 的 v11 在 0x55 是 int
> （`or-int/2addr v10, v11`），同一方法里又是 long 低半（`const-wide/16 v11, 1`）——
> 共享 dispatcher 让所有块互为前驱，ART 在 label 处合并类型 → Conflict。
> 守卫：方法里任一寄存器既当 narrow 又当 wide/ref 就跳过平坦化（`mixed-register-kinds`）。
> 验证：临时去掉 Fog 的包级排除，平坦化 5 → 1（4 个 ks* 被守卫拦下），真机验收全绿；
> 包级排除已恢复作纵深防御。DSL 仍未暴露。
> **12-15 补充**：`invoke-*` 原来整类跳过、属于漏判；现按方法签名逐参数判种类
> （J/D 占两格、L/[ 为引用），并补 move-exception。单测加 invokeArgumentKindsAreChecked。
> 真机（R3CXC0AM45A）复验仍全绿（flatprobe=ok）。
>
> **12-15 决定：暂停（shelved）。** 继续深入的代价是补一个 dex 类型验证器——需要
> 类层次（App/依赖类可从 dex 拿，框架类要 classpath）与逐指令类型规则，或者换设计
> （寄存器溢出到数组 / 只做原语方法）。现在的 narrow/wide/ref 守卫是启发式，
> **引用类型的合并没有覆盖**（String vs Integer 合并成公共父类后当具体类型用）。
> 价值侧也没有支撑：class 层 CFF 已提供平坦化能力且真机验过，dex 层 flatten 的
> 增量收益没有数据。重启条件：有证据表明 R8 会破坏/绕过 class 层 CFF，或用户明确
> 需要 R8 之后的平坦化。代码保留在内部开关 `molt.dexControlFlow.flatten` 后面（默认关）。
>
> 7 例单测：6 例锁定"不该动的方法一个都不动"，1 例验证 `goto` 改写后指令结构合法且能序列化成 dex。
当前 `dexControlFlow` 只有 L1/L2 两类**局部**变换，不改变整体 CFG 结构。dex 层缺少的是与 CFF 等价的**全局平坦化**：CFG 切块 → 状态变量 → `packed-switch`/`sparse-switch` dispatch。

技术要点与风险：
- dexlib2 的 `MutableMethodImplementation` 只提供指令级替换，**不提供寄存器分配**，需自己保证寄存器不冲突；
- 没有 ASM 的 `COMPUTE_FRAMES`，帧验证由 ART 运行期裁决，算错即 `VerifyError`；
- 必须重算 try/catch 覆盖与 debug info；
- **必须有逐方法回退**：任一方法变换后验证不通过则还原，并计入 `skipped*` 计数（沿用 CFF 的 7 类口径）。

**C. CFF 两项改进（✅ 已实施）**
当前 CFF 的覆盖率被自己的默认值卡死：

| 限制 | 现状 | 改进 |
|---|---|---|
| `includeClasses` | 必须显式列出，不配即无效果 | 缺省时自动取 `projectPackagePrefixes` 内的类（显式列表仍可覆盖） |
| `maxInstructions` | 120，真实工程业务方法普遍超限 | 提到 1000，保留可配置上限 |
| `maxBlocks` | 12 | 放宽到 100 |

实测（sample，`-Pcff`）：显式列表 = 5 方法 / 6 候选；自动包前缀 = 77 方法 / 270 候选。
自动模式会扫进插件自己生成的 junk 包（顿化垃圾代码零收益），已加 `excludePackages` 排除，
排除后候选回到 30（全部是真实业务类）。单测 379/0，`regression.sh --fast` 58/0。

已知限制：自动模式不生成精确 keep（配置期不知道具体类），R8 可能内联部分状态机。

### 5.3 反向断言

| 项 | 度量 |
|---|---|
| CFF 改进 | 同一工程 `skippedTooLarge` 计数下降；basic blocks 增幅高于现状 +108.5% |
| `dexControlFlow` flatten 档 | 关闭 → jadx 输出回到基线；开启 → jadx 行数/`if` 数显著上升（**不是**仅 dex 体积上升） |
| `dexPerturb` 下线 | 移除后基线不变（因为它本就不改变语义），确认无功能回退 |

### 5.4 成本

`dexPerturb` 下线 + 文档校正：1 小时；CFF 两项改进：0.5–1 天；`dexControlFlow` flatten 档：1–2 周。

## 6. P0-4：字符串加密强度

### 6.1 问题：当前强度为 0

`StringEncryption.encrypt()` 把每明文 key 作为**密文前缀**一起输出：

```kotlin
val prefix = charArrayOf(k0.toChar(), k1.toChar(), k2.toChar(), k3.toChar())
return String(prefix) + String(chars)
```

`d()` 也从密文前 4 个 char 读 key；而 `buildFogSource` 生成的 `KEY` 数组**从未被 `d()` 引用**（死代码）。

后果：任意一个密文字符串都能离线自解——前 4 个 char 就是 key，其余按公开公式 XOR 回去。不需要 seed、不需要反编译、不需要 hook。

两个附加问题：

- 为保留字符串池去重，**相同明文 → 相同密文**，等于免费暴露字符串频率；
- 全部字符串共用单一 `Fog.d()` 入口，动态 hook 一次即可拿到全部明文。

对比定位：当前能力等价于 **grep / `strings` 防护**，不是加密。

### 6.2 为什么"换更强算法"不解决

加密强度 = 算法强度 × **密钥保密度**。dex 内算法必然可反编译，密钥又必须运行期可用，所以 AES-256 / ChaCha20 只增加开销，不增加攻击者成本——拿到密钥后一样解。

有效提升只能来自"密钥难提取"，不能来自"算法更强"。

### 6.3 方案（三步，逐级独立交付）

**第一步：key 不嵌密文（✅ 已实施）**
- 密文格式改为 `[4-char nonce][cipher]`；nonce 由 (seed 密钥, 明文 hash) 派生
- 密钥落到生成的 `K` int 数组（app 的 `Fog` 与 jar 的 `StringFog` 同步）
- 强度：从"零成本破解"→"需 dump 数组或拿到一对已知明密文"
- 去重**得以保留**（确定性 nonce 使相同明文仍产出相同密文，6.4 的取舍问题因此不存在了）
- 验证：`StringFogStrengthTest`（6 例，含"错误密钥解不出"这一核心断言）；单测 374/0、`regression.sh --fast` 58/0

**第二步：密钥隐藏（✅ 已实施）**
- 密钥拆成 `A` / `B` / `C` 三段，调用时 `rotateLeft(A[i] ^ B[i], C[i] & 31)` 组合还原
- 生成时先取 `rotateRight(k[i], r)` 再与随机掩码拆开，因此三段各自都不可直接使用
- 强度：静态 dump 得到三条互不相关的数组，需理解并实现组合逻辑才能还原
- 成本实测：单类内完成，未引入额外类，也没有改动密文格式（`encrypted` 数量与改造前一致）
- 边界：三段仍在同一个类里，读代码（jadx）能看懂组合过程——这抬高了"机械复制"的门槛，
  不是"不可还原"。真正的抗提取需要白盒，已明确不做（见 6.3 末段）

**第三步（可选）：算法升级 + 流式扩散（1–2 天）**
- 选 **ChaCha20** 而非 AES（纯 Java 实现快得多，无需硬件加速）
- 改为 `c[i] = p[i] ^ ks[i]`，`ks[i]` 依赖前一个密文字节（CBC 式）
- 强度：单字节错位即全崩，不能逐字节独立解
- 必须实测启动期密集调用的性能回归

**明确不做：白盒实现**
- 唯一能真正抗密钥提取的方案（密钥融进查找表），但成本极高、体积膨胀数十倍，且直接踩 ROADMAP §4「不做 VMP」的边界。

### 6.4 关键取舍：去重 vs 强度（第一步已解决——两者兼得）

当前把 key 塞进密文，唯一目的是"相同明文 → 相同密文"以保留 dex 字符串池去重。这个取舍得出的效果是**用全部强度换少量体积**，应当收回：

- 建议按"强度优先"重做：相同明文允许密文不同，去重让位于密钥保密；
- 若要保留去重，则必须接受该密文可被任何持有该字符串的人解出。

### 6.5 反向断言

| 步 | 度量 |
|---|---|
| 第一步 | ✅ `cipherIsNotSelfDecryptable`：用错误密钥的 `d()` 解同一密文，结果不等于原文 |
| 第二步 | 静态 dump 到的常量无法直接拼出 key（需跨类组合） |
| 第三步 | 改动任一密文字节，解密结果**全崩**，而非仅该字节错 |

### 6.6 文档同步

`CONFIG` / `README` 中 `stringEncrypt` 的描述必须写明"防 grep / `strings` 检索，不抗有意分析"；**禁止**出现"加密强度""AES 级别"这类措辞，避免再次高估能力。

### 6.7 成本

第一步 0.5 天；第二步 1–2 天；第三步 1–2 天。

## 7. P1-1：CI 稳定性

1.5.0 发版时四个 job 同时红，根因分散：

| Job | 根因 | 状态 |
|---|---|---|
| `publish`（429） | `repo.maven.apache.org` 按 IP 限流 | ✅ 已修（GCS 镜像前置 + 瞬态重试） |
| `extra-checks`（AAB 往返） | 同一限流 | ✅ 本地 59/0 全过，同上修 |
| `agp-matrix` | 冷缓存下 4 个 AGP + 3 个 Gradle | 待验证 |
| `runtime-smoke`（API 30/36） | 模拟器环境（本地真机 4 行脚本全过） | **待查** |

### 5.1 现状核查（2026-12-11）

429 修复（GCS 镜像 + 瞬态重试）之后，CI 已基本转绿：

| Run | 结果 |
|---|---|
| 2026-12-11 04:08 / 04:30 | Feature Probe **success**；AGP Compatibility **success** |
| 2026-12-11 05:13 | Feature Probe **failure** —— 只有 `F06-arsc-aab` 一行红 |

**F06 的失败本地无法复现**：用同一个 `-PtestAgp=8.13.2 -PtestGradle=8.13`（也是探针默认值）
强制重跑通过。没有 CI 日志访问权（私有仓库要求 admin），无法进一步定位。

`release-gate` 的 `needs` 是 `[unit, feature-probe-gate, runtime-smoke, mutation-check,
extra-checks, agp-matrix]`——六个 job 全绿才算发版通过。1.5.0 发版被卡就是这条链上
多个偶发失败叠加的结果。

### 5.2 本版已做：让失败可诊断

排查 F06 时发现一个具体缺陷：探针的完整输出写在 `mktemp` 临时文件里，**步骤一结束就丢了**，
失败时只剩 XML 里的一句断言。已改为：

- 日志落到固定路径 `plugin/build/probe-<feature>.log`；
- 失败步骤 `tail -300` 打到 job 输出（不必下载 artifact 就能看）；
- artifact 上传也带上 `probe-*.log`。

这是"下次失败能定位"的前提。**没有它，任何关于降级/重试的判断都是猜的。**

### 5.3 未做（缺证据，不硬改）

- **不把 `runtime-smoke` / `agp-matrix` 移出 `release-gate`**：PLAN 早先写过"修不好就降级为
  nightly"，但现在没有失败日志，无法判断是模拟器环境问题还是真实回归。把门禁降级来换绿色，
  等于用"看起来通过"替代"确实通过"——这正是 ROADMAP §6 第 1 条反对的做法。
- **不加重试**：同上，重试对偶发问题有效，对真实回归只是掩盖。
- `agp-matrix` 的缓存预热同理，等有日志后再决定。

### 5.4 关键发现：`continue-on-error` 掩盖了真实失败

盯 `06bb099` 这轮时发现一处**诊断陷阱**：

- `AGP Compatibility Probe` 的 `agp-probe (8.13.2, 8.13, required=1)` 被判失败；
- GitHub UI 与 REST API 都把 `Smoke` 步骤显示为 **success**；
- 但四个 E2E 步骤全部 **skipped**，`Fail if required row incomplete` 随后失败。

原因是步骤上加了 `continue-on-error: true`：**`conclusion` 会被改写成 success，只有 `outcome`
保留真实失败**。而 E2E 的 `if` 条件读的是 `steps.smoke.outcome`，所以骗不过它们——门禁的
判断是对的，是 `Smoke` 真的失败了，只是**从外面看不出来**。

已在 `Fail if required row incomplete` 里先把五个步骤的 `outcome` 打出来，避免下次再绕一圈。

### 5.5 结论：偶发，不是回归

同一份代码、**同一个 AGP 8.13.2 + Gradle 8.13 组合**：

| Workflow | 结果 |
|---|---|
| Feature Probe `F06-arsc-aab` | **success** |
| AGP Compatibility `agp-probe (8.13.2, 8.13)` | **failure** |

同组合一绿一红，且失败点每次不同（上一轮是 F06，这一轮是 AGP 的 Smoke），本地又都复现不了
——指向共享基础设施的偶发（依赖下载、runner 资源）。**不是代码回归。**

下一步需要：一次带上面新增 `outcome` 输出的失败 run 日志，才能确定是下载限流还是别的原因。
在那之前不动门禁、不加重试。

## 8. P1-2：第三个真实工程

ROADMAP §8 明确列的缺口：JNI-heavy / Compose / 动态特性 / KMP。

建议 **Compose**（覆盖面最广、与现有 sample 差异最大）。验收沿用 §11 五条门槛。

## 9. P2：维持 backlog 不动

- Full L2 substitution（需活跃性分析找 scratch register，1 周）
- `java.util.logging` 8 处收敛到 Gradle logger（半天）
- PNG lossless 压缩（纯体积优化，低价值）

## 10. 实施顺序（全部属 1.6.0）

**全部工作同属 1.6.0**，不拆版本。体量较大（约 5–6 周），因此按"可独立交付"的顺序分 9 批推进，每批都能单独合并、单独验证：

| 批次 | 内容 | 预计 | 可独立交付的理由 |
|---|---|---|---|
| **第 1 批** | ✅ `dexPerturb` 下线 + 文档校正（P0-3A/5.4） | 1 小时 | 已完成（12-15）：`@Deprecated` + 构建期迁移告警 + README/CONFIG/CHANNEL-MATRIX 降级为 legacy；行为保留一个版本 |
| **第 2 批** | ✅ CFF 两项改进（P0-3C） | 0.5–1 天 | 已完成（显式 5 方法 → 自动 77 方法；junk 已排除） |
| **第 3 批** | ✅ P0-4 字符串加密第一步：key 不嵌密文 | 0.5 天 | 已完成（374 单测 + 回归 58/0；真机已补验） |
| **第 4 批** | ✅ P0-2 发布产物敏感信息门禁 | 0.5–1 天 | 已完成（注入词实测 FAILED / 不存在词 clean / 本地发布不受影响） |
| **第 5 批** | P0-1 资源名混淆兼容（APK+AAB 已接） | 0.5–3 天 | 扫描器 + 5 例单测完成；AAB 已接线；**真实工程端到端待验** |
| **第 6 批** | ✅ P0-4 第二步：密钥三段拆分 | 1–2 天 | 已完成（单测 385/0，密文不变；第三步见第 8 批） |
| **第 7 批** | ⏸ `dexControlFlow` 的 `flatten` 档（P0-3B）**已暂停（shelved）** | 1–2 周 | 12-15 决定暂停：共享 dispatcher 的跨块类型合并在 ART 上报 VerifyError，只有 narrow/wide/ref 启发式守卫（引用类型合并未覆盖）；需要 verifier 级类型/生命周期分析。class 层 CFF 已覆盖能力、无非做不可的证据。DSL 未暴露，内部开关默认关 |
| **第 8 批** | ✅ P0-4 第三步：ChaCha20 + 流式扩散 | 1–2 天 | 已完成（单测 434/0；真机 fogbench=2570ns/次；入口分布与启动开销见 RESEARCH §6.7） |
| **第 8 批** | CI 稳定性：仅完成"失败可诊断"，根因待日志 | 1–2 天 | 现况：429 已修，F06 本地不复现 |
| **第 9 批** | 第三个真实工程（Compose） | 约 1 周 | 验收性质，最后做 |

合计约 5–6 周。**每批都必须过 §11 的五条门槛**，不允许"先合再补验收"。

**12-15 追加（原表未列，均已完成并验证）**：字符串密钥 P0+P1（128-bit 主密钥与 seed 解耦、每类 key、主密钥不进 dex、真机 `fogbench=3105ns`）；per-site key（`stringEncrypt.perSitePatterns`）；`leakGate` 三态 + 报告 + 证据复用（APK+AAB）；`retrace<Variant>DexStackTrace` 任务；输出 DEX 结构重解析校验；runtime-smoke 进入 push/PR 常规门禁。

## 11. 准入门槛

沿用 ROADMAP §6 五条，逐条对齐：

| # | 门槛 | P0-1 | P0-2 | P0-3 | P0-4 |
|---|---|---|---|---|
| 1 | 反向断言 | 开关两态的资源名保留/改名计数 | 注入测试必须红 | CFF：块数增幅；flatten：jadx 指标而非体积 | 密文单独不可解；改一字节全崩 |
| 2 | 设备三阶段 | 真实工程点击面板可打开 | 不适用（构建期） | 真实工程启动 + 三阶段全过 | 启动期解密性能不退化 |
| 3 | 无性能回归 | 资源混淆耗时增量可忽略 | 扫描 < 数秒 | 平坦化后方法数上升但启动时间不退化 | 启动耗时中位数不超基线 +5% |
| 4 | 文档同步 | CONFIG / ACCEPTANCE / CHANGELOG | 同左 | 同左（含 README 措辞修正） | CONFIG/README 去掉"加密强度"类措辞 |
| 5 | CI 覆盖 | 单测 + 真实工程回归 | CI 步骤 | G29 基准扩展 | 加"密文不可自解"单测 |

## 12. 不做

- 不引入新的混淆**类别**（如 VMP、native、RASP，见 ROADMAP §4）。
- `dexControlFlow` 的 `flatten` 档**不是**新增混淆类别，而是补上 dex 层缺失的全局平坦化（class 层 CFF 已有等价能力）；`dexPerturb` 下线属于能力收敛。
