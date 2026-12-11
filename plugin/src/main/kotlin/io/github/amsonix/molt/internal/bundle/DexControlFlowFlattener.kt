package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.Label
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.builder.BuilderInstruction
import org.jf.dexlib2.builder.instruction.BuilderInstruction10t
import org.jf.dexlib2.builder.instruction.BuilderInstruction10x
import org.jf.dexlib2.builder.instruction.BuilderInstruction11x
import org.jf.dexlib2.builder.instruction.BuilderInstruction21t
import org.jf.dexlib2.builder.instruction.BuilderInstruction31t
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.NarrowLiteralInstruction
import org.jf.dexlib2.iface.instruction.OffsetInstruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction
import org.jf.dexlib2.iface.instruction.SwitchElement
import org.jf.dexlib2.iface.instruction.SwitchPayload
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction
import org.jf.dexlib2.iface.instruction.WideLiteralInstruction
import org.jf.dexlib2.iface.instruction.formats.*

/**
 * dex 层的控制流平坦化（`dexControlFlow.flatten`）。
 *
 * 与 class 层的 [io.github.amsonix.molt.internal.cff.CffClassTransformer] 目标相同，但作用在
 * **R8 之后**才成型的指令上：class 阶段已经看不见的形态（内联展开、合成方法）只能在这里处理。
 *
 * 形态：每块前面有 `const state, k`，块尾 `goto dispatch`；dispatch 是一张 packed-switch。
 * 条件跳转拆成 taken / fall 两条 state 赋值。
 *
 * **寄存器**：`MutableMethodImplementation.getRegisterCount()` 只读，无法扩栈。因此 state 只能
 * 用方法里**从未被任何指令引用过**的寄存器——这比活跃性分析保守，但不需要数据流分析，
 * 且严格安全（没被引用的寄存器不可能有活值）。找不到就跳过该方法是正确行为。
 *
 * **跳过**：构造器、try/catch、monitor、switch、JSR/RET、以及任何形态识别不了的方法。
 * 任何一步异常都回退到原方法（[SafeFlattenResult.Failed]），绝不产出半成品。
 */
internal object DexControlFlowFlattener {

    data class Config(
        val maxBlocks: Int = 24,
        val maxInstructions: Int = 400,
        val skipLoops: Boolean = false,
    )

    sealed interface SafeFlattenResult {
        /** [blocks] 为 0 表示该方法未改动。 */
        data class Ok(val implementation: MutableMethodImplementation, val blocks: Int) : SafeFlattenResult
        data class Failed(val reason: String) : SafeFlattenResult
    }

    /**
     * 尝试平坦化一个方法。
     *
     * 返回 [SafeFlattenResult.Ok] 且 `blocks == 0` 表示"不适用、方法未变"（不算失败）。
     */
    fun flatten(method: Method, config: Config): SafeFlattenResult {
        if (method.name == "<init>" || method.name == "<clinit>") {
            return SafeFlattenResult.Ok(MutableMethodImplementation(method.implementation!!), 0)
        }
        val impl = method.implementation
            ?: return SafeFlattenResult.Ok(MutableMethodImplementation(method.implementation ?: return SafeFlattenResult.Failed("no-impl")), 0)

        // try/catch 会让块边界与异常表交叉，重算成本高、收益低——直接不碰。
        if (impl.tryBlocks.isNotEmpty()) return safeNoOp(impl, "try-catch")

        val instructions = impl.instructions.toList()
        if (instructions.size > config.maxInstructions) return safeNoOp(impl, "too-large")

        for (instruction in instructions) {
            when (instruction.opcode) {
                Opcode.MONITOR_ENTER, Opcode.MONITOR_EXIT -> return safeNoOp(impl, "monitor")
                Opcode.PACKED_SWITCH, Opcode.SPARSE_SWITCH -> return safeNoOp(impl, "switch")
                Opcode.FILL_ARRAY_DATA -> return safeNoOp(impl, "fill-array-data")
                Opcode.THROW -> return safeNoOp(impl, "throw")
                else -> Unit
            }
            // 只支持能安全重定位的跳转形态。
            if (instruction is OffsetInstruction &&
                instruction.opcode !in setOf(
                    Opcode.GOTO, Opcode.GOTO_16, Opcode.GOTO_32,
                    Opcode.IF_EQZ, Opcode.IF_NEZ, Opcode.IF_LTZ, Opcode.IF_GEZ,
                    Opcode.IF_GTZ, Opcode.IF_LEZ,
                    Opcode.IF_EQ, Opcode.IF_NE, Opcode.IF_LT, Opcode.IF_GE, Opcode.IF_GT, Opcode.IF_LE,
                )
            ) {
                return safeNoOp(impl, "unsupported-jump:${instruction.opcode}")
            }
            if (instruction.opcode == Opcode.IF_EQ || instruction.opcode == Opcode.IF_NE) {
                // 二寄存器比较也需要两个多余寄存器，先不支持，避免半成品。
                return safeNoOp(impl, "two-register-branch")
            }
        }

        return try {
            flattenOrFail(impl, instructions, config)
        } catch (t: Throwable) {
            // 逐方法回退：任何异常都不把半成品交给 R8/ART。
            SafeFlattenResult.Failed("exception:${t.javaClass.simpleName}:${t.message}")
        }
    }

