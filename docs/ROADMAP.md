# Molt Roadmap / Backlog

Discussed directions and their status (including the 1.6.0 closure, 1.7.0 delivery and 1.8.0 goals), ordered by value.

> 1.7.0 release notes: **[releases/1.7.0.md](releases/1.7.0.md)**; 1.6.0: **[releases/1.6.0.md](releases/1.6.0.md)**; remaining items and investigations: [RESEARCH §12](RESEARCH.md).

## 1.7.0 plan and delivery status

> This section replaces the former standalone 1.7 plan. Planning inputs, decisions and delivery status live here; implementation evidence is in the [1.7.0 release notes](releases/1.7.0.md), [ACCEPTANCE](ACCEPTANCE.md), [RESEARCH §12](RESEARCH.md#12-160-engineering-record) and [DEX-FLATTEN](design/DEX-FLATTEN.md). Future status updates go into these topic documents, not a new per-version plan file.

**Planning baseline (1.6.0, 2026-12-16).** The previous full-feature validation on the existing real project left these observations and drivers:

- class CFF flattened 500 methods (5043 candidates; default cap) including 28 loop-bearing methods; the 5043 figure was CFF candidates, not DEX flatten candidates;
- DEX flatten was an internal switch, off by default and not yet measured on the real project; sample only had `flatprobe=ok` / `flatsem=ok`;
- per-site: 9 call sites; attr rename: 2231 attrs; Junk Activity: 5;
- dynamic `getIdentifier`: 57 scanned, 36 kept, 21 unresolved; one typed `openRawResource` call site was still not rewritten;
- string self-check: 6499 encrypted plaintext entries, 141 residuals, 3 ConstantValue entries still in `static_values` (default `warn`);
- R4 string duplication: 6499 distinct / 14964 occurrences / 8465 duplicates; full per-site randomization would add about 0.75–1.1 MB;
- the 18-row AGP matrix still had R6 open;
- 1.6.0 baseline: 454 unit tests, a 73/0 regression run, the 18-row matrix (6 probes), and the all-feature real-project APK/AAB passing.

**Delivered scope**

| Plan item | Outcome |
|---|---|
| DEX-level flatten (main P0) | Opt-in DSL `dexControlFlow { enabled.set(true); flatten.set(true) }`; switch-first dispatcher with if-chain fallback, predecessor-preserving partitioned dispatcher fallback, method-seeded random state keys, debug-info preservation, supported throw/try-catch/monitor/switch/fill-array-data/framework shapes. Current full-feature: 91,579 methods (45,672 shared + 45,907 partitioned); D3M recovered 8,258 constant-precision methods. ART/startup/history and limits are in [DEX-FLATTEN](design/DEX-FLATTEN.md). |
| P0-1 strict string gate | Recipe/constant concatenations enter the normal encryption path; source residuals tracked (`resv:` / `res:`); reports split `inScopeLeaked` / `projectPackageLeaked` / `externalLeaked`; `leakGate=fail` applies to the selected set. Current full-feature AAB passes with `inScopeLeaked=0`, `constantValueStillInStaticValues=0`. |
| P0-2 dynamic lookup and typed raw | `getIdentifier` names classified against the app resource table; app-owned unresolved names produce a `keep.xml` hint. `openRawResource(int, TypedValue)` is rewritten to an equivalent `RawAssets` overload that preserves framework `TypedValue` filling. |
| P0-3 CFF coverage budget | Deterministic priority (priority classes/packages → loop-bearing → top-level → nested → generated), generated junk/fog/fogassets excluded, untried candidates counted, local-type-conflict pre-skip and ASM `BasicVerifier` fallback. Default cap stays 500; 500-method full-feature build passes; 1000-method trial reached 175 loop methods but was slower. |
| P0-4 R8/AGP 9 interactions | R6 probes cover AAR `-applymapping` across AGP 9.1 default repackageclasses and optimized resource shrinking with resource rewriting; both pass, `r6-probe` is in PR/release gates, and AGP < 9.1 fails explicitly instead of skipping. |
| P1-1 full-feature CI fixture | `full-feature` preset with F22/F23; CFF, DEX flatten, per-site, attr, raw, Junk Activity/Manifest, image checks, Baseline sync and Crashlytics hook in one build; nightly-required and tag-gated. It is a build/structure fixture, not a real-device business-path replacement. |
| P1-2 shape admission | Compose and JNI-heavy shapes validated on the existing real project (Compose BOM, 192 Compose source files, all-class ART verify; 25 `.so` per ABI, 527 native methods, native libraries unchanged); KMP is not separately covered. |
| P1-3 CI/release hygiene | F01/F06/AGP-smoke failures were fixture dependency-resolution Maven Central 429s, not plugin logic; probe workflows now prefer the GCS Maven Central mirror and run without duplicate setup-gradle. Local reruns pass; remote CI verification is pending a push. |
| P1-4 remove `dexPerturb` | Implementation/injection paths removed; deprecated `enabled`/`intensity` switches remain no-ops with a warning. Listed as a breaking change. |

1.8.0 still commits only to the two goals in "1.8.0 goals" below; the other feasible items are now planned in "Other planned items" and will be worked in priority order without promising all for 1.8.0. Out-of-scope items stay in the lower roadmap sections.

**Confirmed planning decisions**

1. DEX flatten stays opt-in after real-device validation.
2. Support try/catch, switch and similar shapes where safety can be proven, ordered by the actual skip distribution.
3. Establish DEX flatten's own candidate/success/skip baseline before setting a coverage number; do not use class CFF's 5043 as the DEX metric.
4. `skip` remains the permanent safety fallback. Use verifier-level analysis to replace coarse guards; use type normalization or partitioned dispatchers only when they remain provably safe.
5. In 1.7.0 `dexPerturb` loses its implementation but keeps deprecated, no-op DSL shapes and a warning.
6. Initial Central/Portal publication for 1.6.0 and 1.7.0 completed via CI.
7. 1.8.0 commits to two goals: the DEX flatten coverage model and full L2 control-flow substitution; other feasible items are planned and prioritized without promising all for 1.8.0.

**Open items**

- KMP shape is not separately verified (not a committed 1.8.0 goal).
- The exact ART constant model is still incomplete: family/constant/reference slices exist, and DEX flatten keeps conservative skips (read-conflict, constant-precision, family-mix, too-many-blocks). This is 1.8.0 goal 1.
- The remote CI mirror fix passed the tag workflows.
- Plan exit criterion 6 (version/docs/release-record sync) closed with the 1.7.0 tag on 2026-12-18; items 1–5 have evidence in the release notes, ACCEPTANCE, DEX-FLATTEN and RESEARCH.

## 1.8.0 plan and goals (confirmed 2026-12-18)

1.8.0 commits to the following two goals; other feasible items are listed under "Other planned items" and are not automatically 1.8.0 deliveries.

### Goal 1: DEX flatten coverage model

- Current state: full-feature 282,703 attempts / 91,579 successes; the main skip/failure buckets are read-conflict, family-mix, invalid-register and too-many-blocks. D3K/D3L/D3N register heuristics showed no coverage gain and were reverted.
- First step done: `scripts/flatten_report.py` aggregates the failure corpus and checks `success + skipped + failed == attempted` (D18 snapshot 282,703 = 91,579 + 181,329 + 9,795).
- Goal: use that corpus to implement an exact type/constant model and improve provably safe coverage bucket by bucket; do not repeat the unproductive register heuristics.
- Acceptance: every newly supported shape has a negative/regression test; full-feature successes increase with explainable skip classes; all-class ART verify and cold-start regression ≤5%; still opt-in by default.
- Progress (not yet accepted): the widening insertion point is implemented (when a bottom shift would push a 4-bit operand past v15, search upward from the highest narrow operand, bounded by the parameter start), with negative and positive tests. The precise model has family/constant/reference slices (the receiver admission was reverted after an A/B) but does not cover all of ART's semantics yet; coverage and all-class verification still need a full-feature rerun. Sample release (`-PflattenDsl`, AGP 8.0.2): 46 attempts / 20 successes / 6 partitioned; the APK starts on a Pixel 4 (API 33), all acceptance/stress probes are correct, `cmd package compile -m verify -f` returns Success and there is no FATAL/VerifyError. Receiver-admission A/B on the real project (9 dex files): 81,411 flattened with it, 91,665 without; the check-off APK passed all-class ART verification, so the admission was reverted (DexFamilyAnalysis and its tests stay).
- 2026-12-19 final-code rerun (real project Google release, 9 dex): 282,678 attempts / 91,663 successes / 45,856 partitioned (D18: 282,703 / 91,579 / 45,907). invalid-register failures dropped from 5,774 to about 830, but too-many-blocks (5,736) and no-free-register (2,928) now dominate. Pixel 4: all-class ART verify Success, no FATAL/VerifyError after launch, cold-start median 790 ms (baseline 824 ms). flatten stays off by default (`flatten=false`); FLT is now the default predicate (`predicateTier=flt`, device A/B passed).
- 2026-12-19 precise family guard: when DexFamilyAnalysis proves every read of the candidate is single-family, the coarse base-level family-mix guard is skipped (the constant-precision and reference guards stay). Real-project rerun: 91,663 → 92,264 successes (+601), family-mix 1,849 → 1,109; the Pixel 4 starts cleanly, logs no VerifyError/Rejecting class in 20 s, and all-class ART verify returns Success.

### Goal 2: full L2 control-flow substitution

- Current state: 1.4.0 only does register-free equivalent rewrites; `2addr` arithmetic splitting needs liveness analysis to find a scratch register and is unscheduled.
- Goal: complete full L2 substitution (including `2addr` arithmetic forms), using liveness analysis to find a scratch register and falling back conservatively when safety cannot be proven.
- Acceptance: unit/negative tests, no `VerifyError`/FATAL on real devices, and the startup-performance threshold; fall back rather than force it on.
- Progress (2026-12-19): "complete" means every `/2addr` arithmetic form with a 23x equivalent is converted; `add-int`/`sub-int` with a reused destination are split into three equivalent instructions using a liveness-dead scratch register; the other 23x arithmetic forms have no three-instruction identity with one scratch register and are explicitly left alone (documented in CONFIG). The startup threshold is provided by `scripts/startup_gate.py` (`am start -W` cold-start median against a baseline, 5% tolerance, `--self-test`); a real device baseline still has to be recorded.

### Other planned items

These were checked against RESEARCH §7.1 / §9.2 and the current source (none implemented at the time) and are now planned; priority orders risk vs value, and not all are promised for 1.8.0.

| Priority | Item | Current state | Planned criterion |
|---|---|---|---|
| P1 | Class-layer CFF: try/catch | ✅ supported and device-verified: dispatch is limited to empty-stack entries, try-range boundaries are not dispatch targets, and every method is frame-checked with a per-method fallback. Sample: 8 methods flattened, `cffguarddiv=5:-1` (catch path included), all-class ART verify Success | No `VerifyError`/FATAL on devices |
| P1 | Class-layer CFF: payload relocation | ✅ switch implemented (case/default trampolines; payload relocates with the instruction); `fill-array-data` is not representable in the ASM tree API and is not covered | Same |
| P1 | L1 alias/trampoline equivalent paths instead of dead branches | ✅ implemented in 1.8.0 development: fallthrough joins through a reachable alias block instead of an explicit dead branch; sample CFG block delta 1,146→1,719 (+79.0% on vs off); DSE benefit still unverified | Off restores baseline (covered by the off/on benchmark) |
| P2 | Switch key randomization + payload padding | ✅ implemented in 1.8.0 development: state keys are distinct random 15-bit values (the `const/16` bound) and the switch payload is preceded by 0–2 deterministic NOPs; 570 unit tests / 0 failures, sample regression 74/0 | DEX determinism and device semantics unchanged (covered by the off/on benchmark and device runtime) |
| P2 | Coverage / size CI gate | ✅ both halves implemented: `regression.sh` asserts APK/DEX ≤ baseline +3% (`scripts/artifact_budget.py` has `--self-test` / `--update`) and `jacocoTestCoverageVerification` enforces a 55% line floor | Thresholds in CI; failures are not silent |
| P2 | R8 config-analyzer feedback loop | ✅ implemented: reads R8's merged `configuration.txt` next to the mapping and reports over-broad keep rules with their source; `-Pmolt.r8ConfigAnalysis.fail=true` fails the build on high-severity findings | Over-broad keep rules warn/fail |
| P3 | Multi-region dispatcher | ✅ implemented: groups with ≥4 targets split into two switch regions (falsifiable metric: at most `ceil(N/2)` targets per region); a read conflict retries with one region per target (≤8). Real project: 92,262→92,343 successes, partitioned fallback 42,278→25,857, APK +49 KB, Pixel 4 ART verify passes | Falsifiable metric, no coverage/size regression |
| Conditional | FLT on by default | ✅ default since 2026-12-22: device A/B APK +0.12%, cold start +0.9% (5-run medians, 5% gate), no FATAL/VerifyError | Passed the size/startup gate |
| Low priority | per-replica (3–10 copies) | Data available, unscheduled | Size gain vs dedup loss |
| Low priority | PNG lossless compression | Not done | Pure size gain, pixels unchanged |

**Non-goals**: KMP/dynamic features and 3SAT opaque constants remain unscheduled candidates; VMP/native/RASP remain explicitly out of scope. Directions already rejected by research (hash/one-way predicates, white-box T-box, full per-site, `d0..dN` rotation, character statistics as a gate) are not reopened.

## Done (closed backlog items)

| Direction | Delivery |
|-----------|----------|
| Assets text encryption (declared manifest + FogAssets decode + ContentProvider init) | ✅ Shipped (4 commits): call-site rewrite (`open` / `open(String,int)`), openFd const-call auto-exclusion, AAPT no-compress media-extension intent-layer exclusion, encrypted entries forced DEFLATED (openFd always throws IOException — native method check), build warnings routed through the Gradle logger |
| DEX nop perturbation (junk nop injection) | ⚠️ Shipped (`dexPerturb`, seed-derived deterministic) but **does not change control flow** — `nop` never reaches a decompiler's IR, so it buys byte-level fingerprinting and size, not decompilation cost. Docs re-scoped in 1.6.0; `dexPerturb` is legacy/deprecated and its implementation was removed in 1.7.0; `dexControlFlow` carries real perturbation — see releases/1.6.0.md |
| Fog/FogAssets class-name randomization (auto-extraction target hardening) | ✅ Shipped (1.2.0): decrypt class names derived from seed (`fogClassName` / `fogAssetsClassName`), different per build; keep rules generated against the exact applicationId prefix |
| Class-stage string encryption (post-R8 dex rewriting → pre-R8 ASM) | ✅ Shipped (1.5.0): `MoltObfuscateStringEncryptTask` on `Scope.ALL` class artifacts, so added decrypt calls take part in R8 dex splitting and the 65535 method-index ceiling cannot be hit; post-R8 string encryption disabled |

## Backlog / 1.6.0 closure records (by value)

| Direction | Serves | Cost | Status |
|-----------|--------|------|--------|
| ~~Config inlining~~ (rejected: no stronger protection — decrypt functions live in the same dex and are extractable; string constants are resident in memory (GC never frees) and bloat the dex. assets encryption decrypts on demand with bounded memory; stays the only scheme) | — | — | rejected |
| ~~Collect remaining java.util.logging sites into Gradle logger~~ | Warning visibility | half day | ✅ done in 1.4.0 (`BuildLog` explicit injection; 5 JUL sites cleared) |
| Promote cross-agp 9.3.0 probe rows to gate | Compatibility regression | 30 min | done in 1.4.0 (PR probes) |
| **Runtime-lookup-safe resource obfuscation** (auto-keep resources whose names are resolved at runtime via `getIdentifier`) | Real-project compatibility | 2–3 days (auto) / 0.5 day (preset + warn) | **1.6.0 done P0-1** (real-project full-feature build/startup passed 2026-12-16); 1.7.0 P0-2 classified the 21 unresolved lookups as 12 platform / 9 third-party / 0 app-owned — see releases/1.6.0.md and the [1.7.0 release notes](releases/1.7.0.md); prevents the `Resources$NotFoundException: String resource ID #0x0` class of failure |
| **Publish-artifact sensitive-data gate** (scan `jar` / `sources.jar` before publishing) | Release safety | 0.5 day | **1.6.0 done P0-2** — see releases/1.6.0.md |
| **CFF coverage fixes** (`includeClasses` defaults to project packages; `maxInstructions` 120→1000; `maxBlocks` 12→100) | Control-flow coverage on real projects | 0.5–1 day | **1.6.0 done P0-3** — see releases/1.6.0.md |
| **String-encryption strength** (key currently ships inside the ciphertext, so any string self-decrypts; move key to dex side, then hide it across classes, optionally ChaCha20 with stream diffusion) | Security | 0.5 + 1–2 + 1–2 days | **1.6.0 done P0-4** — see releases/1.6.0.md |
| **Retire `dexPerturb`** (deprecate; no independent value once `dexControlFlow` exists) + wording fixes in README/CONFIG | Capability honesty | 1 hour | **1.6.0 done (legacy)** — see releases/1.6.0.md |
| **`dexControlFlow` gains a `flatten` tier** (dex-stage CFG split + state dispatch, per-method fallback) — closes the gap vs the pre-R8 `cff`, rather than rebuilding a second perturber | Real decompilation cost at dex stage | 1–2 weeks | **1.6.0 shelved; restarted in 1.7.0 and delivered as opt-in `dexControlFlow.flatten`; current full-feature 282,703 attempted / 91,579 flattened (45,672 shared + 45,907 partitioned), D3M recovered 8,258 constant-precision methods; Pixel 4 all-class ART verify and cold start pass; conservative admission still limits coverage** — see [DEX-FLATTEN](design/DEX-FLATTEN.md) and the [1.7.0 release notes](releases/1.7.0.md) |
| CI stability: `runtime-smoke` emulator + `agp-matrix` cold-cache time | CI reliability | 1–2 days | **1.6.0 partial; 1.7.0 root cause found (2026-12-17)**: F06/AGP smoke failures were fixture dependency-resolution Maven Central 429s (kotlin-stdlib-jdk8 via firebase-crashlytics-gradle), not plugin assertions; probe workflows now prefer the GCS Maven Central mirror and await remote CI verification — see RESEARCH §12.3 |
| Additional project shapes (Compose/JNI-heavy/KMP) | Coverage of untested shapes | ~1 week | **Compose and JNI-heavy shapes covered in 1.7.0 by the existing real project** (Compose BOM, 192 `@Composable`/`setContent` source files, a Compose screen, full-class ART verify; 25 `.so`/ABI, 527 native methods, native libs unchanged); KMP not separately covered — see RESEARCH §12.4 |
| Full L2 substitution (split `2addr` arithmetic) | Control-flow coverage | 1 week | **1.8.0 goal 2**: needs liveness analysis to find a scratch register; 1.4.0 only does register-free equivalent rewrites |





## Low priority (on record)

- **PNG lossless compression** (`imagePngLosslessCompress`, pure Java: filter re-selection + Deflater level 9)
  - Positioning: **pure size optimization** — orthogonal to differentiation / anti-fingerprint (lossless does not change pixel hashes; deterministic compression keeps byte hashes identical across packages for the same source image, so it is not a differentiation mechanism)
  - Gain: 5-15% on image size; limited impact on overall APK (images are usually not the dominant part)
  - Dependencies: none (build-time pure Java); must run **before** anti-detect metadata injection
  - JPEG lossless not planned (gain <5%, needs native toolchain; existing lossy micro-compression covers it)

## Explicitly not planned

- Code virtualization (person-years of effort, commercial moat, out of scope)
- .so encryption with runtime decryption loading (third-party SDK .so loading paths are not controllable; Play review risk)
- Transparent AssetManager hook (ArtMethod replacement — AOSP-verified: entry-point offsets differ across three eras (44/28/24 on 7.0 / 8.0-11 / 12+), and 12+ ART Mainline makes the on-device ART version unpredictable; policy grey zone + unrecoverable native crashes, commercial budget item)
- 7z secondary compression (Play disallows LZMA for incremental updates; strong fingerprint signature)
- Heavy image transforms beyond existing lossy micro-compression (WebP / resource tightening belong to build configuration)

## Competitive positioning

| Competitor | Status | Relevance to molt |
|---|---|---|
| R8 | Active, built into AGP | **Layering target**, not an opponent |
| DexGuard | Active commercial product | VMP / code virtualization / native / RASP / resource encryption; app bundles supported; commercial, no public pricing |
| AndResGuard | Old upstream, active community fork 2.0.4 | APK-only; ineffective once AAB is mandatory on Play |
| AabResGuard | Archived upstream (2025-04-08) | AAB-only; unmaintained |
| Obfuscapk | Archived 2024-07 | Research-grade, no threat |
| StringFogPro | Active (2026-11) | Class-level string encryption; resources/CFF out of scope |
| Chinese packers (Bangcle/iJiami/360/LeGu) | Active, 4th-gen VMP | Runtime hardening, different track |

**Positioning**: build-time, free, verifiable. **Only dimension with a clear lead**: verifiability (unit tests / artifact assertions / device assertions / cross-version matrix / mutation checks — competitors are mostly black boxes). **Explicitly not pursued**: VMP, native `.so` protection, RASP (see above).

## Admission criteria for new features

| # | Criterion | Notes |
|---|---|---|
| 1 | **Reverse assertion** | Turning the feature off must restore the baseline (byte-level or metric-level); otherwise it is not a feature, just "looks more obfuscated" |
| 2 | **Device three-stage** | Plug into `runtime-acceptance.sh` (reflection / SPI / components / provider) |
| 3 | **No performance regression** | Measure with `am start -W` median; record the threshold in acceptance |
| 4 | **Docs in sync** | Update `docs/CONFIG`, `docs/ACCEPTANCE`, `CHANGELOG` together |
| 5 | **CI coverage** | Wire into `release-gate` where possible; only device checks may stay manual |

**#1 is the hard gate.** 1.3.0 lesson: `dexPerturb` had tests and a switch, but nobody could answer "how much harder is reverse engineering now" — no falsifiable metric.

## Boundaries of completeness

- Protection coverage is complete **on known shapes**; the missing 5% is the explicitly-not-pursued directions (VMP / native / RASP).
- **Compose and JNI-heavy shapes** are covered by the existing real project (full-feature build, all-class ART verify, a Compose screen, 25 native libraries/ABI, 527 native methods); **dynamic-feature and KMP** shapes remain unverified.
- 1.3.0 fact: sample stayed green for months; the first real project exposed 3 problems in one day (AGP 9 config failure, AAR `VerifyError`, package-private cross-package). "sample green" ≠ "usable in a project".
