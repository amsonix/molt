# Changelog

## 1.8.0 (unreleased)

### Added

- **class CFF now flattens try/catch methods.** Three defects were fixed: frames were
  computed before line numbers were stripped (shifted indices), blocks ending on a
  non-empty operand stack were routed through the dispatcher, and try-range boundaries
  were dispatch targets although they are not real entries. Dispatch is now limited to
  empty-stack entries, direct fallthrough is kept when the successor carries operands,
  and a method whose frames still cannot be computed is reverted (the whole class is
  re-framed as a last resort). The sample flattens 8 methods (was 6) with zero frame
  failures, its try/catch probes return the expected values on a Pixel 4 and all-class
  ART verification passes.

- **String-concat helpers are kept and uniquely named.** R8 could inline a caller into
  another class and then drop the private synthetic `$$molt_concat_N` helper, leaving the
  inlined copy with a dangling reference: entering the member-points page crashed with
  `NoSuchMethodError: No static method $$molt_concat_0(...) in class L...;`. Helper names now
  include a class-derived salt, and the generated keep rules pin
  `static synthetic java.lang.String $$molt_concat_*(...)`. A static scan of the rebuilt
  artifact finds 2,626 helpers, 2,576 call sites and zero dangling references (the old
  artifact shows the three dangling `q3b.$$molt_concat_0` references).
- **XOR-shared DEX dispatcher state.** The switch dispatcher keeps the block id split across
  two registers and selects on `state ^ share`, so no single register holds the id. Each
  branch edge writes both shares, every region entry starts with the xor, and the default
  self-loop re-enters at the switch. It needs the second register, so the single-register
  path is unchanged. Sample: successes unchanged (20), partitioned 6 → 4, DEX +776 B,
  APK unchanged, size budget passes, and the Pixel 4 runs it with `flatprobe=ok`,
  `flatsem=ok`, stress `run=ok` and a successful all-class ART verification.

- **FLT opaque predicates allocate their scratch registers from liveness.** The nine
  registers FLT needs (four wide pairs plus the compare result, all within v0-v15 because
  its operations are `12x`) are now taken from registers dead after the anchor, so the
  method no longer has to be widened when enough dead registers exist. Widening remains
  the fallback. FLT is still opt-in (`predicateTier = "flt"`): making it the default needs
  size/startup measurements and device verification.
- **R8 keep-rule feedback loop.** The APK/AAB transforms read R8's merged
  `configuration.txt` next to the mapping file and report overly broad keep rules
  (wildcard class specs, `-dont*` globals, `-keepattributes *`) with their source
  section. `-Pmolt.r8ConfigAnalysis.fail=true` turns high-severity findings into a build
  failure; the default only logs.
- **Multi-region DEX dispatcher.** A dispatch group with at least four targets is split
  into two switch regions, so one region entry no longer fans in from every block of the
  group. Falsifiable metric: the largest region has at most `ceil(N/2)` targets. On the
  sample, flatten successes are unchanged (20), DEX grows by 208 B (+0.17%, inside the +3%
  budget), the APK size is unchanged, and the rebuilt sample passes Pixel 4 all-class ART
  verification.
- **Per-target dispatch regions recover type conflicts.** When a dispatcher candidate is
  rejected only because a read merges register types, the flattener retries with one switch
  region per target (bounded to eight targets); each region entry then keeps exactly that
  target's original predecessor set. On the real project this gives 92,343 flattened methods (+81)
  and moves 16,421 methods from the weaker partitioned fallback to the shared dispatcher;
  the APK grows by 49 KB and the build passes Pixel 4 all-class ART verification.
- **DEX flatten widening can insert above the 4-bit register space.** When the bottom
  shift would push a `12x`/`11n`/`22c`/`22t`/`35c`/`45cc` operand past v15, the flattener
  searches upward from the highest narrow operand for a safe insertion point (bounded by
  the parameter start) and verifies the candidate against a per-register mapping instead
  of one offset. Register ranges and wide halves may not be split. The switch-only
  lowering uses the same search, capped at temp base v14 because its `if-eq` chain is
  `22t`. Sample release on a Pixel 4 (API 33): every acceptance/stress probe passed,
  `cmd package compile -m verify -f` succeeded, and logcat had no FATAL/VerifyError.
- **L2 arithmetic replacement covers every `/2addr` arithmetic form** (each has an
  equivalent 23x encoding) and splits `add-int`/`sub-int` whose destination is also the
  first source by reusing a liveness-dead scratch register. The new
  `DexRegisterLiveness` analysis is conservative: it marks a wide value's high half and
  exception-handler reads live, so it can only miss a scratch opportunity, never reuse a
  live register.
- **CFF reference-conflict guard.** CFF tracks which concrete reference types can be
  stored into each local slot through the ASM source graph and skips flattening when one
  slot may hold different reference types; this is the shape behind the device
  `VerifyError` that kept try/catch flattening disabled.
- **`DexFamilyAnalysis` (foundation, not wired into admission).** A family-level forward
  analysis that corrects dexlib2's INTEGER inference for float field/array reads and
  propagates the correction through moves, `move-result` and merges. It also tracks the
  concrete reference descriptors reaching each register and flags an `invoke-*` receiver
  when a merged type is provably not assignable to the invoked class. Relaxing a
  conservative guard with it still requires all-class ART verification.
- **Precise family guard for DEX flatten.** When `DexFamilyAnalysis` proves that no read
  of the flattened candidate can merge different register families, the coarse
  base-level family guard is skipped (the constant-precision and reference guards stay).
  On the real project this recovered 601 methods (91,663 → 92,264 flattened, family-mix
  1,849 → 1,109); the APK installs and runs on a Pixel 4 with no VerifyError or
  rejected class and passes all-class ART verification.
- **Float-use admission matches ART's rule.** ART accepts FLOAT or any constant kind at a
  float use (`IsFloatTypes = kFloat || IsConstant`) and rejects a non-constant INTEGER.
  `DexFamilyAnalysis` keeps merged constants as `CONST_ANY` (ART's merge of different
  constants stays a constant kind), and the verifier now skips a candidate whose float
  uses can still see a non-constant integer. the real project flattens 92,262 methods (2 fewer
  than the baseline); the build starts cleanly on a Pixel 4 and passes all-class ART
  verification.
- **Reference-receiver admission was measured and is disabled.** Using `DexFamilyAnalysis`
  to reject a flattened candidate whose merged `invoke-*` receiver is provably not
  assignable to the invoked class was tested on a the real project release build (9 dex files): it
  rejected 13,393 candidates. Without it 91,665 methods flattened versus 81,411 with it, and the APK built
  without the check passed Pixel 4 all-class ART verification. ART therefore accepts those
  merges, so the rule is not wired into admission until the model matches ART's merge
  semantics more closely. `DexFamilyAnalysis` and its tests are kept as the foundation.
- **Line-coverage gate**: `:plugin:jacocoTestCoverageVerification` enforces a 55% line floor
  (measured 57.63% on 2026-12-18) and runs in `regression.sh` next to the unit tests.
  `:plugin:jacocoTestReport` writes the XML/HTML report.
- **Artifact size budget gate**: `scripts/artifact_budget.py` measures the sample APK and its
  uncompressed DEX bytes and fails regression when either grows more than 3% over
  `scripts/artifact-budget.json`. `--update` is the explicit refresh path and the tool has a
  `--self-test`.
- **DEX flatten state keys are randomized.** Dispatcher keys are now seeded, distinct random
  15-bit values instead of a permutation of `0..n-1` (15 bits keeps every key in a `const/16`),
  and each switch payload is preceded by 0–2 deterministic NOPs. Semantics are unchanged; the
  off/on benchmark and device runtime still pass.
- **Flatten failure-corpus report**: `scripts/flatten_report.py` aggregates the DEX flatten
  attempted/success/skipped/failed buckets from build logs and asserts that success plus the
  buckets equals attempted. It has an embedded `--self-test`; the first D18 snapshot is recorded
  in `docs/design/DEX-FLATTEN*.md`.
- **`cff` now flattens `switch` methods.** Case/default exits are rewritten to trampolines
  that re-enter the dispatcher, so ASM relocates the payload with the switch instruction.
  Try/catch flattening was implemented but a real-device `VerifyError` appeared in a
  full-feature build, so it stays conservatively skipped (`unsupported`) until the exception
  edges are proven safe. `fill-array-data` is not representable in the ASM tree API.
- **L1 opaque predicates now use an equivalent alias path instead of a dead branch.**
  After `if-eqz`, the fall-through goes through a reachable alias block that writes the same
  value before joining, instead of `const/16 v,1; goto`. Constant propagation can still see
  through it; the DSE benefit is unverified. The sample CFG block delta grows from +1,146 to
  +1,719 (+79.0% versus control flow off).
### Fixed

- **FLT builds crashed because widening dropped the exception table.**
  `DexRegisterRemapper.widen` shifts registers without rebuilding try/catch
  entries, so an FLT build lost protobuf `UnsafeUtil`'s catch-all; the expected
  `NoSuchMethodException` for a missing hidden platform method then escaped into
  `<clinit>` and killed the app (no `VerifyError`). The FLT path no longer widens
  methods that have try blocks. After the fix the FLT build starts on a Pixel 4
  (process alive, 0 FATAL, 0 VerifyError, launch about 1.0 s).


- **FLT is now the default L1 predicate.** Device A/B (same source, fixed string key):
  APK 94,474,801 → 94,589,489 B (+0.12%) and cold-start median 779 → 786 ms (+0.9%, gate is
  5%). The FLT build starts on a Pixel 4 with no FATAL and no VerifyError. Set
  `predicateTier = "xorShare"` for the cheaper legacy predicate.


## 1.7.0

### Breaking

- **`dexPerturb` implementation removed.** The deprecated `dexPerturb { enabled; intensity }`
  DSL switches remain for compatibility and warn when enabled, but no longer inject instructions
  and leave artifacts unchanged. Use `dexControlFlow` for actual control-flow protection.

### Added

- **DEX flatten is now exposed through the DSL**: `dexControlFlow { enabled.set(true); flatten.set(true) }`.
  It remains opt-in and defaults to false; the internal `-Pmolt.dexControlFlow.flatten=true`
  switch is retained as an explicit CI override. Sample builds using either path produce the
  same flattening results.
- **DEX flatten stress corpus**: the sample now includes `StressProbe` (24 typed/wide/reference/
  switch/throw/try-catch results) and `scripts/flatten-stress.sh` compares off/on builds on a
  device. Refusal tests cover too-large, too-many-blocks and invalid-register paths.
