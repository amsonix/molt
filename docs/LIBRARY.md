# Library / SDK delivery

> 中文文档：[LIBRARY.zh-CN.md](LIBRARY.zh-CN.md)

Package an Android library module into a **protected, independently publishable AAR**.

---

## 1. Core concept: package visibility and isolation

Before `aarPackage` makes sense, one idea has to land: **obfuscation changes a visibility boundary, not names.**

### 1.1 Obfuscation removes symbols from the external contract

Once a symbol (class name, resource name, assets path) is obfuscated, it is:

- **no longer visible outside the package** — outside code cannot resolve it by its original name
- **no longer stable across versions** — each build may assign a different name

So a protected artifact always has two layers:

```
┌─────────────────────────────────────────┐
│  Public surface (outside the boundary)  │
│  fixed names, stable across versions,   │
│  addressable by consumers               │
│  Activity / Service / public API /      │
│  kept resources                         │
├─────────────────────────────────────────┤
│  Internal implementation (inside)       │
│  renamed, invisible outside, may change │
│  internal classes / resources / assets  │
└─────────────────────────────────────────┘
```

> **Obfuscation works because everything inside the boundary stops being a promise.**

If the boundary is not drawn, something outside depends on a renamed symbol and breaks at runtime.

### 1.2 An app has a natural boundary; an AAR does not

| | Where the boundary comes from | Must it be declared? |
|---|---|---|
| **app** | the app is the end product; nothing lives outside it | ❌ no |
| **library / AAR** | **nowhere** — there is a host outside the AAR | ✅ yes, explicitly |

An AAR is a half-product: it is linked into a final artifact only after another project consumes it. The host may reference **anything** of yours by name —

- `android:name="com.example.sdk.PublicActivity"` in the manifest
- `<com.example.sdk.PublicView>` in a layout
- custom controls instantiated by their fully-qualified name in code

Rename any of those and the host cannot find them. **An AAR's visibility boundary cannot be guessed — it has to be declared.**

### 1.3 `aarPackage` exists to build that boundary

| Mechanism | Role at the boundary |
|---|---|
| **Merge into one package** (`mode = merge`) | Enlarge the boundary so every cross-module reference sits inside it — only then is renaming self-consistent |
| **Public surface declared** (proguard / consumer-rules / excludePatterns) | State what may be referenced from outside |
| **Components / Views are not renamed** | They live outside the boundary (hosts reference them by name) |
| **Resource name obfuscation + namespace fingerprint** | Resource names inside become invisible, and two SDKs cannot collide |
| **Consumer rules shipped in the AAR** | Make the consumer's R8 respect the boundary |
| **keep verification / reference-closure check** | Verify the boundary has no holes |
| **Mappings published with the artifact** | Names changed, but you can still read a crash report |

Without `aarPackage` you can only choose between "no protection" and "protected but the host crashes" — the missing piece is exactly this boundary.

### 1.4 Two corollaries

**Corollary 1: names outside the boundary must not change.**
Activities, Services, Providers, Receivers, custom Views referenced from XML, public API classes, resources listed in `keep.xml` — all must be protected explicitly. Miss one and it breaks on the consumer's side while **your own build stays green**.

**Corollary 2: anything inside the boundary may change.**
Internal class names, internal resource names, assets paths, string constants — after obfuscation, assume they change on every build. Depending on them across versions (for example hard-coding a resource name for `getIdentifier`) silently breaks on some later upgrade.

---

## 2. Should I use it?

### 2.1 One-line decision

| Situation | `mode` |
|---|---|
| Only an app dependency, packaged by the app | `off` (default) |
| Publishing an AAR, submodule visibility is your responsibility | `single` |
| Publishing an AAR, let molt merge the submodules too | `merge` |

`single` rewrites only this module; getting the submodules into the host is on you — if you cannot, use `merge` (see 2.3).

### 2.2 Capability comparison across the three modes

Same `aarPackage` block; `mode` decides where it actually takes effect:

| | `off` (default) | `single` | `merge` |
|---|:---:|:---:|:---:|
| **Compile-time features** (junk code / resource overlay / keep.xml / Fog) | ✅ | ✅ | ✅ |
| **Artifact rewriting** (class names, resource names, strings, perturbation, assets) | ❌ untouched | ✅ this module only | ✅ whole merged package |
| **Resource name obfuscation** | ❌ | ✅ covers itself only | ✅ covers the merged package |
| **Component / View renaming** | ❌ (warns if enabled) | ✅ | ✅ |
| **Whole-package R8** (`minifyEnabled`) | ❌ tasks not registered | ✅ sees this module only | ✅ sees the whole graph |
| **Reference-closure check** (`verifyResources`) | ❌ | ⚠️ cross-module refs **fail**; unattributable ones warn | ✅ missing refs **fail** |
| **keep verification** (`verifyAarKeep`) | ❌ | ✅ | ✅ |
| **Project-internal dependencies** | — | ❌ **neither merged nor in the POM** | ✅ merged into the package |
| **Produces a protected AAR** | ❌ uses AGP's raw AAR | ✅ `build/molt-aar/<variant>/` | ✅ same |
| **Mappings / publish tasks** | ❌ | ✅ | ✅ |

