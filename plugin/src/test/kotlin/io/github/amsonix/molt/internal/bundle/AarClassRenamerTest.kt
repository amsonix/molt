package io.github.amsonix.molt.internal.bundle

import io.github.amsonix.molt.internal.rename.RenameMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes.ACC_PUBLIC
import org.objectweb.asm.Opcodes.ALOAD
import org.objectweb.asm.Opcodes.INVOKESPECIAL
import org.objectweb.asm.Opcodes.RETURN
import org.objectweb.asm.Opcodes.V1_8
import java.io.File
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

class AarClassRenamerTest {

    @Test
    fun renamesClassEntryAndInternalReferences() {
        val dir = Files.createTempDirectory("molt-aar-class-renamer").toFile()
        val input = File(dir, "classes.jar")
        val original = generateClass("com/example/Sample")
        JarOutputStream(input.outputStream().buffered()).use { out ->
            out.putNextEntry(JarEntry("com/example/Sample.class"))
            out.write(original)
            out.closeEntry()
            out.putNextEntry(JarEntry("META-INF/MANIFEST.MF"))
            out.write("Manifest-Version: 1.0\n".toByteArray())
            out.closeEntry()
        }

        val output = File(dir, "out.jar")
        val result = AarClassRenamer.rewriteJar(
            input,
            output,
            RenameMapping.fromForward(mapOf("com.example.Sample" to "a.b.C")),
        )

        assertEquals(1, result.classCount)
        assertEquals(1, result.renamedCount)
        JarFile(output).use { jar ->
            val bytes = jar.getInputStream(jar.getJarEntry("a/b/C.class")).use { it.readBytes() }
            assertEquals("a/b/C", ClassReader(bytes).className)
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains("com/example/Sample"))
            assertNotNull(jar.getJarEntry("META-INF/MANIFEST.MF"))
        }
    }

    @Test
    fun keepsUnmappedClassesByteIdentical() {
        val dir = Files.createTempDirectory("molt-aar-class-renamer-keep").toFile()
        val input = File(dir, "classes.jar")
        val original = generateClass("com/example/KeepMe")
        JarOutputStream(input.outputStream().buffered()).use { out ->
            out.putNextEntry(JarEntry("com/example/KeepMe.class"))
            out.write(original)
            out.closeEntry()
        }

        val output = File(dir, "out.jar")
        val result = AarClassRenamer.rewriteJar(
            input,
            output,
            RenameMapping.fromForward(mapOf("com.example.Other" to "a.b.C")),
        )
        assertEquals(1, result.classCount)
        assertEquals(0, result.renamedCount)
        JarFile(output).use { jar ->
            val bytes = jar.getInputStream(jar.getJarEntry("com/example/KeepMe.class")).use { it.readBytes() }
            assertFalse(bytes.isEmpty())
            assertEquals(original.toList(), bytes.toList())
        }
    }

    private fun generateClass(internalName: String): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(V1_8, ACC_PUBLIC, internalName, null, "java/lang/Object", null)
        val init = writer.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null)
        init.visitCode()
        init.visitVarInsn(ALOAD, 0)
        init.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
        init.visitInsn(RETURN)
        init.visitMaxs(1, 1)
        init.visitEnd()
        writer.visitEnd()
        return writer.toByteArray()
    }
}
