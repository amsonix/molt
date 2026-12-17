package io.github.amsonix.molt

import java.io.File

/** preset → TestKit fixture 补丁（在 [AgpTestFixture.writeFixture] 之后调用）。 */
object FeatureProbeProfiles {

    private const val KEEP_XML = """
        <?xml version="1.0" encoding="utf-8"?>
        <resources xmlns:tools="http://schemas.android.com/tools"
            tools:keep="@layout/base" />
    """

    fun apply(root: File, preset: String) {
        when (preset) {
            "default" -> Unit
            "overlay-rename" -> applyOverlayRename(root)
            "overlay-images" -> applyOverlayImages(root)
            "overlay-noise" -> applyOverlayNoise(root)
            "junk-activity" -> applyJunkActivity(root)
            "arsc-dir" -> applyArscMode(root, "dir")
            "arsc-file" -> applyArscMode(root, "file")
            "keep-verify" -> applyKeepVerify(root)
            "baseline-sync" -> applyBaselineSync(root)
            "variant-config" -> applyVariantConfig(root)
            "shrink-keep" -> applyShrinkKeep(root)
            "rename-full" -> applyRenameFull(root)
            "string-fog-assets" -> applyStringFogAssets(root)
            "assets-encrypt" -> applyAssetsEncrypt(root)
            "dex-perturb" -> applyDexPerturb(root)
            "full-feature" -> applyFullFeature(root)
            else -> error("Unknown feature probe preset: $preset")
        }
    }

    private fun appendMoltBlock(root: File, body: String) {
        val appGradle = File(root, "app/build.gradle")
        appGradle.writeText("${appGradle.readText()}\n\nmolt {\n$body\n}\n")
    }

    private fun replaceInAppGradle(root: File, oldValue: String, newValue: String) {
        val appGradle = File(root, "app/build.gradle")
        appGradle.writeText(appGradle.readText().replace(oldValue, newValue))
    }

    private fun applyOverlayRename(root: File) {
        AgpTestFixture.write(root, "library/src/main/res/raw/keep.xml", KEEP_XML.trimIndent())
        replaceInAppGradle(
            root,
            "resourceObfuscate.injectXmlJunk.set(false)",
            "resourceObfuscate.injectXmlJunk.set(true)",
        )
    }

    private fun applyOverlayImages(root: File) {
        writeMinimalPng(root, "app/src/google/res/drawable/probe.png")
        writeMinimalJpeg(root, "app/src/google/res/drawable/probe.jpg")
        appendMoltBlock(
            root,
            """
            resourceObfuscate.imageAntiDetect.set(true)
            resourceObfuscate.imageJpegMicroCompress.set(true)
            resourceObfuscate.imagePngMicroCompress.set(true)
            """.trimIndent(),
        )
    }

    private fun applyOverlayNoise(root: File) {
        writeMinimalPng(root, "app/src/google/res/drawable/probe_noise.png")
        appendMoltBlock(root, "resourceObfuscate.imagePerceptualNoise.set(true)")
    }

    private fun applyJunkActivity(root: File) {
        appendMoltBlock(
            root,
            """
            junkCode.profile.set('heavy')
            junkCode.activityCountPerPackage.set(1)
            junkCode.mergeJunkManifest.set(true)
            """.trimIndent(),
        )
    }

    private fun applyArscMode(root: File, mode: String) {
        appendMoltBlock(root, "bundleResourceObfuscate.obfuscationMode.set('$mode')")
    }

    private fun applyKeepVerify(root: File) {
        AgpTestFixture.write(root, "app/src/main/res/raw/keep.xml", KEEP_XML.trimIndent())
        AgpTestFixture.write(root, "library/src/main/res/raw/keep.xml", KEEP_XML.trimIndent())
        appendMoltBlock(
            root,
            """
            verifyApkKeep.set(true)
            verifyBundleKeep.set(true)
            failOnEmptyArtifactVerifyBaseline.set(false)
            """.trimIndent(),
        )
    }

    private fun applyBaselineSync(root: File) {
        AgpTestFixture.write(
            root,
            "app/src/main/baseline-prof.txt",
            """
            Lfixture/app/MainActivity;
            """.trimIndent(),
        )
        appendMoltBlock(
            root,
            """
            syncBaselineProfile.set(true)
            failOnBaselineProfileSyncFailure.set(true)
            baselineProfileHumanReadable.set(file('src/main/baseline-prof.txt'))
            """.trimIndent(),
        )
    }

