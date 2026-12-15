package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.MethodImplementation
import org.jf.dexlib2.iface.instruction.formats.ArrayPayload
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.OffsetInstruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction
import org.jf.dexlib2.iface.instruction.SwitchPayload
import org.jf.dexlib2.iface.instruction.ThreeRegisterInstruction
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction

/**
 * 输出 DEX 的结构重解析校验（R2 / §6.1 / 状态表 #25 的落地）。
 *
 * **不替代 ART verifier**：寄存器类型在汇合点的合并、生命周期、definite assignment 仍需真机
 * 才能证明。这里覆盖的是能静态证明的结构性质：
 *  - 每个寄存器操作数 < registers_size；
 *  - 每个分支/switch/fill-array-data 目标落在指令边界上（switch payload 4 字节对齐）；
 *  - switch payload 的元素目标落在指令边界上；
 *  - try 区间与 handler 地址在范围内且落在指令边界上；
 *  - registers_size 不小于参数寄存器数（含 this / wide 参数占 2）。
 *
 * 只在改写后的 DEX 上跑（DexBinaryPatchWriter 写完重新解析），构建期就能拦住结构性错误。
 */
internal object DexStructureVerifier {

    data class Result(
        val verified: Boolean,
        val issues: List<String>,
        val methods: Int,
    )

    fun verify(dexBytes: ByteArray): Result {
        val issues = ArrayList<String>()
        val dex = DexBackedDexFile(Opcodes.getDefault(), dexBytes)
        var methods = 0
        for (classDef in dex.classes) {
            for (method in classDef.methods) {
                val implementation = method.implementation ?: continue
                methods++
                verifyMethod(classDef, method, implementation, issues)
            }
        }
        return Result(issues.isEmpty(), issues, methods)
    }

    private fun verifyMethod(
        classDef: ClassDef,
        method: Method,
        implementation: MethodImplementation,
        issues: MutableList<String>,
    ) {
        val where = "${classDef.type}->${method.name}(${method.parameterTypes.joinToString("")})"
        val instructions = implementation.instructions.toList()
        if (instructions.isEmpty()) {
            issues += "$where: 方法体没有指令"
            return
        }
        val starts = HashSet<Int>(instructions.size * 2)
        val startOf = IntArray(instructions.size)
        val byStart = HashMap<Int, Instruction>(instructions.size * 2)
        var cursor = 0
        instructions.forEachIndexed { index, instruction ->
            startOf[index] = cursor
            starts += cursor
            byStart[cursor] = instruction
            cursor += instruction.codeUnits
        }
        val codeUnits = cursor

        // registers_size 至少要容纳参数（含 this / wide 占 2）。
        var insCount = if (AccessFlags.STATIC.isSet(method.accessFlags)) 0 else 1
        method.parameterTypes.forEach { p -> insCount += if (p == "J" || p == "D") 2 else 1 }
        if (implementation.registerCount < insCount) {
            issues += "$where: registers=${implementation.registerCount} < 参数寄存器数 $insCount"
        }

        // try 区间与 handler：越界、或端点不在指令边界上，ART 会拒绝。
        for (tryBlock in implementation.tryBlocks) {
            val start = tryBlock.startCodeAddress
            val end = start + tryBlock.codeUnitCount
            if (start < 0 || tryBlock.codeUnitCount <= 0 || end > codeUnits) {
                issues += "$where: try [$start,$end) 越界（codeUnits=$codeUnits）"
            } else if (!starts.contains(start) || (end != codeUnits && !starts.contains(end))) {
                issues += "$where: try [$start,$end) 端点不在指令边界上"
            }
            if (tryBlock.exceptionHandlers.isEmpty()) {
                issues += "$where: try [$start,$end) 没有 handler"
            }
            for (handler in tryBlock.exceptionHandlers) {
                if (!starts.contains(handler.handlerCodeAddress)) {
                    issues += "$where: handler=${handler.handlerCodeAddress} 不在指令边界上"
                }
            }
        }

        for (index in instructions.indices) {
            val instruction = instructions[index]
            val start = startOf[index]
            for (register in registerOperands(instruction)) {
                if (register < 0 || register >= implementation.registerCount) {
                    issues += "$where: @$start ${instruction.opcode.name} 使用 v$register，" +
                        "但 registers=${implementation.registerCount}"
                    break
                }
            }
            if (instruction !is OffsetInstruction) continue
            val target = start + instruction.codeOffset
            if (!starts.contains(target)) {
                issues += "$where: @$start ${instruction.opcode.name} 目标 $target 不在指令边界上" +
                    "（codeUnits=$codeUnits）"
                continue
            }
            when (instruction.opcode) {
                Opcode.PACKED_SWITCH, Opcode.SPARSE_SWITCH -> {
                    if (target % 2 != 0) {
                        issues += "$where: @$start ${instruction.opcode.name} payload 未 4 字节对齐（code unit $target）"
                    }
                    val payload = byStart[target]
                    if (payload !is SwitchPayload) {
                        issues += "$where: @$start ${instruction.opcode.name} 指向 $target，但不是 switch payload"
                    } else {
                        for (element in payload.switchElements) {
                            val elementTarget = start + element.offset
                            if (!starts.contains(elementTarget)) {
                                issues += "$where: @$start switch 元素目标 $elementTarget 不在指令边界上"
                            }
                        }
                    }
                }
                Opcode.FILL_ARRAY_DATA -> {
                    if (target % 2 != 0) {
                        issues += "$where: @$start fill-array-data payload 未 4 字节对齐（code unit $target）"
                    }
                    if (byStart[target] !is ArrayPayload) {
                        issues += "$where: @$start fill-array-data 指向 $target，但不是 array payload"
                    }
                }
                else -> Unit
            }
        }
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
}
