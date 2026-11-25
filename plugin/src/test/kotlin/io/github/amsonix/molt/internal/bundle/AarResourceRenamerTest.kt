package io.github.amsonix.molt.internal.bundle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes.ACC_FINAL
import org.objectweb.asm.Opcodes.ACC_PUBLIC
import org.objectweb.asm.Opcodes.ACC_STATIC
import org.objectweb.asm.Opcodes.V1_8
import java.io.File
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class AarResourceRenamerTest {

    @Test
    fun renamesResEntriesReferencesRTxtAndRClassFields() {
        val dir = Files.createTempDirectory("molt-aar-res-renamer").toFile()
        val aar = File(dir, "in.aar")
        val classesJar = File(dir, "classes.jar")
        generateRClassJar(classesJar)

        ZipOutputStream(aar.outputStream().buffered()).use { zip ->
            zip.add("res/values/strings.xml", """<resources><string name="app_name">App</string></resources>""")
            zip.add("res/layout/main.xml", """<FrameLayout android:text="@string/app_name" />""")
            zip.add("res/drawable/ic_logo.xml", """<shape />""")
            zip.add("R.txt", "public string app_name 0x7f0d0000\npublic drawable ic_logo 0x7f020000\n")
            zip.add("classes.jar", classesJar.readBytes())
        }

        val result = AarResourceRenamer.buildMapping(aar, 7, emptyList())
        // string/app_name + drawable/ic_logo + layout/main（文件名也是资源名）
        assertEquals(3, result.entries.size)
        val stringName = result.entries.first { it.type == "string" }.obfuscatedName
        val drawableName = result.entries.first { it.type == "drawable" }.obfuscatedName
        val layoutName = result.entries.first { it.type == "layout" }.obfuscatedName

        AarResourceRenamer.patchZipInPlace(aar, result)

        ZipFile(aar).use { zip ->
            val values = zip.read("res/values/strings.xml")
            assertTrue(values.contains("name=\"$stringName\""))
            assertFalse(values.contains("name=\"app_name\""))
            val layout = zip.read("res/layout/$layoutName.xml")
            assertTrue(layout.contains("@string/$stringName"))
            assertTrue(zip.getEntry("res/drawable/$drawableName.xml") != null)
            assertFalse(zip.getEntry("res/drawable/ic_logo.xml") != null)
            val rTxt = zip.read("R.txt")
            assertTrue(rTxt.contains("public string $stringName 0x7f0d0000"))
            assertTrue(rTxt.contains("public drawable $drawableName 0x7f020000"))
        }

        // R 类字段由 AarClassRenamer 通过 fieldMapping 改写
        val patchedClasses = File(dir, "classes-out.jar")
        AarClassRenamer.rewriteJar(
            classesJar,
            patchedClasses,
            io.github.amsonix.molt.internal.rename.RenameMapping.fromForward(emptyMap()),
            result.fieldMapping,
        )
        JarFile(patchedClasses).use { jar ->
            val bytes = jar.getInputStream(jar.getJarEntry("com/example/lib/R\$string.class")).use { it.readBytes() }
            val fields = ClassReader(bytes).let { reader ->
                val names = mutableListOf<String>()
                reader.accept(object : org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                    override fun visitField(
                        access: Int,
                        name: String?,
                        descriptor: String?,
                        signature: String?,
                        value: Any?,
                    ): org.objectweb.asm.FieldVisitor? {
                        name?.let { names += it }
                        return super.visitField(access, name, descriptor, signature, value)
                    }
                }, 0)
                names
            }
            assertTrue(fields.contains(stringName))
            assertFalse(fields.contains("app_name"))
        }
    }

    private fun generateRClassJar(output: File) {
        val writer = ClassWriter(0)
        writer.visit(V1_8, ACC_PUBLIC or ACC_FINAL, "com/example/lib/R\$string", null, "java/lang/Object", null)
        writer.visitField(ACC_PUBLIC or ACC_STATIC or ACC_FINAL, "app_name", "I", null, null).visitEnd()
        writer.visitEnd()
        JarOutputStream(output.outputStream().buffered()).use { jar ->
            jar.putNextEntry(JarEntry("com/example/lib/R\$string.class"))
            jar.write(writer.toByteArray())
            jar.closeEntry()
        }
    }

    private fun ZipOutputStream.add(path: String, content: String) {
        putNextEntry(ZipEntry(path))
        write(content.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun ZipOutputStream.add(path: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(path))
        write(bytes)
        closeEntry()
    }

    private fun ZipFile.read(path: String): String =
        getInputStream(getEntry(path)).use { it.readBytes().toString(Charsets.UTF_8) }
}