    private fun applyVariantConfig(root: File) {
        appendMoltBlock(
            root,
            """
            variantConfig {
                googleRelease {
                    junkCode.profile.set('heavy')
                    verify.verifyApkKeep.set(true)
                }
            }
            failOnEmptyArtifactVerifyBaseline.set(false)
            """.trimIndent(),
        )
        AgpTestFixture.write(root, "app/src/main/res/raw/keep.xml", KEEP_XML.trimIndent())
    }

    private fun applyShrinkKeep(root: File) {
        appendMoltBlock(root, "mergeShrinkKeepXml.set(true)")
        val appGradle = File(root, "app/build.gradle")
        appGradle.writeText(
            appGradle.readText() +
                """

            tasks.register('generateShrinkKeepXmlGoogleRelease') {
                doLast {
                    def keep = file('build/generated/shrink-resources/googleRelease/res/raw/keep.xml')
                    keep.parentFile.mkdirs()
                    keep.text = '''<?xml version="1.0" encoding="utf-8"?>
<resources xmlns:tools="http://schemas.android.com/tools" tools:keep="@layout/base" />'''
                }
            }
            tasks.register('generateShrinkKeepXmlSamsungRelease') {
                doLast {
                    def keep = file('build/generated/shrink-resources/samsungRelease/res/raw/keep.xml')
                    keep.parentFile.mkdirs()
                    keep.text = '''<?xml version="1.0" encoding="utf-8"?>
<resources xmlns:tools="http://schemas.android.com/tools" tools:keep="@layout/base" />'''
                }
            }
                """.trimIndent(),
        )
    }

    private fun applyRenameFull(root: File) {
        appendMoltBlock(
            root,
            """
            syncBaselineProfile.set(false)
            allowUnsignedOutput.set(true)
            """.trimIndent(),
        )
    }

    /**
     * 把 sample 的反射 / SPI 素材复制进夹具工程。
     *
     * 单一来源：`sample/resources/src/main/java/com/example/shell/res/` 与
     * `sample/resources/src/main/resources/META-INF/services/`。
     * 改素材只改 sample 一处；`FeatureProbeProfilesTest` 会断言两边一致。
     */
    fun copySampleProbeMaterial(root: File) {
        val sampleRoot = File(repoRoot(), "sample/resources/src/main")
        check(sampleRoot.isDirectory) { "sample 素材目录不存在：$sampleRoot" }
        val files = listOf(
            "java/com/example/shell/res/ReflectiveEntry.java",
            "java/com/example/shell/res/ProbeRuntime.java",
            "java/com/example/shell/res/spi/Plugin.java",
            "java/com/example/shell/res/spi/PluginImpl.java",
            "resources/META-INF/services/com.example.shell.res.spi.Plugin",
        )
        files.forEach { relative ->
            val source = File(sampleRoot, relative)
            check(source.isFile) { "sample 素材缺失：$source" }
            val target = File(root, "library/src/main/$relative")
            target.parentFile?.mkdirs()
            target.writeText(source.readText())
        }
    }

    private fun repoRoot(): File =
        sequenceOf(System.getProperty("MOLT_REPO_ROOT"), System.getenv("MOLT_REPO_ROOT"))
            .firstOrNull { !it.isNullOrBlank() }
            ?.let(::File)
            ?: File(".").absoluteFile

