package io.github.amsonix.molt.internal.transform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes.ASM9
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import javax.tools.ToolProvider

/** invokedynamic(StringConcatFactory) constants are a second class-file string channel. */
class StringConcatEncryptionTest {

    private val key = intArrayOf(0x1111, 0x2222, 0x3333, 0x4444)
    private val config = StringEncryptionConfig(
        fogDescriptor = "Lfog/F;",
        key = key,
        encryptableR8Types = emptySet(),
        projectPackagePrefixes = listOf("p."),
        excludeClassPatterns = emptyList(),
        keepStrings = emptyList(),
    )

    @Test
    fun encryptsConcatRecipeFragmentsAndRestoresAtRuntime() {
        val input = compileJava(
            "p/Concat.java",
            """
            package p;
            public class Concat {
                public static String join(String a, int b) {
                    return "prefix " + a + " mid " + b + " suffix";
                }
            }
            """
        )
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        val visitor = StringEncryptVisitor(writer, config, config.fogDescriptor, true)
        ClassReader(input).accept(visitor, 0)
        val bytes = writer.toByteArray()

        for (fragment in listOf("prefix ", " mid ", " suffix")) {
            assertTrue("fragment must be recorded for the gate: $fragment", visitor.encryptedPlaintexts.contains(fragment))
        }
        assertNoPlaintext(bytes, listOf("prefix ", " mid ", " suffix"))
        assertFalse("recipe must not remain in the class", String(bytes, Charsets.ISO_8859_1).contains("prefix "))

        val cls = load(mapOf("p/Concat" to bytes, "fog/F" to fogBytes()), "p.Concat")
        val result = cls.getMethod("join", String::class.java, Int::class.javaPrimitiveType).invoke(null, "X", 7)
        assertEquals("prefix X mid 7 suffix", result)
    }

    private fun assertNoPlaintext(bytes: ByteArray, fragments: List<String>) {
        var invokedynamic = 0
        val literals = ArrayList<Any?>()
        ClassReader(bytes).accept(
            object : ClassVisitor(ASM9) {
                override fun visitMethod(
                    access: Int,
                    name: String?,
                    descriptor: String?,
                    signature: String?,
                    exceptions: Array<out String?>?,
                ): MethodVisitor? = object : MethodVisitor(ASM9) {
                    override fun visitLdcInsn(value: Any?) {
                        literals += value
                    }
                    override fun visitInvokeDynamicInsn(
                        name: String?,
                        descriptor: String?,
                        bootstrapMethodHandle: org.objectweb.asm.Handle?,
                        vararg bootstrapMethodArguments: Any?,
                    ) {
                        invokedynamic++
                    }
                }
            },
            0,
        )
        assertEquals("concat call should be replaced", 0, invokedynamic)
        for (fragment in fragments) {
            assertFalse("plaintext must not remain in LDC: $fragment", literals.any { it == fragment })
        }
    }

    private fun compileJava(relPath: String, source: String): ByteArray {
        val dir = Files.createTempDirectory("molt-concat-").toFile()
        val src = File(dir, relPath)
        src.parentFile.mkdirs()
        src.writeText(source)
        val errors = ByteArrayOutputStream()
        val compiler = ToolProvider.getSystemJavaCompiler()
            ?: error("需要 JDK 才能编译 concat 夹具（当前运行在 JRE 上）")
        val rc = compiler.run(null, null, PrintStream(errors), "-d", dir.absolutePath, src.absolutePath)
        check(rc == 0) { "javac failed:\n$errors" }
        return File(dir, relPath.removeSuffix(".java") + ".class").readBytes()
    }

    private fun fogBytes(): ByteArray {
        val source = buildString {
            appendLine("package fog;")
            appendLine("public final class F {")
            appendLine(StringEncryptor.fogDecryptMethodSource(1))
            appendLine("}")
        }
        val dir = Files.createTempDirectory("molt-concat-fog-").toFile()
        val src = File(dir, "fog/F.java")
        src.parentFile.mkdirs()
        src.writeText(source)
        val errors = ByteArrayOutputStream()
        val compiler = ToolProvider.getSystemJavaCompiler()
            ?: error("需要 JDK 才能编译 fog 夹具（当前运行在 JRE 上）")
        val rc = compiler.run(null, null, PrintStream(errors), "-d", dir.absolutePath, src.absolutePath)
        check(rc == 0) { "fog source failed:\n$errors" }
        return File(dir, "fog/F.class").readBytes()
    }

    private fun load(classes: Map<String, ByteArray>, className: String): Class<*> {
        val loader = object : ClassLoader(StringConcatEncryptionTest::class.java.classLoader) {
            override fun findClass(name: String): Class<*> {
                val bytes = classes[name.replace('.', '/')] ?: throw ClassNotFoundException(name)
                return defineClass(name, bytes, 0, bytes.size)
            }
        }
        return Class.forName(className, true, loader)
    }
}
