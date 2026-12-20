package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.analysis.AnalyzedInstruction
import org.jf.dexlib2.analysis.ArrayProto
import org.jf.dexlib2.analysis.ClassPath
import org.jf.dexlib2.analysis.MethodAnalyzer
import org.jf.dexlib2.analysis.RegisterType
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.NarrowLiteralInstruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction
import org.jf.dexlib2.iface.instruction.ThreeRegisterInstruction
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction
import org.jf.dexlib2.iface.reference.FieldReference
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.iface.reference.TypeReference
import org.jf.dexlib2.util.MethodUtil

/**
 * Family-level forward type analysis, the first slice of the precise type model in
 * `docs/design/DEX-FLATTEN.md` §2.5.
 *
 * The existing verifier compares dexlib2's inferred types per instruction. dexlib2 is
 * coarser than ART in one place that matters after flattening: it types 32-bit float
 * field/array reads as INTEGER. This analysis propagates a family bitset per register,
 * correcting those reads to FLOAT and keeping the correction through moves and merges.
 * A read is reported when more than one family can reach it.
 *
 * It is deliberately a may-analysis: merges union families, a read of an undefined
 * register is reported, and a wide pair must be exactly (wide-lo, wide-hi). That only
 * over-approximates conflicts, never hides one. It is not yet wired into admission: the
 * design requires all-class ART verification before any conservative guard is relaxed.
 */
internal object DexFamilyAnalysis {

    const val INT: Int = 1
    const val FLOAT: Int = 2
    const val WIDE_LO: Int = 4
    const val WIDE_HI: Int = 8
    const val REF: Int = 16

    /** Constant-propagation bottom: nothing known yet. */
    const val CONST_UNKNOWN: Long = Long.MIN_VALUE

    /** Not a precise constant (several values, or a non-constant definition). */
    const val CONST_NON: Long = Long.MIN_VALUE + 1

    /** Some constant, but its value is no longer known (ART keeps a constant kind). */
    const val CONST_ANY: Long = Long.MIN_VALUE + 2

    data class Result(
        val conflicts: List<String>,
        private val constants: Array<LongArray> = emptyArray(),
    ) {
        val safe: Boolean get() = conflicts.isEmpty()

        /** ART-visible constant at [index] for [register], or [CONST_UNKNOWN]/[CONST_NON]. */
        fun constantAt(index: Int, register: Int): Long =
            constants.getOrNull(index)?.getOrNull(register) ?: CONST_UNKNOWN
    }

