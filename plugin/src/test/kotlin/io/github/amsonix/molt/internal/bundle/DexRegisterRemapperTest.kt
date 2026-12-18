package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.debug.ImmutableEndLocal
import org.jf.dexlib2.immutable.debug.ImmutableLineNumber
import org.jf.dexlib2.immutable.debug.ImmutableStartLocal
import org.jf.dexlib2.iface.debug.EndLocal
import org.jf.dexlib2.iface.debug.LineNumber
import org.jf.dexlib2.iface.debug.StartLocal
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11n
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction12x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction3rc
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction22t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction23x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction31t
import org.jf.dexlib2.immutable.instruction.ImmutableArrayPayload
import org.jf.dexlib2.immutable.instruction.ImmutablePackedSwitchPayload
import org.jf.dexlib2.immutable.instruction.ImmutableSparseSwitchPayload
import org.jf.dexlib2.immutable.instruction.ImmutableSwitchElement
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.builder.instruction.BuilderInstruction21ih
import org.jf.dexlib2.builder.instruction.BuilderInstruction21lh
import org.jf.dexlib2.builder.instruction.BuilderInstruction22x
import org.jf.dexlib2.builder.instruction.BuilderInstruction45cc
import org.jf.dexlib2.builder.instruction.BuilderInstruction4rcc
import org.jf.dexlib2.immutable.reference.ImmutableMethodProtoReference
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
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
 * 含跳转的方法也已支持——第二遍用原始指令重建跳转，目标按代码地址反查索引绑定。
 * 1.7.0 D1 起也覆盖普通 GOTO（10t/20t/30t）；它此前会让含 goto 的方法扩张失败。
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

    /**
     * 插入点之上的寄存器才平移：低位整体平移会把 12x 的 v14/v15 变成非法的 v16/v17，
     * 插在 v16 处则保留这两个编号。
     */
    @Test
    fun insertionPointKeepsNarrowEncodingsBelowIt() {
        val original = ImmutableMethodImplementation(
            20,
            listOf(
                ImmutableInstruction12x(Opcode.MOVE, 14, 15),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
            emptyList(),
            emptyList(),
        )

        assertEquals("低位平移应失败（12x 只剩 4 位）", null, DexRegisterRemapper.widen(original, 2))

        val widened = DexRegisterRemapper.widen(original, 2, insertAt = 16)
        assertNotNull(widened)
        assertEquals("寄存器总数应增加", 22, widened!!.registerCount)
        val move = widened.instructions.first() as org.jf.dexlib2.iface.instruction.TwoRegisterInstruction
        assertEquals(14, move.registerA)
        assertEquals(15, move.registerB)
    }

    /** register range 跨越插入点会失去连续性：必须拒绝，而不是拆开 range。 */
    @Test
    fun insertionPointRejectsRegisterRangeCrossingIt() {
        val original = ImmutableMethodImplementation(
            20,
            listOf(
                ImmutableInstruction3rc(
                    Opcode.INVOKE_STATIC_RANGE,
                    14,
                    4,
                    ImmutableMethodReference("Lfixture/Flow;", "run", emptyList(), "V"),
                ),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
            emptyList(),
            emptyList(),
        )

        assertEquals(null, DexRegisterRemapper.widen(original, 2, insertAt = 16))
    }

    /** 宽值的两半不能被插入点分开。 */
    @Test
    fun insertionPointRejectsWideValueAtBoundary() {
        val original = ImmutableMethodImplementation(
            20,
            listOf(
                ImmutableInstruction11x(Opcode.MOVE_RESULT_WIDE, 15),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
            emptyList(),
            emptyList(),
        )

        assertEquals(null, DexRegisterRemapper.widen(original, 2, insertAt = 16))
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
     * **已修复**：第一版返回 null，根因是第二遍 retarget 时拿到的是第一遍放的 NOP 占位。
     * 现在第二遍用**原始指令**重建，跳转目标按代码地址反查索引绑定。
     */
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
     * **已修复**：随 rewiresJumpTargets 一起恢复。
     */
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

    /** 普通 goto（10t）也要能重绑定，不能被寄存器扩张丢掉。 */
    @Test
    fun rewiresGotoTargets() {
        val original = impl(
            ImmutableInstruction10t(Opcode.GOTO, 1),
            ImmutableInstruction10x(Opcode.RETURN_VOID),
            ImmutableInstruction10x(Opcode.RETURN_VOID),
        )

        val widened = DexRegisterRemapper.widen(original, 6)

        assertNotNull("含 goto 的方法也应支持", widened)
        assertEquals(3, widened!!.instructions.size)
        assertTrue(widened.instructions.first() is org.jf.dexlib2.iface.instruction.formats.Instruction10t)
        val method = ImmutableMethod(
            "Lp/G;", "m", emptyList(), "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null, null, widened,
        )
        val classDef = ImmutableClassDef(
            "Lp/G;", AccessFlags.PUBLIC.value, "Ljava/lang/Object;",
            emptyList(), null, emptySet(), emptyList(), listOf(method),
        )
        val pool = DexPool(Opcodes.getDefault())
        pool.internClass(classDef)
        val store = MemoryDataStore()
        pool.writeTo(store)
        assertTrue(store.data.isNotEmpty())
    }

    /**
     * 真实工程 kc6.p 回归：旧 remapper 不认 const/high16（21ih），在 builder 指令上
     * 静默透传、不移动寄存器，导致 flatten 后 float 值写进了 state 寄存器。
     * 21lh/22x 同样需要处理。
     */
    @Test
    fun shiftsBuilderInstructionsWithWideAndHighLiterals() {
        val original = MutableMethodImplementation(2)
        original.addInstruction(BuilderInstruction21ih(Opcode.CONST_HIGH16, 0, 0x3f800000))
        original.addInstruction(BuilderInstruction21lh(Opcode.CONST_WIDE_HIGH16, 1, 0x3ff0000000000000L))
        original.addInstruction(BuilderInstruction22x(Opcode.MOVE_FROM16, 0, 1))

        val widened = DexRegisterRemapper.widen(original, 2)

        assertNotNull(widened)
        val insns = widened!!.instructions.toList()
        assertEquals(2, (insns[0] as org.jf.dexlib2.iface.instruction.formats.Instruction21ih).registerA)
        assertEquals(3, (insns[1] as org.jf.dexlib2.iface.instruction.formats.Instruction21lh).registerA)
        val move = insns[2] as org.jf.dexlib2.iface.instruction.formats.Instruction22x
        assertEquals(2, move.registerA)
        assertEquals(3, move.registerB)
    }

    /** DEX 038 的 invoke-polymorphic 双引用格式也必须完整平移寄存器。 */
    @Test
    fun shiftsPolymorphicInvokeFormats() {
        val methodRef = ImmutableMethodReference("Lp/R;", "m", emptyList(), "V")
        val proto = ImmutableMethodProtoReference(emptyList(), "V")
        val original = MutableMethodImplementation(2)
        original.addInstruction(BuilderInstruction45cc(Opcode.INVOKE_POLYMORPHIC, 1, 0, 0, 0, 0, 0, methodRef, proto))
        original.addInstruction(BuilderInstruction4rcc(Opcode.INVOKE_POLYMORPHIC_RANGE, 0, 1, methodRef, proto))

        val widened = DexRegisterRemapper.widen(original, 2)!!

        val invoke = widened.instructions.first() as org.jf.dexlib2.iface.instruction.formats.Instruction45cc
        assertEquals(2, invoke.registerC)
        val range = widened.instructions.last() as org.jf.dexlib2.iface.instruction.formats.Instruction4rcc
        assertEquals(2, range.startRegister)
    }

    /** Switch 的 selector 必须平移，payload 和元素目标必须重新绑定且可序列化。 */
    @Test
    fun shiftsSwitchSelectorAndRebuildsPayload() {
        val original = ImmutableMethodImplementation(
            2,
            listOf(
                ImmutableInstruction31t(Opcode.PACKED_SWITCH, 0, 10),
                ImmutableInstruction21t(Opcode.IF_EQZ, 0, 4),
                ImmutableInstruction11n(Opcode.CONST_4, 1, 1),
                ImmutableInstruction11x(Opcode.RETURN, 1),
                ImmutableInstruction11n(Opcode.CONST_4, 1, 2),
                ImmutableInstruction11x(Opcode.RETURN, 1),
                ImmutableInstruction10x(Opcode.NOP),
                ImmutablePackedSwitchPayload(listOf(ImmutableSwitchElement(0, 7))),
            ),
            emptyList(),
            emptyList(),
        )

        val widened = DexRegisterRemapper.widen(original, 2)

        assertNotNull("含 switch 的方法也应支持", widened)
        assertEquals(8, widened!!.instructions.size)
        val switch = widened.instructions.first() as org.jf.dexlib2.iface.instruction.formats.Instruction31t
        assertEquals(Opcode.PACKED_SWITCH, switch.opcode)
        assertEquals("selector 应平移", 2, switch.registerA)
        val payload = widened.instructions.last() as org.jf.dexlib2.iface.instruction.formats.PackedSwitchPayload
        assertEquals(1, payload.switchElements.size)
        assertEquals("payload 目标偏移应保持", 7, payload.switchElements.first().offset)

        val method = ImmutableMethod(
            "Lp/S;", "m", emptyList(), "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null, null, widened,
        )
        val classDef = ImmutableClassDef(
            "Lp/S;", AccessFlags.PUBLIC.value, "Ljava/lang/Object;",
            emptyList(), null, emptySet(), emptyList(), listOf(method),
        )
        val pool = DexPool(Opcodes.getDefault())
        pool.internClass(classDef)
        val store = MemoryDataStore()
        pool.writeTo(store)
        assertTrue(store.data.isNotEmpty())
    }

    /** sparse switch 的 key/目标同样必须保留并重新绑定。 */
    @Test
    fun shiftsSparseSwitchSelectorAndRebuildsPayload() {
        val original = ImmutableMethodImplementation(
            2,
            listOf(
                ImmutableInstruction31t(Opcode.SPARSE_SWITCH, 0, 10),
                ImmutableInstruction21t(Opcode.IF_EQZ, 0, 4),
                ImmutableInstruction11n(Opcode.CONST_4, 1, 1),
                ImmutableInstruction11x(Opcode.RETURN, 1),
                ImmutableInstruction11n(Opcode.CONST_4, 1, 2),
                ImmutableInstruction11x(Opcode.RETURN, 1),
                ImmutableInstruction10x(Opcode.NOP),
                ImmutableSparseSwitchPayload(
                    listOf(ImmutableSwitchElement(1, 7), ImmutableSwitchElement(10, 5)),
                ),
            ),
            emptyList(),
            emptyList(),
        )

        val widened = DexRegisterRemapper.widen(original, 2)

        assertNotNull("含 sparse switch 的方法也应支持", widened)
        assertEquals(8, widened!!.instructions.size)
        val switch = widened.instructions.first() as org.jf.dexlib2.iface.instruction.formats.Instruction31t
        assertEquals(Opcode.SPARSE_SWITCH, switch.opcode)
        assertEquals(2, switch.registerA)
        val payload = widened.instructions.last() as org.jf.dexlib2.iface.instruction.formats.SparseSwitchPayload
        assertEquals(listOf(1, 10), payload.switchElements.map { it.key })
        assertEquals(listOf(7, 5), payload.switchElements.map { it.offset })
    }

    /** fill-array-data 的 array 寄存器与 payload 引用必须随扩容重建。 */
    @Test
    fun shiftsFillArrayRegisterAndRebuildsPayload() {
        val original = ImmutableMethodImplementation(
            2,
            listOf(
                ImmutableInstruction31t(Opcode.FILL_ARRAY_DATA, 0, 6),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
                ImmutableInstruction10x(Opcode.NOP),
                ImmutableInstruction10x(Opcode.NOP),
                ImmutableArrayPayload(4, listOf(1, 2, 3)),
            ),
            emptyList(),
            emptyList(),
        )

        val widened = DexRegisterRemapper.widen(original, 2)

        assertNotNull("含 fill-array-data 的方法也应支持", widened)
        assertEquals(5, widened!!.instructions.size)
        val fill = widened.instructions.first() as org.jf.dexlib2.iface.instruction.formats.Instruction31t
        assertEquals(Opcode.FILL_ARRAY_DATA, fill.opcode)
        assertEquals(2, fill.registerA)
        val payload = widened.instructions.last() as org.jf.dexlib2.iface.instruction.formats.ArrayPayload
        assertEquals(4, payload.elementWidth)
        assertEquals(listOf<Number>(1, 2, 3), payload.arrayElements)
    }

    /** Widening must carry line numbers and shift local-variable debug registers too. */
    @Test
    fun copiesDebugItemsAndShiftsLocalRegisters() {
        val original = ImmutableMethodImplementation(
            2,
            listOf(ImmutableInstruction10x(Opcode.RETURN_VOID)),
            emptyList(),
            listOf(
                ImmutableLineNumber(0, 100),
                ImmutableStartLocal(0, 1, null, null, null),
                ImmutableEndLocal(0, 1),
            ),
        )

        val widened = DexRegisterRemapper.widen(original, 4)!!

        assertEquals(listOf(100), widened.debugItems.filterIsInstance<LineNumber>().map { it.lineNumber })
        assertEquals(listOf(5), widened.debugItems.filterIsInstance<StartLocal>().map { it.register })
        assertEquals(listOf(5), widened.debugItems.filterIsInstance<EndLocal>().map { it.register })
    }

    /** extra 非法时拒绝，不产出半成品。 */
    @Test
    fun rejectsNonPositiveExtra() {
        val original = impl(ImmutableInstruction10x(Opcode.RETURN_VOID))
        assertEquals(null, DexRegisterRemapper.widen(original, 0))
        assertEquals(null, DexRegisterRemapper.widen(original, -1))
    }
}
