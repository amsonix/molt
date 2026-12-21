# Acceptance Criteria

Chinese: [ACCEPTANCE.zh-CN.md](ACCEPTANCE.zh-CN.md)

**Every item states how it is verified and its entry point.** Each row carries a runnable entry point
and a pass condition, so the whole table can be walked without any material that is not in this repository.

---

## 0. Release gate

| Class | Meaning | If not satisfied |
|---|---|---|
| **A** | Automatic check, must be green | **Do not release** |
| **B** | Needs an out-of-repo project, real devices or an external console; `scripts/m-acceptance.sh` can re-run it locally, but default CI does not cover it and the result must be recorded | Do not release (unless the exception is stated in the release notes) |
| **S** | Semi-automatic: the body is automated but one manual trigger/judgement is required (temp fixture, adb timing, external account) | Treat as B: finish before release and record the result |
| **C** | One-off (first real execution) | Must have happened once before the first release |

**Skip is not pass.** Scripts exit with code `3` when they skip (no device / no tool); the regression
runner prints `（…skipped）` instead of ✅. **A skipped A-class item counts as not verified.**

---

## 1. Verification matrix

### 1.1 Build time (no device)

| ID | Item | Pass condition | How | Entry point |
|---|---|---|---|---|
| **G1** | Unit tests | 531 tests, 0 failures (16 skipped) | **auto** | `./gradlew :plugin:test :resource-keep:test` |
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
| **G22** | Control-flow A/B | two off-builds share the same `classes.dex` SHA; on differs and `--info` reports L1/L2 (sample 896/298) | **A · auto** (`regression.sh`; CI `runtime-smoke`) | `-PnoControlFlow` |
| **G23** | attr/style policy | APK keeps `attr/*` names while `style/*` is shortened; AAB mapping has 0 `R.attr` and shortened `R.styleable` | **A · auto** (`regression.sh`; CI `runtime-smoke`) | `aapt2 dump` + mapping |
| **G24** | res/raw ciphertext | matched APK/AAB entries start with `MOLTRAW` (40 bytes = 12-byte header + payload) | **A · auto** (`regression.sh`; CI `runtime-smoke`) | `unzip` + `xxd` |
| **G25** | fd conflict warning | encrypted entry read via constant `openRawResourceFd` produces a build warning | **A · auto** (`regression.sh`; CI `runtime-smoke`) | see §1.3 |
| **G26** | Central metadata | `publishToMavenLocal -PcentralPublish` emits sources/javadoc and a POM with licenses/developers/scm (sources/javadoc are only attached with `centralPublish`, to avoid duplicates on Plugin Portal) | **A · auto** (local; real upload is M6) | `~/.m2/.../1.7.0/` |
| **G27** | AAB control flow | bundle build log reports the same L1/L2 counts | **A · auto** (`regression.sh`; CI `runtime-smoke`) | `:app:bundleGoogleRelease` log |
| **G28** | Control-flow startup cost | cold-start median regression ≤5% with control flow on | **S · semi-auto** (`am start -W` samples; threshold judged by hand) | see §1.3; retest in §6.4 |
| **G29** | Deobfuscation cost (CFG) | DEX basic blocks must increase with control flow on (sample 2026-12-18: 2,177→3,896, +79.0%; jadx `if (` 230→837) | **A · auto** (`regression.sh`; CI `runtime-smoke`) | `scripts/bench-control-flow.sh` |
| **G30** | Native `.so` plaintext scan | APK/AAB emit `native-scan.txt`; URLs/key names/tokens warn at build time | **A · auto** (built into transform) | report + `regression.sh` |
| **G31** | Build-time integrity | `integrity-report.txt` with the signing certificate SHA-256; pin with `expectedCertificateSha256` | **A · auto** (built into transform) | report + `regression.sh` |
| **G32** | ASM CFF (1.6/1.7 P0-3) | With `-Pcff`, `CffProbe.compute` is a state machine in DEX; device log `cff=` correct, no `VerifyError`. 1.7 P0-3: deterministic method budget (`priorityClasses`/`priorityPackages` → loop-bearing → top-level → nested → generated; generated junk/fog/fogassets excluded), honest `候选`/`因上限未尝试`/skip-reason logs, local-type-conflict pre-skip and BasicVerifier fallback; final real full-feature run flattened 500 methods / 93 loop methods without R8 stack-map errors; CFF-off→on cold-start median 957→958ms, AAB +7KB, DEX +0.05%; class CFF now supports switch and try/catch (handler entries stay out of the dispatcher); sample `-Pcff` still 6 methods; G32 regression matches `-Pcff` against `-PcffKeep` CFG per class (3 classes improve; representative top-2 9/3→26/14) instead of trusting a mapping class name | **S · semi-auto** (sample fixture + device) | see [ROADMAP](ROADMAP.md) (1.7.0 plan and delivery status); see §1.3; retest in §6.4 |
| **G33** | JVM/JAR channel (all 3 features) | Unified id `io.github.amsonix.molt` on `java-library` dispatches to `moltObfuscateJar`. CFF flattens ≥1 method; strings encrypted with `molt/jvm/StringFog.class` packed and plaintext absent from jar; class rename maps `SecretFixture`→`Xf3` (old gone, new present) with references rewritten; `java -cp <jar> com.example.molt.jvm.Main` still prints the original plaintext; published POM has zero Android deps (no bundletool/AGP); on a connected device an Android host (`jvm-consumer`, no molt applied) references the obfuscated jar and logs the decrypted plaintext | **A · auto** (`regression.sh` 3c + device section 7/7, 18 assertions incl. advanced CFF knobs) | `sample/jvm`, `sample/jvm-consumer` |
| **G34** | Runtime name lookup keeps resources (1.6/1.7 P0-2) | Build log shows `运行时按名查找的资源 N 个（扫描 M 个 dex），已保留原名 K 条`; `getIdentifier` constants are kept (R13); AAB scans `base/dex` + `base/resources.pb`; fully-qualified `package:type/name` kept only when the package is in the table; unresolved names are logged as platform/third-party/app-owned and never blindly kept; `RuntimeLookupResourceScannerTest` covers name/type/package/caller, qualified resolution and classification; sample `lookupfull=ok` | **A · auto** | sample build log + `runtime-acceptance.sh --app` |
| **G35** | Publish-artifact sensitive scan (1.6) | `./gradlew :plugin:verifyPublishArtifacts` passes; injecting a token that exists in the jar via `-PmoltSensitivePatterns=<word>` FAILS (exit 0/1/2 semantics) | **A · auto** | `plugin/build.gradle.kts` / `scripts/scan_publish_artifacts.py` |
| **G36** | String cipher algorithm (1.6) | ChaCha20 stream + forward chaining; `StringFogStrengthTest` asserts a wrong key fails and flipping one ciphertext byte breaks decryption; device `fogbench=` measured (~3.1µs) | **A · auto** (unit) + device | `:plugin:test`; `runtime-acceptance.sh --app` |
| **G37** | `static final String` ConstantValue channel (1.6) | field initial value becomes ciphertext, restored in `<clinit>`; `StaticConstantRuntimeTest`; device `const=ok:constant-field-value-24680`; AAB `base/dex` has no plaintext (`verify-aab.sh`) | **A · auto** (unit) + device | `:plugin:test`; `runtime-acceptance.sh --app` |
| **G38** | String self-check gate `leakGate` (1.6/1.7 P0-1) | `fail\|warn\|off`; report `string-gate-report.txt` (AAB: `-aab.txt`, AAR: `string-gate-report-aar.txt`, JAR: `string-gate-report-jar.txt`) with `status=PASS/PASS_WITH_WARNINGS/FAIL` and `evidence`; evidence reused when unchanged; for APK/AAB `fail` fails on source residuals plus the existing channel-level findings, while project-package/R8-inlined (`projectPackageLeaked`) and external (`externalLeaked`) same-value copies are diagnostic; report splits `inScopeLeaked`/`projectPackageLeaked`/`externalLeaked` and `sourceResidualChecked`; `StringLeakGateTest` + `ClassStringLeakGateTest` + source-residual/parser tests; sample regression covers real annotation source residual, empty manifest and three states; `verify-aab.sh` asserts the AAB report; AAR/JAR retain class-file reports, evidence reuse and channel-level failure semantics; legacy `molt.failOnConstantValueLeak=true` means fail | **A · auto** | sample reports + `:plugin:test` |
| **G39** | Key model (1.6 P0+P1; optional per-site) | `stringEncrypt.key` unset → random 128-bit with warning; explicit key reproducible; Fog source has no A/B/C/KEY; per-class key = KDF(master key, class), master key never in dex; `perSitePatterns` gives each site its own key (sample `PerSiteFixture` + device `perseite=ok`; AAR/JAR fixtures too); `-PnoSampleKey` regression asserts the unset-key warning | **S · semi-auto** (logs/source inspection + unit) | sample build log + `StringFogStrengthTest` |
| **G40** | Output DEX structural re-parse verification (1.6) | Build log `DEX 结构校验通过（N 个方法）`; structural errors (registers, branch targets, payload, try/handler) throw; `DexStructureVerifierTest` (4); each AGP matrix row's `smoke_1_6StringEncryptionAgainstConfiguredAgp` asserts this log | **A · auto** | sample build log + `:plugin:test` + AGP matrix |
| **G41** | Retrace task (1.6) | app: `retrace<Variant>DexStackTrace` asserts the inlined `ShapeFixture` frame via `sample/retrace-probe.txt`; AAR package: `retrace<Variant>AarStackTrace` asserts the renamed method `a` maps back to `readStyleable` via `sample/library-retrace-probe.txt` | **A · auto** | `regression.sh` |
| **G42** | `dexPerturb` compatibility (1.6; removed in 1.7.0) | 1.6 logged a legacy warning and kept nop injection for one release. 1.7.0 removes the implementation: deprecated `enabled`/`intensity` switch only, warning on enable, artifact unchanged | **A · auto** | sample build log |
| **G43** | Gate real leak / channel failure (1.6/1.7 P0-1) | `-PleakProbe` selects a class whose runtime annotation value is not encryptable but is also an encrypted per-site literal: `gate=fail` fails the build with `status=FAIL`, `inScopeLeaked>0`, `sourceResidualChecked=true`; `warn` succeeds with `PASS_WITH_WARNINGS`; `-PleakGateEmpty` fails under `fail` and succeeds under `warn`; `off` skips. A clean build has `status=PASS`, `inScopeLeaked=0`, `constantValueStillInStaticValues=0` | **A · auto** | `regression.sh` (see §1.3.1) |
| **G44** | R6 R8/AGP 9 interactions (1.7 P0-4) | `R6InteractionTest` @ AGP 9.1.1: AAR package `mappingFile` (`-applymapping`) pins a private method to a sentinel; an app consuming that AAR builds and its R8 mapping puts an `allowobfuscation` probe class in the unnamed package (default repackageclasses). With `shrinkResources` + `android.r8.optimizedResourceShrinking` + bundle resource obfuscation, the APK builds; the mapping renames the referenced string and shrinks the unused string. Task `moltObfuscateAgpCompatR6Test`; CI feature-probe `r6-probe` job required by `release-gate`; local AGP matrix adds R6 for AGP 9.1+ | **A · auto** | `R6InteractionTest`; `tools/agp-compat.sh`; see [ROADMAP](ROADMAP.md) (1.7.0 plan and delivery status) |
| **G45** | Full-feature integration fixture (1.7 P1-1) | `full-feature` preset + F22/F23: all major opt-ins in one build; asserts CFF, DEX flatten, per-site, raw one/two-arg rewrite + `MOLTRAW` encryption, attr rename, image report, Junk Manifest `<activity>`, keep verification, Baseline sync and Crashlytics mapping hook. Nightly rows are `required=1`; a tag-only `full-feature-probe` job is in `release-gate`. Single-purpose presets are retained. Probe is build/structure level, not a device start | **A · auto** (build/structure) | `moltObfuscateFeatureProbeTest -PmoltFeature=F22-full-feature-apk` / `F23-full-feature-aab`; CI nightly + tag; see [ROADMAP](ROADMAP.md) (1.7.0 plan and delivery status) |
| **G46** | DEX-level flatten (1.7 mainline) | Opt-in `dexControlFlow { enabled; flatten }`; F22/F23 require attempted and flattened methods > 0; the `-PflattenDsl` sample build logs `flatprobe=ok` / `flatsem=ok` and the `scripts/flatten-stress.sh` off/on run passes; real-project D18 full-feature: 282,703 attempted / 91,579 flattened (45,672 shared + 45,907 partitioned), all-class ART verify and cold start pass; skip-reason and type-conflict counters are logged. The 1.8.0 rerun: 282,678 attempted / 92,343 flattened (25,857 partitioned), invalid-register failures 5,774 → about 830; Pixel 4 all-class ART verify and cold start (790 ms vs the 824 ms baseline) pass. The exact ART constant model is still incomplete, so conservative admission remains a limit | **S · semi-auto** (feature-probe + stress; device ART/startup recorded) | F22/F23; `./gradlew -p sample :app:assembleGoogleRelease -PflattenDsl`; `scripts/flatten-stress.sh`; see [DEX-FLATTEN](design/DEX-FLATTEN.md) and [1.7.0 notes](releases/1.7.0.md) |
| **G47** | Multi-region dispatcher (1.8.0) | Dispatch groups with at least four targets are split into two switch regions (falsifiable metric: at most `ceil(N/2)` targets per region); a read conflict retries with one region per target (at most eight). Unit-tested; real project: 92,262 → 92,343 flattened, partitioned fallback 42,278 → 25,857, APK +49 KB, no VerifyError on device | **A · auto** (unit) + device | `DexControlFlowFlattenerTest`; real-project build log |
| **G48** | XOR-shared state (1.8.0) | The switch dispatcher keeps the block id across two registers (`state ^ share`) and the default self-loop re-enters at the switch. Sample: same success count, DEX +776 B, APK unchanged, size budget passes; Pixel 4 `flatprobe=ok`/`flatsem=ok`/stress `run=ok` and all-class ART verify succeeds | **A · auto** + device | `DexControlFlowTest`; sample build + `runtime-acceptance.sh` |
| **G49** | FLT is the default L1 predicate (1.8.0) | `predicateTier` defaults to `flt`; scratch registers come from registers never referenced by the method, and methods with try/catch are not widened. A/B (same source, fixed string key): APK 94,474,801 → 94,589,489 B (+0.12%), cold-start median 779 → 786 ms (+0.9%, gate 5%), no FATAL and no VerifyError on a Pixel 4 | **S · semi-auto** (`am start -W` sampling) | `scripts/startup_gate.py`; `DexControlFlowTest` |
| **G50** | Concat helpers must not dangle (1.8.0) | Helper names carry a class-derived salt and keep rules pin `$$molt_concat_*`; a static scan of the artifact finds 2,626 definitions, 2,576 call sites and zero dangling references (before the fix `q3b.$$molt_concat_0` had three dangling references and the member-points page always crashed) | **A · auto** | `scripts/concat_ref_check.py` (has `--self-test`, wired into `regression.sh`) |
| **G51** | Complete L2 substitution (1.8.0) | `everyTwoAddressArithmeticFormIsConverted`: every `/2addr` arithmetic opcode with a 23x equivalent (32 forms) is converted - one unconverted form is a fingerprint; the scratch split for reused destinations is covered by `splitsReusedDestinationWithDeadScratch` and friends | **A · auto** (unit) | `DexControlFlowTest` |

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
| **R16** | All-class ART verify + runtime verifier log | `cmd package compile -m verify -f <pkg>` returns `Success` **and** logcat has no `Rejecting class` / `VerifyError` / `failed to verify` (the compile command tolerates soft failures) | **auto** (device) | `runtime-acceptance.sh` (runs on every device acceptance and in CI `runtime-smoke`) |
| **R11** | Control flow on device | no `VerifyError`/`FATAL`, R4/R5 still pass | **A · auto** (device; CI `runtime-smoke` emulator) | `runtime-acceptance.sh --app` + logcat |
| **R12** | res/raw at runtime | log shows `raw=ok:molt-raw-plain:raw-probe-ok` and `rawtyped=ok:...:molt-raw-plain:raw-probe-ok`; TypedValue is filled by framework | **A · auto** (device; CI `runtime-smoke` emulator) | same as R11 |
| **R13** | Runtime name lookup (1.6, device) | log shows `lookup=ok` | **A · auto** (device) | `runtime-acceptance.sh --app` |
| **R14** | ConstantValue decryption on device (1.6) | log shows `const=ok:constant-field-value-24680` | **A · auto** (device) | same |
| **R15** | Decryption cost baseline (1.6, informational) | log shows `fogbench=<n>ns` (sample ~3.1µs; recorded, no threshold) | **A · auto** (device, informational) | same |
| **R16** | per-site keys on device (1.6) | log shows `perseite=ok` (three sites of the same plaintext each decrypt consistently) | **A · auto** (device) | `runtime-acceptance.sh --app` |
| **R17** | AAB-restored APK runtime (1.6) | `verify-aab.sh` installs the bundletool universal APK when a device is present and checks `lookup=ok`/`const=ok`/`perseite=ok`/`fogbench=`; skipped without a device | **A · auto** (device) | `verify-aab.sh` |

