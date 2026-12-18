package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.BuilderInstruction
import org.jf.dexlib2.builder.BuilderSwitchPayload
import org.jf.dexlib2.builder.Label
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.builder.SwitchLabelElement
import org.jf.dexlib2.builder.instruction.*
import org.jf.dexlib2.iface.MethodImplementation
import org.jf.dexlib2.iface.debug.EndLocal
import org.jf.dexlib2.iface.debug.EpilogueBegin
import org.jf.dexlib2.iface.debug.LineNumber
import org.jf.dexlib2.iface.debug.PrologueEnd
import org.jf.dexlib2.iface.debug.RestartLocal
import org.jf.dexlib2.iface.debug.SetSourceFile
import org.jf.dexlib2.iface.debug.StartLocal
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.OffsetInstruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.SwitchElement
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction
import org.jf.dexlib2.iface.instruction.ThreeRegisterInstruction
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction
import org.jf.dexlib2.iface.instruction.formats.*

/**
 * 把方法里所有寄存器索引整体上移 [extra]，腾出低位 `0 until extra` 给调用方使用。
 *
 * 为什么必须这样做：DEX 的 `registers_size` 只读，而**参数寄存器在高位**
 * （`registers_size - paramCount` 起）。要腾出空闲寄存器只有一条正路——增大
 * registers_size 并把所有既有索引 +extra，参数随之自动前移，语义不变。
 *
 * 只改寄存器、不改指令顺序，因此代码地址不变，try/catch 的地址区间仍然有效；
 * line-number/local 等 debug item 按原代码地址复制到扩容后的方法。
 * 跳转目标按**索引**重新绑定（两遍法：先占位再加 label），避免依赖旧 label 对象。
 *
 * 支持普通 goto/条件跳转（10t/20t/21t/22t/30t/31t）、packed/sparse switch 及其 payload，
 * 以及 fill-array-data/ArrayPayload 的重建；遇到不认识的指令格式一律返回 null，调用方跳过
 * 该方法——绝不产出半成品。
 */
internal object DexRegisterRemapper {

    private data class SwitchPlan(
        val switchIndex: Int,
        val opcode: Opcode,
        val shiftedRegister: Int,
        val payloadIndex: Int,
        val targetIndices: List<Int>,
        val packed: PackedSwitchPayload?,
        val sparse: SparseSwitchPayload?,
    )

    private data class FillArrayPlan(
        val instructionIndex: Int,
        val shiftedRegister: Int,
        val payloadIndex: Int,
    )

