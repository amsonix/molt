package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.OffsetInstruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction
import org.jf.dexlib2.iface.instruction.SwitchPayload
import org.jf.dexlib2.iface.instruction.ThreeRegisterInstruction
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction
import java.util.BitSet

/**
 * Register liveness for a DEX method, used to pick a scratch register that is dead at a
 * rewrite site.
 *
 * The dataflow is deliberately conservative:
 *  - every operand read also marks the next register live (a wide value's high half may not
 *    appear explicitly in the instruction);
 *  - only a wide destination kills its high half, so a narrow write never hides a live half;
 *  - exception-handler entries are successors of every instruction in the try range.
 *
 * Over-approximating liveness can only lose scratch-register opportunities; it can never make
 * a live register look dead. Payload pseudo-instructions are data, not code.
 */
internal object DexRegisterLiveness {

    class Analysis internal constructor(
        private val liveOutSets: Array<BitSet>,
        val registerCount: Int,
    ) {
        fun liveOut(index: Int): BitSet? = liveOutSets.getOrNull(index)

        /**
         * Lowest register that is not live after [index], excluding [excluded] and every
         * register at or above [limit]. Returns null when no such register exists.
         */
        fun findDeadRegister(index: Int, excluded: Set<Int>, limit: Int = registerCount - 1): Int? {
            val live = liveOut(index) ?: return null
            for (register in 0..minOf(limit, registerCount - 1)) {
                if (register in excluded) continue
                if (!live[register]) return register
            }
            return null
        }
    }

    fun analyze(impl: MutableMethodImplementation): Analysis? {
        val instructions = impl.instructions
        val count = instructions.size
        val registerCount = impl.registerCount
        if (count == 0 || registerCount <= 0) return null

        // Address-based target resolution mirrors the flattener: branch offsets and switch
        // element offsets are code-unit deltas, independent of label bookkeeping.
        val indexToAddress = IntArray(count)
        val addressToIndex = HashMap<Int, Int>(count * 2)
        var address = 0
        instructions.forEachIndexed { index, instruction ->
            indexToAddress[index] = address
            addressToIndex[address] = index
            address += instruction.codeUnits
        }

        fun isPayload(instruction: Instruction): Boolean =
            instruction is org.jf.dexlib2.iface.instruction.formats.PackedSwitchPayload ||
                instruction is org.jf.dexlib2.iface.instruction.formats.SparseSwitchPayload ||
                instruction is org.jf.dexlib2.iface.instruction.formats.ArrayPayload

        val successors = Array(count) { IntArray(0) }
        for (index in 0 until count) {
            val instruction = instructions[index]
            if (isPayload(instruction)) continue
            val base = indexToAddress[index]
            val targets = LinkedHashSet<Int>()
            when (instruction.opcode) {
                Opcode.GOTO, Opcode.GOTO_16, Opcode.GOTO_32 -> {
                    targets += addressToIndex[base + (instruction as OffsetInstruction).codeOffset]
                        ?: return null
                }
                Opcode.PACKED_SWITCH, Opcode.SPARSE_SWITCH -> {
                    var payloadIndex = addressToIndex[base + (instruction as OffsetInstruction).codeOffset]
                        ?: return null
                    while (payloadIndex < count && instructions[payloadIndex].opcode == Opcode.NOP) {
                        payloadIndex++
                    }
                    val payload = instructions.getOrNull(payloadIndex) as? SwitchPayload ?: return null
                    for (element in payload.switchElements) {
                        targets += addressToIndex[base + element.offset] ?: return null
                    }
                }
                Opcode.FILL_ARRAY_DATA -> Unit
                else -> {
                    if (instruction.opcode.name.startsWith("if-")) {
                        targets += addressToIndex[base + (instruction as OffsetInstruction).codeOffset]
                            ?: return null
                    }
                    if (instruction.opcode.canContinue() && index + 1 < count) targets += index + 1
                }
            }
            // Data pseudo-instructions are never executable: falling into one means the
            // method layout is malformed, and liveness must not silently stop there.
            if (targets.any { it !in 0 until count || isPayload(instructions[it]) }) return null
            successors[index] = targets.toIntArray()
        }

        // Exception edges: every instruction inside a try range can jump to each handler.
        for (block in impl.tryBlocks) {
            val start = addressToIndex[block.start.codeAddress] ?: return null
            val end = addressToIndex[block.end.codeAddress] ?: count
            val handlers = block.exceptionHandlers.map {
                addressToIndex[it.handler.codeAddress] ?: return null
            }
            if (handlers.isEmpty()) continue
            for (index in start until end.coerceAtMost(count)) {
                successors[index] = (successors[index].toList() + handlers).distinct().toIntArray()
            }
        }

        val use = Array(count) { BitSet(registerCount) }
        val def = Array(count) { BitSet(registerCount) }
        for (index in 0 until count) {
            val instruction = instructions[index]
            if (isPayload(instruction)) continue
            val destination = destinationOf(instruction)
            val reads = registerOperands(instruction).toMutableList()
            if (destination != null) {
                reads.remove(destination)
                // Do not drop destination+1: for wide instructions such as int-to-long it can
                // also be an explicit source operand. Over-approximating reads is safe here
                // (it can only lose a scratch opportunity); under-approximating is not.
            }
            val name = instruction.opcode.name
            if (instruction.opcode == Opcode.CHECK_CAST || name.endsWith("/2addr")) {
                (instruction as? OneRegisterInstruction)?.let { reads += it.registerA }
            }
            for (register in reads) {
                markPair(use[index], register, registerCount)
            }
            if (destination != null) {
                def[index].set(destination)
                if (instruction.opcode.setsWideRegister()) def[index].set(destination + 1)
            }
        }

        val liveIn = Array(count) { BitSet(registerCount) }
        val liveOut = Array(count) { BitSet(registerCount) }
        var changed = true
        while (changed) {
            changed = false
            for (index in count - 1 downTo 0) {
                val out = BitSet(registerCount)
                for (target in successors[index]) {
                    if (target !in 0 until count) return null
                    out.or(liveIn[target])
                }
                val input = out.clone() as BitSet
                input.andNot(def[index])
                input.or(use[index])
                if (out != liveOut[index] || input != liveIn[index]) {
                    liveOut[index] = out
                    liveIn[index] = input
                    changed = true
                }
            }
        }
        return Analysis(liveOut, registerCount)
    }

    private fun markPair(set: BitSet, register: Int, registerCount: Int) {
        if (register in 0 until registerCount) set.set(register)
        if (register + 1 in 0 until registerCount) set.set(register + 1)
    }

    private fun destinationOf(instruction: Instruction): Int? {
        if (!instruction.opcode.setsRegister()) return null
        return when (instruction) {
            is OneRegisterInstruction -> instruction.registerA
            is TwoRegisterInstruction -> instruction.registerA
            is ThreeRegisterInstruction -> instruction.registerA
            else -> null
        }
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
