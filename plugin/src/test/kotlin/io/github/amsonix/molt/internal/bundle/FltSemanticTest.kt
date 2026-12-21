package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.NarrowLiteralInstruction
import org.jf.dexlib2.iface.instruction.OffsetInstruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.ThreeRegisterInstruction
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction
import org.jf.dexlib2.iface.instruction.WideLiteralInstruction
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.ImmutableMethodParameter
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11n
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction12x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21s
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction22b
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction22t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction22x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction23x
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * FLT 语义差分：用一个小型 DEX 解释器分别执行改写前后的方法，比较返回值。
 *
 * 这是离线、可重复的：不依赖设备，也不依赖 ART。解释器只覆盖测试方法用到的指令；
 * 遇到不支持的指令直接失败，避免"悄悄跳过"导致测试形同虚设。
 */
class FltSemanticTest {

    private fun classOf(vararg methods: Method) = org.jf.dexlib2.immutable.ImmutableClassDef(
        "Lfixture/FltProbe;",
        AccessFlags.PUBLIC.value,
        "Ljava/lang/Object;",
        emptyList(),
        null,
        emptySet(),
        emptyList(),
        emptyList(),
        methods.toList(),
        emptyList(),
    )

    /** 带多个 const 锚点的 int 方法：FLT 会命中这些锚点。 */
    private fun probe(seedMarker: Int): Method = ImmutableMethod(
        "Lfixture/FltProbe;",
        "probe",
        listOf(ImmutableMethodParameter("I", null, null)),
        "I",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        ImmutableMethodImplementation(
            4,
            listOf(
                ImmutableInstruction11n(Opcode.CONST_4, 0, seedMarker),
                ImmutableInstruction23x(Opcode.ADD_INT, 1, 2, 0),
                ImmutableInstruction21s(Opcode.CONST_16, 0, 0x55),
                ImmutableInstruction23x(Opcode.XOR_INT, 1, 1, 0),
                ImmutableInstruction21t(Opcode.IF_LEZ, 1, 4),
                ImmutableInstruction23x(Opcode.SUB_INT, 1, 1, 0),
                ImmutableInstruction11x(Opcode.RETURN, 1),
            ),
            emptyList(),
            emptyList(),
        ),
    )

