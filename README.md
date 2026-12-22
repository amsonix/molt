# Molt Gradle Plugin

[![license](https://img.shields.io/github/license/amsonix/molt)](LICENSE)
[![build](https://img.shields.io/github/actions/workflow/status/amsonix/molt/feature-probe.yml?branch=main&label=build)](https://github.com/amsonix/molt/actions/workflows/feature-probe.yml)
[![AGP 8.0.2 – 9.3.1](https://img.shields.io/badge/AGP-8.0.2%20%E2%80%93%209.3.1-blue)](docs/COMPATIBILITY.md)
[![release](https://img.shields.io/github/v/release/amsonix/molt?label=release)](https://github.com/amsonix/molt/releases)
[![PRs welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](https://github.com/amsonix/molt/pulls)

Build-time obfuscation for Android code & resources: inject junk code, rewrite resources and DEX during normal `assemble` / `bundle`, and emit a merged mapping file. **No extra Gradle tasks required.**

Applies to **application** modules (protecting APK/AAB) or **library** modules (protecting an AAR you deliver separately), with the same `molt { }` configuration.

Use cases: raise the cost of reverse engineering / repackaging, protect resources from automated extraction, isolate multi-channel or white-label builds, and ship an SDK.

中文文档：[README.zh-CN.md](README.zh-CN.md)

| | |
|---|---|
| Plugin ID | `io.github.amsonix.molt` |
| Extension | `molt { }` |
| Version | `1.8.0` |
| Requirements | AGP **8.0.0 – 9.3.x** (probed) · [probe report](docs/COMPATIBILITY.md) |
| Build cost | measured on a real multi-module app: **no measurable overhead for the pre-1.7 feature set**; the opt-in DEX flatten is measured separately · [benchmark](docs/PERFORMANCE.md) |

## What it does

| Feature | Description |
|---------|-------------|
| Junk Code | Generates [utility classes](#glossary) to add DEX complexity (`light` / `medium` / `heavy`); optional Activities require `activityCountPerPackage` + `mergeJunkManifest` to register in the Manifest |
| Resource overlay | Rewrites image metadata and optional XML comments at compile time (pre-packaging source set) |
| Resource table obfuscation | Rewrites `resources.arsc` and `res` paths inside APK/AAB after packaging |
| Component rename | Maps four component types to random short FQCNs (e.g. `SplashActivity` → `a.b.c`); patches DEX / Manifest |
| View rename | Replaces custom View FQCNs in layouts |
| String encryption | Class-file stage (pre-R8) ASM: `LDC` string → ChaCha20 ciphertext + `Fog.d(...)` decrypt; `static final String` uses the ConstantValue channel; project packages; 128-bit master key random per build unless `stringEncrypt.key` is set; one key per class, master key never enters the dex; optional per-site keys; R8 then handles dex splitting |
| DEX nop perturbation (removed) | The 1.6 `dexPerturb` nop-injection implementation was removed in 1.7.0. Deprecated `enabled`/`intensity` remain for compatibility, warn when set, and do not change artifacts — see `dexControlFlow` |
| Control-flow flattening | Class-file-stage (pre-R8) block state machine (`cff`, opt-in off by default; auto keep, loops transformed by default `skipLoops=false`, limits 1000 instructions/100 blocks; deterministic method cap with `priorityClasses`/`priorityPackages`, loop-bearing class priority, generated junk/fog/fogassets excluded; candidate/budget/skip reasons logged) |
| DEX-level flatten (opt-in) | Post-R8 packed/sparse-switch flatten with method-seeded random state keys, preserved line-number/debug info, an if-chain fallback, and a predecessor-preserving successor-set partitioned fallback, enabled by `dexControlFlow { enabled.set(true); flatten.set(true) }` (default off; legacy internal `-Pmolt.dexControlFlow.flatten=true` override retained for CI). Current full-feature: 91,579 methods (45,672 shared + 45,907 partitioned), with all-class ART verify and cold start passing on the Pixel 4; conservative admission still limits coverage (type-conflict 10,557; invalid-register 5,774). See [docs/design/DEX-FLATTEN.md](docs/design/DEX-FLATTEN.md) |
| Assets perturbation | Injects junk fields / comments / seed-derived junk files into `assets/` (APK + AAB) |
| Assets encryption | Manifest-matched assets encrypted + `AssetManager.open()` call sites rewritten to `FogAssets.open()` (ContentProvider auto-init); openFd const calls auto-excluded, AAPT no-compress media extensions (35: jpg/mp4/mp3/ttf...) excluded at intent layer, encrypted entries forced DEFLATED (openFd always throws — no ciphertext-fd state) |
| Mapping merge | Merges R8, resource, and rename mappings for Crashlytics upload |
| Baseline Profile | Recompiles `baseline.prof` / `baseline.profm` using the merged mapping |
| Keep verification | Optional check that kept resources were not obfuscated |
| Runtime-lookup keep | Scans `getIdentifier` constants before resource renaming and keeps matching names (APK/AAB; scan failure warns but does not fail the build) |
| String self-check | `leakGate=fail/warn/off` gate + report + evidence reuse for APK/AAB/AAR/JAR; legacy `molt.failOnConstantValueLeak=true` means `fail` |
| DEX verify / retrace | Reparses rewritten DEX (registers/branches/payload/try); app `retrace<Variant>DexStackTrace`, AAR `retrace<Variant>AarStackTrace`; warns below 20% debug-info coverage |
| Publish-artifact scan | `publish` runs `verifyPublishArtifacts` first to scan publishable jars / sources jars; real identifiers are injected via `-PmoltSensitivePatterns` |

> **Pipeline**: compile-time junk / resource overlay → R8 → post-R8 rename + resource table obfuscation → merged mapping.

## Threat model (security boundary)

**Goal**: static-unpack resistance — prevent reading sensitive config, locating business logic, or restoring resource mappings by unpacking the APK/AAB.

**Boundaries (honest)**:
- All client-side encryption (commercial included) keeps keys on-device: **does not resist targeted attacks** (determined reverse engineers can recover via the decrypt functions)
- `Fog`/`FogAssets` class names are seed-derived and randomized per build (e.g. `Fxg3`, `Fovqk1`), but the decrypt functions still live in the app dex: a targeted analyst who locates the decrypt function can still recover plaintext — known boundary
- Call-site rewrite covers constant bytecode calls only; dynamic-path / reflection reads stay **unencrypted** (build-time warning)
- openFd / WebView direct reads bypass the Java decrypt layer: openFd-consumed media files are not encrypted (intent layer); for WebView `file:///android_asset/`, migrate to `WebViewAssetLoader` (its `open()` calls are auto-rewritten)

## Glossary

| Term | Meaning |
|------|---------|
| AGP | Android Gradle Plugin |
| R8 | Android code shrinker / obfuscator. App channel: Release needs `isMinifyEnabled = true` for post-R8 rename. Library package channel: controlled by `aarPackage { minifyEnabled }` (default `false`), independent of AGP's own `minifyEnabled`. Library compile-time channel: not used |
| Post-R8 | Artifact transform stage after R8 finishes and before the final APK/AAB is produced |
| DEX | Android bytecode packaged into APK/AAB |
| Utility class | Junk Code helper class with random methods/fields; not a manifest component; Manifest unchanged by default |
| FQCN | Fully qualified class name, e.g. `com.example.SplashActivity` |
| Overlay | Compile-time rewrite layered onto source/resources before compilation |
| Mapping | Obfuscation name mapping for deobfuscation and Crashlytics |
| Manifest | `AndroidManifest.xml` |
| Variant | Build variant, e.g. `googleRelease` (flavor + buildType, lowercase) |

## Quick start

**1. Add the plugin**

`settings.gradle.kts`:

```kotlin
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("io.github.amsonix.molt") version "1.8.0" apply false
}
```

> For local plugin development, use a composite build: `pluginManagement { includeBuild("path/to/molt") }`. App-side `molt { }` config stays the same.

> **Distribution**: 1.3.0 and earlier were published to the Gradle Plugin Portal only; from 1.4.0
> the plugin is also on **Maven Central** (`repo1.maven.org`), so `mavenCentral()`-only builds
> can resolve `id("io.github.amsonix.molt")`.

> **Release gate**: publish tasks run `verifyPublishArtifacts` first, which scans the
> publishable jars for sensitive identifiers. Maven Central releases are permanent, so a real
> project id in a source comment would ship inside `*-sources.jar` forever.
> Built-in rules cover leak *shapes* (absolute home paths, private IPs, token formats); real
> identifiers must be injected via the `MOLT_SENSITIVE_PATTERNS` secret or a local
> `.molt-sensitive-patterns` file (see `.molt-sensitive-patterns.example`). Without injection
> the task prints a warning — a real project id would not be caught.


**2. Apply to the app module**

`app/build.gradle.kts`:

```kotlin
plugins {
    id("com.android.application")
    id("io.github.amsonix.molt")
}

android {
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(/* ... */)
        }
    }
}

molt {
    junkCode { profile.set("light") }
}
```

See [Configuration template](#configuration-template) or the [full reference](docs/CONFIG.md).

**3. Build as usual**

```bash
./gradlew :app:assembleRelease
# or
./gradlew :app:bundleRelease
# library / SDK: merge into one protected AAR + POM under build/molt-aar/
./gradlew :library:moltAarPackageRelease
./gradlew :library:moltPublishAarPackageReleaseToMavenLocal
```

> **Why it is needed**: obfuscation removes symbols from the external contract — a renamed symbol is invisible outside the package and may change across versions. An app is the end product, so the boundary exists naturally; an AAR has hosts outside it, so **the boundary must be declared**. `aarPackage` rebuilds that boundary on a half-product. See [section 1 of the guide](docs/LIBRARY.md#1-core-concept-package-visibility-and-isolation).

### Library (standalone SDK delivery)

```kotlin
// library/build.gradle.kts
plugins {
    id("com.android.library")
    id("io.github.amsonix.molt")
}

group = "com.example.sdk"        // publish coordinate (groupId)
version = "1.2.0"                // required, validated on publish

molt {
    seed.set(7)                                   // defaults to namespace.hashCode()

    componentRename.enabled.set(true)
    componentRename.excludePatterns.set(listOf("com.example.sdk.PublicActivity"))
    viewRename.enabled.set(true)
    viewRename.excludePatterns.set(listOf("com.example.sdk.PublicView"))

    aarPackage {
        mode.set("merge")                          // merge project modules from the runtime closure
        minifyEnabled.set(true)                   // run R8 over the merged graph
    }
}
```

Artifacts land in `build/molt-aar/<variant>/` — the AAR, a POM, `r8-mapping.txt` and `resource-mapping.txt`.

**Why package visibility is the premise for all of this, the eight options, how to declare the public surface, caveats and troubleshooting: [Library / SDK delivery](docs/LIBRARY.md).**

### Pure JVM (`java-library` / `java`)

Use the **same** `io.github.amsonix.molt` id — the plugin auto-dispatches by project type (Android → Android channels, `java-library`/`java` → JAR channel). The JAR channel has **no Android/AGP dependency** — only `mavenLocal()/mavenCentral()/gradlePluginPortal()` are needed, no `google()` repo. It rewrites the project's `jar` output in place via the `moltObfuscateJar` task.

```kotlin
// build.gradle.kts
plugins {
    `java-library`
    id("io.github.amsonix.molt") version "1.8.0"
}

molt {
    cffEnabled.set(true)                  // control-flow flattening (ASM)
    includeClasses.set(listOf("com/example/internal/Foo"))  // internal names (slashes)

    stringEncryptEnabled.set(true)       // LDC strings -> cipher + StringFog.d()
    key.set("6a09e667f3bcc908b2fb1366ea957d3e")  // 128-bit master key; pin it for reproducible CI
    perSitePatterns.set(listOf("token"))  // per-site keys for matching strings (1.6)
    seed.set(7)                          // only affects class names/other randomization, no longer the key
    projectPackagePrefixes.set(listOf("com/example"))  // only these packages get string encryption

    renameClasses.set(true)              // opt-in: reflection/ServiceLoader risk is yours
    classMapping.put("com/example/internal/Foo", "com/example/internal/Xa9")
}
```

| Option | Default | Notes |
|---|---|---|
| `cffEnabled` | `true` | `includeClasses` uses internal names (`com/example/Foo`); empty = no classes flattened |
| `stringEncryptEnabled` | `false` | A pure-Java `molt.jvm.StringFog` helper is compiled into the jar; needs a JDK at build time |
| `decryptVariants` | `4` | Number of decrypt entry points (`d0..dN-1`), call sites assigned by ciphertext hash; hooking one entry yields only its share |
| `key` | unset → random per build (warning) | 128-bit master key (32 hex chars), same meaning as Android `stringEncrypt.key`; pin it for reproducible CI |
| `perSitePatterns` | empty | Each matching site gets its own key (per-site; new in 1.6 for the JAR channel) |
| `leakGate` | `warn` | 1.6: class-file self-check gate (`fail` / `warn` / `off`); report `string-gate-report-jar.txt`; legacy `molt.failOnConstantValueLeak=true` means `fail` |
| `projectPackagePrefixes` | empty | Only classes under these packages get string encryption |
| `renameClasses` | `false` | ASM remap of explicitly mapped classes; all classes are re-written so references stay in sync |
| `classMapping` | empty | `internal name -> internal name`; not auto-generated |

`renameClasses` and string encryption can break reflection, `ServiceLoader`, serialization and config-driven class names — keep such classes out of `classMapping` / `projectPackagePrefixes`. The helper's `d()` method and the encryption format are shared with the Android channels (single source of truth in `StringEncryption`), so a single toolchain upgrade cannot desync them.

Full design notes: [JAR channel design](docs/design/JAR-DESIGN.md).

## Common configuration

Daily use usually needs only the blocks below. **All options** (top-level, `resourceObfuscate` details, `verify*` / `failOn*`, etc.) are in [docs/CONFIG.md](docs/CONFIG.md).

### Top-level (common)

| Option | Default | Description |
|--------|---------|-------------|
| `enabled` | `true` | Master switch |
| `enabledBuildTypes` | `release` | Apply only to listed build types; add custom types (e.g. `alpha`, `debug`) as needed |
| `seed` | `applicationId.hashCode()` | Obfuscation seed; stable per applicationId |
| `autoDiscoverKeepXml` | `true` | Scan `res/raw/keep.xml` automatically |

### `junkCode { }`

Generates junk code at compile time and packages it into DEX.

| Option | Default | Description |
|--------|---------|-------------|
| `profile` | `light` | Utility class scale: `light` / `medium` / `heavy` / `custom` |
| `activityCountPerPackage` | `0` | Activities per sub-package; `0` = no components |
| `mergeJunkManifest` | `false` | Merge junk Activities into Manifest (requires previous option > 0) |

`profile` presets (utility classes only): `light` 30 classes · `medium` 100 · `heavy` 1500. See [CONFIG.md](docs/CONFIG.md#junkcode--).

```kotlin
// Default: utility classes only
molt { junkCode { profile.set("light") } }

// Utility classes + Activities in Manifest
molt {
    junkCode {
        profile.set("medium")
        activityCountPerPackage.set(2)
        mergeJunkManifest.set(true)
    }
}
```

### `componentRename { }` / `viewRename { }`

Post-R8 class renames (see [Glossary](#glossary)). Example:

```
com.example.app.SplashActivity  →  a.b.c
```

Simple names change too — not package-only renames. Both blocks default to `enabled = true`; disable per variant if needed.

### `variantConfig { create("<variant>") { } }`

Override global settings per variant (e.g. `googleRelease`):

```kotlin
variantConfig {
    create("googleRelease") {
        junkCode { profile.set("heavy") }
        componentRename { enabled.set(false) }
    }
}
```

Override summary: [CONFIG.md → variantConfig](docs/CONFIG.md#variantconfig-createvariant--).

## Configuration template

```kotlin
molt {
    junkCode {
        profile.set("medium")
        // No Activities / Manifest by default; enable when needed:
        // activityCountPerPackage.set(2)
        // mergeJunkManifest.set(true)
    }

    resourceObfuscate {
        imageAntiDetect.set(true)
    }

    bundleResourceObfuscate {
        enabled.set(true)
        obfuscateApk.set(true)
    }

    componentRename { enabled.set(true) }
    viewRename { enabled.set(true) }

    autoDiscoverKeepXml.set(true)

    variantConfig {
        create("googleRelease") {
            junkCode { profile.set("heavy") }
            verify {
                verifyApkKeep.set(true)
                verifyBundleKeep.set(true)
            }
        }
    }
}
```

## Protecting resources

Declare resources that must stay readable in `res/raw/keep.xml`:

```xml
<resources xmlns:tools="http://schemas.android.com/tools"
    tools:keep="@string/app_name,@layout/activity_main" />
```

- **Exact entries** (`@layout/foo`): keep original name when present in the artifact
- **Wildcard prefixes** (`@drawable/ad_*`): whitelist only; not required to exist

The plugin merges keep files from the app and library dependencies.

## Output artifacts

Default output root: `<rootProject>/build/molt/<variant>/` (not under `app/build`).

| Path | Description |
|------|-------------|
| `build/molt/<variant>/component-mapping.json` | Component rename mapping (JSON) |
| `build/molt/<variant>/component-mapping.txt` | Component rename report |
| `build/molt/<variant>/view-mapping.json` | View rename mapping |
| `build/molt/<variant>/apk-resource/resources-mapping.txt` | APK resource table obfuscation mapping |
| `build/molt/<variant>/bundle-resource/resources-mapping.txt` | AAB resource table obfuscation mapping |
| `app/build/outputs/mapping/<variant>/molt-mapping.txt` | **Merged mapping** (R8 + rename); Crashlytics upload target |
| `app/build/molt/molt-junk-keep.pro` | Auto-generated ProGuard keep for junk classes |

Run `./gradlew :app:moltPrintVariantPlan` to print flags and paths for each variant.

## Notes

1. **R8 requirement depends on the channel.** App channel (APK/AAB): Release must set `isMinifyEnabled = true` — Component / View rename patches DEX after R8 and is skipped when minify is off. Library channels: compile-time mode (`aarPackage { mode = off }`, default) does not touch R8 at all; package mode runs R8 through `aarPackage { minifyEnabled = true }` (default `false`) — do **not** also enable AGP's own `minifyEnabled`.
2. **Default build types**: default is `enabledBuildTypes = ["release"]` only. Add `debug`, `alpha`, or other custom build types explicitly when needed.
3. **Junk** `profile` **≠ Manifest**: `light/medium/heavy` only scales utility classes; Manifest changes need `activityCountPerPackage` + `mergeJunkManifest`.
4. **Keep before obfuscate**: put ad / Firebase / SDK-critical resources in `keep.xml`; enable `verifyApkKeep` / `verifyBundleKeep` when appropriate.
5. **AGP version**: 8.13.x recommended; mismatch warns by default, or set `failOnAgpToolchainMismatch = true` to fail the build.
6. **Crashlytics hook**: set `failOnCrashlyticsHookFailure = true` in production if upload wiring must not silently skip.
7. **Configuration Cache**: compatible with Gradle Configuration Cache; enable `org.gradle.configuration-cache=true` in `gradle.properties` (see [COMPATIBILITY.md](docs/COMPATIBILITY.md)).
8. **Crashlytics + reproducibility**: the Crashlytics Gradle plugin regenerates a new `mapping_file_id` resource on every build, which re-triggers R8 (resource shrinking) and therefore invalidates incrementality and makes artifacts non-byte-reproducible. This is expected; each build ships its own matching upload. If you need byte-reproducible builds, pin/cache the mapping file id (e.g. commit `mappingFileId.txt`) or drop the Crashlytics plugin for those builds.
9. **Mapping is input-sensitive**: the rename mapping is regenerated from scanned sources (app + library modules). Any source file change re-rolls *all* renamed names — do not rely on stable class names across builds; always upload the merged mapping produced by the same build.

## Upgrading AGP

When bumping AGP / Gradle in your project:

1. Run `./tools/agp-compat.sh` (or CI matrix) on the molt repo against the target AGP.
2. Run `FEATURE_PROBE_TIER=gate ./tools/feature-probe.sh` for feature regressions.
3. Temporarily set `molt { failOnAgpToolchainMismatch.set(true) }` to catch aapt2-proto / bundletool pin drift.
4. Rebuild release APK/AAB and verify `molt-mapping.txt` + Crashlytics upload wiring (`moltPrintVariantPlan`).

See [docs/COMPATIBILITY.md](docs/COMPATIBILITY.md) for the verified matrix and probe details.

## Sample project

The `sample/` directory contains a minimal app + library + flavor setup.

**Plugin resolution (pick one):**

- **Composite build** (recommended for molt repo development): in `sample/settings.gradle.kts`, use `pluginManagement { includeBuild("..") }` and drop `mavenLocal()`.
- **Maven Local**: publish first with `./gradlew :plugin:publishToMavenLocal`, then build sample (current default in repo).

```bash
./gradlew -p sample :app:assembleGoogleRelease
```

See [sample/README.md](sample/README.md).

## More docs

All maintained topic docs under `docs/` are bilingual: an English `NAME.md` and a Chinese `NAME.zh-CN.md`.
Release notes are versioned under `docs/releases/<version>.md` with a matching `<version>.zh-CN.md`.
One-off research, verification or plan snapshots are folded into their owning topic doc; do not add a separate dated file.

| Doc (English · 中文) | Covers |
|----------------------|--------|
| [ACCEPTANCE](docs/ACCEPTANCE.md) · [中文](docs/ACCEPTANCE.zh-CN.md) | Acceptance criteria, verification coverage and device evidence |
| [CONFIG](docs/CONFIG.md) · [中文](docs/CONFIG.zh-CN.md) | Full configuration reference |
| [ROADMAP](docs/ROADMAP.md) · [中文](docs/ROADMAP.zh-CN.md) | Roadmap, backlog and the 1.8.0 plan/delivery record |
| [RESEARCH](docs/RESEARCH.md) · [中文](docs/RESEARCH.zh-CN.md) | Research notes, competitive positioning and engineering records |
| [PERFORMANCE](docs/PERFORMANCE.md) · [中文](docs/PERFORMANCE.zh-CN.md) | Build overhead and performance measurements |
| [COMPATIBILITY](docs/COMPATIBILITY.md) · [中文](docs/COMPATIBILITY.zh-CN.md) | AGP/Gradle compatibility |
| [FEATURE-PROBE](docs/FEATURE-PROBE.md) · [中文](docs/FEATURE-PROBE.zh-CN.md) | Feature-probe matrix design and CI tiers |
| [CHANNEL-MATRIX](docs/CHANNEL-MATRIX.md) · [中文](docs/CHANNEL-MATRIX.zh-CN.md) | APK/AAB/AAR/JAR channel capability matrix |
| [LIBRARY](docs/LIBRARY.md) · [中文](docs/LIBRARY.zh-CN.md) | Library / SDK delivery |
| [DEX-FLATTEN design](docs/design/DEX-FLATTEN.md) · [中文](docs/design/DEX-FLATTEN.zh-CN.md) | DEX-level flatten design, safety and measurements |
| [JAR design](docs/design/JAR-DESIGN.md) · [中文](docs/design/JAR-DESIGN.zh-CN.md) | JAR channel design |
| [LIBRARY design](docs/design/LIBRARY-DESIGN.md) · [中文](docs/design/LIBRARY-DESIGN.zh-CN.md) | AAR package-mode design |
| [1.8.0 release notes](docs/releases/1.8.0.md) · [中文](docs/releases/1.7.0.zh-CN.md) | 1.8.0 notes; 1.3.0–1.8.0 use the same versioned pairing in `docs/releases/` |

Integration sample and plugin-development docs: [sample/README.md](sample/README.md), [plugin/README.md](plugin/README.md); release history: [plugin/CHANGELOG.md](plugin/CHANGELOG.md).
