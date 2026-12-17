package io.github.amsonix.molt.internal.bundle

import com.android.aapt.Resources
import io.github.amsonix.molt.internal.keep.KeepXmlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Random

class ApkResourceMappingWriterTest {

    @Test
    fun writer_recordsIdentityPathForKeptRawWithShortenedPath() {
        // AGP's resource path shortening has already moved raw/molt_raw_probe to res/dz.txt.
        // The resource is kept (name unchanged), so the APK plan has no path rewrite for it.
        val table = table(
            path = "res/dz.txt",
            rawName = "molt_raw_probe",
            packageId = 0x7f,
            typeId = 0x07,
            entryId = 0x04,
        )
        val plan = ApkResourceTableRewriter.createPlan(
            table,
            listOf(KeepXmlParser.KeepResource("raw", "molt_raw_probe")),
            "file",
            Random(7),
        )
        assertTrue(plan.filePathMap.isEmpty())

        val mappingFile = Files.createTempFile("apk-raw-mapping-", ".txt").toFile()
        mappingFile.deleteOnExit()
        ApkResourceMappingWriter.write(table, plan, mappingFile)

        val mappingText = mappingFile.readText()
        assertTrue(
            "kept raw path should still be linked to its resource id: $mappingText",
            mappingText.contains("\t0x7f070004 : res/dz.txt -> res/dz.txt"),
        )
        val entry = RawResourcePaths.entriesFromMapping(mappingFile, listOf("molt_raw_probe.txt")).single()
        assertEquals("0x7f070004", entry.resourceId)
        assertEquals("molt_raw_probe.txt", entry.fileName)
        assertEquals("res/dz.txt", entry.finalPath)
    }

    private fun table(
        path: String,
        rawName: String,
        packageId: Int,
        typeId: Int,
        entryId: Int,
    ): Resources.ResourceTable {
        val configValue = Resources.ConfigValue.newBuilder()
            .setValue(
                Resources.Value.newBuilder()
                    .setItem(
                        Resources.Item.newBuilder()
                            .setFile(Resources.FileReference.newBuilder().setPath(path)),
                    ),
            )
            .build()
        val entry = Resources.Entry.newBuilder()
            .setEntryId(Resources.EntryId.newBuilder().setId(entryId))
            .setName(rawName)
            .addConfigValue(configValue)
            .build()
        val type = Resources.Type.newBuilder()
            .setTypeId(Resources.TypeId.newBuilder().setId(typeId))
            .setName("raw")
            .addEntry(entry)
            .build()
        return Resources.ResourceTable.newBuilder()
            .addPackage(
                Resources.Package.newBuilder()
                    .setPackageId(Resources.PackageId.newBuilder().setId(packageId))
                    .addType(type),
            )
            .build()
    }
}
