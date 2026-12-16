package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.MethodImplementationBuilder
import org.jf.dexlib2.builder.instruction.BuilderInstruction10x
import org.jf.dexlib2.builder.instruction.BuilderInstruction35c
import org.jf.dexlib2.builder.instruction.BuilderInstruction3rc
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `res/raw` 调用点改写（P0 第 1/3 步：DEX 侧）。
 *
 * 目标形态：`invoke-virtual {vRes, vId}, Resources->openRawResource(I)` 换成
 * `invoke-static {vRes, vId}, RawAssets->open(Resources,I)` —— 参数形状完全一致，
 * 不需要腾寄存器，因此动态 id 也能工作。
 */
class RawResourceOpenRewriterTest {

    private val helper = "Lcom/example/shell/fogassets/RawAssets;"
    private val resources = "Landroid/content/res/Resources;"
    private val oneArg = "(I)Ljava/io/InputStream;"
    private val twoArg = "(ILandroid/util/TypedValue;)Ljava/io/InputStream;"

    private fun classWith(
        classDescriptor: String,
        paramTypes: List<String>,
        registerCount: Int = paramTypes.size,
        instructions: MethodImplementationBuilder.() -> Unit,
    ): ClassDef {
        val builder = MethodImplementationBuilder(registerCount)
        builder.instructions()
        builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
        val method = ImmutableMethod(
            classDescriptor,
            "read",
            paramTypes.map { org.jf.dexlib2.immutable.ImmutableMethodParameter(it, null, null) },
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            builder.methodImplementation,
        )
        return ImmutableClassDef(
            classDescriptor,
            AccessFlags.PUBLIC.value,
            "Ljava/lang/Object;",
            null,
            null,
            null,
            emptyList(),
            emptyList(),
            listOf(method),
            emptyList(),
        )
    }

    private fun callOneArg() = classWith("Lfixture/RawUser;", listOf(resources, "I")) {
        addInstruction(
            BuilderInstruction35c(
                Opcode.INVOKE_VIRTUAL,
                2,
                0,
                1,
                0,
                0,
                0,
                ImmutableMethodReference(resources, "openRawResource", listOf("I"), "Ljava/io/InputStream;"),
            ),
        )
    }

    private fun methodCalls(classDef: ClassDef): List<String> =
        (classDef.directMethods + classDef.virtualMethods).flatMap { m ->
            m.implementation?.instructions?.mapNotNull { ins ->
                val ref = (ins as? ReferenceInstruction)?.reference as? MethodReference ?: return@mapNotNull null
                "${ref.definingClass}->${ref.name}${ref.parameterTypes}"
            } ?: emptyList()
        }

    @Test
    fun rewritesOneArgCallToHelper() {
        val outcome = RawResourceOpenRewriter.rewrite(callOneArg(), helper)

        assertEquals("应改写 1 处", 1, outcome.rewritten)
        val calls = methodCalls(outcome.classDef)
        assertTrue("必须调用 helper: $calls", calls.any { it.startsWith("$helper->open") })
        assertTrue(
            "不得再直接调用 Resources.openRawResource: $calls",
            calls.none { it.contains("openRawResource") },
        )
    }

    /** 反向断言：不做改写时原调用必须还在 —— 证明上面的断言真的在看指令。 */
    @Test
    fun leavesCallWhenNotRewritten() {
        val calls = methodCalls(callOneArg())
        assertTrue("原始调用应存在: $calls", calls.any { it.contains("openRawResource") })
    }

    /** 两参形态改写到 helper 的三参 overload，TypedValue 由 helper 内部先交给 framework 填充。 */
    @Test
    fun rewritesTwoArgCallToTypedValueOverload() {
        val classDef = classWith("Lfixture/RawUser;", listOf(resources, "I", "Landroid/util/TypedValue;")) {
            addInstruction(
                BuilderInstruction35c(
                    Opcode.INVOKE_VIRTUAL,
                    3,
                    0,
                    1,
                    2,
                    0,
                    0,
                    ImmutableMethodReference(
                        resources,
                        "openRawResource",
                        listOf("I", "Landroid/util/TypedValue;"),
                        "Ljava/io/InputStream;",
                    ),
                ),
            )
        }
        val outcome = RawResourceOpenRewriter.rewrite(classDef, helper)

        assertEquals("两参形态应改写 1 处", 1, outcome.rewritten)
        assertEquals("其中 TypedValue 形态 1 处", 1, outcome.twoArgRewritten)
        val calls = methodCalls(outcome.classDef)
        assertTrue("必须调用 helper 三参 overload: $calls", calls.any {
            it.startsWith("$helper->open") && it.contains("TypedValue")
        })
        assertTrue(
            "不得再直接调用 Resources.openRawResource: $calls",
            calls.none { it.contains("openRawResource") },
        )
        assertEquals(twoArg, twoArg)
    }