**Device runs**: 2026-11-29, R1–R10 passed on two devices — Pixel 4 (Android 13 / API 33, stock) and
OnePlus (Android 16 / API 36, non-stock ROM). The first run exposed and fixed a `VerifyError`
in the merged AAR (see §6).

**1.6 re-check (Pixel 4, `runtime-acceptance.sh --app`)**: `lookup=ok`, `const=ok:constant-field-value-24680`,
`flatsem=ok`, `flatprobe=ok`, `raw=ok`, `fogbench≈3.1µs` (R13–R15; see G34/G37).

```bash
./scripts/regression.sh --consumer --runtime   # R1–R10 (debug pass + release pass)
./scripts/runtime-acceptance.sh --release      # R10 only
```

### 1.3 1.4.0-specific checks (G22–G29 / R11–R12)

```bash
# 0. sample resolves 1.4.0 from mavenLocal; publish the current plugin first
./gradlew :plugin:publishToMavenLocal

# 1. Control-flow A/B (G22/G27): two off-builds must share the same hash, on must differ
cd sample
./gradlew :app:moltObfuscateTransformApkGoogleRelease -PnoControlFlow \
    --rerun-tasks --no-build-cache
unzip -p app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk \
    classes.dex | shasum -a 256          # A
./gradlew :app:moltObfuscateTransformApkGoogleRelease -PnoControlFlow \
    --rerun-tasks --no-build-cache
# hash again -> must still equal A
./gradlew :app:moltObfuscateTransformApkGoogleRelease \
    --rerun-tasks --no-build-cache --info | grep 控制流混淆
# on-build hash must differ; sample expects L1=896 / L2=298
./gradlew :app:bundleGoogleRelease --rerun-tasks --no-build-cache --info | grep 控制流混淆

# 2. attr / style / styleable (G23)
AAPT2=$(ls "$ANDROID_HOME"/build-tools/*/aapt2 | tail -1)
"$AAPT2" dump resources app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk \
    | grep -E "attr/|style/"
# expect: attr/fullscreenBackgroundColor, attr/moltProbeColor keep names; style is short
grep -c "R.attr" ../build/molt/googleRelease/bundle-resource/resources-mapping.txt   # expect 0
grep "R.styleable.MoltProbe" ../build/molt/googleRelease/bundle-resource/resources-mapping.txt
# expect: MoltProbeView -> R.styleable.b
# reverse: with -PobfuscateAttrNames the attrs above become short names

# 3. res/raw ciphertext (G24)
unzip -l app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk | grep " res/"
# matched entry size = plaintext + 12; check the first 8 bytes
unzip -p ...app-google-release.apk <final path> | head -c 8 | xxd   # expect MOLTRAW.
unzip -p app/build/outputs/bundle/googleRelease/app-google-release.aab base/res/c/molt_raw_probe.txt \
    | head -c 8 | xxd

# 4. fd conflict warning (G25): -PfdProbe generates the probe class; same command in CI
./gradlew :app:moltObfuscateTransformApkGoogleRelease -PfdProbe \
    --rerun-tasks --no-build-cache
# expect: res/raw ... openRawResourceFd ... molt_raw_probe.txt(0x7f070004)
# restore the default artifact afterwards:
./gradlew :app:moltObfuscateTransformApkGoogleRelease --rerun-tasks --no-build-cache

# 5. Device (R11/R12)
adb install -r -t app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk
scripts/runtime-acceptance.sh --app --keep        # expect raw=ok / reflect=ok / spi=ok
adb logcat -d | grep -i VerifyError               # expect empty

# 6. AAB round-trip (G10/G24)
scripts/verify-aab.sh                             # expect "res/raw 密文条目：1 个"

# 7. Central artifacts (G26)
./gradlew :plugin:publishToMavenLocal -PcentralPublish
ls ~/.m2/repository/io/github/amsonix/molt/plugin/1.7.0/   # -sources.jar / -javadoc.jar
grep -A3 "<licenses>" ~/.m2/repository/io/github/amsonix/molt/plugin/1.7.0/plugin-1.7.0.pom

# 8. Startup cost (G28, semi-auto)
# install the on/off builds separately, take the median of 7 cold starts each; delta must be <=5%
ACT=$(adb shell cmd package resolve-activity --brief com.example.shell.sample | tail -1 | tr -d '\r')
for i in 1 2 3 4 5 6 7; do
  adb shell am force-stop com.example.shell.sample
  adb shell am start -W -n "$ACT" 2>/dev/null | awk '/TotalTime:/{print $2}'
  sleep 0.5
done

# 9. Deobfuscation cost (G29)
scripts/bench-control-flow.sh --jadx
# expect: blocks increase; jadx lines/if for reference (sample 2026-12-18: 2,177→3,896, if 230→837)

# 10. Native scan + integrity (G30/G31)
cat app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/native-scan.txt
cat app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/integrity-report.txt
# expect: libs/findings; verified=true and certificateSha256
```

