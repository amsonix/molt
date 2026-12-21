package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.MethodImplementationBuilder
import org.jf.dexlib2.builder.instruction.BuilderInstruction10x
import org.jf.dexlib2.builder.instruction.BuilderInstruction11x
import org.jf.dexlib2.builder.instruction.BuilderInstruction12x
import org.jf.dexlib2.builder.instruction.BuilderInstruction11n
import org.jf.dexlib2.builder.instruction.BuilderInstruction21t
import org.jf.dexlib2.builder.instruction.BuilderInstruction21s
import org.jf.dexlib2.builder.instruction.BuilderInstruction3rc
import org.jf.dexlib2.builder.instruction.BuilderInstruction21c
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.builder.instruction.BuilderInstruction23x
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodParameter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * post-R8 控制流混淆：L2 指令替换的形态、L1 不透明谓词的插入，以及"不该动的地方不动"。
 *
 * 语义等价由三条指令的代数恒等式保证（`~x = -x - 1`），这里断言形态与语义边界；
 * 真正的执行验证靠 sample 构建 + 真机。
 */
class DexControlFlowTest {

    private val config = DexControlFlowConfig(seed = 7, intensity = "full")

    private fun methodWith(
        name: String = "run",
        registerCount: Int = 3,
        body: MethodImplementationBuilder.() -> Unit,
    ): Method {
        val builder = MethodImplementationBuilder(registerCount)
        builder.body()
        builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
        return ImmutableMethod(
            "Lfixture/Flow;",
            name,
            emptyList(),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            builder.methodImplementation,
        )
    }

    private fun classOf(vararg methods: Method): ClassDef = ImmutableClassDef(
        "Lfixture/Flow;",
        AccessFlags.PUBLIC.value,
        "Ljava/lang/Object;",
        null,
        null,
        null,
        emptyList(),
        emptyList(),
        methods.toList(),
        emptyList(),
    )

    private fun opcodes(method: Method): List<Opcode> =
        method.implementation!!.instructions.map { it.opcode }

