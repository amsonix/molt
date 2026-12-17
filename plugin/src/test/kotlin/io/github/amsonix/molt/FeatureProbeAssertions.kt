package io.github.amsonix.molt
import io.github.amsonix.molt.internal.transform.StringEncryptor


import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.File
import java.util.zip.ZipFile

/** feature_id / preset 级额外断言（task SUCCESS 之外）。 */
object FeatureProbeAssertions {

    fun assertSmoke(row: FeatureProbeMatrix.Row, root: File, buildOutput: String) {
        when (row.featureId) {
            "F00-baseline" -> assertDefaultBaselineSmoke(root)
            "F01-overlay-rename" -> assertOverlayRenameSmoke(root, buildOutput)
            "F02-overlay-images" -> assertOverlayImagesSmoke(root)
            "F03-overlay-noise" -> assertOverlayNoiseSmoke(root)
            "F04-junk-activity" -> assertJunkActivitySmoke(root, buildOutput)
            "F14-variant-config" -> assertVariantConfigSmoke(root)
            "F15-shrink-keep" -> assertShrinkKeepSmoke(root, buildOutput)
        }
    }

    fun assertAfterApk(row: FeatureProbeMatrix.Row, root: File, agpVersion: String, buildOutput: String) {
        when (row.preset) {
            "arsc-dir", "arsc-file" -> assertArscMapping(root, row.preset)
            "keep-verify" -> assertKeepVerifyApk(root, agpVersion, buildOutput)
            "assets-encrypt" -> assertAssetsEncrypt(root)
            "dex-perturb" -> assertDexPerturbApk(root, buildOutput)
            "baseline-sync" -> if (row.featureId == "F13-baseline-sync") {
                assertBaselineSyncApk(root, agpVersion, buildOutput)
            }
        }
    }

    fun assertAfterAab(row: FeatureProbeMatrix.Row, root: File, agpVersion: String, buildOutput: String = "") {
        when (row.preset) {
            "keep-verify" -> assertKeepVerifyAab(root, agpVersion)
            "assets-encrypt" -> assertAssetsEncryptAab(root)
            "string-fog-assets" -> assertStringFogAssetsAab(root)
            "full-feature" -> assertFullFeature(root, agpVersion, buildOutput, bundle = true)
        }
    }

    fun assertAfterApkRename(row: FeatureProbeMatrix.Row, root: File, buildOutput: String) {
        if (row.featureId == "F13-baseline-sync") {
            assertBaselineSyncApk(root, row.agp, buildOutput)
        }
        if (row.featureId == "F16-string-fog-assets") {
            assertStringFogAssets(root)
        }
        if (row.preset == "full-feature") {
            assertFullFeature(root, row.agp, buildOutput, bundle = false)
        }
        val shellMapping = File(root, "app/build/outputs/mapping/googleRelease/molt-mapping.txt")
        assertTrue("merged mapping should exist after rename APK probe", shellMapping.isFile)
    }

    private fun assertDefaultBaselineSmoke(root: File) {
        val mapping = File(root, "build/molt/googleRelease/component-mapping.json").readText()
        assertTrue("mapping should include library activity", mapping.contains("fixture.lib.LibraryActivity"))

        val layoutFiles = overlayLayoutFileNames(root)
        assertTrue(
            "google flavor layout should be overlayed (found: $layoutFiles)",
            layoutFiles.contains("google.xml"),
        )
        assertTrue(
            "main layout should be overlayed (found: $layoutFiles)",
            layoutFiles.contains("base.xml"),
        )
        assertFalse(
            "samsung flavor layout should stay isolated from googleRelease (found: $layoutFiles)",
            layoutFiles.contains("samsung.xml"),
        )

        val junkKeep = File(root, "app/build/molt/molt-junk-keep.pro").readText()
        assertTrue("junk keep rules should target fixture package", junkKeep.contains("fixture.custom.junk.**"))
    }