### 1.3.1 1.6.0-specific checks (G34–G42 / R13–R15)

```bash
# 0. Unit tests (automatic assertions for G36–G40; currently 531)
./gradlew :plugin:test

# 1. Publish-artifact sensitive scan (G35): pass normally; injecting a word found in the jar must FAIL
./gradlew :plugin:verifyPublishArtifacts
./gradlew :plugin:verifyPublishArtifacts -PmoltSensitivePatterns=StringEncryptor   # expected FAILED

# 2. sample build (logs and reports for G34/G38/G40/G42)
cd sample
./gradlew :app:assembleRelease --rerun-tasks
# expect log lines: 运行时按名查找的资源 …; DEX 结构校验通过（N 个方法）;
#                   dexPerturb 的兼容弃用开关（sample enables it; no-op since 1.7.0）
# G38 report: app/build/intermediates/molt-strenc/<variant>/string-gate-report.txt
# G39: a random-key warning when stringEncrypt.key is unset; gone when set explicitly

# 3. AAB self-check (G38)
./gradlew :app:bundleGoogleRelease --rerun-tasks
# report: …/string-gate-report-aab.txt

# 4. retrace (G41; app + AAR)
# AAR: ./gradlew -p sample :library:retraceReleaseAarStackTrace -Pmolt.aarStacktrace=sample/library-retrace-probe.txt
#      output sample/library/build/molt/retrace-aar/release/retraced.txt
mkdir -p app/build/molt/retrace/googleRelease
printf 'java.lang.RuntimeException: boom\n\tat com.example.shell.sample.MainActivity.onCreate(MainActivity.java:23)\n' \
  > app/build/molt/retrace/googleRelease/stacktrace.txt
./gradlew :app:retraceGoogleReleaseDexStackTrace
cat app/build/molt/retrace/googleRelease/retraced.txt
# expect: ShapeFixture.lambda$lambdaAdder$0 / probe / MainActivity.onCreate (inlined frames resolved)

# 5. Device (G34/G37/R13–R16)
../scripts/runtime-acceptance.sh --app --keep
# assertions: lookup=ok / const=ok / fogbench= / perseite=ok / flatsem=ok / flatprobe=ok / raw=ok

# 6. Channel assertions (mostly already in regression; can run standalone)
./scripts/regression.sh --fast        # key-unset warning / leakGate warn|off / retrace / AAR reflection
./scripts/verify-aab.sh               # AAB report + ConstantValue/per-site plaintext gone; runtime when a device is present
./scripts/regression.sh --agp-matrix  # 4 AGP rows; each includes the 1.6 string-gate smoke
# 18-row AGP matrix (6 probes; R6 column for AGP 9.1+): AGP_COMPAT_MATRIX=... ./tools/agp-compat.sh

# 6.1 leakGate real scenarios (regression runs these)
./gradlew -p sample :app:moltObfuscateTransformApkGoogleRelease -PleakProbe --rerun-tasks
# expect: build fails; report gate=fail / status=FAIL / inScopeLeaked>0
./gradlew -p sample :app:moltObfuscateTransformApkGoogleRelease -PleakGateEmpty --rerun-tasks
# expect: build fails with 自检清单为空; report status=FAIL
./gradlew -p sample :app:moltObfuscateTransformApkGoogleRelease -PleakGateEmpty \
    -Pmolt.failOnConstantValueLeak=false -PmoltLeakGate=warn --rerun-tasks
# expect: build succeeds; report gate=warn / status=PASS_WITH_WARNINGS
./gradlew -p sample :app:moltObfuscateTransformApkGoogleRelease -PleakProbe \
    -Pmolt.failOnConstantValueLeak=false -PmoltLeakGate=off --rerun-tasks
# expect: log gate=off skip

# 7. Feature-probe 1.6 assertions (F16/F17 at build time; F19 needs a device)
RUN_SHELL_TRANSFORM_E2E=1 MOLT_FEATURE_PROBE=F16-string-fog-assets \
  ./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F16-string-fog-assets
RUN_SHELL_TRANSFORM_E2E=1 MOLT_FEATURE_PROBE=F19-runtime-smoke \
  ./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F19-runtime-smoke
```
F16/F17 now assert that `feature-probe-constant-24680` and `feature-per-site-probe-value` are absent from the
APK/AAB dex; F19 asserts `const=ok` / `perseite=ok` on a device. Apart from `assets-encrypt` and
`dex-perturb`, every F row also asserts that `string-gate-report*.txt` exists and is not FAIL
(`FeatureProbeAssertions.assertStringGateReport`). When a device is present, `verify-aab.sh` installs
the bundletool-restored universal APK and runs the 1.6 runtime probes (R17); without a device it skips.

