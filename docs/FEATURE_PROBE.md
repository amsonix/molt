# Feature probe 设计

English companion: this doc defines the **feature matrix**, orthogonal to [AGP compatibility probe](COMPATIBILITY.md).

## 两个矩阵的分工

| | AGP compat (`agp-compat.sh`) | Feature probe (`feature-probe.sh`) |
|--|------------------------------|-------------------------------------|
| **变量** | AGP / Gradle 版本（18 档） | `molt {}` 功能 / 配置 preset |
| **固定** | 最小 fixture 配置 | 固定 AGP（默认 **8.13.2 / Gradle 8.13**） |
| **回答** | 这个 AGP 能不能跑通？ | 这个功能在代表 AGP 上能不能跑通？ |
| **成本** | 高（90 runs） | 中（~15–20 runs × 1 AGP） |

两者 **不重复**：AGP 矩阵用 `default` preset；Feature 矩阵用 **固定 AGP** 扫 **未在 AGP 矩阵里打开的配置**。

## 探针类型（probe）

与 AGP 矩阵相同的 5 类，但每行只跑 **一种或一组**：

| probe | Gradle 任务 | 适用功能 |
|-------|-------------|----------|
| `smoke` | prepare / resources / junk-keep / crashlytics assert | 编译期：overlay、junk、keep、接线 |
| `apk` | `assembleGoogleRelease` | APK transform（rename 关） |
| `aab` | `bundleGoogleRelease` | AAB transform（rename 关） |
| `apk-rename` | `assembleGoogleRelease` | APK + component/view rename + merge mapping |
| `aab-rename` | `bundleGoogleRelease` | AAB + rename + merge mapping |
| `all` | 以上 5 探针 | 仅 `F00-baseline` 对照 |
| `sample` | `moltObfuscateSampleAssemble` | 真实 sample 工程（无 TestKit） |
| `integration` | `moltObfuscateIntegrationPrepare` | 宿主工程 assemble/bundle（需 `MOLT_INTEGRATION_ROOT`） |

一行可声明 **单个 probe**、**`all`**（5 探针，仅 `F00-baseline`），或 **`sample`/`integration`**（weekly，缺目录 SKIP）。

## Preset 设计

Preset = 在 `AgpTestFixture.writeFixture` 之上的 **声明式覆盖**（`FeatureProbeProfiles.apply(preset, root)`）。

| preset | 相对 default 打开/变更 | 验证点 |
|--------|------------------------|--------|
| `default` | 与当前 agp-compat fixture 相同 | 对照基线 |
| `overlay-rename` | `injectXmlJunk=true`, library `keep.xml`（`renameXmlFiles` 已废弃） | overlay + autoDiscover |
| `overlay-images` | `imageAntiDetect=true`, `imageJpegMicroCompress=true`, 测试 png/jpeg res | 图片 metadata / 微压缩 |
| `overlay-noise` | `imagePerceptualNoise=true` |  perceptual noise 路径 |
| `junk-activity` | `profile=heavy`, `activityCountPerPackage=1`, `mergeJunkManifest=true` | Activity junk + Manifest 合并 |
| `arsc-dir` | `obfuscationMode=dir`, apk transform on | arsc dir 模式 |
| `arsc-file` | `obfuscationMode=file`, apk transform on | arsc file 模式 |
| `keep-verify` | `verifyApkKeep=true`, `verifyBundleKeep=true`, app+library `keep.xml` | keep 验包 |
| `baseline-sync` | `syncBaselineProfile=true`, 提供 `baseline-prof.txt`, rename on | baseline profile 重编 |
| `variant-config` | `variantConfig { googleRelease { junk heavy; verify on } }` | variant 级覆盖 |
| `shrink-keep` | `mergeShrinkKeepXml=true`, fixture 注册 mock `generateShrinkKeepXml*` | shrink keep 合并 |
| `rename-full` | rename 全开（同 apk-rename/aab-rename 探针） | DEX + layout + mapping |
| `string-fog-assets` | `stringEncrypt=true` + `assetsProtect=true`（F16/F17） | DEX 明文残留 0、Fog 类存在、assets JSON 假字段 |
| `assets-encrypt` | `assetsEncrypt{ filePatterns }` + marker 明文（F20 APK/AAB） | 命中文件密文、AssetManager 调用点改写、运行时解密 |
| `dex-perturb` | deprecated `dexPerturb{ enabled; intensity }`（F21） | 1.7.0 起 no-op：构建告警、产物可构建；不再注入 nop |
| `full-feature` | P1-1: all major opt-ins in one build: CFF, DEX flatten, per-site, attr, res/raw encryption, assetsProtect/assetsEncrypt, images, Junk Activity + Manifest, keep verify, Baseline sync, Crashlytics hook (F22/F23) | combined wiring/order interactions; build-level structure assertions |

