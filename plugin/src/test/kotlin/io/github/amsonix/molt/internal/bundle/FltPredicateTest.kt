package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.builder.Label
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.writer.io.MemoryDataStore
import org.jf.dexlib2.writer.pool.DexPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * 费马小定理谓词。
 *
 * 正确性有两层：数学（12 轮平方展开确实得到 x^p）与编码（序列能写成合法 dex）。
 * 数学用 Kotlin 复算同一算法，编码用序列化验证。
 */
class FltPredicateTest {

    /** 复算生成器用的算法：r = b = x，12 轮 b=b²%p, r=r·b%p，得到 x^(2^13-1)。 */
    private fun expandSquare(x0: Long, p: Long): Long {
        var x = x0 % p
        if (x < 0) x += p
        var r = x
        var b = x
        repeat(FltPredicate.roundsFor(p.toInt())) {
            b = (b * b) % p
            r = (r * b) % p
        }
        return r % p
    }

    /** 费马小定理：x^p ≡ x (mod p)。逐个素数、逐个边界值验证。 */
    @Test
    fun expandSquareComputesFermatPower() {
        for (p in FltPredicate.PRIMES) {
            val cases = longArrayOf(0L, 1L, 2L, 3L, 10L, (p - 1).toLong(), p.toLong(), (p + 1).toLong(), 12345L, -1L, -7L)
            for (x in cases) {
                val pl = p.toLong()
                val expected = ((x % pl) + pl) % pl
                val actual = expandSquare(x, pl)
                assertTrue("费马恒等式不成立：x=$x p=$p expected=$expected actual=$actual", expected == actual)
            }
        }
    }

    /** 生成器应产出定长序列，且不必依赖循环结构。 */
    @Test
    fun buildProducesFixedLengthSequence() {
        val mmi = MutableMethodImplementation(20)
        val live = mmi.newLabelForIndex(0)

        val seq = FltPredicate.build(
            baseRegister = 9,
            scratch = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8),
            prime = 8191,
            live = live,
        )

        assertNotNull("寄存器足够时应生成序列", seq)
        // 初始化 4 条 + 轮数×4 条 + 收尾 3 条 + 条件跳转 1 条
        assertEquals("指令数应固定", 4 + FltPredicate.roundsFor(8191) * 4 + 4, seq!!.size)
        assertTrue("必须没有循环", seq.none { it.opcode == Opcode.GOTO || it.opcode == Opcode.GOTO_16 })
        assertEquals("最后一条是恒真的条件跳转", Opcode.IF_EQZ, seq.last().opcode)
    }

    /** scratch 不够时返回 null，不产出半成品。 */
    @Test
    fun rejectsInsufficientScratch() {
        val mmi = MutableMethodImplementation(20)
        val live = mmi.newLabelForIndex(0)
        assertEquals(null, FltPredicate.build(9, IntArray(5), 8191, live))
    }

    /** 生成的序列必须能写成合法 dex。 */
    @Test
    fun sequenceSerializes() {
        val mmi = MutableMethodImplementation(21)
        // 方法体：先放一条 nop 供 label 绑定，再插入谓词，最后 return-void。
        mmi.addInstruction(org.jf.dexlib2.builder.instruction.BuilderInstruction10x(Opcode.NOP))
        mmi.addInstruction(org.jf.dexlib2.builder.instruction.BuilderInstruction10x(Opcode.RETURN_VOID))
        val live = mmi.newLabelForIndex(1)
        val seq = FltPredicate.build(9, intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8), 8191, live)!!
        seq.forEach { mmi.addInstruction(it) }

        val method = ImmutableMethod(
            "Lp/Flt;", "m", emptyList(), "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null, null, mmi,
        )
        val classDef = ImmutableClassDef(
            "Lp/Flt;", AccessFlags.PUBLIC.value, "Ljava/lang/Object;",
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

    /**
     * 12x 格式只能访问 v0–v15。
     *
     * 参数寄存器在高位，widen 后很容易超过 15（实测 sample 上就是 v24）。生成器必须
     * 先用 22x 的 move/from16 搬到低位，否则 dexlib2 会在写 dex 时报
     * "Invalid register: v24. Must be between v0 and v15"。
     */
    @Test
    fun noTwelveXInstructionExceedsV15() {
        val mmi = MutableMethodImplementation(40)
        val live = mmi.newLabelForIndex(0)
        val seq = FltPredicate.build(
            baseRegister = 24,
            scratch = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8),
            prime = 8191,
            live = live,
        )!!
        val offenders = seq.filter { it.format == org.jf.dexlib2.Format.Format12x }
            .mapNotNull { it as? org.jf.dexlib2.iface.instruction.TwoRegisterInstruction }
            .filter { it.registerA > 15 || it.registerB > 15 }
            .map { "${it.opcode} A=${it.registerA} B=${it.registerB}" }
        assertTrue("12x 指令的寄存器必须 ≤ v15，超限：$offenders", offenders.isEmpty())
    }

}
