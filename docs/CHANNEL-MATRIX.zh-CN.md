# 通道能力矩阵（Android 三通道 + JVM/JAR）

> 用途：查"某个能力在某条通道上到底有没有、怎么开"。
> 使用说明见 [LIBRARY.zh-CN.md](LIBRARY.zh-CN.md)，设计依据见 [design/LIBRARY-DESIGN.zh-CN.md](design/LIBRARY-DESIGN.zh-CN.md)。

## 1. 三条通道

| 代号 | 触发条件 | 产物 |
|---|---|---|
| **A** = app | `com.android.application` | APK / AAB |
| **L** = library 编译期 | `com.android.library`，`aarPackage { mode = off }`（默认） | 无受保护的 AAR；只影响编译期生成的代码与资源 |
| **P** = library 整包 | `com.android.library`，`aarPackage { mode = single 或 merge }` | `build/molt-aar/<variant>/` 下的 AAR + POM + mapping |

三条 Android 通道共享同一份 `molt { }` DSL 与同一套 variant 计划，差别只在**产物改写挂在哪一步**。
JVM/JAR 通道（`java-library` / `java`）是独立的第四条，1.6 能力见 §7。

- **A**：产物是终点，改写直接作用在 APK/AAB 上
- **L**：产物不动，只在编译期往工程里注入东西
- **P**：产物是一个 AAR，在合并之后改写

## 2. 保护能力

图例：✅ 有能力 · ❌ 没有 · — 该通道没有这个对象

| 能力 | A | L | P | P 的开关（默认） |
|---|:---:|:---:|:---:|---|
| Junk Code | ✅ | ✅ | ✅ | `junkCode.enabled` |
| 资源 overlay（XML 占位 / 图片处理 / 微压缩） | ✅ | ✅ | ✅ | `resourceObfuscate.injectXmlJunk` 等 |
| keep.xml 发现与合并 | ✅ | ✅ | ✅ | `keepXmlFiles` / `autoDiscoverKeepXml` |
| Fog / FogAssets 源码生成 | ✅ | ✅ | ✅ | 跟随对应功能 |
| 字符串加密 | ✅ | ❌ | ✅ | `stringEncrypt.enabled`（library 默认 false） |
| 组件改名 | ✅ | ❌ | ✅ | `componentRename.enabled`（同上） |
| View 改名 | ✅ | ❌ | ✅ | `viewRename.enabled`（同上） |
| **资源名混淆** | ✅ | ❌ | ✅ | **恒开**，无开关 |
| assets 保护 / 加密 | ✅（TypedValue raw overload，1.7 P0-2） | ❌ | ✅ | `assetsProtect.enabled` / `assetsEncrypt.enabled` |
| DEX / class 扰动 | ❌ | ❌ | ❌ | `dexPerturb` 实现已在 1.7.0 移除；兼容开关 no-op。控制流保护用 `dexControlFlow` |
| R8（shrink + 类名混淆） | ✅ | ❌ | ✅ | `aarPackage.minifyEnabled`（默认 false） |
| **bundle 资源混淆**（`resources.arsc`） | ✅ | ❌ | ❌ | AAR 里没有 arsc |

## 3. 验证与交付

| 能力 | A | L | P | 说明 |
|---|:---:|:---:|:---:|---|
| aapt2 link 引用检查 | ❌ | ❌ | ✅ | `aarPackage.verifyResources`（默认 true） |
| keep 验包 | ✅ APK / AAB | ❌ | ✅ AAR | `verifyApkKeep` / `verifyBundleKeep` / `verifyAarKeep` |
| 结构自检（R 引用 / 资源引用 / R.txt） | ❌ | ❌ | ✅ | 合并后与改名后各跑一次 |
| consumer rules 覆盖检查 | ❌ | ❌ | ✅ | 构建期自动 |
| mapping 输出 | ✅ | ❌ | ✅ | P：`r8-mapping.txt` + `resource-mapping.txt` |
| Baseline Profile 同步 | ✅ | ❌ | ❌ | profile 是 APK 概念 |
| Crashlytics mapping 上传 | ✅ | ❌ | ❌ | 没有消费方构建上下文 |
| 签名 / 对齐 | ✅ | ❌ | ❌ | AAR 不签名 |
| 发布到 Maven | ❌ | ❌ | ✅ | `moltPublishAarPackage<Variant>ToMavenLocal` |

