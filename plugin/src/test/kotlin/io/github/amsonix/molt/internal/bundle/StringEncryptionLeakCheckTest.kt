package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21c
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.writer.io.MemoryDataStore
import org.jf.dexlib2.writer.pool.DexPool
import io.github.amsonix.molt.warnIfStringEncryptionLeaks
import org.gradle.api.logging.Logging
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 明文泄露自检。
 *
 * 判定基准是**加密任务写下的摘要清单**；这里验证的是"清单里的明文还在不在产物里"，
 * 而不是"重新推断哪些该加密"——后者既会命中密文、又会漏掉被规则排除的明文。
 */
class StringEncryptionLeakCheckTest {

    private fun dexWith(
        strings: List<String>,
        methodName: String = "m",
        classType: String = "Lp/P;",
    ): ByteArray {
        val instructions = mutableListOf<org.jf.dexlib2.iface.instruction.Instruction>()
        strings.forEach { s ->
            instructions += ImmutableInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference(s))
        }
        instructions += ImmutableInstruction10x(Opcode.RETURN_VOID)
        val method = ImmutableMethod(
            classType, methodName, emptyList(), "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null, null,
            ImmutableMethodImplementation(1, instructions, emptyList(), emptyList()),
        )
        val classDef = ImmutableClassDef(
            classType, AccessFlags.PUBLIC.value, "Ljava/lang/Object;",
            emptyList(), null, emptySet(), emptyList(), listOf(method),
        )
        val pool = DexPool(Opcodes.getDefault())
        pool.internClass(classDef)
        val store = MemoryDataStore()
        pool.writeTo(store)
        return store.data
    }

    private fun apk(vararg dexes: ByteArray): File {
        val f = File.createTempFile("app", ".apk")
        f.deleteOnExit()
        ZipOutputStream(f.outputStream()).use { zip ->
            dexes.forEachIndexed { i, bytes ->
                zip.putNextEntry(ZipEntry(if (i == 0) "classes.dex" else "classes${i + 1}.dex"))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return f
    }


    /** 构造清单：不带 `sv:` 前缀 = 指令流通道。 */
    private fun manifestOf(vararg digests: String): StringEncryptionLeakCheck.Manifest =
        StringEncryptionLeakCheck.Manifest(digests.toSet())

    /** 加密清单里的明文仍以原样留在产物里 → 必须报出来。 */
    @Test
    fun reportsPlaintextListedAsEncrypted() {
        val secret = "api_secret_key"
        val manifest = manifestOf(StringEncryptionLeakCheck.digestOf(secret))

        val result = StringEncryptionLeakCheck.inspect(apk(dexWith(listOf(secret))), manifest)

        assertFalse("应报出残留明文", result.isClean)
        assertEquals(1, result.leakedDigests.size)
    }

    /**
     * 密文不在清单里，不能报。
     *
     * 这正是上一版判定的错误来源：拿 `shouldEncrypt` 重算会把密文也当成"本该加密"，
     * 从而误报。改成摘要比对后，密文天然不会被命中。
     */
    @Test
    fun ciphertextIsNeverReported() {
        val cipher = "\u0001\u0002\u0003\u0004ahovcjqxelszgnubipwd"
        val manifest = manifestOf(StringEncryptionLeakCheck.digestOf("api_secret_key"))

        val result = StringEncryptionLeakCheck.inspect(apk(dexWith(listOf(cipher))), manifest)

        assertTrue("密文不该被报：${result.leakedDigests}", result.isClean)
    }

    /** 明文已全部被替换成密文（正常情况）→ 静默。 */
    @Test
    fun cleanWhenNoPlaintextRemains() {
        val manifest = manifestOf(
            StringEncryptionLeakCheck.digestOf("first_secret"),
            StringEncryptionLeakCheck.digestOf("second_secret"),
        )

        val result = StringEncryptionLeakCheck.inspect(apk(dexWith(listOf("x", "y", "z"))), manifest)

        assertTrue(result.isClean)
    }

    /** 空清单（没开字符串加密）时不做任何判断，也不误报。 */
    @Test
    fun emptyManifestSkipsCheck() {
        val result = StringEncryptionLeakCheck.inspect(apk(dexWith(listOf("api_secret_key"))), manifestOf())

        assertTrue(result.isClean)
        assertEquals(0, result.scanned)
    }

    /** 多个 dex 都要扫描。 */
    @Test
    fun scansAllDexFiles() {
        val a = "first_secret"
        val b = "second_secret"
        val manifest = manifestOf(
            StringEncryptionLeakCheck.digestOf(a),
            StringEncryptionLeakCheck.digestOf(b),
        )

        val result = StringEncryptionLeakCheck.inspect(
            apk(dexWith(listOf(a)), dexWith(listOf(b))),
            manifest,
        )

        assertEquals("两个 dex 的残留都要报", 2, result.leakedDigests.size)
    }

    /** 清单文件解析：只接受 64 位十六进制摘要，忽略空行与噪声。 */
    @Test
    fun readsManifestAndIgnoresNoise() {
        val good = StringEncryptionLeakCheck.digestOf("secret")
        val f = File.createTempFile("manifest", ".txt")
        f.deleteOnExit()
        f.writeText("$good\n\n  not-a-digest  \n${"f".repeat(64)}\n")

        val parsed = StringEncryptionLeakCheck.readManifest(f)

        assertTrue("合法摘要应在结果里", good in parsed.all)
        assertEquals("噪声行应被忽略", 2, parsed.all.size)
        assertTrue("缺失文件返回空集", StringEncryptionLeakCheck.readManifest(null).isEmpty)
        assertTrue(StringEncryptionLeakCheck.readManifest(File("/nonexistent")).isEmpty)
    }

    @Test
    fun parsesSourceResidualsFromManifest() {
        val plain = StringEncryptionLeakCheck.digestOf("plain-secret")
        val residual = StringEncryptionLeakCheck.digestOf("annotation-secret")
        val f = File.createTempFile("manifest-res", ".txt")
        f.deleteOnExit()
        f.writeText("resv:1\n$plain\n$residual\nres:Lcom/example/app/Probe;:$residual\n")

        val parsed = StringEncryptionLeakCheck.readManifest(f)

        assertTrue(parsed.sourceResidualChecked)
        assertEquals(setOf(residual), parsed.sourceResidualDigests)
        assertTrue(plain in parsed.all)
    }

    /** 坏文件安静退出，不抛异常也不误报。 */
    @Test
    fun brokenFileIsQuiet() {
        val broken = File.createTempFile("broken", ".apk")
        broken.deleteOnExit()
        broken.writeText("not a zip")
        val manifest = manifestOf(StringEncryptionLeakCheck.digestOf("api_secret_key"))

        assertTrue(StringEncryptionLeakCheck.inspect(broken, manifest).isClean)
        assertTrue(StringEncryptionLeakCheck.inspect(null, manifest).isClean)
    }

    /**
     * 必须能区分 `static_values` 来源与"加密范围外副本"。
     *
     * 这是 D4 决策缺的那个数字：没有这个拆分，就看不出"已知缺口"到底占多少。
     */
    @Test
    fun splitsLeaksBetweenStaticValuesAndOtherSources() {
        val fromField = "secret_from_field"
        val fromCode = "secret_from_code"
        val dex = dexWithFieldValue(fieldValue = fromField, poolStrings = listOf(fromField, fromCode))
        val manifest = manifestOf(
            StringEncryptionLeakCheck.digestOf(fromField),
            StringEncryptionLeakCheck.digestOf(fromCode),
        )

        val result = StringEncryptionLeakCheck.inspect(apk(dex), manifest)

        assertEquals("两条都应命中", 2, result.leakedDigests.size)
        assertEquals("其中一条来自 static_values", 1, result.leakedFromStaticValues)
        assertEquals("另一条来自其他位置", 1, result.leakedFromOther)
    }

    /**
     * 走 ConstantValue 通道的明文仍以字段初值存在 → 必须单独报出来。
     *
     * 这一类不是覆盖率噪音：加密端已经认定该字段的初值要被换掉，产物里却还能按初值读到，
     * 只能是这条通道没运行。D4 上一版就是这样"绿着过"的。
     */
    @Test
    fun flagsConstantValueChannelLeak() {
        val fieldSecret = "constant_from_field"
        val dex = dexWithFieldValue(fieldValue = fieldSecret, poolStrings = listOf(fieldSecret))
        val manifest = StringEncryptionLeakCheck.Manifest(
            constantValueDigests = setOf(StringEncryptionLeakCheck.digestOf(fieldSecret)),
        )

        val result = StringEncryptionLeakCheck.inspect(apk(dex), manifest)

        assertEquals(1, result.constantValueLeaks)
        assertEquals("初值还是明文才算通道失效", 1, result.constantValueStillInStaticValues)
    }

    /** 字段初值已换成密文 → 不算 ConstantValue 通道失效（哪怕别处还有副本）。 */
    @Test
    fun constantValueChannelIsCleanWhenFieldValueBecameCipher() {
        val fieldSecret = "constant_from_field"
        val dex = dexWithFieldValue(fieldValue = "ciphertext", poolStrings = listOf(fieldSecret))
        val manifest = StringEncryptionLeakCheck.Manifest(
            constantValueDigests = setOf(StringEncryptionLeakCheck.digestOf(fieldSecret)),
        )

        val result = StringEncryptionLeakCheck.inspect(apk(dex), manifest)

        assertEquals("密文之外还有副本，算覆盖率问题", 1, result.constantValueLeaks)
        assertEquals("但字段初值已经不是明文", 0, result.constantValueStillInStaticValues)
    }

    /**
     * 残留要能归因到**类**。
     *
     * 只有总数看不出该不该扩加密范围：39 条散在 39 个类，和堆在 2 个类，处理方式完全不同。
     */
    @Test
    fun attributesLeaksToClasses() {
        val secret = "secret_in_code"
        val manifest = manifestOf(StringEncryptionLeakCheck.digestOf(secret))

        val result = StringEncryptionLeakCheck.inspect(apk(dexWith(listOf(secret))), manifest)

        assertEquals(mapOf("Lp/P;" to 1), result.leakedByClass)
    }

    /**
     * ConstantValue 的密文出现在普通方法里 → 判定为 R8 把初值传播到了读取点。
     *
     * 那意味着运行时读到的是密文；这条断言是给新通道配的，防止"加密成功但语义坏了"。
     */
    @Test
    fun detectsConstantPropagationIntoCallsites() {
        val cipher = "CIPHER-TEXT-ABCDEF"
        val manifest = StringEncryptionLeakCheck.Manifest(
            constantCipherDigests = setOf(StringEncryptionLeakCheck.digestOf(cipher)),
        )

        val result = StringEncryptionLeakCheck.inspect(
            apk(dexWith(listOf(cipher), methodName = "m")),
            manifest,
        )

        assertEquals("方法体里出现密文 = 常量传播", 1, result.cipherOutsideClinit)
    }

    /** 密文只出现在 `<clinit>` 里（正常）→ 不算传播。 */
    @Test
    fun clinitOnlyCipherIsNotPropagation() {
        val cipher = "CIPHER-TEXT-ABCDEF"
        val manifest = StringEncryptionLeakCheck.Manifest(
            constantCipherDigests = setOf(StringEncryptionLeakCheck.digestOf(cipher)),
        )

        val result = StringEncryptionLeakCheck.inspect(
            apk(dexWith(listOf(cipher), methodName = "<clinit>")),
            manifest,
        )

        assertEquals(0, result.cipherOutsideClinit)
    }

    /** A leak in project scope is a real gate failure; only external same-value copies are diagnostic. */
    @Test
    fun classifiesLeaksByProjectScope() {
        val secret = "shared_secret_value"
        val manifest = manifestOf(StringEncryptionLeakCheck.digestOf(secret))
        val scope = ProjectScope(packagePrefixes = listOf("com.example.app."))

        val inScope = StringEncryptionLeakCheck.inspect(
            apk(dexWith(listOf(secret), classType = "Lcom/example/app/Inside;")), manifest, scope,
        )
        assertEquals(1, inScope.leakedDigests.size)
        assertEquals(1, inScope.inScopeLeaked)
        assertEquals(0, inScope.externalLeaked)

        val external = StringEncryptionLeakCheck.inspect(
            apk(dexWith(listOf(secret), classType = "Lcom/thirdparty/Outside;")), manifest, scope,
        )
        assertEquals(1, external.leakedDigests.size)
        assertEquals(0, external.inScopeLeaked)
        assertEquals(1, external.externalLeaked)
    }

    /** With source-residual metadata, only encryption-stage residues fail; R8-inlined copies do not. */
    @Test
    fun sourceResidualsChangeLeakAttribution() {
        val secret = "r8_inlined_same_value"
        val digest = StringEncryptionLeakCheck.digestOf(secret)
        val scope = ProjectScope(packagePrefixes = listOf("com.example.app."))
        val apk = apk(dexWith(listOf(secret), classType = "Lcom/example/app/Inside;"))

        val noResidual = StringEncryptionLeakCheck.Manifest(
            digests = setOf(digest),
            sourceResidualChecked = true,
        )
        val downstream = StringEncryptionLeakCheck.inspect(apk, noResidual, scope)
        assertEquals(0, downstream.inScopeLeaked)
        assertEquals(1, downstream.projectPackageLeaked)
        assertEquals(0, downstream.externalLeaked)

        val withResidual = noResidual.copy(
            sourceResiduals = mapOf("Lcom/example/app/Inside;" to setOf(digest)),
        )
        val sourceLeak = StringEncryptionLeakCheck.inspect(apk, withResidual, scope)
        assertEquals(1, sourceLeak.inScopeLeaked)
    }

    @Test
    fun classifiesConstantValueLeaksByProjectScope() {
        val fieldSecret = "constant_value_scope_check"
        val manifest = StringEncryptionLeakCheck.Manifest(
            constantValueDigests = setOf(StringEncryptionLeakCheck.digestOf(fieldSecret)),
        )
        val scope = ProjectScope(packagePrefixes = listOf("com.example.app."))

        val inside = StringEncryptionLeakCheck.inspect(
            apk(dexWithFieldValue(fieldSecret, listOf(fieldSecret), "Lcom/example/app/F;")), manifest, scope,
        )
        assertEquals(1, inside.constantValueStillInStaticValues)
        assertEquals(1, inside.inScopeLeaked)

        val outside = StringEncryptionLeakCheck.inspect(
            apk(dexWithFieldValue(fieldSecret, listOf(fieldSecret), "Lcom/thirdparty/F;")), manifest, scope,
        )
        assertEquals(0, outside.constantValueStillInStaticValues)
        assertEquals(0, outside.inScopeLeaked)
        assertEquals(1, outside.externalLeaked)
        assertEquals(1, outside.constantValueExternalCopies)
    }

    @Test
    fun r8MappingContributesRenamedProjectClassesToScope() {
        val dir = tempDir("scope-map")
        val mapping = File(dir, "mapping.txt").apply {
            writeText("com.example.app.Original -> a.b:\ncom.thirdparty.Other -> c.d:\n")
        }

        val scope = StringEncryptionLeakCheck.scopeForDex(mapping, listOf("com.example.app."))

        assertTrue("renamed project class must be in scope", scope.contains("La/b;"))
        assertTrue("kept project class must be in scope by prefix", scope.contains("Lcom/example/app/Kept;"))
        assertFalse("third-party class must not be in scope", scope.contains("Lc/d;"))
    }

    @Test
    fun scopeAwareFailGateRejectsSourceResidualButAllowsDownstreamCopies() {
        val secret = "gate_scope_secret"
        val digest = StringEncryptionLeakCheck.digestOf(secret)
        val scope = ProjectScope(packagePrefixes = listOf("com.example.app."))
        val logger = Logging.getLogger(StringEncryptionLeakCheckTest::class.java)

        val failManifestObj = StringEncryptionLeakCheck.Manifest(
            digests = setOf(digest),
            sourceResiduals = mapOf("Lcom/example/app/Inside;" to setOf(digest)),
            sourceResidualChecked = true,
        )
        val failDir = tempDir("gate-fail")
        val failManifest = File(failDir, "plaintext-digests.txt").apply {
            writeText("resv:1\n$digest\nres:Lcom/example/app/Inside;:$digest\n")
        }
        val error = try {
            warnIfStringEncryptionLeaks(
                apk = apk(dexWith(listOf(secret), classType = "Lcom/example/app/Inside;")),
                manifest = failManifestObj,
                logger = logger,
                stringEncryptEnabled = true,
                gate = "fail",
                manifestFile = failManifest,
                scope = scope,
            )
            null
        } catch (e: org.gradle.api.GradleException) {
            e
        }
        assertNotNull("source residual must fail the strict gate", error)
        val failReport = File(failDir, "string-gate-report.txt").readText()
        assertTrue(failReport, failReport.contains("status=FAIL"))
        assertTrue(failReport, failReport.contains("inScopeLeaked=1"))
        assertTrue(failReport, failReport.contains("externalLeaked=0"))

        // Same project class but no source residual: only R8-inlined/downstream copy.
        val downstreamManifestObj = StringEncryptionLeakCheck.Manifest(
            digests = setOf(digest),
            sourceResidualChecked = true,
        )
        val downstreamDir = tempDir("gate-downstream")
        val downstreamManifest = File(downstreamDir, "plaintext-digests.txt").apply {
            writeText("resv:1\n$digest\n")
        }
        try {
            warnIfStringEncryptionLeaks(
                apk = apk(dexWith(listOf(secret), classType = "Lcom/example/app/Inside;")),
                manifest = downstreamManifestObj,
                logger = logger,
                stringEncryptEnabled = true,
                gate = "fail",
                manifestFile = downstreamManifest,
                scope = scope,
            )
        } catch (e: org.gradle.api.GradleException) {
            throw AssertionError("downstream copy must not fail the strict gate", e)
        }
        val downstreamReport = File(downstreamDir, "string-gate-report.txt").readText()
        assertTrue(downstreamReport, downstreamReport.contains("status=PASS_WITH_WARNINGS"))
        assertTrue(downstreamReport, downstreamReport.contains("inScopeLeaked=0"))
        assertTrue(downstreamReport, downstreamReport.contains("projectPackageLeaked=1"))
        assertTrue(downstreamReport, downstreamReport.contains("externalLeaked=0"))

        // External-only copy: no project-package occurrence at all.
        val externalManifestObj = StringEncryptionLeakCheck.Manifest(
            digests = setOf(digest),
            sourceResidualChecked = true,
        )
        val externalDir = tempDir("gate-external")
        val externalManifest = File(externalDir, "plaintext-digests.txt").apply {
            writeText("resv:1\n$digest\n")
        }
        try {
            warnIfStringEncryptionLeaks(
                apk = apk(dexWith(listOf(secret), classType = "Lcom/thirdparty/Outside;")),
                manifest = externalManifestObj,
                logger = logger,
                stringEncryptEnabled = true,
                gate = "fail",
                manifestFile = externalManifest,
                scope = scope,
            )
        } catch (e: org.gradle.api.GradleException) {
            throw AssertionError("external-only copy must not fail the strict gate", e)
        }
        val externalReport = File(externalDir, "string-gate-report.txt").readText()
        assertTrue(externalReport, externalReport.contains("status=PASS_WITH_WARNINGS"))
        assertTrue(externalReport, externalReport.contains("inScopeLeaked=0"))
        assertTrue(externalReport, externalReport.contains("projectPackageLeaked=0"))
        assertTrue(externalReport, externalReport.contains("externalLeaked=1"))
    }

    private fun tempDir(tag: String): File = java.nio.file.Files.createTempDirectory("molt-leak-$tag").toFile()

    /** 构造带 static 字段常量值的 dex。 */
    private fun dexWithFieldValue(
        fieldValue: String,
        poolStrings: List<String>,
        classType: String = "Lp/F;",
    ): ByteArray {
        val instructions = mutableListOf<org.jf.dexlib2.iface.instruction.Instruction>()
        poolStrings.forEach { v ->
            instructions += ImmutableInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference(v))
        }
        instructions += ImmutableInstruction10x(Opcode.RETURN_VOID)
        val method = ImmutableMethod(
            classType, "m", emptyList(), "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null, null,
            ImmutableMethodImplementation(1, instructions, emptyList(), emptyList()),
        )
        val field = org.jf.dexlib2.immutable.ImmutableField(
            classType,
            "CONST",
            "Ljava/lang/String;",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value or AccessFlags.FINAL.value,
            org.jf.dexlib2.immutable.value.ImmutableStringEncodedValue(fieldValue),
            null,
            null,
        )
        val classDef = ImmutableClassDef(
            classType, AccessFlags.PUBLIC.value, "Ljava/lang/Object;",
            emptyList(), null, emptySet(), listOf(field), listOf(method),
        )
        val pool = DexPool(Opcodes.getDefault())
        pool.internClass(classDef)
        val store = MemoryDataStore()
        pool.writeTo(store)
        return store.data
    }

}
