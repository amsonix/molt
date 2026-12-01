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

## 4. Measure your own project

```bash
# inside this repo, against the sample (4 configs × cold/incremental)
./scripts/bench-build-overhead.sh

# fast smoke: app configs only
./scripts/bench-build-overhead.sh --quick

# against your own project (it must already be wired up with both on/off configs)
./scripts/bench-build-overhead.sh \
    --project /path/to/your/app \
    --task :app:assembleRelease
```

Output: `build/bench-build-overhead.csv` (each row carries machine / JDK / Gradle / core count) and a
summary table on the console.

> For the sample the script appends a temporary `molt { ... }` override and restores it on exit.
> For `--project` it does **not** touch your sources — prepare the on/off configurations yourself.

---

## 5. Known limits

| Limit | Detail |
|---|---|
| One machine | No cross-machine or CI data; absolute numbers are not portable, only ratios are |
| CI cold cache not measured | Dependency download dominates there; molt's own work is the same order, but unmeasured |
| Very large dex counts untested | 8 dex / 10348 classes here; post-R8 rewriting grows linearly, upper bound unverified |
| Sample is noisy | 1–3 s builds: even a median only pins down ±20%. Do **not** quote the sample ratios as a conclusion |

---

## 6. Conclusion

1. **On a real multi-module app, molt's build cost is inside the noise** (5-minute build, 1%–4%
   difference, 23% same-run drift).
2. **On the sample, everything-on costs +37%, about one second**; `aarPackage` is ~2× because of the
   merge plus whole-program R8.
3. **Incremental builds cost nothing** — relevant tasks are `UP-TO-DATE` when inputs are unchanged.
4. These numbers **do not transfer** to other machines. Measure your own; the script is provided.
