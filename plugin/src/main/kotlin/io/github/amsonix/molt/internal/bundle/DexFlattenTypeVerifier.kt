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
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.reference.CallSiteReference
import org.jf.dexlib2.iface.reference.FieldReference
import org.jf.dexlib2.iface.reference.MethodHandleReference
import org.jf.dexlib2.iface.reference.MethodProtoReference
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.iface.reference.Reference
import org.jf.dexlib2.iface.reference.TypeReference
import org.jf.dexlib2.util.MethodUtil
import java.util.BitSet

/**
 * 用 dexlib2 的类型分析验证平坦化后的方法。
 *
 * 平坦化会把所有块接到同一个 dispatcher 上，ART 在每个 label 处合并所有前驱的寄存器
 * 类型。本项目早期的 `mixed-register-kinds` 只看"寄存器是否被多种大类用过"，既漏掉
 * int/float、引用类层次和未初始化引用的区别，又把只在互斥路径出现、从不被读取的
 * 寄存器误杀。
 *
 * 这里不做自己的类型推导，直接复用 dexlib2 的 [MethodAnalyzer]，并把**平坦化前后对应
 * 原始指令的读取/写入寄存器集合及类型**逐寄存器比较。调用方传入原始方法（不是
 * widen 后的临时方法），并通过 registerOffset 说明寄存器整体平移量；因此寄存器扩容
 * 本身的遗漏也会被发现。只要任一读取类型异常、读写集合错位、或原始指令的结果类型
 * 改变，就拒绝整次平坦化。原始方法由 R8 产出，类型合法是前提。
 *
 * 新插入的 dispatcher 指令只允许读 integer 类型，且绝不能读 Conflicted。
 *
 * 局限/准入：ClassPath 由所有输入 dex 的类型表构建；调用方可以追加 Android boot
 * classpath 的类层次（见 ZipPostR8RenameProcessor），从而解析框架引用类型。即使有该
 * 类型表，当前离线模型仍不能分辨 ART 的精确常量，也不做活跃性/寄存器分裂；并且 dexlib2
 * 把通用 32 位 IGET/SGET/AGET 读取固定推断为 int。因此验证前仍保守拒绝：无法完整解析
 * 跨度的引用变化、常量与非恒定定义混用后用于 float/wide，以及引用 float 字段/数组的
 * 方法中的类型族混用。已解析引用（含未初始化引用）之间的变化和已建模的类型族混用交给
 * 逐指令类型比较判断。唯一例外是分区 dispatcher 的常量精度守卫：它保持原方法的后继
 * 集合（不增加 verifier 前驱），因此允许把该守卫留给逐指令比较；共享 dispatcher 仍
 * 强制保留。真机 ART 仍是最终裁判。
 */
