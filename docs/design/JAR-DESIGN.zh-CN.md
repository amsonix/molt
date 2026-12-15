# JAR 通道 · 设计说明

> 回答"**为什么这么设计**"。使用说明见 [../../README.zh-CN.md](../../README.zh-CN.md) 的「纯 JVM 项目」，能力对照见 [../CHANNEL-MATRIX.zh-CN.md](../CHANNEL-MATRIX.zh-CN.md)，验收标准见 [../ACCEPTANCE.zh-CN.md](../ACCEPTANCE.zh-CN.md) 的 G33。

---

## 1. 问题

### 1.1 纯 JVM 项目也在分发二进制，却享受不到构建期混淆

molt 的 APK / AAB / AAR 通道都建立在 AGP 之上：wiring 走 `androidComponents.onVariants`，混淆对象依赖 DEX 与 Android 资源。`java-library` / `java` 项目产出的普通 jar 既没有 AGP variant，也没有 DEX / resources.arsc / assets，现有通道一个都套不上。

但这类项目同样在分发可执行字节码，同样需要提高逆向成本。可复用的部分是 **class 层**——molt 的字符串加密、控制流平坦化、class 改名本来就是 ASM 实现的，与 Android 无关。

**所以问题不是"要不要支持 JAR"，而是"怎么把 class 层能力接出来，且不把 Android 依赖带进来"。**

### 1.2 class 引擎已经存在，缺的是一条接入路径

- `CffClassTransformer.transform()`：纯 ASM、class 进 class 出，含保守跳过策略。
- `StringEncryptVisitor` / `StringEncryptor`：class 层的 LDC 密文化，密钥派生和筛选规则都是静态方法。
- `ClassRemapper`：ASM 自带的 class 改名引擎。

三者都在 `internal/transform` 包里，不依赖 AGP。JAR 通道因此不是"从零实现 class 层工具"，而是复用这些引擎 + 一条新的 Gradle 接入路径。

## 2. 决策一览

| 决策 | 选择 | 理由 |
|---|---|---|
| 接入方式 | 统一 plugin id + 中性入口按项目类型委托 | 主插件类常量池带 AGP 类型，纯 java 项目加载不了 |
| 混淆范围 | CFF + 字符串加密 + 类名改名 | 这三项是纯 class 层；DEX / 资源类能力结构性不可行 |
| 类名改名 | 显式 `classMapping`，opt-in 默认关 | JVM 反射 / ServiceLoader / 序列化风险由用户判断 |
| 字符串 helper | 用 JDK `JavaCompiler` 编译纯 Java `StringFog` 进 jar | JAR 里没有 Android 的 FogAssets |
| Android 依赖 | `bundletool` 改 `compileOnly` | 纯 JVM 项目不该被要求配 `google()` 仓库 |
| 总开关 | `onlyIf` 执行期判断 | `withId` 回调早于用户 DSL，注册时读到的永远是默认值 |

## 3. 决策 1：统一 id + 中性入口委托

`io.github.amsonix.molt` 的实现类是 `MoltPlugin`——一个零 AGP 引用的入口。它按项目实际应用的插件，用**字符串 id** 委托：

| 项目类型 | 委托到（内部 id） | 实现类 |
|---|---|---|
| `com.android.application` / `com.android.library` | `io.github.amsonix.molt-android` | `MoltObfuscatePlugin` |
| `java-library` / `java` | `io.github.amsonix.molt-jar` | `MoltJarPlugin` |

早期方案是"主插件加第三个 `withId` 分支"，但 Gradle 为 `Plugin` 生成 decorated class 时会解析类常量池里的 AGP 类型（`ApplicationExtension` 等），纯 java 项目连插件类都加载不了。改方法签名无效——Kotlin lambda 编译后的方法签名仍带 AGP 类型。

**字符串 id 委托是关键**：它经 `PluginManager` 解析，入口类的常量池不静态引用任何实现插件类。用户侧只记一个 id；`molt-jar` / `molt-android` 降为内部实现 id（仍注册，向下兼容）。两个插件不会同时应用，`MoltJarPlugin` 用 `check` 防 extension 名冲突。

## 4. 决策 2：只做 class 层子集