G39 is **semi-automatic**: inspect the sample build log and the generated `Fog.java` (it must have no
A/B/C/KEY), together with `StringFogStrengthTest`'s `generatedSourceDoesNotContainAnyKey` /
`perClassKeysAreCompartmentalized`. The sample pins `stringEncrypt.key` explicitly (G9/G22
reproducibility depends on it); the unset-key warning path is not part of the normal sample build and
is covered by `-PnoSampleKey` in regression. per-site **runtime** coverage comes from the sample's
`PerSiteFixture` (two identical plaintexts + `perseite=` probe, R16); "ciphertexts really differ"
remains asserted by unit tests (`perSiteKeysAreDistinctAndDeterministic` /
`perSitePatternGivesEachOccurrenceItsOwnKey`). Channel additions: AAR is checked by
`LibraryEncryptProbe` + reflection (per-site/ConstantValue/LDC); JAR by `JarStringEncryptTest` +
the sample/jvm fixture; AAB by `verify-aab.sh`'s plaintext-gone and report assertions.

### 1.3.2 1.7.0-specific checks (G43–G46 / R6)

```bash
# 0) current unit suite (G1)
./gradlew :plugin:test :resource-keep:test

# 1) feature-gate smoke and both full-feature rows (G45/G46)
FEATURE_PROBE_TIER=gate ./tools/feature-probe.sh
./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F22-full-feature-apk \
  -PtestAgp=8.13.2 -PtestGradle=8.13 --no-daemon
./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F23-full-feature-aab \
  -PtestAgp=8.13.2 -PtestGradle=8.13 --no-daemon

# 2) R6 (G44)
./gradlew :plugin:moltObfuscateAgpCompatR6Test -PtestAgp=9.1.1 -PtestGradle=9.3.1 --no-daemon
./gradlew :plugin:moltObfuscateAgpCompatR6Test -PtestAgp=9.3.1 -PtestGradle=9.5.0 --no-daemon

# 3) DEX flatten off/on and stress (G46; stress needs a device)
./gradlew -p sample :app:assembleGoogleRelease
cp sample/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk /tmp/flatten-off.apk
./gradlew -p sample :app:assembleGoogleRelease -PflattenDsl
cp sample/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk /tmp/flatten-on.apk
./scripts/flatten-stress.sh /tmp/flatten-off.apk /tmp/flatten-on.apk

# 4) device runtime and AAB report
./scripts/runtime-acceptance.sh --app --keep
./scripts/verify-aab.sh   # needs the AAB from regression.sh --consumer --aab

# 5) full AGP matrix (release window; includes R6 on AGP 9.1+)
./tools/agp-compat.sh
```

Expected: the unit suite is 531 / 0; F22/F23 pass and report DEX flatten attempted and flattened
methods > 0; R6 passes on the AGP 9 rows; the 24 StressProbe results match off/on; the runtime log
has `flatprobe=ok` / `flatsem=ok`; the 18-row matrix and its R6 column pass. The strict-gate
fail/warn/off scenarios remain G43 in §1.3.1. Real-project D18 numbers and the Compose/JNI-heavy
shape check (KMP not covered) are B-class evidence in [releases/1.7.0.md](releases/1.7.0.md) and
[ROADMAP.md](ROADMAP.md). The 1.7.0 tag-triggered CI passed release-gate and Publish Maven Central &
Gradle Plugin Portal; 1.6.0/1.7.0 Central and Plugin Portal artifacts are accessible.

### 1.4 Cross-version and release process

| ID | Item | Pass condition | How | Entry point |
|---|---|---|---|---|
| **V1** | AGP matrix | per version (8.0.2 / 8.5.1 / 8.13.2 / 9.3.1) AAR merge + library/app apply + arsc-rename boundary + **single-mode cross-module rejection** + CFF + 1.6 string-gate smoke; 18-row × 6-probe matrix: **108/108** (2026-12-16) | **auto** (local / scheduled / release tags) | `regression.sh --agp-matrix` |
| **V2** | Release gate | `release-gate` green (unit + feature-probe-gate + r6-probe + full-feature-probe + runtime-smoke + mutation-check + extra-checks + agp-matrix); since 12-15 runtime-smoke also runs on push/PR (api 36 only) | **auto** (CI) | push a version tag (e.g. `1.7.0`) |
| **V3** | Version consistency | `moltVersion` / sample plugin version / CHANGELOG agree | **S · semi-auto** (three greps, not scripted) | `grep moltVersion gradle.properties` |

### 1.5 External-project and real-device items (class B)

> Latest retest: **2026-12-18** (M1–M8 all passed; M6 published by tag-triggered CI). Molt 1.7.0 was applied to a real external Android project and re-run locally with `scripts/m-acceptance.sh`. The project root, variant, APK/AAB and device serials are supplied by the caller as environment variables; the repository records no project/package name, device identifier or credential. The entry needs an external project and real devices, so default CI does not cover it.

