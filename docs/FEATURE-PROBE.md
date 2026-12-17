# Feature probe design

Chinese: [FEATURE-PROBE.zh-CN.md](FEATURE-PROBE.zh-CN.md)

This document defines the **feature matrix**, orthogonal to the [AGP compatibility probe](COMPATIBILITY.md).

## Division of the two matrices

| | AGP compat (`agp-compat.sh`) | Feature probe (`feature-probe.sh`) |
|--|------------------------------|------------------------------------|
| **Variable** | AGP / Gradle version (18 rows) | `molt {}` feature / configuration preset |
| **Fixed** | minimal fixture configuration | fixed AGP (default **8.13.2 / Gradle 8.13**) |
| **Question** | does this AGP work? | does this feature work on the representative AGP? |
| **Cost** | high (90 runs) | medium (~15–20 runs × 1 AGP) |

The two do **not** overlap: the AGP matrix uses the `default` preset; the feature matrix scans
configurations that are not enabled in the AGP matrix while keeping a fixed AGP.

## Probe types

The same core categories as the AGP matrix, but each row runs only one or a group of them:

| probe | Gradle task | Feature area |
|-------|-------------|--------------|
| `smoke` | prepare / resources / junk-keep / crashlytics assert | build-time: overlay, junk, keep, wiring |
| `apk` | `assembleGoogleRelease` | APK transform (rename off) |
| `aab` | `bundleGoogleRelease` | AAB transform (rename off) |
| `apk-rename` | `assembleGoogleRelease` | APK + component/view rename + merged mapping |
| `aab-rename` | `bundleGoogleRelease` | AAB + rename + merged mapping |
| `all` | the five probes above | only `F00-baseline` |
| `sample` | `moltObfuscateSampleAssemble` | the real sample project (not TestKit) |
| `integration` | `moltObfuscateIntegrationPrepare` | host-project assemble/bundle (requires `MOLT_INTEGRATION_ROOT`) |

A row may declare a single probe, `all` (the five probes, only `F00-baseline`), or
`sample`/`integration` (weekly; missing directories are skipped).

## Presets

A preset is a **declarative override** on top of `AgpTestFixture.writeFixture`
(`FeatureProbeProfiles.apply(preset, root)`).

| preset | Enabled/changed relative to default | Verification point |
|--------|------------------------------------|--------------------|
| `default` | same as the current agp-compat fixture | control baseline |
| `overlay-rename` | `injectXmlJunk=true`; library `keep.xml` (`renameXmlFiles` is deprecated) | overlay + autoDiscover |
| `overlay-images` | `imageAntiDetect=true`, `imageJpegMicroCompress=true`, test png/jpeg resources | image metadata / micro-compression |
| `overlay-noise` | `imagePerceptualNoise=true` | perceptual-noise path |
| `junk-activity` | `profile=heavy`, `activityCountPerPackage=1`, `mergeJunkManifest=true` | junk Activity + Manifest merge |
| `arsc-dir` | `obfuscationMode=dir`, APK transform on | arsc dir mode |
| `arsc-file` | `obfuscationMode=file`, APK transform on | arsc file mode |
| `keep-verify` | `verifyApkKeep=true`, `verifyBundleKeep=true`, app+library `keep.xml` | keep verification |
| `baseline-sync` | `syncBaselineProfile=true`, provide `baseline-prof.txt`, rename on | baseline profile rebuild |
| `variant-config` | `variantConfig { googleRelease { junk heavy; verify on } }` | variant-level override |
| `shrink-keep` | `mergeShrinkKeepXml=true`; fixture registers a mock `generateShrinkKeepXml*` | shrink keep merge |
| `rename-full` | all rename features (same as the apk-rename/aab-rename probes) | DEX + layout + mapping |
| `string-fog-assets` | `stringEncrypt=true` + `assetsProtect=true` (F16/F17) | no plaintext residual in DEX, Fog class exists, assets JSON junk fields |
| `assets-encrypt` | `assetsEncrypt { filePatterns }` + marker plaintext (F20 APK/AAB) | matched files become ciphertext, AssetManager call sites rewritten, runtime decryption |
| `dex-perturb` | deprecated `dexPerturb { enabled; intensity }` (F21) | from 1.7.0 a no-op: build warning and buildable artifact; no nop injection |
| `full-feature` | P1-1: all major opt-ins in one build: CFF, DEX flatten, per-site, attr, res/raw encryption, assetsProtect/assetsEncrypt, images, Junk Activity + Manifest, keep verification, Baseline sync, Crashlytics hook (F22/F23) | combined wiring/order interactions; build-level structure assertions |

