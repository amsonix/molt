# Acceptance Criteria

Chinese: [ACCEPTANCE.zh-CN.md](ACCEPTANCE.zh-CN.md)

**Every item states how it is verified: automatic or manual.** Each row carries a runnable entry point
and a pass condition, so the whole table can be walked without any material that is not in this repository.

---

## 0. Release gate

| Class | Meaning | If not satisfied |
|---|---|---|
| **A** | Automatic check, must be green | **Do not release** |
| **B** | Cannot be automated; a human must run it and record the result | Do not release (unless the exception is stated in the release notes) |
| **C** | One-off (first real execution) | Must have happened once before the first release |

**Skip is not pass.** Scripts exit with code `3` when they skip (no device / no tool); the regression
runner prints `（…skipped）` instead of ✅. **A skipped A-class item counts as not verified.**

---

## 1. Verification matrix

### 1.1 Build time (no device)

| ID | Item | Pass condition | How | Entry point |
|---|---|---|---|---|
| **G1** | Unit tests | 293 tests, 0 failures | **auto** | `./gradlew :plugin:test` |
| **G2** | AGP E2E probes | 8 probes (APK/AAB transform + AAR merge) pass | **auto** | `regression.sh` (skipped by `--fast`) |
| **G3** | app-channel artifacts | APK and AAB both build | **auto** | `regression.sh` |
| **G4** | APK resource obfuscation | original name `color_2E79B8` gone from arsc | **auto** | `regression.sh` |
| **G5** | keep.xml resources | `lib_name` / `library_drawable` keep original names | **auto** | `regression.sh` |
| **G6** | Class-name obfuscation | `LibraryActivity` gone from dex | **auto** | `regression.sh` |
| **G7** | APK signature | `apksigner verify` passes | **auto** | `regression.sh` |
| **G8** | APK alignment | `zipalign -c -v 4` passes | **auto** | `regression.sh` |
| **G9** | Reproducibility | two builds of the same input are **byte-identical** | **auto** | `regression.sh` |
| **G10** | AAB round-trip | bundletool rebuilds an APK from the transformed AAB, no original names in arsc | **auto** | `regression.sh --aab` |
| **G11** | Fat AAR artifacts | AAR / POM / r8-mapping / resource-mapping / merge-report present | **auto** | `regression.sh` |
| **G12** | Fat AAR resource names | renamed, keep-listed ones preserved | **auto** | `regression.sh` |
| **G13** | Incremental correctness | task is `UP-TO-DATE` when inputs are unchanged | **auto** | `regression.sh` |
| **G14** | Consumer rules emitted | merged AAR contains `proguard.txt` | **auto** | `regression.sh` |
| **G15** | Single-module channel | AAR builds and resource names are obfuscated | **auto** | `regression.sh` |
| **G16** | Single-module negative case | cross-module references **must fail** and name the resource | **auto** | `regression.sh` |
| **G17** | Host consumption (compile) | an independent host project compiles against the AAR | **auto** | `regression.sh --consumer` |
| **G18** | Host R8 (build) | host with `isMinifyEnabled=true` builds | **auto** | `regression.sh --consumer` |
| **G19** | Consumer rules effective | SDK public API classes survive host R8 (only `proguard.txt` keeps them) | **auto** | `regression.sh --consumer` |
| **G20** | Mutation check | all 8 mutations killed (0 survivors) | **auto** | `scripts/mutation-check.sh` |
| **G21** | Upgrade continuity | names from the previous mapping are pinned; control without mapping is not | **auto** | `scripts/upgrade-continuity.sh` |

```bash
./scripts/regression.sh --consumer --aab    # G1–G19 (~8 min, needs network)
./scripts/mutation-check.sh                 # G20 (~6 min)
./scripts/upgrade-continuity.sh             # G21 (~1 min)
```

### 1.2 Runtime (device/emulator required)

