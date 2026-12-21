package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.SwitchPayload
import org.jf.dexlib2.iface.debug.DebugItem
import org.jf.dexlib2.iface.debug.LineNumber
import org.jf.dexlib2.iface.instruction.NarrowLiteralInstruction
import org.jf.dexlib2.iface.instruction.OffsetInstruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction
import org.jf.dexlib2.immutable.ImmutableExceptionHandler
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.ImmutableMethodParameter
import org.jf.dexlib2.immutable.ImmutableTryBlock
import org.jf.dexlib2.immutable.debug.ImmutableLineNumber
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11n
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction12x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21s
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction22x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10t
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction31t
import org.jf.dexlib2.immutable.instruction.ImmutablePackedSwitchPayload
import org.jf.dexlib2.immutable.instruction.ImmutableSwitchElement
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction3rc
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dex 层平坦化的**安全网**。
 *
 * 这些测试是安全网：不适用形态必须原样返回，绝不能产出半成品。
 * 真实工程覆盖/跳过基线见 docs/design/DEX-FLATTEN.md §4。
 */
class DexControlFlowFlattenerTest {

    private val config = DexControlFlowFlattener.Config()

    private fun method(
        name: String = "probe",
        registerCount: Int = 4,
        instructions: List<org.jf.dexlib2.iface.instruction.Instruction>,
        tryBlocks: List<ImmutableTryBlock> = emptyList(),
        debugItems: List<DebugItem> = emptyList(),
    ): Method = ImmutableMethod(
        "Lfixture/Probe;",
        name,
        emptyList(),
        "V",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        ImmutableMethodImplementation(registerCount, instructions, tryBlocks, debugItems),
    )

    private fun intMethod(instructions: List<Instruction>): Method = ImmutableMethod(
        "Lfixture/Probe;",
        "probe",
        listOf(ImmutableMethodParameter("I", null, null)),
        "I",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        ImmutableMethodImplementation(2, instructions, emptyList(), emptyList()),
    )

    private fun voidMethodWithIntParam(instructions: List<Instruction>): Method = ImmutableMethod(
        "Lfixture/Probe;",
        "probe",
        listOf(ImmutableMethodParameter("I", null, null)),
        "V",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        ImmutableMethodImplementation(2, instructions, emptyList(), emptyList()),
    )

    private fun throwMethod(instructions: List<Instruction>): Method = ImmutableMethod(
        "Lfixture/Probe;",
        "probe",
        listOf(
            ImmutableMethodParameter("I", null, null),
            ImmutableMethodParameter("Ljava/lang/Throwable;", null, null),
        ),
        "V",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        ImmutableMethodImplementation(3, instructions, emptyList(), emptyList()),
    )

    private fun flatten(method: Method) = DexControlFlowFlattener.flatten(method, config)

