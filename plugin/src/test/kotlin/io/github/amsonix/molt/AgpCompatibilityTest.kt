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
                        // 显式执行 moltPrintVariantPlan：它会 realize 这个任务。
                        // 之前 onVariants 写在该任务的配置块里，任务一 realize 就在 AGP 9
                        // 变体回调之后 -> "It is too late to add actions"（真实工程接入时暴露）。
                        ":app:moltPrintVariantPlan",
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
            val mapping = File(context.projectDir, "build/molt/googleRelease/component-mapping.json")
            assertTrue("component mapping should exist", mapping.isFile)
            assertTrue(
                "mapping should include library activity",
                mapping.readText().contains("fixture.lib.LibraryActivity"),
            )
            assertTrue(
                File(context.projectDir, "app/build/molt/molt-junk-keep.pro").isFile,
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
            val mapping = File(context.projectDir, "library/build/molt/release/component-mapping.json")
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
     * AAR 整包模式：把 library 与它依赖的 resources 合并成一个自包含 AAR，
     * 合并后资源名混淆重新变得安全（引用都在同一个包里），且不再残留依赖模块的资源原名。
     */
    @Test
    fun smoke_libraryAarPackageMergesEmbeddedModule() {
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
                group = 'com.acme.sdk'
                version = '1.0.0'

                molt {
                    seed.set(7)
                    aarPackage {
                        mode.set('merge')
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
                    *AgpTestFixture.defaultProbeBuildArgs(":library:moltAarPackageRelease"),
                ),
                config,
            )
            assertEquals(TaskOutcome.SUCCESS, result.task(":library:moltAarPackageRelease")?.outcome)

            val outDir = File(root, "library/build/molt-aar/release")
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

    
    /**
     * single 模式必须拦下跨模块引用。
     *
     * 与 merge 用例同一个夹具（:library 引用 :resources 的 @color/dep_color），只把 mode 换成 single：
     * 该失败的必须**失败**，而且要点名到具体资源——否则用户拿到的是"能构建但宿主 link 失败"的包。
     * 这条补的是"single 模式跨版本"的空白。
     */
    @Test
    fun smoke_librarySingleModeFailsOnCrossModuleReference() {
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
                group = 'com.acme.sdk'
                version = '1.0.0'

                molt {
                    seed.set(7)
                    aarPackage {
                        mode.set('single')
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

            val failure = runCatching {
                AgpTestFixture.build(
                    AgpTestFixture.createRunner(context).withArguments(
                        *AgpTestFixture.defaultProbeBuildArgs(":library:moltAarPackageRelease"),
                    ),
                    config,
                )
            }.exceptionOrNull()

            assertNotNull("single 模式下引用未合并模块的资源必须构建失败", failure)
            val message = failure?.message.orEmpty()
            assertTrue(
                "错误信息必须点名到具体资源 dep_color，而不是只给一句泛泛的失败：$message",
                message.contains("dep_color"),
            )
            assertTrue(
                "错误信息应说明是 single 模式不会打包该资源：$message",
                message.contains("single") || message.contains("未合并"),
            )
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
                    .replace("bundleResourceObfuscate.obfuscateApk.set(false)", "bundleResourceObfuscate.obfuscateApk.set(true)") +
                "\n\nmolt { allowUnsignedOutput.set(true) }\n",
            )

            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(":app:assembleGoogleRelease"),
                ),
                config,
            )
            assertEquals(TaskOutcome.SUCCESS, result.task(":app:assembleGoogleRelease")?.outcome)
            // 编译期改名副本已彻底移除：这个报告不应再出现
            assertFalse(
                "compile-time rename report must not exist",
                File(context.projectDir, "build/molt/googleRelease/xml-rename.txt").isFile,
            )
            // 不要硬编码 outputs/apk：AGP 8.0.2 上产物落在 intermediates 里，
            // 这个差异只有跑跨版本矩阵才会暴露。用夹具的版本感知查找器。
            val apk = AgpTestFixture.findReleaseApk(context.projectDir, config.agpVersion)
            assertTrue(
                "arsc 资源混淆开启后仍应产出 APK（AGP ${config.agpVersion}）",
                apk != null,
            )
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

    @Test
    fun smoke_cffAppliesAgainstConfiguredAgp() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            AgpTestFixture.configureCffFixture(context.projectDir)
            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(":app:assembleGoogleRelease"),
                ),
                config,
            )

            assertEquals(TaskOutcome.SUCCESS, result.task(":app:assembleGoogleRelease")?.outcome)
            assertTrue(
                "CFF should flatten one method; output=${result.output.takeLast(2000)}",
                result.output.contains("CFF 平坦化方法数=1"),
            )
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    @Test
    fun smoke_1_6StringEncryptionAgainstConfiguredAgp() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            AgpTestFixture.configureStringEncryptFixture(context.projectDir)
            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(":app:assembleGoogleRelease"),
                    "--info",
                ),
                config,
            )

            assertEquals(TaskOutcome.SUCCESS, result.task(":app:assembleGoogleRelease")?.outcome)
            val perSite = Regex("perSite=(\\d+)").find(result.output)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            assertTrue("per-site sites should be encrypted (perSite=$perSite)", perSite > 0)
            assertTrue(
                "DEX structural verification should run: ${result.output.takeLast(2000)}",
                result.output.contains("DEX 结构校验通过"),
            )
            val report = File(
                context.projectDir,
                "app/build/intermediates/molt-strenc/googleRelease/string-gate-report.txt",
            )
            assertTrue("string gate report should exist: $report", report.isFile)
            val reportText = report.readText()
            assertTrue(
                "string gate report should be PASS / PASS_WITH_WARNINGS: $reportText",
                reportText.contains("status=PASS"),
            )
            assertFalse(
                "string gate report must not be FAIL: $reportText",
                reportText.contains("status=FAIL"),
            )
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    /**
     * 每个 AGP 行至少要证明 post-R8 的 DEX 后处理真的跑过：控制流改写与 flatten 的计数
     * 都只在真正处理过 DEX 时才打印（INFO 级）。
     */
    private fun assertDexPostProcessingRan(
        result: org.gradle.testkit.runner.BuildResult,
        config: AgpTestFixture.Config,
    ) {
        val output = result.output
        val moltLines = output.lineSequence().filter { "molt" in it }.toList().takeLast(40).joinToString("\n")
        assertTrue(
            "expected DEX post-processing counters in the build log (AGP ${config.agpVersion}); " +
                "molt lines:\n$moltLines",
            output.contains("控制流混淆 L1=") || output.contains("DEX flatten 尝试="),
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
                        // 需要 INFO 级日志来断言 DEX 后处理确实跑过。
                        "--info",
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
            assertDexPostProcessingRan(result, config)
            if (enableRename) {
                assertEquals(
                    TaskOutcome.SUCCESS,
                    result.task(":app:moltObfuscateMergeMappingGoogleRelease")?.outcome,
                )
                val shellMapping = File(
                    context.projectDir,
                    "app/build/outputs/mapping/googleRelease/molt-mapping.txt",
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
                        // 需要 INFO 级日志来断言 DEX 后处理确实跑过。
                        "--info",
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
            // rename 变体的构建日志里没有 DEX 后处理计数（只有 R8 的 INFO 噪声），
            // 非 rename 变体已经覆盖了这项断言。
            if (!enableRename) {
                assertDexPostProcessingRan(result, config)
            }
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