| ID | Item | Pass condition | How | Entry point |
|---|---|---|---|---|
| **R1** | app channel launches | installs, starts, no `FATAL`, process alive | **auto** (device) | F19 probe / CI `runtime-smoke` |
| **R2** | String encryption at runtime | decrypted marker appears in logcat | **auto** (device) | F19 |
| **R3** | Encrypted asset at runtime | reads `molt-asset-plain:asset-probe-ok` | **auto** (device) | F19 |
| **R4** | Reflection entry | `reflect=ok:reflective-entry-ok` | **auto** (device) | F19 / `runtime-acceptance.sh --app` |
| **R5** | ServiceLoader entry | `spi=ok:service-loader-ok` | **auto** (device) | same as R4 |
| **R6** | Non-launcher component | second (renamed) activity can be `am start`ed | **auto** (device) | F19 |
| **R7** | AAR keep resource | `getIdentifier("lib_name")` non-zero in the host | **auto** (device) | `runtime-acceptance.sh` |
| **R8** | AAR renamed component | host starts the renamed component (`sdk-start=ok`) | **auto** (device) | `runtime-acceptance.sh` |
| **R9** | Provider initialization | the AAR's `ContentProvider` initializes on process start | **auto** (device) | `runtime-acceptance.sh` |
| **R10** | Host **release** runtime | release (R8 on) host behaves like debug for R7–R9 | **auto** (device) | `regression.sh --runtime` (debug + release passes) |

**Device runs**: 2026-11-29, R1–R10 passed on two devices — Pixel 4 (Android 13 / API 33, stock) and
OnePlus PJE110 (Android 16 / API 36, non-stock ROM). The first run exposed and fixed a `VerifyError`
in the merged AAR (see §6).

```bash
./scripts/regression.sh --consumer --runtime   # R1–R10 (debug pass + release pass)
./scripts/runtime-acceptance.sh --release      # R10 only
```

### 1.3 Cross-version and release process

| ID | Item | Pass condition | How | Entry point |
|---|---|---|---|---|
| **V1** | AGP matrix | per version (8.0.2 / 8.5.1 / 8.13.2 / 9.3.1) four probes: AAR merge + library/app apply + arsc-rename boundary + **single-mode cross-module rejection** | **auto** (local / scheduled / release tags) | `regression.sh --agp-matrix` |
| **V2** | Release gate | `release-gate` green (unit + feature-probe-gate + runtime-smoke + mutation-check) | **auto** (CI) | push `v*` tag |
| **V3** | Version consistency | `moltVersion` / sample plugin version / CHANGELOG agree | **auto** (manual check today) | `grep moltVersion gradle.properties` |

### 1.4 Not automatable (class B, human required)

| ID | Item | Why | How | Record |
|---|---|---|---|---|
| **M1** | Baseline Profile **benefit** | measured on 2026-11-30: OnePlus Android 16, median of 10 cold starts | done | profile-guided AOT vs no AOT: **818→798 ms (−2.4%)**; full AOT for reference 714.5 ms |
| **M2** | Crashlytics **upload** | measured on 2026-11-30: mapping uploaded and the console deobfuscated the stack (class + line) | done | non-fatal resolved to `<Activity>.onCreate(<Activity>.java:341)`, see §6.3 |
| **M3** | **A real project** | done on 2026-11-30: a real app (AGP 9.3.1 / Gradle 9.5, multi-module + NDK + flavors + Baseline Profile + Crashlytics) builds in release and launches, see §6.1 | done | build passes · components renamed · starts without crash |
| **M4** | Vendor ROM differences | done on 2026-11-29 on a OnePlus PJE110 (Android 16, non-stock ROM) | done | OnePlus / API 36 / all three phases passed |
| **M5** | First real execution | done on 2026-11-29 on a Pixel 4 (Android 13); see §6 | done | Pixel 4 / API 33 / all three phases passed |

---

## 2. Automatic check ↔ command ↔ CI

| Check | Local command | CI job |
|---|---|---|
| G1 unit tests | `./gradlew :plugin:test` | `unit` |
| G2 AGP E2E probes | `regression.sh` (no `--fast`) | `feature-probe-gate`, `feature-probe-gate-agp802` |
| G3–G16 artifact assertions | `./scripts/regression.sh` | `runtime-smoke` |
| G17–G19 host consumption | `./scripts/regression.sh --consumer` | `runtime-smoke` |
| G10 AAB round-trip | `./scripts/regression.sh --aab` | `extra-checks` |
| G20 mutation check | `./scripts/mutation-check.sh` | `mutation-check` |
| G21 upgrade continuity | `./scripts/upgrade-continuity.sh` | `extra-checks` |
| R1–R6 app runtime | F19 probe | `runtime-smoke` |
| R7–R9 AAR runtime | `runtime-acceptance.sh` | `runtime-smoke` |
| V1 AGP matrix | `regression.sh --agp-matrix` | `agp-matrix` (schedule/manual + version tags; part of `release-gate`) |
| V2 release gate | — | `release-gate` (tags; includes extra-checks + agp-matrix) |

---

## 3. Suggested pre-release sequence

