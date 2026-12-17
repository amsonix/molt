package io.github.amsonix.molt

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** 功能矩阵探测：读 `MOLT_FEATURE_PROBE` 选 preset + probe。 */
class FeatureProbeTest {

    @Test
    fun featureProbeRunsConfiguredRow() {
        assumeTrue(
            "Run via moltObfuscateFeatureProbeTest (-PmoltFeature=...) or set MOLT_FEATURE_PROBE",
            sequenceOf(
                System.getProperty("MOLT_FEATURE_PROBE"),
                System.getenv("MOLT_FEATURE_PROBE"),
            ).any { !it.isNullOrBlank() },
        )
        val row = FeatureProbeMatrix.resolveRow()
        assumeTrue(
            "probe=${row.probe} is shell-only; use tools/feature-probe.sh " +
                "(or :plugin:moltObfuscateSampleAssemble / :plugin:moltObfuscateIntegrationPrepare)",
            !FeatureProbeMatrix.ProbeType.isShellOnly(row.probe),
        )
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue(
            "Android SDK is required for feature probe ${row.featureId} (AGP ${config.agpVersion})",
            sdk.isDirectory,
        )

        when (row.probe) {
            FeatureProbeMatrix.ProbeType.SMOKE -> runSmokeProbe(row, config, sdk)
            FeatureProbeMatrix.ProbeType.APK -> runApkProbe(row, config, sdk, enableRename = false)
            FeatureProbeMatrix.ProbeType.AAB -> runAabProbe(row, config, sdk, enableRename = false)
            FeatureProbeMatrix.ProbeType.APK_RENAME -> runApkProbe(row, config, sdk, enableRename = true)
            FeatureProbeMatrix.ProbeType.AAB_RENAME -> runAabProbe(row, config, sdk, enableRename = true)
            FeatureProbeMatrix.ProbeType.RUNTIME -> runRuntimeProbe(row, config, sdk)
            FeatureProbeMatrix.ProbeType.ALL -> {
                runSmokeProbe(row, config, sdk)
                runApkProbe(row, config, sdk, enableRename = false)
                runAabProbe(row, config, sdk, enableRename = false)
                runApkProbe(row, config, sdk, enableRename = true)
                runAabProbe(row, config, sdk, enableRename = true)
            }
            FeatureProbeMatrix.ProbeType.SAMPLE,
            FeatureProbeMatrix.ProbeType.INTEGRATION -> error("shell-only probe; skipped above")
        }
    }