    private fun applyStringFogAssets(root: File) {
        // 标记字符串：非标识符形态才会被加密。
        // 同时读一个被加密的 asset，并注册第二个 Activity——
        // 前者验证"加密 asset 在运行时能解密读出"，后者验证"非 launcher 的改名组件能实例化"。
        AgpTestFixture.write(
            root,
            "app/src/main/assets/probe_secret.txt",
            "molt-asset-plain:asset-probe-ok",
        )
        AgpTestFixture.write(
            root,
            "app/src/main/java/fixture/app/SecondActivity.java",
            """
            package fixture.app;
            public class SecondActivity extends android.app.Activity {
                @Override
                protected void onCreate(android.os.Bundle savedInstanceState) {
                    super.onCreate(savedInstanceState);
                    android.util.Log.i("MoltProbe", "molt second activity marker");
                }
            }
            """.trimIndent(),
        )
        val manifest = File(root, "app/src/main/AndroidManifest.xml")
        manifest.writeText(
            manifest.readText().replace(
                "</application>",
                "    <activity android:name=\".SecondActivity\" android:exported=\"true\" />\n    </application>",
            ),
        )
        AgpTestFixture.write(
            root,
            "app/src/main/java/fixture/app/MainActivity.java",
            """
            package fixture.app;
            public class MainActivity extends android.app.Activity {
                public static String marker() {
                    return "molt fog probe marker";
                }
                @Override
                protected void onCreate(android.os.Bundle savedInstanceState) {
                    super.onCreate(savedInstanceState);
                    android.util.Log.i("MoltProbe", marker());
                    try (java.io.InputStream in = getAssets().open("probe_secret.txt")) {
                        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                        byte[] buffer = new byte[512];
                        int read;
                        while ((read = in.read(buffer)) > 0) { out.write(buffer, 0, read); }
                        android.util.Log.i("MoltProbe", "asset=" + out.toString("UTF-8"));
                    } catch (Throwable error) {
                        android.util.Log.e("MoltProbe", "asset-read-failed", error);
                    }
                    // 与 sample 共用同一份实现（反射 + ServiceLoader）
                    com.example.shell.res.ProbeRuntime.run("MoltProbe");
                }
            }
            """.trimIndent(),
        )
        AgpTestFixture.write(
            root,
            "app/src/main/java/fixture/app/ProbeConstant.java",
            """
            package fixture.app;
            public final class ProbeConstant {
                private ProbeConstant() {
                }
                public static final String VALUE = "feature-probe-constant-24680";
                public static String read() {
                    for (java.lang.reflect.Field field : ProbeConstant.class.getDeclaredFields()) {
                        if (field.getType() == String.class
                                && java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                            try {
                                field.setAccessible(true);
                                return (String) field.get(null);
                            } catch (Exception e) {
                                return "ERR:" + e;
                            }
                        }
                    }
                    return null;
                }
            }
            """.trimIndent(),
        )
        AgpTestFixture.write(
            root,
            "app/src/main/java/fixture/app/ProbePerSite.java",
            """
            package fixture.app;
            public final class ProbePerSite {
                private ProbePerSite() {
                }
                public static String first() {
                    return "feature-per-site-probe-value";
                }
                public static String second() {
                    return "feature-per-site-probe-value";
                }
            }
            """.trimIndent(),
        )
        val mainActivity = File(root, "app/src/main/java/fixture/app/MainActivity.java")
        mainActivity.writeText(
            mainActivity.readText().replace(
                """android.util.Log.i("MoltProbe", marker());""",
                """
                android.util.Log.i("MoltProbe", marker());
                android.util.Log.i("MoltProbe", "const=" + ("feature-probe-constant-24680".equals(ProbeConstant.read()) ? "ok" : "bad"));
                android.util.Log.i("MoltProbe", "perseite=" + ("feature-per-site-probe-value".equals(ProbePerSite.first())
                        && "feature-per-site-probe-value".equals(ProbePerSite.second()) ? "ok" : "bad"));
                """.trimIndent(),
            ),
        )
        // 打开 assets 加密，让 probe_secret.txt 在 APK 里是密文、运行时由生成的解密器读出。
        appendMoltBlock(
            root,
            """
            assetsEncrypt.enabled.set(true)
            assetsEncrypt.filePatterns.set(["probe_secret.txt"])
            stringEncrypt.key.set("6a09e667f3bcc908b2fb1366ea957d3e")
            stringEncrypt.perSitePatterns.set(["feature-per-site-probe"])
            """.trimIndent(),
        )
        // 反射 / ServiceLoader 素材直接复用 sample 里的那一份，避免两套实现各自漂移。
        copySampleProbeMaterial(root)
        val probeRules = File(root, "app/proguard-rules.pro")
        probeRules.writeText(
            (if (probeRules.isFile) probeRules.readText() else "") + """
            -keep,allowobfuscation class fixture.app.ProbeConstant {
                public static final java.lang.String VALUE;
                public static java.lang.String read();
            }
            -keep class fixture.app.ProbePerSite {
                public static java.lang.String first();
                public static java.lang.String second();
            }
            """.trimIndent(),
        )
        // 只按名字访问，所以必须保名（与 sample 的 app/proguard-rules.pro 保持一致）
        val appProguard = File(root, "app/proguard-rules.pro")
        appProguard.parentFile?.mkdirs()
        appProguard.writeText(
            (if (appProguard.isFile) appProguard.readText() else "") + """
            -keep class com.example.shell.res.ReflectiveEntry { public static *; }
            -keep class com.example.shell.res.spi.PluginImpl { public <init>(); }
            -keep interface com.example.shell.res.spi.Plugin { *; }
            """.trimIndent(),
        )
        AgpTestFixture.write(
            root,
            "app/src/main/assets/probe_config.json",
            """{"api": "https://probe.example.com", "key": "v1"}""",
        )
        appendMoltBlock(
            root,
            """
            stringEncrypt.enabled.set(true)
            assetsProtect.enabled.set(true)
            assetsProtect.filePatterns.set(['*.json'])
            assetsProtect.junkFileCount.set(1)
            bundleResourceObfuscate.enabled.set(true)
            bundleResourceObfuscate.obfuscateApk.set(true)
            allowUnsignedOutput.set(true)
            """.trimIndent(),
        )
        // 确保 marker()/onCreate 不被 R8 shrink：字符串必须存活才能验证加密（根治 F16 假阳性）。
        File(root, "app/proguard-rules.pro").appendText(
            "\n-keep class fixture.app.MainActivity { *; }\n",
        )
    }

