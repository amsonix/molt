# Molt configuration reference

Chinese: [CONFIG.zh-CN.md](CONFIG.zh-CN.md)

All public options for the [`molt { }`](../README.md#common-configuration) extension. For day-to-day use, see the common blocks in the README; use this file for verification, `failOn*`, and image overlay details.

See each table’s “variant override” column and the summary at the end for `variantConfig` overrides.

## Top-level

All options below are direct children of `molt { }`; the subheadings are for navigation only. Only `seed` is overridable at the top level through `variantConfig`.

### Execution and compatibility

| Option | Type | Default | Description |
|---|---|---|---|
| `enabled` | `Boolean` | `true` | Master switch |
| `enabledBuildTypes` | `List<String>` | `release` | Apply only to listed build types; add custom types (e.g. `alpha`, `debug`) as needed |
| `seed` | `Int` | app: `applicationId.hashCode()`; library: `namespace.hashCode()` | Obfuscation seed; stable per module identity |
| `obfuscateAttrNames` | `Boolean` | `false` | Include `attr` resource names in renaming. Default keeps them because runtime `AttributeSet.getAttributeName()` and consumer XML refer by name, which static analysis cannot resolve; `style`/`styleable` continue to be renamed. With it on, APK/AAB/AAR all rename attrs; a consumer's hand-written `app:原名=` does not follow the rename |
| `projectPackagePrefixes` | `List<String>` | derived from `applicationId` | Project package prefixes for DEX companion classes |
| `allowUnsignedOutput` | `Boolean` | `false` | Allow unsigned output (local debug only) |
| `failOnAgpToolchainMismatch` | `Boolean` | `false` | Fail when AGP version differs from plugin pin |
| `axmlStrictMode` | `Boolean` | `false` | Fail when binary layout cannot rename View class |

### Keep and artifact verification

| Option | Type | Default | Description |
|---|---|---|---|
| `keepXmlFiles` | `FileCollection` | empty | Extra keep.xml files merged with auto-discovery |
| `autoDiscoverKeepXml` | `Boolean` | `true` | Scan app/library keep files: `res/raw/keep.xml` plus any res/raw XML with `tools:keep` / `tools:discard` |
| `mergeShrinkKeepXml` | `Boolean` | `false` | Merge keep from external shrink-resources plugin |
| `shrinkKeepRelativePath` | `String` | `generated/shrink-resources/{variant}/res/raw/keep.xml` | Shrink keep path template |
| `shrinkKeepGenerateTaskName` | `String` | `generateShrinkKeepXml{Variant}` | Shrink keep task name template |
| `expectedCertificateSha256` | `String` | empty | Expected APK signing certificate SHA-256 (colons/case are optional). When set, the build verifies the actual APK certificate and fails on mismatch; when empty it verifies the signature and writes `integrity-report.txt` |
| `useFirebaseArtifactVerifyBaseline` | `Boolean` | `false` | Use Firebase/google-services artifact verify baseline |
| `verifyApkKeep` | `Boolean` | `false` | Verify kept resources after APK build |
| `failOnMissingApkKeep` | `Boolean` | `true` | Fail build when `verifyApkKeep` finds missing resources |
| `verifyBundleKeep` | `Boolean` | `false` | Verify kept resources after AAB build |
| `failOnMissingBundleKeep` | `Boolean` | `true` | Fail build when `verifyBundleKeep` finds missing resources |
| `verifyAarKeep` | `Boolean` | `false` | Verify kept resource names after the SDK package is produced (reads `R.txt` / res entries). No effect outside `aarPackage` mode |
| `failOnMissingAarKeep` | `Boolean` | `true` | Fail build when `verifyAarKeep` finds missing resources |
| `failOnEmptyArtifactVerifyBaseline` | `Boolean` | `true` | Fail when verify enabled but baseline is empty |
| `failOnMissingShrinkKeepTask` | `Boolean` | `true` | Fail when `mergeShrinkKeepXml` enabled but task missing |

### Release and build integration

| Option | Type | Default | Description |
|---|---|---|---|
| `hookCrashlyticsMappingUpload` | `Boolean` | `true` | Hook Crashlytics upload to use merged mapping |
| `failOnCrashlyticsHookFailure` | `Boolean` | `false` | Fail when Crashlytics upload hook fails |
| `failOnReleaseMinifyDisabled` | `Boolean` | `false` | Fail when post-R8 features enabled but `minifyEnabled=false` |
| `failOnJunkManifestMergeFailure` | `Boolean` | `true` | Fail when junk Manifest merge fails |
| `syncBaselineProfile` | `Boolean` | `true` | Recompile baseline profile from merged mapping |
| `failOnBaselineProfileSyncFailure` | `Boolean` | `true` | Fail when profile recompile fails |
| `baselineProfileHumanReadable` | `File` | variant default | Override `baseline-prof.txt` input |

## `junkCode { }`

Generates junk code in an isolated source set; compiled into DEX.

| Option | Type | Default | Description | Variant override |
|--------|------|---------|-------------|------------------|
| `enabled` | `Boolean` | `true` | Junk Code switch | ✓ |
| `profile` | `String` | `light` | Utility class scale preset | ✓ |
| `packageCount` | `Int` | `5` | Sub-package count (`custom` profile) | ✓ |
| `classCount` | `Int` | `30` | Utility class count, **excludes** Activities (`custom`) | ✓ |
| `methodsPerClass` | `Int` | `8` | Methods per class (`custom`) | ✓ |
| `activityCountPerPackage` | `Int` | `0` | Activities per sub-package; `0` = none | ✓ |
| `excludeActivityJavaFile` | `Boolean` | `false` | Skip Activity `.java`; still emit layout / Manifest snippet | ✓ |
| `mergeJunkManifest` | `Boolean` | `false` | Merge junk Activities into app Manifest (needs `activityCountPerPackage > 0`) | ✓ |
| `resPrefix` | `String` | `junk_` | Activity layout resource prefix | ✓ |
| `packagePrefix` | `String` | `{applicationId}.shell.junk` | Junk class package prefix | — |

### `profile` presets (utility classes only)

| profile | Sub-packages | Utility classes | Methods/class |
|---------|--------------|-----------------|---------------|
| `light` | 5 | 30 | 8 |
| `medium` | 10 | 100 | 12 |
| `heavy` | 30 | 1500 | 20 |
| `custom` | Uses `packageCount` / `classCount` / `methodsPerClass` | | |

## `componentRename { }`

After R8, maps component FQCNs referenced in Manifest / layout / navigation to random short names and patches DEX.

```
com.example.app.SplashActivity  →  a.b.c
com.example.app.MainService     →  z0.re4.hu6
```

Simple names change too — not package-only renames.

| Option | Type | Default | Description | Variant override |
|--------|------|---------|-------------|------------------|
| `enabled` | `Boolean` | `true` | Rename Activity / Service / Receiver / Provider | ✓ |
| `excludePatterns` | `List<String>` | `*.debug.*`, `*Hilt_*`, `*_HiltModules*` | FQCN globs to skip | — |

## `viewRename { }`

After R8, renames custom View classes in layout / navigation XML (system / AndroidX widgets unchanged).

| Option | Type | Default | Description | Variant override |
|--------|------|---------|-------------|------------------|
| `enabled` | `Boolean` | `true` | Custom View rename | ✓ |
| `excludePatterns` | `List<String>` | `*.debug.*`, `*Hilt_*`, `*_HiltModules*` | Class name globs to skip | — |
| `excludeResXmlEntryPatterns` | `List<String>` | built-in ad SDK layout rules | Layout path globs to skip | — |

## `resourceObfuscate { }`

Compile-time resource overlay (image rewrite, XML injection, etc.).

| Option | Type | Default | Description | Variant override |
|--------|------|---------|-------------|------------------|
| `enabled` | `Boolean` | `true` | Resource overlay switch | ✓ |
| `renameXmlFiles` | `Boolean` | `false` | **Deprecated no-op.** Kept for source compatibility; setting it logs a warning and does not rename resources at compile time. Resource-name obfuscation happens in the artifact stage (APK `resources.arsc`, library `aarPackage`) | ✓ |
| `renameResourceNames` | `Boolean` | `false` | **Not provided on library modules.** AAR `res/` stores symbolic names that are only validated by the consumer's `aapt2 link`, so per-module renaming breaks cross-module references. The setting is ignored with a warning; resource-name obfuscation happens only in the app's `resources.arsc` stage | — |
| `injectXmlJunk` | `Boolean` | `false` | Inject comment placeholders at end of layouts | ✓ |
| `imageAntiDetect` | `Boolean` | `true` | Rewrite image metadata at compile time | ✓ |
| `imageMarkerPrefix` | `String` | `shell-obfuscate-` | Prefix used by the image metadata marker; set a neutral string to avoid a fixed transform fingerprint | ✓ |
| `imageMicroCompress` | `Boolean` | `true` | Image micro-compress master switch | — |
| `imagePngMicroCompress` | `Boolean` | `false` | PNG micro-compress | ✓ |
| `imageJpegMicroCompress` | `Boolean` | `true` | JPEG micro-compress | ✓ |
| `imageMicroCompressQuality` | `Float` | `0.97` | Quality (0–1) | — |
| `imageJpegMetadataMode` | `String` | `both` | JPEG metadata mode: `com` / `exif` / `both` | — |
| `imagePngExtraChunks` | `Boolean` | `true` | Append PNG extra chunks | — |
| `imagePerceptualNoise` | `Boolean` | `false` | LSB noise (perceptual-hash resistance) | — |
| `verifyImageAntiDetect` | `Boolean` | `true` | Verify image rewrite during overlay | — |
| `failOnUnchangedImageAntiDetect` | `Boolean` | `true` | Fail when image unchanged | — |
| `imageAntiDetectApkFallback` | `Boolean` | `true` | APK transform-stage image metadata fallback | — |
| `verifyApkImageAntiDetect` | `Boolean` | `false` | Decode-verify all res images after APK build | — |
| `failOnApkImageAntiDetectFailure` | `Boolean` | `true` | Fail on APK image verify failure | — |
| `failOnSkippedUnsupportedImageAntiDetect` | `Boolean` | `false` | Fail when overlay skips PNG/JPEG | — |
| `imageAntiDetectBundleFallback` | `Boolean` | `true` | AAB transform-stage image metadata fallback | — |
| `verifyBundleImageAntiDetect` | `Boolean` | `false` | Decode-verify all res images after AAB build | — |
| `failOnBundleImageAntiDetectFailure` | `Boolean` | `true` | Fail on AAB image verify failure | — |
| `overlayParallelism` | `Int` | `0` | Overlay parallelism; `0` = min(4, CPUs) | — |
| `incrementalOverlay` | `Boolean` | `true` | Incremental skip by res directory fingerprint | ✓ |
| `maxWebpExtendedSkipRatio` | `Double` | `0.05` | Extended WebP skip ratio threshold; `0` = disabled | — |

> **Crash deobfuscation (line numbers).** A release build whose ProGuard config lacks
> `-keepattributes SourceFile,LineNumberTable` produces a `mapping.txt` whose line ranges are
> almost all `0:0` — retrace then recovers class/method names but **not source lines**.
> AGP's default `proguard-android-optimize.txt` does **not** include those attributes, so this is
> the common case. molt detects it from the produced DEX and warns once per build with the fix.
> Add to your `proguard-rules.pro`:
>
> ```
> -keepattributes SourceFile,LineNumberTable
> ```
>
> Cost: roughly +1–2% size. Without it, crash stack traces cannot be mapped back to source.

> **Automatic keep for runtime lookups (APK and AAB channels).** Before renaming, molt scans the
> dex for `Resources.getIdentifier("...")` call sites and keeps the matching resource names
> (resolved against `resources.arsc` for APKs, `base/resources.pb` for AABs, so the type is known).
> Without this, such lookups return 0 after renaming and the caller crashes with
> `Resources$NotFoundException` (see releases/1.6.0.md). The scanner records name, defType,
> defPackage and caller, and resolves the documented `package:type/name` form when the package is
> in the app resource table. Unresolved names are never kept blindly: explicit `android` package
> lookups are logged as platform/framework, ordinary lookups from third-party classes as
> third-party, and unresolved lookups from app classes are warning candidates for `keep.xml`.
> Scope: only **compile-time constant** arguments are detectable, and a scan failure degrades to a
> warning rather than failing the build.
>
> **Note (runtime name lookups):** resource-name obfuscation renames entries in the final `resources.arsc`.
> Libraries that resolve resources **by name at runtime** (`Resources.getIdentifier("...")`) can
> therefore fail unless their resources are kept: list them in a `keep.xml` and pass it via
> `keepXmlFiles`. A real-project validation had such a library fail with
> `Resources$NotFoundException` after its resource names were renamed; keeping the library's
> resource names fixed it.

## `bundleResourceObfuscate { }`

Obfuscates `resources.arsc` and `res` paths inside APK/AAB.

| Option | Type | Default | Description | Variant override |
|--------|------|---------|-------------|------------------|
| `enabled` | `Boolean` | `true` | AAB resource table obfuscation | ✓ |
| `obfuscateApk` | `Boolean` | `true` | APK resource table obfuscation | ✓ |
| `obfuscationMode` | `String` | `default` | Mode: `default` / `dir` / `file` | — |
| `mappingFile` | `File` | auto | Reusable `resources-mapping.txt` | — |
| `reuseIncrementalMapping` | `Boolean` | `true` | Reuse mapping from last transform. **Note**: with reuse enabled, changing `seed` does **not** re-roll resource names (existing entries keep their old names; only junk / component / view names follow the new seed). Delete `build/molt/<variant>/{apk,bundle}-resource/resources-mapping.txt` to force a full re-roll | — |

## `assetsProtect { }`

Lightweight `assets/` perturbation at transform time (APK `assets/`, AAB `base/assets/`): injects a junk field into JSON objects, appends a comment to XML-like text files, and adds seed-derived junk files (`assets/molt_junk_<seed>/`). No runtime changes, no encryption — breaks content / structure fingerprints while keeping every reader working. Binary files and non-text files are never touched; JSON injection only fires on structurally valid objects (no parsing, substring-level).

| Option | Type | Default | Description | Variant override |
|--------|------|---------|-------------|------------------|
| `enabled` | `Boolean` | `false` | Assets perturbation switch | ✓ |
| `filePatterns` | `List<String>` | `*.json`, `*.txt`, `*.properties`, `*.html`, `*.js`, `*.xml` | File-name globs to perturb; patterns containing `/` match full entry paths | — |
| `junkFileCount` | `Int` | `3` | Number of injected junk files | — |
| `excludePatterns` | `List<String>` | empty | File-name / path globs to skip | — |

## `assetsEncrypt { }`

Encrypts `assets/` entries matched by the declared manifest at transform time: matched non-media entries are encrypted, and all constant `AssetManager.open` call sites in bytecode are rewritten to `FogAssets.open()` decrypt calls (ContentProvider auto-init, no manual registration). **Runtime path decision**: FogAssets embeds the compiled `filePatterns` glob plus the AAPT no-compress media extension list (jpg/mp4/mp3/ttf etc., 35 entries) and decides at runtime — path matches glob && non-media → decrypt, otherwise transparent passthrough — so dynamic-parameter reads (e.g. a `loadJSONFromAsset(fileName)` wrapper) also decrypt.

**Built-in safety filters:** openFd constant calls are auto-excluded (fd has no decrypt layer); media extensions are excluded at intent level (openFd-direct reads bypass the Java decrypt layer); encrypted entries are forced DEFLATED (openFd always throws IOException on compressed entries — no ciphertext fd). Dynamically concatenated paths / reflection reads stay unencrypted (build-time warning); for WebView `file:///android_asset/`, migrate to `WebViewAssetLoader` (its `open()` calls are auto-rewritten).

| Option | Type | Default | Description | Variant override |
|--------|------|---------|-------------|------------------|
| `enabled` | `Boolean` | `false` | Assets encryption switch | ✓ |
| `filePatterns` | `List<String>` | empty | Declared manifest (file-name globs, e.g. `*.json`); matched assets entries are encrypted and decrypted via FogAssets | — |
| `includeRawResources` | `Boolean` | `false` | Also encrypt `res/raw/` entries matched by `filePatterns` (APK and AAB); decrypted at runtime by the generated `RawAssets.open(res,id)` via a file-header probe. Both `openRawResource(int)` and `openRawResource(int, TypedValue)` are rewritten to `RawAssets` overloads; the TypedValue overload lets the framework fill the value, then returns the decrypted stream. `openRawResourceFd(int)` is not rewritten; the build scans fd call sites targeting encrypted entries and warns | — |

## `stringEncrypt { }`

Class-file-stage string encryption (pre-R8, ASM): an `LDC` string is replaced with `LDC`(ciphertext) + `INVOKESTATIC Fog.d`. Only strings in **project packages** (`projectPackagePrefixes`) are encrypted by default; the auto-generated `{applicationId}.shell.fog.Fog` decryption class is kept via generated ProGuard rules. Because this runs **before R8**, the added decrypt calls are included in dex-splitting, so the 65535 method-index limit cannot be hit; the AGP `Scope.ALL` class artifact is used, so dependency classes can be covered as well.

**Ciphertext format: `[4-char nonce][cipher chars]`.** The 4-char prefix is a **nonce** (derived from the class key, the plaintext hash and the channel domain), not a key. UTF-16 code units are split into 2 bytes, XORed with a **ChaCha20** stream and chained forward (`c[i] = p[i] ^ ks[i] ^ c[i-1]`, so one flipped byte breaks everything after it), then packed back into chars — total length is unchanged. The generated decryptor entry has the signature `dN(String cipher, String classKeyHex)`.

**Per-site keys.** Strings matching `perSitePatterns` use an independent key per **site**
(`KDF(class key, site index)`): every site's ciphertext differs, and cross-site/cross-class dedup
is lost; use only for a few high-value strings. Non-matching strings still use the class key.

**Gate and evidence.** `leakGate` controls the string self-check: `fail` (source-residual and
channel-level findings fail the build), `warn` (default, log only), `off` (skip). The report goes to
`string-gate-report.txt` next to the manifest (AAB: `string-gate-report-aab.txt`), with
`status=PASS|PASS_WITH_WARNINGS|FAIL`, counts, and `evidence=<sha256>`; when the manifest and final
`classes*.dex` hashes are unchanged the evidence is reused (scan skipped). For APK/AAB the report
also splits `inScopeLeaked` (source residuals; gates `fail`), `projectPackageLeaked` (R8-inlined
dependency or excluded-class copies; diagnostic) and `externalLeaked` (copies only outside project
packages; diagnostic). AAR/JAR class-file gates use class-entry digests as evidence (the AAR report
is preserved across outputDir cleanup) and retain their existing channel-level failure semantics.
`molt.failOnConstantValueLeak=true` means `fail`.

**Key model (since 12-15).**
- `stringEncrypt.key` is a 128-bit master key (32 hex chars). **When unset, a random key is generated per build** (with a warning; artifacts are not reproducible). Previously the key was derived from `seed`, whose default is `applicationId.hashCode()` (public), and `deriveKey` only had 4×16-bit entropy — the key was computable from the package name.
- One key per class: `classKey = SHA-256(masterKey ‖ className)` first 16 bytes, then SHA-256-expanded to the 32-byte ChaCha20 key. Call sites pass the expanded key (a 64-hex-char constant); **the master key never enters the dex**. One class's key does not reveal another's or the master key.
- `seed` still drives Fog class names and other randomization, but no longer determines the encryption key.
- Cost: the same plaintext now yields different ciphertexts in different classes, so **cross-class string-pool dedup is lost** (in-class dedup remains). Measurement tool: `scripts/dedup-cost.py`.

**`static final String` (second channel).** Its `ConstantValue` is encrypted as well: the field
initial value becomes a ciphertext and is restored at the top of `<clinit>` (`field = Fog.dK("<cipher>")`,
with `<clinit>` created when the class has none). Constant-value ciphertexts use a separate nonce
domain, so a ciphertext found *outside* `<clinit>` means R8 propagated the constant into a read site.
A probe field with no call sites was verified to have 0 plaintext occurrences in the sample release
and to decrypt correctly on a real device.

**`invokedynamic` concatenation (P0-1).** Java 17 / Kotlin compile `"..." + x` into
`StringConcatFactory.makeConcatWithConstants`; the literal fragments live in the bootstrap recipe,
not in an LDC. At each such site the plugin emits a private static StringBuilder helper in the same
class and routes every selected fragment through the normal LDC encryption path. The original
recipe is removed and the fragments are added to the manifest, so the leak gate covers this channel
too.

> > The JVM (jar) channel also uses per-class keys and `(String, String)` decryptors; `decryptVariants` applies to both channels.

**Self-check (P0-1).** The encryption task scans its selected classes after rewriting and records
the remaining string constants in the manifest as `resv:1` / `res:` entries. `inScopeLeaked` counts
those **source residuals**: selected plaintexts still present in a selected class before R8.
`projectPackageLeaked` counts same-value copies in project-package classes after R8 that have no
source residual (typically R8 inlining of dependency code, or classes excluded by
`excludePatterns`); `externalLeaked` counts copies that appear only outside project packages. Only
source residuals and the existing channel-level findings (empty manifest, ConstantValue plaintext
still in in-scope `static_values`, ConstantValue ciphertext outside `<clinit>`) fail `fail`; the
other two categories are audit diagnostics. The report also separates the ConstantValue channel: a
marked digest still in `static_values` means that channel did not run, and marked ciphertext outside
`<clinit>` means R8 propagated the constant. Older manifests without `resv:1` fall back to
project-package attribution.
Runtime annotation values and Kotlin metadata are string constants but cannot be encrypted; if such
a value is also an encrypted literal, add it to `keepStrings` or the gate reports a source residual.

**What this buys and what it does not.** It defeats `strings` / grep / bulk offline decryption without a targeted search. It is **not** cryptography-grade: the master key is absent from the dex, but every class's key constant and the decryptor are in the dex — a targeted analyst who extracts them can still decrypt. Treat it as anti-grep plus per-class isolation, not as encryption against a determined analyst. White-box and native approaches are explicitly out of scope (see `releases/1.6.0.md`).

**Safety filters (built-in):** class-name FQCNs, dex descriptors (`L...;`), identifiers, and strings containing `/` (paths / URLs) are never encrypted, so reflection / Intent component names keep working. Iterate with `keepStrings` on real apps and verify at runtime.

| Option | Type | Default | Description | Variant override |
|--------|------|---------|-------------|------------------|
| `enabled` | `Boolean` | `true` | String encryption switch | ✓ |
| `excludePatterns` | `List<String>` | `*.debug.*` | Class FQCN globs to skip (matched against original names) | — |
| `keepStrings` | `List<String>` | empty | String-content regex whitelist; matched strings stay plaintext | — |
| `decryptVariants` | `Int` | `4` | Number of decrypt entry points (`d0..dN-1`), call sites assigned by ciphertext hash. Hooking one entry yields at most the largest bucket (sample: 40% of 27 distinct plaintexts) | — |
| `key` | `String` | unset → random per build | 128-bit master key (32 hex chars). Explicitly set it to reproduce artifacts in CI; unset prints a warning | — |
| `perSitePatterns` | `List<String>` | empty | Matching strings use an independent key per **site** (`KDF(class key, site index)`); dedup is lost for those strings | — |
| `leakGate` | `String` | `warn` | Self-check gate: `fail` / `warn` / `off`. For APK/AAB `fail` only fails on source residuals and ConstantValue channel findings; project-package/R8-inlined and external same-value copies are diagnostics. Reports include status, evidence, and the split counts; rescan is skipped when evidence is unchanged. Legacy `molt.failOnConstantValueLeak=true` means `fail`; AAR/JAR class-file gates retain their evidence reuse and channel-level failure semantics | — |

The key is `stringEncrypt.key` (one per class). Within a class identical plaintexts yield identical ciphertexts; across classes they differ. **Set `stringEncrypt.key` explicitly for reproducible artifacts**; `seed` only affects class names and other randomization. Note: with Crashlytics enabled, per-build mapping file ids make builds non-byte-reproducible (see README note 8).

## `cff { }` (opt-in, off by default)

Class-file-stage (before R8/D8) basic-block control-flow flattening. try/catch and switch
are supported (handler entries are gated separately on stack depth and frame computability,
with a per-method fallback); constructors, monitors, JSR/RET and oversized methods are
skipped. Locals are initialized at entry using
types from the ASM Analyzer (int/float/long/double/null) so dispatcher targets have valid stack maps.
Off by default.

> **Line numbers are preserved** — each original instruction's source line follows it into the
> rewritten method, and `LineNumberNode` is re-emitted at line boundaries, so flattened frames stay
> retraceable (earlier versions stripped debug info entirely).

**Which classes get flattened**: if `includeClasses` is set, only those internal names (exact match).
If it is **empty**, the plugin falls back to `projectPackagePrefixes` as package prefixes
(`com/example/app/`), so a real project does not have to enumerate every business class.
Prefix matching respects `/` boundaries, and the plugin's own generated packages
(`{applicationId}.shell.junk/`, `.shell.fog/`, `.shell.fogassets/`) are excluded — flattening generated
junk or crypto helpers buys nothing and costs build time.

**Method budget and selection order**: `maxFlattenedMethods` caps flattened **methods**, not classes.
When the cap is reached, later candidates are counted as `因上限未尝试` (`skippedBudget`) and the
`候选` count includes them. Class processing order is deterministic: `priorityClasses` (list order),
`priorityPackages` (list order), loop-bearing non-generated classes, top-level non-generated classes,
nested/synthetic classes, then generated-like classes (`R`, `BuildConfig`, `ComposableSingletons`,
Hilt/Databinding/synthetic patterns), with class name as the final tie-breaker. Loop presence is
detected by a cheap pre-scan, so control-flow-heavy business classes are covered before simple
accessors/DTOs. Generated classes are only deprioritized, never excluded. This replaces the old
input-jar order and makes the cutoff predictable and configurable; use `priorityPackages` to name the
business packages that must be flattened first. The build logs both the class-order tier counts
(`CFF 类选择顺序 ... loop-bearing=...`) and the method-level candidate/skip reasons.
A method whose local slot carries different primitive/reference kinds at different frames is skipped
before flattening as `局部类型冲突`: the dispatcher makes blocks that originally had separate type
flows reachable from each other. Each method that does get flattened is additionally verified with
ASM `BasicVerifier`; invalid type/stack data restores the original method and counts it as
`帧校验失败` instead of emitting broken frames. Both safeguards were added after the 1.7.0 real-project
build exposed R8 stack-map rejections; no new keep rules were added.

**Note on keep rules**: in explicit mode the plugin emits `-keep,allowobfuscation` for each listed
class. In auto mode the set is only known at task execution time, so no precise keep is emitted and
R8 may inline part of the state machine (known limitation; see releases/1.6.0.md).

| Option | Type | Default | Description |
|--------|------|---------|-------------|
| `enabled` | `Boolean` | `false` | Switch |
| `includeClasses` | `List<String>` | empty | Internal names (`com/example/Foo`). **Empty = cover `projectPackagePrefixes` by package prefix** |
| `excludeMethods` | `List<String>` | empty | Regexes matched against `com/example/Foo#method`; use for hot or verification methods |
| `maxInstructions` | `Int` | `1000` | Skip methods above this instruction count (was 120 before 1.6.0 — that skipped nearly every real business method) |
| `maxBlocks` | `Int` | `100` | Skip methods above this basic-block count (was 12 before 1.6.0) |
| `skipLoops` | `Boolean` | `false` | **1.6.0: default changed from `true` to `false`.** Business methods almost always contain loops; skipping them made CFF nearly a no-op on real projects. Costs: loop bodies cross the dispatcher every iteration. Set back to `true` (or use `excludeMethods`) if that overhead is unacceptable |
| `maxFlattenedMethods` | `Int` | `500` | Maximum flattened methods per build; reaching it logs the number of untried candidates and truncates by the class selection order |
| `priorityClasses` | `List<String>` | empty | Classes to process first (internal names, dotted forms accepted); affects only the method-cap order |
| `priorityPackages` | `List<String>` | empty | Packages to process first (internal `com/example/home/` or dotted `com.example.home`); affects only the method-cap order |

> Requires AGP 8.0+ `ScopedArtifacts`/`CLASSES`; CFF smoke passes on the matrix
> **AGP 8.0.2 / 8.5.1 / 8.13.2 / 9.3.1**, while the G32 sample build runs on AGP 8.0.2 / Gradle 8.0.
> The plugin generates `-keep,allowobfuscation` rules for `includeClasses` (class may be renamed,
> members are not inlined/removed); still avoid constant arguments.
> Loop-bearing CFF methods trigger a warning listing `owner#method`; exclude them via
> `excludeMethods` (each loop iteration crosses the dispatcher; measured ~4.7×).
> Locals get type initialization only; runtime values are not reset. Methods whose local types
> cannot be inferred by the Analyzer are skipped.

## `dexControlFlow { }`

Post-R8 control-flow obfuscation (the `dexPerturb` implementation was removed in 1.7.0; this actually changes the instruction stream):

- **L2 instruction substitution**: `add-int` / `sub-int` (23x) become the equivalent `not-int` + `sub/add-int` + `add-int/lit8` triple; when the destination is also the first source, a liveness-selected dead register is used as scratch, and the instruction is left unchanged when none is dead. Every `/2addr` arithmetic form with a 23x equivalent is converted; other 23x arithmetic opcodes have no three-instruction identity with one scratch register and stay unchanged.
- **L1 opaque predicates**: before constants that only write a register, insert an always-true predicate. The default `flt` is the Fermat-test expansion; `xorShare` is the cheaper legacy form (two shares with an equivalent alias path).
- `<init>` / `<clinit>`, `move-result` adjacency, and labelled merge points are skipped by default (avoids ART register-type merge conflicts).

| Option | Type | Default | Description |
|--------|------|---------|-------------|
| `enabled` | `Boolean` | `false` | Control-flow obfuscation switch |
| `intensity` | `String` | `light` | `light`: one predicate site per method + roughly half of eligible instructions; `full`: up to three sites + all eligible instructions |
| `predicateTier` | `String` | `flt` | L1 predicate form: `flt` (default; Fermat test, device-verified) or `xorShare` (cheaper legacy predicate) |
| `excludeMethods` | `List<String>` | empty | Regex list matched against full signatures (e.g. `Lcom/x/Hot;->run()V`) |
| `flatten` | `Boolean` | `false` | Opt-in post-R8 DEX basic-block flattening. Requires `enabled`; candidates pass the ART type verifier and fall back per method on failure. |

> Post-R8 only; of limited value when `minifyEnabled=false`. Sample with everything on: 896 L1 sites / 298 L2 sites, `classes.dex` +16%.

> **DEX-level basic-block flattening (`flatten`)** is opt-in, controlled by
> `dexControlFlow { enabled.set(true); flatten.set(true) }`. The internal Gradle property
> `-Pmolt.dexControlFlow.flatten=true` remains as an explicit CI override. Candidates use the ART
> verifier type check, keep the supported shapes (throw, try/catch, monitor, packed/sparse switch
> with direct case edges and switch-only lowering, fill-array-data, Android framework/basic-class
> headers, predecessor-preserving partitioned dispatch), and fall back per method. Current
> full-feature rerun in 1.8.0: 282,678 attempted / 92,343 flattened (25,857 partitioned); Pixel 4
> all-class ART verification and cold start pass. Remaining failures are dominated by
> too-many-blocks 5,736, no-free-register 2,928 and about 830 invalid-register; type conflicts
> still limit coverage. See
> [design/DEX-FLATTEN.md](design/DEX-FLATTEN.md) §4.

## `dexPerturb { }` (removed in 1.7.0)

> **The nop-injection implementation was removed in 1.7.0.** The deprecated `dexPerturb`
> switches remain for source compatibility: setting `enabled` logs a warning and leaves the
> artifact unchanged; `intensity` is accepted but ignored (v1.6 used `light`/`medium`/`heavy`).
> Use `dexControlFlow` when decompilation resistance is wanted.

| Option | Type | Default | Description | Variant override |
|--------|------|---------|-------------|------------------|
| `enabled` | `Boolean` | `false` | Deprecated no-op; logs a warning when enabled | ✓ |
| `intensity` | `String` | `light` | Deprecated no-op; accepted for compatibility | — |

## `aarPackage { }`

Whole-package (fat AAR) mode for library modules: merge the module and every project module in its runtime closure into one protected AAR and publish it.
**This is the only artefact-protection channel for libraries** — with it off, a library only gets the compile-time features (junk code, resource overlay, keep.xml discovery, Fog sources).

The full guide is [Library / SDK delivery](LIBRARY.md).

| Option | Type | Default | Description |
|--------|------|---------|-------------|
| `mode` | `String` | `off` | `off` disables; `merge` = merge project modules from the runtime closure (transitive included); `single` = single-module mode. An unknown value fails the build |
| `excludeDeps` | `List<String>` | `[]` | Project modules to skip, e.g. `[":shared"]` |
| `artifactId` | `String` | `project.name` | Artifact id; groupId / version come from Gradle's `group` / `version` |
| `proguardFiles` | `List<String>` | `[]` | Rule files for the whole-package R8; when empty, read via reflection from `buildTypes.<variant>.proguardFiles` |
| `mappingFile` | `File` | unset | Previous `r8-mapping.txt`, fed through `-applymapping` to pin assigned names |
| `conflictPolicy` | `String` | `fail` | Merge conflict policy: `fail` / `firstWins` (legacy `hostWins` still accepted) |
| `minifyEnabled` | `Boolean` | `false` | Run AGP's embedded R8 over the merged graph (shrink + class renaming). **Cannot be enabled together with AGP's `minifyEnabled`** |
| `verifyResources` | `Boolean` | `true` | Validate the resource reference closure with aapt2 link and reuse its `--proguard` rules |

Related tasks:

```bash
./gradlew :library:moltAarPackageRelease                      # emits build/molt-aar/<variant>/
./gradlew :library:moltPublishAarPackageReleaseToMavenLocal   # publishes AAR + POM + two mappings
```

## Build-time scans

At the end of APK/AAB transforms, reports only (no artifact changes):

- `native-scan.txt`: scans printable strings in `lib/**/*.so` / `base/lib/**/*.so`; warns on URLs, `api_key`, `secret`, Bearer tokens.
- `integrity-report.txt`: runs SDK `apksigner verify --print-certs`, records the certificate SHA-256; pair with `expectedCertificateSha256` to pin the signer.

## Retrace tasks

Every app variant registers `retrace<Variant>DexStackTrace` (e.g. `retraceGoogleReleaseDexStackTrace`):
it reads the variant's R8 mapping and retraces a crash stack (including inlined frames). It reuses the
R8 Retrace shipped with AGP at runtime; no extra r8 dependency is added.

Usage: put the stack trace in `build/molt/retrace/<variant>/stacktrace.txt` (or pass
`-Pmolt.stacktrace=<file>`), then run `./gradlew :app:retrace<Variant>DexStackTrace`; the output is
`build/molt/retrace/<variant>/retraced.txt`.

AAR package variants also register `retrace<Variant>AarStackTrace` (e.g. `retraceReleaseAarStackTrace`).
Input: `build/molt/retrace-aar/<variant>/stacktrace.txt` (or `-Pmolt.aarStacktrace=<file>`); output:
`build/molt/retrace-aar/<variant>/retraced.txt`; it reads `build/molt-aar/<variant>/r8-mapping.txt`.
Missing mapping (no minify) or missing input produces a clear error.

## `variantConfig { create("<variant>") { } }`

Override global config per variant name (e.g. `googleRelease`). Variant name = flavor + buildType, lowercase. Inside a variant override, the two keep-verification top-level flags are grouped under `verify { }`.

```kotlin
variantConfig {
    create("googleRelease") {
        seed.set(42)
        junkCode { profile.set("heavy") }
        resourceObfuscate { imageAntiDetect.set(false) }
        bundleResourceObfuscate { obfuscateApk.set(false) }
        componentRename { enabled.set(false) }
        viewRename { enabled.set(false) }
        verify {
            verifyApkKeep.set(true)
            verifyBundleKeep.set(true)
        }
    }
}
```

| Block | Overridable options |
|-------|---------------------|
| (top-level) | `seed` |
| `junkCode` | `enabled`, `profile`, `packageCount`, `classCount`, `methodsPerClass`, `activityCountPerPackage`, `excludeActivityJavaFile`, `mergeJunkManifest`, `resPrefix` |
| `componentRename` | `enabled` |
| `viewRename` | `enabled` |
| `resourceObfuscate` | `enabled`, `renameXmlFiles` (deprecated no-op), `injectXmlJunk`, `imageAntiDetect`, `imageMarkerPrefix`, `imagePngMicroCompress`, `imageJpegMicroCompress`, `incrementalOverlay` |
| `bundleResourceObfuscate` | `enabled`, `obfuscateApk` |
| `assetsProtect` | `enabled` |
| `assetsEncrypt` | `enabled` |
| `stringEncrypt` | `enabled` |
| `dexPerturb` | `enabled` (deprecated no-op) |
| `verify` | `verifyApkKeep`, `verifyBundleKeep` |