    fun widen(impl: MethodImplementation, extra: Int, insertAt: Int = 0): MutableMethodImplementation? {
        if (extra <= 0) return null
        if (insertAt < 0 || insertAt > impl.registerCount) return null
        // 新寄存器插在 [insertAt, insertAt + extra)：低于该点的寄存器编号不变，
        // 高于该点的整体上移。insertAt=0 即旧行为（插在最低位）。
        fun map(register: Int): Int = if (register < insertAt) register else register + extra
        // 统一转成 builder 形态：跳转目标只在 BuilderInstruction 上有 `target`，
        // 直接传 ImmutableInstruction 会拿不到目标（第一版就栽在这里）。
        val src = if (impl is MutableMethodImplementation) impl else MutableMethodImplementation(impl)
        val out = MutableMethodImplementation(impl.registerCount + extra)
        val jumps = mutableListOf<Pair<Int, Int>>() // 新索引 → 目标旧索引

        // 跳转目标用**代码地址**换算索引，不依赖 label 对象——label 在 builder 转换后的
        // 绑定时机不稳定，实测拿不到（第一版和第二版都栽在这里）。
        val instructions = src.instructions.toList()
        // 跨越插入点的范围/宽值无法整体平移：invoke-range 会失去连续性，宽值的两半会被拆开。
        // 这类方法直接放弃扩容（调用方跳过），绝不产出半改写的 dex。
        if (insertAt > 0) {
            for (insn in instructions) {
                if (crossesInsertion(insn, insertAt)) return null
            }
        }
        val indexToAddress = IntArray(instructions.size)
        val addressToIndex = HashMap<Int, Int>(instructions.size * 2)
        var address = 0
        instructions.forEachIndexed { index, insn ->
            indexToAddress[index] = address
            addressToIndex[address] = index
            address += insn.codeUnits
        }
        fun targetIndexOf(index: Int, insn: Instruction): Int? {
            if (!isJump(insn)) return null
            val offset = (insn as OffsetInstruction).codeOffset
            return addressToIndex[indexToAddress[index] + offset]
        }

        // Switch has a multi-target payload rather than a normal branch. Rebuild it with
        // fresh labels so that payload element targets and the switch instruction itself
        // still point at the correct instruction after the register shift. We need the
        // payload instruction at the same index for a one-to-one instruction mapping.
        val switchByIndex = LinkedHashMap<Int, SwitchPlan>()
        val switchPayloadIndices = HashSet<Int>()
        for ((index, insn) in instructions.withIndex()) {
            if (!isSwitch(insn)) continue
            val codeOffset = (insn as Instruction31t).codeOffset
            var payloadIndex = addressToIndex[indexToAddress[index] + codeOffset] ?: return null
            // The switch can point at one or more padding NOPs before the payload.
            while (payloadIndex < instructions.size && instructions[payloadIndex].opcode == Opcode.NOP) {
                payloadIndex++
            }
            if (payloadIndex >= instructions.size) return null
            val payloadInsn = instructions[payloadIndex]
            val packed = payloadInsn as? PackedSwitchPayload
            val sparse = payloadInsn as? SparseSwitchPayload
            if ((insn.opcode == Opcode.PACKED_SWITCH && packed == null) ||
                (insn.opcode == Opcode.SPARSE_SWITCH && sparse == null)
            ) {
                return null
            }
            if (!switchPayloadIndices.add(payloadIndex)) return null

            val elements: List<SwitchElement> = packed?.switchElements ?: sparse!!.switchElements
            if (packed != null && elements.isNotEmpty()) {
                val startKey = elements.first().key
                elements.forEachIndexed { i, element ->
                    if (element.key != startKey + i) return null
                }
            }
            val targetIndices = ArrayList<Int>(elements.size)
            for (element in elements) {
                val targetAddress = indexToAddress[index] + element.offset
                val targetIndex = addressToIndex[targetAddress] ?: return null
                val targetInsn = instructions[targetIndex]
                // A jump table must not point into data.
                if (targetInsn is PackedSwitchPayload || targetInsn is SparseSwitchPayload ||
                    targetInsn is ArrayPayload
                ) {
                    return null
                }
                targetIndices += targetIndex
            }
            switchByIndex[index] = SwitchPlan(
                switchIndex = index,
                opcode = insn.opcode,
                shiftedRegister = map((insn as Instruction31t).registerA),
                payloadIndex = payloadIndex,
                targetIndices = targetIndices,
                packed = packed,
                sparse = sparse,
            )
        }

        // fill-array-data: its payload has no targets, but the array register and the
        // instruction→payload reference must both be rebuilt after the shift. Multiple
        // fill-array-data instructions may share one payload.
        val fillArrayByIndex = LinkedHashMap<Int, FillArrayPlan>()
        val arrayPayloadsByIndex = LinkedHashMap<Int, ArrayPayload>()
        for ((index, insn) in instructions.withIndex()) {
            if (insn.opcode != Opcode.FILL_ARRAY_DATA) continue
            val codeOffset = (insn as Instruction31t).codeOffset
            var payloadIndex = addressToIndex[indexToAddress[index] + codeOffset] ?: return null
            while (payloadIndex < instructions.size && instructions[payloadIndex].opcode == Opcode.NOP) {
                payloadIndex++
            }
            if (payloadIndex >= instructions.size) return null
            val payload = instructions[payloadIndex] as? ArrayPayload ?: return null
            arrayPayloadsByIndex[payloadIndex] = payload
            fillArrayByIndex[index] = FillArrayPlan(
                instructionIndex = index,
                shiftedRegister = map((insn as Instruction31t).registerA),
                payloadIndex = payloadIndex,
            )
        }
        for ((index, insn) in instructions.withIndex()) {
            if (insn is ArrayPayload && index !in arrayPayloadsByIndex) return null
        }

        src.instructions.forEachIndexed { index, insn ->
            when {
                index in switchByIndex || index in fillArrayByIndex ||
                    index in switchPayloadIndices || index in arrayPayloadsByIndex -> {
                    // Placeholder preserves the one-instruction-per-index mapping; pass 2
                    // replaces both the switch and its payload with final instructions.
                    out.addInstruction(BuilderInstruction10x(Opcode.NOP))
                    return@forEachIndexed
                }
                insn is PackedSwitchPayload || insn is SparseSwitchPayload -> {
                    // A stray payload cannot be relocated safely.
                    return null
                }
                insn is ArrayPayload -> return null
                insn.opcode == Opcode.FILL_ARRAY_DATA -> return null
                insn is OffsetInstruction -> {
                    if (!isJump(insn)) return null
                    val targetIndex = targetIndexOf(index, insn)
                    if (targetIndex == null) return null
                    out.addInstruction(BuilderInstruction10x(Opcode.NOP))
                    jumps += index to targetIndex
                }
                else -> {
                    val rebuilt = shift(insn, ::map)
                    if (rebuilt == null) {
                        // 无寄存器操作数的普通指令才可以原样复用；任何未知的寄存器格式都
                        // 必须让扩张失败，绝不能像旧实现那样静默保留旧寄存器编号。
                        if (hasRegisterOperands(insn)) return null
                        val passthrough = insn as? BuilderInstruction ?: return null
                        out.addInstruction(passthrough)
                    } else {
                        out.addInstruction(rebuilt)
                    }
                }
            }
        }

        // 第二遍：跳转目标此时可以按索引绑定。
        // 注意要用**原始指令**重建——第一遍这里放的是 NOP 占位，
        // 拿占位去 retarget 只会得到 null（第一版就栽在这里）。
        for ((index, targetIndex) in jumps) {
            val label = out.newLabelForIndex(targetIndex)
            val original = src.instructions.elementAt(index)
            out.replaceInstruction(index, retarget(original, ::map, label) ?: return null)
        }

        // Rebuild switch instructions and payloads with fresh labels. All target labels are
        // placed before any replacement so element offsets resolve against the final method.
        for (plan in switchByIndex.values) {
            val targetLabels: List<Label> = plan.targetIndices.map { out.newLabelForIndex(it) }
            val payloadLabel = out.newLabelForIndex(plan.payloadIndex)
            val replacementPayload: BuilderSwitchPayload = if (plan.packed != null) {
                val elements = plan.packed.switchElements
                val startKey = elements.firstOrNull()?.key ?: 0
                BuilderPackedSwitchPayload(startKey, targetLabels)
            } else {
                val elements = plan.sparse!!.switchElements
                BuilderSparseSwitchPayload(
                    elements.mapIndexed { i, element -> SwitchLabelElement(element.key, targetLabels[i]) },
                )
            }
            out.replaceInstruction(plan.payloadIndex, replacementPayload)
            out.replaceInstruction(
                plan.switchIndex,
                BuilderInstruction31t(plan.opcode, plan.shiftedRegister, payloadLabel),
            )
        }

        // Rebuild fill-array payloads and instructions with fresh labels.
        val arrayPayloadLabels = arrayPayloadsByIndex.keys.associateWith { out.newLabelForIndex(it) }
        for ((payloadIndex, payload) in arrayPayloadsByIndex) {
            out.replaceInstruction(
                payloadIndex,
                BuilderArrayPayload(payload.elementWidth, payload.arrayElements),
            )
        }
        for (plan in fillArrayByIndex.values) {
            val payloadLabel = arrayPayloadLabels[plan.payloadIndex] ?: return null
            out.replaceInstruction(
                plan.instructionIndex,
                BuilderInstruction31t(Opcode.FILL_ARRAY_DATA, plan.shiftedRegister, payloadLabel),
            )
        }

        // MMI may insert alignment NOPs or drop an unreferenced payload. The caller maps
        // original instructions by index, so require a strict one-to-one layout.
        val fixedCount = out.instructions.size
        if (fixedCount != instructions.size) return null
        // The shifted method has the same instruction sizes and order, so debug
        // addresses remain valid. Copy line numbers and local-variable debug items to
        // the corresponding new locations; otherwise widening silently loses retrace data.
        for (item in impl.debugItems) {
            val index = addressToIndex[item.codeAddress] ?: continue
            val location = out.instructions.getOrNull(index)?.location ?: continue
            when (item) {
                is LineNumber -> location.addLineNumber(item.lineNumber)
                is StartLocal -> location.addStartLocal(
                    map(item.register), item.nameReference, item.typeReference, item.signatureReference,
                )
                is EndLocal -> location.addEndLocal(map(item.register))
                is RestartLocal -> location.addRestartLocal(map(item.register))
                is PrologueEnd -> location.addPrologue()
                is EpilogueBegin -> location.addEpilogue()
                is SetSourceFile -> location.addSetSourceFile(item.sourceFileReference)
            }
        }
        return out
    }