    private fun run(method: Method, input: Int, arrayInput: IntArray? = null): Int? {
        val implementation = method.implementation!!
        val instructions = implementation.instructions.toList()
        val registers = IntArray(implementation.registerCount)
        val arrays = mutableListOf<IntArray>()
        if (arrayInput == null) {
            registers[implementation.registerCount - 1] = input
        } else {
            registers[implementation.registerCount - 2] = input
            registers[implementation.registerCount - 1] = 0
            arrays += arrayInput
        }
        val addressOf = IntArray(instructions.size)
        val indexOfAddress = HashMap<Int, Int>()
        var address = 0
        instructions.forEachIndexed { index, instruction ->
            addressOf[index] = address
            indexOfAddress[address] = index
            address += instruction.codeUnits
        }
        fun long(register: Int): Long =
            (registers[register].toLong() and 0xFFFFFFFFL) or (registers[register + 1].toLong() shl 32)

        fun setLong(register: Int, value: Long) {
            registers[register] = value.toInt()
            registers[register + 1] = (value ushr 32).toInt()
        }

        var index = 0
        var steps = 0
        while (index in instructions.indices) {
            if (++steps > 10_000) error("step limit exceeded")
            val instruction = instructions[index]
            val next: Int = when (instruction.opcode) {
                Opcode.NOP -> index + 1
                Opcode.CONST_4, Opcode.CONST_16 -> {
                    registers[(instruction as OneRegisterInstruction).registerA] =
                        (instruction as NarrowLiteralInstruction).narrowLiteral
                    index + 1
                }
                Opcode.CONST -> {
                    registers[(instruction as OneRegisterInstruction).registerA] =
                        (instruction as WideLiteralInstruction).wideLiteral.toInt()
                    index + 1
                }
                Opcode.CONST_WIDE_16 -> {
                    setLong(
                        (instruction as OneRegisterInstruction).registerA,
                        (instruction as NarrowLiteralInstruction).narrowLiteral.toLong(),
                    )
                    index + 1
                }
                Opcode.CONST_WIDE_32 -> {
                    setLong(
                        (instruction as OneRegisterInstruction).registerA,
                        (instruction as WideLiteralInstruction).wideLiteral,
                    )
                    index + 1
                }
                Opcode.MOVE -> {
                    val pair = instruction as TwoRegisterInstruction
                    registers[pair.registerA] = registers[pair.registerB]
                    index + 1
                }
                Opcode.ARRAY_LENGTH -> {
                    val pair = instruction as TwoRegisterInstruction
                    registers[pair.registerA] = arrays[registers[pair.registerB]].size
                    index + 1
                }
                Opcode.AGET -> {
                    val triple = instruction as ThreeRegisterInstruction
                    registers[triple.registerA] = arrays[registers[triple.registerB]][registers[triple.registerC]]
                    index + 1
                }
                Opcode.IF_GE -> {
                    val pair = instruction as TwoRegisterInstruction
                    val offset = (instruction as OffsetInstruction).codeOffset
                    if (registers[pair.registerA] >= registers[pair.registerB]) {
                        indexOfAddress.getValue(addressOf[index] + offset)
                    } else {
                        index + 1
                    }
                }
                Opcode.NOT_INT -> {
                    val pair = instruction as TwoRegisterInstruction
                    registers[pair.registerA] = registers[pair.registerB].inv()
                    index + 1
                }
                Opcode.MOVE_FROM16, Opcode.MOVE_WIDE_FROM16 -> {
                    val pair = instruction as TwoRegisterInstruction
                    if (instruction.opcode == Opcode.MOVE_FROM16) {
                        registers[pair.registerA] = registers[pair.registerB]
                    } else {
                        setLong(pair.registerA, long(pair.registerB))
                    }
                    index + 1
                }
                Opcode.INT_TO_LONG -> {
                    val pair = instruction as TwoRegisterInstruction
                    setLong(pair.registerA, registers[pair.registerB].toLong())
                    index + 1
                }
                Opcode.MUL_LONG_2ADDR, Opcode.REM_LONG_2ADDR -> {
                    val pair = instruction as TwoRegisterInstruction
                    val left = long(pair.registerA)
                    val right = long(pair.registerB)
                    setLong(
                        pair.registerA,
                        if (instruction.opcode == Opcode.MUL_LONG_2ADDR) left * right else left % right,
                    )
                    index + 1
                }
                Opcode.CMP_LONG -> {
                    val triple = instruction as ThreeRegisterInstruction
                    val left = long(triple.registerB)
                    val right = long(triple.registerC)
                    registers[triple.registerA] = when {
                        left > right -> 1
                        left == right -> 0
                        else -> -1
                    }
                    index + 1
                }
                Opcode.MUL_LONG, Opcode.REM_LONG -> {
                    val triple = instruction as ThreeRegisterInstruction
                    val left = long(triple.registerB)
                    val right = long(triple.registerC)
                    setLong(
                        triple.registerA,
                        if (instruction.opcode == Opcode.MUL_LONG) left * right else left % right,
                    )
                    index + 1
                }
                Opcode.ADD_INT, Opcode.SUB_INT, Opcode.XOR_INT, Opcode.MUL_INT -> {
                    val triple = instruction as ThreeRegisterInstruction
                    val left = registers[triple.registerB]
                    val right = registers[triple.registerC]
                    registers[triple.registerA] = when (instruction.opcode) {
                        Opcode.ADD_INT -> left + right
                        Opcode.SUB_INT -> left - right
                        Opcode.XOR_INT -> left xor right
                        else -> left * right
                    }
                    index + 1
                }
                Opcode.ADD_INT_2ADDR, Opcode.XOR_INT_2ADDR -> {
                    val pair = instruction as TwoRegisterInstruction
                    registers[pair.registerA] = if (instruction.opcode == Opcode.ADD_INT_2ADDR) {
                        registers[pair.registerA] + registers[pair.registerB]
                    } else {
                        registers[pair.registerA] xor registers[pair.registerB]
                    }
                    index + 1
                }
                Opcode.ADD_INT_LIT8 -> {
                    val instruction22b = instruction as org.jf.dexlib2.iface.instruction.formats.Instruction22b
                    registers[instruction22b.registerA] =
                        registers[instruction22b.registerB] + instruction22b.narrowLiteral
                    index + 1
                }
                Opcode.IF_EQZ, Opcode.IF_NEZ, Opcode.IF_LEZ, Opcode.IF_GEZ -> {
                    val register = (instruction as OneRegisterInstruction).registerA
                    val value = registers[register]
                    val taken = when (instruction.opcode) {
                        Opcode.IF_EQZ -> value == 0
                        Opcode.IF_NEZ -> value != 0
                        Opcode.IF_LEZ -> value <= 0
                        else -> value >= 0
                    }
                    val offset = (instruction as OffsetInstruction).codeOffset
                    if (taken) indexOfAddress.getValue(addressOf[index] + offset) else index + 1
                }
                Opcode.GOTO -> indexOfAddress.getValue(
                    addressOf[index] + (instruction as OffsetInstruction).codeOffset,
                )
                Opcode.RETURN -> return registers[(instruction as OneRegisterInstruction).registerA]
                Opcode.RETURN_VOID -> return null
                else -> error("unsupported opcode in differential interpreter: ${instruction.opcode}")
            }
            index = next
        }
        return null
    }

