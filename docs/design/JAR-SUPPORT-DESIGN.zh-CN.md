# molt JAR 通道设计说明（已交付）

> 状态：**已实现、已验收，未发布**（随 1.5.0 发布）。本文描述已交付的架构、能力与边界，不是排期草案。
> 用法见 [README 的「纯 JVM 项目」章节](../../README.zh-CN.md)，验收标准见 [ACCEPTANCE G33](../ACCEPTANCE.zh-CN.md)。

## 1. 定位

JAR 通道是 molt 的**纯 JVM 产品线**：为 `java-library` / `java` 项目的 `jar` 产物做 class 层混淆。

- **零 Android / AGP 依赖**：构建只需 `mavenLocal()` / `mavenCentral()` / `gradlePluginPortal()`，不需要 `google()` 仓库。
- **molt 的 class 层子集**，不是完整 molt：依赖 DEX / Android 资源的能力（组件/View 改名、资源与 arsc 混淆、assets 加密、基线 Profile、so 扫描、完整性校验）在 JAR 上结构性不可用。
- **一个 id 自动分流**：用户只写 `io.github.amsonix.molt`，入口按项目类型委托到内部实现。

## 2. 架构

### 2.1 统一入口与委托

`io.github.amsonix.molt` 的实现类是 `MoltPlugin`——一个**零 AGP 引用**的中性入口。它按项目实际应用的插件，用**字符串 id** 委托：

| 项目类型 | 委托到（内部 id） | 实现类 |
|---|---|---|
| `com.android.application` / `com.android.library` | `io.github.amsonix.molt-android` | `MoltObfuscatePlugin` |
| `java-library` / `java` | `io.github.amsonix.molt-jar` | `MoltJarPlugin` |

`molt-android` / `molt-jar` 是内部实现 id，用户不需直接使用（仍注册，向下兼容）。

**为什么这样设计**：早期方案是"主插件加第三个 `withId` 分支"，但 `MoltObfuscatePlugin` 的类常量池引用 AGP 类型（`ApplicationExtension` 等），Gradle 为 `Plugin` 生成 decorated class 时会解析这些类型，纯 java 项目连插件类都加载不了。改方法签名无效（Kotlin lambda 编译后的方法签名仍带 AGP 类型）。中性入口 + 字符串 id 委托，使入口类的常量池不静态引用任何实现插件类。

两个插件不会同时应用到同一项目；`MoltJarPlugin` 用 `check` 防止 extension 名冲突。

### 2.2 接入时机

`MoltJarPlugin` 在 `plugins.withId("java-library"/"java")` 回调里注册 `moltObfuscateJar`，用 `afterEvaluate` 把 `jar` 归档接到该 task（`finalizedBy`）。

- `withId` 回调发生在用户 `molt { }` DSL 之前，因此**不在注册时读配置**；总开关 `enabled` 用 `onlyIf { ext.enabled.get() }` 在执行期判断（早期版本在注册时读，导致 `enabled=false` 失效，已修）。
- task 输入输出同为 `jar` 归档（原地替换），关闭 up-to-date 检查；`JarClassObfuscator` 先全读入内存再写，避免流冲突。

### 2.3 代码复用

JAR 通道复用现有 class 层引擎，不重复实现：

| 能力 | 复用的现有代码 |
|---|---|
| CFF 控制流平坦化 | `CffClassTransformer.transform()` |
| 字符串加密 visitor | `StringEncryptVisitor`（`internal/transform`） |
| 密钥派生 / 字符串与类筛选 | `StringEncryptor.deriveKey/shouldEncrypt/shouldEncryptClass` |
| 解密方法体 | `StringEncryption.fogDecryptMethodSource()`——Android 与 JAR 共用唯一真相源，避免与加密格式漂移 |
| 配置类型 | `StringEncryptionConfig` |
| 类名改名 | ASM `ClassRemapper`（外部库） |

未复用的两处是有意为之：jar 遍历 / CRC 写入（JAR 通道必须支持原地替换，与 AAR 的"两文件边读边写"模式不同）；简化 remapper（`AarClassRenamer` 的 remapper 绑定 Android `RenameMapping`，JAR 没有那套体系）。

