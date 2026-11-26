package io.github.amsonix.molt

import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** AGP 矩阵探测：smoke / transform E2E / rename E2E。 */
class AgpCompatibilityTest {

    @Test
    fun smoke_moltTasksRunAgainstConfiguredAgp() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(
                        ":app:moltObfuscatePrepareMappingGoogleRelease",
                        ":app:moltObfuscateResourcesGoogleRelease",
                        ":app:moltObfuscateGenerateJunkKeep",
                        AgpTestFixture.CRASHLYTICS_ASSERT_SMOKE,
                    ),
                ),
                config,
            )

            assertEquals(
                TaskOutcome.SUCCESS,
                result.task(":app:moltObfuscatePrepareMappingGoogleRelease")?.outcome,
            )
            assertEquals(
                TaskOutcome.SUCCESS,
                result.task(":app:moltObfuscateResourcesGoogleRelease")?.outcome,
            )
            val mapping = File(context.projectDir, "build/shell-obfuscate/googleRelease/component-mapping.json")
            assertTrue("component mapping should exist", mapping.isFile)
            assertTrue(
                "mapping should include library activity",
                mapping.readText().contains("fixture.lib.LibraryActivity"),
            )
            assertTrue(
                File(context.projectDir, "app/build/shell-obfuscate/molt-junk-keep.pro").isFile,
            )
            assertEquals(
                TaskOutcome.SUCCESS,
                result.task(AgpTestFixture.CRASHLYTICS_ASSERT_SMOKE)?.outcome,
            )
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    /**
     * app 与 library 同时应用 molt 插件：library 应获得编译期能力且不干扰 app；
     * 这里同时覆盖「纯代码 library（无 res 目录）」的资源任务降级路径。
     */
    @Test
    fun smoke_libraryAndAppBothApplyMoltPlugin() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            val libraryGradle = File(context.projectDir, "library/build.gradle")
            libraryGradle.writeText(
                libraryGradle.readText().replace(
                    "id 'com.android.library'",
                    "id 'com.android.library'\n    id 'io.github.amsonix.molt'",
                ),
            )

            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(
                        ":library:moltObfuscatePrepareMappingRelease",
                        ":library:moltObfuscateResourcesRelease",
                        ":library:moltPrintVariantPlan",
                    ),
                ),
                config,
            )

            assertEquals(
                TaskOutcome.SUCCESS,
                result.task(":library:moltObfuscatePrepareMappingRelease")?.outcome,
            )
            assertEquals(
                TaskOutcome.SUCCESS,
                result.task(":library:moltObfuscateResourcesRelease")?.outcome,
            )
            val mapping = File(context.projectDir, "library/build/shell-obfuscate/release/component-mapping.json")
            assertTrue("library component mapping should exist", mapping.isFile)
            assertTrue(
                "library mapping should include its activity",
                mapping.readText().contains("fixture.lib.LibraryActivity"),
            )
            assertTrue(
                "library plan should report namespace identity",
                result.output.contains("identity: fixture.lib"),
            )
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    /**
     * Channel B：library 应用插件并开启改类名后，AAR 内的 classes.jar / Manifest 应被改写，
     * 且 mapping 只落在 build 输出目录，不随 AAR 发布。
     */
    @Test
    fun smoke_libraryAarTransformAgainstConfiguredAgp() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            val libraryGradle = File(context.projectDir, "library/build.gradle")
            libraryGradle.writeText(
                """
                plugins {
                    id 'com.android.library'
                    id 'io.github.amsonix.molt'
                }
                android {
                    namespace 'fixture.lib'
                    compileSdk ${AgpTestFixture.maxCompileSdkForAgp(config.agpVersion)}
                    defaultConfig { minSdk 23 }
                    buildTypes { release { minifyEnabled false } }
                }
                molt {
                    seed.set(7)
                    componentRename.enabled.set(true)
                    viewRename.enabled.set(true)
                }
                """.trimIndent(),
            )
            AgpTestFixture.write(
                context.projectDir,
                "library/src/main/java/fixture/lib/CustomView.java",
                """
                package fixture.lib;
                import android.content.Context;
                import android.view.View;
                public class CustomView extends View {
                    public CustomView(Context c) { super(c); }
                }
                """.trimIndent(),
            )
            AgpTestFixture.write(
                context.projectDir,
                "library/src/main/res/layout/custom.xml",
                """<fixture.lib.CustomView xmlns:android="http://schemas.android.com/apk/res/android" android:layout_width="match_parent" android:layout_height="match_parent" />""",
            )

            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(":library:assembleRelease"),
                ),
                config,
            )
            assertEquals(TaskOutcome.SUCCESS, result.task(":library:assembleRelease")?.outcome)

            val aar = File(context.projectDir, "library/build/outputs/aar/library-release.aar")
            assertTrue("library AAR missing: $aar", aar.isFile)
            val classesJar = File(context.projectDir, "library-classes.jar")
            val manifestText = java.util.zip.ZipFile(aar).use { zip ->
                zip.getInputStream(zip.getEntry("classes.jar")).use { input ->
                    classesJar.outputStream().use { input.copyTo(it) }
                }
                zip.getInputStream(zip.getEntry("AndroidManifest.xml")).use { it.readBytes() }
                    .toString(Charsets.UTF_8)
            }
            assertFalse(
                "AAR manifest still references original component",
                manifestText.contains("fixture.lib.LibraryActivity"),
            )
            val mappingFile = File(context.projectDir, "library/build/shell-obfuscate/release/component-mapping.json")
            assertTrue("component mapping missing", mappingFile.isFile)
            val target = com.google.gson.JsonParser.parseString(mappingFile.readText())
                .asJsonObject["fixture.lib.LibraryActivity"]?.asString
            assertNotNull("mapping should contain library activity", target)
            val renamedEntry = target!!.replace('.', '/') + ".class"
            java.util.jar.JarFile(classesJar).use { jar ->
                assertNotNull("classes.jar should contain $renamedEntry", jar.getJarEntry(renamedEntry))
                assertTrue(
                    "junk code should be packaged",
                    jar.entries().asSequence().any { it.name.contains("/shell/junk/") && it.name.endsWith(".class") },
                )
            }
            java.util.zip.ZipFile(aar).use { zip ->
                assertNull(
                    "mapping must not be shipped inside AAR",
                    zip.entries().asSequence().firstOrNull { it.name.startsWith("META-INF/molt/") },
                )
                val aarMapping = File(context.projectDir, "library/build/shell-obfuscate/release/aar-mapping/mapping.txt")
                assertTrue("mapping should be in build output", aarMapping.isFile)
                val viewMapping = File(context.projectDir, "library/build/shell-obfuscate/release/view-mapping.json")
                assertTrue("view mapping missing", viewMapping.isFile)
                val viewTarget = com.google.gson.JsonParser.parseString(viewMapping.readText())
                    .asJsonObject["fixture.lib.CustomView"]?.asString
                assertNotNull("view mapping should contain custom view", viewTarget)
                val layoutBytes = zip.getInputStream(zip.getEntry("res/layout/custom.xml"))
                    .use { it.readBytes() }
                val layoutText = layoutBytes.toString(Charsets.UTF_8)
                assertFalse("layout still references original view", layoutText.contains("fixture.lib.CustomView"))
                assertTrue("layout should reference renamed view", layoutText.contains(viewTarget!!))
                java.util.jar.JarFile(classesJar).use { jar ->
                    assertNotNull(
                        "classes.jar should contain renamed view",
                        jar.getJarEntry(viewTarget.replace('.', '/') + ".class"),
                    )
                }
            }
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    /**
     * library 通道不提供 AAR 资源名混淆：即使显式开启 renameResourceNames，AAR 内的资源名
     * 也必须保持原名。AAR 的 res XML 保存的是符号名，其有效性要到消费方 aapt2 link 时才检验，
     * 逐模块改名会破坏跨模块资源引用（本模块 layout 引用依赖模块的资源时必然悬空）。
     */
    @Test
    fun smoke_libraryIgnoresResourceNameObfuscation() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            AgpTestFixture.write(
                context.projectDir,
                "library/build.gradle",
                """
                plugins {
                    id 'com.android.library'
                    id 'io.github.amsonix.molt'
                }
                android {
                    namespace 'fixture.lib'
                    compileSdk ${AgpTestFixture.maxCompileSdkForAgp(config.agpVersion)}
                    defaultConfig { minSdk 23 }
                    buildTypes { release { minifyEnabled false } }
                }
                molt {
                    seed.set(7)
                    resourceObfuscate.renameResourceNames.set(true)
                    verifyAarKeep.set(true)
                }
                """.trimIndent(),
            )
            AgpTestFixture.write(
                context.projectDir,
                "library/src/main/res/values/strings.xml",
                """<resources><string name="public_name">Public</string><string name="secret_name">Secret</string></resources>""",
            )
            AgpTestFixture.write(
                context.projectDir,
                "library/src/main/res/raw/keep.xml",
                """<resources xmlns:tools="http://schemas.android.com/tools" tools:keep="@string/public_name" />""",
            )

            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(":library:assembleRelease"),
                ),
                config,
            )
            assertEquals(TaskOutcome.SUCCESS, result.task(":library:assembleRelease")?.outcome)
            assertTrue(
                "library 通道必须明确告知资源名混淆已忽略",
                result.output.contains("does not provide AAR resource-name obfuscation"),
            )

            val aar = File(context.projectDir, "library/build/outputs/aar/library-release.aar")
            assertTrue("library AAR missing: $aar", aar.isFile)
            java.util.zip.ZipFile(aar).use { zip ->
                // AGP 会把多个 values 文件合并成 res/values*/values.xml
                val values = zip.entries().asSequence()
                    .filter { it.name.startsWith("res/values") && it.name.endsWith(".xml") }
                    .joinToString("\n") { entry ->
                        zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    }
                assertTrue("kept resource must stay", values.contains("name=\"public_name\""))
                assertTrue("library AAR must not rename resources", values.contains("name=\"secret_name\""))
                val rTxt = zip.getInputStream(zip.getEntry("R.txt")).use { it.readBytes().toString(Charsets.UTF_8) }
                assertTrue("R.txt must keep the original resource name", rTxt.contains("string secret_name "))
                assertNull(
                    "resource mapping must not be shipped inside AAR",
                    zip.entries().asSequence().firstOrNull { it.name.startsWith("META-INF/molt/") },
                )
            }
            val resourceMapping = File(
                context.projectDir,
                "library/build/shell-obfuscate/release/aar-mapping/resource-mapping.txt",
            )
            assertTrue(
                "library 通道不应产出资源名映射：${resourceMapping.absolutePath}",
                !resourceMapping.isFile || !resourceMapping.readText().contains("string/secret_name ->"),
            )
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    /**
     * library class 文件层字符串加密 + nop 扰动：AAR 内 classes.jar 的明文被替换，
     * 并生成 Fog 解密类。
     */
    @Test
    fun smoke_libraryAarStringEncryptionAndPerturb() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            val libraryGradle = File(context.projectDir, "library/build.gradle")
            libraryGradle.writeText(
                """
                plugins {
                    id 'com.android.library'
                    id 'io.github.amsonix.molt'
                }
                android {
                    namespace 'fixture.lib'
                    compileSdk ${AgpTestFixture.maxCompileSdkForAgp(config.agpVersion)}
                    defaultConfig { minSdk 23 }
                    buildTypes { release { minifyEnabled false } }
                }
                molt {
                    seed.set(7)
                    stringEncrypt.enabled.set(true)
                    dexPerturb.enabled.set(true)
                    dexPerturb.intensity.set('heavy')
                }
                """.trimIndent(),
            )
            AgpTestFixture.write(
                context.projectDir,
                "library/src/main/java/fixture/lib/Secret.java",
                """
                package fixture.lib;
                public class Secret {
                    public static String value() { return "hello world secret!"; }
                }
                """.trimIndent(),
            )

            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(":library:assembleRelease"),
                ),
                config,
            )
            assertEquals(TaskOutcome.SUCCESS, result.task(":library:assembleRelease")?.outcome)

            val aar = File(context.projectDir, "library/build/outputs/aar/library-release.aar")
            assertTrue(aar.isFile)
            val classesJar = File(context.projectDir, "library-secret-classes.jar")
            java.util.zip.ZipFile(aar).use { zip ->
                zip.getInputStream(zip.getEntry("classes.jar")).use { input ->
                    classesJar.outputStream().use { input.copyTo(it) }
                }
            }
            java.util.jar.JarFile(classesJar).use { jar ->
                val secretBytes = jar.getInputStream(jar.getJarEntry("fixture/lib/Secret.class"))
                    .use { it.readBytes() }
                val secret = secretBytes.toString(Charsets.ISO_8859_1)
                assertFalse("plaintext should be encrypted", secret.contains("hello world secret!"))
                var nopCount = 0
                org.objectweb.asm.ClassReader(secretBytes).accept(
                    object : org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        override fun visitMethod(
                            access: Int,
                            name: String?,
                            descriptor: String?,
                            signature: String?,
                            exceptions: Array<out String?>?,
                        ): org.objectweb.asm.MethodVisitor =
                            object : org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                                override fun visitInsn(opcode: Int) {
                                    if (opcode == org.objectweb.asm.Opcodes.NOP) nopCount++
                                }
                            }
                    },
                    0,
                )
                // 统计的是整个 class（含构造器），heavy 档每个方法 8–20 条
                assertTrue("perturb should inject nops in AAR class, got $nopCount", nopCount >= 8)
                assertTrue(
                    "Fog helper should be packaged",
                    jar.entries().asSequence().any { it.name.contains("/shell/fog/") && it.name.endsWith(".class") },
                )
            }
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    /**
     * library assets 加密闭环：AAR 内 assets 条目被加密，且 SDK 代码里的
     * AssetManager.open 调用点被改写成 FogAssets.open。
     */
    @Test
    fun smoke_libraryAarAssetsEncryptCallSiteRewrite() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            AgpTestFixture.write(
                context.projectDir,
                "library/build.gradle",
                """
                plugins {
                    id 'com.android.library'
                    id 'io.github.amsonix.molt'
                }
                android {
                    namespace 'fixture.lib'
                    compileSdk ${AgpTestFixture.maxCompileSdkForAgp(config.agpVersion)}
                    defaultConfig { minSdk 23 }
                    buildTypes { release { minifyEnabled false } }
                }
                molt {
                    seed.set(7)
                    assetsEncrypt.enabled.set(true)
                    assetsEncrypt.filePatterns.set(['*.json'])
                    assetsProtect.enabled.set(true)
                    assetsProtect.filePatterns.set(['*.txt'])
                }
                """.trimIndent(),
            )
            val plainAsset = "{\"molt_secret\":\"do-not-read-plain\"}"
            AgpTestFixture.write(context.projectDir, "library/src/main/assets/encrypted.json", plainAsset)
            AgpTestFixture.write(context.projectDir, "library/src/main/assets/note.txt", "plain note")
            AgpTestFixture.write(
                context.projectDir,
                "library/src/main/java/fixture/lib/AssetReader.java",
                """
                package fixture.lib;
                import android.content.res.AssetManager;
                import java.io.IOException;
                import java.io.InputStream;
                public class AssetReader {
                    public static InputStream read(AssetManager am) throws IOException {
                        return am.open("encrypted.json");
                    }
                }
                """.trimIndent(),
            )

            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(":library:assembleRelease"),
                ),
                config,
            )
            assertEquals(TaskOutcome.SUCCESS, result.task(":library:assembleRelease")?.outcome)

            val aar = File(context.projectDir, "library/build/outputs/aar/library-release.aar")
            assertTrue(aar.isFile)
            val classesJar = File(context.projectDir, "library-assets-classes.jar")
            var encryptedAsset: String? = null
            java.util.zip.ZipFile(aar).use { zip ->
                encryptedAsset = zip.getInputStream(zip.getEntry("assets/encrypted.json"))
                    .use { it.readBytes().toString(Charsets.UTF_8) }
                zip.getInputStream(zip.getEntry("classes.jar")).use { input ->
                    classesJar.outputStream().use { input.copyTo(it) }
                }
            }
            assertFalse("asset should be encrypted", encryptedAsset == plainAsset)
            var junkAssetInjected = false
            java.util.zip.ZipFile(aar).use { zip ->
                junkAssetInjected = zip.entries().asSequence().any { entry ->
                    entry.name.startsWith("assets/") && entry.name.endsWith(".txt") &&
                        entry.name != "assets/note.txt"
                }
            }
            assertTrue("assetsProtect should inject junk txt entry", junkAssetInjected)
            java.util.jar.JarFile(classesJar).use { jar ->
                val bytes = jar.getInputStream(jar.getJarEntry("fixture/lib/AssetReader.class"))
                    .use { it.readBytes() }
                val calls = mutableListOf<Pair<String, String>>()
                org.objectweb.asm.ClassReader(bytes).accept(
                    object : org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        override fun visitMethod(
                            access: Int,
                            name: String?,
                            descriptor: String?,
                            signature: String?,
                            exceptions: Array<out String?>?,
                        ): org.objectweb.asm.MethodVisitor =
                            object : org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                                override fun visitMethodInsn(
                                    opcode: Int,
                                    owner: String?,
                                    name: String?,
                                    descriptor: String?,
                                    isInterface: Boolean,
                                ) {
                                    calls += (owner.orEmpty() to name.orEmpty())
                                }
                            }
                    },
                    0,
                )
                assertFalse(
                    "AssetManager.open call site should be rewritten",
                    calls.contains("android/content/res/AssetManager" to "open"),
                )
                assertTrue(
                    "should call FogAssets.open",
                    calls.any { (owner, name) -> owner.contains("/shell/fogassets/") && name == "open" },
                )
            }
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    /**
     * 样式属性读取链路在 library 通道必须保持原名自洽：Java 代码读 R.styleable、
     * layout 设置自定义属性、values.xml 声明、R.txt 名字四处一致（都不改名）。
     */
    @Test
    fun smoke_libraryStyleableChainStaysConsistent() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            AgpTestFixture.write(
                context.projectDir,
                "library/build.gradle",
                """
                plugins {
                    id 'com.android.library'
                    id 'io.github.amsonix.molt'
                }
                android {
                    namespace 'fixture.lib'
                    compileSdk ${AgpTestFixture.maxCompileSdkForAgp(config.agpVersion)}
                    defaultConfig { minSdk 23 }
                    buildTypes { release { minifyEnabled false } }
                }
                molt {
                    seed.set(7)
                    resourceObfuscate.renameResourceNames.set(true)
                }
                """.trimIndent(),
            )
            AgpTestFixture.write(
                context.projectDir,
                "library/src/main/res/values/attrs.xml",
                """
                <resources>
                    <declare-styleable name="LibraryView">
                        <attr name="fullscreenBackgroundColor" format="color" />
                        <attr name="fullscreenTextColor" format="color" />
                    </declare-styleable>
                </resources>
                """.trimIndent(),
            )
            AgpTestFixture.write(
                context.projectDir,
                "library/src/main/java/fixture/lib/LibraryView.java",
                """
                package fixture.lib;
                import android.content.Context;
                import android.content.res.TypedArray;
                import android.util.AttributeSet;
                import android.view.View;
                public class LibraryView extends View {
                    public int bg;
                    public LibraryView(Context c, AttributeSet a) {
                        super(c, a);
                        TypedArray t = c.obtainStyledAttributes(a, R.styleable.LibraryView);
                        bg = t.getColor(R.styleable.LibraryView_fullscreenBackgroundColor, 0);
                        t.recycle();
                    }
                }
                """.trimIndent(),
            )
            AgpTestFixture.write(
                context.projectDir,
                "library/src/main/res/layout/styleable.xml",
                """
                <fixture.lib.LibraryView xmlns:android="http://schemas.android.com/apk/res/android"
                    xmlns:app="http://schemas.android.com/apk/res-auto"
                    android:layout_width="match_parent" android:layout_height="match_parent"
                    app:fullscreenBackgroundColor="#FF0000" />
                """.trimIndent(),
            )

            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(":library:assembleRelease"),
                ),
                config,
            )
            assertEquals(TaskOutcome.SUCCESS, result.task(":library:assembleRelease")?.outcome)

            // library 通道不改资源名：整条读取链（values.xml 声明 / layout 用法 / R.txt / 字节码）
            // 必须全部停留在原名，任何"只改了一半"都说明这里出现了部分改名。
            val aar = File(context.projectDir, "library/build/outputs/aar/library-release.aar")
            java.util.zip.ZipFile(aar).use { zip ->
                val values = zip.entries().asSequence()
                    .filter { it.name.startsWith("res/values") && it.name.endsWith(".xml") }
                    .joinToString("\n") { entry ->
                        zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    }
                assertTrue("declare-styleable must keep its original name", values.contains("name=\"LibraryView\""))
                assertTrue("attr declaration must keep its original name", values.contains("name=\"fullscreenBackgroundColor\""))
                val layout = zip.getInputStream(zip.getEntry("res/layout/styleable.xml"))
                    .use { it.readBytes().toString(Charsets.UTF_8) }
                assertTrue("layout attr usage must keep its original name", layout.contains("app:fullscreenBackgroundColor="))
                val rTxt = zip.getInputStream(zip.getEntry("R.txt")).use { it.readBytes().toString(Charsets.UTF_8) }
                assertTrue("R.txt must keep the styleable entry", rTxt.contains("styleable LibraryView "))
                assertTrue(
                    "R.txt must keep the composite styleable entry",
                    rTxt.contains("styleable LibraryView_fullscreenBackgroundColor "),
                )
            }
            // 代码读取：LibraryView 字节码里对 R$styleable 的字段引用必须仍是原名
            val classesJar = File(context.projectDir, "library-styleable-classes.jar")
            java.util.zip.ZipFile(aar).use { zip ->
                zip.getInputStream(zip.getEntry("classes.jar")).use { input ->
                    classesJar.outputStream().use { input.copyTo(it) }
                }
            }
            val fieldRefs = mutableListOf<Pair<String, String>>()
            java.util.jar.JarFile(classesJar).use { jar ->
                val bytes = jar.getInputStream(jar.getJarEntry("fixture/lib/LibraryView.class")).use { it.readBytes() }
                org.objectweb.asm.ClassReader(bytes).accept(
                    object : org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        override fun visitMethod(
                            access: Int,
                            name: String?,
                            descriptor: String?,
                            signature: String?,
                            exceptions: Array<out String?>?,
                        ): org.objectweb.asm.MethodVisitor =
                            object : org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                                override fun visitFieldInsn(
                                    opcode: Int,
                                    owner: String?,
                                    fieldName: String?,
                                    descriptor: String?,
                                ) {
                                    if (owner?.contains("R\$styleable") == true) {
                                        fieldRefs += owner to fieldName.orEmpty()
                                    }
                                }
                            }
                    },
                    0,
                )
            }
            assertTrue(
                "LibraryView must reference the original R.styleable fields: $fieldRefs",
                fieldRefs.any { it.second == "LibraryView_fullscreenBackgroundColor" },
            )
            assertTrue(
                "LibraryView must reference the original styleable array field",
                fieldRefs.any { it.second == "LibraryView" },
            )
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    /**
     * SDK 整包模式：把 library 与它依赖的 resources 合并成一个自包含 AAR，
     * 合并后资源名混淆重新变得安全（引用都在同一个包里），且不再残留依赖模块的资源原名。
     */
    @Test
    fun smoke_librarySdkPackageMergesEmbeddedModule() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            val root = context.projectDir
            val compileSdk = AgpTestFixture.maxCompileSdkForAgp(config.agpVersion)

            File(root, "settings.gradle").writeText(
                File(root, "settings.gradle").readText()
                    .replace("include ':app', ':library'", "include ':app', ':library', ':resources'"),
            )

            AgpTestFixture.write(
                root,
                "resources/build.gradle",
                """
                plugins {
                    id 'com.android.library'
                    id 'io.github.amsonix.molt'
                }
                android {
                    namespace 'fixture.res'
                    compileSdk $compileSdk
                    defaultConfig { minSdk 24 }
                    buildTypes { release { minifyEnabled false } }
                }
                molt {
                    seed.set(7)
                }
                """.trimIndent(),
            )
            AgpTestFixture.write(
                root,
                "resources/src/main/AndroidManifest.xml",
                """<manifest xmlns:android="http://schemas.android.com/apk/res/android" />""",
            )
            AgpTestFixture.write(
                root,
                "resources/src/main/res/values/colors.xml",
                """<resources><color name="dep_color">#2E79B8</color></resources>""",
            )

            File(root, "library/build.gradle").writeText(
                """
                plugins {
                    id 'com.android.library'
                    id 'io.github.amsonix.molt'
                }
                android {
                    namespace 'fixture.lib'
                    compileSdk $compileSdk
                    defaultConfig { minSdk 23 }
                    buildTypes { release { minifyEnabled false } }
                }
                dependencies {
                    implementation project(':resources')
                }
                molt {
                    seed.set(7)
                    sdkPackage {
                        enabled.set(true)
                        embed = [':resources']
                        version.set('1.0.0')
                    }
                }
                """.trimIndent(),
            )
            AgpTestFixture.write(
                root,
                "library/src/main/AndroidManifest.xml",
                """<manifest xmlns:android="http://schemas.android.com/apk/res/android" />""",
            )
            AgpTestFixture.write(
                root,
                "library/src/main/res/layout/sdk_screen.xml",
                """
                <FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
                    android:layout_width="match_parent"
                    android:layout_height="match_parent"
                    android:background="@color/dep_color" />
                """.trimIndent(),
            )
            AgpTestFixture.write(
                root,
                "library/src/main/res/values/strings.xml",
                """<resources><string name="lib_title">Lib</string></resources>""",
            )

            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(":library:moltSdkPackageRelease"),
                ),
                config,
            )
            assertEquals(TaskOutcome.SUCCESS, result.task(":library:moltSdkPackageRelease")?.outcome)

            val outDir = File(root, "library/build/molt-sdk/release")
            val aar = File(outDir, "library-1.0.0.aar")
            assertTrue("sdk package AAR missing: $aar", aar.isFile)
            assertTrue("混淆后的自检必须通过", File(outDir, "self-check-after-rename.txt").readText().contains("ok"))

            java.util.zip.ZipFile(aar).use { zip ->
                val rTxt = zip.getInputStream(zip.getEntry("R.txt")).use {
                    it.readBytes().toString(Charsets.UTF_8)
                }
                assertFalse("依赖模块的资源名必须被混淆", rTxt.contains("color dep_color"))
                assertFalse("本模块的资源名必须被混淆", rTxt.contains("string lib_title"))
                assertTrue("混淆后的资源仍在", rTxt.lines().any { it.startsWith("int color ") })
                val layoutEntry = zip.entries().asSequence()
                    .first { it.name.startsWith("res/layout/") && it.name.endsWith(".xml") }
                val layout = zip.getInputStream(layoutEntry).use { it.readBytes().toString(Charsets.UTF_8) }
                assertFalse("layout 里不得残留依赖资源原名", layout.contains("@color/dep_color"))
                assertTrue("layout 引用必须指向混淆后的 color", layout.contains("@color/"))
                assertNull(
                    "mapping 不允许进入 AAR",
                    zip.entries().asSequence().firstOrNull { it.name.startsWith("META-INF/molt/") },
                )
            }
            assertTrue("资源映射只落在 build 输出", File(outDir, "resource-mapping.txt").isFile)
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    /** renameXmlFiles 必须是替换式：AAR 里只留改名后的 layout，不保留原文件副本。 */
    @Test
    fun smoke_libraryRenameXmlFilesRemovesOriginalEntry() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            AgpTestFixture.write(
                context.projectDir,
                "library/build.gradle",
                """
                plugins {
                    id 'com.android.library'
                    id 'io.github.amsonix.molt'
                }
                android {
                    namespace 'fixture.lib'
                    compileSdk ${AgpTestFixture.maxCompileSdkForAgp(config.agpVersion)}
                    defaultConfig { minSdk 23 }
                    buildTypes { release { minifyEnabled false } }
                }
                molt {
                    seed.set(7)
                    resourceObfuscate.renameXmlFiles.set(true)
                }
                """.trimIndent(),
            )
            AgpTestFixture.write(
                context.projectDir,
                "library/src/main/res/layout/library_overlay.xml",
                """<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android" />""",
            )

            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(":library:assembleRelease"),
                ),
                config,
            )
            assertEquals(TaskOutcome.SUCCESS, result.task(":library:assembleRelease")?.outcome)

            val renameReport = File(context.projectDir, "library/build/shell-obfuscate/release/xml-rename.txt")
            assertTrue("xml rename report missing", renameReport.isFile)
            val target = renameReport.readLines().first { it.startsWith("layout/") }
                .substringAfter("->").trim()
            val aar = File(context.projectDir, "library/build/outputs/aar/library-release.aar")
            java.util.zip.ZipFile(aar).use { zip ->
                assertNull(
                    "AAR must not contain the original layout",
                    zip.getEntry("res/layout/library_overlay.xml"),
                )
                assertNotNull(
                    "AAR must contain the renamed layout",
                    zip.getEntry("res/layout/$target.xml"),
                )
                val rTxt = zip.getInputStream(zip.getEntry("R.txt")).use { it.readBytes().toString(Charsets.UTF_8) }
                assertFalse("R.txt must not contain the original layout name", rTxt.contains("layout library_overlay "))
            }
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    /** app 产物期已做资源名混淆时，不应再生成编译期改名副本（避免资源重复）。 */
    @Test
    fun smoke_appSkipsCompileTimeRenameWhenArscObfuscationEnabled() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            val appGradle = File(context.projectDir, "app/build.gradle")
            appGradle.writeText(
                appGradle.readText()
                    .replace("bundleResourceObfuscate.enabled.set(false)", "bundleResourceObfuscate.enabled.set(true)")
                    .replace("bundleResourceObfuscate.obfuscateApk.set(false)", "bundleResourceObfuscate.obfuscateApk.set(true)")
                    .replace("resourceObfuscate.renameXmlFiles.set(false)", "resourceObfuscate.renameXmlFiles.set(true)") +
                "\n\nmolt { allowUnsignedOutput.set(true) }\n",
            )

            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(":app:assembleGoogleRelease"),
                ),
                config,
            )
            assertEquals(TaskOutcome.SUCCESS, result.task(":app:assembleGoogleRelease")?.outcome)
            val renameReport = File(context.projectDir, "build/shell-obfuscate/googleRelease/xml-rename.txt")
            assertFalse(
                "compile-time rename should be skipped when artifact arsc obfuscation is enabled",
                renameReport.isFile,
            )
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    /** AAR transform 标记 @CacheableTask 后，第二次同参数构建应命中 UP-TO-DATE 或 FROM-CACHE。 */
    @Test
    fun smoke_libraryAarTransformIsCacheable() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            val libraryGradle = File(context.projectDir, "library/build.gradle")
            libraryGradle.writeText(
                """
                plugins {
                    id 'com.android.library'
                    id 'io.github.amsonix.molt'
                }
                android {
                    namespace 'fixture.lib'
                    compileSdk ${AgpTestFixture.maxCompileSdkForAgp(config.agpVersion)}
                    defaultConfig { minSdk 23 }
                    buildTypes { release { minifyEnabled false } }
                }
                molt { seed.set(7) }
                """.trimIndent(),
            )
            val args = arrayOf(
                ":library:assembleRelease",
                "--build-cache",
                "--stacktrace",
                "--console=plain",
            )
            val first = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(*args, "--rerun-tasks"),
                config,
            )
            assertEquals(TaskOutcome.SUCCESS, first.task(":library:assembleRelease")?.outcome)
            assertEquals(
                TaskOutcome.SUCCESS,
                first.task(":library:moltObfuscateTransformAarRelease")?.outcome,
            )

            val second = AgpTestFixture.build(AgpTestFixture.createRunner(context).withArguments(*args), config)
            val outcome = second.task(":library:moltObfuscateTransformAarRelease")?.outcome
            assertTrue(
                "AAR transform should be incremental/cached, was $outcome",
                outcome == TaskOutcome.UP_TO_DATE || outcome == TaskOutcome.FROM_CACHE,
            )
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    /**
     * 实测：app 构建走 library 的 jar 产物（bundleLibRuntimeToJar / createFullJar），
     * 不产出最终 AAR，因此 library 的 AAR transform 不进入 app 产物图；
     * 但 library 的编译期任务（junk / 资源 overlay / descriptor）会执行。
     */
    @Test
    fun smoke_appBuildDoesNotTriggerLibraryAarTransform() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            File(context.projectDir, "app/build.gradle").appendText("\nmolt { allowUnsignedOutput.set(true) }\n")
            AgpTestFixture.write(
                context.projectDir,
                "library/build.gradle",
                """
                plugins {
                    id 'com.android.library'
                    id 'io.github.amsonix.molt'
                }
                android {
                    namespace 'fixture.lib'
                    compileSdk ${AgpTestFixture.maxCompileSdkForAgp(config.agpVersion)}
                    defaultConfig { minSdk 23 }
                    buildTypes { release { minifyEnabled false } }
                }
                molt { seed.set(7) }
                """.trimIndent(),
            )
            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(":app:assembleGoogleRelease"),
                ),
                config,
            )
            val bundleResult = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(":app:bundleGoogleRelease"),
                ),
                config,
            )
            val report = buildString {
                appendLine("=== assemble ===")
                result.tasks.filter { it.path.contains(":library:") }.forEach {
                    appendLine("${it.path}=${it.outcome}")
                }
                appendLine("=== bundle ===")
                bundleResult.tasks.filter { it.path.contains(":library:") }.forEach {
                    appendLine("${it.path}=${it.outcome}")
                }
            }
            File(System.getProperty("user.dir"), "build/probe-library-aar.txt").apply {
                parentFile.mkdirs()
                writeText(report)
            }
            assertEquals(TaskOutcome.SUCCESS, result.task(":app:assembleGoogleRelease")?.outcome)
            assertEquals(TaskOutcome.SUCCESS, bundleResult.task(":app:bundleGoogleRelease")?.outcome)
            // 实测：app 构建走 library 的 jar 产物，不触发 AAR 变换
            assertEquals(null, result.task(":library:moltObfuscateTransformAarRelease"))
            assertEquals(null, bundleResult.task(":library:moltObfuscateTransformAarRelease"))
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    @Test
    fun smoke_assembleReleaseApkTransformAgainstConfiguredAgp() {
        assumeE2eEnabled()
        runApkTransformProbe(enableRename = false)
    }

    @Test
    fun smoke_assembleReleaseApkTransformWithRenameAgainstConfiguredAgp() {
        assumeE2eEnabled()
        runApkTransformProbe(enableRename = true)
    }

    @Test
    fun smoke_bundleReleaseAabTransformAgainstConfiguredAgp() {
        assumeE2eEnabled()
        runAabTransformProbe(enableRename = false)
    }

    @Test
    fun smoke_bundleReleaseAabTransformWithRenameAgainstConfiguredAgp() {
        assumeE2eEnabled()
        runAabTransformProbe(enableRename = true)
    }

    private fun assumeE2eEnabled() {
        assumeTrue(
            "Set RUN_SHELL_TRANSFORM_E2E=1 for transform E2E probes",
            AgpTestFixture.transformE2eEnabled(),
        )
    }

    private fun runApkTransformProbe(enableRename: Boolean) {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            AgpTestFixture.configureApkTransformFixture(context.projectDir, enableRename)

            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(
                        ":app:assembleGoogleRelease",
                        *(if (enableRename) arrayOf(AgpTestFixture.CRASHLYTICS_ASSERT_AFTER_MERGE) else emptyArray()),
                    ),
                ),
                config,
            )

            assertEquals(
                TaskOutcome.SUCCESS,
                result.task(":app:assembleGoogleRelease")?.outcome,
            )
            val apk = AgpTestFixture.findReleaseApk(context.projectDir, config.agpVersion)
            assertTrue(
                "APK missing under app/build (AGP ${config.agpVersion}); " +
                    AgpTestFixture.describeApkSearchPaths(context.projectDir, config.agpVersion),
                apk != null,
            )
            assertEquals(
                TaskOutcome.SUCCESS,
                result.task(":app:moltObfuscateTransformApkGoogleRelease")?.outcome,
            )
            if (enableRename) {
                assertEquals(
                    TaskOutcome.SUCCESS,
                    result.task(":app:moltObfuscateMergeMappingGoogleRelease")?.outcome,
                )
                val shellMapping = File(
                    context.projectDir,
                    "app/build/outputs/mapping/googleRelease/shell-obfuscate-mapping.txt",
                )
                assertTrue("merged mapping should exist after rename", shellMapping.isFile)
                assertEquals(
                    TaskOutcome.SUCCESS,
                    result.task(AgpTestFixture.CRASHLYTICS_ASSERT_AFTER_MERGE)?.outcome,
                )
            }
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    private fun runAabTransformProbe(enableRename: Boolean) {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            AgpTestFixture.configureAabTransformFixture(context.projectDir, enableRename)

            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(
                        ":app:bundleGoogleRelease",
                        *(if (enableRename) arrayOf(AgpTestFixture.CRASHLYTICS_ASSERT_AFTER_MERGE) else emptyArray()),
                    ),
                ),
                config,
            )

            val aab = AgpTestFixture.findReleaseAab(context.projectDir, config.agpVersion)
            assertTrue(
                "AAB missing under app/build (AGP ${config.agpVersion}); " +
                    AgpTestFixture.describeAabSearchPaths(context.projectDir, config.agpVersion),
                aab != null,
            )
            assertEquals(
                TaskOutcome.SUCCESS,
                result.task(":app:moltObfuscateTransformBundleGoogleRelease")?.outcome,
            )
            if (enableRename) {
                assertEquals(
                    TaskOutcome.SUCCESS,
                    result.task(":app:moltObfuscateMergeMappingGoogleRelease")?.outcome,
                )
                assertEquals(
                    TaskOutcome.SUCCESS,
                    result.task(AgpTestFixture.CRASHLYTICS_ASSERT_AFTER_MERGE)?.outcome,
                )
            }
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }
}