    private fun applyAssetsEncrypt(root: File) {
        // 加密清单文件 + 读取它的 Activity（调用点改写目标）。
        AgpTestFixture.write(
            root,
            "app/src/main/assets/secret.cfg",
            "token=abc123\nurl=https://example.com/{id}\n",
        )
        // 媒体文件：在清单内（*.mp4）但被 openFd 消费 → 自动排除，保持明文。
        AgpTestFixture.write(
            root,
            "app/src/main/assets/intro.mp4",
            "MP4PLAINTEXT-OPENFD",
        )
        AgpTestFixture.write(
            root,
            "app/src/main/java/fixture/app/MainActivity.java",
            """
            package fixture.app;
            public class MainActivity extends android.app.Activity {
                public java.io.InputStream read() throws java.io.IOException {
                    return getAssets().open("secret.cfg");
                }

                public java.io.InputStream read2() throws java.io.IOException {
                    return getAssets().open("secret.cfg", 0);
                }

                public android.content.res.AssetFileDescriptor readFd() throws java.io.IOException {
                    return getAssets().openFd("intro.mp4");
                }

                @Override
                protected void onCreate(android.os.Bundle savedInstanceState) {
                    super.onCreate(savedInstanceState);
                    try {
                        String a = new String(streamBytes(read()), "UTF-8");
                        String b = new String(streamBytes(read2()), "UTF-8");
                        android.util.Log.i("MoltProbe", "molt fog probe marker 1arg=" + a.trim() + " 2arg=" + b.trim());
                        android.content.res.AssetFileDescriptor afd = readFd();
                        String c = new String(fdBytes(afd), "UTF-8");
                        afd.close();
                        android.util.Log.i("MoltProbe", "molt fog probe marker fd=" + c.trim());
                    } catch (Exception e) {
                        android.util.Log.e("MoltProbe", "fog probe exception", e);
                        throw new RuntimeException("fog probe failed", e);
                    }
                }

                private static byte[] fdBytes(android.content.res.AssetFileDescriptor afd) throws java.io.IOException {
                    java.io.FileInputStream fis = new java.io.FileInputStream(afd.getFileDescriptor());
                    try {
                        fis.skip(afd.getStartOffset());
                        byte[] buf = new byte[(int) afd.getLength()];
                        int off = 0;
                        while (off < buf.length) {
                            int n = fis.read(buf, off, buf.length - off);
                            if (n < 0) break;
                            off += n;
                        }
                        return buf;
                    } finally {
                        fis.close();
                    }
                }

                private static byte[] streamBytes(java.io.InputStream in) throws java.io.IOException {
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[256];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    return out.toByteArray();
                }
            }
            """.trimIndent(),
        )
        appendMoltBlock(
            root,
            """
            stringEncrypt.enabled.set(false)
            assetsEncrypt.enabled.set(true)
            assetsEncrypt.filePatterns.set(['*.cfg', '*.mp4'])
            bundleResourceObfuscate.enabled.set(true)
            bundleResourceObfuscate.obfuscateApk.set(true)
            allowUnsignedOutput.set(true)
            """.trimIndent(),
        )
        // read() 必须存活：调用点改写才有目标。
        File(root, "app/proguard-rules.pro").appendText("\n-keep class fixture.app.MainActivity { *; }\n")
    }