    @Test
    fun fltPredicatePreservesSemantics() {
        val original = probe(seedMarker = 3)
        for (seed in 0 until 40) {
            val flt = DexControlFlowConfig(seed = seed, intensity = "full", predicateTier = "flt")
            val outcome = DexControlFlow.rewriteClass(classOf(original), flt)
            val rewritten = outcome.classDef.directMethods.single()
            // The predicate must actually have been inserted, otherwise the test proves nothing.
            org.junit.Assert.assertTrue("no L1 site inserted (seed=$seed)", outcome.l1Sites > 0)

            for (input in -200..200) {
                assertEquals(
                    "seed=$seed input=$input",
                    run(original, input).toString(),
                    run(rewritten, input).toString(),
                )
            }
        }
    }

    /** 更接近真实解密器：循环 + 数组读 + 宽值，寄存器区留出 FLT 需要的空隙。 */
    private fun loopProbe(): Method = ImmutableMethod(
        "Lfixture/FltProbe;",
        "loopProbe",
        listOf(
            ImmutableMethodParameter("I", null, null),
            ImmutableMethodParameter("[I", null, null),
        ),
        "I",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        ImmutableMethodImplementation(
            20,
            listOf(
                ImmutableInstruction11n(Opcode.CONST_4, 0, 3),
                ImmutableInstruction22x(Opcode.MOVE_FROM16, 6, 19),
                ImmutableInstruction12x(Opcode.ARRAY_LENGTH, 1, 6),
                ImmutableInstruction21s(Opcode.CONST_16, 2, 0),
                ImmutableInstruction22t(Opcode.IF_GE, 2, 1, 13),
                ImmutableInstruction23x(Opcode.AGET, 3, 6, 2),
                ImmutableInstruction23x(Opcode.ADD_INT, 0, 0, 3),
                ImmutableInstruction21s(Opcode.CONST_16, 4, 9),
                ImmutableInstruction23x(Opcode.XOR_INT, 0, 0, 4),
                ImmutableInstruction22b(Opcode.ADD_INT_LIT8, 2, 2, 1),
                ImmutableInstruction10t(Opcode.GOTO, -12),
                ImmutableInstruction22x(Opcode.MOVE_FROM16, 7, 18),
                ImmutableInstruction12x(Opcode.INT_TO_LONG, 4, 7),
                ImmutableInstruction22x(Opcode.MOVE_WIDE_FROM16, 2, 4),
                ImmutableInstruction12x(Opcode.MUL_LONG_2ADDR, 2, 4),
                ImmutableInstruction11x(Opcode.RETURN, 0),
            ),
            emptyList(),
            emptyList(),
        ),
    )

    @Test
    fun fltPredicatePreservesLoopAndArraySemantics() {
        val original = loopProbe()
        val arrays = listOf(
            intArrayOf(),
            intArrayOf(1),
            intArrayOf(1, -2, 3, 4),
            intArrayOf(0, 0, 0, 0, 7),
        )
        for (seed in 0 until 20) {
            val flt = DexControlFlowConfig(seed = seed, intensity = "full", predicateTier = "flt")
            val outcome = DexControlFlow.rewriteClass(classOf(original), flt)
            val rewritten = outcome.classDef.directMethods.single()
            org.junit.Assert.assertTrue("no L1 site inserted (seed=$seed)", outcome.l1Sites > 0)
            org.junit.Assert.assertTrue(
                "FLT sequence not inserted (seed=$seed)",
                rewritten.implementation!!.instructions.any { it.opcode == Opcode.INT_TO_LONG },
            )
            for (array in arrays) {
                for (input in -20..20) {
                    assertEquals(
                        "seed=$seed input=$input array=${array.contentToString()}",
                        run(original, input, array).toString(),
                        run(rewritten, input, array).toString(),
                    )
                }
            }
        }
    }
}
