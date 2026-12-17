# Channel capability matrix (Android A/L/P + JVM/JAR)

> Purpose: check "does this capability exist on this channel, and how do I turn it on".
> Usage guide: [LIBRARY.md](LIBRARY.md). Design rationale: [design/LIBRARY-DESIGN.zh-CN.md](design/LIBRARY-DESIGN.zh-CN.md) (Chinese).

## 1. The three channels

| Code | Trigger | Artifact |
|---|---|---|
| **A** = app | `com.android.application` | APK / AAB |
| **L** = library compile-time | `com.android.library`, `aarPackage { mode = off }` (default) | no protected AAR; only injects code/resources at compile time |
| **P** = library package | `com.android.library`, `aarPackage { mode = single or merge }` | AAR + POM + mappings under `build/molt-aar/<variant>/` |

The three Android channels share the same `molt { }` DSL and the same variant plan; they differ only in **where artifact rewriting is attached**.
The JVM/JAR channel (`java-library` / `java`) is a separate fourth channel; see §7 for JVM/JAR capability details.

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
| assets protection / encryption | ✅ (typed raw overload, 1.7 P0-2) | ❌ | ✅ | `assetsProtect.enabled` / `assetsEncrypt.enabled` |
| Control-flow flattening (`cff`, opt-in) | ✅ | ❌ | ❌ | `cff.enabled`; the JAR channel also supports class-level CFF |
| DEX control flow + flatten (opt-in) | ✅ | ❌ | ❌ | `dexControlFlow.enabled`, optional `flatten`; app DEX only |
| `dexPerturb` (legacy, no-op) | ❌ | ❌ | ❌ | implementation removed in 1.7.0; compatibility switches only |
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

## 7. Capability details by channel (including JVM/JAR)

> This detailed table started as the 1.6.0 audit and is kept current; 1.7 additions are noted inline. The "automated assertion" column names where the check lives today; a channel marked ❌ is not wired.

| Capability | A (APK/AAB) | P (AAR) | J (JVM jar) | Automated assertion |
|---|:---:|:---:|:---:|---|
| Class-level CFF (opt-in) | ✅ | ❌ | ✅ | App: CFF smoke/full-feature; JAR: CFF test; AAR package: no class-level CFF |
| DEX control flow + flatten (1.7, opt-in) | ✅ | ❌ | ❌ | App: DEX counters and all-class ART; `flatten` opt-in; AAR/JAR do not run a DEX transform |
| Key model (explicit key / unset warning / per-class key) | ✅ | ✅ | ✅ (`key`) | APK: fixed key same-hash builds + `-PnoSampleKey` warning; JAR: `-PjvmKey` determinism; AAR: sample fixed key + reflection |
| ChaCha20 + stream diffusion | ✅ | ✅ | ✅ | APK `fogbench=`; AAR/JAR real-JVM reflection decrypt |
| `static final String` ConstantValue | ✅ | ✅ | ✅ | APK `const=ok`; AAB dex has no plaintext; AAR/JAR reflection |
| per-site keys (`perSitePatterns`) | ✅ | ✅ | ✅ (new in 1.6) | APK `perseite=ok`; AAB/AAR plaintext gone; JAR unit + sample fixture |
| Self-check gate/report/evidence | ✅ APK/AAB (source-residual split, 1.7 P0-1) | ✅ class-file (1.6) | ✅ class-file (1.6) | APK/AAB: `inScopeLeaked`/`projectPackageLeaked`/`externalLeaked` split and source-residual `fail`; AAR `string-gate-report-aar.txt` / JAR `string-gate-report-jar.txt`; evidence reuse; legacy `molt.failOnConstantValueLeak` applies; `ClassStringLeakGateTest` |
| Output DEX structural verification | ✅ APK/AAB | — (no DEX) | — (no DEX) | sample build; AGP matrix (4 rows) |
| Retrace task | ✅ app variants | ✅ AAR package (1.6) | ❌ (no R8 mapping) | app `sample/retrace-probe.txt`; AAR `sample/library-retrace-probe.txt` (a→readStyleable) |
| Runtime name-lookup keep | ✅ APK/AAB (qualified names + unresolved classification, 1.7 P0-2) | ❌ (handled on app side) | — | APK `lookup=ok`/`lookupfull=ok`; AAB build scan; 21 unresolved classified |
| Publish-artifact sensitive scan | plugin-level, not per channel | | | `verifyPublishArtifacts` (G35) |
