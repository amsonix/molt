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

    /**
     * 无条件 `goto` 会被改写成 `const state + goto dispatch`，并在方法尾部追加分派表。
     *
     * 这里做的是**结构验证**：dex 不能在 JVM 上直接执行，语义等价性必须靠真机/D8 验证，
     * 已在 PLAN 里标为待办。结构验证能排除"指令序列非法"这类会让 ART 直接拒绝的错误。
     */
    @Test
    fun gotoIsRewrittenToStateDispatch() {
        val m = method(
            registerCount = 4,
            instructions = listOf(
                ImmutableInstruction10t(Opcode.GOTO, 2),   // 跳到 index 2
                ImmutableInstruction11x(Opcode.RETURN_OBJECT, 1),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        val result = flatten(m)
        assertTrue("应被平坦化：$result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("块数应大于 0", ok.blocks > 0)

        val rewritten = ok.implementation.instructions.toList()
        assertTrue(
            "必须出现 const/16 形式的 state 赋值",
            rewritten.any { it.opcode == Opcode.CONST_16 },
        )
        assertTrue(
            "必须出现分派用的 goto",
            rewritten.any { it.opcode == Opcode.GOTO },
        )
        assertTrue(
            "分派链必须包含 IF_NE 比较",
            rewritten.any { it.opcode == Opcode.IF_NE },
        )
        // 序列化必须成功——结构非法会在这里直接抛。
        assertTrue(serialize(m, ok.implementation) > 0)
    }

    /** 纯线性方法（无任何跳转）没有可平坦化的控制流。 */
    @Test
    fun linearMethodWithoutBranchesIsLeftAlone() {
        val m = method(
            registerCount = 4,
            instructions = listOf(
                ImmutableInstruction11x(Opcode.RETURN_OBJECT, 1),
            ),
        )

        val result = flatten(m)
        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Failed)
        assertEquals("single-block", (result as DexControlFlowFlattener.SafeFlattenResult.Failed).reason)
    }

    /**
     * 条件跳转会被展开成 taken / fall 两条 state 赋值。
     *
     * 展开后原 `if` 的目标必须指向"taken 分支的 state 赋值"，否则 ART 会在
     * 运行时走到错误的块——结构验证在这里能挡住明显的错接。
     */
    @Test
    fun conditionalBranchIsExpanded() {
        val m = method(
            registerCount = 4,
            instructions = listOf(
                ImmutableInstruction21t(Opcode.IF_EQZ, 0, 2),
                ImmutableInstruction11x(Opcode.RETURN_OBJECT, 1),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        val result = flatten(m)
        assertTrue("应被平坦化：$result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue(ok.blocks > 0)

        val rewritten = ok.implementation.instructions.toList()
        // 原 if 仍在（作为分支入口），后面紧跟 fall 的 state 赋值与 dispatch 跳转。
        val ifIndex = rewritten.indexOfFirst { it.opcode == Opcode.IF_EQZ }
        assertTrue("if 必须保留", ifIndex >= 0)
        assertEquals("if 后应是 fall 的 const/16", Opcode.CONST_16, rewritten[ifIndex + 1].opcode)
        assertEquals("再跟一条 goto dispatch", Opcode.GOTO, rewritten[ifIndex + 2].opcode)
        assertEquals("然后是 taken 的 const/16", Opcode.CONST_16, rewritten[ifIndex + 3].opcode)
        assertEquals(
            "taken 路径也必须 goto dispatch，否则会顺着执行 fall 的代码",
            Opcode.GOTO,
            rewritten[ifIndex + 4].opcode,
        )

        assertTrue(serialize(m, ok.implementation) > 0)
    }

    /** 把方法写回一个最小 dex，返回字节数；结构非法会抛异常。 */
    private fun serialize(method: Method, implementation: org.jf.dexlib2.iface.MethodImplementation): Int {
        val rebuilt = ImmutableMethod(
            method.definingClass,
            method.name,
            method.parameters,
            method.returnType,
            method.accessFlags,
            null,
            null,
            implementation,
        )
        val classDef = org.jf.dexlib2.immutable.ImmutableClassDef(
            method.definingClass,
            AccessFlags.PUBLIC.value,
            "Ljava/lang/Object;",
            emptyList(),
            null,
            emptySet(),
            emptyList(),
            listOf(rebuilt),
        )
        val pool = org.jf.dexlib2.writer.pool.DexPool(org.jf.dexlib2.Opcodes.getDefault())
        pool.internClass(classDef)
        val store = org.jf.dexlib2.writer.io.MemoryDataStore()
        pool.writeTo(store)
        return store.data.size
    }
}
