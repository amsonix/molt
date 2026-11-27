# Library / SDK package mode · Design notes

> Answers "**why is it designed this way**". Usage: [../LIBRARY.md](../LIBRARY.md). Capability matrix: [../CHANNEL-MATRIX.md](../CHANNEL-MATRIX.md).
> Tracking issue: <https://github.com/amsonix/molt/issues/2>

---

## 1. The problem

### 1.1 Obfuscation changes a visibility boundary, not names

Once a symbol is obfuscated it has two properties: **it is no longer visible outside the package**, and **it is no longer stable across versions**.

So a protected artifact always has two layers: an outer public surface that promises stability, and an inner implementation that is mutable and invisible. Obfuscation works because nothing inside the boundary is a promise anymore.

On an app this boundary is free — the app is the destination and nothing lives outside it. **On an AAR it is not**: there is a host outside, and the host may reference your manifest components, the custom Views in your layouts, or your public API by name.

> An AAR's visibility boundary cannot be guessed — it has to be declared.

### 1.2 The concrete obstacle

The first attempt was "each library renames its own AAR", which hit a hard fact:

> An AAR's `res/**/*.xml` stores symbolic names (`@color/foo`); their validity is only checked when the **consumer** runs `aapt2 link`.

Per-module renaming therefore always dangles, reproducible on the sample:

```
error: resource color/color_2E79B8 not found
error: resource drawable/library_drawable not found
```

**Root cause**: the rename decision has to happen where the whole picture is visible — and an AAR is not that place.

---

## 2. Decisions at a glance

| # | Decision | Why | What it ruled out |
|---|---|---|---|
| 1 | **Merge into one package** (`mode = merge`) | Enlarge the boundary so cross-module references sit inside, making renaming self-consistent | Per-module renaming (dangles), single-module AAR transform |
| 2 | **Use AGP's embedded R8** | Zero download, zero subprocess, version naturally aligned | Pulling 21MB `com.android.tools:r8` and running `javaexec` |
| 3 | **Component/View names come from R8's mapping** | One naming scheme instead of two | Deriving names from a seed |
| 4 | **Public surface through standard channels** | Its three effects are covered by proguard / consumer-rules / excludePatterns | A custom `publicApiPackages` spanning three places |
| 5 | **Resource names carry a namespace fingerprint** | Turns cross-package collisions from probabilistic into structural | Only lengthening names to lower the odds |
| 6 | **Consumer rules feed the whole-package R8** | Reflection entries survive even in this pass | Reading only the project's own proguard files |

Each is expanded below.

---

## 3. Decision 1: merge into one package

```
Per-module renaming (abandoned)   Merge-then-rename (adopted)
  A.aar  B.aar                     A.aar + B.aar
   rename each → dangles            └─ merge → rename → consistent
```