| 能力 | JAR 支持 | 依据 |
|---|:---:|---|
| CFF 控制流平坦化 | ✅ | 复用 `CffClassTransformer` |
| 字符串加密 | ✅ | 复用 `StringEncryptVisitor` + `StringEncryptor` |
| 类名改名 | ✅ opt-in | ASM `ClassRemapper` + 显式映射 |
| 组件 / View 改名 | ❌ | 需要 Manifest + R 类 + post-R8 DEX |
| DEX 扰动 / L1 / L2 | ❌ | 基于 dexlib2，JAR 无 DEX 阶段 |
| 资源 / arsc / styleable 混淆 | ❌ | JAR 无 Android 资源 |
| assets / res/raw 加密 | ❌ | 无 `AssetManager` 运行期解密入口 |
| 基线 Profile / 完整性 / so 扫描 | ❌ | Android 产物概念 |

定位：**molt 的 class 层子集**，不是完整 molt。

## 5. 决策 3：字符串加密的 helper 与真相源

JAR 里没有 Android 的 `FogAssets`。`JarStringFog` 用 JDK `JavaCompiler` 编译一个纯 Java 的 `molt.jvm.StringFog`（提供 `d(String):String`）打进 jar。

关键是 `d()` 的方法体**不是手写第二份**，而是从 `StringEncryption.fogDecryptMethodSource()` 插值生成——Android 的 `buildFogSource` 与 JAR 的 `StringFog` 共用同一份源码。否则 `encrypt()` 的密文格式一旦改动，两处解密逻辑会漂移，运行时拿到乱码（早期手写版已删除）。

代价：helper 依赖宿主 JDK；纯 JRE 环境无法编译，字符串加密会自动跳过。

## 6. 决策 4：类名改名 opt-in，且全部类过 remapper

JVM 生态里类名常被反射、`ServiceLoader`、序列化、配置驱动使用（Spring / Jackson 等）。自动改名会静默破坏这些入口，因此：

- `renameClasses` 默认关，必须显式开；
- 映射由用户显式提供（`classMapping`，internal name → internal name），不自动生成短名；
- 改名时**所有 class 都过 `ClassRemapper`**（未映射的名字保持不变），否则其他 class 对改名类的引用不会同步改写，运行时 `NoClassDefFoundError`。

## 7. 决策 5：零 Android 依赖

插件 POM 里 `bundletool` 原为 `implementation`，导致纯 java 项目解析插件 classpath 时需要 `google()` 仓库。改为 `compileOnly` + `testImplementation`：Android 通道由宿主 AGP 传递提供。

正负对照验证过：implementation 版本无 `google()` 报 `Could not find bundletool`，compileOnly 版本通过。

## 8. 实现要点

- **接入时机**：`plugins.withId` 回调早于用户 `molt { }` DSL；wiring 用 `afterEvaluate` 延后（`named().configure` / `withType().configureEach` 在该回调里会报非法配置）。
- **总开关**：`enabled` 用 `onlyIf { ext.enabled.get() }` 在执行期判断，早期版本在注册时读导致 `enabled=false` 失效。
- **原地替换**：`moltObfuscateJar` 的输入输出同为 `jar` 归档；`JarClassObfuscator` 先全读入内存再写，避免流冲突，并关闭 up-to-date。
- **复用边界**：jar 遍历 / CRC 写入与 AAR 的"两文件边读边写"模式不同，独立实现；remapper 不套用 `AarClassRenamer` 那套绑定 Android `RenameMapping` 的逻辑。

## 9. 验证

`scripts/regression.sh` 的 3c 段共 17 条断言，入口 `sample/jvm`：

- 核心：构建通过、`moltObfuscateJar` 触发、CFF 平坦化、字符串加密、`StringFog` 打进 jar、类名改名生效且旧类名消失、jar 内无明文、真 JVM 运行解出明文、POM 零 Android 依赖；
- 进阶：`skipLoops` / `maxInstructions` / `maxBlocks` / `excludeMethods` / `enabled=false` / 恢复默认；`projectPackagePrefixes` 范围（包外类明文保留）、key 确定性（同 key 密文一致、换 seed 不变、换 key 变化）。

真 JVM 验证：`java -cp <jar> com.example.molt.jvm.Main` 输出原文明文；另有两个单测用 `URLClassLoader` 加载加密 / 改名后的 jar 并反射调用。

Android 真机验证：Android 能引用普通 jar，因此 `sample/jvm-consumer` 是一个**不应用 molt** 的 Android 宿主，通过 `files(...)` 依赖混淆 jar。`scripts/jar-device-acceptance.sh` 把它装到已连接真机，断言解密后的明文（`greeting=hello-molt-jar-channel-secret:positive`）——证明改名引用与 `StringFog` helper 经 javac / D8 / ART 后仍成立。无设备时该检查跳过而非失败。
