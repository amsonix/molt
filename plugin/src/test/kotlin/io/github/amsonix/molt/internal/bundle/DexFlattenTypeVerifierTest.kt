package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.analysis.ClassPath
import org.jf.dexlib2.analysis.DexClassProvider
import org.jf.dexlib2.analysis.RegisterType
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.MethodImplementation
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.SwitchPayload
import org.jf.dexlib2.iface.instruction.NarrowLiteralInstruction
import org.jf.dexlib2.iface.instruction.OffsetInstruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableExceptionHandler
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableTryBlock
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.ImmutableMethodParameter
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11n
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21ih
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21s
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction23x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction31t
import org.jf.dexlib2.immutable.instruction.ImmutableArrayPayload
import org.jf.dexlib2.immutable.instruction.ImmutablePackedSwitchPayload
import org.jf.dexlib2.immutable.instruction.ImmutableSwitchElement
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction12x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.immutable.reference.ImmutableTypeReference
import org.jf.dexlib2.writer.io.MemoryDataStore
import org.jf.dexlib2.writer.pool.DexPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * D1：用 dexlib2 MethodAnalyzer 比较平坦化前后的寄存器类型。
 *
 * ART 的常量精度与框架引用层级比 dexlib2 更精确，D1 对无法证明的方法采取保守拒绝：
 * 同一寄存器跨类型族、跨引用类型，或常量与非恒定定义混用后又用于 float/wide 时，
 * 在平坦化之前就跳过。下面的混合 int/String 用例即由该保守守卫拒绝。
 */
class DexFlattenTypeVerifierTest {
    private val config = DexControlFlowFlattener.Config()

    private fun classPathFor(
        method: Method,
        extraClasses: List<ImmutableClassDef> = emptyList(),
    ): ClassPath {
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
        extraClasses.forEach(pool::internClass)
        val store = MemoryDataStore()
        pool.writeTo(store)
        val dex = DexBackedDexFile.fromInputStream(null, ByteArrayInputStream(store.data))
        return ClassPath(DexClassProvider(dex))
    }

    private fun emptyClass(type: String): ImmutableClassDef = ImmutableClassDef(
        type,
        AccessFlags.PUBLIC.value,
        "Ljava/lang/Object;",
        emptyList(),
        null,
        emptySet(),
        emptyList(),
        emptyList(),
    )

    private fun refMixMethod(instructions: List<Instruction>): Method = ImmutableMethod(
        "Lfixture/TypeProbe;",
        "probe",
        listOf(
            ImmutableMethodParameter("I", null, null),
            ImmutableMethodParameter("Lfixture/RefA;", null, null),
            ImmutableMethodParameter("Lfixture/RefB;", null, null),
        ),
        "V",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        ImmutableMethodImplementation(4, instructions, emptyList(), emptyList()),
    )

