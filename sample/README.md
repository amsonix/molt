# Molt 最小接入示例

演示 **app + library**、**productFlavor**、**keep.xml 自动发现** 与 **Junk Code**。

## 构建

在 Molt 仓库根目录（需 `local.properties` / Android SDK）：

```bash
./gradlew -p sample :app:assembleGoogleRelease
```

或在插件模块内：

```bash
./gradlew :plugin:moltObfuscateSampleAssemble
```

## 示例配置说明

| 项 | 值 | 说明 |
|----|----|------|
| 插件来源 | `mavenLocal()` | 当前默认；先在仓库根目录执行 `./gradlew :plugin:publishToMavenLocal`。本地开发 Molt 时推荐改为 composite：`pluginManagement { includeBuild("..") }` 并去掉 `mavenLocal()` |
| Plugin ID | `io.github.amsonix.molt` | — |
| keep | `library/.../res/raw/keep.xml` | 演示跨模块自动发现 |
| 生效 BuildType | `release` | sample 仅对 release 开启 |
| Junk Code | `light` + 1 Activity | 演示 Manifest 合并 |
| 资源 / 改包 | 默认关闭 | 缩短首次构建；生产环境见根目录 README 默认配置 |

完整接入与 DSL 说明见 [../README.md](../README.md)。

## 覆盖夹具（1.6–1.7）

- `stringEncrypt.key` 显式固定为示例值：G9/G22 的“同一输入两次构建字节一致”依赖它；
  未设置时的随机 key 告警属于人工检查项（正常 sample 构建不会触发）。
- per-site key：`stringEncrypt.perSitePatterns = ['per-site-probe']` + `PerSiteFixture`
  （keep 住的三处相同明文）；MainActivity 打 `perseite=ok`，由
  `scripts/runtime-acceptance.sh --app` 断言（R16）。
- 真机探针：`const=`、`lookup=`、`fogbench=`、`flatsem=`/`flatprobe=`、`raw=`。
- 构建期：`DEX 结构校验通过`、`perSite=N`、`运行时按名查找的资源 …`、
  `string-gate-report*.txt`；`dexPerturb` 开启时会打印 legacy 告警。
- AAR 通道：`LibraryEncryptProbe`（per-site / ConstantValue / LDC）由 `moltAarPackageRelease`
  产物反射读回，`scripts/regression.sh` 断言。
- JAR 通道：`SecretFixture.greeting/greetingAgain` 走 per-site；`-PjvmKey` 验证 key 决定性。
- 开关：`-PnoSampleKey` 验证未设置 key 告警；`-PmoltLeakGate=warn|off` 验证门禁档位；
  `-Pmolt.stacktrace` + `sample/retrace-probe.txt` 验证 retrace。
- DEX flatten：`-PflattenDsl` 走 `dexControlFlow.flatten` DSL；`-Pmolt.dexControlFlow.flatten=true`
  走内部/CI 覆盖路径。两者都需 `dexControlFlow.enabled`。
- 语义压力夹具：`fixtures/dex-flatten-stress/` 下的公开 `StressProbe`（tag `molt-stress`，24 个 `name=value` 结果）覆盖 int/float/wide、
  引用/字段/数组、invoke、switch、throw、多 catch、try/finally、循环、fill-array-data 和寄存器压力。
  `scripts/flatten-stress.sh <off.apk> <on.apk>` 分别安装运行同一 sample 的未平坦化/平坦化构建
  并按结果标签做差分；需要设备（可用 `ANDROID_SERIAL` 指定）。
- 门禁真实场景：`-PleakProbe`（同值明文残留）与 `-PleakGateEmpty`（空清单）配合
  `-PmoltLeakGate=warn|off` 验证 fail/warn/off 三态；见 `scripts/regression.sh`。
- AAR retrace：`./gradlew -p sample :library:retraceReleaseAarStackTrace -Pmolt.aarStacktrace=sample/library-retrace-probe.txt`
  （输入里的 `LibraryView.a` 还原为 `readStyleable`）。
- AAR/JAR class-file 自检报告：`build/molt-aar/<variant>/string-gate-report-aar.txt`、
  `<jar 目录>/string-gate-report-jar.txt`（`leakGate=fail|warn|off`，默认 warn）。
