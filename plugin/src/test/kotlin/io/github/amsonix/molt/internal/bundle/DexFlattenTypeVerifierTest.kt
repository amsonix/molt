package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.analysis.ClassPath
import org.jf.dexlib2.analysis.DexClassProvider
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.ImmutableMethodParameter
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11n
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.writer.io.MemoryDataStore
import org.jf.dexlib2.writer.pool.DexPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * D1：用 dexlib2 MethodAnalyzer 比较平坦化前后的寄存器读取类型。
 *
 * 两个用例故意让 v0 同时被当作 int 和 String：旧 `mixed-register-kinds` 都会跳过；
 * 前者每个 block 都先写后读、平坦化安全，后者会把 C 路径的 String 合并到 B 路径的
 * `return v0`，必须被新的类型验证器拒绝。
 */
class DexFlattenTypeVerifierTest {
    private val config = DexControlFlowFlattener.Config()

    private fun classPathFor(method: Method): ClassPath {
        val classDef = ImmutableClassDef(
            method.definingClass,
            AccessFlags.PUBLIC.value,
            "Ljava/lang/Object;",
            emptyList(),
            null,
            emptySet(),
            emptyList(),
            listOf(method),
        )
        val pool = DexPool(Opcodes.getDefault())
        pool.internClass(classDef)
        val store = MemoryDataStore()
        pool.writeTo(store)
        val dex = DexBackedDexFile.fromInputStream(null, ByteArrayInputStream(store.data))
        return ClassPath(DexClassProvider(dex))
    }

    private fun method(
        registerCount: Int,
        instructions: List<Instruction>,
    ): Method = ImmutableMethod(
        "Lfixture/TypeProbe;",
        "probe",
        listOf(ImmutableMethodParameter("I", null, null)),
        "I",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        ImmutableMethodImplementation(registerCount, instructions, emptyList(), emptyList()),
    )

    @Test
    fun mixedButEachBlockDefinesBeforeReadIsFlattened() {
        val m = method(
            registerCount = 2,
            instructions = listOf(
                ImmutableInstruction21t(Opcode.IF_EQZ, 1, 4),
                ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                ImmutableInstruction11x(Opcode.RETURN, 0),
                ImmutableInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference("x")),
                ImmutableInstruction35c(
                    Opcode.INVOKE_VIRTUAL,
                    1,
                    0,
                    0,
                    0,
                    0,
                    0,
                    ImmutableMethodReference(
                        "Ljava/lang/String;",
                        "length",
                        emptyList(),
                        "I",
                    ),
                ),
                ImmutableInstruction11x(Opcode.MOVE_RESULT, 0),
                ImmutableInstruction11x(Opcode.RETURN, 0),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))
        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("应通过类型验证: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertTrue("应真正平坦化: $result", (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks > 0)
    }

    @Test
    fun mixedTypesMergedIntoReadAreRejected() {
        val m = method(
            registerCount = 3,
            instructions = listOf(
                ImmutableInstruction21t(Opcode.IF_EQZ, 2, 5),
                ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                ImmutableInstruction10t(Opcode.GOTO, 1),
                ImmutableInstruction11x(Opcode.RETURN, 0),
                ImmutableInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference("x")),
                ImmutableInstruction10t(Opcode.GOTO, 1),
                ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                ImmutableInstruction11x(Opcode.RETURN, 0),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))
        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("unexpected result: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals("unexpected result: $result", 0, (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks)
        assertEquals("unexpected result: $result", "type-conflict", result.skipReason)
    }

    @Test
    fun withoutVerifierOldMixedGuardStillSkips() {
        val m = method(
            registerCount = 3,
            instructions = listOf(
                ImmutableInstruction21t(Opcode.IF_EQZ, 2, 5),
                ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                ImmutableInstruction10t(Opcode.GOTO, 1),
                ImmutableInstruction11x(Opcode.RETURN, 0),
                ImmutableInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference("x")),
                ImmutableInstruction10t(Opcode.GOTO, 1),
                ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                ImmutableInstruction11x(Opcode.RETURN, 0),
            ),
        )
        val result = DexControlFlowFlattener.flatten(m, config)

        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals(0, (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks)
        assertEquals("mixed-register-kinds", result.skipReason)
    }
}