Read the table as three sentences:

- **`off`** borrows only the compile-time features (injecting junk, overlay, Fog sources into the project); the artifact is **byte-for-byte untouched**. Artifact-level switches warn if you set them.
- **`single`** produces a protected AAR but **only rewrites this module**: submodule classes and resources are neither packaged nor in the POM, so keeping cross-module visibility consistent is your job.
- **`merge`** first folds the project modules in the runtime closure into one package and obfuscates **where the whole picture is visible** — cross-module references stay consistent with no extra work from you.

### 2.3 `single` hands the visibility responsibility to you

With `single`, molt only processes this module. If your code or resources reference a submodule, the host side will be missing something:

| What you reference | What the host sees | When |
|---|---|---|
| A submodule **resource** (`@string/sub_name`) | `resource string/sub_name not found` | **compile time** (link fails) |
| A submodule **class** (`com.sub.Foo`) | `NoClassDefFoundError` | **runtime** |

Measured (an AAR published with `mode = single` has no `lib_name` in its `R.txt`; the host references it by the original name):

```
error: resource string/lib_name (aka com.host.app:string/lib_name) not found
error: failed linking references.
```

The same host builds fine against a `merge` artifact, because `lib_name` is inside the package then.

So before choosing `single`, you must be able to answer yes to at least one of these:

1. **This module references no symbols from submodules** — a genuinely standalone module, the cleanest case
2. **The submodules are published separately and the host will pull them in explicitly** — a POM cannot express project dependencies, so you (or your SDK docs) have to guarantee this step
3. **You fill in those dependencies on the host side** — declaring them manually, or packaging the submodules into another AAR

If none holds, use `merge`.

> Put another way: `single` is not a "simplified merge" — it **moves the cross-module visibility responsibility from the tool to you**. molt warns at build time about project modules you depend on but did not package, but that is only a reminder; whether it is safe depends on the three points above.

### 2.4 Cross-module references are caught at build time

`single` does not merge dependencies, but molt still reads the **AARs of the project modules it did not merge** to learn their resource and class names. Therefore:

- A reference that hits an unmerged dependency's resource or class → **definitely broken, the build fails**, and names it:

  ```
  res/layout/library_overlay.xml 引用了未合并的工程依赖资源 color/color_fd3a69
  （mode=single 不会打包它，请改成 merge 或把该模块单独发布）
  ```

- A reference found neither in the package nor in any unmerged dependency → it might come from an external Maven dependency, or be a typo; the build cannot tell → **warn only**, listed in `link-check.txt`

So `single` is not "warnings only": what is genuinely broken still fails, and only the unattributable cases degrade to a warning.


---

## 3. Quick start

```groovy
// library/build.gradle
plugins {
    id 'com.android.library'
    id 'io.github.amsonix.molt'
}

group = 'com.example.sdk'          // publish coordinate (falls back to namespace)
version = '1.2.0'                  // required, validated on publish

android {
    namespace 'com.example.sdk'
    defaultConfig {
        consumerProguardFiles 'consumer-rules.pro'   // see section 5
    }
    buildTypes {
        release {
            minifyEnabled false                       // must be off, see 4.1
            proguardFiles 'proguard-rules.pro'        // molt picks this up automatically
        }
    }
}

molt {
    componentRename.enabled.set(true)
    componentRename.excludePatterns.set(['com.example.sdk.PublicActivity'])
    viewRename.enabled.set(true)
    viewRename.excludePatterns.set(['com.example.sdk.PublicView'])

    aarPackage {
        mode.set('merge')
        minifyEnabled.set(true)
    }
}
```

Build and publish:

```bash
./gradlew :library:moltAarPackageRelease                      # produce the AAR
./gradlew :library:moltPublishAarPackageReleaseToMavenLocal   # publish
```

---

## 4. The eight options