The industry does the same thing (DexGuard 8.7's fat AAR support).

**Non-goals**: not replacing the app-side `resources.arsc` obfuscation (they compose); not inlining external Maven AARs (they stay POM dependencies); not occupying `build/outputs/aar/`.

### 3.1 Why the dependency closure must be the runtime classpath

```
variant.runtimeConfiguration.incoming.resolutionResult.allComponents
  -> filter ProjectComponentIdentifier, drop self and excludeDeps
```

**`compileConfiguration` does not work**: a dependency declared as `implementation project(":x")` upstream never appears on the downstream compile classpath — only on the runtime classpath.

Measured on the sample (`library -> resources -> core -> base`, where `resources` uses `implementation` on `core`):

| Configuration | Closure |
|---|---|
| `compileConfiguration` | `[:library, :resources]` ← misses core and base |
| `runtimeConfiguration` | `[:base, :core, :library, :resources]` ← complete |

Using the wrong one leaves core/base classes and resources out of the artifact, and the consumer hits `NoClassDefFoundError` at runtime.

---

## 4. Decision 2: use AGP's embedded R8

The initial plan pulled `com.android.tools:r8` (21MB) and ran it via `javaexec`. Then it turned out **AGP's `builder` jar already ships the complete R8**:

| AGP | Embedded R8 |
|---|---|
| 8.0.2 | 8.0.46 |
| 8.5.1 | 8.5.27 |
| 8.13.2 | 8.13.19 |
| 9.3.1 | 9.3.16 |

So the plugin uses `compileOnly(AGP)` and calls `R8.run(R8Command)` in-process. The required API (`R8Command.Builder`, `BaseCompilerCommand.Builder.setMode`, `OutputMode.ClassFile`) exists in all four versions.

**Cost**: behaviour follows the AGP version — the same keep rules may produce different output across AGP releases.

---

## 5. Decision 3: component/View names come from R8's mapping

Earlier the component/View names were derived from a seed (`__molt.cq8.a0.t1`) while regular classes were renamed by R8 (`__molt.a`) — two naming schemes in one artifact.

The current chain:

```
1. R8 rules emit -keep,allowobfuscation class X { <init>(...); } for the categories being renamed
   (kept from shrinking, allowed to be renamed; other categories keep a strict -keep)
2. aapt2's --proguard generates strict -keep lines for Views, which would block renaming
   → when Views are meant to be renamed, those lines are relaxed as well
3. the rename stage reads r8-mapping.txt (class lines only; member lines and comments skipped)
4. names come from the mapping; kept entries are excluded
```

Measured:

```
LibraryActivity -> com.example.shell.lib.__molt.a
LibraryView     -> com.example.shell.lib.__molt.b
manifest: <activity android:name="com.example.shell.lib.__molt.a" ...>
layout:   <com.example.shell.lib.__molt.b
```

With `minifyEnabled = false` it falls back to seed derivation, so component renaming works independently of R8.

### 5.1 Cost and compensation

Names are assigned over the whole graph, so adding or removing code can reshuffle them, making the artifact non-reproducible. The compensation is `mappingFile`: feed the previous `r8-mapping.txt` through `-applymapping`.

> Honest note: at the sample's scale, R8 already assigns deterministically for identical input and no real "name drift" contrast could be constructed. This one is an insurance mechanism.

---

## 6. Decision 4: public surface through standard channels

There used to be a `publicApiPackages` option driving three things at once: the whole-package R8 `-keep public`, blocking component/View renaming, and writing into the AAR's `proguard.txt`.

It was removed for three reasons:

1. **All three are expressible through standard channels**: `proguard-rules.pro`, `excludePatterns`, `consumer-rules.pro`
2. **"It is the only way to protect consumers" was wrong**: measurements show both the entry module's and merged modules' `consumer-rules.pro` end up in the AAR's `proguard.txt`
3. Keeping it meant defining a second notion of "public surface" inside the plugin

The cost is writing the same rules in two proguard files. So that a missing `consumer-rules.pro` does not break silently on the consumer side, a build-time check compares `<keep class>` specs against the AAR's `proguard.txt` and warns per uncovered spec.

`keepResources` was removed in the same pass — it was the same thing as `keep.xml` with the sole convenience of not needing a file.

---

## 7. Decision 5: resource names carry a namespace fingerprint

Resource names are flattened as `type/name` in the host and cannot be isolated by package the way class names can via `<namespace>.__molt`. Two independently obfuscated SDKs picking the same short name collide when the host merges resources.

Lengthening names to 3–5 letters lowered the odds from 1.7% to 0.05% — still probabilistic.

Now the short names start with a two-letter fingerprint derived from the namespace:

```
com.example.shell.lib  -> xm  ->  res/layout/xmchd8.xml
com.example.other.sdk  -> ms
com.acme.sdk           -> mg
```

Different namespaces get different fingerprints, so names differ at the first character — **collision is impossible**. The residual risk is only "same fingerprint (1/676) and same random part (0.05%)" ≈ 7e-7.

Cost: two extra characters, and resources of one package share a prefix (revealing "same package", not purpose).

---

## 8. Decision 6: consumer rules feed the whole-package R8

The package runs R8 itself. If it ignored the merged modules' `consumer-rules.pro`, those "the consumer must not remove this" rules would be lost in this pass — reflection entries would be shrunk away.

So the rule order is:

```
-applymapping <mappingFile>
generated rules (manifest components / XML Views / junk / fog / repackageclasses)
project proguard files (proguardFiles, or reflected from buildTypes)
merged modules' consumer rules
aapt2 --proguard
```

---

## 9. Implementation: the merge algorithm

Input is the **raw, untransformed AAR** (the output of `bundle<Variant>Aar`).

### 9.1 Namespace normalisation

The merged manifest's `package` becomes the entry module's namespace. References from merged modules to their own `R` are remapped:

```
com/example/res/R       -> com/example/lib/R
com/example/res/R$color -> com/example/lib/R$color
```

Only owners **exactly equal to `<depNs>/R` or starting with `<depNs>/R$`** are touched; field names and descriptors stay. `BuildConfig` is not remapped — it is a real class and keeps its own package.

An AAR's `classes.jar` contains no `R.class` (AGP strips it), so only **references** are remapped; there is no definition to move.

### 9.2 Resource merging

- **File resources** (`res/<type>/<name>.<ext>`): same name means conflict
- **values resources**: merged at **name granularity** per `<type>/<name>`, not by replacing whole files

Conflict policy `conflictPolicy`: `fail` (default) or `firstWins`. **Renaming is not allowed to resolve conflicts** — that would change the external contract.

### 9.3 R.txt

Union of `type name` lines. `int[] styleable Foo { ... }` and `int styleable Foo_attr N` must move **as a pair**; a broken index fails the build.

### 9.4 Manifest

`uses-sdk` takes the max; `uses-permission` / `uses-feature` / `queries` are de-duplicated by name; components are de-duplicated by FQCN with the entry winning; **`android:authorities` conflicts must fail** (process-wide identity; silently overriding crashes at runtime).

### 9.5 Other entries

Merge `assets`; fold `libs/*.jar` into `classes.jar`; merge `jni/<abi>` per ABI; concatenate and de-duplicate `proguard.txt`; take the max of `aar-metadata.properties`; drop `annotations.zip` / `lint.jar` / `public.txt`; never produce or carry `META-INF/molt/**`.

---

## 10. Measurements

| Finding | Reading |
|---|---|
| Runtime vs compile closure | `[:library,:resources]` vs `[:base,:core,:library,:resources]` |
| Per-module renaming always dangles | `color/color_2E79B8 not found` |
| AGP's embedded R8 is usable | 8.0.2→8.0.46 / 8.5.1→8.5.27 / 8.13.2→8.13.19 / 9.3.1→9.3.16 |
| `getProguardFiles` reflection | present in 4.2.0 / 7.4.2 / 8.0.2 / 8.5.1 / 8.13.2 / 9.3.1; **absent in 3.6.4** |
| Component renaming via R8 mapping | `LibraryActivity -> __molt.a`, manifest and layout updated |
| `mappingFile` takes effect | a hand-written `-> __molt.zzz` was honoured |
| Resource fingerprint partitioning | `com.example.shell.lib -> xm`, artifact `res/layout/xmchd8.xml` |
| Consumer rules are merged | both entry and merged modules' rules land in the AAR's `proguard.txt` |
| Reference gap in `single` mode | the published AAR has no `lib_name`; the host link fails with `resource ... not found` |

---

## 11. Boundaries and trade-offs

| Limitation | Nature |
|---|---|
| No `resources.arsc` | Structural: an AAR's resource table is synthesised when the consumer links, so only name-level obfuscation is possible |
| External dependencies are outside the whole-package R8 | Intentional: the consumer's R8 handles them, `-dontwarn` masks the missing classes |
| `single` cannot attribute external dependencies' resources | References hitting unmerged project deps fail; ones in neither the package nor a dependency may be an external resource or a typo, so they only warn |
| Project deps cannot go into the POM | They have no Maven coordinates, so with project deps only `merge` works |
| Coordinate de-duplication is impossible | Structural: merging folds several coordinates into one |
| The fingerprint is two letters | Same-fingerprint odds 1/676, combined ≈ 7e-7 |
| R8 behaviour follows the AGP version | Inherent to using the embedded R8, in exchange for zero dependencies and version alignment |