    private fun assertOverlayRenameSmoke(root: File, buildOutput: String) {
        assertTrue(
            "autoDiscoverKeepXml should mention library keep.xml",
            buildOutput.contains("autoDiscoverKeepXml") &&
                buildOutput.contains("library/src/main/res/raw/keep.xml"),
        )
        val generatedResRoot = File(root, "app/build/generated/molt/googleRelease/res")
        val renameReport = File(root, "app/build/molt/googleRelease/xml-rename.txt")
        val layoutFiles = overlayLayoutFileNames(root)
        assertTrue(
            "resource overlay should emit layout files " +
                "(resRoot=${generatedResRoot.isDirectory}, " +
                "xml-rename=${renameReport.isFile}, renameReport=${renameReport.takeIf { it.isFile }?.readText()?.lineSequence()?.take(5)?.joinToString()}, " +
                "found=$layoutFiles)",
            layoutFiles.isNotEmpty(),
        )
        assertTrue(
            "kept layout should stay base.xml (found: $layoutFiles)",
            layoutFiles.contains("base.xml"),
        )
        // 编译期改名副本已移除；资源名混淆由产物期完成，这里只确认没有重复/改名副本
        assertFalse(
            "compile-time rename copies must not be generated (found: $layoutFiles)",
            layoutFiles.any { it != "base.xml" && it != "google.xml" && it != "samsung.xml" },
        )
        assertTrue("original flavor layout should remain", layoutFiles.contains("google.xml"))
    }

    /**
     * AGP 8.0 smoke 只跑 overlay 任务时，generated res 可能被 AGP 消费后不再保留；
     * 回退读取 incremental overlay cache 中各源目录产物。
     */
    private fun overlayLayoutFileNames(root: File, variant: String = "googleRelease"): List<String> {
        val generatedLayout = File(root, "app/build/generated/molt/$variant/res/layout")
        if (generatedLayout.isDirectory) {
            return generatedLayout.listFiles().orEmpty().filter { it.isFile }.map { it.name }
        }
        val cacheRoot = File(root, "app/build/molt/$variant/res-overlay-cache/dirs")
        if (!cacheRoot.isDirectory) return emptyList()
        return cacheRoot.listFiles().orEmpty()
            .flatMap { entry ->
                File(entry, "res/layout").listFiles().orEmpty().filter { it.isFile }.map { it.name }
            }
            .distinct()
    }

    private fun assertOverlayImagesSmoke(root: File) {
        val report = File(root, "app/build/molt/googleRelease/image-anti-detect-report.txt")
        val generatedDrawable = File(root, "app/build/generated/molt/googleRelease/res/drawable")
        assertTrue(
            "overlay-images should process probe assets",
            report.isFile ||
                generatedDrawable.walkTopDown().any { it.name.startsWith("probe.") },
        )
    }

    private fun assertOverlayNoiseSmoke(root: File) {
        val generatedDrawable = File(root, "app/build/generated/molt/googleRelease/res/drawable")
        assertTrue(
            "overlay-noise should emit processed drawable",
            generatedDrawable.walkTopDown().any { it.name.contains("probe_noise") },
        )
    }

    private fun assertJunkActivitySmoke(root: File, buildOutput: String) {
        val junkKeep = File(root, "app/build/molt/molt-junk-keep.pro")
        assertTrue("junk keep rules should be generated", junkKeep.isFile)
        val junkManifest = File(root, "app/build/generated/molt/googleRelease/junk/AndroidManifest.xml")
        assertTrue("junk manifest should be generated for activity junk", junkManifest.isFile)
        assertTrue(
            "junk manifest should declare generated activities; actual=${junkManifest.readText().take(300)}",
            junkManifest.readText().contains("<activity"),
        )
        assertTrue(
            "junk code task should have run: build output missing moltObfuscateJunkCodeGoogleRelease",
            buildOutput.contains("moltObfuscateJunkCodeGoogleRelease"),
        )
    }

    private fun assertVariantConfigSmoke(root: File) {
        val junkKeep = File(root, "app/build/molt/molt-junk-keep.pro").readText()
        assertTrue(
            "variantConfig heavy junk should expand keep rules",
            junkKeep.lines().size >= 3,
        )
    }

