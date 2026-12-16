package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.Opcode
import org.jf.dexlib2.analysis.AnalyzedInstruction
import org.jf.dexlib2.analysis.ClassPath
import org.jf.dexlib2.analysis.MethodAnalyzer
import org.jf.dexlib2.analysis.RegisterType
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction
import org.jf.dexlib2.iface.instruction.ThreeRegisterInstruction
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction

/**
 * 用 dexlib2 的类型分析验证平坦化后的方法。
 *
 * 平坦化会把所有块接到同一个 dispatcher 上，ART 在每个 label 处合并所有前驱的寄存器
 * 类型。本项目早期的 `mixed-register-kinds` 只看"寄存器是否被多种大类用过"，既漏掉
 * int/float、引用类层次和未初始化引用的区别，又把只在互斥路径出现、从不被读取的
 * 寄存器误杀。
 *
 * 这里不做自己的类型推导，直接复用 dexlib2 的 [MethodAnalyzer]，并把**平坦化前后对应
 * 原始指令的读取类型**逐寄存器比较：只要任一被读取的寄存器类型发生冲突或变宽，
 * 就拒绝整次平坦化。原始方法由 R8 产出，类型合法是前提；因此"每个原始读取点的类型
 * 不变"足以保留原来的类型约束。新插入的 dispatcher 指令只允许读 integer 类型，
 * 且绝不能读 Conflicted。
 *
 * 局限：当前 ClassPath 由本 dex 的类型表构建；跨 dex 或被移除的框架类会成为
 * dexlib2 的 unknown type。此时我们只会比较原方法和新方法的类型，无法利用完整的
 * 类层次做更细的证明；这属于保守方向（类型未知不会让验证通过更多方法），但跨 dex
 * 引用类的合并冲突仍可能被低估。D1 后续把 ClassPath 扩成全 dex 后再收紧。
 */