| Option | Default | Description |
|---|---|---|
| `mode` | `"off"` | `off` disables; `single` handles this module only; `merge` merges project dependencies |
| `excludeDeps` | `[]` | Project modules to skip, e.g. `[":shared"]` (published separately) |
| `artifactId` | `project.name` | Artifact id; groupId / version come from Gradle's `group` / `version` |
| `proguardFiles` | `[]` | Rule files for the whole-package R8; defaults to `buildTypes.*.proguardFiles` |
| `mappingFile` | unset | Previous `r8-mapping.txt`, fed through `-applymapping` to pin assigned names |
| `conflictPolicy` | `"fail"` | Merge conflict policy: `fail` / `firstWins` |
| `minifyEnabled` | `false` | Run AGP's embedded R8 over the merged class graph (shrink + rename) |
| `verifyResources` | `true` | Validate resource references with aapt2 link and emit keep rules |

### 4.1 `minifyEnabled` vs AGP's `minifyEnabled`

Same name, different subject:

| | Who runs R8 | Input |
|---|---|---|
| `android.buildTypes.release.minifyEnabled` | AGP | a single module |
| `aarPackage.minifyEnabled` | molt | **the merged graph** |

**They cannot be enabled together**: AGP's single-module R8 deletes classes before molt merges them. The build fails if you try.

### 4.2 When to use `mappingFile`

R8 assigns names over the whole graph, so adding or removing code can reshuffle them. To keep **already published names stable** (so consumer symbol tables and crash reports still resolve), feed the previous `r8-mapping.txt`:

```groovy
aarPackage {
    mappingFile.set(file('publish/1.1.0-r8-mapping.txt'))
}
```

Classes present in the mapping keep their names; new classes are assigned normally.

---

## 5. Public surface: how to expose something to the outside

**The public surface is what you promise consumers may reference.** Anything not declared is treated as internal and gets renamed.

This is the easiest thing to get wrong, and **no single DSL option covers it** — the public surface lives in four mechanisms, each guarding a different failure point.

### 5.1 I want to expose X — what do I write?

Look it up by what you are exposing:

| What I want others to use | Where to declare it | What happens if you forget |
|---|---|---|
| **A plain class** (`SdkClient`, `Config`, an interface, a callback) | ① `proguard-rules.pro`<br>② `consumer-rules.pro` | the consumer's R8 removes or renames it → **runtime** `NoClassDefFoundError` |
| **An Activity / Service / Provider / Receiver** (the host writes the FQCN in its manifest) | ① ② as above<br>③ `componentRename.excludePatterns` | the host cannot resolve it → **runtime** `ClassNotFoundException`, or the Activity will not start |
| **A custom View** (the host writes the FQCN in a layout) | ① ② as above<br>③ `viewRename.excludePatterns` | inflation fails → **runtime** `InflateException` |
| **A resource** (the host references it by its original name in XML or code) | `keep.xml` | the host fails at **compile time** with `resource string/foo not found` |
| **A reflection entry** (`Class.forName`, `ServiceLoader`) | ① `-keep` (plus `-keepnames`)<br>② the same in consumer rules | reflection cannot find it → **runtime** `ClassNotFoundException` |
| **Parcelable / Serializable** | `-keep class * implements android.os.Parcelable { *; }` (and the same in the jar) | fields are renamed → **runtime** crash while deserializing |

> Plain classes and components/Views both need "two proguard files plus one excludePatterns entry" — **the two proguard files protect two different R8 runs**, see 5.2.

### 5.2 Why one class has to be written twice

There are **two R8 runs** between your source and the consumer's app:

| Who runs it | When | Which rules it reads |
|---|---|---|
| **your** whole-package R8 (`minifyEnabled`) | while building the AAR | `proguard-rules.pro` |
| **the consumer's** R8 | while they build the app | the AAR's `proguard.txt` ← generated from your `consumer-rules.pro` |

```
proguard-rules.pro  ──► protects AAR generation      ──► class survives, name unchanged
consumer-rules.pro  ──► packed into the AAR's        ──► the consumer's R8 leaves it alone
                        proguard.txt
```

Write only the first and the class is correct inside the AAR, but the consumer's R8 sees "nobody uses this" and removes it.

**And**: `consumer-rules.pro` starts empty — AGP does not copy `proguard-rules.pro` into it.

### 5.3 The four mechanisms in detail

#### `proguard-rules.pro` (protects your own R8)

```proguard
-keep class com.example.sdk.api.** { public protected *; }
-keep class com.example.sdk.ReflectiveEntry { *; }
```

#### `consumer-rules.pro` (protects the consumer's R8)

```proguard
-keep class com.example.sdk.api.** { public protected *; }
```

Declare it in `buildTypes` so AGP packs it into the AAR's `proguard.txt`:

```groovy
defaultConfig {
    consumerProguardFiles 'consumer-rules.pro'
}
```