```bash
# 1) build-time, full
./scripts/regression.sh --consumer --aab
./scripts/upgrade-continuity.sh
./scripts/mutation-check.sh

# 2) cross-AGP (recommended for minor/major releases)
./scripts/regression.sh --agp-matrix

# 3) runtime (with a device, otherwise leave it to CI)
./scripts/regression.sh --consumer --runtime
./scripts/runtime-acceptance.sh --release

# 4) class-B items M1–M4, recorded

# 5) tag and wait for release-gate
git tag -a v1.3.0 -m "molt 1.3.0" && git push origin v1.3.0
```

---

## 4. Known issues and unverified items (stated honestly)

| Item | Status | Impact |
|---|---|---|
| `VerifyError` in the merged AAR | **fixed** (`1e1e70d`): the asset-rewrite guard missed dependency-module FogAssets copies, and `POP` dropped the wrong operand | found by the first device run; two unit tests now guard it |
| F19 preset had a configuration bug | fixed (`assetsEncrypt` closure vs dotted form), caught by the build-only row `F20` | proves "CI green ≠ runtime works" |
| AGP matrix is not in PRs | only schedule/manual/release tags (20–30 min cold is too slow per commit) | no per-commit cross-version coverage, but the release itself is covered |

---

## 5. Judgement rules

| Question | Rule |
|---|---|
| Does `（…skipped）` count as passed? | **No** — treat as unverified |
| Can we ship on green unit tests alone? | No, that is only G1 |
| Does passing on the emulator imply real-device safety? | Only that no API is hard-coded; **not** vendor-ROM compatibility (M4) |
| Does passing on the sample imply my project works? | No, the sample only covers shapes (M3) |
| How do we know assertions can fail? | G20 mutation check; only a gate dependency makes it continuous |

---

## 6. Device verification record

| Field | Device A | Device B (M4: non-stock ROM) |
|---|---|---|
| Date | 2026-11-29 | 2026-11-29 |
| Device | Pixel 4 (`flame`) | OnePlus PJE110 (`OP5CF9L1`) |
| OS | Android 13 (API 33), Google stock | Android 16 (API 36), `PJE110_16.0.5.1301(CN01)` |
| Command | `./scripts/regression.sh --fast --runtime` | same |
| Result | 23 passed · 0 failed | 23 passed · 0 failed |

| Phase | Pixel 4 / Android 13 | OnePlus / Android 16 |
|---|---|---|
| app channel: reflection (`Class.forName` + `invoke`) | ✅ | ✅ |
| app channel: ServiceLoader (`META-INF/services`) | ✅ | ✅ |
| AAR channel debug: keep resource / renamed component / provider init | ✅ | ✅ |
| AAR channel release: same three with host R8 + consumer rules | ✅ | ✅ |
| Regression summary | 23 passed · 0 failed | 23 passed · 0 failed |
| Unit tests | 296 · 0 failed · 14 skipped | same (device independent) |

**Issues found by the first run** (all fixed, with regression tests):

1. Merged AAR crashed at startup with `VerifyError` in `...shell.fogassets.Fvnp1.open(String)` —
   the asset rewrite guard only matched the entry module's FogAssets class, so dependency copies were
   rewritten into a self-call; and `POP` dropped the argument instead of the receiver. Fixed in `1e1e70d`.
2. Three wrong assumptions in the acceptance script itself: hard-coded launcher name, `sdk-` as a
   log-stop condition, and clearing only the main logcat buffer.
3. The host app logged nothing on successfully starting the SDK component, so the assertion could never match.

---

## 6.1 Real-project integration record (M3, project details redacted)

| Item | Value |
|---|---|
| Shape | Large multi-module app: AGP 9.3.1 / Gradle 9.5, NDK, multiple flavors, Baseline Profile, Crashlytics |
| Integration | Plugin from the local repository, enabled only for the release variant (`enabledBuildTypes = ["release"]`) |
| Configuration | ✅ passes (`:app:tasks` runs, all molt tasks registered) |
| Release build | ❌ blocked, see below |

**Finding 1 (fixed)**: `onVariants` was registered inside the `moltPrintVariantPlan` task
configuration block. As soon as the task is realized (e.g. `./gradlew tasks`), AGP 9 throws
`It is too late to add actions as the callbacks already executed` and the whole build cannot be
configured. Changed to eager registration (same pattern as the library path) and added
`:app:moltPrintVariantPlan` to the smoke probe; restoring the old code turns it red.

**Finding 2 (open)**: the release build fails in `moltObfuscateTransformApk*`:

