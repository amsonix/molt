# JAR channel · Design notes

> Answers "**why is it designed this way**". Usage: [../../README.md](../../README.md) → "Pure JVM projects". Capability matrix: [../CHANNEL-MATRIX.md](../CHANNEL-MATRIX.md). Acceptance: [../ACCEPTANCE.md](../ACCEPTANCE.md) G33. Chinese version: [JAR-DESIGN.zh-CN.md](JAR-DESIGN.zh-CN.md).

---

## 1. The problem

### 1.1 Pure JVM projects ship bytecode too, but get no build-time obfuscation

Every molt channel for APK / AAB / AAR is built on AGP: wiring goes through `androidComponents.onVariants`, and the obfuscation targets depend on DEX and Android resources. A plain `java-library` / `java` project has neither an AGP variant nor DEX / `resources.arsc` / assets, so none of the existing channels applies.

But these projects also distribute executable bytecode and also need a higher reverse-engineering cost. The reusable part is the **class layer** — molt's string encryption, control-flow flattening and class renaming are all implemented with ASM, independent of Android.

**So the question is not "should we support JAR", but "how do we expose the class-layer capabilities without dragging in Android dependencies".**

### 1.2 The class engine already exists; what is missing is an entry path

- `CffClassTransformer.transform()` — pure ASM, class bytes in / class bytes out, with a conservative skip strategy.
- `StringEncryptVisitor` / `StringEncryptor` — class-level LDC encryption; derivation and filter rules are static methods.
- `ClassRemapper` — ASM's built-in class renaming engine.

All three live in the `internal/transform` package and do not depend on AGP. The JAR channel is therefore not "a class obfuscator from scratch" — it is those engines plus a new Gradle entry path.

## 2. Decisions at a glance

| Decision | Choice | Reason |
|---|---|---|
| Entry | one plugin id + neutral dispatcher | the main plugin's constant pool carries AGP types; a pure java project cannot load it |
| Scope | CFF + string encryption + class rename | all three are pure class-layer; DEX / resource capabilities are structurally unavailable |
| Class rename | explicit `classMapping`, opt-in | JVM reflection / ServiceLoader / serialization risk is the user's call |
| String helper | compile a pure Java `StringFog` with JDK `JavaCompiler` into the jar | JAR has no Android `FogAssets` |
| Android deps | `bundletool` → `compileOnly` | a pure JVM project should not need `google()` |
| Master switch | `onlyIf` at execution time | the `withId` callback runs before the user DSL, so reading config at registration always sees defaults |

## 3. Decision 1: one id, neutral dispatcher

`io.github.amsonix.molt` is implemented by `MoltPlugin` — a neutral entry with zero AGP references. It delegates by the plugins actually applied to the project, using **string ids**:

| Project type | Delegates to (internal id) | Implementation |
|---|---|---|
| `com.android.application` / `com.android.library` | `io.github.amsonix.molt-android` | `MoltObfuscatePlugin` |
| `java-library` / `java` | `io.github.amsonix.molt-jar` | `MoltJarPlugin` |

The early approach was "a third `withId` branch in the main plugin", but Gradle resolves AGP types (`ApplicationExtension`, etc.) from the class constant pool when generating the decorated `Plugin` class, so a pure java project cannot even load the plugin class. Changing method signatures did not help — Kotlin lambdas still carry AGP types in their compiled signatures.

**String-id delegation is the key**: resolved through `PluginManager`, the entry class's constant pool statically references no implementation plugin class. Users remember one id; `molt-jar` / `molt-android` are internal ids (still registered, for downward compatibility). The two plugins are never applied together; `MoltJarPlugin` guards against an extension-name clash with `check`.

## 4. Decision 2: a class-layer subset only

| Capability | JAR | Basis |
|---|:---:|---|
| CFF control-flow flattening | ✅ | reuses `CffClassTransformer` |
| String encryption | ✅ | reuses `StringEncryptVisitor` + `StringEncryptor` |
| Class rename | ✅ opt-in | ASM `ClassRemapper` + explicit mapping |
| Component / View rename | ❌ | needs Manifest + R class + post-R8 DEX |
| DEX perturb / L1 / L2 | ❌ | dexlib2-based; no DEX stage in a jar |
| Resource / arsc / styleable renaming | ❌ | no Android resources |
| assets / res/raw encryption | ❌ | no `AssetManager` runtime decrypt entry point |
| Baseline Profile / integrity / so scan | ❌ | Android artifact concepts |