molt compares `<keep class>` specs in your project proguard rules against the AAR's `proguard.txt` and warns per uncovered spec.

#### `excludePatterns` (protects molt's rename stage)

```groovy
molt {
    componentRename.excludePatterns.set(['com.example.sdk.PublicActivity'])
    viewRename.excludePatterns.set(['com.example.sdk.PublicView'])
}
```

Wildcards are supported: `com.example.sdk.*`, `*Hilt_*`.

These two layers do not replace each other: proguard rules act during R8, while component/View renaming happens after R8 in an ASM stage that reads `excludePatterns`.

#### `keep.xml` (keeps resource names)

`res/raw/keep.xml`, or any `res/raw` XML containing `tools:keep`:

```xml
<resources xmlns:tools="http://schemas.android.com/tools"
    tools:keep="@string/api_key,@drawable/sdk_logo" />
```

Resources do not need consumer rules: once the name is kept, the `R.txt` the consumer sees already has the original name.

Measured (a host referencing a renamed resource by its original name):

```
error: resource string/lib_name (aka com.host.app:string/lib_name) not found
error: failed linking references.
```

Adding `@string/lib_name` to `keep.xml` makes the same host project build pass.

### 5.4 Failure timing: why none of them can be skipped

| What you forgot | Who notices | When |
|---|---|---|
| `consumer-rules.pro` | the consumer | **runtime** (their build is green) |
| `excludePatterns` (components/Views) | the host | **runtime** (their build is usually green too) |
| `keep.xml` (resources) | the host | **compile time** (their link fails) |
| `proguard-rules.pro` | the host (if code references it) / the consumer | **compile time** when the class is gone; **runtime** for reflection paths |

**Most failures surface on the host side while your own build stays green.** Resources are the only ones that fail loudly at compile time; the other three wait until runtime — which is why section 7 lists them by symptom.

### 5.5 Minimum public-surface checklist

Walk through this for a typical SDK:

```
1. Put the public API packages into proguard-rules.pro
2. Copy the same into consumer-rules.pro and declare it in defaultConfig
3. Every manifest component and every custom View used in layouts → excludePatterns
4. Resources the host references by their original name → keep.xml
5. Build once and make sure there is no consumer-rules coverage warning
6. Hand the AAR to a real host project, install it and click through
```

Step 6 is not optional: the first five only prove "nothing was left undeclared", not "nothing breaks at runtime".

---

## 6. Build, artifacts and publishing

### 6.1 Tasks and output

```bash
./gradlew :library:moltAarPackageRelease
```

Output in `build/molt-aar/<variant>/`:

```
<artifactId>-<version>.aar            the protected AAR
<artifactId>-<version>.pom            coordinates + external dependencies
r8-mapping.txt                        class name mapping
resource-mapping.txt                  resource name mapping
merge-report.txt                      merge scope and override records (kept on success too)
link-check.txt                        aapt2 reference check result
self-check.txt                        post-merge self check
self-check-after-rename.txt           post-rename self check
keep-verify.txt                       keep verification
work/                                 intermediates (the generated R8 rules etc.); kept on failure for debugging
```

### 6.2 Publishing

```bash
./gradlew :library:moltPublishAarPackageReleaseToMavenLocal
```

Four files land in the local repository:

```
com/example/sdk/my-sdk/1.2.0/
    my-sdk-1.2.0.aar
    my-sdk-1.2.0.pom
    my-sdk-1.2.0-r8-mapping.txt            <- classifier artifact
    my-sdk-1.2.0-resource-mapping.txt      <- classifier artifact
```

The mappings are not in the POM (classifiers never are); consumers pull them explicitly:

```kotlin
// com.example.sdk:my-sdk:1.2.0:r8-mapping@txt
```

For a remote repository, reuse the same coordinates, or point `maven-publish` at the files under `build/molt-aar/<variant>/`.

---

## 7. Common pitfalls

Ordered as symptom → cause → fix.

