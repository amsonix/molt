package io.github.amsonix.molt.internal.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class KeepXmlDiscoveryTest {

    @Test
    fun keepXmlFilesInResDirs_findsExistingKeepXml() {
        val root = createTempDir()
        val resDir = File(root, "main/res").apply { mkdirs() }
        val keepXml = File(resDir, "raw/keep.xml").apply {
            parentFile.mkdirs()
            writeText("<resources />")
        }

        val found = KeepXmlDiscovery.keepXmlFilesInResDirs(listOf(resDir))

        assertEquals(listOf(keepXml.canonicalFile), found.map { it.canonicalFile })
    }

    @Test
    fun keepXmlFilesInResDirs_ignoresMissingKeepXml() {
        val root = createTempDir()
        val resDir = File(root, "main/res").apply { mkdirs() }

        assertTrue(KeepXmlDiscovery.keepXmlFilesInResDirs(listOf(resDir)).isEmpty())
    }

    @Test
    fun keepXmlFilesInResDirs_findsCustomNamedKeepFilesByContent() {
        val root = createTempDir()
        val resDir = File(root, "main/res").apply { mkdirs() }
        val keepFile = File(resDir, "raw/keep_my_package.xml").apply {
            parentFile.mkdirs()
            writeText(
                """<resources xmlns:tools="http://schemas.android.com/tools" tools:keep="@layout/foo" />""",
            )
        }
        val discardFile = File(resDir, "raw/custom.keep.xml").apply {
            writeText(
                """<resources xmlns:tools="http://schemas.android.com/tools" tools:discard="@layout/bar" />""",
            )
        }
        val plainXml = File(resDir, "raw/config.xml").apply { writeText("<resources />") }

        val found = KeepXmlDiscovery.keepXmlFilesInResDirs(listOf(resDir))
        val foundPaths = found.map { it.canonicalFile }

        assertTrue(keepFile.canonicalFile in foundPaths)
        assertTrue(discardFile.canonicalFile in foundPaths)
        assertTrue(plainXml.canonicalFile !in foundPaths)
    }

    @Test
    fun keepXmlFilesInResDirs_deduplicatesSameFile() {
        val root = createTempDir()
        val resDir = File(root, "main/res").apply { mkdirs() }
        val keepXml = File(resDir, "raw/keep.xml").apply {
            parentFile.mkdirs()
            writeText("<resources />")
        }

        val found = KeepXmlDiscovery.keepXmlFilesInResDirs(listOf(resDir, resDir))

        assertEquals(1, found.size)
        assertEquals(keepXml.canonicalFile, found.single().canonicalFile)
    }
}
