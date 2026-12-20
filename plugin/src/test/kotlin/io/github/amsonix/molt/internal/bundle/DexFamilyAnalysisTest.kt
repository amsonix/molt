package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.analysis.ClassPath
import org.jf.dexlib2.analysis.DexClassProvider
import org.jf.dexlib2.analysis.MethodAnalyzer
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.ImmutableMethodParameter
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11n
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction12x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction23x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.immutable.reference.ImmutableTypeReference
import org.jf.dexlib2.writer.io.MemoryDataStore
import org.jf.dexlib2.writer.pool.DexPool
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * 族级前向分析：修正 dexlib2 把 float 字段/数组读取推断成 int 的盲点，并沿 move/合并传播。
 */
class DexFamilyAnalysisTest {

    private fun classPathFor(method: Method, vararg extraClasses: ImmutableClassDef): ClassPath {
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

    private fun fixtureClass(type: String, superclass: String = "Ljava/lang/Object;"): ImmutableClassDef =
        ImmutableClassDef(
            type,
            AccessFlags.PUBLIC.value,
            superclass,
            emptyList(),
            null,
            emptySet(),
            emptyList(),
            emptyList(),
        )

    private fun probe(instructions: List<Instruction>): Method = ImmutableMethod(
        "Lfixture/FamilyProbe;",
        "probe",
        listOf(
            ImmutableMethodParameter("[F", null, null),
            ImmutableMethodParameter("I", null, null),
        ),
        "I",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        ImmutableMethodImplementation(4, instructions, emptyList(), emptyList()),
    )

    private fun analyze(method: Method): DexFamilyAnalysis.Result {
        val analyzer = MethodAnalyzer(classPathFor(method), method, null, false)
        return DexFamilyAnalysis.analyze(method, analyzer)
    }

    @Test
    fun floatArrayReadMergedWithIntIsAConflict() {
        // v2=[F, v3=int 参数，v0/v1 为局部变量。
        // aget 读到 float 元素（dexlib2 推断为 int），与另一条路径的 int 合并后被读取。
        val method = probe(
            listOf(
                ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                ImmutableInstruction21t(Opcode.IF_EQZ, 3, 5),
                ImmutableInstruction23x(Opcode.AGET, 1, 2, 0),
                ImmutableInstruction10t(Opcode.GOTO, 2),
                ImmutableInstruction11n(Opcode.CONST_4, 1, 1),
                ImmutableInstruction23x(Opcode.ADD_INT, 0, 1, 1),
                ImmutableInstruction11x(Opcode.RETURN, 0),
            ),
        )

        val result = analyze(method)

        assertTrue(
            "expected a family conflict, got ${result.conflicts}",
            result.conflicts.any { it.startsWith("family-mix") },
        )
    }

    @Test
    fun disjointFamiliesOverwrittenBeforeReadAreSafe() {
        // float 元素与 int 在 L1 合流，但 v0 在读取前被重新赋值，读取处只有 int。
        val method = probe(
            listOf(
                ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                ImmutableInstruction21t(Opcode.IF_EQZ, 3, 4),
                ImmutableInstruction23x(Opcode.AGET, 0, 2, 0),
                ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                ImmutableInstruction23x(Opcode.ADD_INT, 0, 0, 0),
                ImmutableInstruction11x(Opcode.RETURN, 0),
            ),
        )

        val result = analyze(method)

        assertTrue("expected no conflict, got ${result.conflicts}", result.safe)
    }

    @Test
    fun constantIsCopiedByMove() {
        val method = probe(
            listOf(
                ImmutableInstruction11n(Opcode.CONST_4, 0, 7),
                ImmutableInstruction12x(Opcode.MOVE, 1, 0),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        assertEquals(7L, analyze(method).constantAt(2, 1))
    }

    @Test
    fun sameConstantOnBothPathsStaysConstant() {
        val method = probe(
            listOf(
                ImmutableInstruction11n(Opcode.CONST_4, 0, 7),
                ImmutableInstruction21t(Opcode.IF_EQZ, 3, 3),
                ImmutableInstruction11n(Opcode.CONST_4, 0, 7),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        assertEquals(7L, analyze(method).constantAt(3, 0))
    }

    @Test
    fun differentConstantsMergeToConstantAny() {
        val method = probe(
            listOf(
                ImmutableInstruction11n(Opcode.CONST_4, 0, 7),
                ImmutableInstruction21t(Opcode.IF_EQZ, 3, 3),
                ImmutableInstruction11n(Opcode.CONST_4, 0, 5),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        // ART 合并两个不同常量后仍是常量种类（只是范围变宽），并非普通 INTEGER。
        assertEquals(DexFamilyAnalysis.CONST_ANY, analyze(method).constantAt(3, 0))
    }

    @Test
    fun constantMergedWithNonConstantBecomesNonConstant() {
        val method = probe(
            listOf(
                ImmutableInstruction11n(Opcode.CONST_4, 0, 7),
                ImmutableInstruction21t(Opcode.IF_EQZ, 3, 4),
                ImmutableInstruction23x(Opcode.ADD_INT, 0, 3, 3),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        assertEquals(DexFamilyAnalysis.CONST_NON, analyze(method).constantAt(3, 0))
    }

    /**
     * v0 在两条路径上分别是 A 和 [secondType]，合流后被当作 A 的接收者调用。
     * 只有所有可能类型都能赋给 A 时才是安全的。
     */
    private fun receiverProbe(secondType: String): Method = ImmutableMethod(
        "Lfixture/A;",
        "probe",
        listOf(ImmutableMethodParameter("I", null, null)),
        "V",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        ImmutableMethodImplementation(
            2,
            listOf(
                ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                ImmutableInstruction21t(Opcode.IF_EQZ, 1, 8),
                ImmutableInstruction21c(Opcode.NEW_INSTANCE, 0, ImmutableTypeReference("Lfixture/A;")),
                ImmutableInstruction35c(
                    Opcode.INVOKE_DIRECT,
                    1,
                    0,
                    0,
                    0,
                    0,
                    0,
                    ImmutableMethodReference("Lfixture/A;", "<init>", emptyList(), "V"),
                ),
                ImmutableInstruction10t(Opcode.GOTO, 6),
                ImmutableInstruction21c(Opcode.NEW_INSTANCE, 0, ImmutableTypeReference(secondType)),
                ImmutableInstruction35c(
                    Opcode.INVOKE_DIRECT,
                    1,
                    0,
                    0,
                    0,
                    0,
                    0,
                    ImmutableMethodReference(secondType, "<init>", emptyList(), "V"),
                ),
                ImmutableInstruction35c(
                    Opcode.INVOKE_VIRTUAL,
                    1,
                    0,
                    0,
                    0,
                    0,
                    0,
                    ImmutableMethodReference("Lfixture/A;", "run", emptyList(), "V"),
                ),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
            emptyList(),
            emptyList(),
        ),
    )

    @Test
    fun mergedReceiverNotAssignableToInvokedClassIsAConflict() {
        val method = receiverProbe("Lfixture/C;")
        val classPath = classPathFor(
            method,
            fixtureClass("Lfixture/B;", "Lfixture/A;"),
            fixtureClass("Lfixture/C;"),
        )

        val result = DexFamilyAnalysis.analyze(method, MethodAnalyzer(classPath, method, null, false), classPath)

        assertTrue(
            "expected a receiver conflict, got ${result.conflicts}",
            result.conflicts.any { it.startsWith("reference-receiver") },
        )
    }

    @Test
    fun mergedReceiverAssignableToInvokedClassIsSafe() {
        val method = receiverProbe("Lfixture/B;")
        val classPath = classPathFor(
            method,
            fixtureClass("Lfixture/B;", "Lfixture/A;"),
        )

        val result = DexFamilyAnalysis.analyze(method, MethodAnalyzer(classPath, method, null, false), classPath)

        assertTrue(
            "expected no receiver conflict, got ${result.conflicts}",
            result.conflicts.none { it.startsWith("reference-receiver") },
        )
    }
}
