# DEX-level control-flow flattening design (1.7.0)

Chinese: [DEX-FLATTEN.zh-CN.md](DEX-FLATTEN.zh-CN.md)

> Status: implemented and exposed as an opt-in tier for 1.7.0; release status is in
> [ROADMAP](../ROADMAP.md). This document holds the design,
> safety model, validation and measured limits. Verification entries are in
> [ACCEPTANCE](../ACCEPTANCE.md); current numbers are in the
> [1.7.0 release notes](../releases/1.7.0.md).

## 1. Goals, non-goals, and release position

**Goals**

1. Flatten DEX methods after R8, including control flow created by inlining and synthetic methods
   that is no longer visible to class-level CFF.
2. Establish safety before rewriting: register-type and class-hierarchy handling must follow
   ART/Dalvik verifier rules, not a rough narrow/wide/reference classification.
3. Make candidate counts, successes, skip reasons, block counts and dispatcher shapes observable
   in every build; one bad method must not affect another method.
4. Measure coverage, runtime behavior, artifact size and reverse-engineering strength separately,
   on real projects and devices.

**Non-goals**

- No guarantee that every DEX method is flattened. Method size, register pressure, try/catch,
  verifier types and ART behavior can make a method unsafe to flatten.
- No replacement for class-level CFF; the two work at different stages and are selected separately.
- No control-flow encryption, VMP, native protection, RASP, anti-debugging or runtime unpacking.
- No claim of "unreadable" output. Output-shape metrics are not a substitute for semantic and
  device verification.

**Release position.** The public switch is
`dexControlFlow { enabled.set(true); flatten.set(true) }`; both flags default to `false`.
The internal Gradle property `-Pmolt.dexControlFlow.flatten=true` remains a CI override. Flatten
runs before the existing L1/L2 rewrite in the post-R8 stage. Flatten and L1/L2 are mutually
exclusive: if flatten succeeds, L1/L2 is not applied to that method; if flatten is skipped, the
method keeps its pre-flatten form and can still receive L1/L2. A failed flatten never leaves a
partially rewritten method.

**Pipeline**

```text
DEX method
  -> type/classpath analysis and candidate eligibility
  -> block split + state/dispatcher rewrite
  -> structural and type re-check
  -> replace the method, or keep the original method and record a reason
```

The implementation is `DexControlFlowFlattener` with `DexFlattenTypeVerifier`,
`DexRegisterRemapper`, cross-DEX `DexMappedClassProvider` and
`AndroidFrameworkClassProvider`.

## 2. Safety model

### 2.1 Why a shared dispatcher needs verifier-level analysis

Routing every branch through one dispatcher makes every block a possible predecessor of every
target. At each label ART merges the register types of all incoming paths:

- narrow types (int/boolean/byte/char/short) and wide types (long/double, two slots) must not mix;
- reference types merge through the class hierarchy, and unrelated classes can become `Conflict`;
- using the merged value at a more specific type requires a legal `check-cast`;
- exception edges, uninitialized objects and array component types affect the same merge.