## 功能矩阵（`tools/feature-probe-matrix.txt`）

固定 **AGP 8.13.2 / Gradle 8.13**，除非行内另指定。

`F22-full-feature-apk` / `F23-full-feature-aab` are nightly rows with `required=1`; their assertions cover CFF, DEX flatten, per-site, attr, res/raw, Junk Manifest, images, keep verification, Baseline sync, Crashlytics wiring, and encrypted-artifact structure. The nightly job fails if either row fails. A tag-only `full-feature-probe` job runs the same two rows before `release-gate`.

### Tier 说明

| tier | CI | 说明 |
|------|-----|------|
| `gate` | PR 必过 | 核心功能，约 5 行 |
| `nightly` | nightly job | 全部 nightly preset；F22/F23 为 required |
| `cross-agp` | release/weekly | 在 **9.3.0 / 9.5.0** 上复跑 gate 子集 |
| `weekly` | weekly job | sample / 宿主 integration smoke（缺目录时 SKIP） |

### 与现有测试的关系

| 已有 | Feature probe 关系 |
|------|-------------------|
| `AgpCompatibilityTest` | AGP 维度；feature 不替代 |
| ~~`MoltObfuscatePluginFunctionalTest`~~ | **已删除**；overlap 用例迁入 preset + 矩阵行（F00/F01/F05/F06/F09） |
| `:plugin:test` 单元测试 | 纯逻辑；feature probe 不替代 |
| `dexComponentRenameIntegrationTest` | 真实 APK；保留 nightly，不进 TestKit 矩阵 |
| `moltObfuscateSampleAssemble` | 矩阵行 **F99-sample**（weekly；无 sample 目录时 SKIP） |
| `moltObfuscateIntegrationPrepare` | 矩阵行 **F98-integration**（weekly；无 `MOLT_INTEGRATION_ROOT` 时 SKIP） |

## 每行断言（除 task SUCCESS 外）

| feature_id | 额外断言 |
|------------|----------|
| F01-overlay-rename | generated res 中 `google.xml` 被 rename；`base.xml` 因 keep 保留 |
| F02-overlay-images | overlay 日志 / 图片 hash 变化 |
| F04-junk-activity | merged manifest 含 junk Activity；DEX 含 junk 类；生成的 junk `AndroidManifest.xml` 非空且含 `<activity>` |
| F05/F06 default 基线 | task SUCCESS + 产物存在（APK/AAB transform 对照基线） |
| F07/F08 arsc-* | `resources-mapping.txt` 非空；mode 特定 entry |
| F09-rename-apk | 合成 mapping 存在；组件改名落地 APK |
| F11-keep-verify | APK 验包 task 无 fail；构建日志出现 `APK keep verify passed`（资源名混淆会改 `res/` 路径，不能按 `res/layout/` 判断） |
| F13-baseline-sync | 预转换 APK 与最终 APK 均有 `assets/dexopt/baseline.prof` / `.profm`，且 sync 后 `.profm` 字节发生变化（HRF 源为 `app/src/main/baseline-prof.txt`） |
| F14-variant-config | googleRelease 使用 heavy junk 规模 |
| F15-shrink-keep | Google / Samsung 两个 `generateShrinkKeepXml*Release` 任务存在，并输出到 `build/generated/shrink-resources/<variant>/res/raw/keep.xml` |
| F16/F17 string-fog-assets | DEX 明文残留 0；Fog 解密类存在；assets JSON 假字段 + 假文件 |
| F20 assets-encrypt | 命中 assets 密文；`AssetManager.open` 调用点改写；运行时可解密 |
| F21 dex-perturb | 方法体含注入 nop；seed 确定性 |
| F22/F23 full-feature | CFF 平坦化方法数 > 0；DEX flatten 尝试与成功 > 0；per-site > 0；`res/raw` 单参/两参调用点均被改写；APK/AAB 中 raw 资源以 `MOLTRAW` 加密且无明文标记；attr 改名进入 resources-mapping；image anti-detect processed > 0 且 failed=0；Junk Manifest 非空且含 `<activity>`；APK/AAB keep verification 通过；APK `.profm` 变化、AAB `BUNDLE-METADATA` `.prof/.profm` 存在；Crashlytics 合成 mapping 上传任务断言通过 |

## 运行方式