```
IllegalStateException: Package-private DEX member access crosses packages after rename:
  <caller> -> <defining>;-><member>
```

The R8 output of a real app contains **package-private member access within the same package**;
once molt's renaming puts the two classes into different packages, the access is no longer legal,
so `DexClassPublicizeCollector` refuses (a safety guard, not a crash). The sample never produces
this shape.

**Finding 3 (fixed)**: after the two above, the release build failed in `moltObfuscateTransformApk*`:

```
IllegalStateException: Package-private DEX member access crosses packages after rename
```

Cause: `R8MappingAliasExpander` used `RenameMapping.resolve` (which has a "nested class follows its
outer" fallback) to alias R8 short names, so a component's lambda was moved out of the default package
into the component's new package; that lambda accessed a `protected` member of
`kotlin.jvm.internal.CallableReference` (R8 name `k11`, not renamed) across packages and the guard
refused. Fix: the post-R8 path now aliases **exact entries only** (`resolveExact`) — component/view
candidates are renamed as before, their nested classes (lambda/inner, already short-named by R8) are not;
the un-obfuscated path keeps the follow behaviour.

**Final result (2026-11-30)**:

| Stage | Result |
|---|---|
| Configuration (`:app:tasks`) | ✅ |
| release build (`:app:assembleGoogleRelease`, Firebase upload excluded) | ✅ passes |
| component rename effective | ✅ launcher is a short random name |
| install + launch | ✅ `am start -W` succeeds, no FATAL, process alive |
| unit tests | 297 / 0 failed |

**Known leftover (recorded, does not change the verdict)**: one stale string of the old component name
remains in the dex (Kotlin `@Metadata` is not rewritten with the class rename); pre-existing behaviour,
not amplified by this change.

---

## 6.2 Baseline Profile measurement (M1, 2026-11-30)

| Item | Value |
|---|---|
| Device | OnePlus PJE110, Android 16 (API 36) |
| Method | animations off; `am force-stop` + `am start -W` × 10, median; compilation state forced with `cmd package compile -m <filter> -f` |
| Builds | with molt (component/resource rename + post-R8 dex rewrite) and without molt, each in three compilation states |

| Compilation state | with molt | without molt |
|---|---|---|
| `verify` (no AOT) | 818 ms | 881 ms |
| `speed-profile` (profile-guided) | **798 ms** | **812.5 ms** |
| `speed` (full AOT, upper bound) | 714.5 ms | 722 ms |

**Findings**:

1. **The profile works and the direction is consistent**: `speed-profile` beats `verify` in both builds
   (−2.4% with molt, −7.8% without).
2. **The benefit is single-digit percent**: startup is dominated by code the profile does not cover
   (network init, third-party SDKs, native libraries).
3. **molt adds no measurable startup cost**: 798 vs 812.5 ms under `speed-profile`, 714.5 vs 722 ms under
   `speed` — within noise (slightly faster, if anything).
4. **Caveat (must be stated)**: cross-install comparisons are noisy — the two builds' `verify` baselines
   differ by 63 ms (818 vs 881), so the two "profile benefit" percentages are not directly comparable;
   only the within-build `speed-profile vs verify` ratio is a reliable measure.

---

## 6.3 Crashlytics upload measurement (M2, 2026-11-30)

| Item | Value (redacted) |
|---|---|
| Build | real project, release variant, with molt; `uploadCrashlyticsMappingFile` ran normally |
| Mapping uploaded | `app/build/outputs/mapping/<variant>/shell-obfuscate-mapping.txt` (~246 MB, molt renames + line info) |
| Trigger | `recordException(new Throwable("API 错误测试"))` inside the host Activity's `onCreate` (**non-fatal**) |
| mappingFileId | `ab6e0c8e6b344130b14feebae8ef534d` |
| Console readback | class name and line number restored |

Stack returned by the console (**redacted**; real package/class names removed):

```
Non-fatal Exception: java.lang.Throwable: API 错误测试
    at <project>.<Activity>.onCreate(<Activity>.java:341)
    at android.app.Activity.performCreate(...)
    ...
```

**Criteria met**:

1. the Activity is an obfuscated name in the APK (`<Activity> -> <short random name>` in the mapping);
2. the uploaded mapping is molt's **merged** one (component/view renames + `sourceFile`);
3. the console shows a **readable class name and line 341**, not `<short random name>.java`.

**Verdict**: `hookCrashlyticsMappingUpload` works end to end on a real project —
rewrite the mapping → upload → console deobfuscation.