    private fun assertShrinkKeepSmoke(root: File, buildOutput: String) {
        assertTrue(
            "shrink keep merge should mention generateShrinkKeepXmlGoogleRelease",
            buildOutput.contains("generateShrinkKeepXmlGoogleRelease") ||
                buildOutput.contains("mergeShrinkKeepXml", ignoreCase = true),
        )
        assertTrue(
            "shrink keep generate task should write app/build/generated/shrink-resources/googleRelease/res/raw/keep.xml",
            File(root, "app/build/generated/shrink-resources/googleRelease/res/raw/keep.xml").isFile,
        )
    }

    private fun assertArscMapping(root: File, preset: String) {
        val mapping = File(root, "build/molt/googleRelease/apk-resource/resources-mapping.txt")
        assertTrue("APK resources-mapping.txt should exist for arsc preset", mapping.isFile)
        val text = mapping.readText()
        assertTrue("resources-mapping should not be empty", text.isNotBlank())
        if (preset == "arsc-dir") {
            assertTrue("dir mode mapping expected path-like entries", text.contains("/") || text.contains("dir"))
        }
    }

    private fun assertKeepVerifyApk(root: File, agpVersion: String, buildOutput: String) {
        val apk = AgpTestFixture.findReleaseApk(root, agpVersion)
        assertTrue("APK should exist for keep-verify probe", apk != null)
        assertTrue(
            "APK keep verify should report success; build output:\n${buildOutput.takeLast(2500)}",
            buildOutput.contains("APK keep verify passed"),
        )
    }

    private fun assertKeepVerifyAab(root: File, agpVersion: String) {
        val aab = AgpTestFixture.findReleaseAab(root, agpVersion)
        assertTrue("AAB should exist for keep-verify probe", aab != null)
    }

    private fun assertStringFogAssetsAab(root: File) {
        val aab = File(root, "app/build/outputs/bundle").walkTopDown()
            .filter { it.isFile && it.name.endsWith(".aab") }
            .maxByOrNull { it.lastModified() }
        assertTrue("AAB should exist for string-fog-assets probe", aab != null)
        ZipFile(aab!!).use { zf ->
            val dexBytes = java.io.ByteArrayOutputStream().apply {
                zf.entries().asSequence()
                    .filter { it.name.startsWith("base/dex/classes") && it.name.endsWith(".dex") }
                    .forEach { entry -> zf.getInputStream(entry).use { write(it.readBytes()) } }
            }.toByteArray()
            assertFalse(
                "AAB plaintext marker must be encrypted out of DEX",
                dexBytes.containsBytes("molt fog probe marker".encodeToByteArray()),
            )
            assertFalse(
                "AAB ConstantValue probe plaintext must be encrypted (1.6)",
                dexBytes.containsBytes("feature-probe-constant-24680".encodeToByteArray()),
            )
            assertFalse(
                "AAB per-site probe plaintext must be encrypted (1.6)",
                dexBytes.containsBytes("feature-per-site-probe-value".encodeToByteArray()),
            )
            val fogDescriptor = StringEncryptor.fogDescriptor("fixture.app", 7)
            assertTrue(
                "AAB Fog decryption class must be present ($fogDescriptor)",
                dexBytes.containsBytes(fogDescriptor.encodeToByteArray()),
            )
        }
    }

    /** 1.6: 对所有未关闭字符串加密的 F 行，artifact 必须产出 PASS/PASS_WITH_WARNINGS 的 gate 报告。 */
    fun assertStringGateReport(row: FeatureProbeMatrix.Row, root: File) {
        if (row.preset == "assets-encrypt" || row.preset == "dex-perturb") return
        val reports = File(root, "app/build/intermediates/molt-strenc").walkTopDown()
            .filter { it.isFile && it.name.startsWith("string-gate-report") }
            .toList()
        assertTrue("string gate report should exist for ${row.featureId} (found ${reports.size})", reports.isNotEmpty())
        assertTrue(
            "string gate report should never be FAIL for ${row.featureId}: ${reports.joinToString { it.readText().take(200) }}",
            reports.none { it.readText().contains("status=FAIL") },
        )
        val passStatuses = if (row.preset == "full-feature") {
            listOf("status=PASS", "status=PASS_WITH_WARNINGS")
        } else {
            listOf("status=PASS")
        }
        assertTrue(
            "string gate report should have ${passStatuses.joinToString(" or ")} for ${row.featureId}",
            reports.any { report -> passStatuses.any { status -> report.readText().contains(status) } },
        )
    }

