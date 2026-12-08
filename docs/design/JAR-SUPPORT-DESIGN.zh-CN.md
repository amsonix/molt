# molt JAR 通道设计（方案，未实施）

> 状态：**设计草案**。用户问"纯 JVM 项目（服务端/桌面/中间件）能否支持 JAR"，本文给出基于现有代码的可行性分析与实施方案。
> 不是承诺排期；实施前需确认目标场景（见 §7）。

## 1. 结论先行

**能支持，且比想象中便宜**——因为 class 层引擎已经存在。
**但不是"全能力支持"**：依赖 DEX / Android 资源的那批能力在 JAR 上结构性不可用。

核心发现：`AarClassRenamer.rewriteJar(inputJar, outputJar, ...)` 已经是 **jar → jar 的 ASM 变换引擎**，
且内部已挂了字符串加密（`stringEncrypt`）、扰动（`perturb`）、assets 调用点改写（`assetsCallSite`）。
`CffClassTransformer.transform(classBytes, ...)` 是**纯 ASM、class 进 class 出**，无 Android 依赖。

所以 JAR 通道不是"从零实现 class 层工具"，而是：
**复用现有 class 引擎 + 新增一条 Gradle 接入路径（java-library）+ 适配配置/产物路径 + 验证。**

## 2. 为什么现在不行

`MoltObfuscatePlugin.apply()` 只挂两个钩子：

```
target.plugins.withId("com.android.library") { ... }
target.plugins.withId("com.android.application") { ... }
```

所有 wiring 都走 `androidComponents.onVariants`。纯 `java-library` / `java` 项目：
- 不触发任何钩子 → 插件等于没应用
- 没有 AGP variant → 现有 variant wiring 全部无法复用

## 3. 能力清单（JAR 通道可用 / 不可用）

| 能力 | JAR 支持 | 依据 / 备注 |
|---|:---:|---|
| 类名 / 方法名 / 字段名混淆 | ✅ | 复用 `AarClassRenamer` 的 ASM Remapper（去掉 R 类/resourceField 部分） |
| 字符串加密 | ✅ | 复用 `replaceStringsConstString`（class 层），需去掉对 DEX FogAssets 描述符的依赖 |
| 垃圾代码注入 | ✅ | 生成 .class 即可，不依赖 Manifest |
| DEX 扰动（dexPerturb） | ⚠️ | 现有 `AarPerturbVisitor` 是 class 层，可复用；但 `dexPerturb` 名字/配置语义要区分 |
| CFF 控制流平坦化 | ✅ | `CffClassTransformer` 纯 ASM，直接复用（含保守跳过策略） |
| 组件 / View 改名 | ❌ | 需要 AndroidManifest + R 类 + DEX post-R8，JAR 无这些 |
| dexControlFlow / L1 / L2 | ❌ | 基于 dexlib2 的 DEX 指令，JAR 无 DEX 阶段 |
| 资源名 / arsc / styleable 混淆 | ❌ | JAR 无 Android 资源 / resources.arsc |
| assets / res/raw 加密 | ❌ | JAR 无 assets / res（普通资源用 jar 条目，无运行期解密入口） |
| Baseline Profile / Crashlytics mapping | ❌ | Android 产物概念 |
| 构建期 so 扫描 / 完整性校验 | ❌ | APK/AAB 概念 |
| 可验证性（单测/确定性/反向断言） | ✅ | 本项目的横向能力，JAR 通道同样适用 |

**定位**：JAR 通道 = "molt 的 class 层子集"，不是完整 molt。

## 4. 实施方案（分阶段）

### 阶段 A：最小可用（先证明能跑通）

1. **接入钩子**：`MoltObfuscatePlugin.apply()` 增加
   ```
   target.plugins.withId("java-library") { wireJarChannel(target) }
   target.plugins.withId("java") { wireJarChannel(target) }   // 可选
   ```
2. **新 extension `jar { }`**（或复用顶层，但加 `jar.enabled`）：
   - `enabled`（默认 false）
   - `renameClasses`、`cff.enabled`、`stringEncrypt.enabled`、`junk.enabled`
   - `include` / `exclude` 类匹配（正则）
   - `seed`、`outputDir`（默认 `build/molt-jar/<sourceSet>/`）
