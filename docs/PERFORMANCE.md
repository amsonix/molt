# Build overhead

Answers a question every evaluation asks, and which had **no data at all** before 1.3.0:

> **How much slower does the build get with molt enabled?**

Short answer: **no measurable overhead on a real multi-module app; +37% (about one second) on the
sample with everything on.**

The numbers have to be reproducible, otherwise nobody trusts them in six months — see the command
at the end.

---

## 1. Method

| Item | Detail |
|---|---|
| Metric | wall-clock time of the whole command (`assembleRelease`), excluding `clean` |
| Cold | `gradlew clean` plus deleting the module `build/` directory before **every** sample |
| Incremental | run again immediately without cleaning (tests incremental correctness, not cost) |
| Repetitions | sample: 3 per cell, median; real app: 2 per cell in **ABBA** order |
| Caching | `--no-build-cache` throughout; Gradle daemon kept warm |

> Why ABBA for the real app: machine state drifts between readings (page cache, Gradle caches).
> In one run the first pair took ~332 s and the second ~257 s — a **23% drift**. A fixed-order A/B
> charges that drift to whichever config ran second. ABBA lets each pair share one machine state.

---

## 2. Real multi-module app

Shape: multi-module + NDK + multiple flavors + Baseline Profile + Crashlytics; `assembleGoogleRelease`
is about **289 actionable tasks**.

| Order | Config | Wall clock | molt tasks |
|---|---|---|---|
| 1 | baseline (molt off) | 334.4 s | 0 |
| 2 | with molt | 330.8 s | **8** |
| 3 | with molt | 251.2 s | **8** |
| 4 | baseline | 263.0 s | 0 |

Paired (ABBA):

| Pair | baseline | with molt | Delta |
|---|---|---|---|
| Pair 1 (order 1 vs 2) | 334.4 s | 330.8 s | **−3.6 s (−1.1%)** |
| Pair 2 (order 3 vs 4) | 263.0 s | 251.2 s | −11.8 s |
| Mean of both | 298.7 s | 291.0 s | −2.6% |

**Verdict: on a five-minute build, molt's cost is inside the noise.** Both pairs came out slightly
faster, but 1%–4% is far below the 23% same-run drift, so the defensible statement is
**"no measurable overhead"**, not "faster".

> Honest limits: one machine, two runs per cell, warm caches. A cold CI run has different absolute
> numbers, but molt's incremental work is **post-R8 dex/zip rewriting**, independent of dependency
> download, so the ratio should be similar.

---

## 3. Sample (small project — relative cost of each tier only)

| Config | Cold (median) | vs baseline | Incremental |
|---|---|---|---|
| A baseline (molt off) | 2.62 s | 1.00× | 0.99 s |
| B light (junk + resource overlay) | 2.33 s | 0.89× | 0.69 s |
| C full (resource rename + component/view rename + string + assets + perturb) | **3.57 s** | **1.37×** | 0.68 s |
| D0 library baseline (`assembleRelease`) | 0.87 s | 1.00× | 0.52 s |
| D library package (`aarPackage` merge + R8) | **1.71 s** | **1.96×** | 1.13 s |

How to read it:

- **B below baseline (0.89×) is noise** — one sample build is 1–3 s, so the variance is larger than
  the difference. Use this table only to see which tier costs more.
- **C is the everything-on tier**: +37%, i.e. about +0.95 s.
- **D is ~2×** because `aarPackage` merges dependency AARs, runs whole-program R8 and then renames
  resources — that is work the feature does, not overhead.
- **Incremental**: C 0.68 s vs baseline 0.99 s — with unchanged inputs molt's tasks are `UP-TO-DATE`
  and cost nothing.

---

## 4. How to reproduce

### 4.1 Sample (bundled — relative tier cost only)

```bash
./scripts/bench-build-overhead.sh           # A/B/C/D × cold/incremental
./scripts/bench-build-overhead.sh --quick   # app configs only
```

The script appends a temporary `molt { ... }` override to `sample/app/build.gradle` and restores it
on exit.

> ⚠️ **A sample build takes 1–8 s**, and two consecutive runs of the *same* config were measured
> 66% apart. It can answer "which tier costs more" and nothing else. The mode below is the one that
> means anything.

### 4.2 Your own project (the one that matters)

The script cannot know how molt is wired into your project (`plugins` block, `apply from`, version
catalog, or a patch), so this mode **requires two explicit switch commands**:

```bash
./scripts/bench-build-overhead.sh \
    --project /path/to/your/app \
    --task :app:assembleRelease \
    --off-cmd 'git checkout -- settings.gradle.kts app/build.gradle.kts' \
    --on-cmd  'git apply /tmp/molt-on.patch'
```