## Feature matrix (`tools/feature-probe-matrix.txt`)

AGP **8.13.2 / Gradle 8.13** unless the row overrides it.

`F22-full-feature-apk` / `F23-full-feature-aab` are nightly rows with `required=1`; their
assertions cover CFF, DEX flatten, per-site, attr, res/raw, Junk Manifest, images, keep verification,
Baseline sync, Crashlytics wiring, and encrypted-artifact structure. The nightly job fails if either
row fails. A tag-only `full-feature-probe` job runs the same two rows before `release-gate`.

### Tier descriptions

| tier | CI | Description |
|------|----|-------------|
| `gate` | required on PR | core feature rows from the matrix |
| `nightly` | nightly job | all nightly presets; F22/F23 are required |
| `cross-agp` | release/weekly | rerun the gate subset on **9.3.0 / 9.5.0** |
| `weekly` | weekly job | sample / host integration smoke (skipped when directories are absent) |

### Relation to existing tests

| Existing test | Relation to the feature probe |
|---------------|-------------------------------|
| `AgpCompatibilityTest` | AGP dimension; the feature matrix does not replace it |
| ~~`MoltObfuscatePluginFunctionalTest`~~ | deleted; overlapping cases moved into presets + matrix rows (F00/F01/F05/F06/F09) |
| `:plugin:test` unit tests | pure logic; the feature probe does not replace them |
| `dexComponentRenameIntegrationTest` | real APK; kept in nightly, not in the TestKit matrix |
| `moltObfuscateSampleAssemble` | matrix row **F99-sample** (weekly; skipped without a sample directory) |
| `moltObfuscateIntegrationPrepare` | matrix row **F98-integration** (weekly; skipped without `MOLT_INTEGRATION_ROOT`) |

## Per-row assertions (in addition to task SUCCESS)

| feature_id | Additional assertion |
|------------|----------------------|
| F01-overlay-rename | generated `google.xml` is renamed; `base.xml` stays because it is kept |
| F02-overlay-images | overlay log / image hash changes |
| F04-junk-activity | merged manifest contains junk Activities; DEX contains junk classes; generated junk `AndroidManifest.xml` is non-empty and contains `<activity>` |
| F05/F06 default baseline | task SUCCESS + artifact exists (APK/AAB transform control baseline) |
| F07/F08 arsc-* | non-empty `resources-mapping.txt`; mode-specific entry |
| F09-rename-apk | merged mapping exists; component rename landed in the APK |
| F11-keep-verify | APK keep-verify task does not fail; build log contains `APK keep verify passed` (resource-name obfuscation changes `res/` paths, so do not check `res/layout/`) |
| F13-baseline-sync | pre-transform and final APK both have `assets/dexopt/baseline.prof` / `.profm`, and `.profm` changes after sync (HRF source is `app/src/main/baseline-prof.txt`) |
| F14-variant-config | googleRelease uses the heavy junk scale |
| F15-shrink-keep | Google and Samsung `generateShrinkKeepXml*Release` tasks exist and write to `build/generated/shrink-resources/<variant>/res/raw/keep.xml` |
| F16/F17 string-fog-assets | 0 plaintext residual in DEX; Fog decrypt class exists; assets JSON junk fields + junk files |
| F20 assets-encrypt | matched assets are ciphertext; `AssetManager.open` call sites are rewritten; runtime decryption |
| F21 dex-perturb | from 1.7.0: deprecated no-op warning, build succeeds, artifact is unchanged; no nop injection |
| F22/F23 full-feature | CFF flattened methods > 0; DEX flatten attempted and flattened > 0; per-site > 0; both one-arg and two-arg `res/raw` call sites are rewritten; raw entries in APK/AAB are encrypted as `MOLTRAW` with no plaintext marker; attr rename appears in resources-mapping; image anti-detect processed > 0 and failed=0; Junk Manifest non-empty and contains `<activity>`; APK/AAB keep verification passes; APK `.profm` changes; AAB `BUNDLE-METADATA` has `.prof/.profm`; Crashlytics synthetic mapping upload task assertion passes |

## How to run