    /**
     * P1-1: one build with all major opt-ins at once.
     *
     * This is intentionally a separate preset from the single-purpose probes: it catches
     * wiring order/duplicate-task interactions (string gate + CFF + DEX flatten + raw +
     * assets + attr + junk manifest + images + keep verify + Baseline sync + Crashlytics).
     */
    private fun applyFullFeature(root: File) {
        // Reuse the string/asset/reflection/SPI fixture: it already supplies the encrypted
        // asset, per-site strings, ConstantValue probe and the shared sample material.
        applyStringFogAssets(root)
        AgpTestFixture.configureCffFixture(root)

        AgpTestFixture.write(
            root,
            "app/src/main/res/raw/full_probe_raw.txt",
            "molt-raw-plain:raw-probe-ok\n",
        )
        AgpTestFixture.write(
            root,
            "app/src/main/res/raw/keep.xml",
            KEEP_XML.trimIndent(),
        )
        AgpTestFixture.write(
            root,
            "app/src/main/res/values/full_probe_attrs.xml",
            """
            <resources>
                <attr name="fullProbeAttr" format="string" />
                <style name="FullProbeStyle" parent="android:Theme.Material.Light.NoActionBar">
                    <item name="fullProbeAttr">probe</item>
                </style>
            </resources>
            """.trimIndent(),
        )
        AgpTestFixture.write(
            root,
            "app/src/main/baseline-prof.txt",
            "Lfixture/app/MainActivity;\n",
        )
        writeMinimalPng(root, "app/src/google/res/drawable/full_probe.png")
        writeMinimalJpeg(root, "app/src/google/res/drawable/full_probe_jpg.jpg")

        AgpTestFixture.write(
            root,
            "app/src/main/java/fixture/app/FlattenProbe.java",
            """
            package fixture.app;

            public final class FlattenProbe {
                private FlattenProbe() {
                }

                public static int compute(int value) {
                    int result = 0;
                    if (value > 0) {
                        result = value * 2;
                    } else {
                        result = -value;
                    }
                    for (int i = 0; i < 2; i++) {
                        result += i;
                    }
                    return result;
                }
            }
            """.trimIndent(),
        )
        File(root, "app/proguard-rules.pro").appendText(
            "\n-keep class fixture.app.FlattenProbe { *; }\n",
        )

        // Preserve the launcher and SecondActivity; write the manifest ourselves because the
        // normal transform helper would replace it with a launcher-only manifest.
        AgpTestFixture.write(
            root,
            "app/src/main/AndroidManifest.xml",
            """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application android:theme="@style/FullProbeStyle">
                    <activity android:name=".MainActivity" android:exported="true">
                        <intent-filter>
                            <action android:name="android.intent.action.MAIN" />
                            <category android:name="android.intent.category.LAUNCHER" />
                        </intent-filter>
                    </activity>
                    <activity android:name=".SecondActivity" android:exported="true" />
                </application>
            </manifest>
            """.trimIndent(),
        )

        val mainActivity = File(root, "app/src/main/java/fixture/app/MainActivity.java")
        var main = mainActivity.readText()
        val probeRuntime = "com.example.shell.res.ProbeRuntime.run(\"MoltProbe\");"
        check(main.contains(probeRuntime)) { "full-feature preset expects ProbeRuntime call in MainActivity" }
        main = main.replace(
            probeRuntime,
            """
            probeRaw();
            android.util.Log.i("MoltProbe", "flatten=" + FlattenProbe.compute(7));
            $probeRuntime
            """.trimIndent(),
        )
        val methodMarker = "    private static String readAll("
        check(!main.contains(methodMarker)) { "full-feature preset already has raw reader" }
        val helper = """
                private void probeRaw() {
                    try {
                        java.io.InputStream one = getResources().openRawResource(R.raw.full_probe_raw);
                        android.util.TypedValue typed = new android.util.TypedValue();
                        java.io.InputStream two = getResources().openRawResource(R.raw.full_probe_raw, typed);
                        android.util.Log.i("MoltProbe", "raw=" + readAll(one) + ":" + readAll(two));
                    } catch (Throwable error) {
                        android.util.Log.e("MoltProbe", "raw-read-failed", error);
                    }
                }

                private static String readAll(java.io.InputStream input) throws java.io.IOException {
                    try (java.io.InputStream stream = input) {
                        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                        byte[] buffer = new byte[256];
                        int count;
                        while ((count = stream.read(buffer)) > 0) {
                            out.write(buffer, 0, count);
                        }
                        return out.toString("UTF-8").trim();
                    }
                }
            """.trimIndent()
        val close = main.lastIndexOf('}')
        check(close > 0) { "unexpected MainActivity source shape" }
        main = main.substring(0, close) + "\n" + helper + "\n" + main.substring(close)
        mainActivity.writeText(main)

        appendMoltBlock(
            root,
            """
            componentRename.enabled.set(true)
            viewRename.enabled.set(true)
            obfuscateAttrNames.set(true)
            allowUnsignedOutput.set(true)
            stringEncrypt.enabled.set(true)
            stringEncrypt.key.set('6a09e667f3bcc908b2fb1366ea957d3e')
            stringEncrypt.perSitePatterns.set(['feature-per-site-probe'])
            stringEncrypt.leakGate.set('fail')
            assetsEncrypt.enabled.set(true)
            assetsEncrypt.filePatterns.set(['probe_secret.txt', 'full_probe_raw.txt'])
            assetsEncrypt.includeRawResources.set(true)
            assetsProtect.enabled.set(true)
            assetsProtect.filePatterns.set(['*.json'])
            resourceObfuscate.injectXmlJunk.set(true)
            resourceObfuscate.imageAntiDetect.set(true)
            resourceObfuscate.imagePngMicroCompress.set(true)
            resourceObfuscate.imageJpegMicroCompress.set(true)
            resourceObfuscate.imagePerceptualNoise.set(true)
            bundleResourceObfuscate.enabled.set(true)
            bundleResourceObfuscate.obfuscateApk.set(true)
            junkCode.profile.set('light')
            junkCode.activityCountPerPackage.set(1)
            junkCode.mergeJunkManifest.set(true)
            verifyApkKeep.set(true)
            verifyBundleKeep.set(true)
            syncBaselineProfile.set(true)
            failOnBaselineProfileSyncFailure.set(true)
            baselineProfileHumanReadable.set(file('src/main/baseline-prof.txt'))
            hookCrashlyticsMappingUpload.set(true)
            failOnCrashlyticsHookFailure.set(true)
            dexPerturb.enabled.set(true)
            dexPerturb.intensity.set('medium')
            dexControlFlow.enabled.set(true)
            dexControlFlow.flatten.set(true)
            dexControlFlow.intensity.set('full')
            """.trimIndent(),
        )
    }