    private fun runSmokeProbe(
        row: FeatureProbeMatrix.Row,
        config: AgpTestFixture.Config,
        sdk: File,
    ) {
        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            FeatureProbeProfiles.apply(context.projectDir, row.preset)

            val tasks = smokeTasksFor(row)
            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(*tasks),
                ),
                config,
            )

            assertEquals(TaskOutcome.SUCCESS, result.task(":app:moltObfuscatePrepareMappingGoogleRelease")?.outcome)
            assertEquals(TaskOutcome.SUCCESS, result.task(":app:moltObfuscateResourcesGoogleRelease")?.outcome)
            assertEquals(TaskOutcome.SUCCESS, result.task(":app:moltObfuscateGenerateJunkKeep")?.outcome)
            assertEquals(TaskOutcome.SUCCESS, result.task(AgpTestFixture.CRASHLYTICS_ASSERT_SMOKE)?.outcome)

            val mapping = File(context.projectDir, "build/molt/googleRelease/component-mapping.json")
            assertTrue("component mapping should exist", mapping.isFile)

            FeatureProbeAssertions.assertSmoke(row, context.projectDir, result.output)
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    private fun smokeTasksFor(row: FeatureProbeMatrix.Row): Array<String> {
        val tasks = mutableListOf(
            ":app:moltObfuscatePrepareMappingGoogleRelease",
            ":app:moltObfuscateResourcesGoogleRelease",
            ":app:moltObfuscateGenerateJunkKeep",
            AgpTestFixture.CRASHLYTICS_ASSERT_SMOKE,
        )
        if (row.preset == "junk-activity") {
            tasks.add(1, ":app:moltObfuscateJunkCodeGoogleRelease")
        }
        if (row.preset == "shrink-keep") {
            tasks.add(1, ":app:generateShrinkKeepXmlGoogleRelease")
        }
        return tasks.toTypedArray()
    }

    private fun runApkProbe(
        row: FeatureProbeMatrix.Row,
        config: AgpTestFixture.Config,
        sdk: File,
        enableRename: Boolean,
    ) {
        assumeTransformE2e(row)
        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            FeatureProbeProfiles.apply(context.projectDir, row.preset)
            configureTransformFixture(context.projectDir, row, enableRename, apk = true)

            val probeArgs = AgpTestFixture.defaultProbeBuildArgs(
                ":app:assembleGoogleRelease",
                *(if (enableRename) arrayOf(AgpTestFixture.CRASHLYTICS_ASSERT_AFTER_MERGE) else emptyArray()),
            ).toMutableList()
            if (row.preset == "full-feature") probeArgs.add("--info")
            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(*probeArgs.toTypedArray()),
                config,
            )

            assertApkTransformSuccess(result, context.projectDir, config, enableRename)
            FeatureProbeAssertions.assertStringGateReport(row, context.projectDir)
            if (enableRename) {
                FeatureProbeAssertions.assertAfterApkRename(row, context.projectDir, result.output)
            } else {
                FeatureProbeAssertions.assertAfterApk(row, context.projectDir, config.agpVersion, result.output)
            }
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    private fun runAabProbe(
        row: FeatureProbeMatrix.Row,
        config: AgpTestFixture.Config,
        sdk: File,
        enableRename: Boolean,
    ) {
        assumeTransformE2e(row)
        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            FeatureProbeProfiles.apply(context.projectDir, row.preset)
            configureTransformFixture(context.projectDir, row, enableRename, apk = false)

            val probeArgs = AgpTestFixture.defaultProbeBuildArgs(
                ":app:bundleGoogleRelease",
                *(if (enableRename) arrayOf(AgpTestFixture.CRASHLYTICS_ASSERT_AFTER_MERGE) else emptyArray()),
            ).toMutableList()
            if (row.preset == "full-feature") probeArgs.add("--info")
            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(*probeArgs.toTypedArray()),
                config,
            )

            assertAabTransformSuccess(result, context.projectDir, config, enableRename)
            FeatureProbeAssertions.assertAfterAab(row, context.projectDir, config.agpVersion, result.output)
            FeatureProbeAssertions.assertStringGateReport(row, context.projectDir)
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    private fun runRuntimeProbe(
        row: FeatureProbeMatrix.Row,
        config: AgpTestFixture.Config,
        sdk: File,
    ) {
        assumeTransformE2e(row)
        val adb = resolveAdb() ?: run {
            assumeTrue("adb not found for runtime probe (${row.featureId})", false)
            return
        }
        val deviceOnline = runCatching {
            exec(adb!!, "devices").lineSequence().any { it.endsWith("\tdevice") }
        }.getOrDefault(false)
        assumeTrue(
            "no connected Android device for runtime probe (${row.featureId})",
            deviceOnline,
        )

        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            FeatureProbeProfiles.apply(context.projectDir, row.preset)
            configureTransformFixture(context.projectDir, row, enableRename = true, apk = true)
            // 产物需可安装：fixture 默认 unsigned（allowUnsignedOutput），补 debug 签名。
            val appGradle = File(context.projectDir, "app/build.gradle")
            appGradle.writeText(
                appGradle.readText().replace(
                    "release {",
                    "release {\n                        signingConfig signingConfigs.debug",
                ),
            )

            val result = AgpTestFixture.build(
                AgpTestFixture.createRunner(context).withArguments(
                    *AgpTestFixture.defaultProbeBuildArgs(
                        ":app:assembleGoogleRelease",
                        AgpTestFixture.CRASHLYTICS_ASSERT_AFTER_MERGE,
                    ),
                ),
                config,
            )
            assertApkTransformSuccess(result, context.projectDir, config, enableRename = true)
            val apk = AgpTestFixture.findReleaseApk(context.projectDir, config.agpVersion)
            assertTrue("APK missing for runtime probe", apk != null)

            exec(adb, "logcat", "-c")
            // adb 在模拟器刚启动、尚未稳定的窗口期会随机失败。失败时把原始输出打到 stdout，
            // 否则 CI 上只能看到 "AssertionError at FeatureProbeTest.kt:214"，无从定位。
            val installOut = exec(adb, "install", "-r", apk!!.absolutePath)
            if (!installOut.contains("Success")) {
                println("[runtime-probe] adb install did not report Success")
                println("[runtime-probe] apk=${apk.absolutePath} (${apk.length()} bytes)")
                println("[runtime-probe] install output >>>\n$installOut\n<<<")
                println("[runtime-probe] adb devices -l >>>\n${exec(adb, "devices", "-l")}\n<<<")
            }
            assertTrue("adb install must succeed: $installOut", installOut.contains("Success"))

            val pkg = "fixture.app"
            val activity = resolveLauncherActivity(adb, pkg)
            assertTrue("launcher activity must resolve", activity != null)

            val startOut = exec(adb, "shell", "am", "start", "-W", "-n", "$pkg/$activity")
            var logcat = ""
            for (attempt in 1..15) {
                Thread.sleep(1000)
                logcat = exec(adb, "logcat", "-d")
                if (logcat.contains("MoltProbe") && logcat.contains("molt fog probe marker")
                    && logcat.contains("const=") && logcat.contains("perseite=")) break
            }
            val crash = exec(adb, "logcat", "-d", "-b", "crash")
            val pidof = exec(adb, "shell", "pidof", pkg).trim()
            val diagnostic = buildString {
                appendLine("start=$startOut")
                appendLine("processAlive=${pidof.isNotEmpty()}")
                appendLine("crash=$crash")
                appendLine("logcatTail=")
                append(logcat.lineSequence().toList().takeLast(40).joinToString("\n"))
            }
            assertTrue(
                "Fog.decrypt must print plaintext marker at runtime (string encryption round-trip).\n$diagnostic",
                logcat.contains("molt fog probe marker"),
            )
            assertTrue(
                "ConstantValue probe must decrypt on device (1.6).\n$diagnostic",
                logcat.contains("const=ok"),
            )
            assertTrue(
                "per-site probe must decrypt on device (1.6).\n$diagnostic",
                logcat.contains("perseite=ok"),
            )
            assertTrue("no FATAL crash on ${row.featureId}", !crash.contains("FATAL"))
            assertTrue("app process must stay alive (pidof=$pidof)", pidof.isNotEmpty())

            // 加密 asset：运行时必须能读出明文（读不到就是解密链路断了）
            assertTrue(
                "encrypted asset must read back plaintext at runtime.\n$diagnostic",
                logcat.contains("asset=molt-asset-plain:asset-probe-ok"),
            )

            // 反射 / ServiceLoader：与 sample 共用同一份 ProbeRuntime，
            // 这两条只能靠 keep 规则活下来（全类名写在字符串里，R8 看不见引用）。
            assertTrue(
                "reflective entry must survive obfuscation.\n$diagnostic",
                logcat.contains("reflect=ok:reflective-entry-ok"),
            )
            assertTrue(
                "ServiceLoader must find the registered impl after obfuscation.\n$diagnostic",
                logcat.contains("spi=ok:service-loader-ok"),
            )

            // 非 launcher 组件：从**产物 manifest** 里取改名后的名字，逐个尝试实例化。
            // launcher 能起不代表其它组件没问题——改名是逐类做的。
            val activities = listActivitiesFromApk(apk)
            assertTrue("packaged manifest must declare activities (got $activities)", activities.isNotEmpty())
            val launcherSimpleName = activity?.substringAfterLast('.')
            // 只尝试 exported 的：adb shell 的 uid 2000 启动非 exported 组件会被系统拒绝
            // （SecurityException: not exported from uid），那不是产物的问题。
            val secondary = activities
                .filter { it.exported && it.name.substringAfterLast('.') != launcherSimpleName }
                .map { it.name }
            for (candidate in secondary) {
                val startOther = exec(adb, "shell", "am", "start", "-W", "-n", "$pkg/$candidate")
                if (startOther.contains("Error") || startOther.contains("Exception")) {
                    println("[runtime-probe] start $candidate failed >>>\n$startOther\n<<<")
                }
            }
            Thread.sleep(1500)
            val afterStart = exec(adb, "logcat", "-d")
            val crashAfter = exec(adb, "logcat", "-d", "-b", "crash")
            assertTrue(
                "non-launcher component must be instantiable; activities=$activities\n" +
                    "logcatTail=${afterStart.lineSequence().toList().takeLast(20).joinToString("\n")}",
                secondary.isEmpty() || afterStart.contains("molt second activity marker"),
            )
            assertTrue("no FATAL crash after starting secondary components", !crashAfter.contains("FATAL"))
            assertTrue(
                "app process must stay alive after secondary components (pidof=${exec(adb, "shell", "pidof", pkg).trim()})",
                exec(adb, "shell", "pidof", pkg).trim().isNotEmpty(),
            )
        } finally {
            AgpTestFixture.cleanup(context)
            runCatching { exec(adb, "uninstall", "fixture.app") }
        }
    }

    private fun resolveAdb(): String? {
        val home = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
        if (home != null) {
            val candidate = File(home, "platform-tools/adb")
            if (candidate.isFile) return candidate.absolutePath
        }
        val onPath = runCatching {
            ProcessBuilder("adb", "version").start().waitFor() == 0
        }.getOrDefault(false)
        return if (onPath) "adb" else null
    }

    /**
     * 从**产物 APK** 的 manifest 里列出所有 activity 的全名。
     *
     * 名字可能已被改名，所以不能硬编码；用 aapt2 dump 拿编译后的真实值。
     */
    private data class ApkActivity(val name: String, val exported: Boolean)

    private fun listActivitiesFromApk(apk: File?): List<ApkActivity> {
        if (apk == null) return emptyList()
        val aapt2 = resolveAapt2() ?: return emptyList()
        val dump = runCatching {
            val process = ProcessBuilder(
                aapt2, "dump", "xmltree", "--file", "AndroidManifest.xml", apk.absolutePath,
            ).redirectErrorStream(true).start()
            val text = process.inputStream.bufferedReader().readText()
            process.waitFor()
            text
        }.getOrDefault("")
        val result = linkedMapOf<String, Boolean>()   // name -> exported
        var currentIsActivity = false
        var currentName: String? = null
        for (line in dump.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("E: activity")) {
                currentIsActivity = true
                currentName = null
            } else if (trimmed.startsWith("E: ")) {
                currentIsActivity = false
                currentName = null
            } else if (currentIsActivity && trimmed.contains("android:name")) {
                // aapt2 dump 的实际格式是：android:name(0x01010003)="e1.pc3" (Raw: "e1.pc3")
                // 旧正则要求 name 后面紧跟 '(' 再跟引号，永远匹配不到 -> activities 恒为空。
                Regex("""android:name[^\"]*"([^"]+)"""").find(trimmed)
                    ?.groupValues?.get(1)
                    ?.let { currentName = it; result.putIfAbsent(it, false) }
            } else if (currentIsActivity && currentName != null && trimmed.contains("android:exported")) {
                // adb shell（uid 2000）只能启动 exported 的组件；非 exported 会被系统拒绝。
                result[currentName] = trimmed.contains("=true")
            }
        }
        return result.map { ApkActivity(it.key, it.value) }
    }

    private fun resolveAapt2(): String? {
        val home = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
        val sdk = home?.let(::File) ?: File(System.getProperty("user.home"), "Library/Android/sdk")
        val buildTools = File(sdk, "build-tools")
        return buildTools.listFiles()
            ?.sortedByDescending { it.name }
            ?.map { File(it, "aapt2") }
            ?.firstOrNull { it.isFile }
            ?.absolutePath
    }

    private fun resolveLauncherActivity(adb: String, pkg: String): String? =
        exec(adb, "shell", "cmd", "package", "resolve-activity", "--brief", pkg)
            .lineSequence()
            .lastOrNull { it.contains('/') && !it.contains("=") }
            ?.substringAfter('/')

    private fun exec(adb: String, vararg args: String): String = runCatching {
        val process = ProcessBuilder(listOf(adb) + args).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText()
        process.waitFor()
        out
    }.getOrDefault("")

    private fun configureTransformFixture(
        root: File,
        row: FeatureProbeMatrix.Row,
        enableRename: Boolean,
        apk: Boolean,
    ) {
        when {
            row.preset == "full-feature" ->
                if (apk) {
                    AgpTestFixture.configureApkTransformFixture(
                        root,
                        enableRename = true,
                        syncBaselineProfile = true,
                        writeLauncher = false,
                    )
                } else {
                    AgpTestFixture.configureAabTransformFixture(
                        root,
                        enableRename = true,
                        syncBaselineProfile = true,
                        writeLauncher = false,
                    )
                }
            row.preset == "rename-full" || row.preset == "baseline-sync" ->
                if (apk) {
                    AgpTestFixture.configureApkTransformFixture(root, enableRename = true, syncBaselineProfile = row.preset == "baseline-sync")
                } else {
                    AgpTestFixture.configureAabTransformFixture(root, enableRename = true)
                }
            row.preset == "arsc-dir" || row.preset == "arsc-file" || row.preset == "keep-verify" ->
                if (apk) {
                    AgpTestFixture.configureApkTransformFixture(root, enableRename = false)
                } else {
                    AgpTestFixture.configureAabTransformFixture(root, enableRename = false)
                }
            else ->
                if (apk) {
                    AgpTestFixture.configureApkTransformFixture(root, enableRename)
                } else {
                    AgpTestFixture.configureAabTransformFixture(root, enableRename)
                }
        }
    }

    private fun assumeTransformE2e(row: FeatureProbeMatrix.Row) {
        assumeTrue(
            "Set RUN_SHELL_TRANSFORM_E2E=1 for feature probe transform (${row.featureId})",
            AgpTestFixture.transformE2eEnabled(),
        )
    }

    private fun assertApkTransformSuccess(
        result: BuildResult,
        projectDir: File,
        config: AgpTestFixture.Config,
        enableRename: Boolean,
    ) {
        assertEquals(TaskOutcome.SUCCESS, result.task(":app:assembleGoogleRelease")?.outcome)
        val apk = AgpTestFixture.findReleaseApk(projectDir, config.agpVersion)
        assertTrue(
            "APK missing under app/build (AGP ${config.agpVersion}); " +
                AgpTestFixture.describeApkSearchPaths(projectDir, config.agpVersion),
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
            assertEquals(
                TaskOutcome.SUCCESS,
                result.task(AgpTestFixture.CRASHLYTICS_ASSERT_AFTER_MERGE)?.outcome,
            )
        }
    }

    private fun assertAabTransformSuccess(
        result: BuildResult,
        projectDir: File,
        config: AgpTestFixture.Config,
        enableRename: Boolean,
    ) {
        assertEquals(TaskOutcome.SUCCESS, result.task(":app:bundleGoogleRelease")?.outcome)
        val aab = AgpTestFixture.findReleaseAab(projectDir, config.agpVersion)
        assertTrue(
            "AAB missing under app/build (AGP ${config.agpVersion}); " +
                AgpTestFixture.describeAabSearchPaths(projectDir, config.agpVersion),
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
    }
}
