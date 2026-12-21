package io.github.amsonix.molt.internal.cff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.IntInsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.LineNumberNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TypeInsnNode
import org.objectweb.asm.tree.TableSwitchInsnNode
import org.objectweb.asm.tree.TryCatchBlockNode
import org.objectweb.asm.tree.VarInsnNode

class CffClassTransformerTest {

    private fun classBytesOf(node: ClassNode): ByteArray {
        val w = org.objectweb.asm.ClassWriter(0)
        node.accept(w)
        return w.toByteArray()
    }

    private fun fixture(): ByteArray {
        val node = ClassNode()
        node.version = Opcodes.V17
        node.access = Opcodes.ACC_PUBLIC
        node.name = "fixture/CffFixture"
        node.superName = "java/lang/Object"
        val method = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "run",
            "(I)I",
            null,
            null,
        )
        val elseLabel = LabelNode()
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
        method.instructions.add(JumpInsnNode(Opcodes.IFGE, elseLabel))
        method.instructions.add(InsnNode(Opcodes.ICONST_0))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        method.instructions.add(elseLabel)
        method.instructions.add(InsnNode(Opcodes.ICONST_1))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        node.methods.add(method)

        val local = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "local",
            "(I)I",
            null,
            null,
        )
        val skip = LabelNode()
        local.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
        local.instructions.add(InsnNode(Opcodes.ICONST_1))
        local.instructions.add(InsnNode(Opcodes.IADD))
        local.instructions.add(VarInsnNode(Opcodes.ISTORE, 1))
        local.instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
        local.instructions.add(JumpInsnNode(Opcodes.IFLE, skip))
        local.instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
        local.instructions.add(InsnNode(Opcodes.IRETURN))
        local.instructions.add(skip)
        local.instructions.add(InsnNode(Opcodes.ICONST_0))
        local.instructions.add(InsnNode(Opcodes.IRETURN))
        node.methods.add(local)

        val loop = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "loop",
            "(I)I",
            null,
            null,
        )
        val head = LabelNode()
        val end = LabelNode()
        loop.instructions.add(InsnNode(Opcodes.ICONST_0))
        loop.instructions.add(VarInsnNode(Opcodes.ISTORE, 1))
        loop.instructions.add(InsnNode(Opcodes.ICONST_0))
        loop.instructions.add(VarInsnNode(Opcodes.ISTORE, 2))
        loop.instructions.add(head)
        loop.instructions.add(VarInsnNode(Opcodes.ILOAD, 2))
        loop.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
        loop.instructions.add(JumpInsnNode(Opcodes.IF_ICMPGE, end))
        loop.instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
        loop.instructions.add(VarInsnNode(Opcodes.ILOAD, 2))
        loop.instructions.add(InsnNode(Opcodes.IADD))
        loop.instructions.add(VarInsnNode(Opcodes.ISTORE, 1))
        loop.instructions.add(org.objectweb.asm.tree.IincInsnNode(2, 1))
        loop.instructions.add(JumpInsnNode(Opcodes.GOTO, head))
        loop.instructions.add(end)
        loop.instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
        loop.instructions.add(InsnNode(Opcodes.IRETURN))
        node.methods.add(loop)

        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        node.accept(writer)
        return writer.toByteArray()
    }

    private fun invoke(bytes: ByteArray, arg: Int): Int {
        val loader = object : ClassLoader() {
            fun define(): Class<*> = defineClass("fixture.CffFixture", bytes, 0, bytes.size)
        }
        val method = loader.define().getMethod("run", Int::class.javaPrimitiveType)
        return method.invoke(null, arg) as Int
    }

    private fun invokeMethod(bytes: ByteArray, className: String, name: String, arg: Int): Int {
        val loader = object : ClassLoader() {
            fun define(): Class<*> = defineClass(className, bytes, 0, bytes.size)
        }
        val method = loader.define().getMethod(name, Int::class.javaPrimitiveType)
        return method.invoke(null, arg) as Int
    }

    // ---- 1.6.0 P0-3：包前缀覆盖 + 放宽默认上限 ----

    @Test
    fun includePackagesCoversClassesWithoutExplicitList() {
        // 显式列表为空时，包前缀应当覆盖到包内所有类——这是真实工程不必逐个
        // 列举业务类的前提。
        val result = CffClassTransformer.transform(
            fixture(),
            includeClasses = emptySet(),
            includePackages = setOf("fixture/"),
        )

        assertEquals(3, result.methods)
        assertEquals(1, invoke(result.bytes, 1))
    }

    @Test
    fun includePackagePrefixRespectsSlashBoundary() {
        // `fixt` 不能匹配 `fixture/...`：包前缀必须落在 '/' 边界上，
        // 否则 com/example/app 会误伤 com/example/application。
        val result = CffClassTransformer.transform(
            fixture(),
            includeClasses = emptySet(),
            includePackages = setOf("fixt"),
        )

        assertEquals(0, result.methods)
    }

    @Test
    fun defaultLimitsAllowModerateMethods() {
        // 旧默认 120 条指令 / 12 个块在真实业务方法上几乎必然超限，
        // 等于功能默认不生效。放宽后 fixture 的方法应全部通过。
        val result = CffClassTransformer.transform(fixture(), setOf("fixture/CffFixture"))

        assertEquals(3, result.methods)
        assertEquals(0, result.skippedTooLarge)
        assertEquals(0, result.skippedTooManyBlocks)
    }

    @Test
    fun defaultLimitConstantsAreRaised() {
        // 防止有人把默认值悄悄改回去——这会让功能在真实工程上退回"默认不生效"。
        assertEquals(1000, CffClassTransformer.DEFAULT_MAX_INSTRUCTIONS)
        assertEquals(100, CffClassTransformer.DEFAULT_MAX_BLOCKS)
    }

    @Test
    fun localSlotReuseWithMixedKindsIsSkipped() {
        val node = ClassNode()
        ClassReader(fixture()).accept(node, 0)
        val conflict = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "conflict",
            "(I)I",
            null,
            null,
        )
        val intLabel = LabelNode()
        val joinLabel = LabelNode()
        conflict.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
        conflict.instructions.add(JumpInsnNode(Opcodes.IFLE, intLabel))
        conflict.instructions.add(LdcInsnNode("x"))
        conflict.instructions.add(VarInsnNode(Opcodes.ASTORE, 1))
        conflict.instructions.add(JumpInsnNode(Opcodes.GOTO, joinLabel))
        conflict.instructions.add(joinLabel)
        conflict.instructions.add(VarInsnNode(Opcodes.ALOAD, 1))
        conflict.instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length", "()I", false))
        conflict.instructions.add(InsnNode(Opcodes.IRETURN))
        conflict.instructions.add(intLabel)
        // 方法末尾只写 int，localTypes 因此选 int 初始化；但 join 块的 aload 1
        // 不先赋值，扁平化后的 dispatcher 能直接跳到该块（真实工程暴露的形态）。
        conflict.instructions.add(InsnNode(Opcodes.ICONST_0))
        conflict.instructions.add(VarInsnNode(Opcodes.ISTORE, 1))
        conflict.instructions.add(InsnNode(Opcodes.ICONST_1))
        conflict.instructions.add(InsnNode(Opcodes.IRETURN))
        conflict.maxLocals = 2
        conflict.maxStack = 1
        node.methods.add(conflict)

        val result = CffClassTransformer.transform(
            classBytesOf(node),
            setOf("fixture/CffFixture"),
        )

        assertEquals(3, result.methods)
        assertEquals(1, result.skippedLocalTypes)
        assertEquals(0, result.skippedVerification)
        assertEquals(4, result.candidates)
        val out = ClassNode()
        ClassReader(result.bytes).accept(out, 0)
        assertEquals("conflict", out.methods.first { it.name == "conflict" }.name)
        assertTrue(
            out.methods.first { it.name == "conflict" }.instructions.none {
                it.opcode == Opcodes.TABLESWITCH
            },
        )
        assertTrue(
            out.methods.first { it.name == "run" }.instructions.any {
                it.opcode == Opcodes.TABLESWITCH
            },
        )
    }

    @Test
    fun localSlotWithDifferentReferenceTypesIsSkipped() {
        val node = ClassNode()
        node.version = Opcodes.V17
        node.access = Opcodes.ACC_PUBLIC
        node.name = "fixture/ReferenceMerge"
        node.superName = "java/lang/Object"
        val method = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "conflictingReferences",
            "(I)I",
            null,
            null,
        )
        val hashMapPath = LabelNode()
        val join = LabelNode()
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
        method.instructions.add(JumpInsnNode(Opcodes.IFLE, hashMapPath))
        method.instructions.add(LdcInsnNode("not a HashMap"))
        method.instructions.add(VarInsnNode(Opcodes.ASTORE, 1))
        method.instructions.add(JumpInsnNode(Opcodes.GOTO, join))
        method.instructions.add(hashMapPath)
        method.instructions.add(TypeInsnNode(Opcodes.NEW, "java/util/HashMap"))
        method.instructions.add(InsnNode(Opcodes.DUP))
        method.instructions.add(MethodInsnNode(Opcodes.INVOKESPECIAL, "java/util/HashMap", "<init>", "()V", false))
        method.instructions.add(VarInsnNode(Opcodes.ASTORE, 1))
        method.instructions.add(join)
        method.instructions.add(VarInsnNode(Opcodes.ALOAD, 1))
        method.instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/HashMap", "size", "()I", false))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        method.maxLocals = 2
        method.maxStack = 2
        node.methods.add(method)

        val result = CffClassTransformer.transform(
            classBytesOf(node),
            setOf("fixture/ReferenceMerge"),
        )

        assertEquals(0, result.methods)
        assertEquals(1, result.skippedLocalTypes)
        assertEquals(1, result.candidates)
        val output = ClassNode()
        ClassReader(result.bytes).accept(output, ClassReader.SKIP_FRAMES)
        assertTrue(output.methods.single().instructions.none { it.opcode == Opcodes.TABLESWITCH })
    }

    @Test
    fun generatedClassHeuristicCoversCommonAndroidPatterns() {
        listOf(
            "sample/app/R",
            "sample/app/R\$id",
            "sample/app/BuildConfig",
            "sample/ui/ComposableSingletons\$HomeScreenKt",
            "sample/app/App_HiltModules",
            "sample/app/Home_Factory",
            "sample/app/Home_MembersInjector",
            "sample/app/Home_GeneratedInjector",
            "sample/app/Home\$DefaultImpls",
            "sample/databinding/HomeBinding",
            "sample/app/Home\$\$ExternalSyntheticLambda0",
            "sample/app/DataBinderMapperImpl",
        ).forEach { name ->
            assertTrue("应识别为生成/合成类：$name", CffClassTransformer.isLikelyGeneratedClass(name))
        }
        listOf(
            "sample/ui/HomeScreen",
            "sample/ui/HomeScreen\$lambda\$1",
            "sample/app/HomeFactory",
        ).forEach { name ->
            assertFalse("业务类不应被降权：$name", CffClassTransformer.isLikelyGeneratedClass(name))
        }
    }

    @Test
    fun reportsFlattenedClasses() {
        val flattened = sortedSetOf<String>()
        CffClassTransformer.transform(
            fixture(),
            setOf("fixture/CffFixture"),
            flattenedClasses = flattened,
        )

        assertEquals(setOf("fixture/CffFixture"), flattened)
    }

    @Test
    fun flattensAndPreservesSemantics() {
        val result = CffClassTransformer.transform(fixture(), setOf("fixture/CffFixture"))

        assertEquals(3, result.methods)
        assertEquals(0, invoke(result.bytes, -1))
        assertEquals(1, invoke(result.bytes, 1))
    }

    private fun invokeLocal(bytes: ByteArray, arg: Int): Int {
        val loader = object : ClassLoader() {
            fun define(): Class<*> = defineClass("fixture.CffFixture", bytes, 0, bytes.size)
        }
        val method = loader.define().getMethod("local", Int::class.javaPrimitiveType)
        return method.invoke(null, arg) as Int
    }

    @Test
    fun flattensMethodWithLocals() {
        val result = CffClassTransformer.transform(fixture(), setOf("fixture/CffFixture"))

        assertEquals(3, result.methods)
        assertEquals(6, invokeLocal(result.bytes, 5))
        assertEquals(0, invokeLocal(result.bytes, -5))
    }

    @Test
    fun budgetSkippedMethodsAreCounted() {
        val result = CffClassTransformer.transform(
            fixture(),
            setOf("fixture/CffFixture"),
            maxMethods = 1,
        )

        assertEquals(1, result.methods)
        assertEquals(3, result.candidates)
        assertEquals(2, result.skippedBudget)
    }

    @Test
    fun skipReasonsSurviveWhenOtherMethodsAreFlattened() {
        // fixture 的 loop 方法块数超过 3；run/local 仍应被平坦化，块超限计数不能丢。
        val result = CffClassTransformer.transform(
            fixture(),
            setOf("fixture/CffFixture"),
            maxBlocks = 3,
        )

        assertEquals(2, result.methods)
        assertEquals(1, result.skippedTooManyBlocks)
        assertEquals(3, result.candidates)
    }

    @Test
    fun respectsInstructionBudget() {
        val result = CffClassTransformer.transform(
            fixture(),
            setOf("fixture/CffFixture"),
            emptyList(),
            maxInstructions = 3,
        )

        assertEquals(0, result.methods)
    }

    @Test
    fun excludeMethodsSkipsMatchingMethod() {
        val input = fixture()
        val result = CffClassTransformer.transform(
            input,
            setOf("fixture/CffFixture"),
            listOf(Regex("CffFixture#run")),
        )

        assertEquals(2, result.methods)
    }

    @Test
    fun leavesClassesOutsideIncludeListUntouched() {
        val input = fixture()
        val result = CffClassTransformer.transform(input, setOf("other/Class"))

        assertEquals(0, result.methods)
        assertEquals(input, result.bytes)
    }

    /**
     * 带行号的简单方法，用于验证平坦化是否保留调试信息。
     *
     * 形态刻意与已有 [fixture] 的 `run` 保持一致（同样的 label 结构），只多一个行号节点——
     * 这样失败只可能来自"行号处理"，而不是 fixture 本身不可分析。
     */
    private fun fixtureWithLineNumbers(): ByteArray {
        val node = ClassNode()
        node.version = Opcodes.V17
        node.access = Opcodes.ACC_PUBLIC
        node.name = "fixture/CffFixture"
        node.superName = "java/lang/Object"
        val method = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "run",
            "(I)I",
            null,
            null,
        )
        val elseLabel = LabelNode()
        val at0 = LabelNode()
        method.instructions.add(at0)
        method.instructions.add(LineNumberNode(10, at0))
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
        method.instructions.add(JumpInsnNode(Opcodes.IFGE, elseLabel))
        method.instructions.add(InsnNode(Opcodes.ICONST_0))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        method.instructions.add(elseLabel)
        method.instructions.add(LineNumberNode(11, elseLabel))
        method.instructions.add(InsnNode(Opcodes.ICONST_1))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        // 显式给足槽位：ClassWriter(0) 不做 max 计算，Analyzer 在 maxLocals=0 时无法安置参数。
        method.maxLocals = 1
        method.maxStack = 1
        node.methods.add(method)
        return classBytesOf(node)
    }

    /**
     * 平坦化必须保留行号。
     *
     * 背景：AGP 默认配置已经让绝大多数方法没有行号，CFF 若再删 `LineNumberNode`，
     * 线上崩溃就彻底还原不到源码行。行号只能跟着**原指令**走，不能重编号。
     */
    @Test
    fun flattenPreservesLineNumbers() {
        val result = CffClassTransformer.transform(
            fixtureWithLineNumbers(),
            includeClasses = emptySet(),
            includePackages = setOf("fixture/"),
        )

        assertEquals(
            "方法应被平坦化，实际跳过统计=${
                listOf(
                    "already" to result.skippedOther,
                    "unsupported" to result.skippedUnsupported,
                    "tooLarge" to result.skippedTooLarge,
                    "analysis" to result.skippedAnalysis,
                    "tooManyBlocks" to result.skippedTooManyBlocks,
                    "stack" to result.skippedStack,
                    "loops" to result.skippedLoops,
                )
            } candidates=${result.candidates}",
            1,
            result.methods,
        )

        val out = ClassNode()
        ClassReader(result.bytes).accept(out, 0)
        val method = out.methods.first { it.name == "run" }
        val lines = method.instructions.filterIsInstance<LineNumberNode>().map { it.line }

        assertTrue("必须保留行号，实际=${lines}", lines.isNotEmpty())
        assertTrue(
            "行号必须来自原始源码行（10/11/12），不得凭空生成：$lines",
            lines.all { it == 10 || it == 11 || it == 12 },
        )
        assertTrue("至少要覆盖到两个不同的源码行：$lines", lines.toSet().size >= 2)
    }

    /** 平坦化本身仍要保证语义不变（行号改动不应影响控制流）。 */
    @Test
    fun flattenWithLineNumbersKeepsSemantics() {
        val result = CffClassTransformer.transform(
            fixtureWithLineNumbers(),
            includeClasses = emptySet(),
            includePackages = setOf("fixture/"),
        )

        assertEquals(1, invoke(result.bytes, 1))
        assertEquals(0, invoke(result.bytes, -1))
    }


    /**
     * 状态必须拆成两个 share 再异或。
     *
     * 单一 `state` 变量会被数据流分析直接锁定（CaDeCFF 的做法）；拆成两个后要同时跟踪
     * 两条链才能还原控制流。这里只验证形态——`dispatch` 前必须出现 `IXOR`。
     */
    @Test
    fun dispatchStateIsSplitIntoTwoShares() {
        val result = CffClassTransformer.transform(
            fixture(),
            includeClasses = emptySet(),
            includePackages = setOf("fixture/"),
        )

        val out = ClassNode()
        ClassReader(result.bytes).accept(out, 0)
        val run = out.methods.first { it.name == "run" }
        val opcodes = run.instructions.map { it.opcode }

        assertTrue("dispatch 前应有 IXOR 合并两个 share", opcodes.contains(Opcodes.IXOR))
        val istoreCount = opcodes.count { it == Opcodes.ISTORE }
        assertTrue("应有多次 ISTORE 写 share，实际=$istoreCount", istoreCount >= 4)
    }


    /** 生成一个分支较多的方法，块数足以触发多 region。 */
    private fun fixtureManyBlocks(): ByteArray {
        val node = ClassNode()
        node.version = Opcodes.V17
        node.access = Opcodes.ACC_PUBLIC
        node.name = "fixture/ManyFixture"
        node.superName = "java/lang/Object"
        val method = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "run",
            "(I)I",
            null,
            null,
        )
        // 连着的 if-else 链：每个条件跳转都制造新的块。
        val labels = (0 until 5).map { LabelNode() }
        // 每个条件跳转前都要压栈：IFGT 消耗一个 int，连写五个只 ILOAD 一次会栈下溢。
        for (l in labels) {
            method.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
            method.instructions.add(JumpInsnNode(Opcodes.IFGT, l))
        }
        method.instructions.add(InsnNode(Opcodes.ICONST_0))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        labels.forEachIndexed { i, l ->
            method.instructions.add(l)
            method.instructions.add(InsnNode(Opcodes.ICONST_1 + i))
            method.instructions.add(InsnNode(Opcodes.IRETURN))
        }
        method.maxLocals = 1
        method.maxStack = 1
        node.methods.add(method)
        return classBytesOf(node)
    }

    /**
     * 块数足够时，dispatch 应拆成两个 region。
     *
     * 单一 dispatcher 是最容易被模式识别抓到的形状；拆开后同一方法里没有
     * "一个中心 switch 指向所有块"的结构。
     */
    @Test
    fun splitsDispatchIntoTwoRegionsWhenEnoughBlocks() {
        val result = CffClassTransformer.transform(
            fixtureManyBlocks(),
            includeClasses = emptySet(),
            includePackages = setOf("fixture/"),
        )
        assertEquals(
            "方法应被平坦化；cand=${result.candidates} other=${result.skippedOther} " +
                "analysis=${result.skippedAnalysis} blocks=${result.skippedTooManyBlocks} " +
                "stack=${result.skippedStack} unsupported=${result.skippedUnsupported} " +
                "tooLarge=${result.skippedTooLarge}",
            1,
            result.methods,
        )

        val out = ClassNode()
        ClassReader(result.bytes).accept(out, 0)
        val run = out.methods.first { it.name == "run" }
        val switches = run.instructions.count { it.opcode == Opcodes.TABLESWITCH }

        assertEquals("块数够多时应拆成两个 region", 2, switches)
    }

    /**
     * switch 的 payload 必须跟着 switch 指令一起重定位，case/default 出口改走
     * trampoline，语义不变。
     */
    @Test
    fun switchPayloadIsFlattenedAndPreserved() {
        val node = ClassNode()
        node.version = Opcodes.V17
        node.access = Opcodes.ACC_PUBLIC
        node.name = "fixture/SwitchFixture"
        node.superName = "java/lang/Object"
        val method = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "run",
            "(I)I",
            null,
            null,
        )
        val case0 = LabelNode()
        val case1 = LabelNode()
        val default = LabelNode()
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
        method.instructions.add(TableSwitchInsnNode(0, 1, default, case0, case1))
        method.instructions.add(case0)
        method.instructions.add(IntInsnNode(Opcodes.BIPUSH, 10))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        method.instructions.add(case1)
        method.instructions.add(IntInsnNode(Opcodes.BIPUSH, 20))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        method.instructions.add(default)
        method.instructions.add(IntInsnNode(Opcodes.BIPUSH, 30))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        method.maxLocals = 1
        method.maxStack = 1
        node.methods.add(method)
        val bytes = classBytesOf(node)

        val result = CffClassTransformer.transform(bytes, setOf("fixture/SwitchFixture"))

        assertEquals(
            "switch 方法应被平坦化；unsupported=${result.skippedUnsupported} " +
                "other=${result.skippedOther} stack=${result.skippedStack} " +
                "blocks=${result.skippedTooManyBlocks}",
            1,
            result.methods,
        )
        assertEquals(0, result.skippedUnsupported)
        assertEquals(10, invokeMethod(result.bytes, "fixture.SwitchFixture", "run", 0))
        assertEquals(20, invokeMethod(result.bytes, "fixture.SwitchFixture", "run", 1))
        assertEquals(30, invokeMethod(result.bytes, "fixture.SwitchFixture", "run", 7))
    }

    /**
     * javac 的真实形状：try 体以 ireturn 结束，handler 紧跟其后。
     * 用来复现“平坦化后 COMPUTE_FRAMES 在 Frame.merge 越界”的问题。
     */
    @Test
    fun javacShapedTryCatchStaysWritable() {
        val node = ClassNode()
        node.version = Opcodes.V17
        node.access = Opcodes.ACC_PUBLIC
        node.name = "fixture/JavacTryCatch"
        node.superName = "java/lang/Object"
        val method = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "guardedDiv",
            "(I)I",
            null,
            null,
        )
        val start = LabelNode()
        val end = LabelNode()
        val handler = LabelNode()
        method.instructions.add(start)
        method.instructions.add(IntInsnNode(Opcodes.BIPUSH, 10))
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
        method.instructions.add(InsnNode(Opcodes.IDIV))
        method.instructions.add(end)
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        method.instructions.add(handler)
        method.instructions.add(VarInsnNode(Opcodes.ASTORE, 1))
        method.instructions.add(InsnNode(Opcodes.ICONST_M1))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        method.tryCatchBlocks = mutableListOf(
            TryCatchBlockNode(start, end, handler, "java/lang/ArithmeticException"),
        )
        method.maxLocals = 2
        method.maxStack = 2
        node.methods.add(method)

        // 输入必须是带帧的合法类，否则加载阶段就会失败，掩盖我们要测的改写问题。
        val inputWriter = org.objectweb.asm.ClassWriter(org.objectweb.asm.ClassWriter.COMPUTE_FRAMES)
        node.accept(inputWriter)
        val result = CffClassTransformer.transform(inputWriter.toByteArray(), setOf("fixture/JavacTryCatch"))

        // 无论是否平坦化，输出必须是可写、可执行的合法类。
        assertEquals(5, invokeMethod(result.bytes, "fixture.JavacTryCatch", "guardedDiv", 2))
        assertEquals(-1, invokeMethod(result.bytes, "fixture.JavacTryCatch", "guardedDiv", 0))
    }

    /**
     * try/catch 的 start/end/handler 都是块边界；handler 入口允许栈深 1，
     * 但块尾的状态赋值仍必须在空栈上执行。
     */
    @Test
    fun tryCatchIsFlattenedAndPreserved() {
        val node = ClassNode()
        node.version = Opcodes.V17
        node.access = Opcodes.ACC_PUBLIC
        node.name = "fixture/TryCatchFixture"
        node.superName = "java/lang/Object"
        val method = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "run",
            "(I)I",
            null,
            null,
        )
        val start = LabelNode()
        val end = LabelNode()
        val handler = LabelNode()
        val after = LabelNode()
        method.instructions.add(start)
        method.instructions.add(IntInsnNode(Opcodes.BIPUSH, 10))
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
        method.instructions.add(InsnNode(Opcodes.IDIV))
        method.instructions.add(VarInsnNode(Opcodes.ISTORE, 1))
        method.instructions.add(JumpInsnNode(Opcodes.GOTO, after))
        method.instructions.add(end)
        method.instructions.add(handler)
        method.instructions.add(VarInsnNode(Opcodes.ASTORE, 2))
        method.instructions.add(InsnNode(Opcodes.ICONST_M1))
        method.instructions.add(VarInsnNode(Opcodes.ISTORE, 1))
        method.instructions.add(after)
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        method.tryCatchBlocks = mutableListOf(
            TryCatchBlockNode(start, end, handler, "java/lang/ArithmeticException"),
        )
        method.maxLocals = 3
        method.maxStack = 2
        node.methods.add(method)
        val bytes = classBytesOf(node)

        val result = CffClassTransformer.transform(bytes, setOf("fixture/TryCatchFixture"))

        // try/catch 现在可以平坦化：handler 入口栈深 1 由入口检查放行，且每个方法
        // 写回前都会单独试算 COMPUTE_FRAMES，失败则回退。
        assertEquals("try/catch 应参与平坦化", 1, result.methods)
        assertEquals(0, result.skippedUnsupported)
        assertEquals(5, invokeMethod(result.bytes, "fixture.TryCatchFixture", "run", 2))
        assertEquals(-1, invokeMethod(result.bytes, "fixture.TryCatchFixture", "run", 0))
    }

    /**
     * 复刻 sample 的真实流水线：字符串加密先改写类，再做 CFF。
     * 单独做 CFF 能通过，但加密后的字节码曾让 COMPUTE_FRAMES 在合并帧时越界。
     */
    @Test
    fun stringEncryptedTryCatchStaysWritable() {
        val source = """
            package fixture;
            public class EncryptedTryCatch {
                public static int guardedDiv(int x) {
                    try { return 10 / x; } catch (ArithmeticException e) { return -1; }
                }
                public static String guarded(int x, String a, Object b) {
                    Object value;
                    try {
                        if (x == 0) { value = a; } else { value = b; }
                        return value.toString();
                    } catch (RuntimeException e) {
                        return e.getMessage();
                    }
                }
            }
        """.trimIndent()
        val compiled = compileJava("fixture/EncryptedTryCatch.java", source)
        val config = io.github.amsonix.molt.internal.transform.StringEncryptionConfig(
            fogDescriptor = "Lfog/F;",
            key = intArrayOf(0x1111, 0x2222, 0x3333, 0x4444),
            encryptableR8Types = emptySet(),
            projectPackagePrefixes = listOf("fixture."),
            excludeClassPatterns = emptyList(),
            keepStrings = emptyList(),
        )
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        val visitor = io.github.amsonix.molt.internal.transform.StringEncryptVisitor(
            writer,
            config,
            config.fogDescriptor,
            true,
        )
        ClassReader(compiled).accept(visitor, 0)
        val encrypted = writer.toByteArray()

        val result = CffClassTransformer.transform(encrypted, setOf("fixture/EncryptedTryCatch"))

        val classes = mapOf("fixture/EncryptedTryCatch" to result.bytes, "fog/F" to fogFixture())
        val cls = loadFixture(classes, "fixture.EncryptedTryCatch")
        assertEquals(5, cls.getMethod("guardedDiv", Int::class.javaPrimitiveType).invoke(null, 2))
        assertEquals(-1, cls.getMethod("guardedDiv", Int::class.javaPrimitiveType).invoke(null, 0))
    }

    private fun compileJava(relPath: String, source: String): ByteArray {
        val dir = java.nio.file.Files.createTempDirectory("molt-cff-").toFile()
        val src = java.io.File(dir, relPath)
        src.parentFile.mkdirs()
        src.writeText(source)
        val errors = java.io.ByteArrayOutputStream()
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler() ?: error("需要 JDK")
        val rc = compiler.run(null, null, java.io.PrintStream(errors), "-d", dir.absolutePath, src.absolutePath)
        check(rc == 0) { "javac failed:\n$errors" }
        return java.io.File(dir, relPath.removeSuffix(".java") + ".class").readBytes()
    }

    private fun fogFixture(): ByteArray {
        val source = "package fog;\npublic final class F {\n" +
            io.github.amsonix.molt.internal.transform.StringEncryptor.fogDecryptMethodSource(1) +
            "\n}\n"
        return compileJava("fog/F.java", source)
    }

    private fun loadFixture(classes: Map<String, ByteArray>, className: String): Class<*> {
        val loader = object : ClassLoader(CffClassTransformerTest::class.java.classLoader) {
            override fun findClass(name: String): Class<*> {
                val bytes = classes[name.replace('.', '/')] ?: throw ClassNotFoundException(name)
                return defineClass(name, bytes, 0, bytes.size)
            }
        }
        return Class.forName(className, true, loader)
    }

}