    /** dexPerturb 兼容开关：1.7.0 起 no-op，用于验证 deprecated 开关告警与产物可构建。 */
    private fun applyDexPerturb(root: File) {
        appendMoltBlock(
            root,
            """
            stringEncrypt.enabled.set(false)
            dexPerturb.enabled.set(true)
            dexPerturb.intensity.set("medium")
            bundleResourceObfuscate.enabled.set(true)
            bundleResourceObfuscate.obfuscateApk.set(true)
            allowUnsignedOutput.set(true)
            """.trimIndent(),
        )
    }

    private fun writeMinimalPng(root: File, relativePath: String) {
        val target = File(root, relativePath)
        target.parentFile.mkdirs()
        target.writeBytes(MINIMAL_PNG)
    }

    private fun writeMinimalJpeg(root: File, relativePath: String) {
        val target = File(root, relativePath)
        target.parentFile.mkdirs()
        target.writeBytes(MINIMAL_JPEG)
    }

    /** 1×1 PNG（RGBA）。 */
    private val MINIMAL_PNG: ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15.toByte(), 0xC4.toByte(),
        0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
        0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
        0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00,
        0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
        0x42, 0x60, 0x82.toByte(),
    )

    /** 1×1 JPEG。 */
    private val MINIMAL_JPEG: ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
        0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01,
        0x00, 0x01, 0x00, 0x00, 0xFF.toByte(), 0xDB.toByte(), 0x00, 0x43,
        0x00, 0x08, 0x06, 0x06, 0x07, 0x06, 0x05, 0x08, 0x07, 0x07,
        0x07, 0x09, 0x09, 0x08, 0x0A, 0x0C, 0x14, 0x0D, 0x0C, 0x0B,
        0x0B, 0x0C, 0x19, 0x12, 0x13, 0x0F, 0x14, 0x1D, 0x1A, 0x1F,
        0x1E, 0x1D, 0x1A, 0x1C, 0x1C, 0x20, 0x24, 0x2E, 0x27, 0x20,
        0x22, 0x2C, 0x23, 0x1C, 0x1C, 0x28, 0x37, 0x29, 0x2C, 0x30,
        0x31, 0x34, 0x34, 0x34, 0x1F, 0x27, 0x39, 0x3D, 0x38, 0x32,
        0x3C, 0x2E, 0x33, 0x34, 0x32, 0xFF.toByte(), 0xC0.toByte(), 0x00,
        0x0B, 0x08, 0x00, 0x01, 0x00, 0x01, 0x01, 0x01, 0x11, 0x00,
        0xFF.toByte(), 0xC4.toByte(), 0x00, 0x1F, 0x00, 0x00, 0x01, 0x05,
        0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06,
        0x07, 0x08, 0x09, 0x0A, 0x0B, 0xFF.toByte(), 0xC4.toByte(), 0x00,
        0xB5.toByte(), 0x10, 0x00, 0x02, 0x01, 0x03, 0x03, 0x02, 0x04,
        0x03, 0x05, 0x05, 0x04, 0x04, 0x00, 0x00, 0x01, 0x7D, 0x01,
        0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41,
        0x06, 0x13, 0x51, 0x61, 0x07, 0x22, 0x71, 0x14, 0x32, 0x81.toByte(),
        0x91.toByte(), 0xA1.toByte(), 0x08, 0x23, 0x42, 0xB1.toByte(), 0xC1.toByte(),
        0x15, 0x52, 0xD1.toByte(), 0xF0.toByte(), 0x24, 0x33, 0x62, 0x72,
        0x82.toByte(), 0x09, 0x0A, 0x16, 0x17, 0x18, 0x19, 0x1A, 0x25,
        0x26, 0x27, 0x28, 0x29, 0x2A, 0x34, 0x35, 0x36, 0x37, 0x38,
        0x39, 0x3A, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4A,
        0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5A, 0x63, 0x64,
        0x65, 0x66, 0x67, 0x68, 0x69, 0x6A, 0x73, 0x74, 0x75, 0x76,
        0x77, 0x78, 0x79, 0x7A, 0x83.toByte(), 0x84.toByte(), 0x85.toByte(),
        0x86.toByte(), 0x87.toByte(), 0x88.toByte(), 0x89.toByte(), 0x8A.toByte(),
        0x92.toByte(), 0x93.toByte(), 0x94.toByte(), 0x95.toByte(), 0x96.toByte(),
        0x97.toByte(), 0x98.toByte(), 0x99.toByte(), 0x9A.toByte(), 0xA2.toByte(),
        0xA3.toByte(), 0xA4.toByte(), 0xA5.toByte(), 0xA6.toByte(), 0xA7.toByte(),
        0xA8.toByte(), 0xA9.toByte(), 0xAA.toByte(), 0xB2.toByte(), 0xB3.toByte(),
        0xB4.toByte(), 0xB5.toByte(), 0xB6.toByte(), 0xB7.toByte(), 0xB8.toByte(),
        0xB9.toByte(), 0xBA.toByte(), 0xC2.toByte(), 0xC3.toByte(), 0xC4.toByte(),
        0xC5.toByte(), 0xC6.toByte(), 0xC7.toByte(), 0xC8.toByte(), 0xC9.toByte(),
        0xCA.toByte(), 0xD2.toByte(), 0xD3.toByte(), 0xD4.toByte(), 0xD5.toByte(),
        0xD6.toByte(), 0xD7.toByte(), 0xD8.toByte(), 0xD9.toByte(), 0xDA.toByte(),
        0xE1.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xE4.toByte(), 0xE5.toByte(),
        0xE6.toByte(), 0xE7.toByte(), 0xE8.toByte(), 0xE9.toByte(), 0xEA.toByte(),
        0xF1.toByte(), 0xF2.toByte(), 0xF3.toByte(), 0xF4.toByte(), 0xF5.toByte(),
        0xF6.toByte(), 0xF7.toByte(), 0xF8.toByte(), 0xF9.toByte(), 0xFA.toByte(),
        0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00,
        0x3F, 0x00, 0xFB.toByte(), 0xD5.toByte(), 0xDB.toByte(), 0x20, 0xA8.toByte(),
        0xF1.toByte(), 0x7E, 0xFF.toByte(), 0xD9.toByte(),
    )
}