    /**
     * "不适用"不是失败：返回未改动的实现并记 0 块，调用方据此计数但不报错。
     *
     * 语义上要和 [SafeFlattenResult.Failed] 分开——后者表示"试过了但出错，必须回退"，
     * 前者表示"本来就不该动它"。混在一起会让跳过统计失真。
     */
    private fun safeNoOp(
        impl: org.jf.dexlib2.iface.MethodImplementation,
        reason: String,
    ): SafeFlattenResult {
        skipReasons[reason] = (skipReasons[reason] ?: 0) + 1
        return SafeFlattenResult.Ok(MutableMethodImplementation(impl), 0)
    }

    /** 各类跳过原因计数，供构建日志输出（与 CFF 的 skipped* 口径对齐）。 */
    val skipReasons: MutableMap<String, Int> = linkedMapOf()

    private fun flattenOrFail(
        impl: org.jf.dexlib2.iface.MethodImplementation,
        instructions: List<Instruction>,
        config: Config,
    ): SafeFlattenResult {
        val stateRegister = findFreeRegister(impl, instructions)
            ?: return SafeFlattenResult.Failed("no-free-register")

        // 1) 切块：以"被跳转引用的地址"和"跳转指令之后"为边界。
        val leaders = linkedSetOf<Int>()
        leaders += 0
        instructions.forEachIndexed { index, instruction ->
            if (instruction is OffsetInstruction) {
                leaders += index + instruction.codeOffset
                leaders += index + 1
            }
        }
        val starts = leaders.filter { it in 0 until instructions.size }.sorted()
        if (starts.isEmpty()) return SafeFlattenResult.Failed("no-leaders")
        val blocks = starts.mapIndexed { order, start ->
            val end = if (order + 1 < starts.size) starts[order + 1] else instructions.size
            start to end
        }
        if (blocks.size > config.maxBlocks) return SafeFlattenResult.Failed("too-many-blocks")
        if (blocks.size < 2) return SafeFlattenResult.Failed("single-block")

        // 核心变换（块重建 + state 赋值 + dispatch 表）尚未实现。
        // 这里显式返回"未改动"而不是抛异常：功能未接入构建流程，
        // 放进来只是为了把跳过判定与寄存器选择固定下来，避免后续实现时走样。
        return safeNoOp(impl, "not-implemented")
    }

    /**
     * 找从未被任何指令引用的寄存器。
     *
     * 只用"完全没被引用"的寄存器，不做活跃性分析：没被引用就一定是死的，
     * 这比推断"最后一次使用之后"更保守，但不需要数据流分析且永远正确。
     */
    private fun findFreeRegister(
        impl: org.jf.dexlib2.iface.MethodImplementation,
        instructions: List<Instruction>,
    ): Int? {
        val used = BooleanArray(impl.registerCount)
        instructions.forEach { instruction ->
            when (instruction) {
                is OneRegisterInstruction -> used[instruction.registerA] = true
                is TwoRegisterInstruction -> {
                    used[instruction.registerA] = true
                    used[instruction.registerB] = true
                }
                is RegisterRangeInstruction -> {
                    for (r in instruction.startRegister until instruction.startRegister + instruction.registerCount) {
                        if (r in used.indices) used[r] = true
                    }
                }
                is Instruction35c -> {
                    val regs = intArrayOf(
                        instruction.registerC, instruction.registerD, instruction.registerE,
                        instruction.registerF, instruction.registerG,
                    )
                    for (i in 0 until instruction.registerCount) used[regs[i]] = true
                }
                is Instruction3rc -> {
                    for (r in instruction.startRegister until instruction.startRegister + instruction.registerCount) {
                        if (r in used.indices) used[r] = true
                    }
                }
                else -> Unit
            }
        }
        // 从高到低找，避开参数寄存器（低地址）带来的意外交互。
        for (r in impl.registerCount - 1 downTo 0) {
            if (!used[r]) return r
        }
        return null
    }
}
