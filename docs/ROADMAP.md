# Molt Roadmap / Backlog

Discussed directions and their status (including the 1.6.0 closure), ordered by value.

> 1.7.0 release notes (candidate): **[releases/1.7.0.md](releases/1.7.0.md)**; 1.6.0: **[releases/1.6.0.md](releases/1.6.0.md)**; remaining items and investigations: [RESEARCH §12](RESEARCH.md).
> Next release plan: **[PLAN-1.7.md](PLAN-1.7.md)** (draft, pending confirmation).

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
| Collect remaining java.util.logging sites (AssetsProtectionEngine etc., 8 files) into Gradle logger | Warning visibility | half day | unscheduled |
| Promote cross-agp 9.3.0 probe rows to gate | Compatibility regression | 30 min | done in 1.4.0 (PR probes) |
| **Runtime-lookup-safe resource obfuscation** (auto-keep resources whose names are resolved at runtime via `getIdentifier`) | Real-project compatibility | 2–3 days (auto) / 0.5 day (preset + warn) | **1.6.0 done P0-1** (real-project full-feature build/startup passed 2026-12-16; 21 dynamic names need business-path checks) — see releases/1.6.0.md; prevents the `Resources$NotFoundException: String resource ID #0x0` class of failure |
| **Publish-artifact sensitive-data gate** (scan `jar` / `sources.jar` before publishing) | Release safety | 0.5 day | **1.6.0 done P0-2** — see releases/1.6.0.md |
| **CFF coverage fixes** (`includeClasses` defaults to project packages; `maxInstructions` 120→1000; `maxBlocks` 12→100) | Control-flow coverage on real projects | 0.5–1 day | **1.6.0 done P0-3** — see releases/1.6.0.md |
| **String-encryption strength** (key currently ships inside the ciphertext, so any string self-decrypts; move key to dex side, then hide it across classes, optionally ChaCha20 with stream diffusion) | Security | 0.5 + 1–2 + 1–2 days | **1.6.0 done P0-4** — see releases/1.6.0.md |
| **Retire `dexPerturb`** (deprecate; no independent value once `dexControlFlow` exists) + wording fixes in README/CONFIG | Capability honesty | 1 hour | **1.6.0 done (legacy)** — see releases/1.6.0.md |
| **`dexControlFlow` gains a `flatten` tier** (dex-stage CFG split + state dispatch, per-method fallback) — closes the gap vs the pre-R8 `cff`, rather than rebuilding a second perturber | Real decompilation cost at dex stage | 1–2 weeks | **1.6.0 shelved; restarted in 1.7.0 as a P0 mainline item; D1 safety slice and D2 coverage (throw + try/catch + monitor + switch with direct case edges and switch-only lowering + fill-array-data + Android framework/basic class hierarchy + resolved reference mixes + conditional type-family admission + successor-set partitioned dispatcher fallback) passed full-feature real-project APK cold start/first screen and all-class ART verification (D3M full-feature coverage 91,579: 45,672 shared + 45,907 partitioned; D3I/D3F/D3G historical 83,321/83,249)** — see [PLAN-1.7](PLAN-1.7.md) / [DEX-FLATTEN](design/DEX-FLATTEN.md) |
| CI stability: `runtime-smoke` emulator + `agp-matrix` cold-cache time | CI reliability | 1–2 days | **1.6.0 partial; 1.7.0 root cause found (2026-12-17)**: F06/AGP smoke failures were fixture dependency-resolution Maven Central 429s (kotlin-stdlib-jdk8 via firebase-crashlytics-gradle), not plugin assertions; probe workflows now prefer the GCS Maven Central mirror and await remote CI verification — see RESEARCH §12.3 |
| Additional project shapes (Compose/JNI-heavy/KMP) | Coverage of untested shapes | ~1 week | **Compose and JNI-heavy shapes covered in 1.7.0 by the existing real project** (Compose BOM, 192 `@Composable`/`setContent` source files, Compose Categories screen, full-class ART verify; 25 `.so`/ABI, 527 native methods, native libs unchanged); KMP not separately covered — see RESEARCH §12.4 |
| Full L2 substitution (split `2addr` arithmetic) | Control-flow coverage | 1 week | unscheduled: needs liveness analysis to find a scratch register; 1.4.0 only does register-free equivalent rewrites |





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
- **Compose and JNI-heavy shapes** are covered by the existing real project (full-feature build, all-class ART verify, Compose Categories screen, 25 native libraries/ABI, 527 native methods); **dynamic-feature and KMP** shapes remain unverified.
- 1.3.0 fact: sample stayed green for months; the first real project exposed 3 problems in one day (AGP 9 config failure, AAR `VerifyError`, package-private cross-package). "sample green" ≠ "usable in a project".