```bash
# full matrix (default AGP 8.13.2)
./tools/feature-probe.sh

# single row
MOLT_FEATURE_PROBE=F01-overlay-rename ./tools/feature-probe.sh

# gate / nightly / cross-agp tiers
FEATURE_PROBE_TIER=gate ./tools/feature-probe.sh
FEATURE_PROBE_TIER=nightly ./tools/feature-probe.sh
FEATURE_PROBE_TIER=cross-agp ./tools/feature-probe.sh

# run the gate subset at a specified AGP (AGP + Gradle must both be set)
MOLT_FEATURE_AGP=8.0.2 MOLT_FEATURE_GRADLE=8.0 FEATURE_PROBE_TIER=gate ./tools/feature-probe.sh

# single row at AGP 8.0
MOLT_FEATURE_PROBE=F01-overlay-rename MOLT_FEATURE_AGP=8.0.2 MOLT_FEATURE_GRADLE=8.0 ./tools/feature-probe.sh
```

Gradle tasks:

```bash
./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F01-overlay-rename --no-daemon
./gradlew :plugin:moltObfuscateFeatureProbeMatrix   # runs tools/feature-probe.sh
```

Environment variables:

| Variable | Meaning |
|----------|---------|
| `MOLT_FEATURE_PROBE` | matrix row `feature_id` |
| `MOLT_FEATURE_PRESET` | directly select a preset (debugging) |
| `MOLT_FEATURE_AGP` / `MOLT_FEATURE_GRADLE` | override matrix AGP/Gradle (set both; e.g. `8.0.2` / `8.0`) |
| `MOLT_TEST_AGP` / `MOLT_TEST_GRADLE` | aliases of the above, matching agp-compat |
| `FEATURE_PROBE_TIER` | `gate` / `nightly` / `cross-agp` / `weekly` / `all` |

## CI layering recommendation

```mermaid
flowchart TB
  PR[PR] --> unit[:plugin:test]
  PR --> agp_gate[agp-compat 8.13.2 required]
  PR --> feat_gate[feature-probe tier=gate]
  nightly[nightly] --> agp_full[agp-compat 18 rows]
  nightly --> feat_full[feature-probe tier=nightly]
  weekly[weekly] --> cross[feature cross-agp 9.3.0 gate subset]
```

| Job | Estimated duration | Runs |
|-----|--------------------|------|
| feature gate | ~15–25 min | gate rows × 1 probe each |
| feature nightly | ~45–60 min | nightly rows × 1 probe |
| cross-agp | ~10 min | 3 rows × 9.3.0 |

## Implementation phases

### Phase 1 (docs + matrix) ✅

- [x] `docs/FEATURE-PROBE.md`
- [x] `tools/feature-probe-matrix.txt`

### Phase 2 (TestKit preset layer) ✅

- [x] `FeatureProbeProfiles.kt` — preset → `app/build.gradle` / res / manifest patches
- [x] `FeatureProbeTest.kt` — read `MOLT_FEATURE_PROBE`, select preset + probe, run assertions
- [x] `moltObfuscateFeatureProbeTest` in `plugin/build.gradle.kts`

### Phase 3 (runner + CI) ✅

- [x] `tools/feature-probe.sh` — reports to `build/reports/feature-probe/report.md`
- [x] `.github/workflows/feature-probe.yml` — gate + nightly + cross-agp

### Phase 4 (migration + weekly additions) ✅

- [x] delete `MoltObfuscatePluginFunctionalTest`; move overlapping assertions into `FeatureProbeAssertions` (F00/F01 etc.)
- [x] `moltObfuscateTransform*E2eTest` becomes feature-probe aliases (F05/F06/F09)
- [x] **F99-sample** / **F98-integration** matrix rows + `sample`/`integration` probe types
- [x] weekly CI job; `moltObfuscateNightlyVerify` uses `moltObfuscateFeatureProbeNightly`

## Outside the feature matrix

- All AGP version combinations → **agp-compat**
- Parser/algorithm unit tests → **:plugin:test**
- Real large-APK DEX rewriting → **dex integration / nightly**
- Every `failOn*` combination explosion → unit tests + one representative e2e row
- 1.6.0 key model / self-check gate / DEX structure verification / retrace tasks / runtime name
  lookup / ConstantValue: covered by unit tests + `runtime-acceptance.sh --app`
  (`const=ok` / `lookup=ok` / `fogbench=`); no new F rows. Acceptance entries are in ACCEPTANCE
  §1.3.1 (G34–G42 / R13–R15).
