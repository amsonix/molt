package io.github.amsonix.molt.internal.bundle

import com.android.aapt.Resources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `res/raw` 的 id → 最终文件路径索引（P0 第 2/3 步）。
 *
 * 运行时 `Resources.openRawResource(int)` 只拿得到 id，要定位文件必须有这张表；
 * 而文件路径会随资源名改名变化，所以只能在打包后从**改写过的** arsc 生成。
 */
class RawResourceIndexTest {

    private fun table(
        packages: List<Resources.Package>,
        packageId: Int = 0x7f,
    ): Resources.ResourceTable =
        Resources.ResourceTable.newBuilder().addAllPackage(packages).build()

    private fun pkg(id: Int, vararg types: Resources.Type): Resources.Package =
        Resources.Package.newBuilder()
            .setPackageId(Resources.PackageId.newBuilder().setId(id))
            .addAllType(types.toList())
            .build()

    private fun type(
        typeId: Int,
        name: String,
        vararg entries: Resources.Entry,
    ): Resources.Type =
        Resources.Type.newBuilder()
            .setTypeId(Resources.TypeId.newBuilder().setId(typeId))
            .setName(name)
            .addAllEntry(entries.toList())
            .build()

    private fun entryWithFile(entryId: Int, path: String): Resources.Entry {
        val item = Resources.Item.newBuilder()
            .setFile(Resources.FileReference.newBuilder().setPath(path))
            .build()
        val value = Resources.Value.newBuilder().setItem(item).build()
        val configValue = Resources.ConfigValue.newBuilder().setValue(value).build()
        return Resources.Entry.newBuilder()
            .setEntryId(Resources.EntryId.newBuilder().setId(entryId))
            .setName("raw_entry_$entryId")
            .addConfigValue(configValue)
            .build()
    }

    @Test
    fun collectsRawEntriesWithFullResourceIds() {
        val t = table(
            listOf(
                pkg(
                    0x7f,
                    type(0x05, "raw", entryWithFile(0, "res/raw/config.json")),
                    type(0x01, "string", entryWithFile(1, "res/values/strings.arsc.flat")),
                ),
            ),
        )

        val index = RawResourceIndex.collect(t, "raw")

        assertEquals("只收 raw 类型", 1, index.size)
        val expectedId = (0x7f shl 24) or (0x05 shl 16) or 0
        assertEquals("res/raw/config.json", index[expectedId])
    }

    /** 非 raw 类型必须完全忽略（否则会把 values/string 也当成可加密文件）。 */
    @Test
    fun ignoresOtherTypes() {
        val t = table(
            listOf(pkg(0x7f, type(0x01, "string", entryWithFile(0, "res/values/a.arsc.flat")))),
        )
        assertTrue(RawResourceIndex.collect(t, "raw").isEmpty())
    }

    /** 没有文件的条目跳过，不猜路径。 */
    @Test
    fun skipsEntriesWithoutFile() {
        val entry = Resources.Entry.newBuilder()
            .setEntryId(Resources.EntryId.newBuilder().setId(3))
            .setName("no_file")
            .addConfigValue(Resources.ConfigValue.getDefaultInstance())
            .build()
        val t = table(listOf(pkg(0x7f, type(0x05, "raw", entry))))

        assertTrue(RawResourceIndex.collect(t, "raw").isEmpty())
    }

    /**
     * 同一 id 的多个配置指向**不同**文件时，单一路径无法覆盖全部配置 ——
     * 必须从索引里剔除，交给上层保持明文，而不是随便挑一个去加密。
     */
    @Test
    fun dropsIdsWithConflictingConfigPaths() {
        val item1 = Resources.Item.newBuilder()
            .setFile(Resources.FileReference.newBuilder().setPath("res/raw/a.json"))
            .build()
        val item2 = Resources.Item.newBuilder()
            .setFile(Resources.FileReference.newBuilder().setPath("res/raw/a_night.json"))
            .build()
        val entry = Resources.Entry.newBuilder()
            .setEntryId(Resources.EntryId.newBuilder().setId(2))
            .setName("a")
            .addConfigValue(
                Resources.ConfigValue.newBuilder()
                    .setValue(Resources.Value.newBuilder().setItem(item1))
                    .build(),
            )
            .addConfigValue(
                Resources.ConfigValue.newBuilder()
                    .setValue(Resources.Value.newBuilder().setItem(item2))
                    .build(),
            )
            .build()
        val t = table(listOf(pkg(0x7f, type(0x05, "raw", entry))))

        val index = RawResourceIndex.collect(t, "raw")
        val id = (0x7f shl 24) or (0x05 shl 16) or 2
        assertNull("路径冲突的 id 必须被剔除: $index", index[id])
    }
}
