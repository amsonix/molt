package io.github.amsonix.molt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * `string-fog-assets` 预设是 F19 运行时探针的输入。
 *
 * 它在**有设备**的 CI 上才会真正执行；这里的测试只保证预设生成的文件是对的，
 * 这样写错路径/漏写字段能在单元测试阶段就暴露，而不是等到模拟器起来才红。
 */
class FeatureProbeProfilesTest {

    @Test
    fun stringFogAssetsPresetCopiesSampleProbeMaterial() {
        // 反射 / SPI 素材只有一份（sample），夹具必须**复制**而不是自己再写一份。
        // 这里守两件事：文件真的被复制过来了；夹具里没有第二份手写实现（否则会漂）。
        val root = Files.createTempDirectory("molt-probe-material").toFile()
        try {
            File(root, "app").mkdirs()
            File(root, "app/build.gradle").writeText("android { defaultConfig { } }")
            File(root, "app/src/main").mkdirs()
            File(root, "app/src/main/AndroidManifest.xml").writeText(
                "<manifest><application><activity android:name=\".MainActivity\" /></application></manifest>",
            )

            FeatureProbeProfiles.apply(root, "string-fog-assets")

            listOf(
                "java/com/example/shell/res/ReflectiveEntry.java",
                "java/com/example/shell/res/ProbeRuntime.java",
                "java/com/example/shell/res/spi/Plugin.java",
                "java/com/example/shell/res/spi/PluginImpl.java",
                "resources/META-INF/services/com.example.shell.res.spi.Plugin",
            ).forEach { relative ->
                assertTrue("夹具里缺少 $relative", File(root, "library/src/main/$relative").isFile)
            }

            val main = File(root, "app/src/main/java/fixture/app/MainActivity.java").readText()
            assertTrue(
                "夹具 MainActivity 必须调用共用的 ProbeRuntime",
                main.contains("com.example.shell.res.ProbeRuntime.run(\"MoltProbe\")"),
            )
            assertFalse(
                "夹具里不能有第二份反射实现（素材只有 sample 一份来源）：$main",
                main.contains("Class.forName("),
            )
            assertFalse(
                "夹具里不能有第二份 ServiceLoader 实现：$main",
                main.contains("ServiceLoader.load("),
            )

            val proguard = File(root, "app/proguard-rules.pro").readText()
            assertTrue("反射入口要 keep 全类名", proguard.contains("-keep class com.example.shell.res.ReflectiveEntry"))
            assertTrue("SPI 实现要 keep", proguard.contains("-keep class com.example.shell.res.spi.PluginImpl"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stringFogAssetsPresetWritesAssetAndSecondActivity() {
        val root = Files.createTempDirectory("molt-probe-preset").toFile()
        try {
            // 预设只改这三个文件，先按夹具的形态铺好最小的前提
            File(root, "app").mkdirs()
            File(root, "app/build.gradle").writeText(
                """
                android { defaultConfig { } }
                """.trimIndent(),
            )
            File(root, "app/src/main").mkdirs()
            File(root, "app/src/main/AndroidManifest.xml").writeText(
                """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <application>
                        <activity android:name=".MainActivity" />
                    </application>
                </manifest>
                """.trimIndent(),
            )

            FeatureProbeProfiles.apply(root, "string-fog-assets")

            val asset = File(root, "app/src/main/assets/probe_secret.txt")
            assertTrue("加密 asset 必须存在：$asset", asset.isFile)
            assertTrue(
                "asset 内容要带标记，探针才能断言解密结果",
                asset.readText().contains("molt-asset-plain:asset-probe-ok"),
            )

            val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
            assertTrue("必须注册第二个 Activity：$manifest", manifest.contains(".SecondActivity"))
            assertTrue("原来的 launcher 不能被删掉", manifest.contains(".MainActivity"))

            val second = File(root, "app/src/main/java/fixture/app/SecondActivity.java")
            assertTrue("SecondActivity 源码必须存在", second.isFile)
            assertTrue(
                "它要在 onCreate 打标记，探针靠日志确认实例化成功",
                second.readText().contains("molt second activity marker"),
            )

            val main = File(root, "app/src/main/java/fixture/app/MainActivity.java").readText()
            assertTrue("MainActivity 要保留原有的 fog 标记", main.contains("molt fog probe marker"))
            assertTrue("MainActivity 要读加密 asset", main.contains("getAssets().open(\"probe_secret.txt\")"))

            val gradle = File(root, "app/build.gradle").readText()
            assertTrue("必须开启 assetsEncrypt", gradle.contains("assetsEncrypt"))
            assertTrue("加密范围要覆盖 probe_secret.txt", gradle.contains("probe_secret.txt"))
        } finally {
            root.deleteRecursively()
        }
    }
    @Test
    fun fullFeaturePresetCombinesAllAssertedSwitches() {
        val root = Files.createTempDirectory("molt-probe-full-feature").toFile()
        try {
            File(root, "app").mkdirs()
            File(root, "app/build.gradle").writeText("android { defaultConfig { } }")
            File(root, "app/src/main").mkdirs()
            File(root, "app/src/main/AndroidManifest.xml").writeText("<manifest />")

            FeatureProbeProfiles.apply(root, "full-feature")

            val gradle = File(root, "app/build.gradle").readText()
            listOf(
                "cff.enabled.set(true)",
                "dexControlFlow.enabled.set(true)",
                "dexControlFlow.flatten.set(true)",
                "stringEncrypt.perSitePatterns.set(['feature-per-site-probe'])",
                "obfuscateAttrNames.set(true)",
                "assetsEncrypt.includeRawResources.set(true)",
                "full_probe_raw.txt",
                "junkCode.activityCountPerPackage.set(1)",
                "junkCode.mergeJunkManifest.set(true)",
                "resourceObfuscate.imageAntiDetect.set(true)",
                "resourceObfuscate.imagePerceptualNoise.set(true)",
                "syncBaselineProfile.set(true)",
                "verifyApkKeep.set(true)",
                "verifyBundleKeep.set(true)",
                "hookCrashlyticsMappingUpload.set(true)",
            ).forEach { needle ->
                assertTrue("full-feature build.gradle missing: $needle", gradle.contains(needle))
            }

            assertTrue("raw probe file is missing", File(root, "app/src/main/res/raw/full_probe_raw.txt").isFile)
            assertTrue("keep.xml is missing", File(root, "app/src/main/res/raw/keep.xml").isFile)
            assertTrue("attr fixture is missing", File(root, "app/src/main/res/values/full_probe_attrs.xml").isFile)
            assertTrue("baseline profile input is missing", File(root, "app/src/main/baseline-prof.txt").isFile)
            assertTrue("png probe is missing", File(root, "app/src/google/res/drawable/full_probe.png").isFile)
            assertTrue("jpg probe is missing", File(root, "app/src/google/res/drawable/full_probe_jpg.jpg").isFile)

            val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
            assertTrue("launcher must remain", manifest.contains(".MainActivity"))
            assertTrue("second activity must remain", manifest.contains(".SecondActivity"))
            assertTrue("attr style must be referenced", manifest.contains("@style/FullProbeStyle"))

            val main = File(root, "app/src/main/java/fixture/app/MainActivity.java").readText()
            assertTrue("raw one-arg read is missing", main.contains("openRawResource(R.raw.full_probe_raw)"))
            assertTrue("raw typed read is missing", main.contains("openRawResource(R.raw.full_probe_raw, typed)"))
        } finally {
            root.deleteRecursively()
        }
    }

}
