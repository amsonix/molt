package io.github.amsonix.molt.internal.jar

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodNode
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

class JarStringEncryptTest {

    /** 造一个 fixture/StringHolder.greeting() 返回明文 "hello-molt-string-encryption"。 */
    private fun stringHolderClass(plain: String): ByteArray {
        val node = ClassNode().apply {
            name = "fixture/StringHolder"
            superName = "java/lang/Object"
            access = Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER
            version = Opcodes.V1_8
            methods.add(MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "greeting", "()Ljava/lang/String;", null, null).apply {
                instructions.add(LdcInsnNode(plain))
                instructions.add(org.objectweb.asm.tree.InsnNode(Opcodes.ARETURN))
                maxStack = 1
                maxLocals = 0
            })
        }
        val w = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        node.accept(w)
        return w.toByteArray()
    }

    @Test
    fun encryptedStringDecryptsOnRealJvm() {
        val plain = "hello-molt-string-encryption"
        val input = File.createTempFile("jar-plain", ".jar")
        JarOutputStream(input.outputStream().buffered()).use { out ->
            out.putNextEntry(JarEntry("fixture/StringHolder.class"))
            out.write(stringHolderClass(plain))
            out.closeEntry()
        }
        val output = File.createTempFile("jar-encrypted", ".jar")
        val config = JarClassObfuscator.Config(
            stringEncryptEnabled = true,
            seed = 7,
            projectPackagePrefixes = listOf("fixture"),
        )
        val result = JarClassObfuscator.obfuscate(input, output, config)

        assertTrue("应有字符串被加密", result.encryptedStrings > 0)
        assertTrue("helper class 应打进 jar", JarFile(output).getJarEntry("molt/jvm/StringFog.class") != null)
        val encryptedBytes = JarFile(output).use { j ->
            j.getInputStream(j.getJarEntry("fixture/StringHolder.class")).use { it.readBytes() }
        }
        assertFalse("明文不应出现在加密后的 class 里", String(encryptedBytes, Charsets.ISO_8859_1).contains(plain))

        // 真实 JVM：用 URLClassLoader 加载加密后的 jar，反射调用 greeting()，断言返回原文明文。
        val loader = java.net.URLClassLoader(arrayOf(output.toURI().toURL()), null)
        val cls = loader.loadClass("fixture.StringHolder")
        val actual = cls.getMethod("greeting").invoke(null) as String
        assertEquals("运行期必须解出原文", plain, actual)
        loader.close()
    }

    @Test
    fun perSiteKeyGivesEachOccurrenceItsOwnCiphertextAndDecrypts() {
        val plain = "per-site-jar-secret"
        val node = ClassNode().apply {
            name = "fixture/PerSiteHolder"
            superName = "java/lang/Object"
            access = Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER
            version = Opcodes.V1_8
            listOf("first", "second").forEach { name ->
                methods.add(MethodNode(
                    Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, name, "()Ljava/lang/String;", null, null,
                ).apply {
                    instructions.add(LdcInsnNode(plain))
                    instructions.add(org.objectweb.asm.tree.InsnNode(Opcodes.ARETURN))
                    maxStack = 1
                    maxLocals = 0
                })
            }
        }
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        node.accept(writer)
        val input = File.createTempFile("jar-persite-in", ".jar")
        JarOutputStream(input.outputStream().buffered()).use { out ->
            out.putNextEntry(JarEntry("fixture/PerSiteHolder.class"))
            out.write(writer.toByteArray())
            out.closeEntry()
        }
        val output = File.createTempFile("jar-persite-out", ".jar")
        val config = JarClassObfuscator.Config(
            stringEncryptEnabled = true,
            seed = 7,
            keyHex = "6a09e667f3bcc908b2fb1366ea957d3e",
            perSitePatterns = listOf("per-site"),
            projectPackagePrefixes = listOf("fixture"),
        )
        JarClassObfuscator.obfuscate(input, output, config)

        val transformed = JarFile(output).use { j ->
            j.getInputStream(j.getJarEntry("fixture/PerSiteHolder.class")).use { it.readBytes() }
        }
        val reader = ClassNode()
        ClassReader(transformed).accept(reader, 0)
        val ciphertexts = reader.methods.flatMap { it.instructions.toArray().toList() }
            .filterIsInstance<LdcInsnNode>()
            .mapNotNull { it.cst as? String }
            .filter { it.length == plain.length + 4 }
        assertEquals("two sites should produce two ciphertexts", 2, ciphertexts.distinct().size)

        // 真实 JVM 加载并调用两个站点，都必须还原原文。
        val loader = java.net.URLClassLoader(arrayOf(output.toURI().toURL()), null)
        val cls = loader.loadClass("fixture.PerSiteHolder")
        assertEquals(plain, cls.getMethod("first").invoke(null) as String)
        assertEquals(plain, cls.getMethod("second").invoke(null) as String)
        loader.close()
    }

    @Test
    fun noEncryptionWhenDisabled() {
        val plain = "hello-molt-string-encryption"
        val input = File.createTempFile("jar-plain", ".jar")
        JarOutputStream(input.outputStream().buffered()).use { out ->
            out.putNextEntry(JarEntry("fixture/StringHolder.class"))
            out.write(stringHolderClass(plain))
            out.closeEntry()
        }
        val output = File.createTempFile("jar-noenc", ".jar")
        val result = JarClassObfuscator.obfuscate(input, output, JarClassObfuscator.Config(stringEncryptEnabled = false))
        assertEquals(0, result.encryptedStrings)
        assertArrayEquals(
            JarFile(input).use { it.getInputStream(it.getJarEntry("fixture/StringHolder.class")).readBytes() },
            JarFile(output).use { it.getInputStream(it.getJarEntry("fixture/StringHolder.class")).readBytes() },
        )
    }
}