    private fun assertStringFogAssets(root: File) {
        val apk = File(root, "app/build").walkTopDown()
            .filter { it.isFile && it.name.endsWith(".apk") && !it.name.startsWith("mapping-rewrite-") }
            .maxWithOrNull(compareBy(File::lastModified))
        assertTrue("transformed APK should exist for string-fog-assets probe", apk != null)
        java.util.zip.ZipFile(apk!!).use { zf ->
            val dexBytes = java.io.ByteArrayOutputStream().apply {
                zf.entries().asSequence()
                    .filter { it.name.startsWith("classes") && it.name.endsWith(".dex") }
                    .forEach { entry -> zf.getInputStream(entry).use { write(it.readBytes()) } }
            }.toByteArray()
            assertFalse(
                "plaintext marker must be encrypted out of DEX",
                dexBytes.containsBytes("molt fog probe marker".encodeToByteArray()),
            )
            assertFalse(
                "ConstantValue probe plaintext must be encrypted out of DEX (1.6)",
                dexBytes.containsBytes("feature-probe-constant-24680".encodeToByteArray()),
            )
            assertFalse(
                "per-site probe plaintext must be encrypted out of DEX (1.6)",
                dexBytes.containsBytes("feature-per-site-probe-value".encodeToByteArray()),
            )
            val fogDescriptor =
                io.github.amsonix.molt.internal.transform.StringEncryptor.fogDescriptor("fixture.app", 7)
            assertTrue(
                "Fog decryption class must be present ($fogDescriptor)",
                dexBytes.containsBytes(fogDescriptor.encodeToByteArray()),
            )
            val json = zf.getInputStream(zf.getEntry("assets/probe_config.json"))
                .use { it.readBytes().decodeToString() }
            assertTrue(
                "assets json must be perturbed (featureless junk field)",
                json != """{"api": "https://probe.example.com", "key": "v1"}""",
            )
            assertTrue(
                "seed-derived junk assets files must be injected",
                zf.entries().asSequence().any {
                    it.name.startsWith("assets/") && it.name.endsWith(".txt")
                },
            )
        }
    }