| Symptom | Cause | Fix |
|---|---|---|
| Your build is green but the consumer's app crashes | Only `proguard-rules.pro` was written, `consumer-rules.pro` was not | Write both; see 5.1 / 5.2 |
| The host cannot find your Activity / View | It was renamed and the host references it by name | Add it to `excludePatterns` |
| `资源冲突：string/xxx 在 A 与 B 中定义不同` | Two merged modules define the same resource name | Remove the duplicate, or `conflictPolicy.set("firstWins")` |
| `开启了 isMinifyEnabled，但它参与 aarPackage 合并` | Double R8 | Turn off AGP's `minifyEnabled` |
| `开启了 aarPackage 但没声明任何组件/View 排除项` | Public surface undeclared | Configure `excludePatterns`, or disable `componentRename`/`viewRename` |
| `这些 -keep class 只写在了工程的 proguard 规则里` | `consumer-rules.pro` missing | Mirror them into `consumer-rules.pro` |
| `产物版本未设置（当前为 "unspecified"）` | `version` not set | Add `version = '1.0.0'` in build.gradle |
| `No signature of method: java.lang.String.set()` | Still writing `aarPackage { version.set(...) }` | Use the project-level `version = '...'` |
| `aarPackage.mode 无法识别` | Wrong value | Only `off` / `single` / `merge` are accepted |
| `compileOnly` project dependency is called out | Neither merged nor in the POM | Change to `api` / `implementation`, or confirm the consumer provides it |
| Resource names are no longer reachable by name | They are inside the boundary | Add them to `keep.xml` to expose them |

### 7.1 Two kinds of resource conflicts

| Kind | Scenario | Handling |
|---|---|---|
| **In-merge duplicates** | Two merged modules define `string/app_name` with different content | `conflictPolicy`: `fail` (default) or `firstWins` (entry wins) |
| **Cross-package collisions** | Two independently obfuscated SDKs pick the same short name | Solved structurally: names carry a two-letter fingerprint derived from the namespace |

In-merge duplicates are Android's overlay semantics; renaming cannot solve them (both modules reference the same entry). With `firstWins`, check the `override:` lines in `merge-report.txt`.

### 7.2 External dependencies are invisible to the whole-package R8

The whole-package R8 only processes merged classes; non-inlined Maven dependencies are completely absent (masked by `-dontwarn`). That is intentional — the consumer's R8 handles them — but know the boundary:

| | Shrink scope |
|---|---|
| the app's R8 | the whole graph (androidx included) |
| the package's R8 | **merged classes only** |

### 7.3 `resourceObfuscate.renameXmlFiles` is deprecated

Setting it has no effect and only warns. Resource name obfuscation now happens at the artifact stage (the merged package for AAR, `resources.arsc` for apps), which covers more: values, `res/raw`, and the R references in code.

---

## 8. Differences from the app channel

| Capability | app | library whole package |
|---|---|---|
| Junk / resource overlay / keep.xml / Fog | ✅ | ✅ |
| String encryption / nop perturbation / assets protection | ✅ | ✅ |
| Resource name obfuscation | ✅ (arsc level) | ✅ (name level + fingerprint) |
| Component / View renaming | ✅ | ✅ |
| R8 (shrink + rename) | ✅ (AGP) | ✅ (invoked by molt) |
| keep verification | ✅ (APK/AAB) | ✅ (AAR) |
| Mapping output | ✅ | ✅ |
| Reference-closure self check | ✅ (aapt2 link guarantees it) | ✅ (aapt2 link check) |
| **Signing / alignment** | ✅ | ❌ AARs are not signed |
| **Baseline Profile** | ✅ | ❌ an APK concept |
| **Crashlytics upload** | ✅ | ❌ no consumer build context |

---

## 9. Scale and memory

Measured 2026-11-27 (AGP 8.0.2 / Gradle 8.13):

| Scenario | Result |
|----------|--------|
| 2321 resources (1500 drawables + 800 strings + existing) | 15 s for the whole package; R.txt covers all 2321 entries, 0 missing; host consumer compiles |
| A single 200 MB asset | fails with `-Xmx512m`; passes from `-Xmx768m` |

**Guidance**: peak memory is about **3× the largest single entry**. For assets of hundreds of MB
(models, video), set `-Dorg.gradle.jvmargs=-Xmx2g` or more. Resource *count* is not a factor
(thousands of resources still finish in seconds).

## 9. Known limitations

1. **Mappings must be merged by the consumer**: the SDK mapping and the host's own mapping are separate files; retrace needs both.
2. **The resource fingerprint is only two letters** (676 partitions): the chance that two SDKs share a fingerprint *and* the random part is about 7e-7.
3. **Name level, not ID level**: an AAR has no `resources.arsc`; the resource table is synthesized when the consumer links.
4. **Modules excluded via `excludeDeps` do not appear in the POM**: declare them normally with `implementation` if the consumer needs them.
5. **Single-module reference checks can only warn**: out-of-package references are legitimate in that mode.
6. **Project dependencies have no Maven coordinates**: so with project-internal deps only `merge` works.

---

## Design background

Why it is designed this way, which alternatives were ruled out, and the measurements behind each decision: [design notes](design/LIBRARY-DESIGN.md).

The full three-channel capability matrix is in [CHANNEL-MATRIX.md](CHANNEL-MATRIX.md).