3. **新 task `MoltObfuscateJarTask`**：
   - 输入：`jar` task 的输出（或 sourceSets 的 classes dirs）
   - 处理：调用 `AarClassRenamer.rewriteJar()` 的 class 变换部分（拆出一个不依赖 R 类/资源的纯 class 变换入口）
   - 输出：混淆后的 jar，替换 `jar` task 产物供下游消费
4. **接入点**：`jar` task 的 `archiveFile` / `classes` 输出；用 `tasks.named("jar") { finalizedBy(...) }` 或 artifact transform。
   **注意**：不能破坏 Gradle 的 up-to-date / cache —— 新 task 必须有完整 `@Input` / `@Output` 声明。
5. **单测**：造 fixture jar（几个 .class），断言改名后类名变化、字符串不再明文、CFF 生效、可 `java -cp` 运行。

### 阶段 B：能力补齐与边界

- 拆出 `ClassTransformPipeline`：把 `AarClassRenamer.rewriteJar()` 里的 class 变换逻辑抽成独立函数，AAR 通道和 JAR 通道共用，避免两套实现漂移。
- 字符串加密的 FogAssets 依赖解耦：JAR 没有 Android 的 `FogAssets`，需要生成纯 Java 的解密 helper（现有 `FogAssetsSource` 生成的是 Android 版）。
- junk code：生成 .class 后要能被 jar 打包，且不引用 Android 类。
- 映射输出：`class-mapping.txt`（原名→混淆名），供堆栈还原。

### 阶段 C：可验证性（molt 差异化，必须做）

- 反向断言：关掉 `jar.enabled` 产物回到基线；逐能力关掉能恢复对应变化。
- 确定性：同 seed 同输入两次构建 jar 字节一致。
- 运行验证：混淆后的 jar 能被真实 JVM 加载并跑通既有测试（用 sample JVM fixture 或真实项目）。
- CI：接入 `regression.sh` 的 `--jar` 档 + `release-gate`。

## 5. 关键风险与对策

| 风险 | 对策 |
|---|---|
| **反射 / 序列化 / 配置驱动类名被改坏** | 这是 JVM 混淆的头号问题（Spring、Jackson、ServiceLoader、资源里的类名）。默认 `renameClasses=false`（opt-in），并强制 keep 规则：`META-INF/services/*`、注解、反射字符串。 |
| **双层混淆**：JAR 被 Android app 消费时，app 端 molt 会再混淆一次 | 文档明确：JAR 通道与 app 通道不要同时开同类能力；提供"已混淆"标记供 app 端识别跳过。 |
| **Gradle up-to-date / cache 破坏** | 新 task 完整声明 `@Input`/`@Output`；沿用现有 `MoltOutputPaths` 和增量策略。 |
| **class 引擎漂移** | 抽取公共 `ClassTransformPipeline`，AAR/JAR 共用一套实现。 |
| **Java 版本兼容** | ASM 已支持到 Java 21+；生成 class 的 major version 保持与输入一致。 |

## 6. 工作量估计

| 阶段 | 估计 | 说明 |
|---|---|---|
| A 最小可用 | 2–3 天 | 接入 + 改名/CFF + 单测 |
| B 能力补齐 | 3–5 天 | 引擎抽取、字符串加密解耦、junk、映射 |
| C 可验证性 + CI | 2–3 天 | 反向断言、确定性、运行验证、CI |
| **合计** | **约 1–2 周** | 与 AAR 通道从零实现同级（正如之前判断） |

## 7. 必须先确认的问题（决定要不要做、怎么做）

1. **目标场景**：纯 JVM 服务端/桌面/中间件？还是 Android 项目里的本地 JAR 依赖？
   - 前者 → 本方案成立
   - 后者 → 更合理是把 JAR 转 AAR，或让 AAR 通道吞并它，不该单独开 JAR 通道
2. **最需要的能力**：类名混淆 / 字符串加密 / CFF / junk，优先级？
3. **是否接受"class 层子集"定位**：不接受 DEX/资源那批能力（结构性不可行）。
4. **反射重的框架**（Spring/Jackson 等）是否在目标项目里——决定 keep 策略复杂度。

确认后再进入阶段 A。不建议在场景未明时动手——这等于盲开一条新产品线。

---

## 阶段 A 实施记录（2026-12-08，已实施）

**关键决策变更**：原方案"同一个 plugin id 加第三个 withId 分支"不可行——`MoltObfuscatePlugin` 类的方法
常量池带 AGP 类型（ApplicationExtension 等），Gradle 生成 decorated class 时会解析，纯 java 项目
连插件类都加载不了。改签名无效（Kotlin lambda 编译后的方法签名仍带 AGP 类型）。