```bash
# 全矩阵（默认 AGP 8.13.2）
./tools/feature-probe.sh

# 单行
MOLT_FEATURE_PROBE=F01-overlay-rename ./tools/feature-probe.sh

# gate / nightly / cross-agp tier
FEATURE_PROBE_TIER=gate ./tools/feature-probe.sh
FEATURE_PROBE_TIER=nightly ./tools/feature-probe.sh
FEATURE_PROBE_TIER=cross-agp ./tools/feature-probe.sh

# 指定 AGP 跑 gate 子集（覆盖矩阵 AGP 列；须同时设 AGP + Gradle）
MOLT_FEATURE_AGP=8.0.2 MOLT_FEATURE_GRADLE=8.0 FEATURE_PROBE_TIER=gate ./tools/feature-probe.sh

# 单行 @ AGP 8.0
MOLT_FEATURE_PROBE=F01-overlay-rename MOLT_FEATURE_AGP=8.0.2 MOLT_FEATURE_GRADLE=8.0 ./tools/feature-probe.sh
```

Gradle 任务：

```bash
./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F01-overlay-rename --no-daemon
./gradlew :plugin:moltObfuscateFeatureProbeMatrix   # 跑 tools/feature-probe.sh
```

环境变量：

| 变量 | 含义 |
|------|------|
| `MOLT_FEATURE_PROBE` | 矩阵行 `feature_id` |
| `MOLT_FEATURE_PRESET` | 直接指定 preset（调试） |
| `MOLT_FEATURE_AGP` / `MOLT_FEATURE_GRADLE` | 覆盖矩阵 AGP/Gradle（须同时设置；如 `8.0.2` / `8.0`） |
| `MOLT_TEST_AGP` / `MOLT_TEST_GRADLE` | 同上（别名，与 agp-compat 一致） |
| `FEATURE_PROBE_TIER` | `gate` / `nightly` / `cross-agp` / `weekly` / `all` |

## CI 分层建议

```mermaid
flowchart TB
  PR[PR] --> unit[:plugin:test]
  PR --> agp_gate[agp-compat 8.13.2 required]
  PR --> feat_gate[feature-probe tier=gate ~5 rows]
  nightly[nightly] --> agp_full[agp-compat 18 rows]
  nightly --> feat_full[feature-probe tier=nightly]
  weekly[weekly] --> cross[feature cross-agp 9.3.0 gate subset]
```

| Job | 预估耗时 | Runs |
|-----|----------|------|
| feature gate | ~15–25 min | 5 presets × 1 probe each |
| feature nightly | ~45–60 min | ~15 rows × 1 probe |
| cross-agp | ~10 min | 3 rows × 9.3.0 |

## 实现阶段

### Phase 1（文档 + 矩阵）✅

- [x] `docs/FEATURE_PROBE.md`
- [x] `tools/feature-probe-matrix.txt`

### Phase 2（TestKit preset 层）✅

- [x] `FeatureProbeProfiles.kt` — preset → `app/build.gradle` / res / manifest 补丁
- [x] `FeatureProbeTest.kt` — 读 `MOLT_FEATURE_PROBE`，选 preset + probe，跑断言
- [x] `moltObfuscateFeatureProbeTest` in `plugin/build.gradle.kts`

### Phase 3（Runner + CI）✅

- [x] `tools/feature-probe.sh` — 报告 `build/reports/feature-probe/report.md`
- [x] `.github/workflows/feature-probe.yml` — gate + nightly + cross-agp

### Phase 4（迁移 + weekly 增强）✅

- [x] 删除 `MoltObfuscatePluginFunctionalTest`；overlap 断言迁入 `FeatureProbeAssertions`（F00/F01 等）
- [x] `moltObfuscateTransform*E2eTest` 改为 feature probe 别名（F05/F06/F09）
- [x] **F99-sample** / **F98-integration** 矩阵行 + `sample`/`integration` probe 类型
- [x] weekly CI job；`moltObfuscateNightlyVerify` 改用 `moltObfuscateFeatureProbeNightly`

## 不在 feature 矩阵内的内容

- 所有 AGP 版本组合 → **agp-compat**
- Parser/算法纯单测 → **:plugin:test**
- 真实大 APK DEX 改写 → **dex integration / nightly**
- 每个 `failOn*` 组合爆炸 → 单测 + 1 行 representational e2e 即可
- 1.6.0 的密钥模型 / 自检门禁 / DEX 结构校验 / retrace 任务 / 运行时按名查找 / ConstantValue：
  由单测 + `runtime-acceptance.sh --app`（`const=ok` / `lookup=ok` / `fogbench=`）承担，不新增 F 行；
  验收条目见 ACCEPTANCE §1.3.1（G34–G42 / R13–R15）