- **DEX flatten coverage and safety.** The opt-in post-R8 flattener supports plain `throw`,
  try/catch (preserving handlers), monitor, packed/sparse switch with direct case edges and
  switch-only lowering, fill-array-data, Android framework/basic class resolution, and
  successor-set partitioned dispatch. Verified full-feature builds flatten 91,579 methods
  (45,672 shared + 45,907 partitioned) and pass all-class ART verification; admission remains
  conservative, with `type-conflict` and `invalid-register` methods skipped and reported.
- **DEX flatten dispatcher switches to packed/sparse switches.** Each dispatcher group picks
  packed or sparse by payload cost and uses an explicit self-loop default; a switch candidate
  rejected by the ART type verifier is retried with the legacy if-chain shape before the whole
  method falls back. On the real project this keeps shared coverage unchanged and lifts
  partitioned coverage to 37,642 (83,249 total), while the sample and ART/runtime checks stay green.
- **DEX flatten state IDs and debug info.** Block states are a per-method seeded permutation
  used by branch state assignments and switch payloads; `DexRegisterRemapper.widen` now copies
  line numbers and local-variable debug items and shifts local registers by the widening delta.
  A missing debug copy previously caused widened methods to lose line numbers.
- **DEX flatten switch register allocation.** A packed/sparse switch dispatcher only needs the
  state register; the second register is reserved for the if-chain fallback. When a method has
  exactly one free register, that register is now tried as the switch state before widening; the
  if-chain fallback still uses the widening path. This avoids unnecessary register growth for
  that shape (covered by `singleFreeRegisterUsesSwitchWithoutWidening`).
- **DEX flatten liveness-based register reuse.** When a method has no completely unused register,
  a new liveness pass can reuse an int-only local that is dead at every rewritten branch point as
  the switch state before widening; parameters, references, wide halves, float types, and precise
  boolean/byte constants are excluded, and the candidate still goes through the full type
  verifier. On the real full-feature build this recovered 75 methods (83,321 total; invalid-register
  5,848→5,773) with all type-conflict buckets unchanged; the Pixel 4 all-class ART verify and launch
  stayed green.
- **DEX flatten constant-precision recovery.** Partitioned dispatchers preserve each target's
  original predecessor set, so the guard that rejected registers mixing constant and non-constant
  definitions used as float/wide is bypassed only for that fallback; shared dispatch still enforces
  it and every per-instruction type check remains. On the real full-feature build this recovered
  8,258 methods (constant-precision 10,540→2,283), all partitioned (91,579 total); the Pixel 4
  all-class ART verify and launch stayed green.
- **String encryption source-residual gate.** `StringConcatFactory.makeConcatWithConstants`
  recipe literals and concat constants are encrypted through the normal string channel. The
  self-check manifest records pre-R8 source residuals (`resv:1` / `res:`), and APK/AAB reports
  split the counts into `inScopeLeaked`, `projectPackageLeaked`, and `externalLeaked`; only
  in-scope residuals fail `leakGate=fail`. The real full-feature AAB passed with
  `inScopeLeaked=0` and `constantValueStillInStaticValues=0`.
- **Runtime resource lookup classification and typed raw reads.** `getIdentifier` names are
  resolved against the app resource table and classified as app/platform/third-party; unresolved
  app-owned names warn with a `keep.xml` pointer instead of being blindly kept.
  `Resources.openRawResource(int, TypedValue)` is rewritten to a `RawAssets` overload that lets
  the framework fill the `TypedValue`, then returns the decrypting stream.
- **CFF method budget and safety.** The cap is filled deterministically (priority classes/packages
  → loop-bearing non-generated classes → top-level → nested → generated, with generated
  junk/fog/fogassets packages excluded), candidates not attempted because of the cap are
  reported, and methods with mixed primitive/reference local-slot kinds are skipped before
  flattening. Flattened methods are checked by ASM `BasicVerifier` with an original-method
  fallback; the default cap remains 500.

## 1.6.0

### Security

- **String-encryption key no longer ships inside the ciphertext.** The 4-char prefix is now a
  nonce (dedup marker derived from the class key + plaintext hash) instead of the per-plaintext
  key itself. Previously `d()` read the key straight out of the ciphertext, so any string could
  be decrypted offline with no other input.
- **Key model reworked (P0+P1): 128-bit master key, one key per class.** When
  `stringEncrypt.key` (or the JAR `key`) is unset, a random 128-bit master key is generated per
  build with a warning; an explicit key makes builds reproducible. Each class gets
  `classKey = SHA-256(master ‖ class)` and the master key never enters the dex; decryptor entry
  points take `(cipher, classKeyHex)`. The earlier single derived `A/B/C` arrays were removed and
  `seed` no longer determines encryption keys.
- **Ciphertext is ChaCha20 + chained diffusion.** UTF-16 code units are split into bytes and
  XORed with a ChaCha20 keystream chained as `c[i] = p[i] ^ ks[i] ^ c[i-1]`, so one flipped byte
  breaks everything after it; per-entry helper copies keep a single-entry hook at ~1/N. Measured
  single decrypt ~3.1µs on Pixel 4. Known plaintext/ciphertext pairs no longer recover the
  keystream.
- **`static final String` ConstantValue channel.** Field initial values are encrypted and restored
  in `<clinit>` (creating one when absent). The artifact self-check distinguishes this channel from
  the LDC channel and reports whether the channel ran or R8 propagated the constant; the
  pre-existing `molt.failOnConstantValueLeak=true` turns channel-level findings into build failures.
- **Self-check gate + report + evidence reuse.** `stringEncrypt.leakGate` selects `fail` / `warn`
  (default) / `off`; the report is written as `string-gate-report.txt` (AAB:
  `string-gate-report-aab.txt`) with `status=PASS|PASS_WITH_WARNINGS|FAIL`, counts and an
  `evidence` key derived from the manifest and final `classes*.dex`. Unchanged evidence skips the
  rescan; a previous FAIL is never reused. The legacy `molt.failOnConstantValueLeak=true` maps to
  `fail`. AAR and JAR artifacts get the same check over their class files
  (`string-gate-report-aar.txt` / `string-gate-report-jar.txt`; JAR option `leakGate`),
  including evidence reuse (AAR preserves the previous report across outputDir cleanup) and the
  legacy `molt.failOnConstantValueLeak=true` override.
- **Per-site key option.** `stringEncrypt.perSitePatterns` gives each matching call site its own
  KDF-derived key (same plaintext → different ciphertexts; dedup lost for those strings). Off by
  default; recommended for a small set of high-value strings only. Also exposed on the JVM/JAR
  channel as `perSitePatterns` (1.6.0).
- Honest scope documented in `CONFIG`: this defeats `strings`/grep and adds per-class isolation,
  not cryptography against a determined analyst; the per-class key constants still live in the dex.

### Changed
- **Snapshot repository configuration.** Internal snapshot publishing takes its repository base URL
  from `NEXUS_URL` (Gradle property or environment variable).
- **`dexPerturb` is legacy / deprecated (1.6).** It only injects `nop`; it changes neither control
  flow nor decompiler IR (jadx output is identical). Enabling it now logs a migration warning
  pointing at `dexControlFlow`; behaviour is kept for one release.

- **CFF dispatch state is split into two XOR shares.** A single `state` variable is exactly what
  data-flow analysis locks onto to recover a flattened CFG (CaDeCFF). The state is now stored as
  `stateA ^ stateB == blockId`, written as two shares at every transition and merged with `IXOR`
  before the dispatch switch. Costs one extra register per flattened method; `push` was extended to
  `SIPUSH` because share values exceed the `BIPUSH` range.

- **CFF no longer destroys line numbers.** Flattening used to delete every `LineNumberNode`;
  it now records each original instruction's source line first and re-emits `LineNumberNode` at
  line boundaries in the rewritten method. Combined with the `-keepattributes SourceFile,
  LineNumberTable` guidance, flattened methods stay retraceable. Measured on the sample with CFF
  enabled: 6 methods flattened, build clean, and the debug-info coverage check stays silent.

- **CFF now flattens loop-bearing methods by default** (`skipLoops` was `true`, now `false`).
  Business methods almost always contain loops, so the old default made the feature close to a
  no-op on real projects. The build lists the affected methods and warns that each loop iteration
  now crosses the dispatcher. Set `skipLoops = true` or use `excludeMethods` to opt out.
  Measured on the sample: skipped-loop candidates 3 → 0, flattened methods 5 → 6.

- **Warn when the build cannot deobfuscate crash stack traces.** AGP's default
  `proguard-android-optimize.txt` does not keep `SourceFile` / `LineNumberTable`, so R8 emits a
  `mapping.txt` whose line ranges are almost all `0:0`; retrace recovers class and method names but
  not source lines. molt now scans the produced DEX, and when under 20% of methods carry debug info
  it warns once per build with the exact fix (`-keepattributes SourceFile,LineNumberTable`).
  Measured on the sample project: warning fired at 13% coverage (575 methods / 79 with debug info);
  after adding the attribute it stayed silent and `mapping.txt` grew from 699 to 1636 line ranges.

### Fixed

- **APK `res/raw` encryption now finds kept raw resources after aapt2 path shortening.** The APK
  resource-mapping writer previously emitted `res entries path mapping` only for files selected
  by the obfuscation plan. A raw resource kept by name (for example because it is found through
  `getIdentifier`) had its `res id mapping` entry but no final-path entry, so the encryptor
  skipped the shortened file and G24/G25 failed. The writer now records the unchanged raw
  name/path together with the resource id; added a focused `ApkResourceMappingWriterTest`.

- **G32/G32b no longer select CFF classes from `mapping.txt`.** After CFF + R8 + post-R8 class
  renaming, the mapping's right-hand side may not be the final DEX descriptor, and R8 may drop
  the class's method mappings. The regression now compares the `-Pcff` and `-PcffKeep` CFG JSON
  per class and requires a class whose top-2 method block counts both increase. The current
  sample has three such classes; the representative top-2 is 9/3 → 26/14.

- **`junkCode.activityCountPerPackage` is no longer ignored with preset profiles.** The resolver
  used the preset's zero count instead of an explicit activity count, so `light` / `medium` /
  `heavy` builds silently generated no junk Activities or manifest entries. Real-project
  full-feature validation caught this; F04 now also asserts the generated manifest contains
  `<activity>`, so an empty manifest cannot pass again.

