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

    @Test
    fun rewritesStyleableCompositeNamesInRTxt() {
        val dir = Files.createTempDirectory("molt-aar-styleable").toFile()
        val aar = File(dir, "in.aar")
        ZipOutputStream(aar.outputStream().buffered()).use { zip ->
            zip.add(
                "res/values/attrs.xml",
                """<resources><declare-styleable name="LibraryView"><attr name="fullscreenBackgroundColor" format="color" /><attr name="fullscreenTextColor" format="color" /></declare-styleable></resources>""",
            )
            zip.add(
                "R.txt",
                """
                int[] styleable LibraryView { 0x0, 0x0 }
                int styleable LibraryView_fullscreenBackgroundColor 0
                int styleable LibraryView_fullscreenTextColor 1
                int attr fullscreenBackgroundColor 0x0
                """.trimIndent(),
            )
        }

        val result = AarResourceRenamer.buildMapping(aar, 7, emptyList())
        val styleableNew = result.entries.first { it.key == "styleable/LibraryView" }.obfuscatedName
        val attrBgNew = result.entries.first { it.key == "attr/fullscreenBackgroundColor" }.obfuscatedName
        assertTrue(result.styleableFields.containsKey("styleable/LibraryView_fullscreenBackgroundColor"))

        AarResourceRenamer.patchZipInPlace(aar, result)
        ZipFile(aar).use { zip ->
            val rTxt = zip.getInputStream(zip.getEntry("R.txt")).use { it.readBytes().toString(Charsets.UTF_8) }
            assertFalse(rTxt.contains("LibraryView_fullscreenBackgroundColor"))
            assertTrue(rTxt.contains("int[] styleable $styleableNew"))
            assertTrue(rTxt.contains("${styleableNew}_$attrBgNew"))
        }
    }

    /**
     * `<style>` 块内的 `<item name="android:background">` 是**样式属性赋值**，不是资源声明，
     * 不能进入改名映射（否则会产出 link 时报 `style attribute not found` 的坏 AAR）；
     * 而 `<item name="x" type="id"/>` 带显式 type，才是真正的资源声明。
     */
    @Test
    fun doesNotRenameStyleItemsButHandlesTypedItems() {
        val dir = Files.createTempDirectory("molt-aar-style-item").toFile()
        val aar = File(dir, "in.aar")
        ZipOutputStream(aar.outputStream().buffered()).use { zip ->
            zip.add(
                "res/values/values.xml",
                """
                <resources>
                    <color name="brand_color">#FF0000</color>
                    <attr name="tint" format="color" />
                    <item name="custom_id" type="id" />
                    <style name="LibTheme">
                        <item name="android:background">@color/brand_color</item>
                        <item name="tint">@color/brand_color</item>
                    </style>
                </resources>
                """.trimIndent(),
            )
            zip.add(
                "R.txt",
                """
                int color brand_color 0x0
                int attr tint 0x0
                int id custom_id 0x0
                int style LibTheme 0x0
                """.trimIndent(),
            )
        }

        val result = AarResourceRenamer.buildMapping(aar, 7, emptyList())
        assertEquals(
            setOf("color/brand_color", "attr/tint", "id/custom_id", "style/LibTheme"),
            result.entries.map { it.key }.toSet(),
        )

        AarResourceRenamer.patchZipInPlace(aar, result)
        fun newName(key: String) = result.entries.first { it.key == key }.obfuscatedName
        ZipFile(aar).use { zip ->
            val values = zip.read("res/values/values.xml")
            assertTrue(
                "style 内的 android:background 必须保持原样",
                values.contains("""<item name="android:background">"""),
            )
            assertTrue(
                "style 内引用本模块 attr 的 <item> 必须随 attr 改名",
                values.contains("""<item name="${newName("attr/tint")}">"""),
            )
            assertTrue(
                "带 type 的 <item> 必须按其 type 改名",
                values.contains("""<item name="${newName("id/custom_id")}" type="id" />"""),
            )
            assertTrue(
                "style 本身仍需改名",
                values.contains("""<style name="${newName("style/LibTheme")}">"""),
            )
            val rTxt = zip.read("R.txt")
            assertTrue("R.txt 的 id 条目必须改名", rTxt.contains("int id ${newName("id/custom_id")} 0x0"))
            assertTrue("R.txt 的 style 条目必须改名", rTxt.contains("int style ${newName("style/LibTheme")} 0x0"))
            assertFalse("R.txt 不得出现 item/ 伪类型", rTxt.contains("item/"))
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
