package io.github.amsonix.molt.internal.aar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes.ACC_PUBLIC
import org.objectweb.asm.Opcodes.ACC_STATIC
import org.objectweb.asm.Opcodes.GETSTATIC
import org.objectweb.asm.Opcodes.IRETURN
import org.objectweb.asm.Opcodes.V1_8
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AarPackageMergeTest {

    @Test
    fun remapsDependencyRReferencesToEntryNamespace() {
        val dir = Files.createTempDirectory("molt-aar-merge").toFile()
        val dep = aar(
            dir, "lib", manifest("com.example.lib", 24),
            mapOf(
                "R.txt" to "int string dep_name 0x0".toByteArray(),
                "classes.jar" to classesJar(
                    mapOf(
                        "com/example/lib/DepApi.class" to classReferencing(
                            "com/example/lib/DepApi",
                            "com/example/lib/R\$string",
                            "dep_name",
                        ),
                    ),
                ),
                "res/values/values.xml" to values("""<string name="dep_name">Dep</string>"""),
            ),
        )
        val entry = aar(
            dir, "app", manifest("com.example.app", 23),
            mapOf(
                "R.txt" to "".toByteArray(),
                "classes.jar" to classesJar(
                    mapOf(
                        "com/example/app/Main.class" to classReferencing(
                            "com/example/app/Main",
                            "com/example/lib/R\$string",
                            "dep_name",
                        ),
                    ),
                ),
            ),
        )

        val result = AarPackageMerger.merge(
            sources = listOf(
                AarPackageSource(":app", entry, "com.example.app", 0),
                AarPackageSource(":lib", dep, "com.example.lib", 1),
            ),
            namespace = "com.example.app",
            policy = AarResourceConflictPolicy.FAIL,
            workDir = File(dir, "work"),
        )

        val classes = readJarEntry(File(result.stageDir, "classes.jar"), "com/example/app/Main.class")
        assertTrue(
            "入口类对依赖 R 的引用必须改写到入口 namespace",
            String(classes, Charsets.ISO_8859_1).contains("com/example/app/R\$string"),
        )
        assertFalse(
            "合并后不允许残留依赖 namespace 的 R 引用",
            String(classes, Charsets.ISO_8859_1).contains("com/example/lib/R\$string"),
        )
        assertTrue(
            "依赖自身的类仍然保留，且引用已改写",
            File(result.stageDir, "classes.jar").isFile,
        )
        val depClass = readJarEntry(File(result.stageDir, "classes.jar"), "com/example/lib/DepApi.class")
        assertTrue(String(depClass, Charsets.ISO_8859_1).contains("com/example/app/R\$string"))
    }

    @Test
    fun mergesValuesResourcesAndRTxt() {
        val dir = Files.createTempDirectory("molt-aar-values").toFile()
        val entry = aar(
            dir, "app", manifest("com.example.app", 23),
            mapOf(
                "R.txt" to "int color entry_color 0x0".toByteArray(),
                "res/values/values.xml" to values("""<color name="entry_color">#111111</color>"""),
            ),
        )
        val dep = aar(
            dir, "lib", manifest("com.example.lib", 24),
            mapOf(
                "R.txt" to "int color dep_color 0x0".toByteArray(),
                "res/values/values.xml" to values("""<color name="dep_color">#222222</color>"""),
                "res/drawable/dep_icon.xml" to "<shape />".toByteArray(),
            ),
        )

        val result = AarPackageMerger.merge(
            sources = listOf(
                AarPackageSource(":app", entry, "com.example.app", 0),
                AarPackageSource(":lib", dep, "com.example.lib", 1),
            ),
            namespace = "com.example.app",
            policy = AarResourceConflictPolicy.FAIL,
            workDir = File(dir, "work"),
        )

        val mergedValues = File(result.stageDir, "res/values/values.xml").readText()
        assertTrue("入口资源保留", mergedValues.contains("entry_color"))
        assertTrue("依赖资源并入", mergedValues.contains("dep_color"))
        assertTrue("文件资源并入", File(result.stageDir, "res/drawable/dep_icon.xml").isFile)
        val rTxt = File(result.stageDir, "R.txt").readText()
        assertTrue(rTxt.contains("color entry_color"))
        assertTrue(rTxt.contains("color dep_color"))
        assertTrue(result.resourceNames.containsAll(listOf("color/entry_color", "color/dep_color", "drawable/dep_icon")))
    }

    @Test
    fun fileConflictHonoursPolicy() {
        // values 走的是 AarResValuesMerger，文件/asset/class 走 putOrConflict——两条路径都要各自验证，
        // 否则其中一条把 fail 写成 firstWins 也不会有测试发现。
        val dir = Files.createTempDirectory("molt-aar-file-conflict").toFile()
        val entry = aar(
            dir, "app", manifest("com.example.app", 24),
            mapOf("res/drawable/icon.png" to byteArrayOf(1, 1, 1)),
        )
        val dep = aar(
            dir, "lib", manifest("com.example.lib", 24),
            mapOf("res/drawable/icon.png" to byteArrayOf(2, 2, 2)),
        )
        val sources = listOf(
            AarPackageSource(":app", entry, "com.example.app", 0),
            AarPackageSource(":lib", dep, "com.example.lib", 1),
        )

        val failure = runCatching {
            AarPackageMerger.merge(sources, "com.example.app", AarResourceConflictPolicy.FAIL, File(dir, "f1"))
        }.exceptionOrNull()
        assertTrue("文件冲突在 fail 策略下必须报错", failure is AarPackageBuildException)
        assertTrue("错误信息要点出冲突条目：${failure?.message}", failure?.message.orEmpty().contains("res/drawable/icon.png"))

        val merged = AarPackageMerger.merge(
            sources, "com.example.app", AarResourceConflictPolicy.FIRST_WINS, File(dir, "f2"),
        )
        val kept = File(merged.stageDir, "res/drawable/icon.png").readBytes()
        assertTrue("firstWins 应保留入口的字节", kept.contentEquals(byteArrayOf(1, 1, 1)))
        assertTrue("覆盖必须记录", merged.report.contains("override"))
    }

    @Test
    fun classConflictHonoursPolicy() {
        val dir = Files.createTempDirectory("molt-aar-class-conflict").toFile()
        val sharedClass = "com/example/shared/Dup.class"
        val entry = aar(
            dir, "app", manifest("com.example.app", 24),
            mapOf("classes.jar" to classesJar(mapOf(sharedClass to dupClass(1)))),
        )
        val dep = aar(
            dir, "lib", manifest("com.example.lib", 24),
            mapOf("classes.jar" to classesJar(mapOf(sharedClass to dupClass(2)))),
        )
        val sources = listOf(
            AarPackageSource(":app", entry, "com.example.app", 0),
            AarPackageSource(":lib", dep, "com.example.lib", 1),
        )
        val failure = runCatching {
            AarPackageMerger.merge(sources, "com.example.app", AarResourceConflictPolicy.FAIL, File(dir, "c1"))
        }.exceptionOrNull()
        assertTrue("类冲突在 fail 策略下必须报错", failure is AarPackageBuildException)
    }

    @Test
    fun resolvesConflictByPolicy() {
        val dir = Files.createTempDirectory("molt-aar-conflict").toFile()
        val entry = aar(
            dir, "app", manifest("com.example.app", 23),
            mapOf("res/values/values.xml" to values("""<color name="brand">#111111</color>""")),
        )
        val dep = aar(
            dir, "lib", manifest("com.example.lib", 23),
            mapOf("res/values/values.xml" to values("""<color name="brand">#999999</color>""")),
        )
        val sources = listOf(
            AarPackageSource(":app", entry, "com.example.app", 0),
            AarPackageSource(":lib", dep, "com.example.lib", 1),
        )

        val failure = runCatching {
            AarPackageMerger.merge(sources, "com.example.app", AarResourceConflictPolicy.FAIL, File(dir, "w1"))
        }.exceptionOrNull()
        assertTrue("默认策略必须对冲突报错", failure is AarPackageBuildException)

        val merged = AarPackageMerger.merge(
            sources, "com.example.app", AarResourceConflictPolicy.FIRST_WINS, File(dir, "w2"),
        )
        val values = File(merged.stageDir, "res/values/values.xml").readText()
        assertTrue("firstWins 保留入口的版本", values.contains("#111111"))
        assertFalse("firstWins 丢弃依赖的版本", values.contains("#999999"))
        assertTrue("冲突必须记录", merged.report.contains("override"))
    }

    @Test
    fun mergesManifestToEntryNamespaceAndMaxSdk() {
        val dir = Files.createTempDirectory("molt-aar-manifest").toFile()
        val entry = aar(
            dir, "app",
            """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.example.app">
                <uses-sdk android:minSdkVersion="23"/>
                <uses-permission android:name="android.permission.INTERNET"/>
            </manifest>
            """.trimIndent(),
            emptyMap(),
        )
        val dep = aar(
            dir, "lib",
            """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.example.lib">
                <uses-sdk android:minSdkVersion="26"/>
                <uses-permission android:name="android.permission.INTERNET"/>
                <uses-permission android:name="android.permission.CAMERA"/>
                <application>
                    <provider android:name="com.example.lib.Provider" android:authorities="com.example.lib.p" />
                </application>
            </manifest>
            """.trimIndent(),
            emptyMap(),
        )

        val result = AarPackageMerger.merge(
            sources = listOf(
                AarPackageSource(":app", entry, "com.example.app", 0),
                AarPackageSource(":lib", dep, "com.example.lib", 1),
            ),
            namespace = "com.example.app",
            policy = AarResourceConflictPolicy.FAIL,
            workDir = File(dir, "work"),
        )

        val manifest = File(result.stageDir, "AndroidManifest.xml").readText()
        assertTrue("package 必须是入口 namespace", manifest.contains("package=\"com.example.app\""))
        assertTrue("minSdk 取 max", manifest.contains("minSdkVersion=\"26\""))
        assertTrue("依赖组件并入", manifest.contains("com.example.lib.Provider"))
        assertEquals(
            "重复的 uses-permission 只保留一条",
            1,
            Regex("android.permission.INTERNET").findAll(manifest).count(),
        )
    }

    @Test
    fun selfCheckRejectsDanglingResourceReference() {
        val dir = Files.createTempDirectory("molt-aar-selfcheck").toFile()
        val entry = aar(
            dir, "app", manifest("com.example.app", 23),
            mapOf(
                "R.txt" to "int layout screen 0x0".toByteArray(),
                "res/layout/screen.xml" to """<FrameLayout style="@style/missing_style" />""".toByteArray(),
            ),
        )
        val result = AarPackageMerger.merge(
            sources = listOf(AarPackageSource(":app", entry, "com.example.app", 0)),
            namespace = "com.example.app",
            policy = AarResourceConflictPolicy.FAIL,
            workDir = File(dir, "work"),
        )
        val failure = runCatching {
            AarPackageSelfCheck.verify(result.stageDir, "com.example.app", result.resourceNames)
        }.exceptionOrNull()
        assertTrue("悬空资源引用必须被自检拦下", failure is AarPackageBuildException)
        assertTrue(failure!!.message!!.contains("style/missing_style"))
    }

    @Test
    fun selfCheckRejectsResidualReferenceToMergedNamespace() {
        val stage = stageWithClassRReference("com/example/lib/R\$string")
        val failure = runCatching {
            AarPackageSelfCheck.verify(
                stageDir = stage,
                namespace = "com.example.app",
                resourceNames = setOf("string/own"),
                mergedNamespaces = setOf("com.example.lib"),
            )
        }.exceptionOrNull()
        assertTrue("被合并掉的 namespace 仍被引用时必须拦下", failure is AarPackageBuildException)
        assertTrue(
            "错误应说明该 namespace 已被合并",
            failure!!.message!!.contains("已被合并进 com.example.app"),
        )
    }

    @Test
    fun selfCheckAllowsReferenceToUnmergedNamespaceInSingleModuleMode() {
        val stage = stageWithClassRReference("com/example/lib/R\$string")
        // 单模块：mergedNamespaces 为空 → 依赖仍在 POM，引用合法
        val report = AarPackageSelfCheck.verify(
            stageDir = stage,
            namespace = "com.example.app",
            resourceNames = setOf("string/own"),
            mergedNamespaces = emptySet(),
            externalResourcePolicy = AarPackageSelfCheck.ExternalRefPolicy.WARN,
        )
        assertTrue(report.contains("违规 0"))
    }

    @Test
    fun selfCheckWarnsOnExternalResourceInSingleModuleMode() {
        val stage = stageWithExternalStyle()
        val report = AarPackageSelfCheck.verify(
            stageDir = stage,
            namespace = "com.example.app",
            resourceNames = setOf("layout/screen"),
            mergedNamespaces = emptySet(),
            externalResourcePolicy = AarPackageSelfCheck.ExternalRefPolicy.WARN,
        )
        assertTrue("单模块模式不应因包外引用失败", report.contains("ok"))
        assertTrue("报告应列出包外引用", report.contains("包外资源引用"))
        assertTrue("报告应点名具体资源", report.contains("style/Theme.AppCompat"))
    }

    @Test
    fun selfCheckFailsOnExternalResourceInFatAarMode() {
        val stage = stageWithExternalStyle()
        val failure = runCatching {
            AarPackageSelfCheck.verify(
                stageDir = stage,
                namespace = "com.example.app",
                resourceNames = setOf("layout/screen"),
                mergedNamespaces = setOf("com.example.lib"),
            )
        }.exceptionOrNull()
        assertTrue("整包模式包外引用必须失败", failure is AarPackageBuildException)
        assertTrue(failure!!.message!!.contains("style/Theme.AppCompat"))
    }

    private fun stageWithClassRReference(rOwner: String): File {
        val dir = Files.createTempDirectory("molt-aar-selfcheck").toFile()
        val stage = File(dir, "stage").apply { mkdirs() }
        File(stage, "R.txt").writeText("int string own 0x0", Charsets.UTF_8)
        File(stage, "res/values").mkdirs()
        File(stage, "res/values/values.xml")
            .writeText("""<resources><string name="own">x</string></resources>""", Charsets.UTF_8)
        File(stage, "classes.jar").writeBytes(
            classesJar(
                mapOf(
                    "com/example/app/Api.class" to classReferencing(
                        "com/example/app/Api", rOwner, "own",
                    ),
                ),
            ),
        )
        return stage
    }

    private fun stageWithExternalStyle(): File {
        val dir = Files.createTempDirectory("molt-aar-selfcheck").toFile()
        val stage = File(dir, "stage").apply { mkdirs() }
        File(stage, "R.txt").writeText("int layout screen 0x0", Charsets.UTF_8)
        File(stage, "res/layout").mkdirs()
        File(stage, "res/layout/screen.xml")
            .writeText("""<FrameLayout style="@style/Theme.AppCompat" />""", Charsets.UTF_8)
        return stage
    }

    // ------------------------------------------------------------ helpers

    private fun manifest(namespace: String, minSdk: Int): String =
        """
        <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$namespace">
            <uses-sdk android:minSdkVersion="$minSdk"/>
        </manifest>
        """.trimIndent()

    private fun values(body: String): ByteArray =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?><resources>$body</resources>".toByteArray()

    private fun classReferencing(className: String, rOwner: String, fieldName: String): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(V1_8, ACC_PUBLIC, className, null, "java/lang/Object", null)
        val method = writer.visitMethod(ACC_PUBLIC or ACC_STATIC, "read", "()I", null, null)
        method.visitCode()
        method.visitFieldInsn(GETSTATIC, rOwner, fieldName, "I")
        method.visitInsn(IRETURN)
        method.visitMaxs(1, 0)
        method.visitEnd()
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun classesJar(entries: Map<String, ByteArray>): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    @Test
    fun keepsMultiLineConsumerRulesIntact() {
        // consumer rules 是块结构：逐行去重会把各块共用的 `public *;` / `}` 吃掉，
        // 留下未闭合的花括号，R8 直接解析失败。
        val dir = Files.createTempDirectory("molt-aar-merge-rules").toFile()
        val entry = aar(
            dir, "app", manifest("com.example.app", 24),
            mapOf(
                "R.txt" to "int string app_name 0x0".toByteArray(),
                "proguard.txt" to """
                    -keep class com.example.app.EntryApi {
                        public <init>(...);
                        public *;
                    }
                """.trimIndent().toByteArray(),
            ),
        )
        val dep = aar(
            dir, "lib", manifest("com.example.lib", 24),
            mapOf(
                "R.txt" to "int string dep_name 0x0".toByteArray(),
                "proguard.txt" to """
                    -keep class com.example.lib.DepApi {
                        public <init>(...);
                        public *;
                    }
                """.trimIndent().toByteArray(),
            ),
        )
        val result = AarPackageMerger.merge(
            sources = listOf(
                AarPackageSource(":app", entry, "com.example.app", 0),
                AarPackageSource(":lib", dep, "com.example.lib", 1),
            ),
            namespace = "com.example.app",
            policy = AarResourceConflictPolicy.FAIL,
            workDir = dir,
        )
        val rules = File(result.stageDir, "proguard.txt").readText()
        assertEquals("两个块都必须完整保留（花括号成对）", 2, rules.count { it == '{' })
        assertEquals("两个块都必须完整保留（花括号成对）", 2, rules.count { it == '}' })
        assertTrue(rules.contains("com.example.app.EntryApi"))
        assertTrue(rules.contains("com.example.lib.DepApi"))
        assertTrue(rules.contains("public <init>(...);"))
    }

    @Test
    fun selfCheckFlagsRTxtEntryWithoutFile() {
        // R.txt 声明了 drawable/stale，但包里没有对应文件：消费方 link 会失败。
        val dir = Files.createTempDirectory("molt-aar-rtxt-stale").toFile()
        val src = aar(
            dir, "app", manifest("com.example.app", 24),
            mapOf(
                "R.txt" to "int drawable stale 0x0\nint drawable live 0x0".toByteArray(),
                "res/drawable/live.png" to byteArrayOf(1, 2, 3),
            ),
        )
        val result = AarPackageMerger.merge(
            sources = listOf(AarPackageSource(":app", src, "com.example.app", 0)),
            namespace = "com.example.app",
            policy = AarResourceConflictPolicy.FAIL,
            workDir = dir,
        )
        val error = runCatching {
            AarPackageSelfCheck.verify(
                stageDir = result.stageDir,
                namespace = result.namespace,
                resourceNames = result.resourceNames,
            )
        }.exceptionOrNull()
        assertTrue("自检应失败", error != null)
        val message = error?.message.orEmpty()
        assertTrue("应指出 R.txt 里的悬空声明：$message", message.contains("drawable/stale"))
        assertTrue("应提示 link 会失败：$message", message.contains("res/ 里没有对应文件"))
        assertFalse("正常的资源不该被误报：$message", message.contains("drawable/live"))
    }

    @Test
    fun fileResourceKeyNormalizesNinePatch() {
        assertEquals("drawable/frame", AarXml.fileResourceKey("res/drawable-hdpi/frame.9.png"))
        assertEquals("drawable/icon", AarXml.fileResourceKey("res/drawable/icon.png"))
        assertEquals("layout/screen", AarXml.fileResourceKey("res/layout/screen.xml"))
        assertEquals(null, AarXml.fileResourceKey("res/values/strings.xml"))
    }

    @Test
    fun rejectsZipSlipEntries() {
        val dir = Files.createTempDirectory("molt-aar-slip").toFile()
        val evil = aar(
            dir, "evil", manifest("com.example.evil", 24),
            mapOf("res/../../escaped.txt" to "boom".toByteArray()),
        )
        val error = runCatching {
            AarPackageMerger.merge(
                sources = listOf(AarPackageSource(":evil", evil, "com.example.evil", 0)),
                namespace = "com.example.evil",
                policy = AarResourceConflictPolicy.FAIL,
                workDir = dir,
            )
        }.exceptionOrNull()
        assertTrue("越界条目必须被拒绝", error is AarPackageBuildException)
        assertTrue("错误信息要指出 zip slip：${error?.message}", error?.message.orEmpty().contains("zip slip"))
        assertFalse("不能真的写到 work 目录外面", File(dir.parentFile, "escaped.txt").exists())
    }

    /** 同名但内容不同的类（常量不同），用来制造类冲突。 */
    private fun dupClass(value: Int): ByteArray {
        val cw = ClassWriter(0)
        cw.visit(V1_8, ACC_PUBLIC, "com/example/shared/Dup", null, "java/lang/Object", null)
        cw.visitMethod(ACC_PUBLIC or ACC_STATIC, "value", "()I", null, null).apply {
            visitCode()
            visitLdcInsn(value)
            visitInsn(IRETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        cw.visitEnd()
        return cw.toByteArray()
    }

    @Test
    fun mergedMetadataTakesStrictestRequirements() {
        // 合并后的包必须满足所有被合并模块：minCompileSdk / 最低 AGP 都取更高者。
        // 只取第一个会让产物"看起来"兼容旧环境，消费方却在旧 AGP 上炸。
        val dir = Files.createTempDirectory("molt-aar-metadata").toFile()
        val meta = "META-INF/com/android/build/gradle/aar-metadata.properties"
        val entry = aar(
            dir, "app", manifest("com.example.app", 24),
            mapOf(
                "R.txt" to "int string app_name 0x0".toByteArray(),
                meta to "minCompileSdk=21\nminAndroidGradlePluginVersion=8.0\n".toByteArray(),
            ),
        )
        val dep = aar(
            dir, "lib", manifest("com.example.lib", 24),
            mapOf(
                "R.txt" to "int string dep_name 0x0".toByteArray(),
                meta to "minCompileSdk=33\nminAndroidGradlePluginVersion=8.5.1\n".toByteArray(),
            ),
        )
        val result = AarPackageMerger.merge(
            sources = listOf(
                AarPackageSource(":app", entry, "com.example.app", 0),
                AarPackageSource(":lib", dep, "com.example.lib", 1),
            ),
            namespace = "com.example.app",
            policy = AarResourceConflictPolicy.FAIL,
            workDir = dir,
        )
        val merged = File(result.stageDir, meta).readText()
        assertTrue("minCompileSdk 要取更高者：$merged", merged.contains("minCompileSdk=33"))
        assertTrue("最低 AGP 要取更高者：$merged", merged.contains("minAndroidGradlePluginVersion=8.5.1"))
    }

    private fun aar(dir: File, name: String, manifestXml: String, entries: Map<String, ByteArray>): File {
        val file = File(dir, "$name.aar")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(path: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
            put("AndroidManifest.xml", manifestXml.trimIndent().toByteArray())
            if ("classes.jar" !in entries) put("classes.jar", classesJar(emptyMap()))
            entries.forEach { (path, bytes) -> put(path, bytes) }
        }
        return file
    }

    private fun readJarEntry(jar: File, entry: String): ByteArray =
        java.util.zip.ZipFile(jar).use { zip ->
            zip.getInputStream(zip.getEntry(entry)).use { it.readBytes() }
        }
}
