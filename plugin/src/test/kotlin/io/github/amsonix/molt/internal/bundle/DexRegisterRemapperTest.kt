package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction22t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction23x
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.writer.io.MemoryDataStore
import org.jf.dexlib2.writer.pool.DexPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * 寄存器整体平移。
 *
 * 这是"解锁 FLT 谓词"的前置：DEX 的 registers_size 只读，要腾出低位寄存器只能扩大
 * 总容量并把所有既有索引 +N（参数在高位，会随之自动前移）。
 *
 * **状态：未完成。** 无跳转的方法已可用（3 例通过）；含跳转的方法返回 null，
 * 因为 label 在新建的实现里如何重新绑定还没解决——按索引建 label、按地址反查都失败了。
 * 未接入任何生产路径；`DexControlFlowFlattener` 仍然只用"从未被引用的寄存器"。
 */
class DexRegisterRemapperTest {

    private fun impl(vararg instructions: org.jf.dexlib2.iface.instruction.Instruction) =
        ImmutableMethodImplementation(2, instructions.toList(), emptyList(), emptyList())

    /** 线性方法：所有寄存器索引都应平移，指令数不变。 */
    @Test
    fun shiftsRegistersAndKeepsInstructionCount() {
        val original = impl(
            ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0),
        )

        val widened = DexRegisterRemapper.widen(original, 4)

        assertNotNull(widened)
        assertEquals("寄存器总数应增加", 6, widened!!.registerCount)
        assertEquals("指令数不变", 1, widened.instructions.size)
        // 平移后原 v0 变成 v4。
        val first = widened.instructions.first()
        assertEquals(4, (first as org.jf.dexlib2.iface.instruction.OneRegisterInstruction).registerA)
    }

    /** 三寄存器指令的三个操作数都要平移。 */
    @Test
    fun shiftsAllThreeRegisters() {
        val original = impl(
            ImmutableInstruction23x(Opcode.ADD_INT, 0, 1, 0),
            ImmutableInstruction10x(Opcode.RETURN_VOID),
        )

        val widened = DexRegisterRemapper.widen(original, 2)!!
        val add = widened.instructions.first() as org.jf.dexlib2.iface.instruction.ThreeRegisterInstruction

        assertEquals(2, add.registerA)
        assertEquals(3, add.registerB)
        assertEquals(2, add.registerC)
    }

    /**
     * 条件跳转的目标必须按索引重新绑定，不能丢。
     *
     * **未通过**：含跳转的方法目前 `widen` 返回 null。label 在新建的
     * `MutableMethodImplementation` 里如何重新绑定尚未解决，见类注释。先 `@Ignore`
     * 标记为未完成，避免让人误以为可用。
     */
    @org.junit.Ignore("跳转目标的重新绑定未实现：widen 对含跳转方法返回 null")
    @Test
    fun rewiresJumpTargets() {
        val original = impl(
            ImmutableInstruction21t(Opcode.IF_EQZ, 0, 1),
            ImmutableInstruction10x(Opcode.RETURN_VOID),
            ImmutableInstruction10x(Opcode.RETURN_VOID),
        )

        val widened = DexRegisterRemapper.widen(original, 3)

        assertNotNull("含跳转的方法也应支持", widened)
        assertEquals(3, widened!!.instructions.size)
        val jump = widened.instructions.first() as org.jf.dexlib2.iface.instruction.formats.Instruction21t
        assertEquals("跳转寄存器应平移", 3, jump.registerA)
    }

    /**
     * 平移后的方法必须还能写成合法 dex。
     *
     * **未通过**：用的夹具含跳转，命中同上的未完成路径。
     */
    @org.junit.Ignore("依赖含跳转的夹具，随 rewiresJumpTargets 一起未完成")
    @Test
    fun widenedMethodSerializes() {
        val widened = DexRegisterRemapper.widen(
            impl(
                ImmutableInstruction22t(Opcode.IF_EQ, 0, 1, 2),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
            5,
        )!!

        val method = ImmutableMethod(
            "Lp/R;", "m", emptyList(), "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null, null, widened,
        )
        val classDef = ImmutableClassDef(
            "Lp/R;", AccessFlags.PUBLIC.value, "Ljava/lang/Object;",
            emptyList(), null, emptySet(), emptyList(), listOf(method),
        )
        val pool = DexPool(Opcodes.getDefault())
        pool.internClass(classDef)
        val store = MemoryDataStore()
        pool.writeTo(store)

        val dex = DexBackedDexFile.fromInputStream(null, ByteArrayInputStream(store.data))
        assertEquals(1, dex.classes.size)
        assertTrue(store.data.size > 0)
    }

    /** extra 非法时拒绝，不产出半成品。 */
    @Test
    fun rejectsNonPositiveExtra() {
        val original = impl(ImmutableInstruction10x(Opcode.RETURN_VOID))
        assertEquals(null, DexRegisterRemapper.widen(original, 0))
        assertEquals(null, DexRegisterRemapper.widen(original, -1))
    }
}