A guard that only says "this register was used with more than one kind" is both insufficient
(the merge depends on each label's predecessors) and too coarse (it rejects many safe methods).

### 2.2 Verifier-level type check

The production path uses dexlib2 `MethodAnalyzer`/`ClassPath` with an ART-compatible merge table:

- the original method is compared with the widened candidate using register offsets; for every
  original instruction the verifier checks the read/write register sets and their pre/post types;
  any set mismatch, type change, conflicted read, or non-`int` state/temp read on generated
  dispatcher instructions rejects the whole method;
- the classpath covers all input DEX files plus Android boot-class headers. Superclasses and
  interfaces from the current `compileSdk` are used instead of the host JDK hierarchy, avoiding
  interfaces that Android does not have;
- if the ART merge table cannot be installed, or the classpath cannot be built at all, the method
  is rejected fail-closed (`art-merge-table` / `type-analysis-failed`) rather than falling back to
  a coarse guard.

Conservative guards remain where dexlib2's inference does not match ART:

- **constant-precision**: a register receives both a numeric constant and a non-constant definition
  and is later used as float/wide. The guard stays for the shared dispatcher; D3M's partitioned
  fallback (see §3.2) may relax it because that path preserves each target's original predecessor
  set;
- **family-mix**: a method touches float fields or float arrays. dexlib2's `IGET`/`SGET`/`AGET`
  still infer a generic 32-bit INTEGER for such reads, while ART uses the field/array type.
  The precise family analysis of §2.5 now decides first: when every read of the candidate
  is single-family, this blanket rejection is skipped;
- **reference-mix**: a reference hierarchy cannot be completely resolved, or the source declares a
  reference type that cannot be closed from the available classpath.

Resolved ordinary and uninitialized reference mixes are decided by the per-instruction comparison;
the verifier is not allowed to guess for unresolvable classes.

### 2.3 Register allocation

- A switch dispatcher needs one state register; an if-chain dispatcher needs a second temporary.
  The flattener first uses genuinely free registers, excluding method parameters and the high
  halves of live wide values. If none are free it tries a two-register widening; switch-only
  lowering uses its own five-register form.
- `DexRegisterRemapper` shifts registers only when it can rebuild every affected instruction and
  exception/debug record. If it cannot, the method is skipped (`invalid-register`) rather than
  partially widened. Widening inserts at the bottom by default; when that would push a 4-bit
  operand (12x/11n/22c/22t/35c/45cc) above v15, it searches upward from one past the highest
  narrow operand for the first safe insertion point (at most the parameter start), leaving those
  operands unchanged. An insertion point may not split a register range or a wide value; the
  search continues past such points and fails closed if none is safe.
- Addresses and line numbers are preserved. Debug items (line numbers, locals) are copied with
  register shifts; dispatcher instructions do not inherit arbitrary source lines. GOTO/conditional
  branch locations are tracked by `MethodLocation` because dexlib2 may widen branch instructions
  and replace their objects.
- D3I allows a liveness-dead `INTEGER` register to serve as the single state register for a switch
  dispatcher when no free register exists: it must be outside parameters, read/write only as
  INTEGER, and not live-out at any rewritten branch. It is still fully verified afterward. The
  if-chain's second register is not obtained this way.
- State IDs are method-seeded, distinct random 15-bit keys (they must fit `const/16`), not a permutation of block numbers. The switch selector is `int`; all other temporary registers are chosen by the verifier.

### 2.4 Fail-closed rules and reason codes

No exception path is allowed to leave a method half-rewritten. The main reason families are:

- **type-conflict** with sub-reasons: constant-precision, read-conflict, family-mix, reference-mix,
  base-conflict, register-shape, read-type-int/ref/other, dispatch-read;
- **structural/budget**: invalid-register, too-many-blocks, too-large, no-dispatch-target,
  single-block, try-catch-layout, switch-goto-target, type-analysis-failed, art-merge-table.

`single-block` and similar non-applicable shapes are skips, not method failures. Only actual
rewrite errors count as failures. Candidate selection is deterministic for a given seed/input.

### 2.5 Precise type/constant model (partially implemented)

The per-instruction comparison reuses dexlib2's inference, which is coarser than ART in
three places:

1. 32-bit float field/array reads are inferred as INTEGER;
2. merges lose reference types (`REFERENCE` carries no descriptor);
3. constant precision is not modelled (ART distinguishes exact constants from INTEGER).

Proposed analysis (admission stays fail-closed):

- a forward dataflow over the method CFG whose state is a family bitset per register
  (`{int, float, wide-lo, wide-hi, ref}`) plus a possible-type set for references;
- transfer functions correct the inference from the instruction's own reference data:
  `iget`/`sget` from the field descriptor, `aget` from the array element type,
  `move-result` from the matching `invoke` return type; float-storage reads count as float;
- merges union the state; any read whose family bitset has more than one bit, or whose
  reference common superclass cannot be resolved, rejects the method;
- the existing conservative guards may only be relaxed when this analysis yields a single
  family at every read **and** all-class ART verification passes.

Open questions: how ART's exact constants affect float/wide uses; uninitialized references
and exception edges; the conservative boundary when the class hierarchy is incomplete; and
how to prove the gain on the sample and full-feature corpora.

Implementation status (2026-12-18): `DexFamilyAnalysis` implements family-bitset propagation,
the float-storage read correction, and reference-descriptor sets with an assignability check
for `invoke-*` receivers (arrays, interfaces and unresolvable classes stay conservative). The
constant slice (2026-12-20) adds the lattice bottom < constant < non-constant. Relaxing the
`constant-precision` guard with it gained only 42 methods on the real project and produced a device
VerifyError (`ar4.p`: register v2 has type Integer but expected Float), so the relaxation is
reverted: ART requires FLOAT at float uses, so the model must track int/float merges, not only
constantness.
The exact float-use rule was then derived from the ART source: `reg_type.h` defines
`IsFloatTypes(kind) = kind == kFloat || IsConstant(kind)` and `AssignabilityFrom(kFloat, rhs)`
requires the rhs to be a float type. A float use therefore accepts FLOAT or **any constant
kind**, and a non-constant INTEGER is a hard failure. The first version treated "two different
constants merged" as non-constant and rejected 217 extra methods; with `CONST_ANY` (ART keeps a
constant kind after merging different constants) the real project flattens 92,262 methods, only 2 fewer
than the baseline, and the build launches cleanly on the device with all-class ART verification
succeeding. The check is kept.
The receiver check was A/B tested as an admission rule: on a the real project release build (9 dex files)
it rejected 13,393 candidates; with it disabled 91,665 methods flattened versus 81,411 with it, and the
check-off APK passed Pixel 4 all-class ART verification. ART accepts those merges, so the rule
currently over-rejects and is **reverted, not wired into admission**. Relaxing a conservative
guard based on the family bitsets is likewise not wired yet.