Positioning: **the class-layer subset of molt**, not the whole thing.

## 5. Decision 3: the string helper and the single source of truth

A JAR has no Android `FogAssets`. `JarStringFog` uses the JDK `JavaCompiler` to compile a pure Java `molt.jvm.StringFog` (providing `d(String):String`) into the jar.

The key point: the body of `d()` is **not a second hand-written copy** — it is interpolated from `StringEncryption.fogDecryptMethodSource()`, which Android's `buildFogSource` also uses. Otherwise any change to `encrypt()`'s ciphertext format would drift the two decrypt paths and produce garbage at runtime (the early hand-written version was removed).

Cost: the helper needs a host JDK; on a bare JRE, string encryption is skipped.

## 6. Decision 4: class rename is opt-in and every class goes through the remapper

On the JVM, class names are routinely used by reflection, `ServiceLoader`, serialization and configuration (Spring / Jackson, etc.). Automatic renaming would silently break those entry points, therefore:

- `renameClasses` is off by default and must be enabled explicitly;
- the mapping is user-supplied (`classMapping`, internal name → internal name), never auto-generated short names;
- when renaming, **every class goes through `ClassRemapper`** (unmapped names stay unchanged) — otherwise references from other classes are not rewritten and the runtime throws `NoClassDefFoundError`.

## 7. Decision 5: zero Android dependencies

`bundletool` used to be an `implementation` dependency of the plugin POM, which forced pure java projects to configure `google()` to resolve the plugin classpath. It is now `compileOnly` + `testImplementation`; the Android channel gets it transitively from the host AGP.

Verified both ways: the implementation version without `google()` fails with `Could not find bundletool`; the compileOnly version passes.

## 8. Implementation notes

- **Wiring timing**: the `plugins.withId` callback runs before the user's `molt { }` DSL, so wiring is deferred with `afterEvaluate` (`named().configure` / `withType().configureEach` are illegal in that callback).
- **Master switch**: `enabled` is checked at execution time via `onlyIf { ext.enabled.get() }`; reading it at registration made `enabled=false` ineffective.
- **In-place replacement**: `moltObfuscateJar` reads and writes the same `jar` archive; `JarClassObfuscator` reads all entries into memory before writing, avoiding stream conflicts, and disables up-to-date checks.
- **Reuse boundary**: jar traversal / CRC writing differs from the AAR channel's two-file streaming mode, so it is implemented independently; the remapper does not reuse `AarClassRenamer`'s Android `RenameMapping`-bound logic.

## 9. Verification

`scripts/regression.sh` section 3c has 17 assertions, entry module `sample/jvm`:

- Core: build succeeds, `moltObfuscateJar` runs, CFF flattens methods, strings encrypted, `StringFog` packed, class renamed with the old name gone, no plaintext in the jar, the real JVM prints the original plaintext, POM free of Android deps.
- Advanced: `skipLoops` / `maxInstructions` / `maxBlocks` / `excludeMethods` / `enabled=false` / restore-to-default; `projectPackagePrefixes` scope (out-of-package class stays plaintext), key determinism (same key identical, seed no longer changes ciphertext, different key differs).

Real-JVM check: `java -cp <jar> com.example.molt.jvm.Main` prints the original plaintext; two unit tests load the encrypted / renamed jar with `URLClassLoader` and call into it reflectively.

Because Android can consume a plain jar, `sample/jvm-consumer` is an Android host (no molt applied) that depends on the obfuscated jar via `files(...)`. `scripts/jar-device-acceptance.sh` installs it on a connected device and asserts the decrypted plaintext (`greeting=hello-molt-jar-channel-secret:positive`) — proving that class-rename references and the `StringFog` helper still work after javac / D8 / ART. Without a device this check is skipped, not failed.