internal class DexFlattenTypeVerifier(
    private val classPath: ClassPath,
) {
    sealed interface Result {
        data object Safe : Result
        data class Conflict(val reason: String) : Result
        data class Unsupported(val reason: String) : Result
    }

    fun verify(
        base: Method,
        candidate: Method,
        baseToCandidate: IntArray,
    ): Result {
        val baseImpl = base.implementation ?: return Result.Unsupported("base-no-implementation")
        val candidateImpl = candidate.implementation ?: return Result.Unsupported("candidate-no-implementation")
        val baseInstructions = baseImpl.instructions.toList()
        val candidateInstructions = candidateImpl.instructions.toList()
        if (baseToCandidate.size != baseInstructions.size) {
            return Result.Unsupported("mapping-size-${baseToCandidate.size}-${baseInstructions.size}")
        }

        val baseAnalyzer = analyze(base) ?: return Result.Unsupported("base-analysis")
        val candidateAnalyzer = analyze(candidate) ?: return Result.Unsupported("candidate-analysis")
        val baseByIndex = baseAnalyzer.analyzedInstructions.associateBy { it.instructionIndex }
        val candidateByIndex = candidateAnalyzer.analyzedInstructions.associateBy { it.instructionIndex }
        if (baseByIndex.size != baseInstructions.size) {
            return Result.Unsupported("base-incomplete-${baseByIndex.size}-${baseInstructions.size}")
        }

        // Every read in the flattened method must be conflict-free. This also covers the
        // inserted dispatcher reads without needing to know their expected type.
        for ((index, analyzed) in candidateByIndex) {
            for (register in readRegisters(analyzed, candidateImpl.registerCount)) {
                if (analyzed.getPreInstructionRegisterType(register).category == RegisterType.CONFLICTED) {
                    return Result.Conflict("conflicted-read@$index:v$register")
                }
            }
        }

        val mappedCandidateIndices = BooleanArray(candidateInstructions.size)
        for (baseIndex in baseInstructions.indices) {
            val candidateIndex = baseToCandidate[baseIndex]
            if (candidateIndex !in candidateInstructions.indices) {
                return Result.Unsupported("mapping-target-$baseIndex->$candidateIndex")
            }
            val baseAnalyzed = baseByIndex[baseIndex] ?: return Result.Unsupported("base-index-$baseIndex")
            val candidateAnalyzed = candidateByIndex[candidateIndex]
                ?: return Result.Unsupported("candidate-index-$candidateIndex")
            mappedCandidateIndices[candidateIndex] = true

            val baseReads = readRegisters(baseAnalyzed, baseImpl.registerCount)
            val candidateReads = readRegisters(candidateAnalyzed, candidateImpl.registerCount)
            if (baseReads != candidateReads) {
                return Result.Conflict("operand-shape@$baseIndex")
            }
            if (baseAnalyzed.instruction.opcode != candidateAnalyzed.instruction.opcode) {
                return Result.Conflict("opcode-shape@$baseIndex")
            }
            for (register in baseReads) {
                val baseType = baseAnalyzed.getPreInstructionRegisterType(register)
                val candidateType = candidateAnalyzed.getPreInstructionRegisterType(register)
                if (typeKey(baseType) != typeKey(candidateType)) {
                    return Result.Conflict("read-type@$baseIndex:v$register")
                }
            }
        }

        // All remaining instructions are generated state/switch machinery. We only generate
        // integer state checks; anything reading a reference/wide/unknown value is suspicious.
        for ((index, analyzed) in candidateByIndex) {
            if (mappedCandidateIndices.getOrElse(index) { false }) continue
            for (register in readRegisters(analyzed, candidateImpl.registerCount)) {
                val type = analyzed.getPreInstructionRegisterType(register)
                if (!isNarrowInteger(type.category)) {
                    return Result.Conflict("dispatch-read-type@$index:v$register:${typeKey(type)}")
                }
            }
        }
        return Result.Safe
    }

    private fun analyze(method: Method): MethodAnalyzer? {
        return try {
            val analyzer = MethodAnalyzer(classPath, method, null, false)
            if (analyzer.analysisException != null) null else analyzer
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Registers whose values are actually read by this instruction.
     *
     * `getSetRegisters` identifies the destination (including wide high halves) but some
     * instructions read their destination too (`check-cast` and `/2addr` arithmetic);
     * those must be added back. Wide source registers also need their high half checked.
     */
    private fun readRegisters(analyzed: AnalyzedInstruction, registerCount: Int): Set<Int> {
        val instruction = analyzed.instruction
        val operands = registerOperands(instruction).toMutableList()
        // Do not use getSetRegisters(): dexlib2 adds alias registers there for its ART
        // type-propagation bookkeeping. Only the actual destination may be removed.
        if (instruction.opcode.setsRegister()) {
            val destination = analyzed.destinationRegister
            operands.remove(destination)
            if (instruction.opcode.setsWideRegister()) operands.remove(destination + 1)
        }
        val name = instruction.opcode.name
        if (instruction.opcode == Opcode.CHECK_CAST || name.endsWith("/2addr")) {
            (instruction as? OneRegisterInstruction)?.let { operands.add(it.registerA) }
        }
        val reads = linkedSetOf<Int>()
        for (register in operands) {
            if (register !in 0 until registerCount) continue
            reads.add(register)
            val type = analyzed.getPreInstructionRegisterType(register)
            if (type.category == RegisterType.LONG_LO || type.category == RegisterType.DOUBLE_LO) {
                if (register + 1 < registerCount) reads.add(register + 1)
            }
        }
        return reads
    }

    private fun registerOperands(instruction: Instruction): List<Int> = when (instruction) {
        is FiveRegisterInstruction -> {
            val regs = intArrayOf(
                instruction.registerC, instruction.registerD, instruction.registerE,
                instruction.registerF, instruction.registerG,
            )
            regs.take(instruction.registerCount)
        }
        is RegisterRangeInstruction ->
            (instruction.startRegister until instruction.startRegister + instruction.registerCount).toList()
        is ThreeRegisterInstruction ->
            listOf(instruction.registerA, instruction.registerB, instruction.registerC)
        is TwoRegisterInstruction -> listOf(instruction.registerA, instruction.registerB)
        is OneRegisterInstruction -> listOf(instruction.registerA)
        else -> emptyList()
    }

    private fun typeKey(type: RegisterType): String {
        val descriptor = type.type?.type
        return "${type.category}:${descriptor ?: ""}"
    }

    private fun isNarrowInteger(category: Byte): Boolean = when (category) {
        // `const/16 secondRegister, 0` may be typed as NULL by dexlib2; the dispatch
        // comparison treats the zero constant as an integer.
        RegisterType.NULL,
        RegisterType.ONE,
        RegisterType.BOOLEAN,
        RegisterType.BYTE,
        RegisterType.POS_BYTE,
        RegisterType.SHORT,
        RegisterType.POS_SHORT,
        RegisterType.CHAR,
        RegisterType.INTEGER,
        -> true
        else -> false
    }
}
