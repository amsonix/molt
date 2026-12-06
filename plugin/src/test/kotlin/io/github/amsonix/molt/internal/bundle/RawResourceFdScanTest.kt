package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.MethodImplementationBuilder
import org.jf.dexlib2.builder.instruction.BuilderInstruction10x
import org.jf.dexlib2.builder.instruction.BuilderInstruction12x
import org.jf.dexlib2.builder.instruction.BuilderInstruction31i
import org.jf.dexlib2.builder.instruction.BuilderInstruction35c
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.writer.io.MemoryDataStore
import org.jf.dexlib2.writer.pool.DexPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * `openRawResourceFd` 冲突扫描（构建期告警的检测面）。
 *
 * 加密条目是 DEFLATED，fd 读取运行期必抛 IOException —— 扫描只做一件事：
 * 从 `const vX, id` + `invoke ... openRawResourceFd(I)` 里把常量 id 找出来。
 */
class RawResourceFdScanTest {

    private val resources = "Landroid/content/res/Resources;"
    private val fdReturn = "Landroid/content/res/AssetFileDescriptor;"

    private fun classWithFdCall(
        registerCount: Int = 3,
        build: MethodImplementationBuilder.() -> Unit,
    ): ClassDef {
        val builder = MethodImplementationBuilder(registerCount)
        builder.build()
        builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
        val method = ImmutableMethod(
            "Lfixture/FdUser;",
            "readFd",
            emptyList(),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            builder.methodImplementation,
        )
        return ImmutableClassDef(
            "Lfixture/FdUser;",
            AccessFlags.PUBLIC.value,
            "Ljava/lang/Object;",
            null,
            null,
            null,
            emptyList(),
            emptyList(),
            listOf(method),
            emptyList(),
        )
    }

    private fun fdCall(register: Int) = BuilderInstruction35c(
        Opcode.INVOKE_VIRTUAL,
        2,
        0,
        register,
        0,
        0,
        0,
        ImmutableMethodReference(resources, "openRawResourceFd", listOf("I"), fdReturn),
    )

    private fun openRawResourceCall(register: Int) = BuilderInstruction35c(
        Opcode.INVOKE_VIRTUAL,
        2,
        0,
        register,
        0,
        0,
        0,
        ImmutableMethodReference(
            resources,
            "openRawResource",
            listOf("I"),
            "Ljava/io/InputStream;",
        ),
    )

    @Test
    fun collectsConstantIdBeforeFdCall() {
        val classDef = classWithFdCall {
            addInstruction(BuilderInstruction31i(Opcode.CONST, 2, 0x7f070004))
            addInstruction(fdCall(2))
        }

        val ids = RawResourceFdScan.scan(listOf(classDef))

        assertEquals(mapOf(0x7f070004 to 1), ids)
    }

    /** dexPerturb 会在 const 与 invoke 之间插 nop：扫描必须跳过，否则告警静默消失。 */
    @Test
    fun skipsNopsBetweenConstantAndFdCall() {
        val classDef = classWithFdCall(registerCount = 3) {
            addInstruction(BuilderInstruction31i(Opcode.CONST, 2, 0x7f070004))
            repeat(5) { addInstruction(BuilderInstruction10x(Opcode.NOP)) }
            addInstruction(fdCall(2))
        }

        assertEquals(mapOf(0x7f070004 to 1), RawResourceFdScan.scan(listOf(classDef)))
    }

    @Test
    fun ignoresNonConstantId() {
        val classDef = classWithFdCall {
            // v2 由别的寄存器搬来，不是编译期常量 —— 静态看不到，按漏报处理。
            addInstruction(BuilderInstruction12x(Opcode.MOVE_OBJECT, 2, 1))
            addInstruction(fdCall(2))
        }

        assertTrue(RawResourceFdScan.scan(listOf(classDef)).isEmpty())
    }

    @Test
    fun ignoresOpenRawResource() {
        val classDef = classWithFdCall {
            addInstruction(BuilderInstruction31i(Opcode.CONST, 2, 0x7f070004))
            addInstruction(openRawResourceCall(2))
        }

        assertTrue(RawResourceFdScan.scan(listOf(classDef)).isEmpty())
    }

    /** zip 级：dex 里的常量 id 与实际加密条目求交集，只返回命中的那一个。 */
    @Test
    fun fdConflictsIntersectsEncryptedEntriesWithDexConstantIds() {
        val pool = DexPool(Opcodes.getDefault())
        pool.internClass(
            classWithFdCall {
                addInstruction(BuilderInstruction31i(Opcode.CONST, 2, 0x7f070004))
                addInstruction(fdCall(2))
            },
        )
        val store = MemoryDataStore()
        pool.writeTo(store)
        val zip = Files.createTempFile("fd-conflicts-", ".zip").toFile()
        zip.deleteOnExit()
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("classes.dex"))
            out.write(store.data)
            out.closeEntry()
        }
        val entries = listOf(
            RawResourcePaths.Entry("0x7f070004", "molt_raw_probe.txt", "res/ajb6/rblv2.txt"),
            RawResourcePaths.Entry("0x7f070005", "other.txt", "res/ajb6/other.txt"),
        )

        val conflicts = RawResourceFdScan.fdConflicts(entries, zip) { it == "classes.dex" }

        assertEquals(listOf("molt_raw_probe.txt"), conflicts.map { it.fileName })
    }

    @Test
    fun describeNamesAffectedEntries() {
        val entry = RawResourcePaths.Entry("0x7f070004", "molt_raw_probe.txt", "res/ajb6/rblv2.txt")

        assertEquals("molt_raw_probe.txt(0x7f070004)", RawResourceFdScan.describe(listOf(entry)))
    }
}