    fun analyze(method: Method, analyzer: MethodAnalyzer, classPath: ClassPath? = null): Result {
        val impl = method.implementation ?: return Result(listOf("no-implementation"))
        val registerCount = impl.registerCount
        val instructions = impl.instructions.toList()
        if (instructions.isEmpty()) return Result(emptyList())
        val byIndex = arrayOfNulls<AnalyzedInstruction>(instructions.size)
        for (analyzed in analyzer.analyzedInstructions) {
            val index = analyzed.instructionIndex
            if (index in byIndex.indices) byIndex[index] = analyzed
        }
        if (byIndex.any { it == null }) return Result(listOf("incomplete-analysis"))

        val state = Array(instructions.size) { IntArray(registerCount) }
        state[0] = parameterFamilies(method, registerCount)

        val worklist = ArrayDeque<Int>()
        val queued = BooleanArray(instructions.size)
        val processed = BooleanArray(instructions.size)
        worklist.addLast(0)
        queued[0] = true
        while (worklist.isNotEmpty()) {
            val index = worklist.removeFirst()
            queued[index] = false
            val analyzed = byIndex[index] ?: continue
            val firstVisit = !processed[index]
            processed[index] = true
            val out = transfer(analyzed, state[index], instructions, byIndex, registerCount)
            for (successor in analyzed.successors) {
                val target = successor.instructionIndex
                if (target !in instructions.indices) continue
                // An all-bottom state never "changes", but its transfer may still produce
                // a non-bottom result (for example NEW_INSTANCE), so visit each node once.
                if ((mergeInto(state[target], out) || firstVisit) && !queued[target]) {
                    queued[target] = true
                    worklist.addLast(target)
                }
            }
        }

        // Reference slice: which concrete reference types can reach each instruction.
        // A merged reference whose common superclass no longer satisfies the invoked
        // method's receiver type is the VerifyError class that dexlib2 cannot see once
        // the descriptor is lost at a merge.
        val references = Array(instructions.size) {
            Array<MutableSet<String>>(registerCount) { linkedSetOf() }
        }
        seedParameterReferences(method, references[0], registerCount)
        val referenceWorklist = ArrayDeque<Int>()
        val referenceQueued = BooleanArray(instructions.size)
        val referenceProcessed = BooleanArray(instructions.size)
        referenceWorklist.addLast(0)
        referenceQueued[0] = true
        while (referenceWorklist.isNotEmpty()) {
            val index = referenceWorklist.removeFirst()
            referenceQueued[index] = false
            val analyzed = byIndex[index] ?: continue
            val firstVisit = !referenceProcessed[index]
            referenceProcessed[index] = true
            val out = transferReferences(analyzed, references[index], instructions, registerCount)
            for (successor in analyzed.successors) {
                val target = successor.instructionIndex
                if (target !in instructions.indices) continue
                if ((mergeReferences(references[target], out) || firstVisit) && !referenceQueued[target]) {
                    referenceQueued[target] = true
                    referenceWorklist.addLast(target)
                }
            }
        }

        // Constant slice: ART tracks precise constants per register. Merging two different
        // constants (or a constant with a non-constant) yields a plain integer, which is
        // what a precise constant-precision guard needs to distinguish.
        val constants = Array(instructions.size) { LongArray(registerCount) { CONST_UNKNOWN } }
        val parameterStart = (registerCount - MethodUtil.getParameterRegisterCount(method)).coerceAtLeast(0)
        for (register in parameterStart until registerCount) constants[0][register] = CONST_NON
        val constantWorklist = ArrayDeque<Int>()
        val constantQueued = BooleanArray(instructions.size)
        val constantProcessed = BooleanArray(instructions.size)
        constantWorklist.addLast(0)
        constantQueued[0] = true
        while (constantWorklist.isNotEmpty()) {
            val index = constantWorklist.removeFirst()
            constantQueued[index] = false
            val analyzed = byIndex[index] ?: continue
            val firstVisit = !constantProcessed[index]
            constantProcessed[index] = true
            val out = transferConstants(analyzed, constants[index], registerCount)
            for (successor in analyzed.successors) {
                val target = successor.instructionIndex
                if (target !in instructions.indices) continue
                if ((mergeConstants(constants[target], out) || firstVisit) && !constantQueued[target]) {
                    constantQueued[target] = true
                    constantWorklist.addLast(target)
                }
            }
        }

        val conflicts = linkedSetOf<String>()
        for (index in instructions.indices) {
            val analyzed = byIndex[index] ?: continue
            val input = state[index]
            for (register in readRegisters(analyzed, registerCount)) {
                val mask = input[register]
                if (mask == 0) {
                    conflicts += "unknown@$index:v$register"
                } else if (Integer.bitCount(mask) > 1) {
                    conflicts += "family-mix@$index:v$register:${familyName(mask)}"
                }
                val category = analyzed.getPreInstructionRegisterType(register).category
                if (category == RegisterType.LONG_LO || category == RegisterType.DOUBLE_LO) {
                    val high = if (register + 1 < registerCount) input[register + 1] else 0
                    if (mask != WIDE_LO || high != WIDE_HI) {
                        conflicts += "wide-mix@$index:v$register"
                    }
                }
            }
            checkReceiver(classPath, analyzed.instruction, references[index], conflicts, index)
        }
        return Result(conflicts.toList(), constants)
    }

    private fun parameterFamilies(method: Method, registerCount: Int): IntArray {
        val entry = IntArray(registerCount)
        // Parameters live at the top of the register file.
        var slot = (registerCount - MethodUtil.getParameterRegisterCount(method)).coerceAtLeast(0)
        if (method.accessFlags and AccessFlags.STATIC.value == 0) {
            if (slot < registerCount) entry[slot++] = REF
        }
        for (parameter in method.parameters) {
            when {
                parameter.type == "F" -> if (slot < registerCount) entry[slot++] = FLOAT
                parameter.type == "J" || parameter.type == "D" -> {
                    if (slot < registerCount) entry[slot++] = WIDE_LO
                    if (slot < registerCount) entry[slot++] = WIDE_HI
                }
                parameter.type.startsWith("L") || parameter.type.startsWith("[") ->
                    if (slot < registerCount) entry[slot++] = REF
                else -> if (slot < registerCount) entry[slot++] = INT
            }
        }
        return entry
    }