    private fun hasRegisterOperands(insn: Instruction): Boolean =
        insn is OneRegisterInstruction || insn is TwoRegisterInstruction ||
            insn is ThreeRegisterInstruction || insn is FiveRegisterInstruction ||
            insn is RegisterRangeInstruction

    private fun isSwitch(insn: Instruction): Boolean =
        insn is Instruction31t && insn.opcode in setOf(Opcode.PACKED_SWITCH, Opcode.SPARSE_SWITCH)

    /** 只认代码跳转；`*switch` 的目标是 payload 而不是指令位置，不在其中。 */
    private fun isJump(insn: Instruction): Boolean =
        insn is OffsetInstruction && when (insn.opcode) {
            Opcode.GOTO, Opcode.GOTO_16, Opcode.GOTO_32,
            Opcode.IF_EQZ, Opcode.IF_NEZ, Opcode.IF_LTZ, Opcode.IF_GEZ, Opcode.IF_GTZ, Opcode.IF_LEZ,
            Opcode.IF_EQ, Opcode.IF_NE, Opcode.IF_LT, Opcode.IF_GE, Opcode.IF_GT, Opcode.IF_LE,
            -> true
            else -> false
        }

    /**
     * Rebuild one instruction with mapped registers. Returns null both for unsupported
     * formats and for register fields that no longer fit their encoding (4-bit operands
     * above v15): the caller must fail closed instead of emitting an invalid dex.
     */
    private fun shift(insn: Instruction, map: (Int) -> Int): BuilderInstruction? = try {
        when (insn) {
            is Instruction10x -> BuilderInstruction10x(insn.opcode)
            // 跳转类：先占位（NOP），第二遍再替换。
            is Instruction10t -> BuilderInstruction10x(Opcode.NOP)
            is Instruction20t -> BuilderInstruction10x(Opcode.NOP)
            is Instruction30t -> BuilderInstruction10x(Opcode.NOP)
            is Instruction21t -> BuilderInstruction10x(Opcode.NOP)
            is Instruction22t -> BuilderInstruction10x(Opcode.NOP)
            is Instruction31t -> BuilderInstruction10x(Opcode.NOP)
            is Instruction11n -> BuilderInstruction11n(insn.opcode, map(insn.registerA), insn.narrowLiteral)
            is Instruction11x -> BuilderInstruction11x(insn.opcode, map(insn.registerA))
            is Instruction12x -> BuilderInstruction12x(insn.opcode, map(insn.registerA), map(insn.registerB))
            is Instruction21c -> BuilderInstruction21c(insn.opcode, map(insn.registerA), insn.reference)
            is Instruction21s -> BuilderInstruction21s(insn.opcode, map(insn.registerA), insn.narrowLiteral)
            is Instruction21ih -> BuilderInstruction21ih(insn.opcode, map(insn.registerA), insn.narrowLiteral)
            is Instruction21lh -> BuilderInstruction21lh(insn.opcode, map(insn.registerA), insn.wideLiteral)
            is Instruction22b ->
                BuilderInstruction22b(insn.opcode, map(insn.registerA), map(insn.registerB), insn.narrowLiteral)
            is Instruction22c ->
                BuilderInstruction22c(insn.opcode, map(insn.registerA), map(insn.registerB), insn.reference)
            is Instruction22x -> BuilderInstruction22x(insn.opcode, map(insn.registerA), map(insn.registerB))
            is Instruction22s ->
                BuilderInstruction22s(insn.opcode, map(insn.registerA), map(insn.registerB), insn.narrowLiteral)
            is Instruction23x -> BuilderInstruction23x(
                insn.opcode, map(insn.registerA), map(insn.registerB), map(insn.registerC),
            )
            is Instruction31c -> BuilderInstruction31c(insn.opcode, map(insn.registerA), insn.reference)
            is Instruction31i -> BuilderInstruction31i(insn.opcode, map(insn.registerA), insn.wideLiteral.toInt())
            is Instruction32x -> BuilderInstruction32x(insn.opcode, map(insn.registerA), map(insn.registerB))
            is Instruction35c -> {
                val n = insn.registerCount
                fun reg(i: Int, raw: Int) = if (i < n) map(raw) else 0
                BuilderInstruction35c(
                    insn.opcode, n,
                    reg(0, insn.registerC), reg(1, insn.registerD), reg(2, insn.registerE),
                    reg(3, insn.registerF), reg(4, insn.registerG),
                    insn.reference,
                )
            }
            is Instruction45cc -> {
                val n = insn.registerCount
                fun reg(i: Int, raw: Int) = if (i < n) map(raw) else 0
                BuilderInstruction45cc(
                    insn.opcode, n,
                    reg(0, insn.registerC), reg(1, insn.registerD), reg(2, insn.registerE),
                    reg(3, insn.registerF), reg(4, insn.registerG),
                    insn.reference, insn.reference2,
                )
            }
            is Instruction4rcc ->
                BuilderInstruction4rcc(
                    insn.opcode, map(insn.startRegister), insn.registerCount,
                    insn.reference, insn.reference2,
                )
            is Instruction3rc ->
                BuilderInstruction3rc(insn.opcode, map(insn.startRegister), insn.registerCount, insn.reference)
            is Instruction51l -> BuilderInstruction51l(insn.opcode, map(insn.registerA), insn.wideLiteral)
            else -> null
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun retarget(
        insn: Instruction,
        map: (Int) -> Int,
        label: org.jf.dexlib2.builder.Label,
    ): BuilderInstruction? = try {
        when (insn) {
            is Instruction10t -> BuilderInstruction10t(insn.opcode, label)
            is Instruction20t -> BuilderInstruction20t(insn.opcode, label)
            is Instruction30t -> BuilderInstruction30t(insn.opcode, label)
            is Instruction21t -> BuilderInstruction21t(insn.opcode, map(insn.registerA), label)
            is Instruction22t -> BuilderInstruction22t(insn.opcode, map(insn.registerA), map(insn.registerB), label)
            is Instruction31t -> BuilderInstruction31t(insn.opcode, map(insn.registerA), label)
            else -> null
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    /**
     * A register range must stay contiguous and a wide value's two halves must not be split
     * by the insertion point. Both would silently change semantics if only the low register
     * were shifted.
     */
    private fun crossesInsertion(insn: Instruction, insertAt: Int): Boolean {
        if (insn is RegisterRangeInstruction) {
            val start = insn.startRegister
            val end = start + insn.registerCount
            if (start < insertAt && end > insertAt) return true
        }
        val wide = insn.opcode.setsWideRegister() ||
            insn.opcode.name.contains("-wide") ||
            insn.opcode.name.contains("long") ||
            insn.opcode.name.contains("double")
        if (!wide) return false
        return registerOperands(insn).any { it == insertAt - 1 }
    }

    private fun registerOperands(instruction: Instruction): List<Int> = when (instruction) {
        is FiveRegisterInstruction -> {
            val registers = intArrayOf(
                instruction.registerC, instruction.registerD, instruction.registerE,
                instruction.registerF, instruction.registerG,
            )
            registers.take(instruction.registerCount)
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