- **AAR package channel call sites now match the generated Fog helper's decrypt variants.** The
  AAR package task previously rewrote string call sites to `d(...)` while the Fog helper generated
  by the library's compile-time task has `d0..dN-1` (default 4), so any AAR string decryption would
  throw `NoSuchMethodError`. The task now carries the same `decryptVariants` as the helper; the
  sample's `LibraryEncryptProbe` is reflected on the JVM in regression to keep this covered.

- **Resources looked up by name at runtime are no longer renamed.** Resource-name obfuscation
  rewrites `resources.arsc`, so `Resources.getIdentifier("x", ...)` starts returning 0 and the
  caller dies with `Resources$NotFoundException` (a real project's debug panel did exactly that
  in 1.5.0). Before renaming, molt now scans the APK's dex for `getIdentifier` call sites,
  resolves the constant names against `resources.arsc`, and keeps them.
  Scope: compile-time constants only, APK and AAB (AAB scans `base/dex` and resolves names via
  `base/resources.pb`), and a scan failure logs a warning instead of failing the build.


- **CFF actually covers real projects now.** Two defaults were silently disabling the feature:
  - `maxInstructions` **120 → 1000**, `maxBlocks` **12 → 100**. The old limits skipped nearly
    every real business method (`skippedTooLarge` consumed the candidates), so a configured CFF
    did almost nothing.
  - `includeClasses` may be left **empty**: the plugin falls back to `projectPackagePrefixes` as
    package prefixes, so you no longer enumerate every business class. Matching respects `/`
    boundaries and excludes the plugin's own junk package (`{applicationId}.shell.junk/`).
  - Sample measurement: explicit list = 5 methods / 6 candidates; auto mode = 77 methods / 270
    candidates; after junk exclusion = 5 methods / 30 candidates (all real business classes).
  - Known limitation: auto mode emits no precise `-keep` (the class set is only known at execution
    time), so R8 may inline part of the state machine.

### Build

- **CI runtime-smoke now finds Android tools portably.** `scripts/regression.sh` hardcoded the macOS SDK path for the `dexdump` lookup, so G32/G32b/G32c failed on Linux runners (74 pass / 3 fail). Both `DEXDUMP` and the remaining `AAPT2` lookup now go through `android_tool` (`ANDROID_HOME` / `ANDROID_SDK_ROOT` / `PATH`).

- **Output DEX structural re-parse verification.** After every rewritten dex, molt reparses the
  result and checks register bounds, branch/switch/fill-array-data targets, payload alignment and
  switch element targets, try/handler boundaries, and `registers_size` vs parameter registers.
  Structural failures fail the build; this does **not** replace ART type verification.

- **Retrace task.** Each app variant registers `retrace<Variant>DexStackTrace`: it reads the R8
  mapping and retraces a stack trace (including inlined frames), reusing the R8 Retrace shipped
  with AGP at runtime (no extra r8 dependency). Input defaults to
  `build/molt/retrace/<variant>/stacktrace.txt` (or `-Pmolt.stacktrace=<file>`); output is
  `retraced.txt`. AAR package variants register `retrace<Variant>AarStackTrace` over
  `build/molt-aar/<variant>/r8-mapping.txt` (`-Pmolt.aarStacktrace=<file>`, output under
  `build/molt/retrace-aar/`); the sample regression verifies a renamed method is restored.

- **1.6 coverage across AGP/AAB/AAR/JAR and feature-probe matrices.** The AGP matrix now runs
  `smoke_1_6StringEncryptionAgainstConfiguredAgp` on every AGP row (per-site, gate report,
  DEX verifier), and the 18-row `tools/agp-compat.sh` matrix has a 6th probe for it.
  `verify-aab.sh` asserts the AAB gate report and that the app's ConstantValue / per-site
  plaintexts are gone; with a device it installs the bundletool-restored APK and runs the 1.6
  runtime probes. The sample AAR has a `LibraryEncryptProbe` read back by JVM reflection; the JAR
  channel supports and tests `perSitePatterns`. Feature probes F16/F17/F19 now carry 1.6
  ConstantValue/per-site assertions (F19 on a device), and every F row (except the two that
  disable string encryption) asserts the string-gate report exists and is not FAIL. The sample
  gained deliberate real-leak (`-PleakProbe`) and empty-manifest (`-PleakGateEmpty`) fixtures so
  the fail/warn/off semantics are exercised end to end instead of only with a clean build.

- **runtime-smoke is now a regular gate.** It runs on push/PR (API 36 only) as well as tags and
  nightly (API 30+36), with the sample assertions `const=ok` / `lookup=ok` / `fogbench=` /
  `raw=ok` / `flatsem=ok` in `runtime-acceptance.sh`.

- **Release gate for sensitive identifiers.** `publish` now depends on `verifyPublishArtifacts`,
  which scans the publishable jars (and optionally git commit messages) before anything reaches a
  registry. Maven Central releases are permanent, so a real project id in a source comment ships
  inside `*-sources.jar` forever. Built-in rules cover leak shapes only; real identifiers are
  injected via `-PmoltSensitivePatterns` / `MOLT_SENSITIVE_PATTERNS` and never stored in the
  repository. `publishToMavenLocal` is unaffected.

## 1.5.0

### 新增

- **JAR 通道**：`java-library` / `java` 项目的 jar 产物 class 层混淆（CFF / 字符串加密 / 类名改名），
  零 Android/AGP 依赖，统一 plugin id `io.github.amsonix.molt` 按项目类型自动分流。
- **F1 抗动态加密**：res/raw 与 assets 加密改用位置扩散 keystream，消除同明文同密文；
  每明文独立 key + 4-char 前缀自包含，构建期与运行时多路径同步。
- **F2 可验证性量化**：`scripts/obfuscation-metrics.py` 输出 DEX 字节差异率、标识符熵、可见 Android 名数、明文数。
- **F3 代码形态夹具**：sample 补 lambda / 注解 / JNI native / 匿名内部类 / 接口实现覆盖。
- **F4 产物去指纹（opt-in）**：`imageMarkerPrefix` 可配置，默认兼容旧值。

### 修复

- **字符串加密迁移到 class 层（R8 前）**：根治真实大工程 method_ids 贴顶时 post-R8 dex
  新增 `Fog.d` 引用导致 16 位 method index 溢出（`writeUshort out of range: 65536`）。
  class 层加密让 R8 把新增 method 一起纳入 dex 拆分；AGP `Scope.ALL` 覆盖依赖库 class。
  另加 method_ids 贴顶时的保守降级（超限 dex 跳过加密 + warning）作双保险。
- **dexControlFlow L2 越界寄存器**：dest/right ≥16 跳过等价替换，避免真实大方法 Invalid register。
- **dexControlFlow L1 引用类型锚点 VerifyError**：const-string/class、new-instance 不再作谓词锚点。
- **JAR 通道类名改名引用同步**：所有 class 都过 ClassRemapper，避免 NoClassDefFoundError。

### 文档

- 新增 `JAR-DESIGN.md` / `.zh-CN.md`、`docs/releases/1.5.0.md`；
  `docs/RESEARCH.md` 补字符串加密切入点竞品调研（class 层 vs post-R8 dex；现合并至 §8.5）。
- `COMPATIBILITY.md` / `.zh-CN.md` 说清 JDK 边界：下限 17 是插件硬约束，上限由 Gradle 版本决定。

## 1.4.0

### 修复（真实工程验证暴露）

- **`dexControlFlow` L2 越界**：`NOT_INT`(12x) / `ADD_INT_LIT8`(22b) 寄存器字段仅 4 位（v0–v15），
  真实工程大方法含 v16+ 寄存器时抛 `Invalid register`。现在 dest/right ≥16 跳过 L2 等价替换
  （符合"零寄存器分配风险"原则）。
- **`dexControlFlow` L1 引用类型锚点导致 VerifyError**：`CONST_STRING` / `CONST_STRING_JUMBO` /
  `CONST_CLASS` / `NEW_INSTANCE` 曾作为 L1 谓词锚点，插入的 `const/16 v,0`(int) 污染本应承载
  引用的寄存器；真实工程 AppsFlyer SDK 抛 `register v0 has type Conflict but expected
  Precise Reference: java.lang.String`。现在 L1 只锚定数值常量，引用类型一律跳过；
  装机验证 VerifyError 归零、进程存活。
- **`cff` Frame.merge 崩溃**：块边界处操作数栈非空时插入 state 赋值会破坏栈深，
  ASM `COMPUTE_FRAMES` 的 `Frame.merge` 抛 `ArrayIndexOutOfBoundsException`。
  现在 flatten 前用 ASM Analyzer 检查所有块入口栈深，非空则跳过该方法（日志计入"栈非空"）。
- 两个修复均有单测；真实工程（AGP 9.3.1）全 opt-in 完整构建 `BUILD SUCCESSFUL`。

### 变更

- 产物输出根目录 `build/shell-obfuscate/` → `build/molt/`，merged mapping `shell-obfuscate-mapping.txt` → `molt-mapping.txt`。
  向下兼容：旧路径的 `resources-mapping.txt` 仍作为增量复用输入；merged mapping 同时硬链接旧文件名（同 inode，不翻倍磁盘）。
  产物内部标记（图片 metadata / XML 注释 / 缓存 key）保持不变。

### 新能力

- **ASM 控制流平坦化 `cff`（opt-in，默认关闭）**：class 文件阶段（R8/D8 之前）块级状态机，
  `COMPUTE_FRAMES` 重算栈图；`includeClasses` / `excludeMethods` / `maxInstructions`（120）/
  `maxBlocks`（12）/ `maxFlattenedMethods`（500，0 不限）/ `skipLoops`（默认 `true`）；
  自动 keep、局部变量类型初始化、构建日志输出候选/跳过原因。
- **控制流混淆 `dexControlFlow`**（默认关闭，post-R8）：
  - L2 指令替换：`add-int` / `sub-int`（23x，目标≠第一个源）→ `not-int` + `sub/add-int` + `add-int/lit8`；
    `add/sub/xor-int/2addr` → 同语义 23x 形态（不需要额外寄存器）。
  - L1 不透明谓词：在「只写不读」的常量指令前插入恒真分支 + 死块；跳过 `<init>`/`<clinit>`、
    `move-result` 邻接点和带标签的汇合点（避免 ART 寄存器类型 merge 冲突）。
  - `intensity`（light/full）、`excludeMethods`（完整签名正则）。
  - sample 全开实测：L1 896 处 / L2 298 处，`classes.dex` 82,084 → 95,204 字节；
    真机无 `VerifyError`，冷启动中位数 233ms vs 236ms（−1.3%，噪声内）。
