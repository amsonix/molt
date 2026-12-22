# Molt Gradle Plugin

> English: [README.md](README.md)

[![license](https://img.shields.io/github/license/amsonix/molt)](LICENSE)
[![build](https://img.shields.io/github/actions/workflow/status/amsonix/molt/feature-probe.yml?branch=main&label=build)](https://github.com/amsonix/molt/actions/workflows/feature-probe.yml)
[![AGP 8.0.2 – 9.3.1](https://img.shields.io/badge/AGP-8.0.2%20%E2%80%93%209.3.1-blue)](docs/COMPATIBILITY.zh-CN.md)
[![release](https://img.shields.io/github/v/release/amsonix/molt?label=release)](https://github.com/amsonix/molt/releases)
[![PRs welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](https://github.com/amsonix/molt/pulls)

为 Android **代码与资源**提供构建期混淆保护：在常规 `assemble` / `bundle` 流程中自动注入 Junk Code、改写资源与 DEX，并输出完整 mapping。**无需额外 Gradle 任务**。

可应用到 **application**（保护 APK/AAB）或 **library**（保护要独立交付的 AAR），同一套 `molt { }` 配置。

适用场景：提升逆向 / 重打包成本、防止资源被自动化提取、多渠道与白标（white-label）构建隔离、SDK 独立交付。

| 项 | 值 |
|----|-----|
| Plugin ID | `io.github.amsonix.molt` |
| 扩展块 | `molt { }` |
| 当前版本 | `1.8.0` |
| 要求 | AGP **8.0.0 – 9.3.x**（探测矩阵）· [探测报告](docs/COMPATIBILITY.zh-CN.md) |
| 构建开销 | 真实多模块工程实测：**1.7 前能力集无显著开销**；opt-in 的 DEX flatten 单独测量 · [基准与复跑方法](docs/PERFORMANCE.zh-CN.md) |

## 它能做什么

| 能力 | 说明 |
|------|------|
| Junk Code | 生成 [utility 类](#术语说明) 增加 DEX 复杂度（`light` / `medium` / `heavy`）；可选生成 Activity，需 `activityCountPerPackage` + `mergeJunkManifest` 才写入 Manifest |
| 资源 Overlay | 编译期 source set 改写图片 metadata、可选 XML 注释（打包前） |
| 资源表混淆 | 产物打包后改写 APK/AAB 内 `resources.arsc` 与 res 路径；`style`/`styleable` 改名，`attr` 名默认保留（`obfuscateAttrNames=false`，可显式打开） |
| Component 改类名 | 将四大组件完整类名映射为随机短名（如 `SplashActivity` → `a.b.c`），改写 DEX / Manifest |
| View 改类名 | 替换 layout 中自定义 View 的完整类名 |
| 字符串加密 | class 文件阶段（R8 之前）ASM 改写：`LDC` 字符串 → ChaCha20 密文 + `Fog.d(...)` 解密；`static final String` 走 ConstantValue 通道；工程包内；128-bit 主密钥默认每次构建随机、`stringEncrypt.key` 可固定；每类一份 key，主密钥不进 dex；per-site 可选；dex 拆分交给 R8 |
| DEX nop 扰动（已移除） | 1.7.0 移除了 1.6 的 `dexPerturb` nop 注入实现；deprecated 的 `enabled`/`intensity` 仅为兼容保留，设置时告警且不改变产物；请改用 `dexControlFlow` |
| 控制流混淆 | R8 后真正的指令序列改写：`add/sub-int` 等价三元组、`2addr` → 23x、常量前恒真谓词 + 死块（`dexControlFlow`，light/full，默认关，可按方法正则排除） |
| 控制流平坦化 | class 文件阶段（R8 前）块级状态机（`cff`，opt-in 默认关；自动 keep、循环默认处理 `skipLoops=false`、上限 1000 指令/100 块；方法数预算固定优先级，`priorityClasses`/`priorityPackages`、含循环类优先、自动排除生成的 junk/fog/fogassets；构建期输出候选/预算截断/跳过原因） |
| DEX 层基本块平坦化（opt-in） | R8 后以 packed/sparse switch 为主 dispatcher，state 编号按方法种子生成互不相同的随机 key 并保留行号/调试信息；类型验证拒绝 switch 形态时回退 if 链，并在共享 dispatcher 仍被拒绝时回退到保留前驱类型的后继集合分组 dispatcher；通过 `dexControlFlow { enabled.set(true); flatten.set(true) }` 开启（默认关；保留内部属性 `-Pmolt.dexControlFlow.flatten=true` 作为 CI 覆盖）。当前 full-feature：91,579 个方法（45,672 shared + 45,907 partitioned），Pixel 4 全类 ART verify 与冷启动通过；保守准入仍限制覆盖（type-conflict 10,557；invalid-register 5,774）。见 [docs/design/DEX-FLATTEN.zh-CN.md](docs/design/DEX-FLATTEN.zh-CN.md) |
| assets 扰动 | 向 `assets/` 注入假字段 / 注释 / seed 派生假文件（APK + AAB） |
| assets 加密 | 清单命中文件加密 + `AssetManager.open()` 调用点改写为 `FogAssets.open()`；可选把 `res/raw` 命中文件也加密（`RawAssets`，魔数 + 头部密钥）（ContentProvider 自动初始化）；openFd 常量调用自动排除、AAPT no-compress 媒体扩展名（jpg/mp4/mp3/ttf 等 35 个）意图层排除、加密条目强制 DEFLATED（openFd 遇压缩必抛异常，杜绝密文 fd） |
| Mapping 合成 | 合并 R8、资源、改类名对照表，供 Crashlytics 上传 |
| Baseline Profile | 按合成 mapping 重编 `baseline.prof` / `baseline.profm` |
| so 明文扫描 | 构建期扫描 `lib/**/*.so` 的 URL/key/token 明文，写 `native-scan.txt` 并告警 |
| 构建期完整性 | `apksigner verify` + 证书 SHA-256 报告；`expectedCertificateSha256` 可钉死签名证书 |
| Keep 验包 | 可选校验 keep 资源未被误混淆 |
| 运行时按名查找保留 | 资源名混淆前扫描 `getIdentifier` 常量，按资源表自动保留名字（APK/AAB；扫描失败告警，不阻断构建） |
| 字符串自检 | `leakGate=fail/warn/off` 三态 + 报告 + evidence 复用，覆盖 APK/AAB/AAR/JAR；旧 `molt.failOnConstantValueLeak=true` 等价 `fail` |
| DEX 校验 / 栈还原 | 输出 DEX 重解析校验（寄存器/分支/payload/try）；app `retrace<Variant>DexStackTrace`、AAR `retrace<Variant>AarStackTrace`；debug-info 覆盖率低于 20% 告警 |
| 发布产物敏感扫描 | `publish` 前置 `verifyPublishArtifacts`，扫描可发布 jar / sources jar；真实标识通过 `-PmoltSensitivePatterns` 注入 |

> **执行顺序**：编译期 Junk / 资源 Overlay → R8 代码混淆 → R8 完成后改类名与资源表混淆 → 合成 mapping。

**编译期改名已彻底移除**：资源名只在产物上改（app 走 `resources.arsc`，library 走合并后的整包），因此产物里永远不会出现「原名 + 副本」两份。`res/raw/keep.xml` 的文件名与资源名原样保留。

**资源名混淆只在产物阶段做，但 AAR 也能做**：AAR 的 `res/` 保存的是符号名，逐模块改名会破坏跨模块引用（library 的 layout 引用依赖模块的 `@color/...`，依赖侧改名后引用就悬空）。所以单模块 AAR 不改名，而是在 `aarPackage` 合并出整包之后再改——那时全图可见，名字、`R.txt`、XML 引用可以一起换。app 侧仍然走 `resources.arsc`。

**app 与 library 的差别**：多数能力在 library 上都有对应实现（改类名/字符串加密走 class 文件 ASM 改写；控制流能力目前仅 app 通道）。library 侧的 `componentRename` / `viewRename` / `stringEncrypt` / `assetsEncrypt` **默认关闭**，需显式开启；Baseline Profile 与签名仍只属于 app 层。mapping 只写入构建输出目录，**不进入 AAR**，避免泄露原名与 seed。

## 威胁模型（安全边界）

**防护目标**：防静态解包——阻止攻击者直接解包 APK/AAB 读取敏感配置、定位业务逻辑、还原资源映射。

**防护边界（诚实声明）**：
- 所有客户端加密（含商业方案）密钥均在客户端，**不防定向攻击**（有工具和耐心的逆向者可通过分析解密函数还原）
- 字符串/资产解密函数**类名由 seed 派生随机化**（如 `Fxg3`、`Fovqk1`，每次构建不同），但解密函数本体仍在客户端 dex 中，定向分析定位解密函数后仍可还原——属已知边界
- 调用点改写只覆盖字节码中常量调用；动态拼接路径、反射读取的文件**不加密**（构建期告警提示）
- openFd/WebView 直读路径不经 Java 解密层：被 openFd 消费的媒体文件不加密（意图层），WebView `file:///android_asset/` 建议迁移 `WebViewAssetLoader`（其 `open()` 调用点被自动覆盖）

## 术语说明

| 术语 | 含义 |
|------|------|
| AGP | Android Gradle Plugin，Android 构建插件 |
| R8 | Android 官方代码压缩与混淆工具。app 通道：Release 需开 `isMinifyEnabled` 才有 post-R8 改类名；library package 通道：由 `aarPackage { minifyEnabled }` 控制（默认 `false`），与 AGP 自身的 `minifyEnabled` 无关；library compile-time 通道：不涉及 R8 |
| R8 完成后 | R8 跑完、APK/AAB 最终打包前的产物变换阶段（文档中曾写作 post-R8） |
| DEX | Android 字节码，打进 APK/AAB 的可执行代码 |
| utility 类 | Junk Code 生成的普通 Java 工具类，仅含随机方法/字段；不声明 Activity 等组件，默认不写 Manifest |
| 完整类名（FQCN） | 含包名的类全名，如 `com.example.SplashActivity` |
| Overlay | 编译期在源码 / 资源目录上叠加改写，再参与编译（打包前） |
| mapping | 混淆前后名称对照表，用于崩溃还原与 Crashlytics |
| Manifest | 应用清单 `AndroidManifest.xml` |
| variant | 构建变体，如 `googleRelease`（flavor + buildType，全小写） |

## 快速开始

**1. 引入插件**

`settings.gradle.kts`：

```kotlin
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("io.github.amsonix.molt") version "1.8.0" apply false
}
```

> 本地开发插件本身时，可用 Composite build：`pluginManagement { includeBuild("path/to/molt") }`，app 侧 `molt { }` 配置不变。

> **发布渠道**：1.3.0 及更早只发 Gradle Plugin Portal；1.4.0 起同时发布到 **Maven Central**
> （`repo1.maven.org`）。只配 `mavenCentral()` 的工程也能解析 `id("io.github.amsonix.molt")`。

**2. 应用到模块**

插件应用到哪个模块，哪个模块就启用（无需额外开关）。identity：app 用 `applicationId`，library 用 `namespace`。

`app/build.gradle.kts`：

```kotlin
plugins {
    id("com.android.application")
    id("io.github.amsonix.molt")
}

android {
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(/* ... */)
        }
    }
}

molt {
    junkCode { profile.set("light") }
}
```

> **为什么需要它**：混淆把符号移出外部契约——被混淆的名字对外不可见、跨版本也可能变。app 是终点，边界天然存在；AAR 外面还有宿主，**边界必须显式声明**。`aarPackage` 做的就是在一个半成品产物上重建这条边界，详见[文档第 1 节](docs/LIBRARY.zh-CN.md#1-核心概念包可见性与包隔离)。

library 模块（SDK 独立交付）用 `aarPackage` 产出受保护的 AAR：

```kotlin
// library/build.gradle.kts
plugins {
    id("com.android.library")
    id("io.github.amsonix.molt")
}

group = "com.example.sdk"        // 发布坐标（groupId）
version = "1.2.0"                // 必填，发布时校验

molt {
    seed.set(7)                                   // 默认 namespace.hashCode()

    componentRename.enabled.set(true)
    componentRename.excludePatterns.set(listOf("com.example.sdk.PublicActivity"))
    viewRename.enabled.set(true)
    viewRename.excludePatterns.set(listOf("com.example.sdk.PublicView"))

    aarPackage {
        mode.set("merge")
        minifyEnabled.set(true)                   // 在合并后的全图上跑 R8
    }
}
```

产物落在 `build/molt-aar/<variant>/`，含 AAR、POM、`r8-mapping.txt`、`resource-mapping.txt`。

**包可见性为什么是理解这一切的前提、八个选项、公开面怎么写、注意事项与排错，见 [Library / SDK 独立交付](docs/LIBRARY.zh-CN.md)。**

更多配置见 [配置模板](#配置模板) 或 [完整配置参考](docs/CONFIG.zh-CN.md)。

**3. 正常构建**

```bash
./gradlew :app:assembleRelease
# 或
./gradlew :app:bundleRelease
# library / SDK：合并成一个受保护的 AAR + POM，落在 build/molt-aar/
./gradlew :library:moltAarPackageRelease
./gradlew :library:moltPublishAarPackageReleaseToMavenLocal
```

> app 的 `assemble` / `bundle` 不会触发 library 的 AAR 变换（library 的编译期任务仍会执行）。library 的产物保护只在显式构建/发布 library AAR 时发生。

**4. 纯 JVM 项目（`java-library` / `java`）**

用**同一个** `io.github.amsonix.molt` id——插件按项目类型自动分流（Android → Android 通道，`java-library`/`java` → JAR 通道）。JAR 通道**无 Android/AGP 依赖**——仓库只需 `mavenLocal()/mavenCentral()/gradlePluginPortal()`，不需要 `google()`。它通过 `moltObfuscateJar` 任务原地改写项目的 `jar` 产物。

```kotlin
// build.gradle.kts
plugins {
    `java-library`
    id("io.github.amsonix.molt") version "1.8.0"
}

molt {
    cffEnabled.set(true)                  // 控制流平坦化（ASM）
    includeClasses.set(listOf("com/example/internal/Foo"))  // internal 名（斜杠）

    stringEncryptEnabled.set(true)       // LDC 字符串 → 密文 + StringFog.d()
    key.set("6a09e667f3bcc908b2fb1366ea957d3e")  // 128-bit 主密钥；CI 固定才可复现
    perSitePatterns.set(listOf("token"))  // 命中正则的站点用独立 key（1.6）
    seed.set(7)                          // 只影响类名/其它随机化，不再决定 key
    projectPackagePrefixes.set(listOf("com/example"))  // 只有这些包参与字符串加密

    renameClasses.set(true)              // opt-in：反射/ServiceLoader 风险自负
    classMapping.put("com/example/internal/Foo", "com/example/internal/Xa9")
}
```

| 选项 | 默认值 | 说明 |
|------|--------|------|
| `cffEnabled` | `true` | `includeClasses` 用 internal 名（`com/example/Foo`）；为空则不平坦化任何类 |
| `stringEncryptEnabled` | `false` | 会把纯 Java 的 `molt.jvm.StringFog` helper 编译进 jar；构建时需 JDK |
| `decryptVariants` | `4` | 解密入口数量（`d0..dN-1`），调用点按密文哈希分配；hook 单个入口只拿到它覆盖的那部分明文 |
| `key` | 未设置 → 每次随机（告警） | 128-bit 主密钥（32 位十六进制）；属性和 Android 的 `stringEncrypt.key` 同义；CI 固定后产物可复现 |
| `perSitePatterns` | 空 | 命中正则的每个站点用独立 key（per-site；1.6 新增，JAR 通道） |
| `leakGate` | `warn` | 1.6：class-file 自检门禁（`fail` / `warn` / `off`）；报告 `string-gate-report-jar.txt`；旧 `molt.failOnConstantValueLeak=true` 等价 `fail` |
| `projectPackagePrefixes` | 空 | 只有这些包下的类参与字符串加密 |
| `renameClasses` | `false` | 对显式映射的类做 ASM 改名；所有类都会重写以保持引用同步 |
| `classMapping` | 空 | `internal 名 -> internal 名`；不自动生成 |

`renameClasses` 与字符串加密可能破坏反射、`ServiceLoader`、序列化和配置驱动的类名——把这类类排除在 `classMapping` / `projectPackagePrefixes` 之外。helper 的 `d()` 方法与加密格式和 Android 通道共用同一份真相源（`StringEncryption`），单次工具链升级不会让两端失配。

完整设计与阶段记录：[JAR 支持设计](docs/design/JAR-DESIGN.zh-CN.md)。

## 常用配置

日常接入通常只需下列子块。**全部选项**（顶层、`resourceObfuscate` 细项、`verify*` / `failOn*` 等）见 [docs/CONFIG.zh-CN.md](docs/CONFIG.zh-CN.md)。

### 顶层（常用）

| 选项 | 默认值 | 说明 |
|------|--------|------|
| `enabled` | `true` | 插件总开关 |
| `enabledBuildTypes` | `release` | 仅对列出的 buildType 生效；需要时可加入 `debug`、`alpha` 等自定义 buildType |
| `seed` | `applicationId.hashCode()` | 混淆随机种子；同包名保持一致 |
| `autoDiscoverKeepXml` | `true` | 自动扫描 `res/raw/keep.xml` |

### `junkCode { }`

编译期生成 Junk 代码并打进 DEX。

| 选项 | 默认值 | 说明 |
|------|--------|------|
| `profile` | `light` | utility 类量级：`light` / `medium` / `heavy` / `custom` |
| `activityCountPerPackage` | `0` | 每子包 Activity 数；`0` = 不生成组件 |
| `mergeJunkManifest` | `false` | 合并 Junk Activity 到 Manifest（需上项 > 0） |

`profile` preset（仅 utility 类）：`light` 30 类 · `medium` 100 类 · `heavy` 1500 类。详见 [CONFIG.zh-CN.md](docs/CONFIG.zh-CN.md#junkcode--)。

```kotlin
// 默认：仅 utility 类
molt { junkCode { profile.set("light") } }

// utility + Activity 并写入 Manifest
molt {
    junkCode {
        profile.set("medium")
        activityCountPerPackage.set(2)
        mergeJunkManifest.set(true)
    }
}
```

### `componentRename { }` / `viewRename { }`

R8 完成后改类名（见 [术语说明](#术语说明)）。组件表示例：

```
com.example.app.SplashActivity       →  a.b.c
```

类名 simple name **也会变**，不是「只换包名」。两子块默认均为 `enabled = true`，可按 variant 关闭。

### `variantConfig { create("<variant>") { } }`

按 variant 名（如 `googleRelease`）覆盖全局配置：

```kotlin
variantConfig {
    create("googleRelease") {
        junkCode { profile.set("heavy") }
        componentRename { enabled.set(false) }
    }
}
```

可覆盖项汇总见 [CONFIG.zh-CN.md → variantConfig](docs/CONFIG.zh-CN.md#variantconfig-createvariant--)。

## 配置模板

```kotlin
molt {
    junkCode {
        profile.set("medium")
        // 默认不生成 Activity、不写 Manifest；需要时再开：
        // activityCountPerPackage.set(2)
        // mergeJunkManifest.set(true)
    }

    resourceObfuscate {
        imageAntiDetect.set(true)
    }

    bundleResourceObfuscate {
        enabled.set(true)
        obfuscateApk.set(true)
    }

    componentRename { enabled.set(true) }
    viewRename { enabled.set(true) }

    autoDiscoverKeepXml.set(true)

    variantConfig {
        create("googleRelease") {
            junkCode { profile.set("heavy") }
            verify {
                verifyApkKeep.set(true)
                verifyBundleKeep.set(true)
            }
        }
    }
}
```

## 保护关键资源

在任意模块的 `res/raw/keep.xml` 中声明不可混淆的资源：

```xml
<resources xmlns:tools="http://schemas.android.com/tools"
    tools:keep="@string/app_name,@layout/activity_main" />
```

- **精确条目**（`@layout/foo`）：制品中存在时保留原名
- **通配前缀**（`@drawable/ad_`*）：仅作白名单，不要求制品必含

插件会自动合并 app 与依赖 library 中的 keep 文件：`res/raw/keep.xml`，以及 res/raw 目录下任意含 `tools:keep` / `tools:discard` 的 XML（与 aapt2 一致，按内容识别）。

## 产物路径

app 默认输出根目录：`<rootProject>/build/molt/<variant>/`（不在 `app/build` 下）。
library 的输出根目录：`<library>/build/molt/<variant>/`（避免与 app 同名 variant 撞路径）。mapping 只写入构建输出，**不打包进 AAR**。

| 路径 | 说明 |
|------|------|
| `build/molt/<variant>/component-mapping.json` | Component 改类名 mapping |
| `build/molt/<variant>/component-mapping.txt` | Component 改类名报告 |
| `build/molt/<variant>/view-mapping.json` | View 改类名 mapping |
| `build/molt/<variant>/view-mapping.txt` | View 改类名报告 |
| `build/molt/<variant>/apk-resource/resources-mapping.txt` | APK 资源表混淆 mapping |
| `build/molt/<variant>/bundle-resource/resources-mapping.txt` | AAB 资源表混淆 mapping |
| `app/build/outputs/mapping/<variant>/molt-mapping.txt` | **合成 mapping**（R8 + 改类名）；Crashlytics 上传目标 |
| `app/build/molt/molt-junk-keep.pro` | Junk 类自动 ProGuard keep |
| `library/build/molt-aar/<variant>/<artifactId>-<version>.aar` | 受保护的 AAR |
| `library/build/molt-aar/<variant>/<artifactId>-<version>.pom` | 坐标 + 外部依赖 |
| `library/build/molt-aar/<variant>/r8-mapping.txt` / `resource-mapping.txt` | 类名 / 资源名 mapping（发布时作为 classifier 附件） |
| `library/build/molt-aar/<variant>/merge-report.txt` | 合并范围与冲突覆盖记录（通过也保留） |

执行 `./gradlew :app:moltPrintVariantPlan` 可打印各 variant 开关与路径。

## 注意事项

1. **是否需要 R8 取决于通道**：app 通道（APK/AAB）的 Release 需开启 `isMinifyEnabled = true`，Component / View 改类名在 R8 完成后 patch DEX，无混淆则跳过；library 的编译期通道（`aarPackage { mode = off }`，默认）完全不涉及 R8；library 的打包通道由 `aarPackage { minifyEnabled = true }` 控制（默认 `false`），且不要同时开启 AGP 自身的 `minifyEnabled`。
2. **默认 buildType**：默认仅对 `release` 生效（`enabledBuildTypes`）；要对 `debug` 或自定义 buildType（如 `alpha`）生效需显式加入。
3. **Junk** `profile` **≠ Manifest**：`light/medium/heavy` 只调 utility 类数量；Manifest 变更需 `activityCountPerPackage` + `mergeJunkManifest`。
4. **keep 先于混淆**：广告 / Firebase 等 SDK 关键资源写入 `keep.xml`，并视情况开启 `verifyApkKeep` / `verifyBundleKeep`。
5. **AGP 版本**：建议 8.13.x；不一致时默认 warn，可设 `failOnAgpToolchainMismatch = true` 强制 fail。
6. **Crashlytics 接线**：生产环境可设 `failOnCrashlyticsHookFailure = true`，避免 upload 接线失败仅 warn。
7. **Configuration Cache**：兼容 Gradle Configuration Cache；可在 `gradle.properties` 开启 `org.gradle.configuration-cache=true`（见 [COMPATIBILITY.zh-CN.md](docs/COMPATIBILITY.zh-CN.md)）。
8. **Crashlytics 与可复现构建**：Crashlytics Gradle 插件每次构建都会重新生成 `mapping_file_id` 资源，导致 R8（资源收缩）每次重跑、增量构建失效、产物不可字节级复现。这是预期行为，每个构建自带匹配的 mapping 上传；如需字节级复现，可固定/缓存 mapping file id（如提交 `mappingFileId.txt`）或在该构建去掉 Crashlytics 插件。
9. **mapping 对输入敏感**：改类名 mapping 由扫描的源码（app + library 模块）重新生成，**任意源码文件变化都会整体重 roll 所有改名**。不要依赖跨构建稳定的类名；始终上传同一构建产出的合成 mapping。
10. **library 保护独立交付场景**：library 侧改类名 / 资源名 / 字符串加密 / assets 加密默认关闭，需显式开启；`seed` 默认 `namespace.hashCode()`。SDK 公共 API 请用 `keep.xml` 或排除规则保护。
11. **mapping 不进 AAR，但可以随产物发布**：mapping 与 seed 不写入 AAR 内部，而是留在 `build/molt-aar/<variant>/`；`moltPublishAarPackage<Variant>ToMavenLocal` 会把它作为 classifier 附件一起发（`<artifact>-<version>-r8-mapping.txt`）。消费方解崩溃栈需要它。

## 升级 AGP

项目升级 AGP / Gradle 时建议：

1. 在 molt 仓库跑 `./tools/agp-compat.sh`（或 CI 矩阵）验证目标 AGP。
2. 跑 `FEATURE_PROBE_TIER=gate ./tools/feature-probe.sh` 做功能回归。
3. 临时设 `molt { failOnAgpToolchainMismatch.set(true) }` 捕获 aapt2-proto / bundletool pin 漂移。
4. 重编 release APK/AAB，核对 `molt-mapping.txt` 与 Crashlytics 接线（`moltPrintVariantPlan`）。

详见 [docs/COMPATIBILITY.zh-CN.md](docs/COMPATIBILITY.zh-CN.md)。

## 示例工程

仓库 `sample/` 目录提供 app + library + flavor 的最小示例。

**插件解析（二选一）：**

- **Composite build**（推荐，在 molt 仓库内开发）：`sample/settings.gradle.kts` 使用 `pluginManagement { includeBuild("..") }`，可去掉 `mavenLocal()`。
- **Maven Local**：先执行 `./gradlew :plugin:publishToMavenLocal`，再构建 sample（当前仓库默认方式）。

```bash
./gradlew -p sample :app:assembleGoogleRelease
# library 独立交付（需在 sample/library/build.gradle 应用 molt 插件）
./gradlew -p sample :library:moltAarPackageRelease
```

详见 [sample/README.md](sample/README.md)。

## 更多文档

`docs/` 下的维护中主题文档都成对提供：英文 `NAME.md` 与中文 `NAME.zh-CN.md`。
版本说明按版本命名：`docs/releases/<version>.md` 与对应的 `<version>.zh-CN.md`。
一次性的调研、验证或规划快照并入所属主题文档，不再单独新增带日期或带版本号的文件。

| 文档（中文 · English） | 内容 |
|------------------------|------|
| [验收标准](docs/ACCEPTANCE.zh-CN.md) · [English](docs/ACCEPTANCE.md) | 验收标准、验证覆盖与真机证据 |
| [配置参考](docs/CONFIG.zh-CN.md) · [English](docs/CONFIG.md) | 全部配置项 |
| [路线图](docs/ROADMAP.zh-CN.md) · [English](docs/ROADMAP.md) | 路线图、backlog 与 1.8.0 计划/交付记录 |
| [调研汇总](docs/RESEARCH.zh-CN.md) · [English](docs/RESEARCH.md) | 调研、竞品定位与工程记录 |
| [性能](docs/PERFORMANCE.zh-CN.md) · [English](docs/PERFORMANCE.md) | 构建开销与性能实测 |
| [兼容性](docs/COMPATIBILITY.zh-CN.md) · [English](docs/COMPATIBILITY.md) | AGP/Gradle 兼容性 |
| [Feature probe](docs/FEATURE-PROBE.zh-CN.md) · [English](docs/FEATURE-PROBE.md) | 功能探针矩阵设计与 CI 分层 |
| [通道矩阵](docs/CHANNEL-MATRIX.zh-CN.md) · [English](docs/CHANNEL-MATRIX.md) | APK/AAB/AAR/JAR 通道能力矩阵 |
| [Library/SDK 交付](docs/LIBRARY.zh-CN.md) · [English](docs/LIBRARY.md) | 独立 AAR 交付 |
| [DEX-FLATTEN 设计](docs/design/DEX-FLATTEN.zh-CN.md) · [English](docs/design/DEX-FLATTEN.md) | DEX 层平坦化设计、安全与实测 |
| [JAR 设计](docs/design/JAR-DESIGN.zh-CN.md) · [English](docs/design/JAR-DESIGN.md) | JAR 通道设计 |
| [Library 设计](docs/design/LIBRARY-DESIGN.zh-CN.md) · [English](docs/design/LIBRARY-DESIGN.md) | AAR 整包模式设计 |
| [1.8.0 发布说明](docs/releases/1.8.0.zh-CN.md) · [English](docs/releases/1.7.0.md) | 1.8.0 说明；1.3.0–1.8.0 在 `docs/releases/` 中使用同样的版本配对 |

接入示例与插件开发文档：[sample/README.md](sample/README.md)、[plugin/README.md](plugin/README.md)；版本历史：[plugin/CHANGELOG.md](plugin/CHANGELOG.md)。
