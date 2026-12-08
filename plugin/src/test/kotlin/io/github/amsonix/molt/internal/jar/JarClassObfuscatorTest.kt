package io.github.amsonix.molt.internal.jar

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

class JarClassObfuscatorTest {

    /** 造一个含两个直线方法（可平坦化）的 class 字节码。 */
    /** 带前向分支（多基本块、无回跳）的方法——skipLoops=true 下也能被 CFF 平坦化。 */
    private fun sampleClass(): ByteArray {
        val node = ClassNode().apply {
            name = "fixture/jar/Sample"
            superName = "java/lang/Object"
            access = Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER
            version = Opcodes.V1_8
            methods.add(MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "compute", "(I)I", null, null).apply {
                val skip = LabelNode()
                instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
                instructions.add(InsnNode(Opcodes.ICONST_1))
                instructions.add(InsnNode(Opcodes.IADD))
                instructions.add(VarInsnNode(Opcodes.ISTORE, 1))
                instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
                instructions.add(JumpInsnNode(Opcodes.IFLE, skip))
                instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
                instructions.add(InsnNode(Opcodes.IRETURN))
                instructions.add(skip)
                instructions.add(InsnNode(Opcodes.ICONST_0))
                instructions.add(InsnNode(Opcodes.IRETURN))
                maxStack = 2
                maxLocals = 2
            })
        }
        val w = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        node.accept(w)
        return w.toByteArray()
    }

    private fun jarWith(vararg entries: Pair<String, ByteArray>): File {
        val file = File.createTempFile("jar-obfuscate", ".jar")
        JarOutputStream(file.outputStream().buffered()).use { out ->
            entries.forEach { (name, bytes) ->
                out.putNextEntry(JarEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    private fun readEntry(jar: File, name: String): ByteArray? =
        JarFile(jar).use { j -> j.getJarEntry(name)?.let { j.getInputStream(it).use { s -> s.readBytes() } } }

    @Test
    fun cffTransformsClassAndPreservesOtherEntries() {
        val input = jarWith(
            "fixture/jar/Sample.class" to sampleClass(),
            "META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n".toByteArray(),
        )
        val output = File.createTempFile("jar-obfuscated", ".jar")
        val config = JarClassObfuscator.Config(
            cffEnabled = true,
            includeClasses = setOf("fixture/jar/Sample"),
            skipLoops = false,
        )

        val result = JarClassObfuscator.obfuscate(input, output, config)

        assertEquals("class 条目应被处理", 1, result.classCount)
        assertTrue("CFF 应真的平坦化方法: $result", result.methodCount > 0)
        val classIn = readEntry(input, "fixture/jar/Sample.class")!!
        val classOut = readEntry(output, "fixture/jar/Sample.class")!!
        assertTrue("class 字节应因 CFF 变化", !classIn.contentEquals(classOut))
        assertArrayEquals("非 class 条目原样保留",
            "Manifest-Version: 1.0\n".toByteArray(), readEntry(output, "META-INF/MANIFEST.MF"))
    }

    @Test
    fun disabledCffCopiesJarUnchanged() {
        val input = jarWith("fixture/jar/Sample.class" to sampleClass())
        val output = File.createTempFile("jar-unchanged", ".jar")
        val result = JarClassObfuscator.obfuscate(input, output, JarClassObfuscator.Config(cffEnabled = false))
        assertEquals(0, result.methodCount)
        assertArrayEquals(readEntry(input, "fixture/jar/Sample.class"), readEntry(output, "fixture/jar/Sample.class"))
    }

    @Test
    fun inPlaceReplacementWorks() {
        val input = jarWith("fixture/jar/Sample.class" to sampleClass())
        val before = readEntry(input, "fixture/jar/Sample.class")!!
        val config = JarClassObfuscator.Config(cffEnabled = true, includeClasses = setOf("fixture/jar/Sample"))
        val result = JarClassObfuscator.obfuscate(input, input, config)
        assertTrue("原地替换后 CFF 生效", !before.contentEquals(readEntry(input, "fixture/jar/Sample.class")))
    }
}