    @Test
    fun constructorsAreNeverTouched() {
        val m = method(name = "<init>", instructions = listOf(ImmutableInstruction10x(Opcode.RETURN_VOID)))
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
        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals(0, (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks)
        assertEquals("single-block", result.skipReason)
    }

    /**
     * 一个空闲寄存器都没有时，应该**扩容**而不是拒绝。
     *
     * DEX 的 registers_size 只读，但可以通过整体平移既有寄存器来腾出低位——
     * 这让"寄存器用满的方法"也能被平坦化，而不是白白丢掉覆盖率。
     */
    @Test
    fun widensRegistersWhenNoneAreFree() {
        // 2 个寄存器全被引用，且有分支。
        val m = method(
            registerCount = 2,
            instructions = listOf(
                ImmutableInstruction21t(Opcode.IF_EQZ, 0, 2),
                ImmutableInstruction11x(Opcode.RETURN_OBJECT, 1),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        val result = flatten(m)

        assertTrue("应通过扩容完成平坦化，实际=$result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("块数应大于 0", ok.blocks > 0)
        // 扩容后指令仍是合法的、可序列化的。
        assertTrue(serialize(m, ok.implementation) > 0)
    }

    /**
     * Switch dispatcher only needs the state register. A method with exactly one free
     * register must not be widened just to reserve a second register that the switch
     * shape will never read.
     */
    @Test
    fun singleFreeRegisterUsesSwitchWithoutWidening() {
        val m = method(
            registerCount = 7,
            instructions = listOf(
                ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                ImmutableInstruction11n(Opcode.CONST_4, 2, 2),
                ImmutableInstruction11n(Opcode.CONST_4, 4, 4),
                ImmutableInstruction21t(Opcode.IF_EQZ, 0, 2),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        val result = flatten(m)

        assertTrue("should flatten with a single free register, got $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("should flatten blocks", ok.blocks > 0)
        assertEquals(
            "switch dispatcher should not widen when one free register suffices",
            7,
            ok.implementation.registerCount,
        )
        assertTrue(serialize(m, ok.implementation) > 0)
    }

    /**
     * A register that is used before a branch but dead at every rewritten branch point is
     * reusable as the switch state; it must not force widening.
     */
    @Test
    fun livenessReusesDeadIntRegisterWithoutWidening() {
        val m = ImmutableMethod(
            "Lfixture/Probe;",
            "probe",
            listOf(ImmutableMethodParameter("I", null, null)),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(
                3,
                listOf(
                    org.jf.dexlib2.immutable.instruction.ImmutableInstruction23x(Opcode.ADD_INT, 0, 2, 2),
                    ImmutableInstruction12x(Opcode.MOVE, 1, 2),
                    ImmutableInstruction21t(Opcode.IF_EQZ, 0, 3),
                    ImmutableInstruction10x(Opcode.RETURN_VOID),
                    ImmutableInstruction10x(Opcode.RETURN_VOID),
                ),
                emptyList(),
                emptyList(),
            ),
        )
        val verifier = DexFlattenTypeVerifier(classPathFor(m))
        val reusable = verifier.findReusableDispatchRegister(m, m.implementation!!, 1)
        assertEquals("v0 is dead at the only branch and may hold the switch state", 0, reusable)

        val result = DexControlFlowFlattener.flatten(m, config, verifier = verifier)

        assertTrue("should flatten with a liveness-reusable register, got $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("should flatten blocks", ok.blocks > 0)
        assertEquals("liveness reuse must not widen", 3, ok.implementation.registerCount)
        assertTrue(serialize(m, ok.implementation) > 0)
    }

    /** Switch 的 case 目标是 GOTO 时，直接跳转会绕过该 GOTO 改写后的 state 赋值。 */
    @Test
    fun switchWithGotoCaseTargetIsSkipped() {
        val m = method(
            registerCount = 1,
            instructions = listOf(
                ImmutableInstruction31t(Opcode.PACKED_SWITCH, 0, 8),
                ImmutableInstruction10t(Opcode.GOTO, 1),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
                ImmutableInstruction10t(Opcode.GOTO, 1),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
                ImmutableInstruction10x(Opcode.NOP),
                ImmutablePackedSwitchPayload(listOf(ImmutableSwitchElement(0, 5))),
            ),
        )

        val result = flatten(m)

        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertEquals(0, ok.blocks)
        assertEquals("switch-goto-target", ok.skipReason)
    }

    @Test
    fun flattenStatsCountAttemptsSuccessesAndSkips() {
        val okMethod = method(
            registerCount = 4,
            instructions = listOf(
                ImmutableInstruction21t(Opcode.IF_EQZ, 0, 2),
                ImmutableInstruction11x(Opcode.RETURN_OBJECT, 1),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )
        val skipMethod = method(
            name = "<init>",
            instructions = listOf(ImmutableInstruction10x(Opcode.RETURN_VOID)),
        )
        val stats = DexControlFlowFlattener.FlattenStats()
        val first = DexControlFlowFlattener.flatten(okMethod, config, stats)
        val second = DexControlFlowFlattener.flatten(skipMethod, config, stats)
        val singleBlock = DexControlFlowFlattener.flatten(
            method(instructions = listOf(ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0))),
            config,
            stats,
        )

        assertTrue(first is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertTrue(second is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertTrue(singleBlock is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals(3, stats.attempted)
        assertEquals(1, stats.flattened)
        assertEquals(1, stats.skipped["constructor"])
        assertEquals(1, stats.skipped["single-block"])
        assertTrue(stats.failed.isEmpty())
    }

    /**
     * 同一寄存器既当 int 又当 wide 的低半 → 跳过。
     *
     * 共享 dispatcher 让所有块互为前驱，ART 在各 label 处合并类型；真机实测
     * 某个被混淆类的 v11 就是这样变成 Conflict 的（`or-int/2addr` + `const-wide/16 v11`）。
     */
    @Test
    fun mixedRegisterKindsAreSkipped() {
        val m = method(
            registerCount = 3,
            instructions = listOf(
                ImmutableInstruction21t(Opcode.IF_EQZ, 0, 2),
                ImmutableInstruction21s(Opcode.CONST_WIDE_16, 0, 1),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        val result = flatten(m)

        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals(0, (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks)
    }

    /**
     * invoke 的参数要看方法签名定种类：同一寄存器既当 int（if-eqz）又当 Object 实参
     * （invoke-static）→ 合并会 Conflict，必须跳过。之前 invoke 整类跳过 → 漏判。
     */
    @Test
    fun invokeArgumentKindsAreChecked() {
        val target = ImmutableMethodReference("Lp/X;", "m", listOf("Ljava/lang/Object;"), "V")
        val m = method(
            registerCount = 2,
            instructions = listOf(
                ImmutableInstruction21t(Opcode.IF_EQZ, 0, 2),
                ImmutableInstruction35c(Opcode.INVOKE_STATIC, 1, 0, 0, 0, 0, 0, target),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        val result = flatten(m)

        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals(0, (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks)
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
        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertEquals(0, (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks)
        assertEquals("single-block", result.skipReason)
    }

    /** A plain throw (no try/catch) is terminal and is safe to keep inside flattened code. */
    @Test
    fun throwMethodsAreSupported() {
        val m = throwMethod(
            listOf(
                ImmutableInstruction21t(Opcode.IF_EQZ, 1, 3),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
                ImmutableInstruction11x(Opcode.THROW, 2),
            ),
        )

        val result = flatten(m)

        assertTrue("throw method should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("throw method should have blocks: $result", ok.blocks > 0)
        assertTrue("flattened throw method should serialize", serialize(m, ok.implementation) > 0)
    }

    /**
     * dexlib2 widens branches while building the flattened method, replacing instruction
     * objects. Tracking dispatcher instructions by identity would leave detached objects
     * and fail with "Cannot get the location..."; track their MethodLocation instead.
     */
    @Test
    fun longDispatcherDoesNotDetachBranchInstructions() {
        val instructions = buildList<Instruction> {
            repeat(200) { add(ImmutableInstruction10x(Opcode.NOP)) }
            add(ImmutableInstruction21t(Opcode.IF_EQZ, 1, -200))
            add(ImmutableInstruction10x(Opcode.RETURN_VOID))
        }
        val m = voidMethodWithIntParam(instructions)

        val result = flatten(m)

        assertTrue("large method should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertTrue(
            "large method should have blocks",
            (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks > 0,
        )
    }

    /**
     * A block that starts with a GOTO is a dispatcher target (e.g. the fall-through of a
     * conditional that jumps over a substring block). The inserted state assignment is
     * placed before that GOTO; dispatching to the old instruction label would land on the
     * rewritten GOTO and loop forever without setting state. This fixture has that shape
     * and also checks the flattened semantics for both argument paths.
     */
    @Test
    fun gotoOnlyBlockIsDispatchedToItsStateEntry() {
        val m = intMethod(
            listOf(
                ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                ImmutableInstruction21t(Opcode.IF_EQZ, 1, 4),
                ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                ImmutableInstruction10t(Opcode.GOTO, 2),
                ImmutableInstruction10t(Opcode.GOTO, 1),
                ImmutableInstruction11x(Opcode.RETURN, 0),
            ),
        )

        val result = flatten(m)
        assertTrue("should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("should actually flatten: $result", ok.blocks > 0)
        assertEquals(0, executeInt(m, ok.implementation, 0))
        assertEquals(1, executeInt(m, ok.implementation, 1))
    }

    /**
     * Tiny interpreter for the value flow used by flatten fixtures. A blocked/infinite
     * dispatch returns null instead of hanging the test.
     */
    private fun executeInt(
        method: Method,
        implementation: org.jf.dexlib2.iface.MethodImplementation,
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
                Opcode.NOP -> index + 1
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
    /** 超出指令预算法：原样返回。 */
    @Test
    fun tooLargeMethodsAreSkipped() {
        val instructions = buildList<Instruction> {
            repeat(400) { add(ImmutableInstruction10x(Opcode.NOP)) }
            add(ImmutableInstruction10x(Opcode.RETURN_VOID))
        }
        val result = flatten(method(instructions = instructions))

        assertTrue(result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertEquals(0, ok.blocks)
        assertEquals("too-large", ok.skipReason)
    }

    /** 超出基本块预算：明确失败，不产出半成品。 */
    @Test
    fun tooManyBlocksAreRejected() {
        val instructions = buildList<Instruction> {
            repeat(20) {
                add(ImmutableInstruction21t(Opcode.IF_EQZ, 1, 3))
                add(ImmutableInstruction11n(Opcode.CONST_4, 0, 1))
            }
            add(ImmutableInstruction10x(Opcode.RETURN_VOID))
        }
        val result = flatten(voidMethodWithIntParam(instructions))

        assertTrue("expected too-many-blocks, got $result", result is DexControlFlowFlattener.SafeFlattenResult.Failed)
        assertEquals("too-many-blocks", (result as DexControlFlowFlattener.SafeFlattenResult.Failed).reason)
    }

    /**
     * 寄存器用满、低位整体平移会把 12x 操作数推出 v15 时，改在窄编码空间之上插入新寄存器：
     * 原 v0–v15 编号不变，方法因此可以继续平坦化。
     */
    @Test
    fun narrowRegisterOverflowWidensAboveNarrowSpace() {
        val instructions = buildList<Instruction> {
            for (i in 0 until 16 step 2) {
                add(ImmutableInstruction12x(Opcode.MOVE, i, i + 1))
            }
            add(ImmutableInstruction21t(Opcode.IF_EQZ, 15, 2))
            add(ImmutableInstruction10x(Opcode.RETURN_VOID))
        }
        val probe = method(registerCount = 16, instructions = instructions)
        val verifier = DexFlattenTypeVerifier(classPathFor(probe))
        val result = DexControlFlowFlattener.flatten(probe, config, verifier = verifier)

        assertTrue("expected successful flatten, got $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertTrue(
            "expected rewritten blocks, got $result",
            (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks > 0,
        )
    }

    /** 最低插入点会拆开 register range 时，向上搜索到 range 之上再插入。 */
    @Test
    fun registerRangeCrossingFirstInsertionPointIsEscaped() {
        val instructions = buildList<Instruction> {
            for (i in 0 until 16 step 2) {
                add(ImmutableInstruction12x(Opcode.MOVE, i, i + 1))
            }
            for (i in 16 until 20 step 2) {
                add(ImmutableInstruction22x(Opcode.MOVE_FROM16, i, i + 1))
            }
            add(ImmutableInstruction21t(Opcode.IF_EQZ, 15, 2))
            add(
                ImmutableInstruction3rc(
                    Opcode.INVOKE_STATIC_RANGE,
                    14,
                    4,
                    ImmutableMethodReference("Lfixture/Probe;", "callee", emptyList(), "V"),
                ),
            )
            add(ImmutableInstruction10x(Opcode.RETURN_VOID))
        }
        val result = flatten(method(registerCount = 20, instructions = instructions))

        assertTrue("expected successful flatten, got $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        assertTrue(
            "expected rewritten blocks, got $result",
            (result as DexControlFlowFlattener.SafeFlattenResult.Ok).blocks > 0,
        )
    }

    /** 窄编码操作数落在参数区里时没有安全插入点：必须失败回退，绝不写出非法 DEX。 */
    @Test
    fun narrowRegistersInsideParameterRangeFailClosed() {
        val instructions = listOf<Instruction>(
            ImmutableInstruction12x(Opcode.MOVE, 14, 15),
            ImmutableInstruction21t(Opcode.IF_EQZ, 14, 2),
            ImmutableInstruction10x(Opcode.RETURN_VOID),
        )
        val method = ImmutableMethod(
            "Lfixture/Probe;",
            "probe",
            List(16) { ImmutableMethodParameter("I", null, null) },
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(16, instructions, emptyList(), emptyList()),
        )

        val result = flatten(method)

        assertTrue("expected fail-closed result, got $result", result is DexControlFlowFlattener.SafeFlattenResult.Failed)
        assertEquals(
            "no-free-register",
            (result as DexControlFlowFlattener.SafeFlattenResult.Failed).reason,
        )
    }

    @Test
    fun dispatcherUsesSwitchPayload() {
        val m = intMethod(
            listOf(
                ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                ImmutableInstruction21t(Opcode.IF_EQZ, 1, 4),
                ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                ImmutableInstruction10t(Opcode.GOTO, 2),
                ImmutableInstruction10t(Opcode.GOTO, 1),
                ImmutableInstruction11x(Opcode.RETURN, 0),
            ),
        )

        val result = flatten(m)

        assertTrue("should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        val instructions = ok.implementation.instructions.toList()
        assertTrue(
            "dispatcher should use packed/sparse switch",
            instructions.any { it.opcode == Opcode.PACKED_SWITCH || it.opcode == Opcode.SPARSE_SWITCH },
        )
        assertTrue(
            "switch dispatcher must have a payload",
            instructions.any {
                it.opcode == Opcode.PACKED_SWITCH_PAYLOAD || it.opcode == Opcode.SPARSE_SWITCH_PAYLOAD
            },
        )
        assertTrue("switch dispatcher candidate must serialize", serialize(m, ok.implementation) > 0)
        assertEquals(0, executeInt(m, ok.implementation, 0))
        assertEquals(1, executeInt(m, ok.implementation, 1))
    }

    /**
     * 多 region dispatcher：一个 group 有 4 个以上目标时拆成两组 switch，
     * 使单个 region 的目标数不超过 ceil(N/2)。
     */
    @Test
    fun splitsLargeDispatchGroupIntoTwoSwitchRegions() {
        val instructions = listOf<Instruction>(
            ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
            ImmutableInstruction21t(Opcode.IF_EQZ, 0, 4),
            ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
            ImmutableInstruction10t(Opcode.GOTO, 2),
            ImmutableInstruction11n(Opcode.CONST_4, 0, 2),
            ImmutableInstruction21t(Opcode.IF_EQZ, 0, 4),
            ImmutableInstruction11n(Opcode.CONST_4, 0, 3),
            ImmutableInstruction10t(Opcode.GOTO, 2),
            ImmutableInstruction11n(Opcode.CONST_4, 0, 4),
            ImmutableInstruction11x(Opcode.RETURN, 0),
        )

        val result = flatten(method(instructions = instructions))

        assertTrue("unexpected result: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        assertTrue("expected rewritten blocks: $result", ok.blocks > 0)
        val switches = ok.implementation.instructions.count {
            it.opcode == Opcode.PACKED_SWITCH || it.opcode == Opcode.SPARSE_SWITCH
        }
        assertEquals("four targets should split into two regions", 2, switches)
    }

    @Test
    fun dispatcherStateIdsAreSeededDistinctKeys() {
        val first = DexControlFlowFlattener.stateValuesFor(12, 7)
        val again = DexControlFlowFlattener.stateValuesFor(12, 7)
        val other = DexControlFlowFlattener.stateValuesFor(12, 8)

        assertTrue("same seed must be deterministic", first.contentEquals(again))
        assertEquals("state keys must be distinct", 12, first.toSet().size)
        assertTrue("state keys must fit const/16", first.all { it in 0 until 0x8000 })
        assertTrue("keys must not be the trivial 0..n-1 permutation", first.toList() != (0 until 12).toList())
        assertTrue("different seeds should change the encoding", !first.contentEquals(other))
    }

    @Test
    fun lineNumbersSurviveStateInsertionAndDispatcher() {
        val instructions = listOf<Instruction>(
            ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
            ImmutableInstruction21t(Opcode.IF_EQZ, 1, 4),
            ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
            ImmutableInstruction10t(Opcode.GOTO, 2),
            ImmutableInstruction10t(Opcode.GOTO, 1),
            ImmutableInstruction11x(Opcode.RETURN, 0),
        )
        val lineAddrs = intArrayOf(0, 1, 3, 4, 5, 6)
        val m = method(
            instructions = instructions,
            debugItems = lineAddrs.mapIndexed { i, addr -> ImmutableLineNumber(addr, 10 + i) },
        )

        val result = flatten(m)

        assertTrue("should flatten: $result", result is DexControlFlowFlattener.SafeFlattenResult.Ok)
        val ok = result as DexControlFlowFlattener.SafeFlattenResult.Ok
        val lineNumbers = ok.implementation.debugItems.filterIsInstance<LineNumber>()
        assertEquals("all original line numbers must survive", (10 until 16).toSet(), lineNumbers.map { it.lineNumber }.toSet())
        assertEquals("line numbers must not be duplicated", 6, lineNumbers.size)

        var address = 0
        var switchAddress = -1
        val instructionStarts = mutableSetOf<Int>()
        for (instruction in ok.implementation.instructions) {
            instructionStarts += address
            if (instruction.opcode == Opcode.PACKED_SWITCH || instruction.opcode == Opcode.SPARSE_SWITCH) {
                switchAddress = address
            }
            address += instruction.codeUnits
        }
        assertTrue("line numbers must point at instruction starts", lineNumbers.all { it.codeAddress in instructionStarts })
        assertTrue("dispatcher must use a switch", switchAddress >= 0)
        assertTrue(
            "new dispatcher instructions must not inherit source line numbers",
            lineNumbers.all { it.codeAddress < switchAddress },
        )
    }

    private fun classPathFor(method: Method): org.jf.dexlib2.analysis.ClassPath {
        val classDef = org.jf.dexlib2.immutable.ImmutableClassDef(
            method.definingClass,
            AccessFlags.PUBLIC.value,
            "Ljava/lang/Object;",
            emptyList(),
            null,
            emptySet(),
            emptyList(),
            listOf(method),
        )
        val pool = org.jf.dexlib2.writer.pool.DexPool(org.jf.dexlib2.Opcodes.getDefault())
        pool.internClass(classDef)
        val store = org.jf.dexlib2.writer.io.MemoryDataStore()
        pool.writeTo(store)
        val dex = org.jf.dexlib2.dexbacked.DexBackedDexFile.fromInputStream(
            null,
            java.io.ByteArrayInputStream(store.data),
        )
        return org.jf.dexlib2.analysis.ClassPath(org.jf.dexlib2.analysis.DexClassProvider(dex))
    }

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