    @Test
    fun flattenWithoutTypeContextIsSkippedInsteadOfUsingLegacyGuard() {
        val method = methodWith {
            addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 0, 1, 2))
        }
        val flattenConfig = DexControlFlowConfig(
            seed = 7,
            intensity = "full",
            flattenEnabled = true,
        )

        val outcome = DexControlFlow.rewriteClass(classOf(method), flattenConfig)

        assertEquals(1, outcome.flattenAttempted)
        assertEquals(0, outcome.flattenedMethods)
        assertEquals(1, outcome.flattenSkipped["type-analysis-failed"])
    }

    @Test
    fun replacesAddIntWithEquivalentTriple() {
        val method = methodWith {
            addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 0, 1, 2))
        }

        val rewritten = DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single()

        assertEquals(
            listOf(Opcode.NOT_INT, Opcode.SUB_INT, Opcode.ADD_INT_LIT8),
            opcodes(rewritten).take(3),
        )
    }

    @Test
    fun replacesSubIntWithEquivalentTriple() {
        val method = methodWith {
            addInstruction(BuilderInstruction23x(Opcode.SUB_INT, 0, 1, 2))
        }

        val rewritten = DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single()

        assertEquals(
            listOf(Opcode.NOT_INT, Opcode.ADD_INT, Opcode.ADD_INT_LIT8),
            opcodes(rewritten).take(3),
        )
    }

    @Test
    fun rewritesTwoAddressAddToEquivalentThreeAddress() {
        val method = methodWith {
            addInstruction(BuilderInstruction12x(Opcode.ADD_INT_2ADDR, 0, 1))
        }

        val rewritten = DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single()

        assertEquals(listOf(Opcode.ADD_INT, Opcode.RETURN_VOID), opcodes(rewritten))
    }

    @Test
    fun rewritesTwoAddressXorToEquivalentThreeAddress() {
        val method = methodWith {
            addInstruction(BuilderInstruction12x(Opcode.XOR_INT_2ADDR, 2, 0))
        }

        val rewritten = DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single()

        assertEquals(listOf(Opcode.XOR_INT, Opcode.RETURN_VOID), opcodes(rewritten))
    }

    /** 目标与第一个源相同、又没有死寄存器可当临时寄存器时，必须原样保留（否则覆盖源值）。 */
    @Test
    fun leavesReusedDestinationUntouchedWithoutDeadScratch() {
        val method = methodWith(registerCount = 2) {
            addInstruction(BuilderInstruction12x(Opcode.MOVE, 1, 0))
            addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 0, 0, 1))
        }

        val rewritten = DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single()

        assertEquals(listOf(Opcode.MOVE, Opcode.ADD_INT, Opcode.RETURN_VOID), opcodes(rewritten))
    }

    @Test
    fun splitsReusedDestinationWithDeadScratch() {
        val method = methodWith(registerCount = 3) {
            addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 0, 0, 1))
        }

        val rewritten = DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single()

        assertEquals(
            listOf(Opcode.NOT_INT, Opcode.SUB_INT, Opcode.ADD_INT_LIT8, Opcode.RETURN_VOID),
            opcodes(rewritten),
        )
        val instructions = rewritten.implementation!!.instructions.toList()
        assertEquals(2, (instructions[0] as TwoRegisterInstruction).registerA)
        assertEquals(1, (instructions[0] as TwoRegisterInstruction).registerB)
    }

    @Test
    fun splitsSubtractionWithDeadScratch() {
        val method = methodWith(registerCount = 3) {
            addInstruction(BuilderInstruction23x(Opcode.SUB_INT, 0, 0, 1))
        }

        val rewritten = DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single()

        assertEquals(
            listOf(Opcode.NOT_INT, Opcode.ADD_INT, Opcode.ADD_INT_LIT8, Opcode.RETURN_VOID),
            opcodes(rewritten),
        )
        val lit8 = rewritten.implementation!!.instructions.last { it.opcode == Opcode.ADD_INT_LIT8 }
        assertEquals(1, (lit8 as org.jf.dexlib2.iface.instruction.formats.Instruction22b).narrowLiteral)
    }

    /** 另一条路径之后还要读的寄存器不能当临时寄存器。 */
    @Test
    fun doesNotClobberRegisterLiveOnAnotherPath() {
        val method = methodWith(registerCount = 3) {
            addInstruction(BuilderInstruction21t(Opcode.IF_EQZ, 0, getLabel("join")))
            addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 0, 0, 1))
            addLabel("join")
            addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 0, 0, 2))
        }

        val rewritten = DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single()
        val instructions = rewritten.implementation!!.instructions.toList()
        // 第一个站点：v2 在汇合点之后仍被读取，只能原样保留。
        assertEquals(Opcode.IF_EQZ, instructions[0].opcode)
        assertEquals(Opcode.ADD_INT, instructions[1].opcode)
        // 第二个站点：v1 已死，可当临时寄存器。
        assertEquals(Opcode.NOT_INT, instructions[2].opcode)
        assertEquals(1, (instructions[2] as TwoRegisterInstruction).registerA)
    }

    @Test
    fun convertsMulIntTwoAddressToThreeAddress() {
        val method = methodWith {
            addInstruction(BuilderInstruction12x(Opcode.MUL_INT_2ADDR, 0, 1))
        }

        val rewritten = DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single()

        assertEquals(listOf(Opcode.MUL_INT, Opcode.RETURN_VOID), opcodes(rewritten))
    }

    @Test
    fun insertsOpaquePredicateBeforeConstant() {
        val method = methodWith {
            addInstruction(BuilderInstruction21s(Opcode.CONST_16, 0, 5))
        }

        val rewritten = DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single()

        assertEquals(
            listOf(
                Opcode.CONST_16,
                Opcode.IF_EQZ,
                Opcode.GOTO,
                Opcode.CONST_16,
                Opcode.CONST_16,
                Opcode.RETURN_VOID,
            ),
            opcodes(rewritten),
        )
    }

    @Test
    fun skipsConstructors() {
        val method = methodWith(name = "<init>") {
            addInstruction(BuilderInstruction21s(Opcode.CONST_16, 0, 5))
            addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 1, 2, 0))
        }

        val rewritten = DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single()

        assertSame(method, rewritten)
    }

    @Test
    fun honoursExcludeMethods() {
        val method = methodWith {
            addInstruction(BuilderInstruction21s(Opcode.CONST_16, 0, 5))
        }
        val excluded = config.copy(excludeMethods = listOf(Regex("""Lfixture/Flow;->run\(\)V""")))

        val rewritten = DexControlFlow.rewriteClass(classOf(method), excluded).classDef.directMethods.single()

        assertSame(method, rewritten)
    }

    @Test
    fun isDeterministicForSameSeed() {
        fun rewriteOnce(): List<Opcode> {
            val method = methodWith {
                addInstruction(BuilderInstruction21s(Opcode.CONST_16, 0, 5))
                addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 1, 2, 0))
            }
            return opcodes(DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single())
        }

        assertEquals(rewriteOnce(), rewriteOnce())
    }

    @Test
    fun skipsL2RewriteWhenRegistersExceedNibbleRange() {
        // 真实工程大方法有 v16+ 寄存器；L2 用的 12x/22b 只支持 v0-v15。
        // 修复前：rewriteArithmetic 构造 BuilderInstruction12x(NOT_INT, dest=24, right=25) 抛异常。
        val method = methodWith(registerCount = 26) {
            addInstruction(BuilderInstruction21s(Opcode.CONST_16, 24, 1))
            addInstruction(BuilderInstruction21s(Opcode.CONST_16, 25, 2))
            addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 24, 24, 25))
        }

        val rewritten = DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single()

        assertTrue("高寄存器方法不应抛异常，且 ADD_INT 保持原样", opcodes(rewritten).contains(Opcode.ADD_INT))
        assertFalse("不应生成越界的 NOT_INT", opcodes(rewritten).contains(Opcode.NOT_INT))
    }

    @Test
    fun doesNotInsertOpaquePredicatesBeforeReferenceConstants() {
        // 真实工程暴露：在 CONST_STRING 前插入 `const/16 v,0`(int) 会污染
        // 本应承载 String 的寄存器，verifier 报 register type Conflict。
        // 引用类型常量（String/Class/new-instance）不得作为 L1 锚点。
        val method = methodWith(registerCount = 2) {
            repeat(12) {
                addInstruction(BuilderInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference("probe$it")))
                addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 1, 1, 1))
            }
        }
        val rewritten = DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single()
        val ops = opcodes(rewritten)
        assertEquals("CONST_STRING 仍应完整保留", 12, ops.count { it == Opcode.CONST_STRING })
        assertFalse("不应在 String 锚点上插入不透明谓词", ops.contains(Opcode.IF_EQZ))
    }

    @Test
    fun lightIntensityStillOnlyInsertsSafeSites() {
        val light = DexControlFlowConfig(seed = 7, intensity = "light")
        // 多个锚点让 light 档的抽样几乎必然命中（单点时 35%/50% 的概率会让断言变脆）。
        val method = methodWith(registerCount = 4) {
            repeat(12) {
                addInstruction(BuilderInstruction21s(Opcode.CONST_16, 0, it))
                addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 2, 0, 1))
            }
        }

        val rewritten = DexControlFlow.rewriteClass(classOf(method), light).classDef.directMethods.single()

        assertTrue("应至少插入一个谓词点", opcodes(rewritten).contains(Opcode.IF_EQZ))
        assertTrue("不应破坏原有算术", opcodes(rewritten).contains(Opcode.NOT_INT))
    }

    /** FLT 用活跃性挑死的临时寄存器：够用时不再整体扩容。 */
    @Test
    fun fltUsesDeadRegistersWithoutWidening() {
        val builder = MethodImplementationBuilder(12)
        builder.addInstruction(BuilderInstruction11n(Opcode.CONST_4, 0, 1))
        builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
        val method = ImmutableMethod(
            "Lfixture/Flow;",
            "run",
            listOf(ImmutableMethodParameter("I", null, null)),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            builder.methodImplementation,
        )
        val flt = DexControlFlowConfig(seed = 7, intensity = "full", predicateTier = "flt")

        val outcome = DexControlFlow.rewriteClass(classOf(method), flt)
        val rewritten = outcome.classDef.directMethods.single()

        assertTrue("应插入 FLT 站点", outcome.l1Sites > 0)
        assertEquals("死寄存器够用时不应扩容", 12, rewritten.implementation!!.registerCount)
        assertTrue("应出现 FLT 的 int-to-long", opcodes(rewritten).contains(Opcode.INT_TO_LONG))
        val ops = opcodes(rewritten)
        assertTrue(
            "FLT 序列必须保持原顺序（int-to-long 在 if-eqz 之前）",
            ops.indexOf(Opcode.INT_TO_LONG) < ops.indexOf(Opcode.IF_EQZ),
        )
    }

    /** 临时寄存器不能超出方法的寄存器总数（格式只限 v15，方法可能更小）。 */
    @Test
    fun fltScratchStaysInsideTheRegisterFile() {
        val builder = MethodImplementationBuilder(12)
        builder.addInstruction(BuilderInstruction11n(Opcode.CONST_4, 0, 1))
        builder.addInstruction(
            BuilderInstruction3rc(
                Opcode.INVOKE_STATIC_RANGE,
                1,
                9,
                ImmutableMethodReference("Lfixture/Flow;", "use", List(9) { "I" }, "V"),
            ),
        )
        builder.addInstruction(BuilderInstruction11n(Opcode.CONST_4, 10, 1))
        builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
        val method = ImmutableMethod(
            "Lfixture/Flow;",
            "run",
            listOf(ImmutableMethodParameter("I", null, null)),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            builder.methodImplementation,
        )
        val flt = DexControlFlowConfig(seed = 7, intensity = "full", predicateTier = "flt")

        val rewritten = DexControlFlow.rewriteClass(classOf(method), flt).classDef.directMethods.single()

        val registerCount = rewritten.implementation!!.registerCount
        val operands = rewritten.implementation!!.instructions.flatMap { instruction ->
            when (instruction) {
                is org.jf.dexlib2.iface.instruction.FiveRegisterInstruction -> intArrayOf(
                    instruction.registerC, instruction.registerD, instruction.registerE,
                    instruction.registerF, instruction.registerG,
                ).take(instruction.registerCount).toList()
                is org.jf.dexlib2.iface.instruction.RegisterRangeInstruction ->
                    (instruction.startRegister until instruction.startRegister + instruction.registerCount).toList()
                is org.jf.dexlib2.iface.instruction.ThreeRegisterInstruction ->
                    listOf(instruction.registerA, instruction.registerB, instruction.registerC)
                is org.jf.dexlib2.iface.instruction.TwoRegisterInstruction ->
                    listOf(instruction.registerA, instruction.registerB)
                is org.jf.dexlib2.iface.instruction.OneRegisterInstruction -> listOf(instruction.registerA)
                else -> emptyList()
            }
        }
        assertTrue(
            "all register operands must be inside registers=$registerCount, got ${operands.filter { it >= registerCount }}",
            operands.all { it < registerCount },
        )
    }

    /**
     * int 参数可能在方法体内被复用成引用/宽值；这时它不再是 FLT 的符号 int base，
     * `int-to-long` 会读到错误类型（真机 kotlin.text.b.n 的 VerifyError）。
     */
    @Test
    fun fltSkipsWhenIntParameterIsReused() {
        val builder = MethodImplementationBuilder(2)
        builder.addInstruction(
            BuilderInstruction21c(Opcode.CONST_STRING, 1, ImmutableStringReference("x")),
        )
        builder.addInstruction(BuilderInstruction11n(Opcode.CONST_4, 0, 1))
        builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
        val method = ImmutableMethod(
            "Lfixture/Flow;",
            "run",
            listOf(ImmutableMethodParameter("I", null, null)),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            builder.methodImplementation,
        )
        val flt = DexControlFlowConfig(seed = 7, intensity = "full", predicateTier = "flt")

        val rewritten = DexControlFlow.rewriteClass(classOf(method), flt).classDef.directMethods.single()

        assertFalse("参数被复用后不能插入 FLT", opcodes(rewritten).contains(Opcode.INT_TO_LONG))
        assertTrue("应回退到便宜谓词", opcodes(rewritten).contains(Opcode.IF_EQZ))
    }

    /**
     * L1 谓词插入不能丢异常表：真实工程里 protobuf 的 UnsafeUtil 探测方法靠 catch 兜住
     * NoSuchMethodException，异常表丢失会让 <clinit> 直接失败。
     */
    @Test
    fun opaquePredicateKeepsExceptionTable() {
        for (tier in listOf("xorShare", "flt")) {
            val builder = MethodImplementationBuilder(12)
            builder.addLabel("start")
            builder.addInstruction(BuilderInstruction21s(Opcode.CONST_16, 0, 1))
            builder.addLabel("end")
            // 锚点正好在 try 区间结束处：真实工程里的 UnsafeUtil 探测方法就是这个形状。
            builder.addInstruction(BuilderInstruction21s(Opcode.CONST_16, 0, 2))
            builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
            builder.addLabel("handler")
            builder.addInstruction(BuilderInstruction11x(Opcode.MOVE_EXCEPTION, 0))
            builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
            builder.addCatch(
                builder.getLabel("start"),
                builder.getLabel("end"),
                builder.getLabel("handler"),
            )
            val method = ImmutableMethod(
                "Lfixture/Flow;",
                "guarded",
                listOf(ImmutableMethodParameter("I", null, null)),
                "V",
                AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
                null,
                null,
                builder.methodImplementation,
            )

            val rewritten = DexControlFlow.rewriteClass(
                classOf(method),
                DexControlFlowConfig(seed = 7, intensity = "full", predicateTier = tier),
            ).classDef.directMethods.single()

            assertEquals(
                "$tier: exception table must survive predicate insertion",
                1,
                rewritten.implementation!!.tryBlocks.size,
            )
        }
    }

    /**
     * 扩容会丢异常表（DexRegisterRemapper 只平移寄存器），所以带 try/catch 的方法
     * 即使寄存器够用也不能走扩容路径。真实工程里 protobuf 的 UnsafeUtil 探测方法
     * 就是因此失去 catch-all、把 NoSuchMethodException 抛进 <clinit>。
     */
    @Test
    fun fltDoesNotWidenMethodsWithExceptionTables() {
        val builder = MethodImplementationBuilder(8)
        builder.addLabel("start")
        builder.addInstruction(BuilderInstruction21s(Opcode.CONST_16, 0, 1))
        builder.addLabel("end")
        builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
        builder.addLabel("handler")
        builder.addInstruction(BuilderInstruction11x(Opcode.MOVE_EXCEPTION, 0))
        builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
        builder.addCatch(
            builder.getLabel("start"),
            builder.getLabel("end"),
            builder.getLabel("handler"),
        )
        val method = ImmutableMethod(
            "Lfixture/Flow;",
            "guarded",
            listOf(ImmutableMethodParameter("I", null, null)),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            builder.methodImplementation,
        )
        val flt = DexControlFlowConfig(seed = 7, intensity = "full", predicateTier = "flt")

        val rewritten = DexControlFlow.rewriteClass(classOf(method), flt).classDef.directMethods.single()

        assertEquals("不扩容才能保留异常表", 8, rewritten.implementation!!.registerCount)
        assertEquals(1, rewritten.implementation!!.tryBlocks.size)
    }
    /**
     * L2 完整性的形态 gate：每个有 23x 等价形式的 /2addr 算术指令都必须被转换。
     * 少一条就是一条可被指纹识别的原样指令。
     */
    @Test
    fun everyTwoAddressArithmeticFormIsConverted() {
        val forms = listOf(
            Opcode.ADD_INT_2ADDR to Opcode.ADD_INT,
            Opcode.SUB_INT_2ADDR to Opcode.SUB_INT,
            Opcode.MUL_INT_2ADDR to Opcode.MUL_INT,
            Opcode.DIV_INT_2ADDR to Opcode.DIV_INT,
            Opcode.REM_INT_2ADDR to Opcode.REM_INT,
            Opcode.AND_INT_2ADDR to Opcode.AND_INT,
            Opcode.OR_INT_2ADDR to Opcode.OR_INT,
            Opcode.XOR_INT_2ADDR to Opcode.XOR_INT,
            Opcode.SHL_INT_2ADDR to Opcode.SHL_INT,
            Opcode.SHR_INT_2ADDR to Opcode.SHR_INT,
            Opcode.USHR_INT_2ADDR to Opcode.USHR_INT,
            Opcode.ADD_FLOAT_2ADDR to Opcode.ADD_FLOAT,
            Opcode.SUB_FLOAT_2ADDR to Opcode.SUB_FLOAT,
            Opcode.MUL_FLOAT_2ADDR to Opcode.MUL_FLOAT,
            Opcode.DIV_FLOAT_2ADDR to Opcode.DIV_FLOAT,
            Opcode.REM_FLOAT_2ADDR to Opcode.REM_FLOAT,
            Opcode.ADD_LONG_2ADDR to Opcode.ADD_LONG,
            Opcode.SUB_LONG_2ADDR to Opcode.SUB_LONG,
            Opcode.MUL_LONG_2ADDR to Opcode.MUL_LONG,
            Opcode.DIV_LONG_2ADDR to Opcode.DIV_LONG,
            Opcode.REM_LONG_2ADDR to Opcode.REM_LONG,
            Opcode.AND_LONG_2ADDR to Opcode.AND_LONG,
            Opcode.OR_LONG_2ADDR to Opcode.OR_LONG,
            Opcode.XOR_LONG_2ADDR to Opcode.XOR_LONG,
            Opcode.SHL_LONG_2ADDR to Opcode.SHL_LONG,
            Opcode.SHR_LONG_2ADDR to Opcode.SHR_LONG,
            Opcode.USHR_LONG_2ADDR to Opcode.USHR_LONG,
            Opcode.ADD_DOUBLE_2ADDR to Opcode.ADD_DOUBLE,
            Opcode.SUB_DOUBLE_2ADDR to Opcode.SUB_DOUBLE,
            Opcode.MUL_DOUBLE_2ADDR to Opcode.MUL_DOUBLE,
            Opcode.DIV_DOUBLE_2ADDR to Opcode.DIV_DOUBLE,
            Opcode.REM_DOUBLE_2ADDR to Opcode.REM_DOUBLE,
        )
        for ((twoAddress, threeAddress) in forms) {
            val method = methodWith {
                addInstruction(BuilderInstruction12x(twoAddress, 0, 2))
            }

            val ops = opcodes(DexControlFlow.rewriteClass(classOf(method), config).classDef.directMethods.single())

            assertFalse("$twoAddress 应被转换", ops.contains(twoAddress))
            assertTrue("$twoAddress -> $threeAddress", ops.contains(threeAddress))
        }
    }

}