    @Test
    fun rewritesTwoArgRangeCallWithTypedValueOverload() {
        val classDef = classWith(
            "Lfixture/RawUser;",
            listOf(resources, "I", "Landroid/util/TypedValue;"),
            registerCount = 3,
        ) {
            addInstruction(
                BuilderInstruction3rc(
                    Opcode.INVOKE_VIRTUAL_RANGE,
                    0,
                    3,
                    ImmutableMethodReference(
                        resources,
                        "openRawResource",
                        listOf("I", "Landroid/util/TypedValue;"),
                        "Ljava/io/InputStream;",
                    ),
                ),
            )
        }

        val outcome = RawResourceOpenRewriter.rewrite(classDef, helper)

        assertEquals(1, outcome.rewritten)
        assertEquals(1, outcome.twoArgRewritten)
        val call = outcome.classDef.directMethods.first().implementation!!.instructions.first()
        assertEquals(Opcode.INVOKE_STATIC_RANGE, call.opcode)
        val range = call as org.jf.dexlib2.iface.instruction.RegisterRangeInstruction
        assertEquals("receiver 寄存器必须照抄", 0, range.startRegister)
        assertEquals("三参 helper 需要 3 个连续寄存器", 3, range.registerCount)
        val target = (call as ReferenceInstruction).reference as MethodReference
        assertEquals("$helper->open", "${target.definingClass}->${target.name}")
        assertTrue("range 形态也必须走 TypedValue overload", target.parameterTypes.contains("Landroid/util/TypedValue;"))
    }

    /** 与 res/raw 无关的类原样返回（避免无谓重建）。 */
    @Test
    fun returnsSameInstanceWhenNothingToDo() {
        val classDef = classWith("Lfixture/Other;", emptyList()) { }
        val outcome = RawResourceOpenRewriter.rewrite(classDef, helper)
        assertTrue("应返回同一实例", outcome.classDef === classDef)
        assertEquals(0, outcome.rewritten)
        assertEquals(0, outcome.twoArgRewritten)
    }

    /**
     * 真机回归：参数寄存器未必相邻。实测产物是 `invoke-virtual {v0, v2}`（id 在 v2），
     * 按 `首寄存器 + 1` 拼会变成 {v0, v1}，把 id 换成无关寄存器 → 运行期 NotFoundException。
     */
    @Test
    fun keepsNonAdjacentArgumentRegisters() {
        val classDef = classWith("Lfixture/RawUser;", listOf(resources, "I"), registerCount = 3) {
            addInstruction(
                BuilderInstruction35c(
                    Opcode.INVOKE_VIRTUAL,
                    2,
                    0,
                    2,
                    0,
                    0,
                    0,
                    ImmutableMethodReference(resources, "openRawResource", listOf("I"), "Ljava/io/InputStream;"),
                ),
            )
        }

        val outcome = RawResourceOpenRewriter.rewrite(classDef, helper)

        assertEquals(1, outcome.rewritten)
        val call = outcome.classDef.directMethods.first().implementation!!
            .instructions.first() as org.jf.dexlib2.iface.instruction.FiveRegisterInstruction
        assertEquals(Opcode.INVOKE_STATIC, call.opcode)
        assertEquals("Resources 寄存器必须照抄", 0, call.registerC)
        assertEquals("id 寄存器必须照抄，不能假定与 Resources 相邻", 2, call.registerD)
    }

    /**
     * 真机回归：helper 自己内部的 `res.openRawResource(id)` 不得被改写。
     * 改写了就是 `RawAssets.open` 调自己 —— 无限递归，真机 StackOverflowError。
     */
    @Test
    fun doesNotRewriteHelperInsideItself() {
        val helperClass = classWith(helper, listOf(resources, "I")) {
            addInstruction(
                BuilderInstruction35c(
                    Opcode.INVOKE_VIRTUAL,
                    2,
                    0,
                    1,
                    0,
                    0,
                    0,
                    ImmutableMethodReference(resources, "openRawResource", listOf("I"), "Ljava/io/InputStream;"),
                ),
            )
        }

        val outcome = RawResourceOpenRewriter.rewrite(helperClass, helper)

        assertEquals("helper 自身不得改写", 0, outcome.rewritten)
        assertTrue("应返回同一实例", outcome.classDef === helperClass)
        assertTrue(
            "helper 内部必须保留原始 openRawResource 调用: ${methodCalls(outcome.classDef)}",
            methodCalls(outcome.classDef).any { it.contains("openRawResource") },
        )
    }
}