- **`res/raw` 纳入 assets 加密**（APK + AAB）：`MAGIC(8) + KEY(4) + XOR`，运行期由
  `RawAssets.open(res,id)` 探测文件头解密；按资源映射里的 **id** 定位最终路径（AGP 会先把
  `res/raw/x` 扁平化成 `res/dz`）。`openRawResource(int, TypedValue)` 不改写；
  `openRawResourceFd(int)` 指向加密条目时构建期**告警**。
- **`obfuscateAttrNames`**（默认 `false`）：默认保留 `attr` 名（`AttributeSet.getAttributeName()`
  与消费方 XML 按名引用），`style` / `styleable` 继续改名；AAB 的 `R.styleable.*` 已覆盖
  （APK 的 styleable 会被 AGP 从 arsc 剥掉，无可改对象）。
- **Maven Central 发布**：sources/javadoc、完整 POM 元数据、条件 GPG 签名、
  `publish-central` workflow；只配 `mavenCentral()` 也能解析插件。
- Kotlin `@Metadata` 同步改名、构建开销基准（`docs/PERFORMANCE`）在本周期完成。

### 修复

- **AAB 的 `base/res/raw` 之前只改调用点、不加密文件**：运行时靠魔数透传，等于没保护。
- **release 产物里 `res/raw` 定位必然落空**：AGP 资源优化扁平化后旧路径不再含 `res/raw/`；
  改为按映射两段的资源 id 连接。
- **`RawAssets.open` 自递归**（`StackOverflowError`）：调用点改写器改到了 helper 自身。
- **`openRawResource` 改写假定参数寄存器相邻**：真实产物是 `{v0, v2}`，被改成 `{v0, v1}`
  → `Resources.NotFoundException`；现在照抄 `registerC/registerD`。

### 验证

- 单测 **354 条 / 0 失败**（14 条按环境跳过）。
- 真机（Pixel 4，Android 13）：`raw=ok`、反射 / SPI、无 FATAL、无 `VerifyError`。
- AAB：bundletool 还原成 APK 通过，还原后的 APK 含 `MOLTRAW` 条目。

- CFF：sample 3 类 / 默认 5 方法；G32 单方法 blocks `[23,20,1]`，G32b keep-only `[11,7]` → `[23,20]`，
  G32c DEX 确定性；Pixel 4 `cff=10`/`cffsum=1`/`cffmath=2:-1`/`cfftext=MOLT:cff`，无 `VerifyError`；
  AGP 8.0.2/8.5.1/8.13.2/9.3.1 矩阵通过；非循环约 1.9×、循环约 4.7×（默认跳过）。

## 1.3.0

### 验证

- **跨 AGP 矩阵纳入发版闸门**：`agp-matrix` 从「仅定时/手动」改为「定时/手动/发版 tag」，
  并加入 `release-gate` 的 needs。此前 release-gate 绿**不覆盖**跨版本，
  跨版本证据只来自本地或最近一次定时结果。代价是每次发版多 20–30 分钟（冷缓存要拉 4 个 AGP + 3 个 Gradle）。
- 文档 `ACCEPTANCE` 中英两份同步：V1 的触发方式与 V2 闸门包含项。

- **修复 `--agp-matrix` 在 bash 下直接崩**：`ok "... Gradle $gr（合并 ..."` —— `$gr` 后面紧跟全角括号，
  bash 把多字节字符吃进变量名，报 `gr?: unbound variable`（`set -u` 下直接退出）。
  改成 `${gr}`；同时扫掉 `mutation-check.sh` 里两处同类写法。
  四档矩阵重跑：8.0.2 / 8.5.1 / 8.13.2 / 9.3.1 各 4 条全过（24 项通过 · 0 失败）

- **M2 Crashlytics 上传实测（真实工程 + 真机）**：release 构建时 `uploadCrashlyticsMappingFile` 上传的是
  molt 合并后的 mapping（约 246 MB，含组件/View 改名与 `sourceFile` 行号）；
  在宿主 Activity 的 `onCreate` 里 `recordException` 一条非致命异常，
  控制台解出 `<Activity>.onCreate(<Activity>.java:341)` —— 类名与行号都被还原，不是混淆名。
  至此 M1–M5 全部人工验收完成。

- **M1 Baseline Profile 实测（真实工程 + 真机）**：OnePlus Android 16，10 次冷启动中位数。
  `speed-profile` vs `verify`：带 molt 818→798 ms（−2.4%），原包 881→812.5 ms（−7.8%）；
  全量 AOT 参考 714.5 / 722 ms。molt 前后在同等编译状态下差异在噪声内。
  口径限制已写入 `docs/ACCEPTANCE` §6.2：跨安装的 `verify` 基线本身相差 63 ms，
  两个百分比不可直接比较，只有同一构建内部的比值可靠。

- **修复：真实工程 release 构建被 package-private 检查拦下**。根因是 post-R8 路径用
  `RenameMapping.resolve`（带「嵌套类跟随外层」回退）给 R8 短名建别名，把组件内部的 lambda
  从默认包搬进组件的新包，触发 `DexClassPublicizeCollector`。
  改为只对**精确条目**建别名（`resolveExact`）：组件/View 候选照常改名，嵌套类不跟随
  （它们已被 R8 改短名，跟随只会搬包并把原名拼进新名）。未混淆路径行为不变。
- **真实工程接入（M3）完成**：配置 → release 构建 → 安装 → 启动全通，launcher 已是改名的短随机名，
  无 FATAL；单测 297 条

- **修复：`./gradlew tasks` 在 AGP 9 上直接配置失败**。`moltPrintVariantPlan` 的任务配置块里调用了
  `androidComponents.onVariants`，任务一被 realize（跑 `tasks` 就会）就已过变体回调，
  AGP 9 抛 `It is too late to add actions as the callbacks already executed`，
  整个工程无法配置。改为与 library 侧一致的即时注册；并把该任务加进 smoke 探针
- **真实工程接入（M3）**：配置阶段通过；release 构建被 `package-private member access crosses
  packages after rename` 拦下——真实 R8 产物里存在同包 package-private 访问，
  molt 改名后跨包即不合法。护栏本身正确，但需要在改名策略上给出退路（待处理）

- **M4 真机 ROM 差异：通过**。第二台设备 OnePlus（Android 16 / API 36，ColorOS 非原生 ROM）
  上跑完 app 通道（反射 + ServiceLoader）与 AAR 通道 debug/release 三段，全部通过；
  回归 `--runtime` 23 项通过。与 Pixel 4（Android 13 / API 33）结果一致，
  说明改动没有依赖原生 ROM 的特定行为

- **修复：整包 AAR 在真机上一启动就 `VerifyError`**（Pixel 4 / Android 13 实测）。两个叠加缺陷：
  ① 资产读取改写只跳过**入口**模块的 `shell.fogassets` 类，依赖模块生成的同名副本被改写，
  于是它内部的 `getAssets().open()` 变成对入口类的自调用；
  ② 改写时 `POP` 弹错了操作数（参数已在栈上，POP 掉的是 path，留下 AssetManager），
     `open(String)` 收到 AssetManager → 校验器拒绝。改成 `SWAP;POP`（1 参）/ `DUP2_X1;POP2;POP`（2 参），
  并把 `ClassWriter` 改为 `COMPUTE_MAXS`（临时多压两层需要重算 max_stack）。
  新增两条单测（依赖模块副本不被改写、栈操作序列含 SWAP;POP），反向验证过会红
- **真机验收脚本的三处假设错误**（只有真跑才会暴露）：launcher 名硬编码 `.MainActivity`
  （组件改名后叫 `e1.pc3`）、等日志用 `sdk-` 判停（`sdk-component=` 就含它，提前退出）、
  只清 main buffer（crash buffer 里的旧 FATAL 被当成本次失败）；宿主成功启动组件时也不打日志

- **AGP 矩阵补上 single 模式**：新增 `smoke_librarySingleModeFailsOnCrossModuleReference`——
  同一个三模块夹具（library 引用 resources 的 `@color/dep_color`），把 mode 换成 single 后
  必须**构建失败**且错误里点名 `dep_color`。四档（8.0.2 / 8.5.1 / 8.13.2 / 9.3.1）全过；
  反向验证过：把 mode 改回 merge，这条用例立刻失败（因为该失败的时候没失败）

- **AGP 矩阵从 1 条扩到 3 条**：每档跑「整包合并 + library/app 装配 + arsc 改名边界」。
  只跑合并那条时，跨版本只能证明"能合并"；扩完当场抓到一处测试缺陷——
  `smoke_appSkipsCompileTimeRenameWhenArscObfuscationEnabled` 硬编码 `app/build/outputs/apk`，
  而 AGP 8.0.2 的产物落在 `intermediates` 下，于是 8.0.2 上一直会红
  （改成夹具的版本感知查找器 `findReleaseApk` 后四档全绿）

- **三项"只有本地脚本"的验收接进 CI**：
  - 新增 `extra-checks` job（定时 / 手动 / `v*` tag）：`publishToMavenLocal` + AAB 往返（G10）
    + 升级连续性（G21），并纳入 `release-gate` 的 needs
  - 新增 `agp-matrix` job（仅定时/手动）：四档 AGP 的 AAR E2E（V1）；冷缓存要 20–30 分钟，
    所以不进 PR、也不进发版闸门
- **`verify-aab.sh` 的 bundletool 解析加版本回退**（1.17.2 → 1.13.2）并支持离线失败后在线重试：
  CI 的 Gradle 缓存是冷的，只认离线会让这条检查在 CI 上永远"跳过"（跳过不等于通过）
- 修两处 `$var` 紧跟全角字符导致 bash 把多字节当变量名的错误（`${var}` 显式闭合）

- **宿主 release 运行时验收（R10）已自动化**：宿主工程的 release 变体补了 debug 签名
  （之前产出 `app-release-unsigned.apk`，`adb install` 会直接拒装，这条验收根本跑不起来），
  并把 `runtime-acceptance.sh --release` 接进 `regression.sh --runtime`。
  现在一次 `--consumer --runtime` 会验三段：app 通道（反射/SPI）、AAR debug、AAR release
  ——最后一段是唯一同时考验 consumer rules 与运行时的场景