    private fun ByteArray.containsBytes(needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > size) return false
        outer@ for (start in 0..size - needle.size) {
            for (offset in needle.indices) {
                if (this[start + offset] != needle[offset]) continue@outer
            }
            return true
        }
        return false
    }

    /** dexPerturb 兼容开关：1.7.0 起实现已移除，必须只告警、不注入，也不阻止构建。 */
    private fun assertDexPerturbApk(root: File, buildOutput: String) {
        assertTrue(
            "removed dexPerturb should emit a no-op/deprecation warning",
            buildOutput.contains("dexPerturb 在 1.7.0 已移除实现"),
        )
        val apk = File(root, "app/build").walkTopDown()
            .filter { it.isFile && it.name.endsWith(".apk") && !it.name.startsWith("mapping-rewrite-") }
            .maxWithOrNull(compareBy(File::lastModified))
        assertTrue("transformed APK should still exist for the no-op dexPerturb switch", apk != null)
    }

    private fun assertAssetsEncrypt(root: File) {
        val apk = File(root, "app/build").walkTopDown()
            .filter { it.isFile && it.name.endsWith(".apk") && !it.name.startsWith("mapping-rewrite-") }
            .maxWithOrNull(compareBy(File::lastModified))
        assertTrue("transformed APK should exist for assets-encrypt probe", apk != null)
        java.util.zip.ZipFile(apk!!).use { zf ->
            val secret = zf.getInputStream(zf.getEntry("assets/secret.cfg")).use { it.readBytes() }
            assertFalse(
                "assets/secret.cfg must be encrypted",
                String(secret, Charsets.UTF_8).contains("token=abc123"),
            )
            val intro = zf.getInputStream(zf.getEntry("assets/intro.mp4")).use { it.readBytes() }
            assertTrue(
                "openFd-referenced media must stay plaintext (autoExcludeFdFiles)",
                String(intro, Charsets.UTF_8).contains("MP4PLAINTEXT-OPENFD"),
            )
            val dexBytes = java.io.ByteArrayOutputStream().apply {
                zf.entries().asSequence()
                    .filter { it.name.startsWith("classes") && it.name.endsWith(".dex") }
                    .forEach { entry -> zf.getInputStream(entry).use { write(it.readBytes()) } }
            }.toByteArray()
            val fogDescriptor =
                io.github.amsonix.molt.internal.bundle.FogAssetsSource.fogAssetsDescriptor("fixture.app", 7)
            assertTrue(
                "FogAssets class must be present ($fogDescriptor)",
                dexBytes.containsBytes(fogDescriptor.encodeToByteArray()),
            )
            val (fogOpenCalls, amOpenCalls, hasRead, hasMain) = analyzeOpenCalls(zf)
            assertTrue(
                "AssetManager.open must be rewritten to FogAssets.open " +
                    "(FogOpenCalls=$fogOpenCalls AssetOpenCalls=$amOpenCalls read=$hasRead main=$hasMain)",
                fogOpenCalls > 0 && amOpenCalls == 0,
            )
        }
    }

    private data class OpenCallStats(val fogOpenCalls: Int, val assetManagerOpenCalls: Int, val hasRead: Boolean, val hasMain: Boolean)

    private fun analyzeOpenCalls(zf: java.util.zip.ZipFile): OpenCallStats {
        var fogOpen = 0
        var amOpen = 0
        var hasRead = false
        var hasMain = false
        val fogDescriptor =
            io.github.amsonix.molt.internal.bundle.FogAssetsSource.fogAssetsDescriptor("fixture.app", 7)
        zf.entries().asSequence()
            .filter { it.name.startsWith("classes") && it.name.endsWith(".dex") }
            .forEach { entry ->
                val bytes = zf.getInputStream(entry).use { it.readBytes() }
                hasRead = hasRead || bytes.containsBytes("read".encodeToByteArray())
                hasMain = hasMain || bytes.containsBytes("fixture/app/MainActivity".encodeToByteArray())
                val dexFile = org.jf.dexlib2.dexbacked.DexBackedDexFile.fromInputStream(
                    null,
                    java.io.BufferedInputStream(java.io.ByteArrayInputStream(bytes)),
                )
                for (clazz in dexFile.classes) {
                    if (clazz.type == fogDescriptor) continue
                    for (method in clazz.virtualMethods + clazz.directMethods) {
                        val impl = method.implementation ?: continue
                        for (ins in impl.instructions) {
                            val ref = (ins as? org.jf.dexlib2.iface.instruction.ReferenceInstruction)
                                ?.reference as? org.jf.dexlib2.iface.reference.MethodReference ?: continue
                            if (ref.name != "open" || ref.returnType != "Ljava/io/InputStream;") continue
                            if (ref.parameterTypes != listOf("Ljava/lang/String;") &&
                                ref.parameterTypes != listOf("Ljava/lang/String;", "I")
                            ) {
                                continue
                            }
                            when (ref.definingClass) {
                                fogDescriptor -> fogOpen++
                                "Landroid/content/res/AssetManager;" -> amOpen++
                            }
                        }
                    }
                }
            }
        return OpenCallStats(fogOpen, amOpen, hasRead, hasMain)
    }

    /** assets 加密 AAB 变体：base/assets/secret.cfg 密文 + FogAssets 类 + 调用点改写。 */
    private fun assertAssetsEncryptAab(root: File) {
        val aab = File(root, "app/build").walkTopDown()
            .filter { it.isFile && it.name.endsWith(".aab") }
            .maxWithOrNull(compareBy(File::lastModified))
        assertTrue("transformed AAB should exist for assets-encrypt probe", aab != null)
        java.util.zip.ZipFile(aab!!).use { zf ->
            val secret = zf.getInputStream(zf.getEntry("base/assets/secret.cfg")).use { it.readBytes() }
            assertFalse(
                "base/assets/secret.cfg must be encrypted (AAB)",
                String(secret, Charsets.UTF_8).contains("token=abc123"),
            )
            val fogDescriptor =
                io.github.amsonix.molt.internal.bundle.FogAssetsSource.fogAssetsDescriptor("fixture.app", 7)
            var fogRefs = 0
            zf.entries().asSequence()
                .filter { it.name.endsWith(".dex") }
                .forEach { entry ->
                    val dexFile = org.jf.dexlib2.dexbacked.DexBackedDexFile.fromInputStream(
                        null,
                        java.io.BufferedInputStream(zf.getInputStream(entry)),
                    )
                    for (clazz in dexFile.classes) {
                        for (method in clazz.directMethods + clazz.virtualMethods) {
                            val impl = method.implementation ?: continue
                            for (ins in impl.instructions) {
                                val ref = (ins as? org.jf.dexlib2.iface.instruction.ReferenceInstruction)
                                    ?.reference as? org.jf.dexlib2.iface.reference.MethodReference ?: continue
                                if (ref.definingClass == fogDescriptor && ref.name == "open") fogRefs++
                            }
                        }
                    }
                }
            assertTrue(
                "AAB dex 必须有 FogAssets.open 调用（加密文件 + 改写必须对齐）",
                fogRefs > 0,
            )
        }
    }

    private fun assertFullFeature(root: File, agpVersion: String, buildOutput: String, bundle: Boolean) {
        if (buildOutput.isNotEmpty()) {
            assertFullFeatureBuildEvidence(buildOutput)
        }
        assertFullFeatureImages(root)
        assertFullFeatureAttrMapping(root, bundle)
        assertFullFeatureArchive(root, agpVersion, bundle)
        assertJunkActivitySmoke(root, buildOutput)
        if (bundle) {
            assertTrue(
                "full-feature AAB should pass AAB keep verification",
                buildOutput.isBlank() || buildOutput.contains("AAB keep verification passed"),
            )
            assertTrue(
                "full-feature AAB should run baseline profile sync",
                buildOutput.isBlank() || buildOutput.contains("baseline profile recompiled"),
            )
            assertFullFeatureAabBaseline(root, agpVersion)
        } else {
            assertTrue(
                "full-feature APK should pass APK keep verification",
                buildOutput.contains("APK keep verify passed"),
            )
            assertBaselineSyncApk(root, agpVersion, buildOutput)
        }
    }

    private fun assertFullFeatureBuildEvidence(buildOutput: String) {
        val cffCounts = Regex("""CFF 平坦化方法数=(\d+)""")
            .findAll(buildOutput)
            .map { it.groupValues[1].toInt() }
            .toList()
        assertTrue(
            "full-feature must flatten at least one CFF method (counts=$cffCounts)",
            cffCounts.any { it > 0 },
        )
        val perSite = Regex("""perSite=(\d+)""")
            .findAll(buildOutput)
            .map { it.groupValues[1].toInt() }
            .toList()
        assertTrue("full-feature per-site encryption should run (counts=$perSite)", perSite.any { it > 0 })
        val flatten = Regex("""DEX flatten 尝试=(\d+) 成功=(\d+)""")
            .findAll(buildOutput)
            .map { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
            .toList()
        assertTrue("DEX flatten should be attempted (stats=$flatten)", flatten.any { it.first > 0 })
        assertTrue("DEX flatten should flatten at least one method (stats=$flatten)", flatten.any { it.second > 0 })
        assertTrue(
            "DEX structural verification should run in full-feature",
            buildOutput.contains("DEX 结构校验通过"),
        )
        val oneArg = Regex("""res/raw 调用点已改写 (\d+) 处""")
            .findAll(buildOutput)
            .map { it.groupValues[1].toInt() }
            .toList()
        assertTrue("res/raw one-arg call sites should be rewritten (counts=$oneArg)", oneArg.any { it > 0 })
        val twoArg = Regex("""res/raw 两参 openRawResource\(int, TypedValue\) 已改写到解密入口 (\d+) 处""")
            .findAll(buildOutput)
            .map { it.groupValues[1].toInt() }
            .toList()
        assertTrue("res/raw two-arg call sites should be rewritten (counts=$twoArg)", twoArg.any { it > 0 })
    }

    private fun assertFullFeatureImages(root: File) {
        val reports = listOf(
            "image-anti-detect-report.txt",
            "apk-image-anti-detect-report.txt",
            "bundle-image-anti-detect-report.txt",
        ).map { File(root, "app/build/molt/googleRelease/$it") }.filter { it.isFile }
        assertTrue("image anti-detect report should exist (reports=$reports)", reports.isNotEmpty())
        val processed = reports.sumOf { report ->
            Regex("""processed=(\d+)""").find(report.readText())?.groupValues?.get(1)?.toIntOrNull() ?: 0
        }
        assertTrue("image anti-detect should process probe images (processed=$processed)", processed > 0)
        assertTrue(
            "image anti-detect must not fail: ${reports.joinToString { it.name + ":" + it.readText().take(160) }}",
            reports.all { report -> report.readText().contains("failed=0") },
        )
    }

    private fun assertFullFeatureAttrMapping(root: File, bundle: Boolean) {
        val relative = if (bundle) {
            "build/molt/googleRelease/bundle-resource/resources-mapping.txt"
        } else {
            "build/molt/googleRelease/apk-resource/resources-mapping.txt"
        }
        val mapping = File(root, relative)
        assertTrue("resource mapping should exist: $mapping", mapping.isFile)
        val line = mapping.readLines().firstOrNull {
            it.contains("attr/fullProbeAttr") || it.contains("R.attr.fullProbeAttr")
        }
        assertTrue(
            "attr/fullProbeAttr should appear in the resource mapping (head=${mapping.readText().take(400)})",
            line != null,
        )
        val target = line!!.substringAfter("->").trim()
        assertTrue(
            "attr/fullProbeAttr should be renamed when obfuscateAttrNames=true (line=$line)",
            target.isNotEmpty() && target.substringAfterLast('.') != "fullProbeAttr",
        )
    }

    private fun assertFullFeatureArchive(root: File, agpVersion: String, bundle: Boolean) {
        val archive = if (bundle) {
            AgpTestFixture.findReleaseAab(root, agpVersion)
        } else {
            AgpTestFixture.findReleaseApk(root, agpVersion)
        }
        assertTrue("full-feature archive should exist (bundle=$bundle)", archive != null)
        ZipFile(archive!!).use { zf ->
            var rawMagic = false
            var rawPlain = false
            var assetPlain = false
            val dexBytes = java.io.ByteArrayOutputStream()
            zf.entries().asSequence().forEach { entry ->
                val bytes = zf.getInputStream(entry).use { it.readBytes() }
                if (bytes.size >= 8 &&
                    bytes.copyOfRange(0, 8).contentEquals(
                        io.github.amsonix.molt.internal.bundle.RawAssetCodec.MAGIC,
                    )
                ) {
                    rawMagic = true
                }
                if (bytes.containsBytes("molt-raw-plain:raw-probe-ok".encodeToByteArray())) rawPlain = true
                if (bytes.containsBytes("molt-asset-plain:asset-probe-ok".encodeToByteArray())) assetPlain = true
                if (entry.name.endsWith(".dex")) dexBytes.write(bytes)
            }
            assertTrue("encrypted res/raw entry (MOLTRAW magic) should exist", rawMagic)
            assertFalse("res/raw probe plaintext must be encrypted out of the archive", rawPlain)
            assertFalse("assets probe plaintext must be encrypted out of the archive", assetPlain)
            val dex = dexBytes.toByteArray()
            assertFalse(
                "string marker must be encrypted out of DEX",
                dex.containsBytes("molt fog probe marker".encodeToByteArray()),
            )
            assertFalse(
                "ConstantValue probe plaintext must be encrypted out of DEX",
                dex.containsBytes("feature-probe-constant-24680".encodeToByteArray()),
            )
            assertFalse(
                "per-site probe plaintext must be encrypted out of DEX",
                dex.containsBytes("feature-per-site-probe-value".encodeToByteArray()),
            )
            val rawAssets = io.github.amsonix.molt.internal.bundle.RawAssetsSource.descriptor(
                io.github.amsonix.molt.internal.bundle.FogAssetsSource.fogAssetsPackagePrefix("fixture.app"),
            )
            assertTrue("RawAssets helper should be present ($rawAssets)", dex.containsBytes(rawAssets.encodeToByteArray()))
            val fogDescriptor = StringEncryptor.fogDescriptor("fixture.app", 7)
            assertTrue("Fog decryption class should be present ($fogDescriptor)", dex.containsBytes(fogDescriptor.encodeToByteArray()))
            val fogAssetsDescriptor =
                io.github.amsonix.molt.internal.bundle.FogAssetsSource.fogAssetsDescriptor("fixture.app", 7)
            assertTrue(
                "FogAssets class should be present ($fogAssetsDescriptor)",
                dex.containsBytes(fogAssetsDescriptor.encodeToByteArray()),
            )
        }
    }

    private fun assertFullFeatureAabBaseline(root: File, agpVersion: String) {
        val aab = AgpTestFixture.findReleaseAab(root, agpVersion)
        assertTrue("AAB should exist for baseline check", aab != null)
        ZipFile(aab!!).use { zf ->
            assertTrue(
                "AAB should carry BUNDLE-METADATA baseline.prof",
                zf.getEntry("BUNDLE-METADATA/com.android.tools.build.profiles/baseline.prof") != null,
            )
            assertTrue(
                "AAB should carry BUNDLE-METADATA baseline.profm",
                zf.getEntry("BUNDLE-METADATA/com.android.tools.build.profiles/baseline.profm") != null,
            )
        }
    }

    private fun assertBaselineSyncApk(root: File, agpVersion: String, buildOutput: String) {
        val apk = AgpTestFixture.findReleaseApk(root, agpVersion)
        assertTrue("APK should exist for baseline-sync probe", apk != null)
        val originalApk = File(root, "app/build/intermediates/apk").walkTopDown()
            .filter { it.isFile && it.extension == "apk" && it.path.contains("packageGoogleRelease") }
            .firstOrNull()
        assertTrue("pre-transform APK should exist for baseline-sync probe", originalApk != null)
        val originalProfm = zipEntryBytes(originalApk!!, "assets/dexopt/baseline.profm")
        val finalProfm = zipEntryBytes(apk!!, "assets/dexopt/baseline.profm")
        assertTrue("APK should carry assets/dexopt/baseline.profm", finalProfm != null)
        assertTrue(
            "pre-transform APK should carry assets/dexopt/baseline.profm",
            originalProfm != null,
        )
        assertTrue(
            "baseline.profm must be recompiled by baseline sync; " +
                "build output:\n${buildOutput.takeLast(2500)}",
            originalProfm != null && finalProfm != null && !originalProfm.contentEquals(finalProfm),
        )
        assertTrue(
            "APK should carry assets/dexopt/baseline.prof",
            zipEntryBytes(apk, "assets/dexopt/baseline.prof") != null,
        )
    }

    private fun zipEntryBytes(apk: File, entryName: String): ByteArray? =
        ZipFile(apk).use { zip ->
            zip.getEntry(entryName)?.let { entry -> zip.getInputStream(entry).use { it.readBytes() } }
        }
}
