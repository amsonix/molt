package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.analysis.ClassPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

class AndroidFrameworkClassProviderTest {
    private fun classBytes(
        name: String,
        superName: String,
        interfaces: Array<String> = emptyArray(),
        access: Int = Opcodes.ACC_PUBLIC,
    ): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, access, name, null, superName, interfaces)
        writer.visitEnd()
        return writer.toByteArray()
    }

    @Test
    fun readsClassHierarchyWithoutMethods() {
        val jar = Files.createTempFile("molt-boot-hierarchy", ".jar").toFile()
        try {
            JarOutputStream(FileOutputStream(jar)).use { out ->
                fun add(name: String, bytes: ByteArray) {
                    out.putNextEntry(JarEntry(name))
                    out.write(bytes)
                    out.closeEntry()
                }
                add(
                    "sample/Base.class",
                    classBytes("sample/Base", "java/lang/Object", arrayOf("java/io/Serializable")),
                )
                add("sample/Child.class", classBytes("sample/Child", "sample/Base"))
                add(
                    "java/lang/String.class",
                    classBytes("java/lang/String", "java/lang/Object", arrayOf("java/io/Serializable")),
                )
                add(
                    "sample/Iface.class",
                    classBytes(
                        "sample/Iface",
                        "java/lang/Object",
                        access = Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT,
                    ),
                )
            }

            val provider = AndroidFrameworkClassProvider.load(listOf(jar))
            val child = provider.getClassDef("Lsample/Child;")!!
            assertEquals("Lsample/Base;", child.superclass)
            assertTrue(child.interfaces.isEmpty())

            val base = provider.getClassDef("Lsample/Base;")!!
            assertEquals("Ljava/lang/Object;", base.superclass)
            assertEquals(listOf("Ljava/io/Serializable;"), base.interfaces)

            val iface = provider.getClassDef("Lsample/Iface;")!!
            assertTrue((iface.accessFlags and Opcodes.ACC_INTERFACE) != 0)
            assertNull("DEX interfaces have no superclass", iface.superclass)
            assertNull(provider.getClassDef("Lsample/Missing;"))

            // Boot classes like String must use the Android jar's hierarchy, not the host
            // JDK reflection hierarchy (which adds interfaces Android does not have).
            assertNotNull("basic classes must come from the boot jar", provider.getClassDef("Ljava/lang/String;"))

            // The header table is enough to construct a usable dexlib2 ClassPath.
            val classPath = ClassPath(provider)
            assertEquals("Lsample/Base;", classPath.getClass("Lsample/Child;").superclass)
        } finally {
            jar.delete()
        }
    }
}