- **设备操作全部走重试 + 轮询到稳定**：`runtime-acceptance.sh` 的 install / am start /
  logcat / pidof 统一走 `adb_retry`（3 次、1s/2s 退避）；等标记改成最长 45 秒轮询，
  且看到 FATAL 立刻停止等待。模拟器刚起来的随机 adb 失败不再直接判红
- **变异检验进 CI**：新增 `mutation-check` job（定时 / 手动 / v* tag 触发），
  并纳入 `release-gate` 的 needs——"断言会不会红"从一次性手工证据变成发版前置

- **跳过与通过区分开**：`verify-aab.sh` / `runtime-acceptance.sh` 在依赖缺失或无设备时
  以退出码 3 表示"跳过"，`regression.sh` 据此打印"跳过"而不是记成 ✅。
  之前 AAB 往返检查在 bundletool/aapt2 缺失时仍显示"通过"——那是最容易被忽略的假绿

- **反射 / ServiceLoader 素材改成单一来源**：实现抽到 sample 的 `ProbeRuntime`，
  sample 的 app 与 feature probe 的临时工程**都调用它**；probe 只从 sample 复制文件，
  不再自己写一份。配套加矩阵行 `F20-reflection-assets`（build-only，不需要设备）来验证
  夹具真能把这些素材编译进产物——它当场抓到一个真 bug：F19 预设里用了 `assetsEncrypt { }`
  闭包写法，而该扩展只支持 `assetsEncrypt.enabled.set(...)` 点号写法，F19 一旦运行
  就会在配置期失败

- **sample 工程补上反射与 ServiceLoader 入口**（A6）：`ReflectiveEntry`（`Class.forName` +
  `invoke`）、`spi.Plugin` / `PluginImpl`（`META-INF/services` 注册）。app 的
  `MainActivity` 启动时各跑一次并把结果打到 `molt-acceptance` 日志。
  这是"只能靠 keep 规则活下来"的路径，编译期完全看不出来；`runtime-acceptance.sh --app`
  在真机上断言 `reflect=ok` / `spi=ok`，回归 `--runtime` 同时跑 app 与 AAR 两种模式

- **新增 `scripts/runtime-acceptance.sh`：AAR 通道的真机验收**。装宿主 APK、启动它，断言三件事：
  keep 资源运行时按名可查、AAR 里改名后的组件能被 `am start` 实例化、以及 AAR 声明的
  `ContentProvider`（加密 asset 解密入口）在进程启动时被系统正常初始化（它挂了就是"一装就崩"）。
  无设备时**明确跳过**；`--release` 可验证宿主开 R8 后的包。
  回归加 `--runtime` 调用它；CI 的 runtime-smoke 现在同时跑 app 通道（F19）与
  library 整包通道（本脚本）

- **运行时探针补两项断言**（F19，需模拟器）：① 加密 asset 在运行时能读出明文（读不到就是解密链路断了）；② 从**产物 manifest** 取改名后的非 launcher 组件，逐个 `am start` 并断言被实例化——launcher 能起不代表其它组件没问题。预设生成物本身由新增单测 `FeatureProbeProfilesTest` 守住（写错路径会先在单测红，不用等模拟器）

- **AAB 往返验证（新脚本 `scripts/verify-aab.sh`）**：用 bundletool 把转换后的 AAB 还原成
  universal APK，再检查还原出的 arsc 里没有原始资源名。这一步以前只有打包成功，
  "混淆会不会把 bundle 改坏"要等 Play 端生成 APK 才发现；现在本地就能重放。
  回归里用 `--aab` 开启（约 20 秒，需 SDK 的 aapt2 与 Gradle 缓存里的 bundletool，
  缺任一则**明确跳过**而不是假装通过）
- **回归补 APK 签名校验（apksigner）与 4 字节对齐（zipalign -c）**：转换后重写过的 APK
  如果签名/对齐坏了，很多设备与商店会直接拒装

### CI

- **打 `v*` tag 会真的跑运行时探针**。之前 `runtime-smoke`（模拟器上装包启动 + 日志断言）
  只在定时任务和手动触发时跑，`push` 与 tag 都不会执行——等于发版时"唯一能证明混淆后能跑"
  的检查一次都不跑。现在 tag 触发会带上它，并新增 `release-gate` job 聚合
  `unit + feature-probe-gate + runtime-smoke`，可作为分支保护的必需检查。


发布前新增：`scripts/upgrade-continuity.sh`——用上一版产出的 `r8-mapping.txt` 走
`aarPackage.mappingFile` 重新构建，验证 `-applymapping` 真的把已分配的名字钉住
（哨兵成员名必须出现、对照构建必须消失）。注意该脚本只证伪"接线是否生效"；
sample 里所有类都被 keep，R8 不分配类名，因此**真实类名漂移未被覆盖**。


### Added

- **library 模块支持**：插件可应用到 `com.android.library`，复用 app 侧的编译期能力（Junk Code、资源 overlay、keep 发现、Fog 源码生成）
- **SDK 整包模式（`aarPackage`）**：把入口模块与 embed 的工程依赖合并成一个 AAR 再统一保护——命名空间归一、依赖 R 引用重映射、按 name 粒度合并 values/R.txt/manifest/assets/libs、合并前后各一次自检、R8 全程序、资源名混淆、组件与 View 改名（public API 自动排除）、consumer `proguard.txt`、POM、`moltPublishSdkPackage<Variant>ToMavenLocal`、keep 验包
- library AAR keep 验包：`verifyAarKeep` / `failOnMissingAarKeep`（默认关闭 / 默认 fail）
- library mapping 只写入 `build/shell-obfuscate/<variant>/aar-mapping/`，**不进入 AAR**，避免原名与 seed 泄露
- AAR transform 标记 `@CacheableTask`，新写入的 zip/jar 条目使用固定时间戳保证字节可复现

### Changed

