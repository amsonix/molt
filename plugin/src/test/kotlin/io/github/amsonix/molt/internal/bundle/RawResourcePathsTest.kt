package io.github.amsonix.molt.internal.bundle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * `res/raw` 定位的回归：旧路径前缀在 release 产物里一条都命中不了
 * （AGP 资源优化把 `res/raw/x.txt` 扁平化成 `res/dz.txt`），必须按资源 id 连两段。
 */
class RawResourcePathsTest {

    @Test
    fun releaseFlattenedMapping_joinsRawNameAndFinalPathById() {
        val mapping = writeMapping(
            """
            res dir mapping:
                res -> res/ajb6


            res id mapping:
                0x7f070000 : raw/a -> rlrpr1
                0x7f070001 : raw/config -> rvju4
                0x7f070004 : raw/molt_raw_probe -> rblv2

            res entries path mapping:
                0x7f070000 : res/xm.json -> res/ajb6/rlrpr1.json
                0x7f070001 : res/P4.xml -> res/ajb6/rvju4.xml
                0x7f070004 : res/dz.txt -> res/ajb6/rblv2.txt
            """.trimIndent(),
        )

        val paths = RawResourcePaths.fromResourceMapping(
            mapping,
            listOf("config.xml", "molt_raw_probe.txt"),
        )

        assertEquals(setOf("res/ajb6/rvju4.xml", "res/ajb6/rblv2.txt"), paths)
    }

    @Test
    fun debugMapping_keepsLegacyRawPrefixWorking() {
        val mapping = writeMapping(
            """
            res id mapping:

            res entries path mapping:
                res/raw/molt_raw_probe.txt -> res/ajb6/rblv2.txt
            """.trimIndent(),
        )

        val paths = RawResourcePaths.fromResourceMapping(mapping, listOf("molt_raw_probe.txt"))

        assertEquals(setOf("res/ajb6/rblv2.txt"), paths)
    }

    @Test
    fun patternUsesOriginalNameAndExtension_notObfuscatedName() {
        val mapping = writeMapping(
            """
            res id mapping:
                0x7f070004 : raw/molt_raw_probe -> rblv2
                0x7f070001 : raw/config -> rvju4

            res entries path mapping:
                0x7f070004 : res/dz.txt -> res/ajb6/rblv2.txt
                0x7f070001 : res/P4.xml -> res/ajb6/rvju4.xml
            """.trimIndent(),
        )

        assertTrue(
            RawResourcePaths.fromResourceMapping(mapping, listOf("rblv2.txt")).isEmpty(),
        )
        assertTrue(
            RawResourcePaths.fromResourceMapping(mapping, listOf("molt_raw_probe.json")).isEmpty(),
        )
    }

    @Test
    fun aabMapping_addsModulePrefixAndUsesRQualifiedName() {
        val mapping = writeMapping(
            """
            res dir mapping:
                res/raw -> res/c

            res id mapping:
                0x7f070001 : com.example.shell.sample.R.raw.config -> com.example.shell.sample.R.raw.b

            res entries path mapping:
                0x7f070001 : base/res/raw/config.xml -> res/c/config.xml
            """.trimIndent(),
        )

        val entries = RawResourcePaths.entriesFromMapping(mapping, listOf("config.xml"))

        assertEquals(1, entries.size)
        assertEquals("base/res/c/config.xml", entries[0].finalPath)
        assertEquals("0x7f070001", entries[0].resourceId)
        assertEquals("config.xml", entries[0].fileName)
    }

    @Test
    fun entriesCarryResourceIdAndOriginalNameForDiagnostics() {
        val mapping = writeMapping(
            """
            res id mapping:
                0x7f070004 : raw/molt_raw_probe -> rblv2

            res entries path mapping:
                0x7f070004 : res/dz.txt -> res/ajb6/rblv2.txt
            """.trimIndent(),
        )

        val entry = RawResourcePaths.entriesFromMapping(mapping, listOf("molt_raw_probe.txt")).single()

        assertEquals("res/ajb6/rblv2.txt", entry.finalPath)
        assertEquals("0x7f070004", entry.resourceId)
        assertEquals("molt_raw_probe.txt", entry.fileName)
    }

    @Test
    fun bundlePrefixedNames_areStillRecognisedAsRaw() {
        val mapping = writeMapping(
            """
            res id mapping:
                0x7f070004 : base/raw/molt_raw_probe -> rblv2

            res entries path mapping:
                0x7f070004 : base/res/raw/molt_raw_probe.txt -> base/res/ajb6/rblv2.txt
            """.trimIndent(),
        )

        val paths = RawResourcePaths.fromResourceMapping(mapping, listOf("molt_raw_probe.txt"))

        assertEquals(setOf("base/res/ajb6/rblv2.txt"), paths)
    }

    private fun writeMapping(content: String): File =
        Files.createTempFile("raw-resource-paths-", ".txt").toFile().also { file ->
            // 映射文件真实格式：section 顶格、数据行以 tab 开头；源码里用 4 空格避免字面 tab
            file.writeText(content.replace(Regex("(?m)^ {4}"), "\t"))
            file.deleteOnExit()
        }
}
