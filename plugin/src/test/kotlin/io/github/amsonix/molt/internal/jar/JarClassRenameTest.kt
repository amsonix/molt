package io.github.amsonix.molt.internal.jar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

class JarClassRenameTest {

    private fun classBytes(internalName: String, greetReturn: String = "hi"): ByteArray {
        val node = ClassNode().apply {
            name = internalName
            superName = "java/lang/Object"
            access = Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER
            version = Opcodes.V1_8
            methods.add(MethodNode(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).apply {
                instructions.add(org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, 0))
                instructions.add(MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false))
                instructions.add(InsnNode(Opcodes.RETURN))
                maxStack = 1; maxLocals = 1
            })
            methods.add(MethodNode(Opcodes.ACC_PUBLIC, "greet", "()Ljava/lang/String;", null, null).apply {
                instructions.add(LdcInsnNode(greetReturn))
                instructions.add(InsnNode(Opcodes.ARETURN))
                maxStack = 1; maxLocals = 1
            })
        }
        val w = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        node.accept(w)
        return w.toByteArray()
    }

    @Test
    fun renamedClassAndReferencesWorkOnRealJvm() {
        // Caller.greet() 调用 Target.greet()；把 Target 改名，验证引用同步改写 + JVM 可加载执行。
        val callerBytes = run {
            val node = ClassNode().apply {
                name = "fixture/Caller"
                superName = "java/lang/Object"
                access = Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER
                version = Opcodes.V1_8
                methods.add(MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "call", "()Ljava/lang/String;", null, null).apply {
                    instructions.add(org.objectweb.asm.tree.TypeInsnNode(Opcodes.NEW, "fixture/Target"))
                    instructions.add(org.objectweb.asm.tree.InsnNode(Opcodes.DUP))
                    instructions.add(MethodInsnNode(Opcodes.INVOKESPECIAL, "fixture/Target", "<init>", "()V", false))
                    instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "fixture/Target", "greet", "()Ljava/lang/String;", false))
                    instructions.add(InsnNode(Opcodes.ARETURN))
                    maxStack = 2; maxLocals = 1
                })
            }
            val w = ClassWriter(ClassWriter.COMPUTE_FRAMES); node.accept(w); w.toByteArray()
        }

        val input = File.createTempFile("jar-rename-in", ".jar")
        JarOutputStream(input.outputStream().buffered()).use { out ->
            listOf("fixture/Caller.class" to callerBytes, "fixture/Target.class" to classBytes("fixture/Target", "renamed-ok")).forEach { (n, b) ->
                out.putNextEntry(JarEntry(n)); out.write(b); out.closeEntry()
            }
        }
        val output = File.createTempFile("jar-rename-out", ".jar")
        val config = JarClassObfuscator.Config(
            renameClasses = true,
            classMapping = mapOf("fixture/Target" to "fixture/Xa9"),
        )
        val result = JarClassObfuscator.obfuscate(input, output, config)

        assertEquals(1, result.renamedClasses)
        JarFile(output).use { j ->
            assertNull("旧类名应不存在", j.getJarEntry("fixture/Target.class"))
            assertNotNull("新类名应存在", j.getJarEntry("fixture/Xa9.class"))
        }

        val loader = java.net.URLClassLoader(arrayOf(output.toURI().toURL()), null)
        val caller = loader.loadClass("fixture.Caller")
        val actual = caller.getMethod("call").invoke(null) as String
        assertEquals("改名后引用应同步、JVM 执行正常", "renamed-ok", actual)
        loader.close()
    }
}