## 3. Rewriting and supported shapes

### 3.1 Bytecode shapes

| Shape | Behavior |
|---|---|
| Unconditional GOTO and conditional branches | Rewritten to state assignments plus dispatcher entry; only blocks that are real branch targets receive state checks |
| `throw` | Supported as a terminal instruction |
| try/catch, try/finally | Exception table preserved; handlers are extra entry blocks; handler branches set state before entering the dispatcher. R8 may omit an unused `move-exception`; those handlers are supported. A handler starting with an unconditional GOTO is conservatively skipped |
| `monitor-enter` / `monitor-exit` | Treated as ordinary potentially-throwing instructions; the preserved exception table keeps normal exit and exceptional release paths |
| packed/sparse `switch` | Instruction and payload are preserved; case edges stay direct (weaker than state dispatch). A case target that is a GOTO is skipped because that block now requires state assignment first. Register widening rebuilds selector, payload targets and switch-to-payload references |
| switch-only methods | Methods with a switch and no other branch are lowered to `move/from16` + `const` + `if-eq` chain using five extra registers, then flattened through the normal dispatcher/verifier; this path has a 64-block budget while normal methods use 24. Widening prefers the bottom as usual; when a narrow encoding would overflow, it inserts at a point no higher than v14 (the `if-eq` chain is 22t, so selector/key must stay in v0-v15) |
| `fill-array-data` | Instruction and `ArrayPayload` are preserved as straight-line code; multi-use payloads are re-bound when registers widen |
| Constructors and `<clinit>` | Not flattened; uninitialized `this`/static state is not worth the risk |

Block budget is 24 and instruction budget is 400 for ordinary methods; switch-only lowering raises
the block budget to 64. `too-many-blocks` and `too-large` are reported instead of silently
truncating.

### 3.2 Dispatcher forms and relative strength

Forms are listed strongest to weakest for reverse-engineering cost:

1. **shared switch dispatcher** — every branch routes through one packed/sparse switch;
   groups with at least four targets are split into two regions of at most `ceil(N/2)`
   targets each (the falsifiable metric), so one region entry has a smaller predecessor set
   than the whole group. If the candidate is still rejected by a register type conflict at a
   read, it is retried with one region per target (at most eight targets), which restores
   each target's exact predecessor set;
2. **shared if-chain dispatcher** — same routing with an if-chain fallback when type verification
   rejects the switch candidate; also used when switch payload handling is not available;
3. **partitioned dispatcher fallback** — if the shared candidate is rejected by type verification,
   source blocks are grouped by their exact successor block set. A group's dispatcher contains only
   that set; the grouping adds no predecessors beyond the original CFG. Branches still use state
   assignments and a dispatcher, but the dispatcher is local and weaker than one shared dispatcher;
4. **direct switch case edges** — for supported switch methods the case target remains a direct
   edge; this is weaker than state dispatch;
5. **out of this tier** — methods that keep their original control flow.

