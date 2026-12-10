# PLAN-1.6：真实工程兼容性

> 状态：规划中（未开工）
> 上一版：1.5.0（class 层字符串加密迁移 + 发布链路修复）
> 本文只定方向与验收，不写实现细节。

## 1. 为什么 1.6 不加新功能

ROADMAP 自己记着一条事实：

> 1.3.0: sample stayed green for months; the first real project exposed 3 problems in one day.
> "sample green" ≠ "usable in a project".

这句话在 1.5.0 又验证了一次。真实工程接入暴露的问题，清单如下：

| # | 版本 | 问题 | 性质 |
|---|---|---|---|
| 1 | 1.3.0 | AGP 9 配置期崩溃（`onVariants` 注册过晚） | 兼容性 |
| 2 | 1.3.0 | 整包 AAR `VerifyError` | 兼容性 |
| 3 | 1.3.0 | package-private 成员跨包访问非法 | 兼容性 |
| 4 | 1.4.0→1.5.0 | 字符串加密在 post-R8 层撞 65535 method index | 架构（1.5.0 已修） |
| 5 | 1.5.0 | 资源名混淆 → 运行时按名查找失败，调试面板崩溃 | **兼容性（未修）** |
| 6 | 1.4.0 | 源码注释含真实接入工程标识，随 sources jar 永久发布到 Maven Central | **工程治理（未修）** |

五个兼容性问题里四个已修，第 5、6 条是 1.6.0 的目标。**在真实工程"开箱即用"之前，加新功能的边际价值低于修兼容性。**

## 2. 目标（可度量）

1. 真实工程开启全功能后，**不需要用户手写 keep 规则**即可跑通主要功能；确实需要手写时，molt 必须**在构建期明确告警并给出清单**，而不是运行时崩溃。
2. 发布产物（`jar` / `sources.jar` / `aar` / `apk` / `aab`）**零敏感标识**，由 CI 门禁保证。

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
4. 规则文件随仓库维护，**不得**在仓库里写死真实值——用占位符 + 环境变量或本地未跟踪文件注入。

### 4.3 反向断言

- 在注释中故意注入一条测试包名 → CI 必须红（并指出文件位置）；
- 移除后 → 绿；
- 扫描不得对正常构建产生超过数秒的额外耗时。

### 4.4 成本

0.5 天（扫描器 + 一处 CI 挂载）。

### 4.5 边界

这条只防**未来版本**。1.4.0 已在 Central 永久存在，只能走 Sonatype 删除申请（另行处理，不属于本版本范围）。

## 5. P1-1：CI 稳定性

1.5.0 发版时四个 job 同时红，根因分散：

| Job | 根因 | 状态 |
|---|---|---|
| `publish`（429） | `repo.maven.apache.org` 按 IP 限流 | ✅ 已修（GCS 镜像前置 + 瞬态重试） |
| `extra-checks`（AAB 往返） | 同一限流 | ✅ 本地 59/0 全过，同上修 |
| `agp-matrix` | 冷缓存下 4 个 AGP + 3 个 Gradle | 待验证 |
| `runtime-smoke`（API 30/36） | 模拟器环境（本地真机 4 行脚本全过） | **待查** |

本版本内要做的：

- `runtime-smoke`：定位模拟器失败原因（KVM／超时／镜像），修不好就降级为 nightly，不要挂在发版闸门上反复红；
- `agp-matrix`：预热依赖缓存，缩短冷缓存时间。

## 6. P1-2：第三个真实工程

ROADMAP §8 明确列的缺口：JNI-heavy / Compose / 动态特性 / KMP。

建议 **Compose**（覆盖面最广、与现有 sample 差异最大）。验收沿用 §6 五条门槛。

## 7. P2：维持 backlog 不动

- Full L2 substitution（需活跃性分析找 scratch register，1 周）
- `java.util.logging` 8 处收敛到 Gradle logger（半天）
- PNG lossless 压缩（纯体积优化，低价值）

## 8. 版本切分

| 版本 | 内容 | 预计 |
|---|---|---|
| **1.6.0** | P0-1（方案 B 先行，A 跟进）+ P0-2 | 3–4 天 |
| 1.6.x | CI 稳定性（runtime-smoke / agp-matrix） | 1–2 天 |
| 1.7.0 | 第三个真实工程（Compose）+ L2 substitution | 1.5 周 |

## 9. 准入门槛

沿用 ROADMAP §6 五条，逐条对齐：

| # | 门槛 | P0-1 | P0-2 |
|---|---|---|---|
| 1 | 反向断言 | 开关两态的资源名保留/改名计数 | 注入测试必须红 |
| 2 | 设备三阶段 | 真实工程点击面板可打开 | 不适用（构建期） |
| 3 | 无性能回归 | 资源混淆耗时增量可忽略 | 扫描 < 数秒 |
| 4 | 文档同步 | CONFIG / ACCEPTANCE / CHANGELOG | 同左 |
| 5 | CI 覆盖 | 单测 + 真实工程回归 | CI 步骤 |

## 10. 不做

本版本不引入任何新混淆能力。允许的唯一"新功能"是**诊断能力**（告警、计数、清单），因为它直接服务于兼容性目标。
