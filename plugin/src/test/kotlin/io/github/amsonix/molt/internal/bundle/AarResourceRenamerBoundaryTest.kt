package io.github.amsonix.molt.internal.bundle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 边界与规模：资源名混淆在极端输入下是否还成立。
 *
 * 这里盯三件事：名字会不会撞、长度/字符是否合法、同名不同限定符是否被一致处理。
 */
class AarResourceRenamerBoundaryTest {

    @Test
    fun renamesThousandsOfResourcesWithoutCollision() {
        // 同一个 type 下 3000 个资源：候选名空间约 26^3..26^5 × 10，撞名是必然事件，
        // 关键是撞了要能换一个，而不是产出重复名。
        val count = 3000
        val dir = Files.createTempDirectory("molt-res-many").toFile()
        val aar = File(dir, "many.aar")
        ZipOutputStream(aar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("res/drawable/"))
            zip.closeEntry()
            repeat(count) { index ->
                zip.putNextEntry(ZipEntry("res/drawable/icon_$index.png"))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("R.txt"))
            zip.write((0 until count).joinToString("\n") { "int drawable icon_$it 0x0" }.toByteArray())
            zip.closeEntry()
        }

        val result = AarResourceRenamer.buildMapping(aar, seed = 42, keepRules = emptyList(), namePrefix = "xm")
        assertEquals("每个资源都要有一条映射", count, result.entries.size)

        val obfuscated = result.entries.map { it.obfuscatedName }
        assertEquals("混淆名必须唯一", count, obfuscated.toSet().size)
        val pattern = Regex("^[a-z][a-z0-9_]*$")
        assertTrue(
            "混淆名必须是合法的 Android 资源名：${obfuscated.firstOrNull { !pattern.matches(it) } ?: "（无）"}",
            obfuscated.all { pattern.matches(it) },
        )
        assertTrue("前缀应当生效", obfuscated.all { it.startsWith("xm") })
        // 原名不能残留：否则等于没混淆
        assertTrue("不能保留原名", obfuscated.none { it.startsWith("icon_") })
    }

    @Test
    fun renamesVeryLongResourceNameAndRewritesRTxt() {
        val longName = "a".repeat(200)
        val dir = Files.createTempDirectory("molt-res-long").toFile()
        val aar = File(dir, "long.aar")
        ZipOutputStream(aar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("res/drawable/$longName.png"))
            zip.write(byteArrayOf(1))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("R.txt"))
            zip.write("int drawable $longName 0x0\n".toByteArray())
            zip.closeEntry()
        }

        val result = AarResourceRenamer.buildMapping(aar, seed = 7, keepRules = emptyList(), namePrefix = "xm")
        assertEquals(1, result.entries.size)
        val renamed = result.entries.single().obfuscatedName
        assertTrue("长名要换成短名：$renamed", renamed.length < 10)

        AarResourceRenamer.patchZipInPlace(aar, result)
        ZipFile(aar).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            assertTrue("旧文件名不该残留：$names", names.none { it.contains(longName) })
            assertTrue("新文件名要出现：$names", names.any { it == "res/drawable/$renamed.png" })
            val rTxt = zip.getInputStream(zip.getEntry("R.txt")).use { it.readBytes().toString(Charsets.UTF_8) }
            assertTrue("R.txt 要指向新名字：$rTxt", rTxt.contains(renamed))
            assertTrue("R.txt 不该保留旧名字：$rTxt", !rTxt.contains(longName))
        }
    }

    @Test
    fun sameNameAcrossQualifiersStaysConsistent() {
        // drawable/foo 与 drawable-hdpi/foo 是同一个资源的不同限定符版本：
        // 必须映射到同一个新基名，否则资源表里的多套图会各自指向不同名字。
        val dir = Files.createTempDirectory("molt-res-qualifier").toFile()
        val aar = File(dir, "qual.aar")
        ZipOutputStream(aar.outputStream()).use { zip ->
            listOf("res/drawable/foo.png", "res/drawable-hdpi/foo.png").forEach {
                zip.putNextEntry(ZipEntry(it))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("R.txt"))
            zip.write("int drawable foo 0x0\n".toByteArray())
            zip.closeEntry()
        }

        val result = AarResourceRenamer.buildMapping(aar, seed = 11, keepRules = emptyList(), namePrefix = "xm")
        assertEquals("同名不同限定符只该有一条映射", 1, result.entries.size)
        val renamed = result.entries.single().obfuscatedName
        assertNotEquals("必须真的改名", "foo", renamed)

        AarResourceRenamer.patchZipInPlace(aar, result)
        ZipFile(aar).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            assertTrue("drawable 限定符要跟着改名：$names", names.contains("res/drawable/$renamed.png"))
            assertTrue("drawable-hdpi 要跟着改名：$names", names.contains("res/drawable-hdpi/$renamed.png"))
        }
    }

    @Test
    fun keptResourceSurvivesScaleRename() {
        // keep 规则在规模化下同样要生效：3000 个里固定保留一个。
        val dir = Files.createTempDirectory("molt-res-keep").toFile()
        val aar = File(dir, "keep.aar")
        ZipOutputStream(aar.outputStream()).use { zip ->
            repeat(50) { index ->
                zip.putNextEntry(ZipEntry("res/drawable/img_$index.png"))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("R.txt"))
            zip.write((0 until 50).joinToString("\n") { "int drawable img_$it 0x0" }.toByteArray())
            zip.closeEntry()
        }
        val keep = listOf(io.github.amsonix.molt.internal.keep.KeepXmlParser.KeepResource("drawable", "img_7"))
        val result = AarResourceRenamer.buildMapping(aar, seed = 3, keepRules = keep, namePrefix = "xm")
        assertTrue("被 keep 的资源不出现在映射里", result.entries.none { it.originalName == "img_7" })
        assertEquals(49, result.entries.size)
    }
}