D2L introduced the partitioned fallback. D3F selects packed or sparse switch by payload cost and
falls back to an if-chain for the same group if the switch candidate is rejected. State IDs use
method-seeded random keys and the same labels are re-bound after widening.

Current safe output is **dominated numerically by the weaker partitioned form**: in D18, 45,907 of
91,579 successes (50.1%) use partitioned dispatch and 45,672 use a shared dispatcher. Coverage
claims must always state both numbers; do not collapse them into one "flattened methods" figure.

### 3.3 State encoding and output checks

- State assignment/load uses integer registers; no XOR-share or stronger dynamic state encoding is
  implemented yet.
- Labels are re-bound to the final block entry after all widening and branch rewrites. An entry
  block is dispatched only if the original branches actually targeted it; this prevents artificial
  dispatcher entry back-edges. GOTO-start blocks must point at the inserted state assignment.
- Each rewritten method is written through a `MutableMethodImplementation` and checked again.
  Every candidate is checked by the type verifier before and after rewriting. ART verification on
  a device (full-class `compile -m verify -f`) is the final runtime gate and also catches failures
  that static checks cannot see.

## 4. Current coverage

**D18 full-feature real project** (all opt-in features, APK/AAB; 2026-12-17):

| Counter | Value |
|---|---:|
| attempted | 282,703 |
| flattened | **91,579** |
| shared dispatcher | 45,672 |
| partitioned dispatcher | 45,907 |
| type-conflict total | 10,557 |
| — read-conflict | 5,410 |
| — family-mix | 1,848 |
| — constant-precision | 2,283 |
| — reference-mix | 530 |
| — base-conflict | 240 |
| — register-shape | 139 |
| — read-type-ref / int / other | 89 / 16 / 2 |
| invalid-register | 5,774 |
| too-many-blocks | 4,021 |
| no-dispatch-target | 4,698 |

D3M relaxed the constant-precision guard only for partitioned candidates and recovered 8,258
methods (shared dispatch stayed at 45,672); constant-precision fell from 10,540 to 2,283. All
8,258 new successes use partitioned dispatch. This is an admission relaxation based on preserved
predecessor sets, not a complete ART constant model. The remaining skips are concentrated in
read-conflict (5,410), family-mix (1,848) and invalid-register (5,774).

**2026-12-19 rerun (final code, including the widening insertion point and the multi-region
dispatcher; the real project Google release, 9 dex):** 282,678 attempted / 91,663 success
(45,807 shared + 45,856 partitioned); skipped 181,524 (single-block 164,375, read-conflict
5,374, no-dispatch-target 4,726, constant-precision 2,283, family-mix 1,849, ...); failed
9,491 (too-many-blocks 5,736, no-free-register 2,928, invalid-register about 830). Against
D18: +84 successes and about 85% fewer invalid-register failures, with the block budget and
register exhaustion now the dominant failures.

With the precise family guard enabled (2026-12-19, same project): 92,264 successes,
42,279 partitioned, family-mix 1,109. The APK installs and runs on a Pixel 4 with no
VerifyError or rejected class for 20 seconds and passes all-class ART verification.

**Sample and stress fixture.** Current sample: 45 attempts, 17 flattened, 4 partitioned; it also
contains a 16-case switch-only lowering fixture that runs correctly. The public
`fixtures/dex-flatten-stress/` `StressProbe` covers mixed int/float/wide, references, fields,
arrays, new/instanceof/check-cast, invokes, switch, throw, multiple catch, try/finally, loops and
fill-array-data. Its sorted output matched on flatten-off versus flatten-on on Pixel 4 (API 33)
and an API 37.1 / 16KB-page emulator. The full-feature real-project run is the coverage baseline,
not this small sample.

Coverage progression (selected checkpoints): D0 3,969 → D1 4,576 → D2R 83,118 → D3F 83,249 →
D3I 83,321 → D3M 91,579. The D1/D2 history is in §7; unsupported or unsafe shapes are never
counted as delivered capability.

## 5. Validation

- **Unit/TestKit:** the current suite is **570 tests, 0 failures, 16 skipped** (2026-12-22). It
  includes type-verifier merge tests, ART merge-table installation, register-widening formats,
  dispatcher-label and line-number tests, try/catch/monitor/switch/fill-array cases, generated
  class exclusions, skip-reason counters, byte/instruction/register-limit regression checks, and
  the stress-fixture harness. See [ACCEPTANCE](../ACCEPTANCE.md) for gates.
