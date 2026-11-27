package io.github.amsonix.molt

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
}