| ID | Item | Latest retest (2026-12-18) | Entry |
|---|---|---|---|
| **M1** | Baseline Profile **benefit** | **Pass**: device A, same build, 10 starts per state: `verify 759.5 → speed-profile 736.0 ms (−3.09%)`, `speed 688.0 ms`. Same-day repeated readings vary; see §6.2. | `scripts/m-acceptance.sh m1` |
| **M2** | Crashlytics **upload** | **Upload path passed**: `uploadCrashlyticsMappingFile*` ran after mapping merge and `molt-mapping.txt` is about 259 MB. Console readback remains the 2026-12-16 record in §6.3; the console was not reopened. | `scripts/m-acceptance.sh m2` (reads the M3 build log) |
| **M3** | **A real project** | **Pass**: an external multi-module project built `googleRelease` APK + AAB in full-feature mode; CFF 500, per-site 9, string source residuals 0, `getIdentifier` 57/36/21, images 1488/1488, keep 73; both devices install and start without FATAL. | `scripts/m-acceptance.sh m3` |
| **M4** | Vendor ROM differences | **Pass**: device B, Android 16 / API 36 (non-stock ROM), external-project APK installed and cold-started; app, AAR debug, AAR release and JAR runtime channels passed. | `scripts/m-acceptance.sh m4,m8` |
| **M5** | First real execution | **Pass**: device A, Android 13 / API 33; external-project APK installed and cold-started; home → category UI interaction without FATAL; app runtime passed. | `scripts/m-acceptance.sh m5,m8` |
| **M6** | Maven Central upload + release | **Passed 2026-12-18 (CI)**: tag `1.7.0` triggered `Publish Maven Central & Gradle Plugin Portal` successfully; Central staging, Portal deployment and Plugin Portal steps all succeeded; Maven Central `plugin:1.7.0` and the Plugin Portal marker are accessible. Missing local keys are expected, not a failure. | CI: `publish-central` (tag-triggered) |
| **M7** | jadx CFG obfuscation cost (P1 criterion 4) | **Pass**: DEX basic blocks 2,177→3,896 (+79.0%), insns 9,678→11,995, jadx lines 6,284→7,893, jadx `if (` 230→837. | `scripts/m-acceptance.sh m7` |
| **M8** | Real-device control-flow check (second runtime) | **Pass**: the app channel on devices A/B passes with `flatprobe=ok`, `flatsem=ok`, `raw=ok` and no FATAL/`VerifyError`. | `scripts/m-acceptance.sh m8` |

**1.4.0 split**: A = G1–G31 (R1–R12 need a device); S = G28, V3, G32; B = M1–M8 (all passed on 2026-12-18; M6 published by CI). G22–G25/G27/G29 now run in `regression.sh` (CI `runtime-smoke` / `extra-checks`), and R11/R12 run in `runtime-smoke`.

**1.6.0 addendum**: A = G34–G38, G40–G43; S = G39; R13–R17 need a device (`runtime-acceptance.sh --app` / `verify-aab.sh`).

**1.7.0 addendum**: A = G44–G45; S = G46; G43 remains the 1.6/1.7 strict-gate failure row. R6 is also a `release-gate` dependency (`r6-probe`).

---

## 2. Automatic check ↔ command ↔ CI

| Check | Local command | CI job |
|---|---|---|
| G1 unit tests | `./gradlew :plugin:test :resource-keep:test` | `unit` |
| G2 AGP E2E probes | `regression.sh` (no `--fast`) | `feature-probe-gate`, `feature-probe-gate-agp802` |
| G3–G16 artifact assertions | `./scripts/regression.sh` | `runtime-smoke` |
| G17–G19 host consumption | `./scripts/regression.sh --consumer` | `runtime-smoke` |
| G10 AAB round-trip | `./scripts/regression.sh --aab` | `extra-checks` |
| G20 mutation check | `./scripts/mutation-check.sh` | `mutation-check` |
| G21 upgrade continuity | `./scripts/upgrade-continuity.sh` | `extra-checks` |
| R1–R6 app runtime | F19 probe | `runtime-smoke` |
| R7–R9 AAR runtime | `runtime-acceptance.sh` | `runtime-smoke` |
| V1 AGP matrix | `regression.sh --agp-matrix` | `agp-matrix` (schedule/manual + version tags; part of `release-gate`) |
| V2 release gate | — | `release-gate` (tags; includes r6-probe, full-feature-probe, extra-checks, agp-matrix) |
| G22–G25/G27/G29 1.4 build assertions | `./scripts/regression.sh` (`3b/6` step) | `runtime-smoke` / `extra-checks` |
| G25 fd conflict | `./scripts/regression.sh` (`3b/6` step, `-PfdProbe`) | `runtime-smoke` / `extra-checks` |
| G26 Central metadata | `:plugin:publishToMavenLocal -PcentralPublish` | `publish-central` (with secrets; real upload is M6) |
| G28 startup cost | `adb shell am start -W` × N | — (local / manual judgement) |
| G29 deobfuscation cost | `./scripts/bench-control-flow.sh [--jadx]`; regression uses the dexdump metric | `runtime-smoke` / `extra-checks` |
| G30 native `.so` scan | APK/AAB transform writes `native-scan.txt` | `runtime-smoke` / `extra-checks` |
| G31 build-time integrity | APK transform writes `integrity-report.txt` | `runtime-smoke` / `extra-checks` |
| G32 ASM CFF | `./gradlew ... -Pcff`; `regression.sh` asserts methods and per-method blocks | `runtime-smoke` / `extra-checks` |
| R11–R12 control flow / raw on device | `./scripts/runtime-acceptance.sh --app --keep` | `runtime-smoke` (API 30/36 emulator) |
| G34/G37/G38/G40/G42 1.6 build assertions | sample build logs/reports; `./gradlew :plugin:test`; AGP matrix; `verify-aab.sh`; AAR/JAR regression | `runtime-smoke` / `extra-checks` |
| G35 publish scan | `./gradlew :plugin:verifyPublishArtifacts` | prerequisite of `publish` |
| G36/G39/G41 1.6 unit/task | `./gradlew :plugin:test`; `./gradlew :app:retrace<Variant>DexStackTrace` | `unit` / local |
| R13–R17 1.6 device | `./scripts/runtime-acceptance.sh --app --keep` / `./scripts/verify-aab.sh` | `runtime-smoke` (push/PR api36; tag/nightly 30+36) |
| F16/F17/F19 1.6 assertions | `MOLT_FEATURE_PROBE=... ./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=...` | `feature-probe-gate` / `runtime-smoke` |
| R17 AAB runtime | `./scripts/verify-aab.sh` (with a device) | `runtime-smoke` |
| G43 real string-gate failure | `./scripts/regression.sh --fast` (`-PleakProbe` / `-PleakGateEmpty`) | `runtime-smoke` / `extra-checks` |
| G44 R6 | `./gradlew :plugin:moltObfuscateAgpCompatR6Test -PtestAgp=9.1.1 -PtestGradle=9.3.1 --no-daemon`; `./tools/agp-compat.sh` | `r6-probe` / `agp-matrix` |
| G45/G46 full-feature / DEX flatten | F22/F23; `./tools/feature-probe.sh`; `scripts/flatten-stress.sh` | `full-feature-probe` (tag) / feature-probe nightly |
| M1–M8 external-project / real-device items | `scripts/m-acceptance.sh all` (caller supplies project and devices) | — (local; default CI does not cover) |

---

## 3. Suggested pre-release sequence (1.7.0)

