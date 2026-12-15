# Capability matrix across the three channels

> Purpose: check "does this capability exist on this channel, and how do I turn it on".
> Usage guide: [LIBRARY.md](LIBRARY.md). Design rationale: [design/LIBRARY-DESIGN.zh-CN.md](design/LIBRARY-DESIGN.zh-CN.md) (Chinese).

## 1. The three channels

| Code | Trigger | Artifact |
|---|---|---|
| **A** = app | `com.android.application` | APK / AAB |
| **L** = library compile-time | `com.android.library`, `aarPackage { mode = off }` (default) | no protected AAR; only injects code/resources at compile time |
| **P** = library package | `com.android.library`, `aarPackage { mode = single or merge }` | AAR + POM + mappings under `build/molt-aar/<variant>/` |

All three share the same `molt { }` DSL and the same variant plan; they differ only in **where artifact rewriting is attached**.

- **A**: the artifact is the destination, so rewriting applies to the APK/AAB directly
- **L**: the artifact is untouched; molt only injects things into the project at compile time
- **P**: the artifact is an AAR, rewritten after merging

## 2. Protection capabilities

Legend: ✅ available · ❌ not available · — this channel has no such object

| Capability | A | L | P | Switch on P (default) |
|---|:---:|:---:|:---:|---|
| Junk code | ✅ | ✅ | ✅ | `junkCode.enabled` |
| Resource overlay (XML placeholders / image handling / micro-compression) | ✅ | ✅ | ✅ | `resourceObfuscate.injectXmlJunk` etc. |
| keep.xml discovery and merging | ✅ | ✅ | ✅ | `keepXmlFiles` / `autoDiscoverKeepXml` |
| Fog / FogAssets source generation | ✅ | ✅ | ✅ | follows the owning feature |
| String encryption | ✅ | ❌ | ✅ | `stringEncrypt.enabled` (false in library by default) |
| Component renaming | ✅ | ❌ | ✅ | `componentRename.enabled` (same) |
| View renaming | ✅ | ❌ | ✅ | `viewRename.enabled` (same) |
| **Resource name obfuscation** | ✅ | ❌ | ✅ | **always on**, no switch |
| assets protection / encryption | ✅ | ❌ | ✅ | `assetsProtect.enabled` / `assetsEncrypt.enabled` |
| DEX / class perturbation | ✅ | ❌ | ✅ | `dexPerturb.enabled` (legacy; use `dexControlFlow` for real instruction changes) |
| R8 (shrink + class renaming) | ✅ | ❌ | ✅ | `aarPackage.minifyEnabled` (default false) |
| **Bundle resource obfuscation** (`resources.arsc`) | ✅ | ❌ | ❌ | an AAR has no arsc |

## 3. Verification and delivery

| Capability | A | L | P | Notes |
|---|:---:|:---:|:---:|---|
| aapt2 link reference check | ❌ | ❌ | ✅ | `aarPackage.verifyResources` (default true) |
| keep verification | ✅ APK / AAB | ❌ | ✅ AAR | `verifyApkKeep` / `verifyBundleKeep` / `verifyAarKeep` |
| Structural self-check (R refs / resource refs / R.txt) | ❌ | ❌ | ✅ | runs after merge and again after renaming |
| consumer rules coverage check | ❌ | ❌ | ✅ | automatic at build time |
| Mapping output | ✅ | ❌ | ✅ | P: `r8-mapping.txt` + `resource-mapping.txt` |
| Baseline Profile sync | ✅ | ❌ | ❌ | profiles are an APK concept |
| Crashlytics mapping upload | ✅ | ❌ | ❌ | no consumer build context |
| Signing / alignment | ✅ | ❌ | ❌ | AARs are not signed |
| Publish to Maven | ❌ | ❌ | ✅ | `moltPublishAarPackage<Variant>ToMavenLocal` |

## 4. Why the L column is all ❌

With `mode = off`, molt does exactly two things: inject sources/resources into the project (compile time), and **warn when you set artifact-level switches**:

```
molt: :library 启用了 componentRename, stringEncrypt, ..., aarPackage.minifyEnabled,
      但 library 模块不再产出受保护的 AAR；
      这些开关只在 molt { aarPackage { mode.set("single") 或 mode.set("merge") } } 下生效。
```

In other words L is not a "half the features" channel — it is **the compile-time-only channel**. Artifact protection requires P.

## 5. What only one channel has

| Only A | Only P |
|---|---|
| Signing / alignment | Merging dependencies (`mode = merge`) |
| Baseline Profile sync | aapt2 link reference check |
| Crashlytics upload | keep verification (AAR) |
| arsc-level resource name obfuscation | consumer rules coverage check |
| | Publishing AAR + POM + mappings |

## 6. How to verify this table

Whether a switch is really wired on a channel comes down to whether that channel's task declares the matching `@Input`:

```bash
# every P input lives on this task
grep -n "@get:Input" plugin/src/main/kotlin/io/github/amsonix/molt/MoltObfuscateAarPackageTask.kt

# compile-time inputs for L/A
grep -n "@get:Input" plugin/src/main/kotlin/io/github/amsonix/molt/MoltObfuscateGeneratedResourceTasks.kt
```

Only an `@Input` that the task actually reads affects the artifact. A DSL property the task never reads is "set but has no effect" and must appear in the warning list.