- `--off-cmd` / `--on-cmd` are arbitrary shell snippets executed in the `--project` directory
- Order is **off → on → on → off** (ABBA); each run is preceded by `clean`, and one **untimed warm-up**
  build runs first (the first build includes daemon start-up and would otherwise skew the first pair)
- Uses the target project's **own** `gradlew`, not this repo's wrapper
- Reports per-pair deltas, the mean, and the **same-config drift**; when the drift exceeds the delta it
  says "no measurable overhead" instead of inventing a number

Missing `--off-cmd` or `--on-cmd` makes the script **exit 2 with usage** — rather than running four
cells that all measure the same build, which is exactly the false data this benchmark exists to prevent.

### 4.3 Output

- `build/bench-build-overhead.csv`: config / phase / ms / machine / JDK / Gradle / cores
- a summary table on the console (ABBA pairs in external-project mode)

## 5. Known limits

| Limit | Detail |
|---|---|
| One machine | No cross-machine or CI data; absolute numbers are not portable, only ratios are |
| CI cold cache not measured | Dependency download dominates there; molt's own work is the same order, but unmeasured |
| Very large dex counts untested | 8 dex / 10348 classes here; post-R8 rewriting grows linearly, upper bound unverified |
| Sample is noisy | 1–8 s builds; two consecutive runs of the same config were 66% apart. Do **not** quote sample ratios as a conclusion |
| External mode needs your switch commands | The script will not guess how molt is wired in; omitting `--off-cmd`/`--on-cmd` exits with usage |

---

## 6. Conclusion

1. **On a real multi-module app, molt's build cost is inside the noise** (5-minute build, 1%–4%
   difference, 23% same-run drift).
2. **On the sample, everything-on costs +37%, about one second**; `aarPackage` is ~2× because of the
   merge plus whole-program R8.
3. **Incremental builds cost nothing** — relevant tasks are `UP-TO-DATE` when inputs are unchanged.
4. These numbers **do not transfer** to other machines. Measure your own; the script is provided.

---

## Appendix: deobfuscation cost of control-flow obfuscation (1.4.0)

`scripts/bench-control-flow.sh [--jadx]` builds the same sample with `dexControlFlow` off/on,
parses DEX basic blocks (CFG nodes) with `dexdump`, and decompiles with jadx 1.5.5 as a
human-readable reference.

| Config | Insns | Basic blocks | Branches | jadx Java lines | jadx `if (` |
|---|---|---|---|---|---|
| off | 9,106 | 1,651 | 664 | 5,011 | 184 |
| on | 12,692 | 3,443 | 2,456 | 7,303 | 1,122 |
| Δ | +39.4% | **+108.5%** | +270% | +45.8% | +510% |

Blocks doubling means control flow is actually split, not merely longer; the largest single-method
delta is `MainActivity.onCreate` 20→26 blocks. This metric is wired into `regression.sh` as **G29**.

---

## Appendix B: DEX flatten cost (1.7.0)

D15 full-feature real-project A/B with only `dexControlFlow.flatten` toggled:

| Metric | Off | On | Δ |
|---|---:|---:|---:|
| DEX uncompressed bytes (8 DEX) | 90,682,684 | 94,051,024 | +3.71% |
| AAB bytes | 92,019,922 | 95,392,883 | +3.67% |
| universal APK bytes | 88,551,150 | 91,926,254 | +3.81% |
| All-DEX instructions | 6,208,355 | 7,947,431 | +28.01% |
| if/goto branches | 763,738 | 1,687,011 | +120.89% |
| packed + sparse switch | 6,615 | 176,229 | +169,614 |

All-DEX figures are aggregated from `dexdump`/`scripts/dex_cfg.py` across the 8 DEX files;
switch payload targets are not counted in the block/branch totals, so CFG growth is a lower bound.
Coverage was 83,321 flattened methods with +1,739,076 instructions overall (about +20.87 static
instructions per flattened method; +10.25 per net switch as dispatch-site proxy). Under
`--profile`, the `:app:moltObfuscateTransformBundleGoogleRelease` task went from 1m38.35s to
2m11.26s. Pixel 4 cold starts (`am start -W` after `force-stop`, project data retained) had pooled
medians of 774.5ms off (n=10, two series) and 779ms on (n=15, three series); series variance was
larger than the difference. Both modes passed all-class ART verify with no FATAL/VerifyError.

The current-sample class CFF-vs-flatten strength comparison and the jadx error caveat are in
[design/DEX-FLATTEN.md §11](design/DEX-FLATTEN.md).