- **Coverage failure corpus:** `scripts/flatten_report.py` aggregates the `DEX flatten attempted/success/skipped/failed` buckets from build logs and checks `success + skipped + failed == attempted`. The 2026-12-18 D18 snapshot: 282,703 attempted / 91,579 success; skipped 181,329 (single-block 164,170, read-conflict 5,410, no-dispatch-target 4,698, constant-precision 2,283, family-mix 1,848, ...); failed 9,795 (invalid-register 5,774 = v16 4,307 + v17 1,467, too-many-blocks 4,021). The script has a `--self-test`.
- **Semantic stress fixture:** 24 labels in `StressProbe` must agree off/on; a second device and a
  16KB-page emulator were used. This complements, not replaces, the real project.
- **Sample release integration:** on 2026-12-18 `assembleGoogleRelease` with `-PflattenDsl`
  (AGP 8.0.2) reported 46 attempts / 20 success / 6 partitioned; skipped no-dispatch-target 2,
  single-block 21, too-large 1, constant-precision 1; failed too-many-blocks 1. The APK was
  produced normally; no device run.
- **Pixel 4 device (2026-12-18, API 33):** that sample release (all opt-in features on)
  installed and started normally; every `molt-acceptance` probe (`flatprobe=ok`, `flatsem=ok`,
  `cff*`, `lookup=ok`, `const=ok`, ...) and `molt-stress` fixture (try/catch, switch, wide
  values, references, loops, fill-array) produced the expected values; `cmd package compile
  -m verify -f` returned Success and logcat had no FATAL/VerifyError. `shape=false` comes from
  the sample's code-shape probe: its `@Marker` runtime annotation value is absent from the
  dex (most likely removed by R8), unrelated to DEX flatten / CFF.
- **Pixel 4 semantic diff (2026-12-18):** `scripts/flatten-stress.sh` ran StressProbe on the
  same sample with flatten off and on: all 24 results matched (identical sorted SHA-256).
- **Real project and ART:** across the D2R/D3M milestones, full-feature APK/AAB builds were
  installed on Pixel 4 (Android 13/API 33), OnePlus (Android 16/API 36) and an API 37.1/16KB-page
  emulator as available; D18's final verification was on Pixel 4, with all-class ART verification
  and cold start passing and no FATAL/VerifyError/ANR. Exact per-stage device counts, AAB split
  checks, manual login/playback/payment checks and release blockers are in the release notes and
  ACCEPTANCE.
- **CI:** F22/F23 full-feature probes assert the opt-in combination builds at build/structure
  level; this does not replace real-project/device runs. The release gate uses the same feature
  probe evidence.
- **Regression policy:** a change in the verifier guard, register allocation, classpath or
  dispatcher form requires unit tests, stress off/on equivalence, a real full-feature build and
  full-class ART verification before it is counted as coverage.

## 6. Performance and size

D18 versus flatten-off on the same real full-feature build:

| Metric | Delta |
|---|---:|
| uncompressed DEX bytes | +3.99% (94,302,804 vs 90,682,684) |
| AAB bytes | +4.08% |
| universal APK bytes | +4.24% |
| DEX instructions (all 8 DEX) | +31.49% |
| basic blocks | +85.62% |
| if/goto branches | +135.76% |
| packed+sparse switch instructions | +192,294 |
| flattened methods | 91,579 |

At D15 (83,321 methods) the Gradle `--profile` transform task was 1m38.35s → 2m11.26s (+33.5%);
the full profile build was 5m39.87s → 6m44.06s, but R8 re-ran and its own variance is included.
Cold-start medians at D15 were 774.5ms off (n=10) vs 779ms on (n=15), with sequence variance
larger than the difference; D18's 685ms median (n=5) was not a controlled off/on pair. All runs
passed full-class ART verification.

At sample D18, 1,000,000 calls each to `sum` and `classify` (2M calls) measured 15ms flatten-off
vs 60ms flatten-on median with identical accumulators — about 4× on this compact fixture, not a
general application or per-method ratio. Sample strength comparison with class CFF also changed
jadx output and caused six class decompilation errors, so instructions, blocks, branches, Java
lines, `if` counts, switch counts and decompiler errors must be reported together. These costs
are why 1.7.0 keeps flatten opt-in by default.

