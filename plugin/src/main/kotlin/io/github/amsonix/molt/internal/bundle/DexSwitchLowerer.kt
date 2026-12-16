package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.BuilderInstruction
import org.jf.dexlib2.builder.BuilderSwitchPayload
import org.jf.dexlib2.builder.Label
import org.jf.dexlib2.builder.MethodLocation
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.builder.instruction.BuilderInstruction10x
import org.jf.dexlib2.builder.instruction.BuilderInstruction11n
import org.jf.dexlib2.builder.instruction.BuilderInstruction21s
import org.jf.dexlib2.builder.instruction.BuilderInstruction22t
import org.jf.dexlib2.builder.instruction.BuilderInstruction22x
import org.jf.dexlib2.builder.instruction.BuilderInstruction31i
import org.jf.dexlib2.builder.instruction.BuilderInstruction31t
import org.jf.dexlib2.iface.MethodImplementation

/**
 * Lower switch instructions to ordinary `if-eq` chains.
 *
 * This is used only for methods that have no ordinary GOTO/conditional branch (the
 * switch-only bucket): after lowering there is a normal branch CFG that the existing
 * dispatcher/type verifier can handle. The caller must widen by 4 first so that v0/v1
 * are free: v0 holds a copy of the selector for the whole chain and v1 holds the key
 * constant; v2/v3 remain free for the flattening dispatcher. A copy is required because
 * `if-eq` has only 4-bit register operands while a switch selector may live above v15.
 *
 * The switch payloads are removed, switch target labels are reused by the generated
 * `if-eq` instructions, and labels attached to the switch itself stay on the first
 * generated instruction. Original try blocks survive because MMI keeps labels stable.
 */
internal object DexSwitchLowerer {
    private data class SwitchPlan(
        val switchLocation: MethodLocation,
        val selectorRegister: Int,
        val elements: List<Pair<Int, Label>>,
        val payloadLocation: MethodLocation,
    )

    private val SWITCH_OPCODES = setOf(Opcode.PACKED_SWITCH, Opcode.SPARSE_SWITCH)

    fun lower(
        impl: MethodImplementation,
        selectorTemp: Int = 0,
        keyTemp: Int = 1,
    ): MutableMethodImplementation? {
        val mmi = MutableMethodImplementation(impl)
        val snapshot = mmi.instructions
        val plans = ArrayList<SwitchPlan>()

        for (insn in snapshot) {
            if (insn.opcode !in SWITCH_OPCODES) continue
            val switchInsn = insn as? BuilderInstruction31t ?: return null
            val switchLocation = insn.location
            val payloadRefLocation = switchInsn.target.location
            var payloadIndex = payloadRefLocation.index
            while (payloadIndex < snapshot.size && snapshot[payloadIndex].opcode == Opcode.NOP) {
                payloadIndex++
            }
            if (payloadIndex >= snapshot.size) return null
            val payloadInsn = snapshot[payloadIndex]
            val payload = payloadInsn as? BuilderSwitchPayload ?: return null
            val elements = payload.switchElements.map { it.key to it.target }
            plans += SwitchPlan(
                switchLocation = switchLocation,
                selectorRegister = switchInsn.registerA,
                elements = elements,
                payloadLocation = payloadInsn.location,
            )
        }

        if (plans.isEmpty()) return null

        // Remove payloads once, highest index first. Switch locations keep tracking their
        // instructions through MMI's index/address fixups.
        for (payloadLocation in plans.map { it.payloadLocation }.distinct().sortedByDescending { it.index }) {
            mmi.removeInstruction(payloadLocation.index)
        }

        // Lower switches from the end so insertions do not invalidate earlier locations.
        for (plan in plans.sortedByDescending { it.switchLocation.index }) {
            val chain = ArrayList<BuilderInstruction>()
            if (plan.elements.isEmpty()) {
                chain += BuilderInstruction10x(Opcode.NOP)
            } else {
                chain += BuilderInstruction22x(Opcode.MOVE_FROM16, selectorTemp, plan.selectorRegister)
                for ((key, target) in plan.elements) {
                    chain += constInstruction(keyTemp, key)
                    chain += BuilderInstruction22t(Opcode.IF_EQ, selectorTemp, keyTemp, target)
                }
            }
            val index = plan.switchLocation.index
            mmi.replaceInstruction(index, chain[0])
            for (i in 1 until chain.size) {
                mmi.addInstruction(index + i, chain[i])
            }
        }

        // Force fixInstructions; any malformed layout/offset must fail the whole lowering.
        return try {
            mmi.instructions
            mmi
        } catch (_: Throwable) {
            null
        }
    }

    private fun constInstruction(register: Int, value: Int): BuilderInstruction = when {
        value in -8..7 -> BuilderInstruction11n(Opcode.CONST_4, register, value)
        value in Short.MIN_VALUE..Short.MAX_VALUE -> BuilderInstruction21s(Opcode.CONST_16, register, value)
        else -> BuilderInstruction31i(Opcode.CONST, register, value)
    }
}