```bash
# 0) unit suite
./gradlew :plugin:test :resource-keep:test

# 1) build-time, full
./scripts/regression.sh --consumer --aab
./scripts/upgrade-continuity.sh
./scripts/mutation-check.sh

# 2) feature-gate and full-feature rows
FEATURE_PROBE_TIER=gate ./tools/feature-probe.sh
./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F22-full-feature-apk -PtestAgp=8.13.2 -PtestGradle=8.13 --no-daemon
./gradlew :plugin:moltObfuscateFeatureProbeTest -PmoltFeature=F23-full-feature-aab -PtestAgp=8.13.2 -PtestGradle=8.13 --no-daemon

# 3) cross-AGP (recommended for minor/major releases)
./scripts/regression.sh --agp-matrix
./tools/agp-compat.sh
./gradlew :plugin:moltObfuscateAgpCompatR6Test -PtestAgp=9.1.1 -PtestGradle=9.3.1 --no-daemon

# 4) runtime (with a device, otherwise leave it to CI)
./scripts/regression.sh --consumer --runtime
./scripts/runtime-acceptance.sh --release

# 5) external-project M1–M8 (§1.5; environment variables come from the caller; no real project name in the repo)
# 6) tag and wait for release-gate
git tag 1.7.0 && git push origin 1.7.0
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
| Does passing on the emulator imply real-device safety? | Only that no API is hard-coded; **not** vendor-ROM compatibility (M4 external-project/real-device item) |
| Does passing on the sample imply my project works? | No, the sample only covers shapes (M3 still needs the external-project retest) |
| How do we know assertions can fail? | G20 mutation check; only a gate dependency makes it continuous |

---

## 6. Device verification record

| Field | Device A | Device B (M4: non-stock ROM) |
|---|---|---|
| Date | 2026-11-29 | 2026-11-29 |
| Device | Pixel 4 | OnePlus |
| OS | Android 13 (API 33), Google stock | Android 16 (API 36), non-stock ROM |
| Command | `./scripts/regression.sh --fast --runtime` | same |
| Result | 23 passed · 0 failed | 23 passed · 0 failed |

| Phase | Pixel 4 / Android 13 | OnePlus / Android 16 |
|---|---|---|
| app channel: reflection (`Class.forName` + `invoke`) | ✅ | ✅ |
| app channel: ServiceLoader (`META-INF/services`) | ✅ | ✅ |
| AAR channel debug: keep resource / renamed component / provider init | ✅ | ✅ |
| AAR channel release: same three with host R8 + consumer rules | ✅ | ✅ |
| Regression summary | 23 passed · 0 failed | 23 passed · 0 failed |
| Unit tests | 529 · 0 failed · 16 skipped | same (device independent) |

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

**Finding 2 (historical; later builds pass)**: the release build previously failed in `moltObfuscateTransformApk*`:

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

### Full-feature re-run on 2026-12-16 (historical; latest in §6.5)

On the same real project, with `-PmoltFullValidation=true`, a `googleRelease` APK and AAB were built and launched on Pixel 4 (Android 13/API 33) and OnePlus (Android 16/API 36, non-stock ROM):

| Item | Result |
|---|---|
| Build | APK + AAB both succeed; AAB was converted with bundletool and the universal APK launched on Pixel 4 |
| Enabled features | `dexControlFlow`, `cff`, `obfuscateAttrNames`, per-site, res/raw encryption, PNG/JPEG compression, image noise, Junk Activity + Manifest merge, plus existing stringEncrypt/assetsEncrypt/assetsProtect/resource obfuscation/component renaming/keep verification/Baseline sync |
| Build metrics | CFF 500 methods (5043 candidates, default cap); per-site 9; Junk Activity 5; 2231 attrs renamed; 73 keep checks; image anti-detect 1488/1488 |
| Backend integration | Crashlytics upload task uses the merged `molt-mapping.txt` (`mergedMappingFile` wired); Baseline Profile `.prof/.profm` are rewritten in both APK and AAB |
| Launch | Both devices start with no FATAL/`VerifyError`; the AAB universal APK starts on Pixel 4 |
| Remaining edges | dynamic `getIdentifier`: 57 scanned, 36 kept, 21 unresolved; 1 `openRawResource(int, TypedValue)` call not rewritten while 1 raw file is encrypted; string self-check 141 remnants and 3 ConstantValue entries still in `static_values` (default `warn`); CFF capped at the default 500 |

**Conclusion**: the 1.6.0 full-feature real-project build/startup path passes; remaining edges still need targeted business-path tests and are not claimed as guaranteed runtime behaviour.

> 1.7.0 P0-2 follow-up (2026-12-17): the typed raw call is now rewritten to a RawAssets overload, and the 21 unresolved `getIdentifier` names are classified (12 platform / 9 third-party / 0 app-owned) with full logs. The real project's two-arg call site is inside a generic image library and is not reached by the current business paths; the equivalent helper is covered by the sample device fixture. See the P0-2 item in [ROADMAP](ROADMAP.md) and the [1.7.0 release notes](releases/1.7.0.md).

---

## 6.2 Baseline Profile measurement (M1, 2026-11-30)

| Item | Value |
|---|---|
| Device | OnePlus, Android 16 (API 36) |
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

**History (2026-12-16)**: the measurements above remained the 2026-11-30 data; that round confirmed that the APK/AAB baseline `.prof/.profm` were rewritten and retained in the final artifacts.

**Automated retest (2026-12-18, device A, Android 13 / API 33)**: `scripts/m-acceptance.sh m1` remeasured the full-feature Molt build with 10 starts per state. The latest complete `all` run got **verify 759.5 → speed-profile 736.0 ms (−3.09%)**, full-AOT `speed` 688.0 ms; a reinstall separately gave 786→768 ms (−2.29%); both APK/AAB contain baseline `.prof/.profm` (2/2 APKs). This round measured the three compilation states of one Molt full-feature build only; the no-Molt comparator was not rebuilt. Repeated readings on the same device and build that day ranged widely (−20.16%, −17.84%, −2.82%, −2.29%, and one reverse 700→760 ms), consistent with caveat 4 above: this app's startup time is noisy. Do not treat one percentage as a stable gain.

---

## 6.3 Crashlytics upload measurement (M2, 2026-11-30)

| Item | Value (redacted) |
|---|---|
| Build | real project, release variant, with molt; `uploadCrashlyticsMappingFile` ran normally |
| Mapping uploaded | `app/build/outputs/mapping/<variant>/molt-mapping.txt` (~246 MB, molt renames + line info) |
| Trigger | `recordException(new Throwable("API 错误测试"))` inside the host Activity's `onCreate` (**non-fatal**) |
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

**Automated retest (2026-12-18, M2)**: the M3 build log shows `uploadCrashlyticsMappingFile*` ran after `moltObfuscateMergeMapping*` and `molt-mapping.txt` exists (259,339,180 B). The Firebase Console was not reopened this round; console deobfuscation remains the 2026-12-16 record above.

---

## 6.4 S-class retest of G28/G32 (2026-12-16, Pixel 4)

Code version: `f8d5aaa` (1.6.0 sample). Device: Pixel 4, Android 13 / API 33.
Build command: `./gradlew -p sample :app:moltObfuscateTransformApkGoogleRelease --rerun-tasks --no-build-cache`, with default, `-PnoControlFlow`, and `-Pcff`.

### G28 control-flow startup

Each configuration was `am force-stop`-ed and launched with `am start -W`; seven `TotalTime` samples:

| Configuration | Seven samples (ms) | Median |
|---|---|---:|
| Control flow off (`-PnoControlFlow`) | 340, 264, 232, 237, 226, 236, 216 | 236 |
| Control flow on (default) | 284, 255, 218, 213, 233, 225, 223 | 225 |

On vs off: **−4.66%**, within the ≤5% regression threshold. **Verdict: pass.**

### G32 ASM CFF

The `-Pcff` build log: `CFF 平坦化方法数=6（候选=8 跳过循环=0 不支持=0 指令超限=0 块超限=0 分析失败=0 栈非空=0 其他=2 output=classes.jar）`.

Default (dexControlFlow on, CFF off) and `-Pcff` were each restarted and sampled five times:

| Metric | Default median | `-Pcff` median | Ratio |
|---|---:|---:|---:|
| `cffbench` (compute+clamp, 2M calls) | 17 ms (30,14,17,16,18) | 27 ms (30,27,23,23,27) | **1.59×** |
| `cffsums` (sum, 200k calls) | 4 ms (13,4,4,4,4) | 13 ms (14,14,13,11,13) | **3.25×** |

- Fixed-loop accumulators match in both runs (`acc=8687500` / `-100000`); the log contains `cff=` / `cffsum=`; no `FATAL` / `VerifyError`.
- Compared with the G32-row historical record (`12→23ms`, about 1.9×; `3→14ms`, about 4.7×), absolute baselines differ, while the relative CFF overhead is lower than the historical values.
- **Verdict: semantic correctness passes; the performance item is recorded as the 2026-12-16 measurement. It does not strictly reproduce the historical absolute numbers and awaits S-class threshold confirmation (or a later quiet retest).**

> 1.7.0 P0-3 follow-up (2026-12-17): CFF now chooses classes deterministically (user priority classes/packages → loop-bearing → top-level → nested → generated; generated junk/fog/fogassets packages excluded), counts untried candidates at the method cap, and falls back to the original method for local-type conflicts (128 in the real run) or BasicVerifier failures. The final full-feature run flattened 500 methods including 93 loop-bearing methods with no R8 stack-map rejection. CFF-off vs CFF-on cold-start medians were 957ms → 958ms; a 1000-method trial reached 175 loop methods but measured 1144ms, so the default stays 500. Details: [ROADMAP](ROADMAP.md) and the [1.7.0 release notes](releases/1.7.0.md).

> 1.7.0 P0-4 follow-up (2026-12-17): the R6 probes run as `moltObfuscateAgpCompatR6Test` on AGP 9.1.1 (CI `r6-probe`, required by `release-gate`; the local AGP matrix adds an R6 column for AGP 9.1+). AAR `-applymapping` survives AGP 9.1 default `repackageclasses` for a consumer app, and `optimizedResourceShrinking` builds with APK resource-table/name rewriting. See [ROADMAP](ROADMAP.md) and the [1.7.0 release notes](releases/1.7.0.md).


## 6.5 Automated class-B retest on an external project (2026-12-18)

After Molt 1.7.0 was applied to a real external multi-module Android project (AGP 9.3.1 / Gradle 9.5,
NDK, flavors, Baseline Profile, Crashlytics), a `googleRelease` APK and AAB were built with
`-PmoltFullValidation=true -Pmolt.dexControlFlow.flatten=true`, then retested with
`scripts/m-acceptance.sh`. Its summary contains only A/B labels, API levels and numbers; raw
command logs stay in the local output directory and are not committed. Devices are labelled only
A (Android 13 / API 33) and B (Android 16 / API 36, non-stock ROM).

| Item | 2026-12-18 result |
|---|---|
| M3 build | APK 92,349,516 B, AAB 95,781,751 B, `BUILD SUCCESSFUL`; `moltObfuscateTransformApk/Bundle` and APK/AAB keep verification passed; `verifyProfilePackaging` confirmed 2/2 APKs contain baseline `.prof/.profm`. CFF 500, per-site 9, string source residuals 0, `getIdentifier` 57 scanned / 36 kept / 21 unresolved, images 1488/1488, keep 73. |
| M1 | Same build, 10 starts per state: verify 759.5 → speed-profile 736.0 ms (−3.09%), speed 688.0 ms; other same-day readings were −20.16% / −17.84% / −2.82% / −2.29% and one was reverse. The gain is unstable; see §6.2. |
| M4 / M5 | Both devices installed and cold-started the external-project APK, process alive, no FATAL/`VerifyError`; device B passed the app, AAR debug, AAR release and JAR channels; device A did a real home → category interaction. |
| M8 | `runtime-acceptance.sh --app` passed on devices A/B: `flatprobe=ok`, `flatsem=ok`, `raw=ok`, no FATAL/`VerifyError`. |
| M2 | Build log: Crashlytics mapping upload ran after merged mapping; `molt-mapping.txt` exists. Console readback was not reopened; it remains §6.3. |
| M7 | See §1.5: DEX blocks 2,177→3,896, jadx `if (` 230→837 (2026-12-18). |
| M6 | Passed (CI): the tag `1.7.0`-triggered Publish workflow succeeded; 1.7.0 artifacts are accessible on Maven Central and the Plugin Portal. |

**Automation entry**: `scripts/m-acceptance.sh` (`all` = M1–M5, M7, M8; M6 is verified by the tag-triggered CI publish workflow; missing local keys are expected).
The caller supplies `MOLT_M_PROJECT`, `MOLT_M_VARIANT`, `MOLT_M_GRADLE_ARGS`, `MOLT_M_APK`, `MOLT_M_AAB`,
`MOLT_M_MAPPING` and `MOLT_M_DEVICE_A/B` locally (`--help` has the full list; `MOLT_M_SKIP_BUILD=1` reuses
an existing build); these values are not written into committed docs. Output carries only A/B labels,
API levels and numbers; the repository stores no real project identifiers or credentials.

## 7. Capability verification coverage (2026-12-15 snapshot)

> 2026-12-15 snapshot. Snapshot totals: **454 tests, 0 failures (14 skipped)** (default AGP 8.13.2 / Gradle 8.13 matrix). Current suite totals are in §6.4 and the release notes; 1.6.0 acceptance entries are in §1.3.1, and current 1.7.0 additions (G43–G46 / R6) are in §1.3.2.

### 7.1 Capability × test coverage

| Capability | App-side coverage | Library-side coverage | Gaps |
|------------|-------------------|-----------------------|------|
| Junk Code | `JunkCodeGeneratorTest`, `JunkConfigResolverTest`, `JunkManifestMergerTest`; feature probe F04 | `smoke_libraryAarTransformAgainstConfiguredAgp` asserts classes.jar contains `shell/junk/` | none |
| Resource overlay | `ResourceObfuscatorTest`, `ImageMetadataAntiDetectProcessorTest`, `ResDirOverlayCacheTest`, etc.; F01–F04 | the smoke test asserts `:library:moltObfuscateResourcesRelease` executes; demo produces overlay cache | none |
| Resource table/name obfuscation | `ApkResourceTableRewriterTest`, `ResourcesObfuscatorLifecycleTest`; F05–F08 | `AarResourceRenamerTest` + `smoke_libraryAarResourceNameObfuscation` (keep-resource preservation, mapping publication) | none |
| Component class rename | `ComponentScannerTest`, `RenameMappingTest`, `DexBinaryPatchWriterTest`; F09 | `AarClassRenamerTest` + `smoke_libraryAarTransformAgainstConfiguredAgp` (Manifest + classes.jar + mapping) | none |
| View class rename | `ViewClassScannerTest`, `TextXmlViewClassReplacerTest`; F09 | added smoke assertion: layout XML references and classes.jar entries for custom Views renamed, view-mapping generated | none |
| String encryption | `StringEncryptorTest`; F16 / F17 | `AarClassTransformVisitorsTest` (ciphertext restores) + `smoke_libraryAarStringEncryptionAndPerturb` | none |
| Control-flow perturbation | `DexPerturberTest`; F21 | unit test + added smoke assertion that AAR class gets nop injection | none (historical; the 1.7.0 removal is covered by P1-4) |
| assets perturbation | `AssetsProtectionEngineTest` | added `smoke_libraryAarAssetsEncryptCallSiteRewrite` asserts fake txt entry injection | none |
| assets encryption | `AssetsEncryptTest`; F20 | `AarAssetsCallSiteVisitor` unit test + smoke (plaintext disappears, call site becomes FogAssets.open) | none |
| Mapping composition | `MappingMergerTest`, `R8MappingAliasExpanderTest`; F00 | smoke asserts mapping exists only in build output and no `META-INF/molt/` inside the AAR; demo measured | none |
| Baseline Profile | `MoltObfuscateBaselineProfileSyncTest`, `ZipArtProfilePatcherTest`; F13 | not applicable (host app produces it) | N/A |
| Keep verification | `ApkResourceKeepVerifierTest`, `AabResourceKeepVerifierTest`, `MoltObfuscateArtifactVerifyTest`; F11 / F12 | `AarResourceKeepVerifierTest` + smoke with `verifyAarKeep` enabled | none |
| Incremental/cache | Gradle up-to-date coverage | `smoke_libraryAarTransformIsCacheable` (second build UP-TO-DATE / FROM-CACHE) | none |
| app+library in one build | — | `smoke_libraryAndAppBothApplyMoltPlugin`, `smoke_appBuildDoesNotTriggerLibraryAarTransform` (APK/AAB) | none |
| Runtime name-lookup retention (1.6/1.7 P0-2) | `RuntimeLookupResourceScannerTest` (8); sample `lookup=ok`/`lookupfull=ok`; AGP matrix builds | AAB scan (`base/dex` + `base/resources.pb`) | Real project full-feature: 57 names, 36 retained; 21 unresolved classified as 12 platform / 9 third-party / 0 app-owned; TypedValue raw helper run on the sample device (`rawtyped=ok`) |
| String-cipher algorithm (1.6) | `StringFogStrengthTest` (ChaCha20, tamper, wrong key); device `fogbench` | AAR uses the same engine | — |
| ConstantValue channel (1.6) | `StaticConstantRuntimeTest`; device `const=ok` | AAR `visitField` channel | Proportion of `static final String` in the real project not measured |
| String self-check gate (1.6/1.7 P0-1) | `StringLeakGateTest`, `ClassStringLeakGateTest`, source-residual ownership/manifest parser and `ClassStringConstantsTest`; sample annotation residual (`-PleakProbe`) + empty manifest (`-PleakGateEmpty`) regressions cover fail/warn/off; AAB report asserted by `verify-aab.sh`; AAR/JAR class-file reports and evidence reuse; legacy `molt.failOnConstantValueLeak` equals fail; all F rows assert gate reports | AAR/JAR class-file scanning retains existing semantics | Real project full-feature AAB: `inScopeLeaked=0`, `constantValueStillInStaticValues=0`; Pixel 4 universal install/ART verify/home launch pass; one `hello` residual in the AAR sample; annotation/metadata values require `keepStrings` |
| String-key model (1.6) | `StringFogStrengthTest` (per-class, per-site, no embedded key); `StringEncryptorTest`; `AarClassTransformVisitorsTest` (per-site); sample `PerSiteFixture` + device `perseite=ok`; `-PnoSampleKey` regression for the unset warning | AAR `LibraryEncryptProbe` reflection; JVM `JarStringEncryptTest` | Key extraction remains a known boundary |
| Output DEX structure verification (1.6) | `DexStructureVerifierTest` (4); sample build log; AGP matrix per-row log assertion | — | Does not cover ART type verification (see RESEARCH) |
| retrace tasks (1.6) | `regression.sh`: app `sample/retrace-probe.txt` asserts inlined frames; AAR `sample/library-retrace-probe.txt` asserts a→readStyleable | AAR via `retraceReleaseAarStackTrace` | JAR has no R8 mapping (not applicable) |
| Publish-artifact sensitive scan (1.6) | `verifyPublishArtifacts` + `scripts/scan_publish_artifacts.py` (injected-token test FAILED) | — | Real identifiers must be injected externally to validate |
| Feature probe F rows (1.6) | F16/F17 assert APK/AAB dex has no `feature-probe-constant-24680` / `feature-per-site-probe-value`; F19 device asserts `const=ok`, `perseite=ok`; all F rows except assets-encrypt/dex-perturb assert gate reports exist and are not FAIL | F17 asserts through AAB | F11/F12 keep-verify still affected by the existing layout assertion issue (unrelated to 1.6, pending investigation) |
| AGP matrix 1.6 smoke (1.6) | `smoke_1_6StringEncryptionAgainstConfiguredAgp`: 4-row CI matrix + 18-row matrix all pass (18/18 runs only the 1.6 probe); asserts perSite, gate report PASS, DEX structure verification log | — | The other five probes of the 18-row matrix remain historical baseline and were not re-run this round |
| AAB 1.6 assertions (1.6) | `verify-aab.sh` asserts report PASS and ConstantValue/per-site plaintext absence; with a device install universal APK and run `const/lookup/perseite/fogbench` (R17) | AAB round trip via bundletool | CI extra-checks skip R17 when no device; `runtime-smoke` has run |
| AAR 1.6 fixture (1.6) | `LibraryEncryptProbe` + JVM reflection reads per-site/ConstantValue/LDC; classes.jar plaintext gone | AAR package (merge) | No runtime host assertion for AAR |
| JAR per-site (1.6) | `JarStringEncryptTest.perSiteKeyGivesEachOccurrenceItsOwnCiphertextAndDecrypts`; sample/JVM fixture; deterministic `-PjvmKey` | — | No JVM runtime probe dedicated to per-site (the greeting path covers it) |

### 7.2 Three-layer verification commands

#### Layer 1: unit + TestKit integration (required on PR)

```bash
./gradlew :plugin:test
```

Covers 454 tests: engine unit tests + library AAR end-to-end smoke + app/library same-build behavior regression.

#### Layer 2: app regression (feature probe / E2E)

```bash
# APK/AAB transform E2E (switch must be explicitly enabled)
RUN_SHELL_TRANSFORM_E2E=1 ./gradlew :plugin:test

# feature probe matrix (gate tier is required on PR)
FEATURE_PROBE_TIER=gate ./gradlew :plugin:moltObfuscateFeatureProbeMatrix

# across AGP versions
./gradlew :plugin:test -PtestAgp=8.0.2 -PtestGradle=8.0
./gradlew :plugin:test -PtestAgp=9.3.1 -PtestGradle=9.5.0
```

App-side feature points F00–F21 are defined row by row in `tools/feature-probe-matrix.txt`; the gate tier covers baseline, overlay-rename, arsc-apk/aab, rename-apk and string-fog-assets, while nightly covers the rest. 1.6.0 added no F rows: its assertions live in unit tests plus `runtime-acceptance.sh --app` (const/lookup/fogbench/flatsem), see ACCEPTANCE §1.3.1.

#### Layer 3: library acceptance (independent AAR delivery)

```bash
# specific library end-to-end cases
./gradlew :plugin:test --tests "io.github.amsonix.molt.AgpCompatibilityTest.smoke_library*"

# cross-version acceptance (sample is AGP 8.0.2)
./gradlew :plugin:test --tests "io.github.amsonix.molt.AgpCompatibilityTest.smoke_libraryAarTransformAgainstConfiguredAgp" -PtestAgp=8.0.2 -PtestGradle=8.0
./gradlew :plugin:test --tests "io.github.amsonix.molt.AgpCompatibilityTest.smoke_libraryAarTransformAgainstConfiguredAgp" -PtestAgp=9.3.1 -PtestGradle=9.5.0

# real demo (sample, AGP 8.0.2)
./gradlew :plugin:publishToMavenLocal
# after enabling molt in sample/library/build.gradle:
./gradlew -p sample :library:assembleRelease
```

Demo acceptance artifacts:

- `sample/library/build/outputs/aar/library-release.aar`
- `sample/library/build/molt/release/aar-mapping/` (component/view/resource/mapping)
- no mapping / seed metadata inside the AAR (prevents reverse-engineering leakage)

### 7.3 Boundaries that have already been tested (do not misread)

- `./gradlew :app:assembleRelease` / `:app:bundleRelease` **do not** trigger the library AAR transform (measured on AGP 8.0.2 / 8.13.2 / 9.3.1); the library's compile-time tasks still run.
- Therefore library AAR protection only takes effect when the library AAR is built explicitly (`:library:assembleRelease` / `bundleReleaseAar` / publishing).
- On the library side, `componentRename` / `viewRename` / `renameResourceNames` / `stringEncrypt` / `assetsEncrypt` are off by default and must be explicitly enabled for acceptance.