internal class DexFlattenTypeVerifier(
    private val classPath: ClassPath,
) {
    /** Cached "class + all supertypes resolve" checks for reference-mix admission. */
    private val referenceResolution = HashMap<String, Boolean>()

    init {
        // Reference ensures the ART-compatible primitive merge table is installed before
        // any MethodAnalyzer is constructed for this verifier.
        DexArtMergeRules.installed
    }

    sealed interface Result {
        data object Safe : Result
        data class Conflict(val reason: String) : Result
        data class Unsupported(val reason: String) : Result
    }

    fun verify(
        base: Method,
        candidate: Method,
        baseToCandidate: IntArray,
        registerOffset: Int = 0,
        allowConstantPrecision: Boolean = false,
        registerMap: IntArray? = null,
    ): Result {
        if (!DexArtMergeRules.installed) return Result.Unsupported("art-merge-table")
        fun mapRegister(register: Int): Int = registerMap?.getOrNull(register) ?: (register + registerOffset)
        val baseImpl = base.implementation ?: return Result.Unsupported("base-no-implementation")
        val candidateImpl = candidate.implementation ?: return Result.Unsupported("candidate-no-implementation")
        val baseInstructions = baseImpl.instructions.toList()
        val candidateInstructions = candidateImpl.instructions.toList()
        if (baseToCandidate.size != baseInstructions.size) {
            return Result.Unsupported("mapping-size-${baseToCandidate.size}-${baseInstructions.size}")
        }

        val baseAnalyzer = analyze(base) ?: return Result.Unsupported("base-analysis")
        val candidateAnalyzer = analyze(candidate) ?: return Result.Unsupported("candidate-analysis")
        // Precise family model: when no read in the flattened candidate can merge
        // different register families, the coarse base-level family guard is redundant.
        // It stays in force whenever the analysis is inconclusive.
        val familyAnalysis = DexFamilyAnalysis.analyze(candidate, candidateAnalyzer, classPath)
        val familyProven = familyAnalysis.conflicts.none {
            it.startsWith("family-mix") || it.startsWith("wide-mix") || it.startsWith("unknown")
        }
        conservativeRegisterGuard(
            base,
            baseAnalyzer,
            baseImpl,
            allowConstantPrecision = allowConstantPrecision,
            skipFamilyMix = familyProven,
        )?.let {
            return Result.Conflict(it)
        }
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

            if (baseAnalyzed.instruction.opcode != candidateAnalyzed.instruction.opcode) {
                return Result.Conflict("opcode-shape@$baseIndex")
            }
            val baseReads = readRegisters(baseAnalyzed, baseImpl.registerCount)
            val candidateReads = readRegisters(candidateAnalyzed, candidateImpl.registerCount)
            val expectedCandidateReads = baseReads.mapTo(linkedSetOf(), ::mapRegister)
            if (expectedCandidateReads != candidateReads) {
                return Result.Conflict("read-shape@$baseIndex")
            }
            val baseWrites = writeRegisters(baseAnalyzed)
            val candidateWrites = writeRegisters(candidateAnalyzed)
            val expectedCandidateWrites = baseWrites.mapTo(linkedSetOf(), ::mapRegister)
            if (expectedCandidateWrites != candidateWrites) {
                return Result.Conflict("write-shape@$baseIndex")
            }
            for (register in baseReads) {
                val baseType = baseAnalyzed.getPreInstructionRegisterType(register)
                val candidateType = candidateAnalyzed.getPreInstructionRegisterType(mapRegister(register))
                if (typeKey(baseType) != typeKey(candidateType)) {
                    return Result.Conflict("read-type-${typeChangeKind(baseType, candidateType)}@$baseIndex:v$register")
                }
            }
            for (register in baseWrites) {
                val baseType = baseAnalyzed.getPostInstructionRegisterType(register)
                val candidateType = candidateAnalyzed.getPostInstructionRegisterType(mapRegister(register))
                if (typeKey(baseType) != typeKey(candidateType)) {
                    return Result.Conflict("write-type-${typeChangeKind(baseType, candidateType)}@$baseIndex:v$register")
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

    /**
     * True when dexlib2's type analysis accepts [method] as-is.
     *
     * Used as a post-rewrite safety net for L1/L2: a real-device FLT `VerifyError` showed
     * that serializing a method is not a type check. Callers keep the original method when
     * this returns false.
     */
    fun analyzesCleanly(method: Method): Boolean = analyze(method) != null

    /**
     * Find an int-only register whose value is dead at every branch point that the
     * flattener rewrites. A switch dispatcher only needs one state register, so such a
     * register can be reused without widening the whole method.
     *
     * Liveness is computed on the original CFG, including exception-handler successors
     * from dexlib2's MethodAnalyzer. Only [RegisterType.INTEGER] observations qualify,
     * which avoids reusing references, wide halves, floats, or precise boolean/byte
     * constants; candidates are also disjoint from the parameter range. The caller still
     * runs the full candidate type verifier, and anything rejected falls back to widening.
     */
    fun findReusableDispatchRegister(
        base: Method,
        impl: org.jf.dexlib2.iface.MethodImplementation,
        parameterRegisterCount: Int,
    ): Int? {
        if (!DexArtMergeRules.installed) return null
        val analyzer = analyze(base) ?: return null
        val instructionCount = impl.instructions.count()
        val analyzed = analyzer.analyzedInstructions
        if (instructionCount <= 0 || analyzed.size != instructionCount) return null
        val count = impl.registerCount
        if (count <= 0) return null

        val byIndex = arrayOfNulls<AnalyzedInstruction>(instructionCount)
        for (ai in analyzed) {
            val index = ai.instructionIndex
            if (index !in 0 until instructionCount || byIndex[index] != null) return null
            byIndex[index] = ai
        }
        if (byIndex.any { it == null }) return null

        val use = Array(instructionCount) { BitSet(count) }
        val def = Array(instructionCount) { BitSet(count) }
        val successors = Array(instructionCount) { IntArray(0) }
        val observed = BooleanArray(count)
        val intOnly = BooleanArray(count) { true }

        for (index in 0 until instructionCount) {
            val ai = byIndex[index]!!
            for (register in readRegisters(ai, count)) {
                if (register !in 0 until count) return null
                observed[register] = true
                if (ai.getPreInstructionRegisterType(register).category != RegisterType.INTEGER) {
                    intOnly[register] = false
                }
                use[index].set(register)
            }
            for (register in writeRegisters(ai)) {
                if (register !in 0 until count) return null
                observed[register] = true
                if (ai.getPostInstructionRegisterType(register).category != RegisterType.INTEGER) {
                    intOnly[register] = false
                }
                def[index].set(register)
            }
            successors[index] = ai.successors.map { it.instructionIndex }.toIntArray()
        }
        for (targets in successors) {
            for (target in targets) {
                if (target !in 0 until instructionCount) return null
            }
        }

        val liveIn = Array(instructionCount) { BitSet(count) }
        val liveOut = Array(instructionCount) { BitSet(count) }
        var changed = true
        while (changed) {
            changed = false
            for (index in instructionCount - 1 downTo 0) {
                val out = BitSet(count)
                for (target in successors[index]) out.or(liveIn[target])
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

        val liveAtBranches = BitSet(count)
        for (index in 0 until instructionCount) {
            if (isDispatchBranch(byIndex[index]!!.instruction.opcode)) {
                liveAtBranches.or(liveOut[index])
            }
        }

        val parameterStart = (count - parameterRegisterCount).coerceAtLeast(0)
        for (register in 0 until parameterStart) {
            if (observed[register] && intOnly[register] && !liveAtBranches[register]) {
                return register
            }
        }
        return null
    }

    private fun isDispatchBranch(opcode: Opcode): Boolean =
        opcode == Opcode.GOTO || opcode == Opcode.GOTO_16 || opcode == Opcode.GOTO_32 ||
            opcode.name.startsWith("if-")

    private fun analyze(method: Method): MethodAnalyzer? {
        return try {
            val analyzer = MethodAnalyzer(classPath, method, null, false)
            if (analyzer.analysisException != null) null else analyzer
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * ART's verifier models integer/wide constants more precisely than dexlib2, and
     * resolves reference hierarchies through the Android framework. Reject reference
     * mixes that cannot be fully resolved and numeric constants that may lose
     * constantness before a float/wide use. Type-family reuse is guarded separately and
     * only where dexlib2's 32-bit float field/array inference is known to be incomplete.
     * The flatten feature is opt-in and an unverifiable method must stay untouched.
     */
    private fun conservativeRegisterGuard(
        base: Method,
        analyzer: MethodAnalyzer,
        impl: org.jf.dexlib2.iface.MethodImplementation,
        allowConstantPrecision: Boolean = false,
        skipFamilyMix: Boolean = false,
    ): String? {
        val count = impl.registerCount
        val familyMask = IntArray(count)
        val referenceTypes = Array(count) { linkedSetOf<String>() }
        val constantDef = BooleanArray(count)
        val nonConstantDef = BooleanArray(count)

        val parameterCount = MethodUtil.getParameterRegisterCount(base)
        for (r in (count - parameterCount).coerceAtLeast(0) until count) {
            nonConstantDef[r] = true
        }

        fun family(type: RegisterType): Int = when (type.category) {
            RegisterType.ONE, RegisterType.BOOLEAN, RegisterType.BYTE, RegisterType.POS_BYTE,
            RegisterType.SHORT, RegisterType.POS_SHORT, RegisterType.CHAR, RegisterType.INTEGER -> 1
            RegisterType.FLOAT -> 2
            RegisterType.LONG_LO -> 4
            RegisterType.LONG_HI -> 8
            RegisterType.DOUBLE_LO -> 16
            RegisterType.DOUBLE_HI -> 32
            RegisterType.REFERENCE, RegisterType.UNINIT_REF, RegisterType.UNINIT_THIS -> 64
            else -> 0
        }
        fun observe(register: Int, type: RegisterType) {
            if (register !in 0 until count) return
            familyMask[register] = familyMask[register] or family(type)
            if (type.category == RegisterType.REFERENCE ||
                type.category == RegisterType.UNINIT_REF ||
                type.category == RegisterType.UNINIT_THIS
            ) {
                val descriptor = type.type?.type
                referenceTypes[register] += descriptor ?: "<unknown-ref>"
            }
        }

        for (ai in analyzer.analyzedInstructions) {
            for (r in readRegisters(ai, count)) {
                val type = ai.getPreInstructionRegisterType(r)
                observe(r, type)
                if (type.category == RegisterType.CONFLICTED) {
                    return "base-conflict@v$r"
                }
            }
            for (r in writeRegisters(ai)) {
                val type = ai.getPostInstructionRegisterType(r)
                observe(r, type)
                if (type.category == RegisterType.CONFLICTED) {
                    return "base-conflict@v$r"
                }
                if (isNumericConst(ai.instruction.opcode.name)) constantDef[r] = true
                else nonConstantDef[r] = true
            }
        }

        val floatUse = BooleanArray(count)
        val wideUse = BooleanArray(count)
        fun markFloat(register: Int) {
            if (register in 0 until count) floatUse[register] = true
        }
        fun markWide(register: Int) {
            if (register in 0 until count) {
                wideUse[register] = true
                if (register + 1 < count) wideUse[register + 1] = true
            }
        }
        fun conversionSource(name: String): Char? = when {
            name.startsWith("int-to-") -> 'I'
            name.startsWith("float-to-") -> 'F'
            name.startsWith("long-to-") || name.startsWith("double-to-") -> 'W'
            else -> null
        }

        for (ai in analyzer.analyzedInstructions) {
            val instruction = ai.instruction
            val name = instruction.opcode.name
            val reads = readRegisters(ai, count)

            val source = conversionSource(name)
            when (source) {
                'F' -> reads.forEach(::markFloat)
                'W' -> reads.forEach(::markWide)
                // 'I' conversions read a narrow integral, so they do not create a
                // float/wide constant-conversion requirement.
            }
            if (source == null) {
                when {
                    name.contains("float") -> reads.forEach(::markFloat)
                    name.contains("long") || name.contains("double") -> reads.forEach(::markWide)
                    name.startsWith("move-wide") -> reads.forEach(::markWide)
                }
            }

            if (instruction is ReferenceInstruction) {
                when (val reference = instruction.reference) {
                    is MethodReference -> if (name.startsWith("invoke-")) {
                        val regs = registerOperands(instruction)
                        var index = if (name.startsWith("invoke-static")) 0 else 1
                        for (type in reference.parameterTypes) {
                            if (index !in regs.indices) break
                            when (type) {
                                "F" -> markFloat(regs[index])
                                "J", "D" -> markWide(regs[index])
                            }
                            index += if (type == "J" || type == "D") 2 else 1
                        }
                    }
                    is FieldReference -> if (name.startsWith("iput") || name.startsWith("sput")) {
                        val valueRegister = when (instruction) {
                            is TwoRegisterInstruction -> instruction.registerA
                            is OneRegisterInstruction -> instruction.registerA
                            else -> -1
                        }
                        when (reference.type) {
                            "F" -> markFloat(valueRegister)
                            "J", "D" -> markWide(valueRegister)
                        }
                    }
                }
            }
            if (name.startsWith("return")) {
                val register = (instruction as? OneRegisterInstruction)?.registerA ?: -1
                when (base.returnType) {
                    "F" -> markFloat(register)
                    "J", "D" -> markWide(register)
                }
            }
        }

        // dexlib2's MethodAnalyzer types generic 32-bit IGET/SGET/AGET results as
        // INTEGER even when the field/array element is float. ART resolves the declared
        // type, so family mixes in such methods must stay behind the conservative guard;
        // everything else is left to the instruction-level comparison below.
        val needsFloatStorageGuard = hasFloatFieldOrArrayAccess(base, impl, analyzer)
        for (register in 0 until count) {
            if (!skipFamilyMix && needsFloatStorageGuard && Integer.bitCount(familyMask[register]) > 1) {
                return "register-family-mix@v$register"
            }
            if (referenceTypes[register].size > 1 &&
                referenceTypes[register].any { !resolvesFully(it, HashSet()) }
            ) {
                return "reference-family-mix@v$register"
            }
            if ((floatUse[register] || wideUse[register]) &&
                constantDef[register] && nonConstantDef[register] &&
                !allowConstantPrecision
            ) {
                return "constant-precision@v$register"
            }
        }
        return null
    }

    /**
     * Fields of type F and arrays with float elements are read through generic 32-bit
     * instructions whose dexlib2 type inference is integer-only. Methods touching that
     * storage keep the family guard; methods without it rely on the exact verifier.
     */
    private fun hasFloatFieldOrArrayAccess(
        method: Method,
        impl: org.jf.dexlib2.iface.MethodImplementation,
        analyzer: MethodAnalyzer,
    ): Boolean {
        if (method.parameterTypes.any { containsFloatArray(it.toString()) }) return true
        if (containsFloatArray(method.returnType)) return true

        for (instruction in impl.instructions) {
            if (instruction is ReferenceInstruction &&
                referenceNeedsFloatStorageGuard(instruction.reference)
            ) {
                return true
            }
        }
        for (analyzed in analyzer.analyzedInstructions) {
            val instruction = analyzed.instruction
            val arrayRegister = when (instruction.opcode) {
                Opcode.AGET, Opcode.APUT -> (instruction as? ThreeRegisterInstruction)?.registerB
                else -> null
            } ?: continue
            val type = analyzed.getPreInstructionRegisterType(arrayRegister).type
            if (type is org.jf.dexlib2.analysis.ArrayProto &&
                type.immediateElementType == "F"
            ) {
                return true
            }
        }
        return false
    }

    private fun containsFloatArray(type: String): Boolean {
        var index = 0
        while (index < type.length && type[index] == '[') index++
        return index > 0 && index < type.length && type[index] == 'F'
    }

    private fun referenceNeedsFloatStorageGuard(reference: Reference): Boolean = when (reference) {
        is FieldReference -> reference.type == "F" || containsFloatArray(reference.type)
        is MethodReference ->
            reference.parameterTypes.any { containsFloatArray(it.toString()) } ||
                containsFloatArray(reference.returnType)
        is TypeReference -> containsFloatArray(reference.type)
        is MethodProtoReference ->
            reference.parameterTypes.any { containsFloatArray(it.toString()) } ||
                containsFloatArray(reference.returnType)
        is MethodHandleReference -> referenceNeedsFloatStorageGuard(reference.memberReference)
        // Invoke-custom bootstrap data can carry arbitrary encoded types; stay conservative.
        is CallSiteReference -> true
        else -> false
    }

    /**
     * A mixed-reference register is handed to the instruction-level verifier only when every
     * referenced type (and its superclass/interface closure) is resolvable. Unknown classes
     * and arrays over unknown components stay under the conservative guard; uninitialized
     * references are allowed once their descriptors resolve.
     */
    private fun resolvesFully(type: String, visiting: MutableSet<String>): Boolean {
        referenceResolution[type]?.let { return it }
        if (!visiting.add(type)) return false
        val resolved = try {
            when {
                type.startsWith("[") -> {
                    val component = type.dropWhile { it == '[' }
                    if (component.startsWith("L")) {
                        resolvesFully(component, visiting)
                    } else {
                        component.length == 1 && component[0] in "ZBCSIJFD"
                    }
                }
                type.startsWith("L") && type.endsWith(";") -> {
                    val classDef = classPath.getClassDef(type)
                    val superclass = classDef.superclass
                    (superclass == null || resolvesFully(superclass, visiting)) &&
                        classDef.interfaces.all { resolvesFully(it, visiting) }
                }
                else -> false
            }
        } catch (_: Throwable) {
            false
        } finally {
            visiting.remove(type)
        }
        referenceResolution[type] = resolved
        return resolved
    }

    private fun isNumericConst(name: String): Boolean = name in NUMERIC_CONST_OPCODES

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

    private fun writeRegisters(analyzed: AnalyzedInstruction): Set<Int> {
        val opcode = analyzed.instruction.opcode
        if (!opcode.setsRegister()) return emptySet()
        val destination = analyzed.destinationRegister
        val writes = linkedSetOf(destination)
        if (opcode.setsWideRegister()) writes.add(destination + 1)
        return writes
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

    /** Diagnostic bucket for a base/candidate type mismatch; never changes acceptance. */
    private fun typeChangeKind(base: RegisterType, candidate: RegisterType): String {
        val b = base.category
        val c = candidate.category
        if (b == RegisterType.CONFLICTED || c == RegisterType.CONFLICTED) return "conflict"
        if (isIntegerCategory(b) && isIntegerCategory(c)) return "int"
        if (isReferenceCategory(b) && isReferenceCategory(c)) return "ref"
        if (isFloatOrWideCategory(b) || isFloatOrWideCategory(c)) return "float-wide"
        return "other"
    }

    private fun isIntegerCategory(category: Byte): Boolean = when (category) {
        RegisterType.ONE, RegisterType.BOOLEAN, RegisterType.BYTE, RegisterType.POS_BYTE,
        RegisterType.SHORT, RegisterType.POS_SHORT, RegisterType.CHAR, RegisterType.INTEGER,
        -> true
        else -> false
    }

    private fun isReferenceCategory(category: Byte): Boolean = when (category) {
        RegisterType.NULL, RegisterType.UNINIT_REF, RegisterType.UNINIT_THIS, RegisterType.REFERENCE -> true
        else -> false
    }

    private fun isFloatOrWideCategory(category: Byte): Boolean = when (category) {
        RegisterType.FLOAT, RegisterType.LONG_LO, RegisterType.LONG_HI,
        RegisterType.DOUBLE_LO, RegisterType.DOUBLE_HI -> true
        else -> false
    }

    private companion object {
        val NUMERIC_CONST_OPCODES = setOf(
            "const/4", "const/16", "const", "const/high16",
            "const-wide/16", "const-wide/32", "const-wide", "const-wide/high16",
        )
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

/**
 * dexlib2 2.5.2's primitive merge table disagrees with ART in a few places that matter
 * after flattening: it lets Float merge with runtime integral types and lets long/double
 * low/high halves merge. The first defect produced a real ART VerifyError in
 * `sv8.m(FFF)F` (a float register overwritten by a compare result on another path).
 *
 * Patching the table is intentionally narrow: only pairs that ART treats as Conflict are
 * changed. If the dependency layout changes and the table cannot be installed, the
 * verifier fails closed (returns Unsupported) instead of accepting candidates with the
 * old, unsound merge rules.
 */
private object DexArtMergeRules {
    val installed: Boolean = install()

    private fun install(): Boolean {
        return try {
            val field = RegisterType::class.java.getDeclaredField("mergeTable")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val table = field.get(null) as Array<ByteArray>
            val conflict = RegisterType.CONFLICTED
            val float = RegisterType.FLOAT.toInt()
            val runtimeIntegral = intArrayOf(
                RegisterType.BOOLEAN.toInt(),
                RegisterType.BYTE.toInt(),
                RegisterType.POS_BYTE.toInt(),
                RegisterType.SHORT.toInt(),
                RegisterType.POS_SHORT.toInt(),
                RegisterType.CHAR.toInt(),
                RegisterType.INTEGER.toInt(),
            )
            for (category in runtimeIntegral) {
                table[float][category] = conflict
                table[category][float] = conflict
            }
            val widePairs = arrayOf(
                RegisterType.LONG_LO to RegisterType.DOUBLE_LO,
                RegisterType.LONG_HI to RegisterType.DOUBLE_HI,
            )
            for ((first, second) in widePairs) {
                table[first.toInt()][second.toInt()] = conflict
                table[second.toInt()][first.toInt()] = conflict
            }
            // Verify the patched entries before claiming success.
            RegisterType.FLOAT_TYPE.merge(RegisterType.BYTE_TYPE).category == RegisterType.CONFLICTED &&
                RegisterType.LONG_LO_TYPE.merge(RegisterType.DOUBLE_LO_TYPE).category ==
                RegisterType.CONFLICTED
        } catch (_: Throwable) {
            false
        }
    }
}
