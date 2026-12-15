package io.github.amsonix.molt.internal.bundle

import org.gradle.api.logging.Logging
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.FieldNode
import org.objectweb.asm.tree.MethodNode
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.zip.ZipOutputStream

/** AAR/JAR class-file 产物的泄漏扫描与门禁三态。 */
class ClassStringLeakGateTest {

    private val logger = Logging.getLogger(ClassStringLeakGateTest::class.java)

    private fun classJar(tag: String, plain: String?): File {
        val dir = File.createTempFile("classleak-$tag", "").apply { delete(); mkdirs() }
        val jar = File(dir, "classes.jar")
        val node = ClassNode().apply {
            name = "fixture/Holder"
            superName = "java/lang/Object"
            access = Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER
            version = Opcodes.V1_8
            methods.add(MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "get", "()Ljava/lang/String;", null, null).apply {
                instructions.add(LdcInsnNode(plain ?: "nothing-to-see"))
                instructions.add(org.objectweb.asm.tree.InsnNode(Opcodes.ARETURN))
                maxStack = 1
                maxLocals = 0
            })
        }
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        node.accept(writer)
        JarOutputStream(jar.outputStream().buffered()).use { out ->
            out.putNextEntry(JarEntry("fixture/Holder.class"))
            out.write(writer.toByteArray())
            out.closeEntry()
        }
        return jar
    }

    private fun manifest(vararg plain: String) = ClassStringEncryptionLeakCheck.manifestOf(
        plaintexts = plain.toSet(),
        constants = emptySet(),
        constantCiphers = emptySet(),
    )

    private fun emptyZip(tag: String): File = File.createTempFile("classleak-$tag", ".zip").apply {
        ZipOutputStream(outputStream().buffered()).use { it.finish() }
    }

    @Test
    fun reportsPlaintextInJar() {
        val jar = classJar("leak", "secret-in-jar")
        val result = ClassStringEncryptionLeakCheck.inspect(jar, manifest("secret-in-jar"))
        assertEquals(1, result.leakedDigests.size)
        assertEquals(1, result.leakedByClass.values.sum())
    }

    @Test
    fun cleanWhenPlaintextIsAbsent() {
        val jar = classJar("clean", "ciphertext-only")
        val result = ClassStringEncryptionLeakCheck.inspect(jar, manifest("secret-in-jar"))
        assertTrue(result.isClean)
    }

    @Test
    fun detectsConstantValueStillInStaticValues() {
        val dir = File.createTempFile("classleak-cv", "").apply { delete(); mkdirs() }
        val jar = File(dir, "classes.jar")
        val node = ClassNode().apply {
            name = "fixture/ConstantHolder"
            superName = "java/lang/Object"
            access = Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER
            version = Opcodes.V1_8
            fields.add(FieldNode(
                Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL,
                "VALUE", "Ljava/lang/String;", null, "constant-secret-value",
            ))
        }
        val w = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        node.accept(w)
        JarOutputStream(jar.outputStream().buffered()).use { out ->
            out.putNextEntry(JarEntry("fixture/ConstantHolder.class"))
            out.write(w.toByteArray())
            out.closeEntry()
        }
        val manifest = ClassStringEncryptionLeakCheck.manifestOf(
            plaintexts = emptySet(),
            constants = setOf("constant-secret-value"),
            constantCiphers = emptySet(),
        )
        val result = ClassStringEncryptionLeakCheck.inspect(jar, manifest)
        assertEquals(1, result.constantValueStillInStaticValues)
        assertEquals(1, result.leakedFromStaticValues)
    }

    @Test
    fun detectsCipherOutsideClinit() {
        val jar = classJar("cipher", "cipher-secret-value")
        val manifest = ClassStringEncryptionLeakCheck.manifestOf(
            plaintexts = emptySet(),
            constants = emptySet(),
            constantCiphers = setOf("cipher-secret-value"),
        )
        val result = ClassStringEncryptionLeakCheck.inspect(jar, manifest)
        assertEquals(1, result.cipherOutsideClinit)
    }

    @Test
    fun evidenceReuseSkipsRescanWhenEvidenceIsUnchanged() {
        val dir = File.createTempFile("classleak-reuse", "").apply { delete(); mkdirs() }
        val jar = classJar("reuse", "secret-in-jar")
        val manifest = manifest("secret-in-jar")
        val report = File(dir, "string-gate-report.txt")
        warnIfClassStringEncryptionLeaks(
            artifact = jar, manifest = manifest, logger = logger,
            stringEncryptEnabled = true, gate = "warn", reportFile = report,
        )
        report.appendText("marker=1\n")
        warnIfClassStringEncryptionLeaks(
            artifact = jar, manifest = manifest, logger = logger,
            stringEncryptEnabled = true, gate = "warn", reportFile = report,
        )
        assertTrue("reuse should leave the previous report untouched", report.readText().contains("marker=1"))
    }

    @Test
    fun gateWarnWritesPassWithWarningsForEmptyManifest() {
        val dir = File.createTempFile("classleak-warn", "").apply { delete(); mkdirs() }
        val report = File(dir, "string-gate-report.txt")
        warnIfClassStringEncryptionLeaks(
            artifact = emptyZip("warn"),
            manifest = StringEncryptionLeakCheck.Manifest(),
            logger = logger,
            stringEncryptEnabled = true,
            gate = "warn",
            reportFile = report,
        )
        val text = report.readText()
        assertTrue(text, text.contains("status=PASS_WITH_WARNINGS"))
        assertTrue(text, text.contains("gate=warn"))
        assertTrue(text, text.contains("evidence="))
    }

    @Test
    fun gateFailWritesFailReportAndThrows() {
        val dir = File.createTempFile("classleak-fail", "").apply { delete(); mkdirs() }
        val report = File(dir, "string-gate-report.txt")
        var threw = false
        try {
            warnIfClassStringEncryptionLeaks(
                artifact = emptyZip("fail"),
                manifest = StringEncryptionLeakCheck.Manifest(),
                logger = logger,
                stringEncryptEnabled = true,
                gate = "fail",
                reportFile = report,
            )
        } catch (_: org.gradle.api.GradleException) {
            threw = true
        }
        assertTrue("gate=fail must throw", threw)
        assertTrue(report.readText().contains("status=FAIL"))
    }
}