## 3. 能力矩阵

| 能力 | 支持 | 配置 | 说明 |
|---|:---:|---|---|
| CFF 控制流平坦化 | ✅ | `cffEnabled`、`includeClasses`、`excludeMethods`、`maxInstructions`、`maxBlocks`、`skipLoops` | 复用 `CffClassTransformer`，含保守跳过策略 |
| 字符串加密 | ✅ | `stringEncryptEnabled`、`seed`、`projectPackagePrefixes` | LDC→cipher + 纯 Java `molt.jvm.StringFog.d()` helper 打进 jar |
| 类名改名 | ✅ opt-in | `renameClasses`、`classMapping` | 显式 internal-name 映射；所有 class 过 remapper 以同步引用 |
| 总开关 | ✅ | `enabled` | 执行期判断，`false` 时 task SKIPPED |

`molt { }` DSL 在 Android 与纯 JVM 项目里同名；两边的可用字段不同（JAR 通道只有上表这些）。

## 4. 实现要点与已修问题

- **插件加载**：中性入口解决 AGP 类型耦合（§2.1）。
- **配置时序**：`enabled` 改 `onlyIf` 执行期判断（§2.2）。
- **Gradle 配置上下文**：`withId` 回调里 `named().configure` / `withType().configureEach` 会报"cannot be executed in the current context"；wiring 用 `afterEvaluate` 延后。
- **原地替换**：`JarClassObfuscator` 先读全部条目再写，支持 `input == output`。
- **引用同步**：类名改名必须让**所有** class 过 `ClassRemapper`（未映射名字保持不变），否则其他 class 对改名类的引用不会改写，运行时 `NoClassDefFoundError`。
- **零 Android 依赖**：插件 POM 中 `bundletool` 由 `implementation` 改为 `compileOnly` + `testImplementation`；Android 通道由宿主 AGP 传递提供。正负对照：implementation 版本无 `google()` 报 `Could not find bundletool`，compileOnly 版本通过。
- **解密真相源**：`JarStringFog` 的 helper 源码用 `StringEncryption.fogDecryptMethodSource()` 插值生成，不手写 `d()`（早期手写版已删除，避免漂移）。

## 5. 安全边界（用户须知）

- **类名改名是显式映射**，不自动生成短名；反射、`ServiceLoader`、序列化、配置驱动的类名需自行排除在 `classMapping` 之外。
- **字符串加密只处理工程包**（`projectPackagePrefixes`）；helper 的 `d()` 与加密格式共用唯一真相源。
- **字符串加密依赖宿主 JDK**：helper 由 JDK `JavaCompiler` 编译；JRE 环境下不可用，会自动跳过。

## 6. 验收

验收标准 [G33](../ACCEPTANCE.zh-CN.md)，入口 `sample/jvm`（纯 `java-library` 模块，开三项能力 + 真 JVM 运行入口）。

`scripts/regression.sh` 的 3c 段共 **15 条断言**：

- 核心：构建通过、`moltObfuscateJar` 触发、CFF 平坦化 > 0、字符串加密 > 0、`StringFog` 打进 jar、类名改名生效且旧类名消失、jar 内无明文、真 JVM 运行混淆 jar 解出明文、POM 零 Android 依赖。
- 进阶 CFF 参数：`skipLoops`（循环方法被跳）、`maxInstructions` / `maxBlocks`（超限跳过）、`excludeMethods`（指定方法被排除）、`enabled=false`（task SKIPPED）、恢复默认配置。

真 JVM 验证方式：`java -cp <jar> com.example.molt.jvm.Main` 输出原文明文；另有两个单测用 `URLClassLoader` 加载加密 / 改名后的 jar 并反射调用。

## 7. 发布状态

- 代码、单测、文档、验收均完成；main 分支 HEAD 见 git log。
- **未发布**：1.5.0 尚未发版；tag `1.4.0` 不动。
- Java 侧 CFF fixture 的简单方法被保守 skip 策略跳过（复杂方法单测已验证可平坦化）——这是既有安全策略，非功能失效。