- **`aarPackage.exclude` 改名 `excludeDeps`**：和 `mergeDeps` 成对，一眼看出它排除的是依赖而不是别的东西
- **坐标默认值更合理**：新增可选的 `aarPackage.groupId`，默认取本模块 **namespace**（此前取 `project.group`，未显式配置时只是根工程名如 `molt-sample`，作为发布坐标没有意义）；`artifactId` 仍默认 `project.name`，`version` 仍默认 `project.version`。版本解析为 `unspecified` 时不再在配置期失败——本地 assemble 只告警，**发布任务**才失败
- **修复：合并后的 AAR 元数据没有取最严格的要求**。`minCompileSdk` 已取 max，但 `minAndroidGradlePluginVersion` 一直保留第一个值——入口模块写 8.0、依赖要求 8.5 时，产物按 8.0 交付，消费方在旧 AGP 上会撞出一堆难懂的错。现在 AGP 最低版本、aarFormatVersion、aarMetadataVersion 都取更高者
- **修复：并行 overlay 会打乱 source set 优先级**。`ResDirOverlayCache` 用 `parallelStream` 处理多个 res 目录，但合并时的顺序来自并发 append——release 的 `values/strings.xml` 可能被 main 的版本盖掉。默认就是并行（最多 4 线程），所以普通构建也会中招。现在按输入下标预占位，合并顺序与串行路径一致；imageRecords 也按路径排序，报告可复现
- **修复：APK 不可复现**。注入的假 asset 用默认 `ZipEntry`（时间戳=当前时间），导致每次构建的 APK 字节都不同，签名文件（MANIFEST/SF/RSA）也跟着变。改用固定时间戳后，同一输入两次构建的 APK **字节完全一致**
- **回归脚本新增"可复现性"断言**：连跑两次 APK 构建并比对 sha256
- **大条目改为流式搬运**：`zipStage`、`AarResourceRenamer.patchZipInPlace`、`AarPackageMerger` 对不需要改写内容的条目（asset / 资源文件 / native 库）改成流式拷贝，不再整块 `readBytes`。200 MB asset 的堆需求从"必须 1G"降到"768m 起"，`-Xmx512m` 仍会 OOM（峰值约 3× 最大条目）
- **文档补"规模与内存"**：实测 2321 个资源 15 秒完成、R.txt 零缺失；200 MB 单 asset 需 `-Xmx768m` 起
- **修复：资源名混淆在规模的量级下会死循环**。重试循环里的 `SeedRandom.create(...)` 建在循环体内，每次重试都得到同一个候选名——一旦这个名字撞上已用名（同一 type 下几千个资源时几乎必然），循环永远出不来：构建挂在 100% CPU、没有任何输出。现在 RNG 建在循环外，并加 10000 次上限（耗尽时给出明确错误而不是挂死）
- **修复：`aarPackage` 在 AGP 8.0.2 / 8.5.1 / 9.3.1 上无法配置**（本轮真正修掉）。原来配置期解析 `variant.runtimeConfiguration` 会打断 AGP 变体创建；现在依赖发现全部推迟到执行期，配置期只读"声明级"依赖（不触发解析）。E2E 矩阵 8.0.2 / 8.5.1 / 8.13.2 / 9.3.1 **全绿**
- **修复（历史记录）**。插件在配置期解析 `variant.runtimeConfiguration`，会打断 AGP 自己的变体创建（8.0/8.5 报 `Cannot create variant 'android-renderscript' after ... resolved`，9.3 报 `Cannot mutate the hierarchy of ... after resolved`）；8.13 上恰好容忍。已在 COMPATIBILITY 文档标注真实范围（仅 8.13.x），修复方向是把依赖发现推迟到执行期
- **`mode = off` 时的"设了不生效"告警补齐 `aarPackage` 的其它选项**：此前只点名 `minifyEnabled`，而 `artifactId` / `conflictPolicy` / `mappingFile` / `proguardFiles` / `excludeDeps` / `verifyResources` 设了同样不生效却没有任何提示
- **补上文件/类冲突的策略测试**（变异检验发现的缺口）：原来只有 values 资源冲突有测试，`putOrConflict`（文件 / asset / native 库 / class）的 fail 策略没有任何用例覆盖——把它改成"永不报错"测试全绿。现在两条路径都有 fail 与 firstWins 的断言
- **POM 依赖解析失败不再静默变空**：`collectPomDependencies` 原来 `runCatching { … }.getOrElse { emptyList() }`，解析一失败就写出**没有 `<dependencies>` 的 POM**，消费方运行时才 ClassNotFound。现在直接失败并说明原因
- **manifest 解析失败不再静默产出"零 keep"的 AAR**：`AarR8Rules.manifestComponentClasses` 解析失败会返回空集，结果是构建成功、但 AAR 里没有任何组件 keep——消费方按名找不到任何 Activity。现在明确报错（并说明二进制 AXML 不支持）
- **`readEntryText` 不再吞异常**：读取失败会静默变空串，导致 consumer-rules 覆盖检查把全部条目报成"未覆盖"
- **单模块模式的"未合并依赖类引用"检测补齐引用形态**：原来只看方法调用 / 字段访问 / 类型指令的 owner。现在也算上**字段与方法描述符**（参数类型、返回类型、数组元素）、**父类与接口**、**注解**（类 / 方法 / 参数）、`Foo.class` 字面量、`invokedynamic` 句柄。这些都是"消费方一样会缺类"的引用
- **整包合并的"模块标签 ↔ AAR 文件"不再靠隐式顺序**：原来 `embedLabels` 用路径列表、`embedAars` 用每个任务一次 `from(...)`，依赖"文件集合保持插入顺序"和"每个任务只产出一个 AAR"两个隐含假设；一旦不成立，报告里模块名会错、冲突时还会选错赢家。现在两者都从 `embedAarTasks` 的同一顺序派生，且每个任务只取它的 `.aar`（不是 `.aar` 直接报错并列出实际产物）
- **单模块模式不再因纯 Java 依赖失败**：`mode = single` 会解析工程依赖的 AAR 做引用归因，而 `java-library` 模块没有 `bundle<Variant>Aar` 任务，之前会直接抛错。现在单模块模式跳过这类模块（只影响归因精度，不影响产物）；整包模式仍然失败，但错误信息说明了"整包只能合并 com.android.library"
- **合并拒绝 zip slip**：AAR 条目名里的 `../` 或绝对路径会被拒绝，避免把文件写到 work 目录外面
- **自检补上 R.txt 反向覆盖**：原来只查"res 里有但 R.txt 没有"，现在也查"R.txt 声明了文件型资源但包里没有对应文件"（消费方 link 会失败）。只查文件型资源——values / styleable / attr / id 本来就没有独立文件，查它们会误报
- **修复 nine-patch 的资源名归一**：`res/drawable/foo.9.png` 之前被解析成 `drawable/foo.9`，与 R.txt 里的 `drawable/foo` 对不上，会让自检误报
- **AAR 改写时不再写坏非 UTF-8 的 XML**：文本往返前先做 `decode → encode` 无损校验，不无损就原样保留（宁可漏改引用）
- **`patchZipInPlace` 对输入里的重名条目去重**，避免产出重复条目
- **合并改成边读边落盘**：`AarPackageMerger` 原来把每个 AAR 的每个条目（res / assets / jni / class）都留在内存 map 里，再整体写盘；含大 assets 的 fat AAR 峰值内存约等于两倍包体。现在内容直接写进 stage（类写进临时目录，最后流式打成一个 `classes.jar`），只在冲突时把已有文件读回来比较——峰值内存降为"单个条目"。样例 AAR 重构前后**字节完全一致**（sha256 b4de69a9…）
- **修复：多行 consumer rules 被截断**。合并多个 AAR 的 `proguard.txt` 时按**行**去重，把各块共用的 `public *;` / `}` 当成重复行吃掉，留下未闭合的花括号，R8 直接解析失败（两个模块各写一个多行块就会触发）。改为按整份文件去重
- **修复：R8 keep 规则里出现非类名**。`manifestComponentClasses` 原来收集 manifest 里所有 `android:name`，把 `android.permission.INTERNET`、meta-data key、intent action/category 都当成类 keep 了。现在只取 `application / activity / service / receiver / provider / instrumentation` 的 name，`activity-alias` 取 `targetActivity`
- **修复：错误信息指向已删除/改名的选项**（`aarPackage.embed`、`resourceConflictPolicy`、`hostWins`）
- **修复：`mappingFile` / `aapt2Binary` 的 `PathSensitivity` 由 ABSOLUTE 改为 NONE**，避免绝对路径进缓存键、跨机器失效
- **keep 规则优先于旧的增量 mapping**：此前把资源加进 `keep.xml` 后，若 `resources-mapping.txt` 里已有它的改名记录，旧名字仍会生效，必须手动删 mapping 才能恢复原名。现在种子阶段就把"被 keep 覆盖"的条目丢弃（`ApkResourceTableRewriter.dropSeededRenamesForKeptEntries`），并补了单测 + 端到端验证
- **`single` 模式现在会拦下跨模块引用**：读未合并的工程依赖 AAR（R.txt + classes.jar），引用命中它们的资源或类时直接失败并指名文件，不再一律降级成提示。既不在包里也不在依赖里的引用仍是告警（可能是外部 Maven 资源，也可能是拼写错误，构建期无法归因）
- **`aarPackage.baseMapping` 改名 `mappingFile`**：它就是一个映射文件输入，`File` 类型配 `xxxFile` 比 `xxxMapping` 更符合 Gradle 习惯（同块里已有 `proguardFiles`）
- **`aarPackage` 的 `enabled` 并入 `mode`**（`off` / `single` / `merge`，默认 `off`）：这两个开关本来就描述同一件事，合并后 aarPackage 只剩 8 个选项
- **`aarPackage.mergeDeps` 改为 `mode`**（`merge` / `single`）：它决定的是一整套打包行为（合并范围、自检严格度、R8 视野、交付形态），不只是"要不要合并依赖"。写错值直接失败，不会静默退化成默认模式
- **`aarPackage` 选项重排**：11 → 9 个
  - 删除 `groupId` / `version`（坐标回归 Gradle 的 `group` / `version`，与 `maven-publish` 一致）；`artifactId` 仍保留（Gradle 没有这个概念）
  - `applyMapping` → `baseMapping`（与 `proguardFiles` 并列时名词更顺）
  - `resourceConflictPolicy` → `conflictPolicy`（去掉冗余的 resource）
  - `r8Enabled` → `minifyEnabled`（与 AGP 的 `minifyEnabled` 同名同义，用户不用再记一套）
  - `linkCheckEnabled` → `verifyResources`（去黑话，与顶层 `verify*Keep` 家族一致）
  - 冲突策略值 `hostWins` → `firstWins`（`host` 易与"宿主 app"混；旧值仍接受）
- **`resourceObfuscate.renameXmlFiles` 改为 deprecated 兼容位**：属性保留（避免旧脚本报 unknown property），但设成 true 只会在构建期告警、不产生任何效果。下个大版本删除
- **公开面改用标准通道，删除两个 DSL 选项**：`aarPackage.publicApiPackages` 与 `aarPackage.keepResources` 移除。类写 `proguard-rules.pro` + `consumer-rules.pro`，组件/View 写 `excludePatterns`，资源写 `keep.xml`。配套新增构建期检查：工程 proguard 规则里的 `-keep class` 若在 AAR 的 `proguard.txt` 里没有覆盖，逐条告警（漏写 consumer-rules 是本轮之前唯一会静默坏在消费方的路径）。`aarPackage` 现在 10 个选项
- **mapping 随产物发布**：`moltPublishAarPackage<Variant>ToMavenLocal` 除 AAR/POM 外，还按 Maven classifier 约定把 `r8-mapping.txt` / `resource-mapping.txt` 发成 `<artifact>-<version>-r8-mapping.txt`、`-resource-mapping.txt`。使用方解崩溃栈需要它，留在 build/ 里等于发出去就丢了
- **新增 `aarPackage.applyMapping`**：把上一版的 `r8-mapping.txt` 交给 R8 的 `-applymapping`，让已分配的名字保持不变。实测手写一份 `LibraryActivity -> __molt.zzz` 后，R8 与 manifest 回写都照它执行
- **组件/View 改名改用 R8 的 mapping**：`r8Enabled` 时 R8 规则里对被改名的组件/View 用 `-keep,allowobfuscation`（不删、允许改名），改名阶段直接读 `r8-mapping.txt` 取新名字，不再自己派生——两套命名合成一套，都在 `<namespace>.__molt` 下。aapt2 给 View 生成的 `-keep` 会挡住改名，需要时同步放宽成 `-keep,allowobfuscation`。`r8Enabled=false` 时仍用 seed 派生，组件改名可以独立于 R8 开启
- **publicApiPackages 变成硬前置**：开启 `aarPackage` 又没声明它、同时会改名类（组件/View 默认开启，或 r8Enabled）时直接失败。实测证明 proguard 规则拦不住 molt 自己的组件改名阶段——`-keep class com.example.shell.lib.** { *; }` 写进 proguard-rules.pro 后，`LibraryActivity` / `LibraryView` 仍然被改成 `__molt/cq8/a0/t1`
- **compileOnly 工程依赖告警**：只出现在编译期的工程模块既不会被合并进 AAR，POM 也表达不了，消费方编译期会缺类。现在用「编译闭包 − 运行时闭包」识别并提示（合法场景是消费方自己提供，所以只 warn）
- **新增 `aarPackage.proguardFiles`**：显式声明整包 R8 用的规则文件（对齐 DexGuard 的 `configuration`/`defaultConfiguration`）。不声明时自动读 `buildTypes.<variant>.proguardFiles`，声明后只用列出的——想摆脱对 AGP 内部 getter 的依赖时用它
- **整包 R8 读取工程的 proguard 规则**：`buildTypes.<variant>.proguardFiles`（`proguard-rules.pro` 等）之前完全没被读，作者的反射入口规则对整包 R8 无效。AGP 公开 DSL 只有 setter，改为反射读内部 `BuildType.getProguardFiles()`，读不到就当没有
- **产物版本未设置时直接失败**：`artifactId` / `version` 默认沿用 Gradle 的 `project.name` / `project.version`，但 `project.version` 没设时是 `unspecified`——之前会静默产出 `library-unspecified.aar` 和 `<version>unspecified</version>` 的 POM。现在构建期报错并给出两种修法
- **资源名按 namespace 分区**：`AarResourceRenamer` 生成的名字改成以两字母指纹（由 namespace 派生）开头——资源名在宿主里是 `type/name` 平铺，没法像类那样用包隔离，两个各自混淆过的 SDK 撞到同一个短名时宿主合并会报 `DuplicateRelativeFileException`。不同 namespace 现在不可能撞（同指纹概率 1/676，叠加原概率后约 7e-7）
- **AAR 资源短名加长**：`nextResourceName` 增加 `letters` 参数（`@JvmOverloads`，Java 调用点 `ApkResourceTableRewriter` 不受影响），整包改名走 `3..5` 个字母 → 总长 5..7。单类型名字空间从约 158 万升到约 4100 万，多个混淆包同时被消费时资源撞名概率从 ~1.3% 降到 ~0.05%
- **合并范围改用运行时闭包**：`compileConfiguration` 看不到上游 `implementation` 声明的传递依赖（样例 `library -> resources -> core -> base` 实测只拿到 `[:library, :resources]`，运行时闭包才是四个全有）。用错会把子模块漏在包外，消费方 `NoClassDefFoundError`
- **`aarPackage.embed` 换成自动合并**：新增 `mergeDeps`（默认 `true`）——从编译类路径的解析结果里取工程依赖的传递闭包，不再手写路径列表；已单独发布的模块用 `exclude` 排除。同时修掉 POM 收集：原来读 `compileConfiguration.dependencies`（样例实测恒为 0 条），现在读解析结果的直接外部模块，POM 终于会写出 `<dependencies>`
- **aapt2 link 作为引用分析器**：自检不再只靠正则——编译+链接一遍合并后的 res，用 aapt2 的诊断做权威判定（整包 `fail`、单模块 `WARN`），并把它 `--proguard` 生成的 keep 规则喂给 R8（比正则的整类 keep 更精确）。aapt2 拉不到时自动跳过。新增 `aarPackage.linkCheckEnabled`（默认 `true`）
- **R8 改为调用 AGP 内嵌的那一份**：`com.android.tools.build:builder` 里带着完整 R8，插件 `compileOnly(AGP)` 之后可直接 `R8.run(R8Command)`。删除 `aarPackage.r8Version` DSL 与 `moltR8` 依赖解析——不再下载 21MB、不再 fork 进程。代价是 R8 版本跟随 AGP（8.0.2 → R8 8.0.46，9.3.x → 9.3.16），同一份 keep 规则在不同 AGP 上产出可能略有差异
- **移除编译期改名管线（`renameXmlFiles`）**：它只能在 source set 里加副本、改不到 values、也改不了代码引用，且产物阶段早已用 arsc / 整包改名取代。同时删除随之失效的 `dropRenamedOriginals`、`xml-rename.txt` 报告与 overlay 映射增量缓存；sample 里因此少了一份重复的 XML 资源
- **移除单模块 AAR 变换**：library 模块不再产出「受保护的 AAR」。单模块改名无法与整条依赖图保持一致（资源名混淆根本不能做，类名/字符串加密又受公开契约限制），产物改写统一收敛到 `aarPackage` 整包模式；相关开关在非整包模式下会明确告警
- **library 通道不再提供 AAR 资源名混淆**：AAR 的 `res/` 保存符号名，其有效性要到消费方 `aapt2 link` 时才检验，逐模块改名会破坏跨模块引用（library 引用依赖模块的颜色/图标后必然悬空）。`resourceObfuscate.renameResourceNames` 在 library 上被忽略并告警；资源名混淆只在最终 app 的 `resources.arsc` 阶段做
- 共享配置构造抽成 `PostR8ConfigFactory`；wiring 的 `ApplicationVariant` 泛化为 `Variant` + identity（app=`applicationId`，library=`namespace`）
- library 侧 `componentRename` / `viewRename` / `stringEncrypt` / `assetsEncrypt` / `verifyAarKeep` 默认关闭；保护 SDK 公共 API 优先
- 无 res 目录的 library 不再因空 `inputResDirs` 构建失败，改为写空报告跳过 overlay

