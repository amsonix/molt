package io.github.amsonix.molt.internal.bundle

import io.github.amsonix.molt.internal.rename.RenameMapping
import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.writer.io.MemoryDataStore
import org.jf.dexlib2.writer.pool.DexPool
import org.junit.Assert.assertEquals
import org.junit.Test

/** D1 cross-dex type table: parent class may live in another dex. */
class DexGlobalTypeClassPathTest {
    private fun dexBytes(vararg classDefs: ImmutableClassDef): ByteArray {
        val pool = DexPool(Opcodes.getDefault())
        classDefs.forEach { pool.internClass(it) }
        val store = MemoryDataStore()
        pool.writeTo(store)
        return store.data
    }

    private fun classDef(type: String, superclass: String) = ImmutableClassDef(
        type,
        AccessFlags.PUBLIC.value,
        superclass,
        emptyList(),
        null,
        emptySet(),
        emptyList(),
        emptyList(),
    )

    @Test
    fun resolvesMappedSuperclassAcrossDexFiles() {
        val childDex = dexBytes(classDef("Lfixture/Child;", "Lfixture/Parent;"))
        val parentDex = dexBytes(classDef("Lfixture/Parent;", "Ljava/lang/Object;"))
        val mapping = RenameMapping.fromForward(
            mapOf(
                "fixture.Child" to "fixture.RenamedChild",
                "fixture.Parent" to "fixture.RenamedParent",
            )
        )

        val classPath = DexInPlaceRenameEngine.buildTypeClassPath(
            listOf(childDex, parentDex),
            mapping,
            emptySet(),
        )

        val child = classPath.getClass("Lfixture/RenamedChild;")
        val parent = classPath.getClass("Lfixture/RenamedParent;")
        assertEquals("Lfixture/RenamedParent;", child.superclass)
        assertEquals("Lfixture/RenamedParent;", parent.type)
    }
}