    private fun transfer(
        analyzed: AnalyzedInstruction,
        input: IntArray,
        instructions: List<Instruction>,
        byIndex: Array<AnalyzedInstruction?>,
        registerCount: Int,
    ): IntArray {
        val instruction = analyzed.instruction
        val out = input.copyOf()
        val destination = destinationOf(instruction) ?: return out
        if (destination !in 0 until registerCount) return out
        val opcode = instruction.opcode
        when {
            opcode == Opcode.MOVE || opcode == Opcode.MOVE_FROM16 || opcode == Opcode.MOVE_16 -> {
                val source = (instruction as TwoRegisterInstruction).registerB
                out[destination] = if (source in 0 until registerCount) input[source] else 0
            }
            opcode.name.startsWith("move-object") -> out[destination] = REF
            opcode.name.startsWith("move-wide") -> setWide(out, destination, registerCount)
            opcode == Opcode.MOVE_RESULT -> {
                val returnType = invokeReturnType(analyzed.instructionIndex, instructions)
                when {
                    returnType == null -> out[destination] = INT or FLOAT or REF or WIDE_LO or WIDE_HI
                    returnType == "F" -> out[destination] = FLOAT
                    returnType == "J" || returnType == "D" -> setWide(out, destination, registerCount)
                    returnType.startsWith("L") || returnType.startsWith("[") -> out[destination] = REF
                    else -> out[destination] = INT
                }
            }
            opcode == Opcode.MOVE_RESULT_WIDE -> setWide(out, destination, registerCount)
            opcode == Opcode.MOVE_RESULT_OBJECT -> out[destination] = REF
            else -> {
                val category = analyzed.getPostInstructionRegisterType(destination).category
                val family = when {
                    isFloatStorageRead(instruction, analyzed) -> FLOAT
                    category == RegisterType.FLOAT -> FLOAT
                    category == RegisterType.LONG_LO || category == RegisterType.DOUBLE_LO -> WIDE_LO
                    category == RegisterType.LONG_HI || category == RegisterType.DOUBLE_HI -> WIDE_HI
                    category == RegisterType.REFERENCE ||
                        category == RegisterType.UNINIT_REF ||
                        category == RegisterType.UNINIT_THIS -> REF
                    category == RegisterType.CONFLICTED -> INT or FLOAT or REF or WIDE_LO or WIDE_HI
                    else -> INT
                }
                if (family == WIDE_LO) {
                    setWide(out, destination, registerCount)
                } else {
                    out[destination] = family
                }
            }
        }
        return out
    }

    private fun setWide(out: IntArray, destination: Int, registerCount: Int) {
        out[destination] = WIDE_LO
        if (destination + 1 < registerCount) out[destination + 1] = WIDE_HI
    }

    /**
     * dexlib2 types a 32-bit read from a float field or a float array as INTEGER; ART uses
     * the declared type. Wide fields already produce LONG_LO/DOUBLE_LO, so only F matters.
     */
    private fun isFloatStorageRead(instruction: Instruction, analyzed: AnalyzedInstruction): Boolean {
        val name = instruction.opcode.name
        if (instruction is ReferenceInstruction) {
            val reference = instruction.reference
            if (reference is FieldReference && reference.type == "F" &&
                (name.startsWith("iget") || name.startsWith("sget"))
            ) {
                return true
            }
        }
        if (instruction.opcode == Opcode.AGET) {
            val arrayRegister = (instruction as ThreeRegisterInstruction).registerB
            val arrayType = analyzed.getPreInstructionRegisterType(arrayRegister).type
            if (arrayType is ArrayProto && arrayType.immediateElementType == "F") return true
        }
        return false
    }

    /** Return type of the invoke that a plain move-result consumes, or null if unclear. */
    private fun invokeReturnType(index: Int, instructions: List<Instruction>): String? {
        var previous = index - 1
        while (previous >= 0 && isPayload(instructions[previous])) previous--
        val invoke = instructions.getOrNull(previous) ?: return null
        if (!invoke.opcode.name.startsWith("invoke-")) return null
        val reference = (invoke as? ReferenceInstruction)?.reference as? MethodReference ?: return null
        return reference.returnType
    }

    private fun isPayload(instruction: Instruction): Boolean =
        instruction.opcode.name.endsWith("_PAYLOAD") || instruction.opcode == Opcode.ARRAY_PAYLOAD

    private fun mergeInto(target: IntArray, source: IntArray): Boolean {
        var changed = false
        for (register in target.indices) {
            val merged = target[register] or source[register]
            if (merged != target[register]) {
                target[register] = merged
                changed = true
            }
        }
        return changed
    }

    private fun familyName(mask: Int): String = buildList {
        if (mask and INT != 0) add("int")
        if (mask and FLOAT != 0) add("float")
        if (mask and WIDE_LO != 0) add("wide-lo")
        if (mask and WIDE_HI != 0) add("wide-hi")
        if (mask and REF != 0) add("ref")
    }.joinToString("|")