    private fun referenceMergeInstructions() = listOf<Instruction>(
        ImmutableInstruction21t(Opcode.IF_EQZ, 1, 4),
        ImmutableInstruction12x(Opcode.MOVE_OBJECT, 0, 2),
        ImmutableInstruction10t(Opcode.GOTO, 2),
        ImmutableInstruction12x(Opcode.MOVE_OBJECT, 0, 3),
        ImmutableInstruction10x(Opcode.RETURN_VOID),
    )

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
    fun mixedFamiliesWithoutFloatStorageAreAllowed() {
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

        assertTrue("unexpected result: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals(
            "int/String family mix without float storage should be verified, not rejected",
            3,
            (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks,
        )
    }

    /** L1/L2 改写后的类型安全网：结构可序列化不代表类型正确。 */
    @Test
    fun postRewriteAnalysisRejectsMalformedMethod() {
        val valid = method(
            registerCount = 2,
            instructions = listOf(
                ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                ImmutableInstruction11x(Opcode.RETURN, 0),
            ),
        )
        val invalid = method(
            registerCount = 2,
            instructions = listOf(
                // move-result 必须紧跟 invoke；分析器会拒绝这种结构。
                ImmutableInstruction11x(Opcode.MOVE_RESULT, 0),
                ImmutableInstruction11x(Opcode.RETURN, 0),
            ),
        )

        assertTrue("valid method must analyze", DexFlattenTypeVerifier(classPathFor(valid)).analyzesCleanly(valid))
        assertFalse(
            "malformed move-result must be rejected",
            DexFlattenTypeVerifier(classPathFor(invalid)).analyzesCleanly(invalid),
        )
    }

    /**
     * v0 在两条互斥路径上分别是 int 和 String。共享 dispatcher 会把两种类型合到一个入口，
     * 每个目标单独成 region 时，region 入口恰好只有该目标原来的前驱。
     */
    @Test
    fun perTargetRegionsRecoverPathDisjointRegisterTypes() {
        val m = ImmutableMethod(
            "Lfixture/TypeProbe;",
            "probe",
            listOf(
                ImmutableMethodParameter("I", null, null),
                ImmutableMethodParameter("Ljava/lang/String;", null, null),
            ),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(
                3,
                listOf(
                    ImmutableInstruction21t(Opcode.IF_EQZ, 1, 4),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                    ImmutableInstruction10t(Opcode.GOTO, 3),
                    ImmutableInstruction12x(Opcode.MOVE_OBJECT, 0, 2),
                    ImmutableInstruction10t(Opcode.GOTO, 4),
                    ImmutableInstruction23x(Opcode.ADD_INT, 0, 0, 0),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                    ImmutableInstruction35c(
                        Opcode.INVOKE_VIRTUAL,
                        1,
                        0,
                        0,
                        0,
                        0,
                        0,
                        ImmutableMethodReference("Ljava/lang/String;", "length", emptyList(), "I"),
                    ),
                    ImmutableInstruction11x(Opcode.MOVE_RESULT, 0),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                ),
                emptyList(),
                emptyList(),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))

        val result = DexControlFlowFlattener.flatten(
            m,
            DexControlFlowFlattener.Config(partitionedFallback = false),
            verifier = verifier,
        )

        assertTrue("unexpected result: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertTrue(
            "per-target regions should recover the method: $result",
            (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks > 0,
        )
    }

    private fun methodWithFloatArrayParam(
        registerCount: Int,
        instructions: List<Instruction>,
    ): Method = ImmutableMethod(
        "Lfixture/TypeProbe;",
        "probe",
        listOf(
            ImmutableMethodParameter("I", null, null),
            ImmutableMethodParameter("[F", null, null),
        ),
        "I",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        ImmutableMethodImplementation(registerCount, instructions, emptyList(), emptyList()),
    )

    @Test
    fun floatArrayParameterUsesPreciseFamilyGuard() {
        val m = methodWithFloatArrayParam(
            registerCount = 3,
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
                    ImmutableMethodReference("Ljava/lang/String;", "length", emptyList(), "I"),
                ),
                ImmutableInstruction11x(Opcode.MOVE_RESULT, 0),
                ImmutableInstruction11x(Opcode.RETURN, 0),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))
        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("unexpected result: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        // v0 在不同路径上分别是 int 和 String，但读取处从不合并两种族：
        // 精确族分析证明安全后，粗守卫不再一刀切拒绝。
        assertTrue(
            "precise family analysis should allow flattening: $result",
            (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks > 0,
        )
    }

    /**
     * A wide local with both a numeric-constant and a non-constant definition trips the
     * constant-precision guard for the shared dispatcher. The partitioned fallback keeps
     * each target's predecessor set, so the guard is relaxed only for that candidate.
     */
    @Test
    fun partitionedDispatcherCanRecoverConstantPrecisionGuard() {
        val m = ImmutableMethod(
            "Lfixture/TypeProbe;",
            "probe",
            listOf(
                ImmutableMethodParameter("J", null, null),
                ImmutableMethodParameter("I", null, null),
            ),
            "J",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(
                5,
                listOf(
                    ImmutableInstruction21t(Opcode.IF_EQZ, 4, 5),
                    ImmutableInstruction21s(Opcode.CONST_WIDE_16, 0, 1),
                    ImmutableInstruction10t(Opcode.GOTO, 2),
                    ImmutableInstruction12x(Opcode.MOVE_WIDE, 0, 2),
                    ImmutableInstruction11x(Opcode.RETURN_WIDE, 0),
                ),
                emptyList(),
                emptyList(),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))

        val sharedOnly = DexControlFlowFlattener.flatten(
            m,
            DexControlFlowFlattener.Config(partitionedFallback = false),
            verifier = verifier,
        )
        assertTrue("unexpected shared result: $sharedOnly", sharedOnly is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals(
            "shared guarded candidate should report constant precision",
            "type-conflict:constant-precision",
            (sharedOnly as DexControlFlowFlattener.SafeFlattenResult.Ok).skipReason,
        )

        val partitioned = DexControlFlowFlattener.flatten(m, config, verifier = verifier)
        assertTrue("unexpected partitioned result: $partitioned", partitioned is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = partitioned as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("partitioned dispatcher should flatten: $partitioned", ok.blocks > 0)
        assertTrue("expected partitioned dispatcher", ok.partitioned)
    }

    @Test
    fun switchOnlyMethodsAreLoweredAndFlattened() {
        val m = ImmutableMethod(
            "Lfixture/TypeProbe;",
            "probe",
            listOf(ImmutableMethodParameter("I", null, null)),
            "I",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(
                2,
                listOf(
                    ImmutableInstruction31t(Opcode.PACKED_SWITCH, 1, 8),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, -1),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 2),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                    ImmutableInstruction10x(Opcode.NOP),
                    ImmutablePackedSwitchPayload(listOf(ImmutableSwitchElement(5, 5))),
                ),
                emptyList(),
                emptyList(),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))

        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("switch-only method should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("switch-only method should have blocks", ok.blocks > 0)
        val switches = ok.implementation.instructions.filter {
            it.opcode == Opcode.PACKED_SWITCH || it.opcode == Opcode.SPARSE_SWITCH
        }
        assertTrue("flattened method should have a switch dispatcher", switches.isNotEmpty())
        assertTrue(
            "the original switch selector (v1) must be lowered, not kept as a dispatcher input",
            switches.none { (it as OneRegisterInstruction).registerA == 1 },
        )
    }

    @Test
    fun switchOnlyWithManyCasesUsesLoweredBudget() {
        val instructions = mutableListOf<Instruction>()
        instructions += ImmutableInstruction31t(Opcode.PACKED_SWITCH, 1, 38)
        instructions += ImmutableInstruction11n(Opcode.CONST_4, 0, -1)
        instructions += ImmutableInstruction11x(Opcode.RETURN, 0)
        repeat(16) { i ->
            instructions += ImmutableInstruction11n(Opcode.CONST_4, 0, -8 + i)
            instructions += ImmutableInstruction11x(Opcode.RETURN, 0)
        }
        instructions += ImmutableInstruction10x(Opcode.NOP)
        instructions += ImmutablePackedSwitchPayload(
            (1..16).map { key -> ImmutableSwitchElement(key, 5 + 2 * (key - 1)) },
        )
        val m = ImmutableMethod(
            "Lfixture/TypeProbe;",
            "probe",
            listOf(ImmutableMethodParameter("I", null, null)),
            "I",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(2, instructions, emptyList(), emptyList()),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))

        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("16-case switch-only method should fit lowered budget: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("switch-only 16-case should have blocks: $result", ok.blocks > 0)
    }

    /**
     * switch-only 降级需要 5 个临时寄存器；低位整体平移会把 11n 的 v13 推到 v18。
     * 插入点搜索应把新寄存器放在窄编码之上（v14/v15 作 selector/key），方法仍可平坦化。
     */
    @Test
    fun switchOnlyWideningUsesInsertionPointAboveNarrowRegisters() {
        val m = method(
            registerCount = 18,
            instructions = listOf(
                ImmutableInstruction31t(Opcode.PACKED_SWITCH, 17, 8),
                ImmutableInstruction11n(Opcode.CONST_4, 13, -1),
                ImmutableInstruction11x(Opcode.RETURN, 13),
                ImmutableInstruction11n(Opcode.CONST_4, 13, 2),
                ImmutableInstruction11x(Opcode.RETURN, 13),
                ImmutableInstruction10x(Opcode.NOP),
                ImmutablePackedSwitchPayload(listOf(ImmutableSwitchElement(5, 5))),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))

        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue(
            "switch-only method should flatten via insertion point: $result",
            result is DexControlFlowFlattener.SafeFlattenResult.Ok,
        )
        assertTrue(
            "switch-only method should have blocks: $result",
            (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks > 0,
        )
    }

    @Test
    fun fillArrayMethodsAreFlattened() {
        val m = ImmutableMethod(
            "Lfixture/TypeProbe;",
            "probe",
            listOf(
                ImmutableMethodParameter("I", null, null),
                ImmutableMethodParameter("[I", null, null),
            ),
            "I",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(
                3,
                listOf(
                    ImmutableInstruction31t(Opcode.FILL_ARRAY_DATA, 2, 10),
                    ImmutableInstruction21t(Opcode.IF_LTZ, 1, 4),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 2),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                    ImmutableInstruction10x(Opcode.NOP),
                    ImmutableArrayPayload(4, listOf(1, 2, 3, 4)),
                ),
                emptyList(),
                emptyList(),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))

        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("fill-array method should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("fill-array method should have blocks", ok.blocks > 0)
    }

    @Test
    fun switchMethodsAreFlattened() {
        val m = ImmutableMethod(
            "Lfixture/TypeProbe;",
            "probe",
            listOf(ImmutableMethodParameter("I", null, null)),
            "I",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(
                2,
                listOf(
                    ImmutableInstruction31t(Opcode.PACKED_SWITCH, 1, 10),
                    ImmutableInstruction21t(Opcode.IF_EQZ, 1, 4),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 2),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                    ImmutableInstruction10x(Opcode.NOP),
                    ImmutablePackedSwitchPayload(listOf(ImmutableSwitchElement(5, 7))),
                ),
                emptyList(),
                emptyList(),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))

        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("switch method should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("switch method should have blocks", ok.blocks > 0)
    }

    @Test
    fun monitorMethodsAreFlattened() {
        val m = ImmutableMethod(
            "Lfixture/TypeProbe;",
            "probe",
            listOf(
                ImmutableMethodParameter("Ljava/lang/Object;", null, null),
                ImmutableMethodParameter("I", null, null),
            ),
            "I",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(
                3,
                listOf(
                    ImmutableInstruction11x(Opcode.MONITOR_ENTER, 1),
                    ImmutableInstruction21t(Opcode.IF_EQZ, 2, 5),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                    ImmutableInstruction11x(Opcode.MONITOR_EXIT, 1),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                    ImmutableInstruction11x(Opcode.MONITOR_EXIT, 1),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                ),
                emptyList(),
                emptyList(),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))

        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("monitor method should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("monitor method should have blocks", ok.blocks > 0)
    }

    @Test
    fun partitionedDispatcherAvoidsUninitializedRegisterMerge() {
        val m = method(
            registerCount = 2,
            instructions = listOf(
                ImmutableInstruction21t(Opcode.IF_EQZ, 1, 4),
                ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                ImmutableInstruction10t(Opcode.GOTO, 3),
                ImmutableInstruction12x(Opcode.MOVE, 0, 1),
                ImmutableInstruction10t(Opcode.GOTO, 2),
                ImmutableInstruction11x(Opcode.RETURN, 0),
                ImmutableInstruction11x(Opcode.RETURN, 0),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))
        val shared = DexControlFlowFlattener.flatten(
            m,
            DexControlFlowFlattener.Config(partitionedFallback = false),
            verifier = verifier,
        )
        assertTrue("unexpected result: $shared", shared is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals("unexpected result: $shared", 0, (shared as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks)
        assertTrue("unexpected result: $shared", shared.skipReason?.startsWith("type-conflict") == true)

        val stats = DexControlFlowFlattener.FlattenStats()
        val partitioned = DexControlFlowFlattener.flatten(m, config, stats, verifier)
        assertTrue("unexpected result: $partitioned", partitioned is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = partitioned as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("partitioned dispatcher should flatten: $partitioned", ok.blocks > 0)
        assertTrue("expected partitioned dispatcher", ok.partitioned)
        assertEquals(1, stats.flattened)
        assertEquals(1, stats.partitionedFlattened)
        assertEquals(0, executeGroupedInt(m, ok.implementation, 0))
        assertEquals(1, executeGroupedInt(m, ok.implementation, 1))
    }

    @Test
    fun mixedTypesMergedIntoReadNeedsPartitionedDispatcher() {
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
        val shared = DexControlFlowFlattener.flatten(
            m,
            DexControlFlowFlattener.Config(partitionedFallback = false),
            verifier = verifier,
        )
        // 每个目标单独成 region 后，入口只保留该目标原来的前驱集合，冲突消失，
        // 不再需要退回较弱的分区 dispatcher。
        assertTrue("unexpected result: $shared", shared is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val sharedOk = shared as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("fine regions should flatten: $shared", sharedOk.blocks > 0)
        assertTrue("expected the shared (stronger) dispatcher", !sharedOk.partitioned)

        val partitioned = DexControlFlowFlattener.flatten(m, config, verifier = verifier)
        assertTrue("unexpected result: $partitioned", partitioned is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = partitioned as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("fallback path should flatten: $partitioned", ok.blocks > 0)
    }

    /**
     * Two fully resolvable reference types in the same register are handed to the exact
     * verifier instead of the crude "any distinct reference type" guard. The merged value
     * is never read here, so flattening is safe.
     */
    @Test
    fun resolvedReferenceMergesAreAllowed() {
        val m = refMixMethod(referenceMergeInstructions())
        val verifier = DexFlattenTypeVerifier(
            classPathFor(
                m,
                listOf(emptyClass("Lfixture/RefA;"), emptyClass("Lfixture/RefB;")),
            ),
        )

        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("resolved reference mix should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertTrue(
            "resolved reference mix should have blocks",
            (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks > 0,
        )
    }

    /** Unresolved reference classes stay under the conservative guard. */
    @Test
    fun unresolvedReferenceMergesAreRejected() {
        val m = refMixMethod(referenceMergeInstructions())
        val verifier = DexFlattenTypeVerifier(classPathFor(m, listOf(emptyClass("Lfixture/RefA;"))))

        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("unresolved reference mix should not flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals(0, (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks)
        assertTrue(
            "unresolved reference mix should be a conservative type conflict: $result",
            result.skipReason?.startsWith("type-conflict") == true,
        )
    }

    /**
     * A register can hold uninitialized references before each <init> and different
     * initialized references afterwards. Resolved reference classes no longer trigger
     * the old blanket reference guard.
     */
    @Test
    fun resolvedUninitializedReferencesAreAllowed() {
        val m = ImmutableMethod(
            "Lfixture/TypeProbe;",
            "probe",
            listOf(ImmutableMethodParameter("I", null, null)),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(
                2,
                listOf(
                    ImmutableInstruction21t(Opcode.IF_EQZ, 1, 8),
                    ImmutableInstruction21c(Opcode.NEW_INSTANCE, 0, ImmutableTypeReference("Lfixture/RefA;")),
                    ImmutableInstruction35c(
                        Opcode.INVOKE_DIRECT,
                        1, 0, 0, 0, 0, 0,
                        ImmutableMethodReference("Lfixture/RefA;", "<init>", emptyList(), "V"),
                    ),
                    ImmutableInstruction10t(Opcode.GOTO, 6),
                    ImmutableInstruction21c(Opcode.NEW_INSTANCE, 0, ImmutableTypeReference("Lfixture/RefB;")),
                    ImmutableInstruction35c(
                        Opcode.INVOKE_DIRECT,
                        1, 0, 0, 0, 0, 0,
                        ImmutableMethodReference("Lfixture/RefB;", "<init>", emptyList(), "V"),
                    ),
                    ImmutableInstruction10x(Opcode.RETURN_VOID),
                ),
                emptyList(),
                emptyList(),
            ),
        )
        val verifier = DexFlattenTypeVerifier(
            classPathFor(m, listOf(emptyClass("Lfixture/RefA;"), emptyClass("Lfixture/RefB;"))),
        )

        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("resolved uninitialized reference mix should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertTrue(
            "resolved uninitialized reference mix should have blocks",
            (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks > 0,
        )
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

    @Test
    fun tryCatchMethodsKeepTheirExceptionTable() {
        val m = ImmutableMethod(
            "Lfixture/TypeProbe;",
            "probe",
            listOf(ImmutableMethodParameter("I", null, null)),
            "I",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(
                2,
                listOf(
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                    ImmutableInstruction21t(Opcode.IF_EQZ, 1, 3),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                    ImmutableInstruction11x(Opcode.MOVE_EXCEPTION, 0),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 2),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                ),
                listOf(
                    ImmutableTryBlock(
                        3,
                        1,
                        listOf(ImmutableExceptionHandler("Ljava/lang/RuntimeException;", 5)),
                    ),
                ),
                emptyList(),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))

        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("try/catch method should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("try/catch method should have blocks", ok.blocks > 0)
        val tryBlock = ok.implementation.tryBlocks.single()
        assertTrue("try/catch table must survive flattening", tryBlock.exceptionHandlers.isNotEmpty())

        fun instructionAt(target: Int): Instruction {
            var address = 0
            for (instruction in ok.implementation.instructions) {
                if (address == target) return instruction
                address += instruction.codeUnits
            }
            error("no instruction at code address $target")
        }

        val protectedInstruction = instructionAt(tryBlock.startCodeAddress)
        assertEquals(Opcode.CONST_4, protectedInstruction.opcode)
        assertEquals(1, (protectedInstruction as NarrowLiteralInstruction).narrowLiteral)
        val handler = tryBlock.exceptionHandlers.single()
        assertEquals(Opcode.MOVE_EXCEPTION, instructionAt(handler.handlerCodeAddress).opcode)
    }

    @Test
    fun tryCatchHandlerWithoutMoveExceptionIsFlattened() {
        val m = ImmutableMethod(
            "Lfixture/TypeProbe;",
            "probe",
            listOf(ImmutableMethodParameter("I", null, null)),
            "I",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(
                2,
                listOf(
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                    ImmutableInstruction21t(Opcode.IF_EQZ, 1, 3),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 2),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                ),
                listOf(
                    ImmutableTryBlock(
                        3,
                        1,
                        listOf(ImmutableExceptionHandler("Ljava/lang/RuntimeException;", 5)),
                    ),
                ),
                emptyList(),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))

        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("handler without move-exception should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue(ok.blocks > 0)
        val handler = ok.implementation.tryBlocks.single().exceptionHandlers.single()
        var address = 0
        var handlerInstruction: Instruction? = null
        for (instruction in ok.implementation.instructions) {
            if (address == handler.handlerCodeAddress) handlerInstruction = instruction
            address += instruction.codeUnits
        }
        assertEquals(Opcode.CONST_4, handlerInstruction?.opcode)
    }

    @Test
    fun tryCatchHandlerStartingWithGotoIsSafelySkipped() {
        val m = ImmutableMethod(
            "Lfixture/TypeProbe;",
            "probe",
            listOf(ImmutableMethodParameter("I", null, null)),
            "I",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(
                2,
                listOf(
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                    ImmutableInstruction21t(Opcode.IF_EQZ, 1, 3),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                    ImmutableInstruction10t(Opcode.GOTO, 1),
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 2),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                ),
                listOf(
                    ImmutableTryBlock(
                        3,
                        1,
                        listOf(ImmutableExceptionHandler("Ljava/lang/RuntimeException;", 5)),
                    ),
                ),
                emptyList(),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))

        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertEquals(0, ok.blocks)
        assertEquals("try-catch-layout", ok.skipReason)
    }

    @Test
    fun artCompatiblePrimitiveMergeRulesAreInstalled() {
        val m = method(
            registerCount = 2,
            instructions = listOf(ImmutableInstruction11x(Opcode.RETURN, 0)),
        )
        DexFlattenTypeVerifier(classPathFor(m))
        assertEquals(
            RegisterType.CONFLICTED,
            RegisterType.FLOAT_TYPE.merge(RegisterType.BYTE_TYPE).category,
        )
        assertEquals(
            RegisterType.CONFLICTED,
            RegisterType.LONG_LO_TYPE.merge(RegisterType.DOUBLE_LO_TYPE).category,
        )
    }

    /**
     * 真实工程 ART 失败的回归：float 参数寄存器在另一块被比较结果（DECODED 为 BYTE）
     * 覆盖，共享 dispatcher 把它们合并。dexlib2 默认把 Float+Byte 合并成 Float，会漏报。
     */
    @Test
    fun floatCompareResultMergingWithFloatUsesSharedDispatcherAfterRegionSplit() {
        val m = ImmutableMethod(
            "Lfixture/TypeProbe;",
            "probe",
            listOf(
                ImmutableMethodParameter("F", null, null),
                ImmutableMethodParameter("F", null, null),
                ImmutableMethodParameter("F", null, null),
            ),
            "F",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(
                4,
                listOf(
                    ImmutableInstruction23x(Opcode.CMPG_FLOAT, 0, 1, 2),
                    ImmutableInstruction21t(Opcode.IF_GEZ, 0, 3),
                    ImmutableInstruction11x(Opcode.RETURN, 2),
                    ImmutableInstruction23x(Opcode.CMPL_FLOAT, 2, 1, 3),
                    ImmutableInstruction21t(Opcode.IF_LEZ, 2, 3),
                    ImmutableInstruction11x(Opcode.RETURN, 3),
                    ImmutableInstruction11x(Opcode.RETURN, 1),
                ),
                emptyList(),
                emptyList(),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))
        val shared = DexControlFlowFlattener.flatten(
            m,
            DexControlFlowFlattener.Config(partitionedFallback = false),
            verifier = verifier,
        )
        // 多 region dispatcher 把目标拆成两组后，共享 dispatcher 不再把所有前驱
        // 合到一个入口，float 合并冲突因此消失，不需要退回较弱的分区形态。
        assertTrue("shared dispatcher should flatten: $shared", shared is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = shared as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("shared dispatcher should rewrite blocks: $shared", ok.blocks > 0)
        assertTrue("expected the shared (stronger) dispatcher", !ok.partitioned)
    }


    /**
     * 宽化后 const/high16 也必须随其它寄存器一起移动；否则会写入 state 寄存器并把
     * 本应保持 float 的参数寄存器留成 int。直接映射检查会拒绝任何寄存器错位。
     */
    @Test
    fun constHigh16IsShiftedWhenFlatteningWidens() {
        val m = ImmutableMethod(
            "Lfixture/TypeProbe;",
            "probe",
            listOf(ImmutableMethodParameter("I", null, null)),
            "F",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(
                2,
                listOf(
                    ImmutableInstruction21t(Opcode.IF_EQZ, 1, 5),
                    ImmutableInstruction21ih(Opcode.CONST_HIGH16, 0, 0x3f800000),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                    ImmutableInstruction21ih(Opcode.CONST_HIGH16, 0, 0),
                    ImmutableInstruction11x(Opcode.RETURN, 0),
                ),
                emptyList(),
                emptyList(),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))
        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("const/high16 method should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertTrue(
            "const/high16 method should actually be flattened",
            (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks > 0,
        )
    }


    /** Minimal interpreter for the int-only partitioned-dispatcher semantics fixtures. */
    private fun executeGroupedInt(
        method: Method,
        implementation: MethodImplementation,
        argument: Int,
    ): Int? {
        val instructions = implementation.instructions.toList()
        val addressOf = IntArray(instructions.size + 1)
        val indexOfAddress = HashMap<Int, Int>()
        var address = 0
        instructions.forEachIndexed { index, instruction ->
            addressOf[index] = address
            indexOfAddress[address] = index
            address += instruction.codeUnits
        }
        addressOf[instructions.size] = address
        val registers = IntArray(implementation.registerCount)
        registers[implementation.registerCount - 1] = argument
        var index = 0
        var steps = 0
        while (steps++ < 10_000) {
            val instruction = instructions[index]
            val next = when (instruction.opcode) {
                Opcode.CONST_4, Opcode.CONST_16, Opcode.CONST -> {
                    val destination = (instruction as OneRegisterInstruction).registerA
                    registers[destination] = (instruction as NarrowLiteralInstruction).narrowLiteral
                    index + 1
                }
                Opcode.MOVE -> {
                    val pair = instruction as TwoRegisterInstruction
                    registers[pair.registerA] = registers[pair.registerB]
                    index + 1
                }
                Opcode.IF_EQZ, Opcode.IF_NEZ -> {
                    val register = (instruction as OneRegisterInstruction).registerA
                    val offset = (instruction as OffsetInstruction).codeOffset
                    val taken = if (instruction.opcode == Opcode.IF_EQZ) {
                        registers[register] == 0
                    } else {
                        registers[register] != 0
                    }
                    if (taken) indexOfAddress.getValue(addressOf[index] + offset) else index + 1
                }
                Opcode.IF_EQ, Opcode.IF_NE -> {
                    val pair = instruction as TwoRegisterInstruction
                    val offset = (instruction as OffsetInstruction).codeOffset
                    val taken = if (instruction.opcode == Opcode.IF_EQ) {
                        registers[pair.registerA] == registers[pair.registerB]
                    } else {
                        registers[pair.registerA] != registers[pair.registerB]
                    }
                    if (taken) indexOfAddress.getValue(addressOf[index] + offset) else index + 1
                }
                Opcode.GOTO -> {
                    val offset = (instruction as OffsetInstruction).codeOffset
                    indexOfAddress.getValue(addressOf[index] + offset)
                }
                Opcode.XOR_INT -> {
                    val triple = instruction as org.jf.dexlib2.iface.instruction.ThreeRegisterInstruction
                    registers[triple.registerA] = registers[triple.registerB] xor registers[triple.registerC]
                    index + 1
                }
                Opcode.PACKED_SWITCH, Opcode.SPARSE_SWITCH -> {
                    val register = (instruction as OneRegisterInstruction).registerA
                    val payload = instructions[indexOfAddress.getValue(addressOf[index] + (instruction as OffsetInstruction).codeOffset)] as SwitchPayload
                    val element = payload.switchElements.firstOrNull { it.key == registers[register] }
                    if (element != null) {
                        indexOfAddress.getValue(addressOf[index] + element.offset)
                    } else {
                        index + 1
                    }
                }
                Opcode.RETURN -> return registers[(instruction as OneRegisterInstruction).registerA]
                else -> error("unsupported opcode in test fixture: ${instruction.opcode}")
            }
            index = next
        }
        return null
    }
}
