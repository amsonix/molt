# AGP 兼容性

English: [COMPATIBILITY.md](COMPATIBILITY.md)

## 支持范围（探测结论）

| 能力 | AGP 范围 |
|------|----------|
| 全链路（APK/AAB transform + rename） | **8.0.0 – 9.3.0** |
| `aarPackage`（library 整包 / 单模块） | **仅 8.13.x 验证通过**，见下方「已知限制」 |

## 已知限制：`aarPackage` 的 AGP 范围

2026-11-27 用同一份 E2E 用例（`smoke_libraryAarPackageMergesEmbeddedModule`）逐档验证：

| AGP | Gradle | 结果 | 失败原因 |
|-----|--------|------|----------|
| 8.0.2 | 8.0 | ❌ | `Cannot create variant 'android-renderscript' after ... ':library:debugApiElements' has been resolved` |
| 8.5.1 | 8.7 | ❌ | 同上 |
| 8.13.2 | 8.13 | ✅ | — |
| 9.3.1 | 9.5.0 | ❌ | `Cannot mutate the hierarchy of configuration ':library:releaseRuntimeClasspath' after ... resolved` |

根因：插件在**配置期**解析 `variant.runtimeConfiguration.incoming.resolutionResult`（用于找工程依赖），
在 8.0/8.5/9.3 上会打断 AGP 自己的变体创建；8.13 上恰好还能容忍（并会打印
`Configuration 'releaseRuntimeClasspath' was resolved during configuration time` 的性能告警）。

修复方向：把依赖发现推迟到执行期（6 处 `resolutionResult` 调用），或用不触发解析的 DSL 依赖遍历。
在修好之前，`aarPackage` 请只在 AGP 8.13.x 上使用。

2026-08-06 本地矩阵：**18 档 × 5 探针 = 90/90 PASS**；另 2026-08-07 单独验证 **AGP 8.0.0（5/5 PASS）**。

## 运行探测

```bash
./tools/agp-compat.sh
```

**环境要求：** JDK 17–21；AGP 9.x 对应 Gradle 9.x。若 shell 里 `MOLT_PROBE_JAVA_HOME` 指向 JDK 24，脚本会忽略并自动选 Temurin 17（可 `unset MOLT_PROBE_JAVA_HOME` 去掉 WARN）。

## Gradle 配对

| AGP | Gradle |
|-----|--------|
| 8.0.2 – 8.13.2 | 见 [matrix](../tools/agp-compat-matrix.txt) |
| 9.0.0 | 9.1 |
| 9.1.1 | 9.3.1 |
| 9.2.0 | 9.4.1 |
| 9.3.0 | 9.5 |

## CI

18 行 AGP 并行；**8.13.2** 拦 PR。功能维度 probe 设计见 [FEATURE_PROBE.md](FEATURE_PROBE.md)。

## 升级 AGP（checklist）

| 步骤 | 命令 / 操作 |
|------|-------------|
| 1. 矩阵 smoke | `./tools/agp-compat.sh` 或 CI |
| 2. Feature gate | `FEATURE_PROBE_TIER=gate ./tools/feature-probe.sh` |
| 3. Pin 漂移 | 升级 PR 中临时 `failOnAgpToolchainMismatch = true` |
| 4. Nightly（可选） | `./tools/molt-verify.sh` |
| 5. 宿主验证 | `:app:moltPrintVariantPlan` + 检查 `shell-obfuscate-mapping.txt` |

## Configuration Cache

Molt 任务与 Provider 接线兼容 Gradle **Configuration Cache**。宿主工程可在 `gradle.properties` 开启：

```properties
org.gradle.configuration-cache=true
```

AGP 矩阵探针尚未单独 gate CC；Gradle 8.5+ 宿主建议在本地验证。