    private fun destinationOf(instruction: Instruction): Int? {
        if (!instruction.opcode.setsRegister()) return null
        return when (instruction) {
            is OneRegisterInstruction -> instruction.registerA
            is TwoRegisterInstruction -> instruction.registerA
            is ThreeRegisterInstruction -> instruction.registerA
            else -> null
        }
    }

    /** Registers actually read; the destination of /2addr and check-cast is also a source. */
    private fun readRegisters(analyzed: AnalyzedInstruction, registerCount: Int): Set<Int> {
        val instruction = analyzed.instruction
        val operands = registerOperands(instruction).toMutableList()
        val destination = destinationOf(instruction)
        if (destination != null) {
            operands.remove(destination)
            if (instruction.opcode.setsWideRegister()) operands.remove(destination + 1)
        }
        val name = instruction.opcode.name
        if (instruction.opcode == Opcode.CHECK_CAST || name.endsWith("/2addr")) {
            (instruction as? OneRegisterInstruction)?.let { operands += it.registerA }
        }
        return operands.filter { it in 0 until registerCount }.toSet()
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

    private fun seedParameterReferences(
        method: Method,
        entry: Array<MutableSet<String>>,
        registerCount: Int,
    ) {
        var slot = (registerCount - MethodUtil.getParameterRegisterCount(method)).coerceAtLeast(0)
        if (method.accessFlags and AccessFlags.STATIC.value == 0) {
            if (slot < registerCount) entry[slot++].add(method.definingClass)
        }
        for (parameter in method.parameters) {
            val type = parameter.type
            if ((type.startsWith("L") || type.startsWith("[")) && slot < registerCount) {
                entry[slot].add(type)
            }
            slot += if (type == "J" || type == "D") 2 else 1
        }
    }

    /** Kill-then-generate reference descriptors for one instruction. */
    private fun transferReferences(
        analyzed: AnalyzedInstruction,
        input: Array<MutableSet<String>>,
        instructions: List<Instruction>,
        registerCount: Int,
    ): Array<MutableSet<String>> {
        val out = Array<MutableSet<String>>(registerCount) { LinkedHashSet(input[it]) }
        val instruction = analyzed.instruction
        val destination = destinationOf(instruction) ?: return out
        if (destination !in 0 until registerCount) return out
        out[destination] = linkedSetOf()
        if (instruction.opcode.setsWideRegister() && destination + 1 < registerCount) {
            out[destination + 1] = linkedSetOf()
        }
        val produced: Set<String>? = when {
            instruction.opcode.name.startsWith("move-object") ->
                (instruction as? TwoRegisterInstruction)?.let { input.getOrNull(it.registerB) }
            instruction.opcode == Opcode.CHECK_CAST ->
                setOf(((instruction as ReferenceInstruction).reference as TypeReference).type)
            instruction.opcode == Opcode.NEW_INSTANCE ->
                setOf(((instruction as ReferenceInstruction).reference as TypeReference).type)
            instruction.opcode == Opcode.CONST_STRING -> setOf("Ljava/lang/String;")
            instruction.opcode == Opcode.CONST_CLASS -> setOf("Ljava/lang/Class;")
            instruction.opcode.name.startsWith("iget-object") ||
                instruction.opcode.name.startsWith("sget-object") ->
                ((instruction as? ReferenceInstruction)?.reference as? FieldReference)
                    ?.type?.let(::setOf)
            instruction.opcode == Opcode.NEW_ARRAY ->
                ((instruction as? ReferenceInstruction)?.reference as? TypeReference)
                    ?.let { setOf("[${it.type}") }
            instruction.opcode == Opcode.AGET_OBJECT -> arrayElementType(analyzed, instruction)
            instruction.opcode == Opcode.MOVE_RESULT_OBJECT ->
                invokeReturnType(analyzed.instructionIndex, instructions)?.let(::setOf)
            // The caught type is only known from the try/catch entry; dexlib2 reports a
            // generic reference. Recording Throwable here would falsely reject handlers
            // that call methods on a more specific exception type.
            instruction.opcode == Opcode.MOVE_EXCEPTION -> null
            else -> analyzed.getPostInstructionRegisterType(destination).type?.type?.let(::setOf)
        }
        if (produced != null) out[destination] = LinkedHashSet(produced)
        return out
    }

    private fun arrayElementType(analyzed: AnalyzedInstruction, instruction: Instruction): Set<String>? {
        val arrayRegister = (instruction as? ThreeRegisterInstruction)?.registerB ?: return null
        val proto = analyzed.getPreInstructionRegisterType(arrayRegister).type as? ArrayProto ?: return null
        return try {
            // Drop one dimension from the array descriptor to get the component type.
            setOf(proto.type.substring(1))
        } catch (_: Throwable) {
            null
        }
    }

    private fun mergeReferences(
        target: Array<MutableSet<String>>,
        source: Array<MutableSet<String>>,
    ): Boolean {
        var changed = false
        for (register in target.indices) {
            if (target[register].addAll(source[register])) changed = true
        }
        return changed
    }

    /**
     * The receiver of invoke-* must satisfy the invoked method's class after ART merges
     * the reaching reference types. Report only when a possible type is provably
     * unrelated; arrays, interfaces and unresolved classes stay conservative.
     */
    private fun checkReceiver(
        classPath: ClassPath?,
        instruction: Instruction,
        references: Array<MutableSet<String>>,
        conflicts: MutableSet<String>,
        index: Int,
    ) {
        if (classPath == null) return
        val name = instruction.opcode.name
        if (!name.startsWith("invoke-") || name.startsWith("invoke-static") ||
            name.startsWith("invoke-custom")
        ) {
            return
        }
        val receiver = registerOperands(instruction).firstOrNull() ?: return
        val required = ((instruction as? ReferenceInstruction)?.reference as? MethodReference)
            ?.definingClass ?: return
        val possible = references.getOrNull(receiver) ?: return
        if (possible.isEmpty()) return
        if (possible.any { isAssignable(it, required, classPath) == false }) {
            conflicts += "reference-receiver@$index:v$receiver:${possible.joinToString(",")}"
        }
    }

    /** true/false when provable, null when arrays, interfaces or missing classes make it unclear. */
    private fun isAssignable(from: String, to: String, classPath: ClassPath): Boolean? {
        if (from == to || to == "Ljava/lang/Object;") return true
        if (from.startsWith("[") || to.startsWith("[")) return null
        return try {
            if (classPath.getClassDef(to).accessFlags and AccessFlags.INTERFACE.value != 0) return null
            var current: String? = from
            val seen = HashSet<String>()
            var result = false
            // Object is the root: if the walk reaches it, no further superclass can match.
            while (current != null && current != "Ljava/lang/Object;" && seen.add(current)) {
                if (current == to) {
                    result = true
                    break
                }
                val definition = classPath.getClassDef(current)
                if (definition.interfaces.any { it == to }) {
                    result = true
                    break
                }
                current = definition.superclass
            }
            result
        } catch (_: Throwable) {
            null
        }
    }

    private fun transferConstants(
        analyzed: AnalyzedInstruction,
        input: LongArray,
        registerCount: Int,
    ): LongArray {
        val instruction = analyzed.instruction
        val out = input.copyOf()
        val destination = destinationOf(instruction) ?: return out
        if (destination !in 0 until registerCount) return out
        val opcode = instruction.opcode
        val constant: Long = when {
            opcode == Opcode.MOVE || opcode == Opcode.MOVE_FROM16 || opcode == Opcode.MOVE_16 -> {
                val source = (instruction as TwoRegisterInstruction).registerB
                if (source in 0 until registerCount) input[source] else CONST_NON
            }
            opcode == Opcode.CONST_4 || opcode == Opcode.CONST_16 || opcode == Opcode.CONST_HIGH16 ->
                (instruction as NarrowLiteralInstruction).narrowLiteral.toLong()
            opcode == Opcode.CONST ->
                (instruction as org.jf.dexlib2.iface.instruction.formats.Instruction31i).wideLiteral
            else -> CONST_NON
        }
        out[destination] = constant
        if (opcode.setsWideRegister() && destination + 1 < registerCount) {
            out[destination + 1] = CONST_NON
        }
        return out
    }

    private fun mergeConstants(target: LongArray, source: LongArray): Boolean {
        var changed = false
        for (register in target.indices) {
            val merged = mergeConstant(target[register], source[register])
            if (merged != target[register]) {
                target[register] = merged
                changed = true
            }
        }
        return changed
    }

    /** bottom < constant < non-constant; two different constants merge to non-constant. */
    private fun mergeConstant(first: Long, second: Long): Long = when {
        first == second -> first
        first == CONST_UNKNOWN -> second
        second == CONST_UNKNOWN -> first
        first == CONST_NON || second == CONST_NON -> CONST_NON
        // ART's merge of two different constants is still a constant kind (widened range),
        // which matters because any constant kind may be used as a float.
        else -> CONST_ANY
    }
}
