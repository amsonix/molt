package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableExceptionHandler
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.ImmutableTryBlock
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction20t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction31c
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.writer.io.MemoryDataStore
import org.jf.dexlib2.writer.pool.DexPool
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 结构校验器的正反例。**它只证明结构**：寄存器不越界、分支/payload 目标在指令边界、
 * try/handler 合法；ART 的类型合并问题仍然只能靠真机（见 RESEARCH §6.1 / §8.1）。
 */
class DexStructureVerifierTest {

    @Test
    fun validMethodPasses() {
        val result = DexStructureVerifier.verify(
            dexWith(
                method(
                    registerCount = 2,
                    instructions = listOf(
                        ImmutableInstruction31c(
                            Opcode.CONST_STRING_JUMBO, 0, ImmutableStringReference("hello"),
                        ),
                        ImmutableInstruction10x(Opcode.RETURN_VOID),
                    ),
                ),
            ),
        )
        assertTrue("valid dex should pass, got ${result.issues}", result.verified)
        assertTrue("method count should be counted", result.methods == 1)
    }

    @Test
    fun registerOutOfRangeIsReported() {
        val result = DexStructureVerifier.verify(
            dexWith(
                method(
                    registerCount = 1,
                    instructions = listOf(
                        ImmutableInstruction31c(
                            Opcode.CONST_STRING_JUMBO, 3, ImmutableStringReference("hello"),
                        ),
                        ImmutableInstruction10x(Opcode.RETURN_VOID),
                    ),
                ),
            ),
        )
        assertFalse(result.verified)
        assertTrue(result.issues.toString(), result.issues.any { it.contains("使用 v3") })
    }

    @Test
    fun branchTargetNotOnInstructionStartIsReported() {
        val result = DexStructureVerifier.verify(
            dexWith(
                method(
                    registerCount = 1,
                    instructions = listOf(
                        ImmutableInstruction20t(Opcode.GOTO_16, 100),
                        ImmutableInstruction10x(Opcode.RETURN_VOID),
                    ),
                ),
            ),
        )
        assertFalse(result.verified)
        assertTrue(result.issues.toString(), result.issues.any { it.contains("目标 100 不在指令边界") })
    }

    @Test
    fun tryHandlerOutsideCodeIsReported() {
        val result = DexStructureVerifier.verify(
            dexWith(
                method(
                    registerCount = 1,
                    instructions = listOf(ImmutableInstruction10x(Opcode.RETURN_VOID)),
                    tryBlocks = listOf(
                        ImmutableTryBlock(
                            0, 1, listOf(ImmutableExceptionHandler(null, 99)),
                        ),
                    ),
                ),
            ),
        )
        assertFalse(result.verified)
        assertTrue(result.issues.toString(), result.issues.any { it.contains("handler=99 不在指令边界") })
    }

    private fun dexWith(method: ImmutableMethod): ByteArray {
        val cls = ImmutableClassDef(
            CLASS,
            AccessFlags.PUBLIC.value,
            "Ljava/lang/Object;",
            emptyList(),
            null,
            emptyList(),
            emptyList(),
            emptyList(),
            listOf(method),
            emptyList(),
        )
        val pool = DexPool(Opcodes.getDefault())
        pool.internClass(cls)
        val store = MemoryDataStore()
        pool.writeTo(store)
        return store.data
    }

    private fun method(
        registerCount: Int,
        instructions: List<Instruction>,
        tryBlocks: List<ImmutableTryBlock> = emptyList(),
    ): ImmutableMethod = ImmutableMethod(
        CLASS,
        "run",
        emptyList(),
        "V",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        emptySet(),
        emptySet(),
        ImmutableMethodImplementation(
            registerCount,
            instructions,
            tryBlocks,
            emptyList(),
        ),
    )

    private companion object {
        const val CLASS = "Lcom/example/Probe;"
    }
}
