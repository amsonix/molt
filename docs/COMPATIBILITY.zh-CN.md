# AGP 兼容性

English: [COMPATIBILITY.md](COMPATIBILITY.md)

验收标准（每个点的自动/人工方式）：[ACCEPTANCE.zh-CN.md](ACCEPTANCE.zh-CN.md)

## 支持范围（探测结论）

| 能力 | AGP 范围 |
|------|----------|
| 全链路（APK/AAB transform + rename） | **8.0.0 – 9.3.0** |
| `aarPackage`（library 整包 / 单模块） | **8.0.2 / 8.5.1 / 8.13.2 / 9.3.1（E2E 实测通过）** |

全链路矩阵每行 6 个 probe；8.0.2–9.3.0 共 18 行 × 6 = **108/108 通过**（1.6.0 基线，本地）；AGP **8.0.0** 只在较早的 5-probe 基线上单独验证 **5/5 通过**（2026-08-07）。1.7.0 的 R6 列见下。

`aarPackage` 的验证矩阵（同一用例 `smoke_libraryAarPackageMergesEmbeddedModule`）：

| AGP | Gradle | 结果 |
|-----|--------|------|
| 8.0.2 | 8.0 | ✅ |
| 8.5.1 | 8.7 | ✅ |
| 8.13.2 | 8.13 | ✅ |
| 9.3.1 | 9.5.0 | ✅ |

复现：`RUN_SHELL_TRANSFORM_E2E=1 ./gradlew :plugin:test --tests "*smoke_libraryAarPackageMergesEmbeddedModule*" -PtestAgp=<版本> -PtestGradle=<版本> --rerun-tasks`

**历史问题（已修复）**：早期版本在**配置期**解析 `variant.runtimeConfiguration.incoming.resolutionResult`，
在 8.0 / 8.5 / 9.3 上会打断 AGP 自己的变体创建（`Cannot create variant 'android-renderscript' after ... resolved`）。
现在依赖发现全部推迟到执行期，只有"声明级"依赖读取留在配置期（不触发解析）。

## 运行探测

```bash
./tools/agp-compat.sh
```

**环境要求：** JDK **最低 17**——这是插件本身的硬约束，不是偏好：编译目标为 `jvmTarget = JVM_17` / `sourceCompatibility = 17`，产物是 Java 17 字节码（major version **61**，实测 `cafe babe 0000 003d`）。JDK 8/11 无法加载（`UnsupportedClassVersionError`；JDK 8 编译已实测失败）。Kotlin 2.0 也要求 JDK 17+ 才能运行。

**上限来自 Gradle，不是插件。** 插件在 JDK 21 与 24 上都能编译（实测通过）。实践中的"17–21"区间受本机 Gradle 版本限制：Gradle 8.0–8.4 的 TestKit 无法在 JDK 22+ 运行，Gradle 8.13 在 JDK 24 上连 `Test` task 都创建不了（`Type T not present`）。要用 JDK 22+ 需要 Gradle 9.x 宿主。AGP 9.x 对应 Gradle 9.x。若 shell 里 `MOLT_PROBE_JAVA_HOME` 指向 JDK 24，脚本会忽略并自动选 Temurin 17（可 `unset MOLT_PROBE_JAVA_HOME` 去掉 WARN）。

## Gradle 配对

| AGP | Gradle |
|-----|--------|
| 8.0.2 – 8.13.2 | 见 [matrix](../tools/agp-compat-matrix.txt) |
| 9.0.0 | 9.1 |
| 9.1.1 | 9.3.1 |
| 9.2.0 | 9.4.1 |
| 9.3.0 | 9.5 |

## CI

18 行 AGP 并行；**8.13.2** 拦 PR。功能维度 probe 设计见 [FEATURE-PROBE.md](FEATURE-PROBE.zh-CN.md)。

## 升级 AGP（checklist）

| 步骤 | 命令 / 操作 |
|------|-------------|
| 1. 矩阵 smoke | `./tools/agp-compat.sh` 或 CI |
| 2. Feature gate | `FEATURE_PROBE_TIER=gate ./tools/feature-probe.sh` |
| 3. Pin 漂移 | 升级 PR 中临时 `failOnAgpToolchainMismatch = true` |
| 4. Nightly（可选） | `./tools/molt-verify.sh` |
| 5. 宿主验证 | `:app:moltPrintVariantPlan` + 检查 `molt-mapping.txt` |

## R8 full mode

AGP 8+ 默认开启 R8 full mode，Molt 支持该模式。**不要设置 `android.enableR8.fullMode=false`**：
Molt 在 R8 之后运行，该开关只改变输入产物，而 full mode 才是当前 AGP 的默认与实测路径。

## Configuration Cache

Molt 任务与 Provider 接线兼容 Gradle **Configuration Cache**。宿主工程可在 `gradle.properties` 开启：

```properties
org.gradle.configuration-cache=true
```

AGP 矩阵探针尚未单独 gate CC；Gradle 8.5+ 宿主建议在本地验证。

> 1.7.0 P0-4 为 AGP 9.1+ 增加 R6 probe（`moltObfuscateAgpCompatR6Test`）：AAR 的 `-applymapping` ×
> AGP 9.1 默认 `repackageclasses`，以及 `optimizedResourceShrinking` × APK 资源名/资源表改写。
> 它在 CI 中是必需 job（`r6-probe`），并在 `tools/agp-compat.sh` 的 AGP 9.1+ 行输出 R6 列。