### Fixed

- AAR 资源名改名引擎：`<style>` 块内的 `<item name="android:background">` 是样式属性赋值，之前被当成资源声明改名，产出 link 时报 `style attribute 'attr/xxx' not found` 的坏 AAR；`<item name="x" type="id"/>` 带显式 `type` 才是资源声明，之前被错误归到 `item/` 类型，导致 `R.txt` 与 `values.xml` 名字不一致

## 1.2.0 — 2026-08-12

### Fixed

- Crashlytics upload 接线改为任务配置期 `matching` 匹配：**eager wiring 在 task 注册期会破坏 Crashlytics 3.x**（`generateCrashlyticsSymbolFile*` 创建时序）
- `AgpToolchainCompatibility.MIN_AGP_FOR_BUNDLE_TRANSFORM` 修正为 **8.0.2**（与兼容矩阵下限一致）
- `MoltObfuscateVariantWiring`：junk 任务 `namespace` 接线改 Provider 直传（去掉 `.get()`）
- 新增 `CrashlyticsMappingUploadWiringTest`（AGP 2.x/3.x 接线回归）
- 修复 CI（ubuntu）探针必挂：`AgpTestFixture.probeJavaHome` 搜索链漏掉标准 `JAVA_HOME`（此前仅 macOS 路径），Gradle 8.0–8.4 行在 GitHub Actions 上报 `IllegalStateException`

### Added

- **字符串加密**（`stringEncrypt { }`）：R8 完成后 DEX 级 `const-string` → `Fog.d` 解密调用，默认仅加密工程包类；内置安全过滤（类名/描述符/标识符/路径不加密）+ `excludePatterns` / `keepStrings` 白名单；密钥由 `seed` 派生、相同明文相同密文（保留字符串池去重）；自动生成 `{applicationId}.shell.fog.Fog` 解密类并注入 keep 规则；APK/AAB 双 transform 共用同一趟 dexlib2 重建

- **assets 保护**（`assetsProtect { }`）：APK/AAB 产物阶段对 `assets/` 轻量扰动——JSON 对象注入假字段、XML 形态文本追加注释、注入 seed 派生假文件；无运行时改动、不加密；二进制自动跳过；`filePatterns` / `excludePatterns` / `junkFileCount` 可配，支持 variant 覆盖

- Feature probe 新增 `F16-string-fog-assets`（gate 档，apk-rename）与 `F17-string-fog-aab`（nightly）：fixture 开启 stringEncrypt + assetsProtect，断言 DEX 明文残留为 0、Fog 类存在、assets JSON 注入假字段、假文件注入
- 修复：`minifyEnabled=false` 工程（AGP 矩阵 APK/AAB E2E fixture）因 stringEncrypt 默认开启而**构建失败**——字符串加密同 rename 属 post-R8 能力，R8 mapping 缺失时改为 **warn+跳过**（不再硬 error）
- 修复：stringEncrypt / assetsProtect 仅开启而不开资源混淆时 transform 不注册导致**静默不生效**——transform 注册条件纳入两者开关

- Feature probe 新增 **F19-runtime-smoke**（nightly，真机/模拟器）：安装 APK → 启动 → 轮询断言 Fog 解密明文出现在 logcat + 进程存活 + 无 FATAL；无设备自动跳过（CI 由 emulator job 执行）；已实机验证 **API 24 / 25 / 28 / 37**
- 修复 `configureApk/AabTransformFixture` 末尾 `writeLauncherActivity` **无条件覆盖 preset 定制的 MainActivity**（导致 marker 被抹掉、F19 假失败）——改为幂等（已存在则跳过）
- 修复 feature probe fixture：marker 字符串由「从未调用的静态方法」改为 onCreate 中真实打印——此前 F16 的「明文残留 0」可能因 R8 shrink 掉未用代码而**假阳性**

- 修复 `assetsProtect`：JSON 注入用引号状态机定位对象闭合（字符串值内 `}` 不再干扰），嵌套空对象（`{"a": {}}`）场景改为注入顶层 `{` 后——此前会产生非法 JSON
- 优化 `assetsProtect`：未命中扰动清单的 entry 走 `ZipEntryWriter.copy` 保留原始压缩流，避免全量重压缩（大 APK 构建提速）

- **字符串加密强度升级**：每明文独立 key（seed+明文 hash 派生，4-char 前缀随密文嵌入）——不同明文不同 key（一个被破不影响其余），相同明文仍同 key（保留池去重）；`Fog.d` 从密文前缀取 key 解密

- `assetsProtect` 增强：假字段名/假文件目录**去固定前缀**（`molt_`/`molt_junk_` → seed 派生无特征命名，抗白名单过滤）；默认覆盖扩到 `*.html` / `*.js` / `*.xml`

- **图片 anti-detect 验证盲区闭合**：transform 阶段 metadata 兜底注入记录（entry + md5）写入独立 report（APK/AAB 隔离，叠加 overlay 共享 report）——`verifyApkImageAntiDetect` / `verifyBundleImageAntiDetect` 现在校验兜底注入未丢失（此前仅校验可解码，注入静默失效不报错）

- **DEX 控制流扰动**（`dexPerturb { }`）：post-R8 向工程包类方法体注入 `nop` 垃圾指令（`light`/`medium`/`heavy` 量级，seed 确定性，跨构建不同）；与 rename/字符串加密共用同一趟 dexlib2 重建；零运行时影响

### Added（1.2.0）

- **assets 加密升级为运行时路径判定**：FogAssets 内置编译后的 `filePatterns` glob + AAPT no-compress 媒体列表，运行时"路径命中清单且非媒体 → 解密，否则透传"——**动态参数读取（封装函数如 `loadJSONFromAsset(fileName)`）的加密文件也能解密**（此前仅常量调用点）；所有 `AssetManager.open` 调用点统一改写；加密决策简化为 `filePatterns ∩ 非媒体`（fd 排除 / noCallSite 概念移除）
- **Fog / FogAssets 类名 seed 派生随机化**（防 grep 固定类名的自动化提取）；keep 规则按精确 `applicationId` 前缀生成（`**.shell.fog.*` 通配移除，杜绝用户包名误伤）
- **AGP 9 支持**：`AppExtension` → 新 DSL `ApplicationExtension` 迁移（onVariants 捕获、namespace/sourceSets 新访问器）、`MoltPrintVariantPlanTask` 配置期捕获、source set 目录 AGP 8.0–8.4 兼容（`AndroidSourceDirectorySet` 读取器 8.5 才出现）
- 探针新增 **F20-assets-encrypt（apk）/ F20-assets-encrypt-aab / F21-dex-perturb**：AAB 加密链路（`base/assets/` 密文 + dex 改写断言）、dexPerturb 独立 e2e（NOP ≥ 方法数）
- 探针 SKIP 检测：TestKit skipped（无设备）此前误报 PASS——脚本检查结果 XML `skipped` 属性
- 全插件 java.util.logging 收编为 Gradle logger 回调（APK/AAB 双链路告警可见）
- 构建期告警经 Gradle logger 输出（mediaSkipped / 加密统计）
- Gradle Plugin Portal 发布流程（`publishMoltToGradlePortal`）+ 1.2.0 发布

### Docs

