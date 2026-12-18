# molt Obfuscation Research Summary (2026-12)

Chinese: [RESEARCH.zh-CN.md](RESEARCH.zh-CN.md)

> This is the **single consolidated record** of the research conclusions; decision-vote conclusions are merged into §10. The original first-round research and the two competitor reports have been merged into this file
> (§8/§9; original source links are collected in §11).
>
> Every conclusion is marked with a **use status** (Adopted / Rejected / Pending) and an **evidence level**:
> [Measured] produced on this machine or in this repository, [Docs] explicitly stated in official documentation or source code, [Paper] a primary paper,
> [Secondary] relayed report or vendor claim, [Inference] my own analysis, unverified, [To verify] source not checked word-for-word.

## 0. Status overview

| # | Conclusion | Status | Level |
|---|---|---|---|
| 1 | AGP's default `proguard-android-optimize.txt` **does not keep `SourceFile`/`LineNumberTable`** | **Adopted** | [Measured] |
| 2 | Therefore most line-number ranges in `mapping.txt` are `0:0` (686/699 in this repository) | **Adopted** | [Measured] |
| 3 | CFF deletes `LineNumberNode` at the class stage; this is the second cause of losing line numbers | **Adopted** | [Measured] |
| 4 | At the DEX stage we can only reuse the compressed line numbers already written by R8; we cannot renumber or make up a 0 | **Adopted** | [Docs] |
| 5 | The only gate condition that may fail = **exact full-value match** within the selection set, threshold 0 | **Adopted** | [Docs]+[Inference] |
| 6 | Whole-pool matching can only be diagnostic; using it as a failure condition guarantees false positives | **Adopted** | [Docs] |
| 7 | **Character statistics cannot be a gate** (they always judge molt as "not encrypted") | **Rejected** | [Measured]+[Inference] |
| 8 | Log counts are not evidence (nothing is printed when UP-TO-DATE) | **Adopted** | [Docs] |
| 9 | `static final String` is not encrypted at all (no `visitField`) | **Resolved** (12-14, see §6.4: class-level ConstantValue channel + gate) | [Measured] |
| 10 | Encryption granularity: per-class independent random key beats the current per-app setup | **Implemented** (12-15, see §6.8) | [Measured] |
| 11 | `d0..dN` rotation of identical bodies has no real benefit | **Rejected** | [Inference] |
| 12 | Full per-site (+328 B/string) is not worthwhile | **Rejected** | [Measured] |
| 13 | White-box T-box is poor value in the string scenario (752 KB tables + code lifting) | **Rejected** | [Paper]+[Secondary] |
| 14 | per-replica (3–10 copies; R4 data is available) | **Pending (unscheduled)** | [To verify] |
| 15 | R8 uproots foldable strings entirely (only 816 B left) | **Adopted** | [Measured] |
| 16 | `-keep,includecode` is ignored by R8 9.2.4 | **Adopted** | [Measured] |
| 17 | The L1 opaque predicate is a "constant condition"; DSE solves it in 0.112 s | **Adopted** | [Measured] |
| 18 | Predicates injected post-R8 **will not** be removed by R8 | **Adopted** | [Docs]+[Inference] |
| 19 | FLT (`p=8191`, 64-bit) makes the solver time out at >120 s | **Pending** | [Measured] |
| 20 | hash/one-way-function predicates are a **false negative**, not a timeout, and do not provide hardness | **Rejected** | [Paper]+[Measured] |
| 21 | CaDeCFF uses data-flow analysis to pin down the state variable | **Adopted** | [Paper] |
| 22 | Dual XOR share / multi-region dispatcher | **Partially implemented** (dual XOR share done, D2; multi-region pending) | [Secondary] |
| 23 | VMP / native / RASP / anti-debugging / dynamic loading | **Rejected** | [Docs] |
| 24 | LLM-driven CFF deobfuscation is emerging | **Adopted** | [Paper] |
| 25 | Final artifacts should be re-parsed and verified (registers/branches/payload/handler/try range) | **Implemented** (12-15: `DexStructureVerifier`, see §6.1) | [Docs] |
| 26 | AGP 9.0 `optimized resource shrinking` / 9.1 `repackageclasses` interaction with molt | **Verified** (`R6InteractionTest`, AGP 9.1.1 and 9.3.1) | [Measured] |
| 27 | Public evidence does not support "commercial tools generally do post-R8 DEX flattening" (class-level CFF is the path supported by evidence) | **Adopted** (§8.1) | [Docs]+[Paper] |
| 28 | White-box is not a missing prerequisite for literal encryption (DexGuard has no evidence of white-box string encryption; the higher bar is native/dynamic loading) | **Adopted** (§8.2) | [Docs]+[Secondary] |
| 29 | Old implementation's default `seed` = `applicationId.hashCode()`, `deriveKey` 4×16-bit → the key can be derived from the package name | **Resolved** (12-15, see §6.8) | [Measured] |
| 30 | String-encryption self-check three states + report + evidence reuse | **Implemented** (12-15: `leakGate` / `string-gate-report.txt`) | [Docs] |
| 31 | retrace helper task (reuse AGP's built-in R8 Retrace) | **Implemented** (12-15: `retrace<Variant>DexStackTrace`) | [Measured] |
| 32 | per-site key selection (`stringEncrypt.perSitePatterns`) | **Implemented** (12-15) | [Measured] |

---

## 1. Line numbers and retrace (R1)

### 1.1 [Adopted] AGP does not preserve line numbers by default

From the **actually effective configuration** `configuration.txt` of the R8 output, AGP 8.0.2's
`proguard-android-optimize.txt` contains only the following in `-keepattributes`:

```
AnnotationDefault, EnclosingMethod, InnerClasses,
RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations,
RuntimeVisibleTypeAnnotations, Signature
```

**No `SourceFile`, no `LineNumberTable`.**

Measured on this repository's release `mapping.txt`: of 699 line-number ranges, **686 have an original line number of `0:0`**.

→ **Even without CFF, release stack traces have no line numbers to restore.** This is a separate problem from "CFF deleted the line numbers".

**Implementation**: generate/suggest `-keepattributes SourceFile,LineNumberTable` for users, and explain the reason in the documentation.
This is the **only defect in this research that users are already suffering from, that costs very little to fix, and that needs no real-device verification**.

### 1.2 [Adopted] CFF deleting line numbers is the second cause

`CffClassTransformer.kt:175` unconditionally does `iterator.remove()` on `LineNumberNode`.
Manifest verification: in the pre-R8 jar, flattened methods no longer have `LineNumberTable`, while unfattened methods in the same class still do.

**Implementation**: preserve line numbers at semantic boundaries when fixing CFF; inserted dispatcher/state instructions reuse the target block's line number.

### 1.3 [Adopted] The hard rules of the DEX stage

- You can only preserve/reuse the **compressed line numbers** R8 has already written into the DEX; you cannot renumber, and cannot change back to source line numbers (the left side of the R8 mapping is exactly this set of values).
- Inserted instructions either reuse the target block's line number or **write none** (ART carries over the previous position).
  **Never invent a new line number or write 0** — otherwise retrace silently outputs wrong line numbers, which is worse than having none.
- dexlib2 `DebugWriter` requires non-decreasing addresses; after insertion, addresses must be recomputed and written in order.

**Direct impact**: `DexControlFlowFlattener` currently **does not handle line numbers at all**; the large number of instructions it inserts will "crowd" all line numbers at their original positions. This is something that must be fixed before flatten is wired in.

### 1.4 [Adopted] Industry reference

DexCfgObfuscator takes the **post-R8** route: it preserves the minimal `LineNumber` already in the input DEX, registers a retrace task that
**reuses the original R8 mapping** and does not generate a second mapping; its README explicitly says it "cannot conjure missing source positions out of thin air".

---

## 2. Plaintext-leak gate (R2)

### 2.1 [Adopted] The only condition that may fail

Using **the transformation's own selection set** as the baseline, perform exact full-value matching on all `classes*.dex` in the final APK/AAB, with a hit-count threshold of **0**. Locate by use site (`const-string` operand / `static_values` / annotations / call-site).

### 2.2 [Adopted] Whole-pool matching is diagnostic only

The DEX string pool also holds type descriptors, member names, `source_file`, debug parameter names, annotation names and values, static initial values, and
call-site names — deciding by "whether the value is in the pool" **inevitably produces false positives**. DexCfgObfuscator makes the same split.

### 2.3 [Rejected] Character statistics cannot be a gate

The previous round proposed using "URL / path / word / base64 ratio" as gate dimensions. **This has been overturned**:

- molt's `shouldEncrypt` explicitly skips strings containing `/` (`StringEncryption.kt:237`), so URLs and paths are
  **deliberately not encrypted**; consequently triage's "URL = 0" never holds;
- molt ciphertext is **non-printable UTF-16**, so triage's `[\x20-\x7e]{5,}` window **never captures ciphertext**,
  only the deliberately retained plaintext, and thus the conclusion is always "not encrypted".

→ Character statistics can only serve as forensic triage, **not as a gate metric**.

### 2.4 [Adopted] Log counts are not evidence

`encrypted=N` only states how many items were changed; moreover, that task has `@OutputFile`, so **the log is not printed at all when UP-TO-DATE**.

### 2.5 [Adopted] Failure semantics must be layered

| Semantics | Applies to |
|---|---|
| fail | site-scoped exact hit, incomplete coverage, missing/unparseable evidence (fail closed) |
| warn/report | whole-pool matches, `resources.arsc` and assets not matched by the manifest, statistical metrics |

The escape hatch `gate=fail\|warn\|off` must be **explicit**; in warn mode the report writes `PASS_WITH_WARNINGS`, and the release script checks that field.

### 2.6 [Adopted] Increments keyed by content hash, not Gradle UP-TO-DATE

The gate task runs every time, with key = `SHA256(sorted dex hashes + config digest + tool/gate version)`;
on a hit it reuses the report and prints `reused`; missing, corrupt, or mismatched evidence always fails closed.
**Do not use the whole APK bytes as the key** (signing and alignment change).

### 2.7 [Adopted] Two prerequisite gaps (locally verified)

| Gap | Fact | Consequence |
|---|---|---|
| `static final String` not encrypted | `ClassTransformVisitors` only has `visitMethod`/`visitCode`/`visitLdcInsn`, **no `visitField`** (added 12-14, see §6.4) | plaintext stays in `static_values`; the gate turns red on its first scan |
| URLs/paths not encrypted by policy | `StringEncryption.kt:237` | the report **must not** claim "endpoints are unreadable" |

The first was ultimately solved via `visitField` — the earlier judgment that it "could not be solved by adding `visitField`" was wrong (see §3.4 and §6.4).

---

## 3. Granularity and strength of string encryption (R3)

### 3.1 [Adopted] Encryption granularity: per-class independent random key

Measured (synthetic app, 600 entries / average 28.4 characters, R8 9.2.4):

| Variant | DEX bytes | Increment per string |
|---|---:|---:|
| per-app single key (molt's status at research time / baseline) | 50,468 | **+29.4 B** |
| per-class, one key set for each of 20 classes | 69,620 | **+61.3 B** (about +40 B when trimmed to actual string lengths) |
| per-site, one method per string | 229,752 | **+328.2 B** |

**Key distinction: number of secrets vs. number of representations.**
If per-class keys are derived from the same seed, the secret is still **1** (obtain the seed and everything decrypts); only "an independent random key per class"
truly splits the secret into C shares. At research time molt was deriving a single key via `deriveKey(seed)`; 1.6 changed to a 128-bit master key + per-class key (§6.8).

→ **Default to per-class independent random keys; ≤5% high-value strings (tokens, keys, protocol fields) go per-site.**

### 3.2 [Rejected] Full per-site

+328 B/string, about +1.3–1.6 MB for 5,000 entries, and one method per string pushes up `method_ids` (limit 65,536).
Only suitable for hardened SDKs with a total of <1,000 strings.

### 3.3 [Rejected] `d0..dN` identical-body rotation

The previous round implemented `decryptVariants` (commit `0b91f5f`) and claimed "hooking one only gets 1/N".
**This claim does not hold when the method bodies are identical**: the attacker can pick any entry point; it only adds methods and maintenance surface.

→ Either delete it, or turn it into a carrier for per-class independent keys (one entry per class, each with its own key).

### 3.4 Encryption strategy for `static final String` (D4, ultimately resolved)

We cannot simply add `visitField`: both javac and R8 **inline `static final String` at use sites**.
Replacing only `ConstantValue` with ciphertext and decrypting/assigning it in `<clinit>` would still leave use sites with the constant-folded
**ciphertext without decryption**, so behavior is outright wrong. For the final approach see §6.4 / §10: the class-level ConstantValue channel (replace the initial value with ciphertext + restore in `<clinit>`).

### 3.5 [Rejected] White-box T-box

Chow white-box AES-128 tables are about **752 KB**, require about 205 table lookups per round, and are about **10×** slower (secondary data);
there is also **code lifting** — the decryptor itself can be moved wholesale, so the attacker needs no key. Only suitable for a small number of high-value keys.

### 3.6 [Pending] per-replica (3–10 copies)

The opaque data structures described in Alexandrina's cryptolux paper target **4/16-bit numeric constants**:
deduplication, shuffling, XOR once/twice/linear mapping, with multiple packer copies each re-selecting the transformations.
The number "3–10 copies" comes from a relayed account and **could not be checked word-for-word against the original** (direct PDF timed out).

Applying this technique to string keys is an **extrapolation**; the benefit is mainly resistance to constant search and pattern matching, not resistance to decryption.

### 3.7 [Adopted] Structural risks of R8 (measured)

- R8 **will not** "crack" the encryption (it does not understand the loop semantics), but it will: delete reflection-reachable entry points, inline helpers,
  copy key references to call sites, and shrink unused copies.
- Measured: after changing the use to `"str".hashCode()`, R8 folded the entire string pool away, leaving only **816 B** of DEX.
  → Whenever the result is foldable, encryption can be uprooted entirely.
- Measured: R8 9.2.4 **did not** inline a helper called 600 times, nor 600 methods each called once
  (the method bodies contain array initialization/loops). **But this result cannot be relied on**; inlining is heuristic.
- Measured: `-keep,includecode` **is ignored by R8 9.2.4** (outputs `Ignoring modifier: includecode`).

→ The only line of defense is **artifact verification**: after building, check whether the helper still exists, whether call sites still use `invoke-static`,
and whether the string pool still contains plaintext.

---

## 4. Control-flow hardening (R5)

### 4.1 [Adopted] L1 is not a "weak predicate", it is a constant condition

`const/16 v,0` + `if-eqz v,:live` + branch path — constant propagation/DCE still sees through it (1.8.0 development replaced the dead branch with an equivalent alias path; benefit unverified), **no SMT needed**.
Measured with Z3 5.5.0: proving the textbook numeric tautology `x(x+1)%2 != 0` (32-bit) takes only **0.112 s**.

### 4.2 [Adopted · Corrected] post-R8 injection will not be removed by the compiler

molt modifies DEX **after R8**; R8 cannot see the inserted instructions at all. So the problem with L1 is not "being removed by the compiler",
but "being seen through by symbolic execution". (The earlier research report's statement "will be optimized away by R8" was wrong.)

### 4.3 [Pending] FLT Fermat's little theorem predicate

| Parameters | Solving time |
|---|---|
| `p=3 / 7 / 31` (32-bit) | 0.01 / 0.03 / 0.21 s (too weak) |
| `p=8191` (32-bit, urem) | 40.4 s |
| `p=8191` (64-bit) | **> 120 s timeout** |
| `p=8191` (64-bit) but with **base constant** | **0.0003 s** (instant) |

**Cost**: about 110–130 instructions, 450–500 B per site, **needs 4–6 free registers**.

**Why pending**: register pressure is still the constraint. DEX flatten now reuses one liveness-dead
integer as the switch state (D3I), but it has no general allocator or spilling path for the 4–6
registers FLT needs. Either add that register-pressure handling, or use a construction that needs
fewer registers.

**Caveat**: FLT is a **known theorem**; anyone can write a single rewrite rule `a^p mod p → a` to bypass the solver.
It resists automated DSE, not an analyst with domain knowledge. The Z3 data are single local queries and were not re-tested on a real DEX DSE tool.

### 4.4 [Rejected] hash / one-way-function predicates

In the paper, hash produced 48/48 **false negatives** on Angr (not timeouts), while Fermat produced 48/48 timeouts.
This shows that what works is the "**unmodelable call**", not one-wayness — change the modeling and it stops working.

### 4.5 [Pending] Dual XOR share / multi-region dispatcher

From DexCfgObfuscator's engineering practice (state stored in two XOR shares, 2–4 independent sparse-switch regions).
There is **no independent verification** of the benefit, so this is marked pending.

### 4.6 [Adopted] CaDeCFF's threat model

The paper's approach: **use data-flow analysis to locate the state variable** → selective symbolic execution to recover the useful-block CFG → binary-tree code generation to backfill.
Implication: as long as state is a single variable that is repeatedly assigned and whose value determines a jump, data-flow analysis will pin it down.
This is the motivation behind "state in dual shares".

### 4.7 [Adopted] LLM deobfuscation is a new threat

Existing work uses LLMs to recognize dispatcher constructions, extract state variables, and identify predicate patterns.
**A single dispatcher + fixed predicate shapes** are becoming a free lunch for pattern recognition.

---

## 5. Positioning and boundaries (Quarkslab survey)

### 5.1 [Rejected] VMP / native / RASP / anti-debugging / dynamic loading

Quarkslab's *Practical Android Software Protection in the Wild* (2025, measured on about **2.5 million** apps)
groups almost all the techniques it catalogs into these categories: packers, anti-debugging, anti-VM, CAPTCHA, hash integrity checks, signature checks,
installer-origin checks, steganography to hide code, and dynamic DEX loading.

**These conflict with molt's positioning of "build-time, verifiable, no runtime dependency", and are explicitly out of scope.**
The research conclusion **supports** the existing positioning; no adjustment is needed.

---

## 6. Overturned previous conclusions (self-correction record)

| Previous claim | Reality | Source |
|---|---|---|
| "CFF deleting line numbers is the root cause" | More fundamental is that AGP does not keep line numbers by default; CFF is only the second layer | §1.1 |
| "Character statistics can be a gate dimension" | Always judges "not encrypted" for molt; unusable | §2.3 |
| "`d0..dN` rotation makes a hook get only 1/N" | Does not hold when the method bodies are identical | §3.3 |
| "L1 predicates will be optimized away by R8" | Injected post-R8; R8 cannot see them | §4.2 |
| "Kotlin `@Metadata` leaks class names" | There is `KotlinMetadataRewriter`; it is rewritten | Verified |
| "AAR fog classes' wide keep is a violation" | Necessary, prevents R8 from inlining the decryption away | Verified |
| "`-repackageclasses` is a violation" | Used in library build rules, not consumer rules | Verified |

---

### 6.1 [Adopted] Artifact structure verification

After rewriting, DexCfgObfuscator **re-parses the final DEX** and verifies registers, branches, payloads, handlers, and try ranges.
At the time molt only verified "can be serialized into dex", which is too coarse. DEX-layer rewriting (especially flatten) must add this layer,
otherwise errors only surface during ART verification.

**Landed 12-15**: `DexStructureVerifier` + `DexBinaryPatchWriter` re-parse after writing —
registers < registers_size, branch/switch/fill-array-data targets on instruction boundaries, switch payload 4-byte alignment,
switch element targets, try/handler boundaries, registers_size ≥ parameter register count. sample (604 methods) passes,
and real-device acceptance passes. **It does not replace ART type verification**: type merging at join points can still only surface on a real device.

---

## 6.2 A failed investigation: bisection experiments overwritten by the configuration file

After the FLT predicate was wired into `DexControlFlow`'s L1, sample's release build reported
`Invalid register: v24. Must be between v0 and v15`. I bisected four times, all in the wrong direction:

| Attempt | Result |
|---|---|
| Suspect L2's `not-int` out of bounds → add check | no effect |
| Suspect `35c` (method call) is also limited to 4 bits → widen check | no effect |
| Suspect `widen` itself → move check earlier | no effect |
| Turn off `dexControlFlow.enabled` → still fails | **wrong conclusion** |

**The truth**: `sample/app/build.gradle` line 114 already had

```groovy
dexControlFlow.enabled.set(!project.hasProperty('noControlFlow'))   // default true
```

It comes **after** the line I temporarily added and overwrites it directly. So my "turning off the switch" never took effect; the probe's
`rewriteClass was called` was **normal behavior**, not a bug.

**Lesson**: when bisecting in someone else's project, first confirm the **final effective value** of the switch, instead of assuming your line takes effect.
Three lines of `grep` would have found this; I spent four build rounds.

**Current status**: the wiring has been reverted; `v24` does come from the FLT path, but which instruction goes out of bounds is still not located
(and the `has12xOverflow` guard failed to stop it). To redo the wiring, the first step is to serialize and validate immediately after insertion,
rather than waiting for dexlib2 to fail while writing the whole dex.

## 6.3 Cost of the FLT predicate (sample measurement)

After the wiring was confirmed effective, the cost was measured (`classes.dex` **uncompressed** size):

| Build | classes.dex |
|---|---:|
| `dexControlFlow` on | 100,664 B |
| `dexControlFlow` off | 93,512 B |
| **Difference** | **+7,152 B (+7.65%)** |

This corresponds to 10,928 `mul-long/2addr` ≈ 910 sites (12 rounds of squaring unrolled per site).

**Conclusion**: +7.65% is an acceptable magnitude for dex — but this is sample (small scale, few methods);
the ratio will differ for real projects. And **runtime overhead was not measured at all**: each site does 12 rounds of modular exponentiation plus 12 modulo operations,
which may be expensive on hot paths.

**One accounting mismatch**: 910 sites × 56 instructions ≈ 51k instructions, yet the size grew by only 7.1 KB (about 0.14 B/instruction).
Possible explanations are dex compression after R8, or some instructions being reused/optimized. This difference was not investigated further — to evaluate size
precisely, count per method instead of looking at the total.

## 6.4 The evolution of D4: from "not encrypting" to adding the ConstantValue channel

**The original conclusion (retracted)**: `static final String` is not encrypted, because "javac/R8 inlines it at use sites, so changing the field's initial value is useless".

**Reason for retraction**: after reviewing competitors, this judgment turned out to be only half right —
- DexGuard's `-encryptstrings` explicitly supports field mode, **encrypting final String constants**;
- Codename One lists the "ConstantValue attribute of static final String fields" as a mandatory
  **second channel**;
- St3ix-Obfuscator reports it as a bug (issue #40).

They do not "bypass inlining"; they **handle both channels at once**: the field initial value (`static_values`) + call sites
(`const-string`). We implemented only the latter.

**The current implementation**: the field initial value is replaced with ciphertext, and `field = d("<ciphertext>")` is inserted at the end of `<clinit>`;
if the class has no `<clinit>`, one is created.

**The first implementation was wrong (retracted the same day, 12-14)**: it was written into the post-R8 dex layer
(`StaticStringValueEncryptor`), whereas string encryption had moved to the class layer before R8 on 12-09 —
that entry point's `stringConfig` was hardcoded to `null`, so **the entire block never executed**. All 6 unit tests were green,
and the probe plaintext in `sample` did indeed disappear, but that was thanks to the other channel (`const-string`).

**Current location**: class-level `StringEncryptVisitor.visitField` — the field initial value becomes ciphertext,
`field = d("<ciphertext>")` is inserted in `<clinit>`, and if the class lacks `<clinit>`, one is created.

| Item | Status |
|---|---|
| Field initial-value channel | ✅ at the class layer, processed before R8 |
| Isolated attribution | ✅ `CffProbe.ORPHAN_CONSTANT` (no call site) plaintext appears **0 times** |
| Runtime correctness | ✅ unit tests actually load the rewritten class and reflectively read back the plaintext (`StaticConstantRuntimeTest`) |
| Artifact-level gate | ✅ the manifest marks this channel with `sv:`; still being in `static_values` fails (`molt.failOnConstantValueLeak`) |
| Startup overhead | ❌ `<clinit>` does N more decryptions; not measured |
| Real device | ❌ not verified |

**Why this accident happened**: two channels, two layers, three migrations — any breakpoint would not make a test go red.
What controls cost is not "writing more tests" but **allowing only one implementation site per channel** — so the old dex-layer implementation
was deleted together with the zero-caller `buildStringEncryptConfig()`, leaving only the class-layer one.

## 6.5 The denominator of the plaintext-residue metric: 39 items of noise

The self-check kept reporting "39 of the 58 encrypted plaintexts can still be found as plaintext in the artifact"; early on this was explained as
"the same string appears in classes outside the encryption range". **The explanation was right but too general; it didn't tell us what to do.**
After comparing item by item back against the artifact:

| Category | Count | Examples |
|---|---|---|
| Media extensions | 35 | `.jpg` `.mp3` `.3gp` |
| Generator strings | 4 | `Time travelling, woo hoo!`, `FogAssets not initialized` |

None of them is a business string. Their common trait is that they are **fixed literals generated by the plugin itself**, and they appear both in
the app module (encrypted) and in generated classes of the lib/res modules (under sample configuration these two modules do not produce protected
AARs, and the `stringEncrypt` switch has no effect), so they are counted as "residue".

Even more costly is the second channel: after the media-extension table is encrypted, each generated class's `<clinit>` performs 35 extra `d()`
decryptions — encrypting `".jpg"` has no confidentiality benefit, yet pays a real startup cost.

**Changed**: `GeneratedLiterals` now references the generator's same constants (`AAPT_NO_COMPRESS_EXTENSIONS`,
junk strings, FogAssets error strings), and `shouldEncrypt` skips them by default. On sample,
`distinct` dropped from 63 to 24, self-check residue is zero, and `<clinit>` does 35 fewer decryptions.

**Lesson**: the metric gives a number; only attribution gives an action. The same "39" —
"distributed across 39 library classes that everyone uses" versus "35 are extension tables generated by the plugin itself" — leads to completely opposite decisions.

## 6.6 Decryption entry-point rotation: criteria before enabling by default

`decryptVariants` changed from 1 to **default 4** (generating `d0..d3`, call sites assigned by ciphertext hash). Before enabling it, we first defined
"what counts as effective"; otherwise it would just be another "it runs so it passes" conclusion:

- **Criteria**: the build log prints each entry's call-site count and **distinct plaintext count**; the share of the largest bucket is the upper bound for single-point hooking.
- **sample measurement**: 41 call sites → 7/2/24/8 (max 58%); 27 distinct plaintexts → 6/2/11/8 (max **40%**).
  Not the idealized 1/4, because assignment is by ciphertext hash and small samples are naturally skewed.
- **Real device**: Pixel_4 acceptance passed (`const=ok`, `raw=ok`, no FATAL) — a wrong entry name would cause an app-wide
  `NoSuchMethodError`, which is the only hard risk of this change.
- **Cost**: dex 100120 → 103644 bytes (+3.5%, 3 extra method bodies), APK size unchanged (still 42474).
- **Boundary**: at the time the JVM (jar) channel still had a single entry `d`; later the JAR channel also got `decryptVariants` (default 4).

## 6.7 P0-4 step three: ChaCha20 + streaming diffusion (implemented)

The original byte-by-byte XOR: `c[i] = p[i] ^ ks[i]`, the keystream derived only from key/nonce/position, independent per byte.
Given one known plaintext/ciphertext pair, the keystream of that length can be recovered; changing one ciphertext byte corrupts only one byte.

Changed to **ChaCha20 stream + diffusion**: split the UTF-16 plaintext into 2-byte units, `c[i] = p[i] ^ ks[i] ^ c[i-1]`,
then join back into chars (total length unchanged). The generation-side Kotlin and the generated Java decryption side implement the same algorithm
(bit for bit); the key is derived from `K` via SHA-256 (computed once in Fog's `<clinit>`). Each decryption entry carries its own set of
`qr/cb/ks` helpers (not shared; sharing would let one hook point see all entries).

Verification:
- 434 unit tests all green (new tamper assertion: changing one ciphertext byte does not decode back to the original; `buildFogSource` asserts the ChaCha20 constants and independent helpers)
- Real device Pixel_4: `const=ok`, `raw=ok`, no FATAL; `fogbench=2570ns` (single LDC + d(), steady state over 40k loop iterations)
- sample `encrypted distinct=27`, self-check residue 0, entry distribution call sites 5/25/11/5 (max 54%) / distinct plaintext 5/10/11/4 (max 36%)
- JVM: `java -cp` prints both plaintexts as usual (both channels use the same algorithm)

**Startup overhead** (the "unmeasured" item left over from D4; now there are numbers): Fog's `<clinit>` does 1 extra SHA-256;
each ConstantValue field does 1 d() at class initialization, and on sample the 4 fields are ≈ 4 × 2.6µs ≈ 10µs,
negligible relative to cold start (this is an order-of-magnitude estimate, not a cold-start benchmark).

**Newly introduced literals**: the algorithm name in `MessageDigest.getInstance("SHA-256")` appears in every Fog class,
and forms a false residue with the same-name plaintext in the app — it has been added to the `GeneratedLiterals` skip list.

## 6.8 12-15: P0+P1 key model (master key decoupled from seed, one key per class)

**Finding (research + reading code)**: `stringEncrypt`'s key is derived from `seed`, and `seed` defaults to
`applicationId.hashCode()` (library: `namespace.hashCode()`, JVM channel default 7); `deriveKey`
only produces 4 16-bit values (`SeedRandom(seed)`, 32 bits of seed entropy in total). So under the default configuration, the key can be derived from the
package name alone; the A/B/C split is just misdirection.

**P0 (implemented)**
- Added `stringEncrypt.key` (32 hex chars = 128-bit master key). If unset → a random 128-bit key is generated per build
  with a warning (the artifact is not reproducible); CI must fix it explicitly to be reproducible.
- Wired into all four channels: Android class-level encryption, GenerateFog, AAR packaging, JVM jar. `seed` still determines
  Fog class names and other randomization, but no longer determines the key.
- The old behavior on Android/JAR when not explicitly set (derived from seed) is retained only in test paths that construct the task directly.

**P1 (implemented)**
- `classKey = first 16 bytes of SHA-256(master key ‖ class name)` → `chachaKeyHex` (then expanded via SHA-256 to 32 bytes).
- Fog decryption entry signature changed from `dN(String)` to `dN(String ciphertext, String keyHex)`; Fog no longer contains
  A/B/C/KEY. The master key does not enter dex.
- Cost: the same plaintext has different ciphertext across classes → cross-class string-pool dedup is lost (within a class it is preserved).

**Measurements (Pixel 4, `fogbench` 40k loops)**
- P1 initial version (one SHA-256 per decryption, passing a 16-byte key): **7837ns**
- Passing the expanded 32-byte key instead (Fog no longer hashes): **5710ns**
- Then replacing `Integer.parseInt(substring)` with allocation-free hex decoding: **3105ns**
  → the same order of magnitude as 2570ns in 6.7; the remaining difference is the fixed cost of 64-bit hex parsing.

**Verification**
- `:plugin:test` 435 pass (deleted 3 post-R8 dead-code tests)
- Real device Pixel 4: installed successfully, `const=ok`, `lookup=ok`, `flatsem=ok`,
  `flatprobe=ok`, `raw=ok`, `fogbench=3105ns`, no FATAL
- The JVM sample prints both plaintexts as usual
- Cleanup: post-R8 `DexBinaryPatchWriter` string encryption is dead code (`PostR8ConfigFactory`
  had long set `stringEncrypt = null`); its single-argument `d(String)` is incompatible with the new signature; the implementation and related tests were deleted.

## 7. Pending items and unblock conditions

| Item | Status / unblock condition |
|---|---|
| D1 string-encryption diversification | **per-class/per-site landed** (12-15, §6.8); R4 real-project dedup data is now available; per-replica is not done |
| D2 CFF hardening tier | **closed** (chose B: dual XOR share implemented). FLT implemented but off by default (`predicateTier=flt`); general 4–6-register allocation unresolved, default-on still pending |
| D3 ordering of the three engineering items | **resolved by 1.7 scope** (R1/R2 landed; P0-1..P0-4 executed; R6 measured) |
| D4 `static final String` | **resolved**: class-level ConstantValue channel + gate, real device `const=ok` (§6.4 / §6.8) |
| AGP 9.x interaction (#26) | **verified**: AAR `-applymapping` survives AGP 9.1 default DEX repackaging when consumed; `optimizedResourceShrinking` + APK resource rewrite builds and shrank the unused probe |

### 7.1 Recommended but not yet implemented (checked 2026-12-17)

Filtered by "adopted/explicitly recommended by research, not yet in code" (code paths checked). **Added 12-15**: artifact DEX structure re-parse verification (§6.1),
gate three states + report + evidence reuse (`leakGate`), retrace task, per-site key (`perSitePatterns`). Only not-done items remain below.

**Engineering / provability**
- **Coverage / size CI gate** — first-round research (§9.2); not done.
- **R8 config-analyzer feedback loop / full mode switch self-check** — the full-mode documentation check is done (both COMPATIBILITY files); the analyzer feedback loop is still not done (depends on R8 internal report formats).

**Control flow (class-level CFF / DEX level)**
- **Multi-region dispatcher** — option C of D2; now implemented (two dispatcher regions when there are enough blocks, unit-tested).
- **Flattening methods with try/catch** — DEX-level flatten supports common shapes (exception table preserved; handler entries; unused-exception handlers). Class-level CFF implemented it too but a full-feature external project hit a real-device `VerifyError`, so it is conservatively skipped again. Only handler starts that are unconditional GOTO remain skipped (1 real method).
- **Payload relocation** (switch / fill-array-data) — DEX-level flatten now preserves switch instructions/payloads and fill-array-data/ArrayPayload; widening rebuilds those references. Switch case edges remain direct. Class-level CFF now also supports switch (1.8.0 development); `fill-array-data` is not representable in the ASM tree API.
- **alias/trampoline equivalent paths** replacing dead branches (L1 against DSE) — implemented in 1.8.0 development; benefit still unverified (§9.2).
- **switch key randomization + padding** — §9.2; not done.
- **FLT default-on** — implemented, opt-in; needs general register-pressure handling (D3I covers only one switch-state register).
- **DEX-level flatten coverage expansion** — DEX flatten is live as opt-in (91,579 methods in the current full-feature: 45,672 shared + 45,907 partitioned); the exact ART constant/liveness model, read-conflict/family-mix skips and broader API coverage remain. See [design/DEX-FLATTEN.md](design/DEX-FLATTEN.md).

**Pending / low priority**
- per-replica (3–10 copies; R4 data is available; not planned for 1.7), 3SAT opaque constants (judged likely not chosen).

---

## 8. Competitor research and capability positioning

> This section consolidates the CFF/key deep-dives, capability positioning, the 2026-12-16 capability refresh, and the entry-point investigation (the previously separate reports are folded in; sources are in §11). Update this section in place instead of creating dated snapshot files.
> P = primary (docs/source/AOSP/paper original), S = secondary (independent analysis).
> All are desk research on docs/source/papers; no commercial tools were run, and no independent benchmark of current versions was performed.

### 8.1 DEX-level / class-level control-flow flattening

**Conclusion**: public evidence does not support "commercial Android tools generally flatten DEX after R8". DexGuard's
"control-flow obfuscation" historical manuals describe a class-file pipeline (shrink/optimize/obfuscate →
convert to DEX); independent analysis (Deoptfuscator, IEEE Access 2022) describes it as level-3 opaque variables/opaque predicates,
with no dispatcher/state-machine description and no public evidence of post-R8 DEX flattening. The 2018 systematic study of
DashO / Allatori / Zelix likewise classified CFF as "in the literature but not shipped in tools".

| Tool | Level/timing | Mechanism | Public boundary |
|---|---|---|---|
| **DexGuard** | mainly class files (before R8); later versions' handling of Dalvik does not state the stage | "control flow obfuscation"; independent analysis: level-3 opaque variables + opaque predicates | no dispatcher evidence, no post-R8 flatten evidence; coverage/limitations undisclosed |
| **BlackObfuscator** | DEX level (finished dex, via modified dex2jar IR) | method-level flatten: `lookup-switch` dispatch + String state (hashed then XORed with a constant) | methods with try/exception handlers or `<init>` are skipped outright; no type analysis; public issue #24 is a reference-type VerifyError (using `Object` as `a.c6`) |
| **DexCfgObfuscator** v0.1.2 | post-R8 DEX | 2–4 independent sparse-switch regions, dual XOR state, optional verifier type/lifetime separation | the strong path requires type separation or a static pure int/void whitelist; try/switch only do block reordering; type separation rejects try/switch/monitor/`new-instance`/`check-cast`/`<init>` invoke/wide/float/long; the analyzer is dexlib2's `MethodAnalyzer` (NOT_ART), with no ART/coverage verification |
| **Obfuscapk** | APK (smali) | no CFF (ArithmeticBranch/Goto/Reorder/CallIndirection) | archived; no flatten |
| **Commercial Java tools** (2018 study) | class files | opaque predicates, try/catch insertion, instruction substitution, condition extension, block/statement reordering | 2018 versions had no CFF; current versions untested |

**Key constraint (confirmed from AOSP source)**: a shared dispatcher makes all blocks predecessors of each other; the ART verifier merges register types at each
join point using `RegType::Merge`. Reference types merge to the common superclass (BlackObfuscator #24); primitive/wide conflicts are exactly the
`v11` Conflict molt saw. Whether dispatch is a switch or an if-chain does not change this property;
class-level `COMPUTE_FRAMES` only recomputes the stack map and does not split local-variable slots. A workable DEX-level scheme needs
verifier-level type/lifetime analysis + register separation + definite assignment + a try/catch strategy + conservative fallback
(DexCfgObfuscator's shape). On the academic side, Balachandran 2016 already identified the Dalvik verifier's register type conflicts
and proposed type separation (abstract only available); CaDeCFF is a **binary** CFF deobfuscator; Deoptfuscator attacks
DexGuard's opaque predicates, not flattening.

**For molt**: `v11` is the expected consequence of a shared dispatcher, not an oversight in some guard; narrow/wide/reference kind guards
cannot cover class-hierarchy merging. Class-level CFF is the production path supported by commercial evidence.
**1.7.0 update:** DEX-level flatten is now an opt-in path in molt (`dexControlFlow { enabled; flatten }`),
following D1–D3M validation; design and limits are in [DEX-FLATTEN](design/DEX-FLATTEN.md). The observation
about public commercial evidence is unchanged.

### 8.2 Key protection for string encryption

**Conclusion**: white-box is not a missing prerequisite for literal encryption. Guardsquare's own documentation says string encryption is meant to stop
"trivial searches" and calls it, by definition, "completely reversible"; a 2023 demo showed that runtime-decrypted strings can be read with Frida;
the 2024 fact sheet lists code virtualization / RASP, not "white-box string encryption". Independent analyses
(Check Point 2018, Lexfo 2022) saw **per-class decryptor variants** + class-level key material / split logic.
XTD Whitebox (acquired by Guardsquare 2026-02) and DexProtector CryptoModule are separate products for **cryptographic keys/data**,
not literal protection. What lets commercial tools go beyond per-class is "where the decryptor lives":
DexProtector uses a native String engine (a 2023 paper observed `native String s(String)` and `se.dat`),
LIAPP uses a dynamically loaded DEX.

| Product | String technique (public evidence) | Key | per-class key / native / white-box |
|---|---|---|---|
| **DexGuard** | build-time string encryption; 2018/2022 samples show class-level decryptor variants and some logic split into the caller | class-level constants/key material (observed); KDF/length undisclosed | per-class: observed; native: undocumented (separate NDK string add-on); white-box: undocumented |
| **DexProtector** | native String Encryption Engine (2020) | undisclosed (a 2023 analysis suspected `se.dat`, unconfirmed) | native: yes; white-box: CryptoModule is separate |
| **LIAPP** | decryption method inside a dynamically loaded DEX | undisclosed | dynamic DEX + native loader |
| **DashO** | injected Java decryptor; 2023 sample uses simple bit operations, an int key passed at call time | constants adjacent to call sites, no public KDF | per-class: no evidence; white-box: no |
| **Codename One** | one synthesized decoder per class (XOR), covering LDC + ConstantValue | per-class 16-bit base (seed hashes the class name) | per-class: yes; white-box: no; source says split/scatter still to do |
| **StringFog** | generic `decrypt(cipher, key)`, default cyclic XOR | random 8-byte key per string, placed alongside the ciphertext as a literal argument | per-class: no; white-box: no |
| **StringFogPro** | random key per string; XOR/AES/custom | embedded; itself says "the key is not a cryptographic secret" | per-class: no; white-box: no |
| **DexCfgObfuscator** | per-site key + pluggable cipher SPI | embedded; itself says "the string stage is not key storage" | per-site: yes; white-box: no |
| **360 / iJiami etc.** | feature lists include string encryption | no public details | "key white-box protection" is a separate feature; the page does not say it is used for string encryption |

**Why white-box is not the right target**: white-box protects the key used inside a cryptographic algorithm; it does not prevent the decryptor from
**returning plaintext**. Calling/hooking the decryptor recovers it (ASTANA / Check Point / 2023 hook research). The bar to raise is:
the key itself is not a public value, key separation (per-class/per-site), runtime resistance (RASP/anti-hook), native/dynamic loading,
and most fundamentally — do not put secrets on the client.

**Internal finding (P0, fixed)**: reading code while doing this research revealed — the old implementation's default `seed` was
`applicationId.hashCode()`, and `deriveKey(seed)` produced only 4×16-bit (32-bit source entropy); the A/B/C split cannot
prevent "deriving the key from the package name". This was handled in §6.8 with P0+P1 (128-bit master key, per-class key, master key not in dex,
real device `fogbench=3105ns`).

**Priority order for molt**: (1) fix key entropy (done); (2) per-class/per-site key (per-class done;
per-site is only worth it for a few high-value strings); (3) native only when the threat model escalates (DexProtector does not stop hooking either);
(4) do not treat white-box as a string-protection target; if done at all, do it as a separate "cryptographic key protection" feature.

### 8.3 Competitive tiers and capability positioning

Capability comparison is meaningful only within a layer. Molt is an L2 build-time transformer;
it is not a runtime protection product. Products are grouped by where protection happens:

| Layer | Examples | Essence |
|---|---|---|
| **L3 runtime protection** | DexGuard (commercial), fourth-generation domestic packers | VMP / native protection / RASP / anti-debugging / anti-tampering; runtime adversarial defense |
| **L2 build-time deep obfuscation** | **molt**, the static pipeline of DexGuard | build-time rewriting of DEX/class/resources; the artifact is the defense and there is no runtime dependency |
| **L1 single-dimension resource tools** | AndResGuard, AabResGuard | resource names/arsc only, no code |
| **Baseline** | R8 (bundled with AGP) | shrink + renaming; the foundation |

Molt is in L2 and is one of the broader open-source implementations in that layer. It does not
participate in L3; that is deliberate (see "Explicitly not planned" in [ROADMAP](ROADMAP.md)), not a
hidden capability gap. Build-time and cold-start overhead are measured separately; recent runs show
no consistent regression (see [PERFORMANCE](PERFORMANCE.md)).

**Capability matrix.** Legend: ● explicit official capability; ◐ partial/limited or constrained by
configuration; ○ not offered or outside the product's positioning; ? not confirmed from official
material. The external columns are the 2026-12-16 official-source snapshot (sources in §11); the
molt column is updated to 1.7.0.

| Dimension | molt 1.7.0 | DexGuard | Codename One Hardening | StringFogPro | AndResGuard | AabResGuard | Obfuscapk | R8 |
|---|---|---|---|---|---|---|---|---|
| Class/method/field renaming | ● | ● | ● | ○ | ○ | ○ | ◐ | ● (baseline) |
| Component / View / Kotlin Metadata renaming | ● | ? | ? | ○ | ○ | ○ | ? | ○ |
| Resource names / arsc / styleable / style | ● APK+AAB | ● resource names/files/XML attributes | ? | ○ | ● APK | ● AAB (archived) | ◐ | ◐ resource shrink |
| String encryption | ● class-level, ChaCha20, per-class key, optional per-site, ConstantValue | ● data encryption / strings | ● | ● class-level AES/XOR/custom, ConstantValue, per-string key | ○ | ○ | ◐ | ○ |
| assets / res-raw encryption | ● assets + res/raw (limits below) | ● asset/resource/native encryption | ○ | ○ | ○ | ○ | ? | ○ |
| Control flow / CFF | ◐ class-level CFF production; DEX flatten opt-in, 91.6k methods in the current real full-feature run, default cap 500 | ● control flow / code virtualization | ● control-flow transforms | ○ | ○ | ○ | ? | ○ |
| VMP / code virtualization | ○ | ● | ○ | ○ | ○ | ○ | ? | ○ |
| RASP / anti-debugging / anti-tampering | ○ | ● | ○ | ○ | ○ | ○ | ? | ○ |
| native `.so` protection | ○ | ● (NDK add-on) | ○ | ○ | ○ | ○ | ? | ○ |
| Artifact channels | APK/AAB/AAR/JAR | APK/AAB (AAR/JAR not confirmed here) | cross-platform app outputs | APK/AAR | APK | AAB | APK | APK/AAB |
| Engineering / AGP compatibility | ● 8.0.2–9.3.1 matrix, Baseline/Crashlytics, real-project checks | ● commercial toolchain | ● enterprise framework | ◐ string plugin | ◐ community fork | ○ archived | ○ | ● official |
| Verifiability / public test evidence | ● unit/TestKit, artifact assertions, device runs, matrix, real-project validation | ○ closed, limited public detail | ? | ◐ README claims 24/24 | ○ | ○ | ○ | ● official tests |
| Maintenance / license | active, Apache-2.0 | commercial, paid support | enterprise framework | active, open source | community fork active; upstream old | archived | archived | official |

**Capability changes since 1.5.0**

| Dimension | 1.5.0 or earlier | Now (1.6.0/1.7.0) | Effect on the gap |
|---|---|---|---|
| String-key location | **in the ciphertext prefix** (copying it decrypts; strength 0) | 128-bit master key + per-class derived key (master key not in dex); ChaCha20 + stream diffusion; optional per-site key | from "far weaker than any competitor" to on par with StringFog; still weaker than DexGuard white-box |
| Same plaintext → same ciphertext | yes | same layer/class yields the same ciphertext (deduplication within class); across classes the per-class key differs; per-site sites differ | cross-class/site differentiation improved; frequency analysis within a class remains visible |
| Decryptor entries | single `d()` | **four entries (`d0..d3`) by default**, configurable; JAR follows; rotation only reduces single-entry hooking, it does not split the secret | improved, but not white-box; hooking one entry reaches about 36% of the deduplicated sample plaintext |
| CFF method cap | 120 instructions / 12 blocks | **1000 / 100** | old values caused nearly every real business method to be skipped; this was the main part of the gap |
| CFF class coverage | internal names had to be listed | **empty `includeClasses` uses `projectPackagePrefixes`** | sample: 5 explicit methods / 77 automatic methods (after junk exclusion, 5 methods out of 30 candidates) |
| CFF loop methods | skipped by default | processed by default, with a warning | business methods almost always have loops; the old default made coverage approach zero |
| DEX-level flattening | none | 1.7.0 opt-in path, real full-feature 91,579 methods, conservative admission; see [DEX-FLATTEN](design/DEX-FLATTEN.md) | closes the class-vs-post-R8 gap where enabled, but it is not on by default and still skips many shapes |

**Honest conclusion**

- String encryption is now on par with open-source products in the same track (per-class key +
  ChaCha20 + ConstantValue + optional per-site), but still clearly weaker than DexGuard's white-box
  approach; per-site is off by default and resistance to dynamic analysis is limited.
- Much of the control-flow gap came from old defaults rather than missing capability. After those
  defaults were fixed, class-level CFF became usable; 1.7.0 additionally exposes DEX-level flatten as
  an opt-in path with conservative admission, not a guarantee for every method.
- The fundamental difference from commercial L3 (DexGuard and domestic hardening) is unchanged:
  VMP, native protection and RASP are still out of scope.

**Why verifiability is the real differentiator.** Most competitors are black boxes: it is hard to
know whether disabling a switch changes the artifact, whether it introduces a VerifyError, or whether
it keeps working across AGP versions. Molt turns each capability into a falsifiable assertion:

- the current unit/TestKit suite is 531 tests (0 failures, 16 skipped at the 2026-12-18 snapshot), plus
  artifact assertions, device runs, the AGP matrix and real-project checks;
- each new capability has a negative assertion: switching it off must restore the baseline, otherwise
  it is not considered delivered;
- deterministic DEX output (SHA-256) and cross-AGP runs make regressions visible.

This addresses "can the obfuscator be trusted?", which is the one place where molt has a clear lead
over closed commercial products; it is also usually missing from open-source competitors such as
AndResGuard and Obfuscapk.

**Boundaries.** If the requirement is resistance against professional reverse engineering, dynamic
instrumentation, Frida, or repackaging detection, molt is not that layer; DexGuard or domestic L3
hardening is. That is not "not implemented yet" but an explicit ROADMAP decision:

- VMP: person-years of investment and a commercial moat;
- `.so` encryption plus runtime decryption: third-party SDK load paths are not controllable, and Play
  review risk exists;
- transparent AssetManager hooking: the three Android generations differ in entry offsets,
  ART Mainline from 12+ makes device behavior unpredictable, and it is a policy grey area with
  unrecoverable native crashes.

Molt's value proposition is **free, build-time, verifiable, engineering-friendly**; it should not be
compared with VMP on "who is stronger".

### 8.4 External capability refresh (2026-12-16)

> This subsection keeps the 2026-12-16 official-source refresh. Product capabilities can change;
> the sources are listed in §11. The current molt delivery status is in the 1.7.0 release notes.

| Product | Official status on 2026-12-16 | Key capabilities (official wording) |
|---|---|---|
| **DexGuard** | commercial product, continuously released | official pages list data encryption, control-flow obfuscation, code virtualization and name obfuscation; the discovery page adds reflection/virtualization and RASP checks (emulator/root/certificate/hook detection). Official material also describes resource-name, resource-file, asset, XML-attribute and native-library protection; app bundles supported since 8.3, improved in 9.1 |
| **AndResGuard** | the original WeChat project is old; the active implementation is the community fork `lalakii/AndResGuard` | APK resource obfuscation; the fork's 2.0.4 (2026-09-24) supports Gradle 8.14.5 / AGP 8.13.2 and v3/v4 signing. AAB is not its primary use |
| **AabResGuard** | **archived** (2025-04-08) | AAB resource obfuscation and size reduction; read-only; no class/string/CFF capability |
| **Obfuscapk** | **archived** (2024-07-27) | research-oriented black-box Android APK obfuscator; not an AAB or modern AGP solution |
| **StringFogPro** | active (README updated 2026-11) | class-level ASM string-literal encryption; APK/AAR, Java/Kotlin, AES/XOR/custom algorithms, ConstantValue path, per-string key, package filters; README claims 24/24 tests. It is not a resource/CFF suite |
| **Codename One Hardening** | Codename One enterprise layer; documentation maintained | official docs describe class/member renaming, string encryption and control-flow transforms before the cross-platform build. It is not an Android resource/four-channel tool |
| **R8** | Google/AGP built-in, active | shrink, optimize, class/member renaming, resource shrinking; not resource-name/string/asset encryption or CFF |

**Evidence from the 1.6.0-era full-feature validation.** On 2026-12-16, all opt-in capabilities were
enabled on a real multi-module project (APK and AAB; Pixel 4 / Android 13 and OnePlus / Android 16):

- CFF: 500 methods flattened (5043 candidates; the default cap was reached); 28 loop-bearing methods.
- per-site: 9 call sites; `obfuscateAttrNames`: 2231 attrs renamed.
- Junk Activity: 5 generated and merged into the Manifest.
- String self-check: 141 residual strings among 6499 encrypted plaintext entries; 3 ConstantValue
  entries still in `static_values` (default `warn`).
- Dynamic `getIdentifier`: 57 resource names scanned, 36 kept, 21 unresolved and typed.
- res/raw: 1 file encrypted; one `openRawResource(int, TypedValue)` call site was still not rewritten.
- Crashlytics merged-mapping upload wiring and Baseline Profile `.prof/.profm` synchronization were
  both confirmed.
- APK and AAB both started on devices; the AAB universal APK started on the Pixel 4; no
  FATAL/VerifyError. The boundaries above still required business-path checks.

This shows that molt's verifiability is not marketing talk, and also that molt is not yet a
"white-box" product whose every runtime path has been proven safe. **Since this snapshot, 1.7.0 has
closed the strict string gate (P0-1), dynamic lookup and typed raw (P0-2), and the CFF budget
(P0-3);** the release notes are the current record, and the remaining limits are listed there.

**How to choose**

| Requirement | More suitable tool |
|---|---|
| Runtime defense against professional reverse engineering, Frida/dynamic debugging, repackaging, VMP/native/RASP | DexGuard or domestic L3 hardening |
| Unified Android APK/AAB/AAR/JAR build-time obfuscation with resources, strings, assets, control flow and verification in one place | **molt** |
| String encryption only, with class-level AES/ConstantValue | StringFogPro |
| Cross-platform unified renaming/strings/control flow | Codename One Hardening (evaluate its commercial/enterprise offering) |
| APK resource obfuscation only | AndResGuard community fork (note upstream maintenance risk) |
| New AAB resource obfuscation | AabResGuard is not recommended for new projects (archived) |
| Research or historical samples | Obfuscapk is archived and not for production |

**Recommendations from that review**

1. **Positioning:** emphasize "L2 coverage + engineering + verifiability", not "stronger than
   DexGuard" or "dynamic protection".
2. **Technical priorities at the time:** global CFF coverage/default cap, dynamic resource lookup and
   TypedValue raw reads, string self-check residuals, full-flavor/business-path validation. 1.7.0
   addressed several of these; current open items are in the release notes.
3. **Still not doing:** VMP, native runtime protection, RASP, anti-debugging. These are product
   boundaries, not hidden defects.
4. **Support risk:** commercial products come with support contracts; molt is Apache-2.0 community
   software. A commercial release must assign maintainers and upgrade responsibility internally.

### 8.5 String-encryption entry-point investigation (historical)

In December 2026 a real project (AGP 9.3.1 / Gradle 9.5, seven dex after R8, some dex at 65535/65536
method ids) failed during full string-encryption integration: `InstructionWriter.writeUshort` threw
`Unsigned short value out of range: 65536`. R8 allows method_ids to reach 65535; molt's post-R8 stage
added a decryptor reference and pushed an already-full dex over the 16-bit method-index limit. DEX
has no jumbo method-index instruction, so the problem cannot be patched at the dex stage.

Most public and commercial implementations avoid this by encrypting string literals at the
class/R8-pre stage, so the decryptor call is included when R8 calculates dex splitting: StringFog and
StringFogPro use class-level ASM; Codename One uses class-level ASM and skips oversized literals;
DexGuard historically runs inside the class/R8 pipeline and advises limiting encryption scope when
limits are hit; patents CN114741715A / CN111400736A describe class-level Transform API interception.
At the time molt was the only one working post-R8 — hence the failure.

**Resolution.** Class-level encryption is the correct architecture. On 2026-12-09 the app-channel
string encryption moved to the class layer (ASM, `Scope.ALL`); R8 now accounts for the added decrypt
calls during dex splitting, and post-R8 string encryption was disabled. The 1.6.0 key model and
ConstantValue path, and the 1.7.0 strict leak gate, were built on that class-level implementation.
See §3 and §6 in this document.

**Related runtime-name-lookup finding.** Resource-name obfuscation conflicts with libraries that
look resources up by name at runtime. In one real project a third-party debug-panel library called
`getIdentifier`, and after resource renaming `getString(0)` threw `Resources$NotFoundException`; the
panel could not open. This is an inherent cost of resource renaming, not a bug; the standard fix is
to keep the affected resources in `keep.xml` (molt's `keepXmlFiles`). 1.6.0 P0-1 added automatic
scanning of `getIdentifier` constants for APK/AAB; libraries needing stronger guarantees can still
declare `keep.xml`.

### 8.6 Uncertainty and unverified claims

- There is no public information about the current internal implementation of closed-source products
  such as DexGuard / DexProtector / LIAPP (KDF, key length, native involvement, whether WBC is
  integrated); the 2018–2023 analyses examined specific version samples, not product documentation.
- No evidence was found of commercial tools doing post-R8 DEX flattening — "no evidence" does not
  mean "does not exist".
- DexCfgObfuscator's type analysis is dexlib2's, with no ART-side verification or coverage data;
  BlackObfuscator's coverage and stability statistics are also absent.
- These conclusions come from desk research on documentation/source/papers: no commercial tool was
  run, and no independent benchmark of current versions was performed.
- Most public technical details predate 2024; current versions may differ.
- DexGuard's current version, pricing, AAR/JAR support and internal implementation were not
  independently verified here; AndResGuard's upstream history was not separately confirmed; the
  StringFogPro JAR support and test evidence rely on its README; Codename One's control-flow strength
  and Android resource coverage are not described by official material; there is no same-app,
  same-build, same-device benchmark against any competitor.

## 9. Conclusions and disposition of the first-round research (2026-12-11)

> The original process record has been merged into §1–§7 and this section (line numbers, gate, dual share, FLT, boundaries, self-corrections, etc.).
> Here only two kinds are added: the **implementation status of the seven improvements**, and the items raised at the time that no other section has absorbed.

### 9.1 Status of the seven first-round improvements

| # | Recommendation at the time (2026-12-11) | Current status |
|---|---|---|
| 1 | Preserve line numbers + retrace support | **Landed**: CFF preserves line numbers (line numbers travel with the original instructions); when the artifact lacks debug info, prompt to add `-keepattributes SourceFile,LineNumberTable` |
| 2 | Plaintext-leak gate | **Landed**: self-check + `molt.failOnConstantValueLeak` (R2) |
| 3 | L1 predicate → a DSE-resistant form | **Implemented, opt-in**: `predicateTier=flt` (needs 4–6 free registers; default remains `xorShare`) |
| 4 | state → dual XOR share | **Implemented** (D2) |
| 5 | Multi-region dispatcher | not done (option C of D2, benefit unverified) |
| 6 | Support flattening try/catch methods | **Landed**: DEX-level flatten preserves exception tables and supports handler entries, including R8 handlers without `move-exception`; class-level CFF also supports it in 1.8.0 development |
| 7 | Payload relocation (fill-array-data / switch) | **Landed at DEX level**: switches and fill-array payloads are preserved and re-bound during register widening; switch case edges remain direct. Class-level CFF also supports switch in 1.8.0 development; `fill-array-data` is not representable in the ASM tree API |

### 9.2 Items not yet absorbed by other sections

- **alias/trampoline paths**: DexCfgObfuscator replaces dead branches with "reachable equivalent alias/trampoline paths";
  molt's L1 now uses an alias path in 1.8.0 development (both paths write the same value). Benefit still unverified.
- **switch key randomization + padding**: DexCfgObfuscator encodes switch keys with 32-bit random values and adds padding;
  molt implements this in 1.8.0 development: state keys are distinct random 15-bit values (the `const/16` bound) with deterministic NOP padding before the payload.
- **3SAT opaque constants** (Moser 2007): turn constants into a form where "solving requires solving 3SAT"; the judgment at the time was
  "we know the path exists, but will most likely not choose it" (runtime computation + size).
- **R8 config analyzer**: the official tool provides a config analyzer to count overly broad keep rules; molt has not wired this feedback loop.
- **R8 full mode**: confirmed the documentation does not guide users to keep `android.enableR8.fullMode=false`; both COMPATIBILITY files now say not to disable it.
- **Incremental evidence + checksum + coverage/size CI gate**: of these, self-check/leak gate already exist; the coverage/size gate does not yet.
- **Attacker-triage character statistics**: the first round suggested using it as a gate dimension; rejected by R2 (it always judges "not encrypted" for molt),
  and kept only as forensic triage (see §2.3 / §6.2).

## 10. Decision-vote record

> This section preserves the research-map constraints, the conclusions of the 10 decision votes, and the key evidence; original source URLs are in §11.

### 10.1 Map constraints and scope

- **Domain**: Android build-time obfuscation — compile-time rewriting of DEX/class/resources; the artifact is the protection, with no runtime dependency.
  Anti-debugging / RASP / anti-VM / VMP / native protection / dynamic DEX loading are all out of scope.
- **Hard constraints**: the repository is public; votes must not contain real project names, package names, internal paths, or device serial numbers; conclusions must carry source URLs,
  distinguish primary facts from secondary inference; personal projects that are unverified get a credibility labeling.
- **Deliverable**: an executable improvement list (basis, cost, risk, acceptance criteria), summarized into the decision record in §10.

### 10.2 Vote status and conclusion summary

| Vote | Status | Conclusion |
|---|---|---|
| R1 line numbers and retrace | Closed (landed in 1.6) | Two layers: AGP's default keepattributes lacks `SourceFile`/`LineNumberTable` (measured mapping: 686 of 699 entries have original line number 0:0) — there are no line numbers even without CFF; CFF also deletes `LineNumberNode`. Fix order: add keepattributes first, then fix CFF to preserve LNT. The DEX stage can only reuse compressed line numbers already written by R8; inserted instructions reuse the target block's line number, and **must not create new line numbers/0** |
| R2 plaintext-leak gate | Closed (landed in 1.6) | The only thing that may fail: using the transformation's own selection set as baseline, exact full-value matching on all `classes*.dex` in the final APK/AAB, threshold 0. Whole-pool matching is diagnostic only; **character statistics cannot be a gate**; log counts are not evidence (not printed when UP-TO-DATE); failure semantics layered; increments by content hash; two prerequisite gaps (ConstantValue, URLs deliberately unencrypted) |
| R3 constant diversification | Closed (landed in 1.6) | Default per-class independent random key, ≤5% high-value strings per-site; measured per-string increments +29 / +40–61 / +328 B; `d0..dN` identical-body rotation has no benefit; white-box has poor value; R8 uproots foldable strings, `-keep,includecode` is ignored |
| R5 DSE-resistant opaque predicates | Closed (D2 adopted B) | Corrected premise: post-R8 injection is not deleted by R8; it is seen through by symbolic execution. Z3 5.5.0: `x(x+1)%2!=0` 0.112 s; FLT p=8191 (64-bit) >120 s timeout; FLT base constant 0.0003 s solved; hash type 48/48 false negatives. FLT is about 110–130 instructions, 450–500 B/site, needs 4–6 free registers |
| R4 cost of giving up dedup | Measured | Tooling in place (manifest `cnt:` line + `scripts/dedup-cost.py`); sample: 30 plaintexts / 53 occurrences / 23 duplicates → about +1.0–1.4 KB. Real-project baseline (1.6 full-feature): 6499 distinct / 14964 occurrences / 8465 duplicates; full randomization would add about 0.75–1.1 MB |
| R6 R8 interaction | Closed (1.7 P0-4) | AAR package with `-applymapping` pins its private method name; an app consuming that AAR under AGP 9.1.1 builds, and its R8 mapping puts an `allowobfuscation` probe class in the default package (default repackageclasses active). `shrinkResources` + `optimizedResourceShrinking` + bundle resource obfuscation builds; referenced string is renamed, unused string is shrunk away. Probes: `R6InteractionTest` / `moltObfuscateAgpCompatR6Test`; gate: feature-probe `r6-probe` job. No downgrade was required |
| D2 CFF hardening tier | Closed (implemented) | Chose B: split state into two XOR shares; the FLT predicate was later implemented as opt-in (`predicateTier=flt`, off by default); C/D unverified |
| D4 static final String | Closed (decision overturned) | Originally chose C (explicitly do not encrypt and record it as a limitation); overturned and landed 12-14: class-level ConstantValue channel + gate, real device `const=ok` (see §6.4, §6.8) |
| D1 string-encryption diversification | Resolved for 1.7 scope (per-class/per-site) | Per-class keys, optional per-site and `decryptVariants` default 4 are in; R4 data is available; per-replica remains unscheduled |
| D3 the three engineering items | Resolved | 1.7 scope is fixed; R1/R2 landed in 1.6 and the R8 checkup (R6) is now closed by P0-4 probes |

**Vote status**: R4 data is now available; D1's per-class/per-site part has landed and its per-replica branch is unscheduled; R6 and D3 are closed as of 1.7 P0-4.
**D4's old decision has been overturned by the implementation**; §6.4 / §6.8 prevail.

### 10.3 Key evidence

**R1 line numbers and retrace.** AGP 8.0.2's default `proguard-android-optimize.txt` `-keepattributes` does not contain
`SourceFile` / `LineNumberTable`; of the actual 699 mapping intervals, 686 have original line number `0:0`. CFF additionally deletes
`LineNumberNode`. The fix order cannot be reversed: add keepattributes first, then preserve CFF line numbers. At the DEX stage, inserted instructions must reuse
the target block's line number or simply write none; they must not create new line numbers/0 (otherwise retrace silently outputs wrong line numbers); `DebugWriter` requires non-decreasing addresses.
In industry, DexCfgObfuscator reuses the original R8 mapping and does not generate a second mapping. 1.6 has landed the debug-info coverage warning,
CFF line-number preservation, and two retrace tasks (app/AAR).

**R2 plaintext-leak gate.** The only thing that may fail is exact full-value matching within the selection set (threshold 0); whole-pool matching is diagnostic only; character statistics cannot be
a gate (molt's policy skips URLs/paths and pure identifiers, and ciphertext is non-printable, so statistics always judge "not encrypted"); log counts are not evidence
(the task does not print when UP-TO-DATE). Failure semantics are layered: site-scoped exact hit / incomplete coverage / missing or unparseable evidence → fail;
whole-pool matches, resource tables and assets not in the manifest, statistics → warn/report; `gate=fail|warn|off` is explicit, and warn writes
`PASS_WITH_WARNINGS`. The whitelist must reuse the transformation's same decision function. Increments use sorted dex hashes + config digest +
tool/gate version, not whole-APK bytes (signing/alignment change); on a hit the report is reused, and missing/corrupt evidence fails closed.
As soon as the gate went live it exposed two prerequisite gaps: `static final String` unencrypted, and URLs deliberately unencrypted. 1.6 has landed
the two check sets (APK/AAB and AAR/JAR class-file), evidence reuse, and real-leak/empty-manifest fixtures per this design.

**R3 constant diversification.** Measured (R8 9.2.4 synthetic app, 600 strings / 17,031 characters total / average 28.4 characters):
PerApp single key + shared helper 50,468 B (+29.4 B/string); PerClass, one key set for each of 20 classes, 69,620 B (+61.3 B/string,
about +40 B when normalized by string length); PerSite, one method per string + 3 int arrays, 229,752 B (+328.2 B/string); extrapolated to
5,000 entries/100 classes, about per-app +145 KB, per-class +200 KB, per-site +1.3–1.6 MB. Key judgments:
if per-class keys are derived from the same seed, the secret is still 1 share; `d0..dN` identical-body rotation has no real benefit; per-site is limited by engineering effort —
it prevents "one key fits all" rather than preventing decryption; white-box has poor value in the string scenario (Chow white-box AES-128 tables about 752 KB,
about 10× slower, code lifting exists). R8 risks: it will not "crack" the encryption, but will delete reflection entry points / inline helpers / copy key references /
shrink unused copies; foldable strings are uprooted entirely (measured DEX left at only 816 B), `-keep,includecode` is ignored by R8 9.2.4;
only artifact verification or post-R8 processing can help. Evidence boundaries: the 3–10 copies figure was not checked word-for-word, the paper targets numeric constants,
and the DEX numbers come from a synthetic app. 1.6 has landed per-class independent keys, per-site, keeping the master key out of dex, and artifact self-check.

**R4 giving up string-pool dedup.** Tooling: manifest `cnt:<digest>:<count>:<length>` + `scripts/dedup-cost.py`.
sample googleRelease: 30 distinct plaintexts, 53 occurrences, 23 duplicates; randomizing all is estimated at +1.0–1.4 KB; the most repeated
string appears 19 times (length 15). Supports `--keep-high N` to randomize only low-frequency strings. Real-project baseline (1.6 full-feature): 6499 distinct / 14964 occurrences / 8465 duplicates; full randomization would add about 0.75–1.1 MB.

**R5 DSE-resistant opaque predicates.** Z3 5.5.0 measured: `x(x+1)%2 != 0` 0.112 s; FLT p=3/7/31 are 0.01/0.03/0.21 s;
FLT p=8191 (32-bit) 40.4 s, (64-bit) >120 s; FLT with a constant base solves in 0.0003 s; pure hash gives 48/48 false negatives.
Recommended main option: FLT (p=8191, 64-bit, 13 rounds of square-and-multiply, about 110–130 instructions / 450–500 B per site);
option B bit-loop popcount (about 150 instructions / 600 B); option C time/identity seeds are only valid against static symbolic execution.
DEX hard constraints: `const-wide` 10 B, `const/16` 4 B, `if-eqz` offset only ±32K code units; long arithmetic has no immediates;
the biggest engineering constraint is registers (FLT needs 4–6 free registers; DEX flatten can reuse one dead integer for its switch state, but there is no general 4–6-register allocator or spilling path).
Detection tools: DeBogus/CaDeCFF remove L1 instantly and most likely time out on FLT; Julian has no primary source and is not accepted.
Caveat: FLT's known theorem can be bypassed by a domain-specific rewrite; the Z3 data are single local queries and were not re-tested on a real DEX DSE tool.

**R6 R8 interaction.** Verified: `-repackageclasses` is in library build-time rules, not consumer rules, so it is not a violation.
AGP 9.1's default DEX repackageclasses was measured with `R6InteractionTest`: an AAR package built with
`aarPackage.mappingFile` (`-applymapping`) pins a private method name; a consumer app built on AGP 9.1.1 consumes
that AAR and its mapping places an `allowobfuscation` probe class in the unnamed package, confirming the default
repackaging is active. The repository's resource obfuscation was measured with `shrinkResources=true` and
`android.r8.optimizedResourceShrinking=true`: the release APK builds, a referenced string is kept and renamed in
`resources-mapping.txt`, and an unreferenced string is removed by shrinking. Both probes run on AGP 9.1.1 and
9.3.1; `moltObfuscateAgpCompatR6Test` is wired into the feature-probe `r6-probe` job (required by release-gate),
and `tools/agp-compat.sh` reports R6 for AGP 9.1+. No silent skip or downgrade was needed.

### 10.4 Decision votes (D1–D4)

- **D2 (CFF hardening tier)**: chose B — split `state` into `stateA`/`stateB`, with `stateA ^ stateB == block number`;
  each jump writes two shares, dispatch does `ILOAD/ILOAD/IXOR/TABLESWITCH`; `push` extended to SIPUSH.
  Implemented, with 13 unit tests covering semantics and shape verification. The FLT predicate was later implemented as opt-in (off by default); C (multi-region),
  C (multi-region) is now implemented in class-level CFF (two dispatcher regions when there are enough blocks, unit-tested), and D (try/catch) landed in 1.8.0 development (DEX-level flatten supported it earlier).
- **D4 (static final String)**: the original choice C (do not encrypt and record as a limitation) was overturned. Finally implemented the class-level
  ConstantValue channel (initial value becomes ciphertext + `<clinit>` restore), with an artifact gate; pitfalls documented in §6.4.
- **D1 (string-encryption diversification)**: the R3 direction has landed per-class independent key + per-site; R4 real-project data is available
  and `decryptVariants` (default 4) still exists as entry rotation; per-replica is not planned.
- **D3 (the three engineering items)**: R1/R2 landed in 1.6; R6 is closed by 1.7 P0-4; 1.7 scope is recorded in the roadmap.

### 10.5 Not yet specified / Out of scope (original map)

- Not specified: how far arsc obfuscation can go in the AAB era, completeness of runtime reads of encrypted assets;
  the real-device verification plan for flatten (a task, device-dependent); register quota (the conflict between R5's 4–6 and per-class key insertion);
  the disposition of "entry rotation"; the gate's cross-channel coverage boundary for resource tables and assets; whether a "characterizability" metric is needed after R2 rejected character statistics.
- Out of scope: anti-debugging/RASP/anti-VM; VMP/code virtualization; native protection and runtime decrypted loading of `.so`;
  dynamic DEX loading / hiding code in assets (review risk and uncontrollable native crashes).

## 11. References

**Official documentation**
- DEX format — https://source.android.google.cn/docs/core/runtime/dex-format
- Dalvik bytecode — https://source.android.google.cn/docs/core/runtime/dalvik-bytecode
- AAB format — https://developer.android.google.cn/guide/app-bundle/app-bundle-format
- R8 keep rules — https://developer.android.com/topic/performance/app-optimization/keep-rules-overview
- R8 full mode — https://developer.android.com/topic/performance/app-optimization/full-mode
- R8 optimization (incl. 64K) — https://developer.android.com/build/multidex
- keepattributes global options — https://developer.android.com/topic/performance/app-optimization/global-options
- Library author optimization requirements — https://developer.android.com/topic/performance/app-optimization/library-optimization
- retrace — https://developer.android.com/topic/performance/app-optimization/troubleshoot-the-optimization
- Gradle incremental builds — https://docs.gradle.org/current/userguide/incremental_build.html

**Tools and implementations**
- DexCfgObfuscator — https://github.com/w296488320/DexCfgObfuscator
- DexCfgObfuscator Chinese documentation — https://github.com/w296488320/DexCfgObfuscator/blob/main/doc/README_CN.md
- StringFog — https://github.com/MegatronKing/StringFog
- android-security-handbook (with triage scripts) — https://github.com/harshdhamaniya/android-security-handbook
- smali / dexlib2 — https://github.com/google/smali
- ProGuard configuration and optimization — https://www.guardsquare.com/manual/configuration/usage

**Papers**
- Quarkslab, *Practical Android Software Protection in the Wild* — https://blog.quarkslab.com/practical-android-software-protection-in-the-wild-an-appetizer.html
- CaDeCFF — https://dl.acm.org/doi/pdf/10.1145/3545258.3545269
- Anti-DSE opaque predicates (2025) — https://www.sciencedirect.com/org/science/article/pii/S1546221825005065
- Bi-opaque predicates (IEEE 2018) — https://ieeexplore.ieee.org/abstract/document/8416525
- Collberg et al. 1998 — https://dl.acm.org/doi/10.1145/268946.268962
- Kovacheva, *Efficient Code Obfuscation for Android* — https://www.cryptolux.org/images/9/94/Alexandrina-thesis.pdf
- IAIT 2013 conference version — https://link.springer.com/chapter/10.1007/978-3-319-03783-7_10
- CoT-based deobfuscation — https://arxiv.org/html/2604.15390
- Android software protection taxonomy — https://dl.acm.org/doi/pdf/10.1145/3757735
- Hybrid Code Lifting on Space-Hard Block Ciphers — https://tches.iacr.org/index.php/ToSC/en/article/view/9861

**Other**
- R8 retrace documentation — https://r8.googlesource.com/r8/+/refs/heads/main/doc/retrace.md
- Alibaba Cloud RUM symbol table documentation — https://www.alibabacloud.com/help/en/cms/cloudmonitor-2-0/symbole-table-file-overview
- White-box code lifting patent — https://patents.google.com/patent/US20150312042A1/en

**Original sources for the competitor and first-round research** (the previously scattered reports were merged into §8/§9 and then deleted; links taken from the original reports)

*Competitor research · control-flow flattening (originally research/2026-12-control-flow-flattening-competitors.md)*
- reference card 6.0.24 — http://ftp.icm.edu.pl/packages/Hacked%20Team.git/core-android/RCSAndroid/antlibs/DexGuard6.0.24/docs/refcard.html
- DexGuard manual — http://ftp.icm.edu.pl/packages/Hacked%20Team.git/core-android/RCSAndroid/antlibs/historic/DexGuard5.5.72/docs/introduction.html
- Zelix flow obfuscation — http://www.zelix.com/klassmaster/featuresFlowObfuscation.html
- Allatori flow obfuscation — https://allatori.com/features/flow-obfuscation.html
- method_verifier.cc — https://android.googlesource.com/platform/art/+/refs/heads/main/runtime/verifier/method_verifier.cc
- reg_type.cc — https://android.googlesource.com/platform/art/+/refs/heads/main/runtime/verifier/reg_type.cc
- register_line.cc — https://android.googlesource.com/platform/art/+/refs/heads/main/runtime/verifier/register_line.cc
- Kumar and Kurian — https://arxiv.org/abs/1809.11037
- ASM ClassWriter — https://asm.ow2.io/javadoc/org/objectweb/asm/ClassWriter.html
- d8 — https://developer.android.com/tools/d8
- SMA 2020 — https://dl.acm.org/doi/10.1145/3426020.3426089
- JVMS 4.7.4 — https://docs.oracle.com/javase/specs/jvms/se25/html/jvms-4.html#jvms-4.7.4
- 10.1016/j.cose.2016.05.003 — https://doi.org/10.1016/j.cose.2016.05.003
- Deoptfuscator — https://doi.org/10.1109/ACCESS.2022.3181373
- CaDeCFF — https://doi.org/10.1145/3545258.3545269
- Obfuscapk README — https://github.com/ClaudiuGeorgiu/Obfuscapk
- BlackObfuscator README — https://github.com/CodingGay/BlackObfuscator
- FlowObfuscator — https://github.com/CodingGay/BlackObfuscator/blob/master/dex-obfuscator/src/main/java/top/niunaijun/obfuscator/chain/FlowObfuscator.java
- IfObfuscator.java — https://github.com/CodingGay/BlackObfuscator/blob/master/dex-obfuscator/src/main/java/top/niunaijun/obfuscator/chain/IfObfuscator.java
- issue #24 — https://github.com/CodingGay/BlackObfuscator/issues/24
- DexCfgObfuscator docs — https://github.com/w296488320/DexCfgObfuscator/blob/main/doc/README_EN.md
- CfgFlattener — https://github.com/w296488320/DexCfgObfuscator/blob/main/src/main/groovy/com/hunter/dexcfgobf/CfgFlattener.java
- ControlFlowFlattener.java — https://github.com/w296488320/DexCfgObfuscator/blob/main/src/main/groovy/com/hunter/dexcfgobf/ControlFlowFlattener.java
- DexFileObfuscator.java — https://github.com/w296488320/DexCfgObfuscator/blob/main/src/main/groovy/com/hunter/dexcfgobf/DexFileObfuscator.java
- config — https://github.com/w296488320/DexCfgObfuscator/blob/main/src/main/groovy/com/hunter/dexcfgobf/ObfuscatorConfig.java
- VerifierTypeSeparator.java — https://github.com/w296488320/DexCfgObfuscator/blob/main/src/main/groovy/com/hunter/dexcfgobf/VerifierTypeSeparator.java
- IEEE, 2016 — https://ieeexplore.ieee.org/document/7790231
- IEEE, 2018 — https://ieeexplore.ieee.org/document/8650141
- abstract — https://oar.a-star.edu.sg/communities-collections/articles/13552
- DashO control flow obfuscation — https://preemptive.com/dasho/pro/10.0/userguide/en/understanding_obfuscation_control.html
- PyPI — https://pypi.org/project/deoptfuscator/
- AOSP — https://source.android.com/docs/core/runtime/dalvik-bytecode
- DEX format — https://source.android.com/docs/core/runtime/dex-format
- DEX optimization — https://www.guardsquare.com/blog/dexguard-82-released
- Dalvik support statement — https://www.guardsquare.com/blog/dexguard-protecting-kotlin-apps-2016
- factsheet — https://www.guardsquare.com/hubfs/Website/Resources/Fact%20sheets/NEW_factsheet-DexGuard-2024.pdf

*Competitor research · string-encryption key protection (originally research/2026-12-string-encryption-key-protection.md)*
- ASTANA — https://arxiv.org/abs/2104.02612
- product page — https://b.360.net/product-center/360-mobile-security/android
- Lexfo 2022 — https://blog.lexfo.fr/dexguard.html
- Android Keystore — https://developer.android.com/privacy-and-security/keystore
- DexProtector 11 — https://dexprotector.com/blog/dexprotector-11-released
- LIAPP analysis — https://doi.org/10.34726/hss.2023.113493
- DCA, 2015/CHES 2016 — https://eprint.iacr.org/2015/753
- Banik et al. 2017 — https://eprint.iacr.org/2017/183
- BlackObfuscator README — https://github.com/CodingGay/BlackObfuscator
- RandomKeyGenerator — https://github.com/MegatronKing/StringFog/blob/master/stringfog-core/src/main/java/com/github/megatronking/stringfog/plugin/kg/RandomKeyGenerator.java
- XOR implementation — https://github.com/MegatronKing/StringFog/blob/master/stringfog-ext/xor/src/main/java/com/github/megatronking/stringfog/xor/StringFogImpl.java
- embedded key literal — https://github.com/codenameone/CodenameOne/blob/master/maven/cn1-hardening/src/main/java/com/codename1/hardening/StringEncryptTransform.java#L1477-L1490
- key derivation — https://github.com/codenameone/CodenameOne/blob/master/maven/cn1-hardening/src/main/java/com/codename1/hardening/StringEncryptTransform.java#L1601-L1608
- transform source — https://github.com/codenameone/CodenameOne/blob/master/maven/cn1-hardening/src/main/java/com/codename1/hardening/StringEncryptTransform.java#L58-L62
- README — https://github.com/pangu-immortal/stringfogpro/blob/fac890a09d5a47c485e4ef56ad3f85b531353a5f/README_EN.md
- String Encryption guide — https://liapp.lockincomp.com/features/obfuscation
- DexProtector CryptoModule — https://licelus.com/products/dexprotector/cryptomodule
- docs — https://licelus.com/products/dexprotector/docs/android/introduction-to-dexprotector
- Stringer — https://licelus.com/products/stringer-java-obfuscator/docs/introduction-to-stringer
- XTD Whitebox — https://protectmyapp.com/cybersecurity/whitebox-cryptography/
- Google Play Help — https://support.google.com/googleplay/android-developer/answer/10183279
- config docs — https://support.preemptive.com/hc/en-us/articles/32026836485393-Configuring-String-Encryption
- Bangcle — https://www.bangcle.com/news/detail/24/1541.html
- App Hardening guide — https://www.codenameone.com/developer-guide/app-hardening/
- Guardsquare 2023 — https://www.guardsquare.com/blog/android-security-misconceptions
- NDK add-on — https://www.guardsquare.com/blog/dexguard-ndk-add-on-20
- Guardsquare 2017 — https://www.guardsquare.com/blog/gdpr-and-mobile-application-protection
- DexGuard page — https://www.guardsquare.com/dexguard
- factsheet — https://www.guardsquare.com/hubfs/Website/Resources/Fact%20sheets/NEW_factsheet-DexGuard-2024.pdf
- ProGuard FAQ — https://www.guardsquare.com/manual/faq
- acquisition announcement — https://www.guardsquare.com/press-release/guardsquare-acquires-verimatrix-xtd
- pluggable encryption — https://www.guardsquare.com/press-release/guardsquare-introduces-pluggable-encryption
- iJiami — https://www.ijiami.cn/enwhiteBox
- UI guide — https://www.preemptive.com/dasho/pro/10.3/userguide/en/ui_main_string_encryption.html
- Check Point, VB2018 — https://www.virusbulletin.com/uploads/pdf/magazine/2018/VB2018-Moses-Mordekhay.pdf

*First-round research (originally RESEARCH-2026-12-obfuscation.zh-CN.md)*
- keep rules guidance — https://android-developers.googleblog.com/2025/11/configure-and-troubleshoot-r8-keep-rules.html
- R8 official optimization documentation — https://developer.android.com/topic/performance/app-optimization/enable-app-optimization
- apk-obfuscation-triage.sh — https://github.com/harshdhamaniya/android-security-handbook/blob/main/40-Obfuscation/scripts/apk-obfuscation-triage.sh
- Moser 2007 3SAT opaque constants — https://www.aspire-fp7.eu/sites/default/files/D2.08-ASPIRE-Offline-Code-Protection-Report.pdf
- Volcano Engine article — https://www.volcengine.com/article/3398424

**Competitive-refresh sources folded into §8.3/§8.4 (2026-12-16)**
- Discover DexGuard — https://www.guardsquare.com/discover-dexguard
- Guardsquare Android/iOS updates (app-bundle support) — https://www.guardsquare.com/blog/guardsquare-announces-updates-to-android-and-ios-mobile-app-security-solutions
- DexGuard 8.7 / NDK Add-on 4.0 — https://www.guardsquare.com/blog/dexguard-87-and-ndk-addon-40-released
- DexGuard datasheet — https://www.entrust.cn/sites/default/files/documentation/datasheets/iam-dexguard-ds.pdf
- AabResGuard (archived) — https://github.com/bytedance/AabResGuard
- Codename One App Hardening product note — https://beta.codenameone.com/blog/app-hardening-cross-platform/
- DexGuard method-index overflow discussion — https://stackoverflow.com/questions/40217563

---

## 12. 1.6.0 engineering record

> The implementation/upgrade/verification notes for 1.6.0 are in [releases/1.6.0.md](releases/1.6.0.md);
> this section keeps the background, investigations and unfinished items from the plan that are still valuable.

### 12.1 Background: problems exposed by a real project

The 1.3.0 lesson was "sample stayed green for months; the first real project exposed 3 problems in one day".
1.5.0 exposed four more unfixed problems, which form this release's goals:

| # | Version | Problem | Nature | 1.6.0 result |
|---|---|---|---|---|
| 1 | 1.5.0 | Resource-name obfuscation → runtime lookup by name failed, debug panel crashed | Compatibility | P0-1 fixed (APK/AAB); real-project full-feature build/startup passed 2026-12-16; 1.7.0 P0-2 classified the 21 unresolved lookups (12 platform / 9 third-party / 0 app-owned) |
| 2 | 1.4.0 | Source comments contained real integration-project identifiers, permanently published with the sources jar | Engineering governance | P0-2 fixed (pre-publish scan) |
| 3 | 1.3.0~1.5.0 | Capability boundaries of the three control-flow features inconsistent with the documentation | Capability/docs | P0-3: CFF defaults corrected; `dexPerturb` legacy; flatten paused |
| 4 | 1.3.0~1.5.0 | String encryption embedded the key in the ciphertext, actual strength 0 | Security | P0-4 fixed (key model + ChaCha20 + ConstantValue + per-site + self-check) |

### 12.2 DEX-level flatten investigation and 1.7.0 restart

- At the end of 1.6.0 the implementation was wired behind the internal switch `molt.dexControlFlow.flatten` (off by default) and was not exposed in the DSL; both `goto` and conditional jumps could be rewritten,
  with per-method fallback and 7 skip counters.
- The first real-device acceptance failed: flattening applied to the plugin-generated ChaCha20 helper; ART reported
  `VerifyError ... register v11 has type Conflict but expected Integer`.
- After adding generated-package exclusions (`shell/fog` / `shell/fogassets` / `shell/junk`), flattening on sample = 0;
  after adding a kept `FlattenProbe`, `flatprobe=ok`, `flatsem=ok`, and a simple method ran successfully on ART for the first time.
- Root cause confirmed: a shared dispatcher makes all blocks predecessors of each other; ART merges register types at the label —
  mixing narrow and wide produces Conflict. Added the `mixed-register-kinds` guard, and changed `invoke-*` to determine argument kinds by signature
  (J/D take two slots, L/[ are references) and added `move-exception`. After the guard, real-device re-verification is all green.
- **1.6.0 paused state (historical)**: the remaining risk is that class-hierarchy merging of reference types is not covered (String vs Integer merged and then used as a concrete type);
  continuing requires verifier-level type/lifetime analysis or a different design (register spilling / primitives-only methods).
- At the end of 1.6.0 the value side had no supporting data either: class-level CFF already provided flattening and had been verified on a real device; the incremental benefit of DEX-level flatten was unmeasured.
- **Decision 2026-12-16: restart in 1.7.0 as a P0 mainline item.** The request is to make DEX-level flatten thorough;
  see [ROADMAP](ROADMAP.md) and [design/DEX-FLATTEN.md](design/DEX-FLATTEN.md).
- **Current status (1.7.0):** flatten is exposed as the opt-in `dexControlFlow.flatten`; the current
  full-feature build covers 91,579 methods (45,672 shared + 45,907 partitioned). See
  [DEX-FLATTEN](design/DEX-FLATTEN.md) and the [1.7.0 release notes](releases/1.7.0.md).

### 12.3 CI stability (P1-1)

- **The long-running runtime-smoke failure was root-caused and fixed (12-15):** the failing step
  was `regression.sh --consumer` (74 pass / 3 fail), not the emulator or plugin logic. The G32
  group in `scripts/regression.sh` hardcoded `DEXDUMP` to
  `$HOME/Library/Android/sdk/build-tools/*/dexdump` (a macOS path); it was empty on the Linux
  runner, cascading into G32 / G32b / G32c failures. The `AAPT2` lookup now also goes through
  `android_tool` (`ANDROID_HOME` / `ANDROID_SDK_ROOT` / `PATH`). Fixed in `4933b27`.
  Verified: local `regression.sh --consumer` 76/0; CI Feature Probe and AGP Compatibility Probe
  both succeeded (runs 49561754602 / 49561754526).
- At the 1.5.0 release, four jobs were red at the same time: Maven Central 429 for publish / extra-checks was fixed with a GCS mirror + transient retries;
  `agp-matrix` cold cache occasionally takes long.
- 2026-12-17 CI artifact audit: the job-logs REST endpoint requires admin, but failed-job artifacts
  are downloadable through public artifact mirrors (nightly.link was used here).
  `probe-results-F01-overlay-rename`,
  `probe-results-F06-arsc-aab`, and `agp-compat-results-8.13.2` all show the same nested Gradle
  failure: resolving `org.jetbrains.kotlin:kotlin-stdlib-jdk8:1.8.0` (transitive via
  `com.google.firebase:firebase-crashlytics-gradle:3.0.3`) returned HTTP 429 Too Many Requests
  from `repo.maven.apache.org`. It occurs during fixture configuration, before any molt logic.
  The TestKit fixture uses an isolated per-project Gradle user home, so the setup-gradle cache does
  not cover these downloads; the existing gate network retry could not outlast a sustained 429.
  The single unit failure in AGP Compatibility Probe for `062daf1` passed on the next commit with
  the same code and remains a separate intermittent.
- Fix (local, not yet pushed): both probe workflows set `MOLT_PROBE_MAVEN_MIRROR` to Google's GCS
  Maven Central mirror (the same mirror as publish-central), making fixtures try it before
  google()/mavenCentral(), and feature-probe-gate's duplicate setup-gradle step was removed.
  Assertions and existing network-retry behavior are unchanged. F06 and AGP smoke were re-run
  locally with the mirror environment and passed; remote CI verification awaits a push.
- Diagnostics: the job-logs API requires admin; failure artifacts retain the nested build logs
  (used for the 2026-12-17 root cause). `4f12bb8` makes each runtime-smoke substep
  write its log and an annotation, and `12a72b0` adds a separate annotation for failing checks
  (logs are also kept in the artifact). The `continue-on-error` conclusion issue is covered by
  probe gate printing each step's outcome.
- Decision: **do not add retries and do not move runtime-smoke/agp-matrix out of the release gate**; the F06/AGP-smoke intermittent was diagnosed as fixture dependency Maven 429 and is addressed by the GCS mirror, with remote CI verification still pending.

### 12.4 P1-2 and backlog

- **Compose and JNI-heavy shapes** (ROADMAP "Boundaries of completeness"): validated using the existing
  real project (Compose BOM, 192 `@Composable`/`setContent` source files; full-feature build, all-class
  ART verify, a Compose screen; 25 `.so` libraries per ABI, 527 native method declarations,
  native libraries unchanged and no JNI failure in logs). KMP remains unverified; the acceptance follows
  the five gates in ROADMAP "Admission criteria for new features".
- **P2 backlog (unscheduled)**: Full L2 substitution (needs liveness analysis), PNG lossless compression (size only),
  per-replica (R4 data is available; not planned), 3SAT opaque constants (most likely not chosen).
- **Out of 1.6 scope**: new obfuscation categories such as VMP / native / RASP (see ROADMAP "Explicitly not planned").

