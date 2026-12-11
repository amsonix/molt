package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.immutable.ImmutableExceptionHandler
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.ImmutableTryBlock
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10t
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dex 层平坦化的**安全网**。
 *
 * 核心变换（块重建 + dispatch）尚未实现，因此这些测试锁定的是"不该动的方法一个都不动"：
 * 任何不适用形态都必须原样返回，绝不能产出半成品交给 R8/ART。
 */
class DexControlFlowFlattenerTest {

    private val config = DexControlFlowFlattener.Config()

    private fun method(
        name: String = "probe",
        registerCount: Int = 4,
        instructions: List<org.jf.dexlib2.iface.instruction.Instruction>,
        tryBlocks: List<ImmutableTryBlock> = emptyList(),
    ): Method = ImmutableMethod(
        "Lfixture/Probe;",
        name,
        emptyList(),
        "V",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        ImmutableMethodImplementation(registerCount, instructions, tryBlocks, emptyList()),
    )

    private fun flatten(method: Method) = DexControlFlowFlattener.flatten(method, config)

    @Test
    fun constructorsAreNeverTouched() {
        val m = method(name = "<init>", instructions = listOf(ImmutableInstruction10x(Opcode.RETURN_VOID)))
        val result = flatten(m)

        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals(0, (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks)
    }

    @Test
    fun tryCatchMethodsAreSkipped() {
        // try/catch 与块边界交叉，重算异常表成本高且容易出错——直接不碰。
        val tryBlock = ImmutableTryBlock(
            0, // startCodeAddress
            2, // codeUnitCount
            listOf(ImmutableExceptionHandler("Ljava/lang/Exception;", 2)),
        )
        val m = method(
            instructions = listOf(
                ImmutableInstruction10x(Opcode.NOP),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
            tryBlocks = listOf(tryBlock),
        )

        val result = flatten(m)
        assertTrue("应安全跳过", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals(0, (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks)
    }

    @Test
    fun monitorMethodsAreSkipped() {
        val m = method(
            instructions = listOf(
                ImmutableInstruction11x(Opcode.MONITOR_ENTER, 0),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        val result = flatten(m)
        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals(0, (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks)
    }

    /** 单块方法（无跳转）没有可平坦化的控制流。 */
    @Test
    fun singleBlockIsNotApplicable() {
        val m = method(
            instructions = listOf(
                ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0),
            ),
        )

        val result = flatten(m)
        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Failed)
        assertEquals("single-block", (result as DexControlFlowFlattener.SafeFlattenResult.Failed).reason)
    }

    /**
     * 没有空闲寄存器时必须拒绝。
     *
     * state 变量只能放在"从未被引用"的寄存器里（`getRegisterCount()` 只读，无法扩栈），
     * 一个都没剩就只能跳过——绝不挪用可能有活值的寄存器。
     */
    @Test
    fun refusesWhenNoFreeRegister() {
        // 2 个寄存器，全部被引用，且有分支（这样才会走到找寄存器的分支）。
        val m = method(
            registerCount = 2,
            instructions = listOf(
                ImmutableInstruction21t(Opcode.IF_EQZ, 0, 2),
                ImmutableInstruction11x(Opcode.RETURN_OBJECT, 1),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        val result = flatten(m)
        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Failed)
        assertEquals("no-free-register", (result as DexControlFlowFlattener.SafeFlattenResult.Failed).reason)
    }

    /** 未实现阶段：有分支且有空闲寄存器时，也必须原样返回而不是产出半成品。 */
    @Test
    fun doesNotEmitPartialTransformWhileUnimplemented() {
        val m = method(
            registerCount = 4,
            instructions = listOf(
                ImmutableInstruction21t(Opcode.IF_EQZ, 0, 2),
                ImmutableInstruction11x(Opcode.RETURN_OBJECT, 1),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        val result = flatten(m)
        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals(0, (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks)
        assertTrue(
            "任何情况下都不能把未完成变换交给下游",
            DexControlFlowFlattener.skipReasons.containsKey("not-implemented"),
        )
    }
}