**最终方案**：统一 plugin id `io.github.amsonix.molt`，中性入口 `MoltPlugin`（零 AGP 引用）按项目类型
用字符串 id 委托——Android → 内部 `molt-android`，`java-library`/`java` → 内部 `molt-jar`（纯 Gradle API）。
用户只需记一个 id；`molt-jar`/`molt-android` 为内部实现 id。

已交付：
- `MoltJarPlugin` + `MoltJarExtension`（`molt { }` DSL：cffEnabled / includeClasses / excludeMethods / maxInstructions / maxBlocks / skipLoops）
- `MoltObfuscateJarTask` + `JarClassObfuscator`（纯 ASM，jar→jar，原地替换；先读后写避免流冲突）
- 第二个 plugin id 注册在 build.gradle.kts
- 3 个单测（CFF 真平坦化 / 非 class 条目保留 / 原地替换）
- wiring 用 afterEvaluate 延后（withId 回调里 named().configure / withType().configureEach 都会报非法配置）

验证：单测 362/0、regression --fast 40/0、AGP 四档矩阵 45/0；真实 java-library fixture
（`/tmp/jar-fixture`）跑通 `moltObfuscateJar`、BUILD SUCCESSFUL。

**已知局限（阶段 B 待办）**：
- fixture 的简单方法被 CFF 保守跳过（平坦化 0）——CFF 既有 skip 策略，单测用复杂方法验证过能平坦化；不代表功能不可用
- bundletool 依赖仍在插件 POM，纯 java 项目需 google() 仓库才能解析 classpath（阶段 B 应把 AGP 依赖 compileOnly 化或拆 jar）
- 只做 CFF；类名改名/字符串加密属阶段 B
- 未发布（1.4.0 已发布不能动，1.5.0 未发）

### 阶段 B 实施记录（2026-12-08，bundletool 解耦已实施）

**问题**：插件 POM 把 `com.android.tools.build:bundletool:1.17.2` 列为 implementation，
纯 java 项目解析插件 classpath 时需要 google() 仓库，否则 `Could not find bundletool`。

**修法**：bundletool 改为 `compileOnly` + `testImplementation`（Android 通道运行时由 AGP 传递提供）。
一行依赖声明变更，零代码改动。

**双向验证**：
- 正向：compileOnly 版本 + fixture 仅 `mavenLocal() + gradlePluginPortal()`（无 google()）
  → `moltObfuscateJar` 触发、BUILD SUCCESSFUL
- 负向对照：implementation 版本 + 同样无 google() → `Could not find bundletool` 失败
- 回归：单测 362/0、regression --fast 40/0、AGP 四档矩阵 45/0（Android 通道未受影响）

结论：JAR 通道现在真正做到"零 Android 仓库依赖"。

**阶段 B 剩余**：类名改名/字符串加密（class 层）；未发布（1.5.0 未发）。

### 阶段 B 剩余项实施记录（2026-12-08，类名改名 + 字符串加密已实施）

- **字符串加密**：`JarStringFog` 用 JDK JavaCompiler 编译纯 Java `molt.jvm.StringFog`（d() 解密逻辑与 DexStringEncryptor 逐位一致、自包含密文）；`JarClassObfuscator` 复用 `AarStringEncryptVisitor` 对工程包内的 class 做 LDC 密文化，helper class 打进 jar。opt-in（`stringEncryptEnabled`）。
- **类名改名**：ASM `ClassRemapper` + 用户显式 `classMapping`（internal name→internal name），opt-in 默认关（反射/ServiceLoader 风险用户自负）。关键修复：所有 class 都过 remapper（未映射名字保持不变），否则其他 class 对改名类的引用不会同步改写 → NoClassDefFoundError。
- 真实 JVM 验证（2 个新测试，URLClassLoader 加载加密/改名后的 jar + 反射调用）：字符串解出原文、改名后引用同步且执行正常。
- 全量单测 365/0、regression 40/0、AGP 四档矩阵 45/0。

**molt-jar 通道现在提供 CFF + 字符串加密 + 类名改名三项 class 层混淆，零 Android/AGP 依赖。**
未发布（1.5.0 未发）；JavaCompiler 依赖宿主 JDK（JRE 环境下字符串加密不可用，会自动跳过 helper）。