## 7. Decisions, rejected work, and implementation history

**Decisions**

- **Opt-in.** The tier ships with the DSL switch, and even after device validation the default
  remains false. The internal property remains for CI.
- **Safety before coverage.** A method that cannot be proven safe is left alone. `skip` is a
  permanent fallback; no coverage target overrides a `VerifyError`.
- **Predicate/type conflict handling.** Use ART-compatible verifier analysis, cross-DEX and Android
  boot-class headers, and preserve each target's predecessor set when falling back to partitioned
  dispatch. No coarse integer-family precision relaxation.
- **Dispatcher strength must be reported.** Shared, partitioned and direct-switch forms are not
  equivalent; the build log and every summary report the partition counts.
- **Ignore only proven-safe state registers.** D3I's liveness reuse is limited to dead `INTEGER`
  registers at branch points for the single switch state register.

**Rejected or rolled-back experiments**

| Experiment | Result | Decision |
|---|---|---|
| D2J: treat all integer constants as one family | 42,366→42,999 success but ART rejected a boolean return method (`Imprecise Constant: 127`); reverted | keep exact constant comparison |
| D2S: use partitioned fallback for every type conflict | +2 successes; larger weaker-dispatch surface | reverted |
| D2T: raise normal block budget 24→48 | +157 successes, +3,146 type conflicts; not worth complexity | reverted; switch-only path keeps 64 |
| D3K/D3L: liveness for if-chain pair / low-register preference | no coverage gain (83,321 / 83,320) | reverted |
| D3N: low free-register pair fallback | 91,580 (+1, considered noise) | reverted |
| typed spill / aggressive block reordering | high cost and risk, no validated benefit | not pursued |
| XOR share | implemented: two-register state, `state ^ share` selects the block; verified on a Pixel 4 | stronger dynamic state encoding still deferred |

**Selected implementation checkpoints**

| Checkpoint | Result |
|---|---:|
| D0 baseline (2026-12-16) | 3,969 of 282,592 attempted |
| D1 safe slice | 4,576 |
| D2A ordinary throw | 4,695 |
| framework class headers | 12,747 |
| resolved reference handling and narrowed family guard | 27,191 → 28,897 |
| Android boot-class headers and try/catch | 38,482 → 42,366 |
| D2L partitioned dispatcher | 75,107 |
| D2M monitor | 79,726 |
| D2N switch | 81,027 |
| D2O fill-array-data | 81,189 |
| D2R switch-only lowering | 83,118 |
| D3F switch dispatcher + if-chain fallback | 83,249 |
| D3I liveness-reused state register | 83,321 |
| D3M partitioned constant-precision relaxation | 91,579 |

Some intermediate builds reached ~24k–40k successes but failed ART verification; one all-class
ART-passing intermediate build still ANR'ed at startup because of a wrong dispatcher entry label.
Those counts were never delivered capability. The lesson is that type verification and actual
startup validation are both mandatory, and any claim must retain the form (shared/partitioned/
direct switch) and device evidence.

## 8. Known limits and next work

- **Type coverage:** the exact ART constant model is still incomplete (family/constant/reference slices exist). Read-conflict, family
  mix, invalid register and block-budget skips remain; D3M's partitioned constant-precision
  recovery is not a general model.
- **Dispatcher strength:** the state is now XOR shared (two registers, `state ^ share` selects the
  block); partitioned dispatch still covers a large share and some methods retain direct switch
  edges. Stronger dynamic state encoding is still not implemented.
- **Register pressure:** no register spilling; the if-chain liveness/second-register paths and
  low-register pair experiments did not yield useful coverage.
- **Environments:** low API levels (24–28) and second-device stress coverage were not part of the
  latest controlled matrix. Full-class ART verification of the real project is still a manual step
  rather than a scripted CI gate.
- **Shapes:** Compose and JNI-heavy projects were validated separately; dynamic-feature and KMP
  shapes need their own validation.
- **Not planned:** VMP, native runtime protection, RASP, anti-debugging, runtime `.so` decryption
  and aggressive bytecode reordering/obfuscation.

The current open work is to improve the exact type/constant model and the strength of dispatch
without weakening the fail-closed guarantee, and to automate the full-class ART verification step.