## 4. L 那列为什么全是 ❌

`mode = off` 时 molt 只做两件事：往工程里注入源码/资源（编译期），以及**在设了产物级开关时告警**。

```
molt: :library 启用了 componentRename, stringEncrypt, ..., aarPackage.minifyEnabled，
      但 library 模块不再产出受保护的 AAR；
      这些开关只在 molt { aarPackage { mode.set("single") 或 mode.set("merge") } } 下生效。
```

换句话说，L 不是"功能少一半"的通道，而是**只保留编译期能力的通道**。要产物保护就必须进 P。

## 5. 各通道独有的东西

| 只有 A 有 | 只有 P 有 |
|---|---|
| 签名 / 对齐 | 合并依赖（`mode = merge`） |
| Baseline Profile 同步 | aapt2 link 引用检查 |
| Crashlytics 上传 | keep 验包（AAR） |
| arsc 层资源名混淆 | consumer rules 覆盖检查 |
| | 发布 AAR + POM + mapping |

## 6. 怎么复核这张表

某个开关在某条通道是否真的接线，看该通道的 Task 是否声明了对应 `@Input`：

```bash
# P 的输入都在这个任务上
grep -n "@get:Input" plugin/src/main/kotlin/io/github/amsonix/molt/MoltObfuscateAarPackageTask.kt

# L/A 的编译期输入
grep -n "@get:Input" plugin/src/main/kotlin/io/github/amsonix/molt/MoltObfuscateGeneratedResourceTasks.kt
```

声明了 `@Input` 且任务里读它，才会真的影响构建产物；只是 DSL 上有属性、任务没读，就是"设了不生效"，应该在告警清单里出现。

## 7. 1.6.0 能力 × 通道（含 JVM/JAR）

> 「测试」列写明当前**自动断言**的位置；“未接线/未验证”会在备注里说明。

| 1.6 能力 | A (APK/AAB) | P (AAR) | J (JVM jar) | 当前自动断言 |
|---|:---:|:---:|:---:|---|
| 密钥模型（显式 key / 未设置告警 / per-class key） | ✅ | ✅ | ✅（`key`） | APK：固定 key 两次同哈希 + `-PnoSampleKey` 告警；JAR：`-PjvmKey` 决定性；AAR：sample 固定 key + 反射 |
| ChaCha20 + 流式扩散 | ✅ | ✅ | ✅ | APK `fogbench=`；AAR/JAR 真实 JVM 反射解密 |
| `static final String` ConstantValue | ✅ | ✅ | ✅ | APK `const=ok`；AAB dex 无明文；AAR/JAR 反射读回 |
| per-site key (`perSitePatterns`) | ✅ | ✅ | ✅（1.6 新增） | APK `perseite=ok`；AAB/AAR 明文消失；JAR 单测 + sample 夹具 |
| 自检门禁/报告/evidence | ✅ APK/AAB（源残留拆分，1.7 P0-1） | ✅ class-file（1.6） | ✅ class-file（1.6） | APK/AAB 拆 `inScopeLeaked`/`projectPackageLeaked`/`externalLeaked`，`fail` 看源残留；AAR `string-gate-report-aar.txt` / JAR `string-gate-report-jar.txt`；evidence 复用；旧 `molt.failOnConstantValueLeak` 对三条通道生效；单测 `ClassStringLeakGateTest` |
| 输出 DEX 结构重解析校验 | ✅ APK/AAB | —（无 DEX） | —（无 DEX） | sample 构建；AGP 矩阵 4 档逐档断言 |
| retrace 任务 | ✅ app variants | ✅ AAR package（1.6） | ❌（无 R8 mapping） | app `sample/retrace-probe.txt`；AAR `sample/library-retrace-probe.txt`（a→readStyleable） |
| 运行时按名查找保留 | ✅ APK/AAB（全限定名与未反查分类，1.7 P0-2） | ❌（app 侧处理） | — | APK `lookup=ok`/`lookupfull=ok`；AAB 构建扫描；21 个未反查已分类 |
| 发布产物敏感扫描 | 插件级，不按通道 | | | `verifyPublishArtifacts`（G35） |