- AGP 支持下限更新为 **8.0.0**：2026-08-07 单独探测 AGP 8.0.0 + Gradle 8.0（smoke / APK / AAB / rename 共 5/5 PASS）；README / COMPATIBILITY 双语同步

## 1.1.0 — 2026-08-07

### Added
- `moltPrintVariantPlan`：配置期诊断任务，打印各 variant 开关、任务名与产物路径
- `failOnCrashlyticsHookFailure`：Crashlytics upload 接线失败时可选 fail build（默认 warn）
- `failOnReleaseMinifyDisabled`：post-R8 能力开启但 `minifyEnabled=false` 时可选 fail（默认 warn）
- Feature probe 矩阵 + CI（`tools/feature-probe.sh`、`feature-probe.yml`）
- AGP 矩阵扩展至 **9.0.0 – 9.3.0**（90/90 PASS）
- Crashlytics 2.x / 3.x 探针（smoke + rename E2E）
- `CrashlyticsUploadTaskBinding`：按 task 类型缓存 `MethodHandle`，减少重复反射

### Changed
- 版本号 **1.1.0**；README / plugin README / COMPATIBILITY 同步（产物路径地图、AGP 升级 checklist、Configuration Cache 说明）
- `moltObfuscateTransformE2eTest` 等改为 feature probe 别名
- nightly 聚合：`moltObfuscateNightlyVerify` 纳入 feature probe nightly

### Fixed
- AGP 8.0.2 – 8.7.x Crashlytics 2.x stub 探针 NPE（`mappingFileProvider` 初始化 + null-safe assert）
- AGP 8.0.2 APK E2E 路径与 signing fixture
- keep 验包误报、resources-mapping ID 解析、baseline profile skip 逻辑

## 1.0.0

<details>
<summary>1.0.0 及更早变更（折叠）</summary>

## Unreleased (archived — shipped in 1.0.0 / 1.1.0)

- APK Transform 改用 AGP `SingleArtifact.APK` + `toTransformMany`（`ContainsMany` 目录 artifact）
- `failOnBaselineProfileSyncFailure`：baseline profile 重编失败可 fail build（默认 true）
- keep 验包合并 keep.xml 精确条目（通配符仍仅白名单）
- plain-text layout XML 改写（`TextXmlViewClassReplacer`）
- `moltObfuscateCheck` 别名；`check` 仅跑单元测试，nightly 独立聚合
- 单测：`MoltObfuscateArtifactVerifyTest`、`TextXmlViewClassReplacerTest`、`MoltObfuscateBaselineProfileSyncTest`

### Changed
- baseline sync skip/fail 原因统一 lifecycle/info 日志（含 AAB JdkLogger 路径）
- `verifyApkKeep`/`verifyBundleKeep` 错误提示对齐真实验包范围
- README：APK/AAB parity、CI 分层、aapt2 版本、baseline sync 前置条件

### Fixed
- keep 验包仅校验混淆**前**已存在于 APK/AAB 的资源，跳过未打包的 SDK 可选条目误报
- keep 验包范围改用 keep.xml **声明**条目，不再误含 `mergeShellKeepEntries` 注入的静态 baseline
- `resources-mapping.txt` 写入/解析 resource ID（修复日志中 `Res: null` 误导输出）
- `ResourcesMappingParser` 正确识别 APK `type/name` 增量 mapping 条目，允许跨 type 重复混淆名
- baseline profile 缺少 `baseline-prof.txt` 时统一 warn+skip（不再 fail）
- `ZipPostR8RenameProcessor` 合并 DEX zip 扫描（单次读取 dex entry）
- AAB baseline sync 误扫 `assets/` 下 dex（`ArtProfileSync.isAabModuleDexEntry`）

### Added (prior)
- WebP Tier C：VP8+VP8L 混合容器追加 `sObf` 私有 chunk
- WebP Tier D：XMP/VP8X 注入失败时回退为仅追加 `sObf`（ANIM/ALPH 等扩展容器）
- `viewRename.excludeResXmlEntryPatterns` 三方 SDK layout 跳过模板
- overlay 并行：`resourceObfuscate.overlayParallelism`（多 res 目录 + 图片）
- AAB arsc 增量：`bundleResourceObfuscate.reuseIncrementalMapping` 自动复用 `resources-mapping.txt`
- 配置期 AGP/aapt2-proto 版本漂移 warn（`AgpToolchainCompatibility`；可选 `failOnAgpToolchainMismatch`）
- 大文件 overlay fingerprint：head/middle/tail 4KiB 抽样 hash
- AAB Transform TestKit E2E（`moltObfuscateTransformBundleE2eTest`）
- `moltObfuscateApkSpotCheck` + `tools/shell-obfuscate-apk-spot-check.sh`（Firebase/广告 SDK 资源 spot check）
- nightly 纳入 sample 构建；verify 脚本支持 `RUN_HOST_SMOKE` / `RUN_APK_SPOT_CHECK`
- `variantConfig.seed` 与 resource 细项（`imageAntiDetect` / `renameXmlFiles` / PNG/JPEG 微压缩 / `incrementalOverlay`）
- overlay fingerprint 分层：≤256KiB 全量 hash
- Maven 发布：`publishMoltObfuscatePlugin` → Nexus（resource-keep + plugin marker + 实现 jar）
- `moltObfuscateSampleAssemble`：构建 sample 工程
- `resourceObfuscate.incrementalOverlay`：按 res 源目录 fingerprint 增量 skip，缩短 overlay 任务耗时
- keep.xml 自动发现 lifecycle 日志（variant + 文件路径）
- TestKit：library keep 自动发现 + overlay 保名断言；`RUN_SHELL_TRANSFORM_E2E=1` 时 APK Transform E2E
- `obfuscationMode` 配置期校验（`default` / `dir` / `file`）
- `DexIntegrationFixture`：集成测试按 variant 解析 mapping 与 intermediates APK
- `tools/shell-obfuscate-verify.sh`：Jenkins / 本地 nightly 验证入口

### Changed
- README：APK/AAB 差异表、图片 DSL、axmlStrictMode、CHANGELOG 链接
- overlay 大文件 fingerprint 由 size+mtime 改为 head/middle/tail 抽样 hash
- BinaryXmlViewClassReplacer 按 chunk 链扫描 string pool，兼容 pool 前有 resource map 的 layout

### Fixed
- Manifest 合并失败不再静默：`JunkManifestMerger` 返回 `MergeResult`，`failOnJunkManifestMergeFailure` 默认 fail build
- `verifyApkKeep`/`verifyBundleKeep` 无 baseline 时默认 fail（`failOnEmptyArtifactVerifyBaseline`）
- `mergeShrinkKeepXml` 在 afterEvaluate 校验 shrink keep 任务存在（`failOnMissingShrinkKeepTask`）
- `projectPackagePrefixes` 解析后为空时 fail

### Changed
- `variantConfig` 扩展 componentRename / viewRename.enabled 覆盖
- nightly 聚合 `moltObfuscateTransformE2eTest`；单测依赖 `compileKotlin` 缓解增量 flaky
- README：新 SDK 接入 checklist、AGP 兼容表、CI 说明
- Junk Manifest 合并改为 DOM 解析/插入（支持自闭合 `<application />`、带属性 application 标签）
- `variantConfig` 扩展：可覆盖 `resourceObfuscate.enabled`、`verify.*`、`bundleResourceObfuscate.*`
- variant 接线拆至 `MoltObfuscateVariantWiring`（Plugin 瘦身）
- `useFirebaseArtifactVerifyBaseline`：Firebase 验包 baseline 默认关，宿主显式开启
- `shrinkKeepRelativePath` / `shrinkKeepGenerateTaskName`：合并 shrink keep 不再绑定宿主 shrink-verify 插件 ID
- Junk 对齐 AndroidJunkCode：`profile` preset、`variantConfig`、Activity layout、`mergeJunkManifest`、`excludeActivityJavaFile`
- PNG/JPEG 微压缩拆分（`imagePngMicroCompress` 默认 false，`imageJpegMicroCompress` 默认 true）
- metadata token 绑定 `applicationId/variant/seed/path`
- overlay 构建期验图（`verifyImageAntiDetect`）+ 报表 `image-anti-detect-report.txt`
- APK arsc 阶段图片 metadata 兜底（`imageAntiDetectApkFallback`）
- DEX 集成测试默认读取 `app/build/intermediates/apk/<variant>/package*/`（Transform 前 APK）
- `DexSyntheticCompanionExtender` 拆分为多文件；`MoltObfuscateDescriptorWiring` 独立
- `ZipPostR8RenameProcessor`：SUPPORTED 且零替换时跳过二次 XML 解析
- 图片 anti-detect 改为无损 metadata 注入（PNG tEXt / JPEG COM / WebP XMP），移除像素扰动与 JPEG 重压缩
- 新增 `imageMicroCompress` master 开关；PNG/JPEG 分轨微压缩
- Junk Code：多子包（`packageCount`）、5 种方法模板、可选 Activity（`activityCountPerPackage`，默认 0，不写 Manifest）

### Added (prior)
- `build-logic/resource-keep` 共享模块：baseline、通配、parser、merger
- `mergeShrinkKeepXml`：自动合并 shrink-verify 生成的 keep.xml
- `verifyApkKeep` / `failOnMissingApkKeep`：APK transform 后 Firebase 等字段构建期校验
- `allowUnsignedOutput`：本地调试可跳过 APK/AAB 签名
- `axmlStrictMode`：非标准 binary XML 可配置为 fail
- Library wiring 改为完整 variant classpath 依赖图过滤
- Junk `-keep` 按 `packagePrefix` 动态生成
- `verifyBundleKeep` / `failOnMissingBundleKeep`：AAB ResourceTable keep 校验
- `moltObfuscateNightlyVerify` 聚合验证任务
- README、单测（JunkCodeGenerator、ResourceKeepMerger、AppLibraryDependencyGraph）

### Fixed
- mapping、descriptor 与资源输入按 variant 隔离，带 flavor 构建可正确接入本地 library
- 多 source set 资源只清理一次输出并共享 qualifier XML mapping
- 最终 APK/AAB 签名 Transform 禁用不完整指纹的 Build Cache，keystore 按文件内容参与 up-to-date 判断
- ResChiper `FileOperation.getZipPathFileSize` 不再使用 `available()`
- `Utils.replaceEach` 参数校验

### Removed
- `componentRename.mode=compile` 及 compile 期 Manifest/Layout/ASM Transform（仅保留 postR8）

</details>
