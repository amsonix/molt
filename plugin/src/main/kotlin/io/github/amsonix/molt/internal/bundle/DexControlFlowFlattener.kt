package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.Label
import org.jf.dexlib2.builder.MethodLocation
import org.jf.dexlib2.builder.SwitchLabelElement
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.builder.BuilderInstruction
import org.jf.dexlib2.builder.instruction.BuilderInstruction10t
import org.jf.dexlib2.builder.instruction.BuilderInstruction10x
import org.jf.dexlib2.builder.instruction.BuilderInstruction11x
import org.jf.dexlib2.builder.instruction.BuilderInstruction21t
import org.jf.dexlib2.builder.instruction.BuilderInstruction23x
import org.jf.dexlib2.builder.instruction.BuilderInstruction31t
import org.jf.dexlib2.builder.instruction.BuilderPackedSwitchPayload
import org.jf.dexlib2.builder.instruction.BuilderSparseSwitchPayload
import org.jf.dexlib2.iface.ExceptionHandler
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.MethodImplementation
import org.jf.dexlib2.iface.TryBlock
import org.jf.dexlib2.iface.debug.DebugItem
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.NarrowLiteralInstruction
import org.jf.dexlib2.iface.instruction.OffsetInstruction
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction
import org.jf.dexlib2.iface.instruction.SwitchElement
import org.jf.dexlib2.iface.instruction.SwitchPayload
import org.jf.dexlib2.iface.instruction.ThreeRegisterInstruction
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction
import org.jf.dexlib2.iface.instruction.WideLiteralInstruction
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.iface.instruction.formats.*
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.util.MethodUtil
import org.jf.dexlib2.builder.instruction.BuilderInstruction21s
import org.jf.dexlib2.builder.instruction.BuilderInstruction22t

/**
 * dex 层的控制流平坦化（`dexControlFlow.flatten`）。
 *
 * 与 class 层的 [io.github.amsonix.molt.internal.cff.CffClassTransformer] 目标相同，但作用在
 * **R8 之后**才成型的指令上：class 阶段已经看不见的形态（内联展开、合成方法）只能在这里处理。
 *
 * 形态：每块前面有 `const state, k`，块尾 `goto dispatch`；dispatch 使用 packed/sparse
 * switch 按状态分派，switch 默认路径进入一个自环，避免非法 state 误入目标块。条件跳转拆成
 * taken / fall 两条 state 赋值；dispatcher 只为真实分支目标块生成条目，避免入口块通过
 * state 0 成为回边。若 switch 候选被类型验证拒绝，则先用同一 group 的 if 链重试；若共享
 * dispatcher 被拒绝，再按源块的后继块集合分组重试：同组源块都原本指向组内所有目标，
 * 因此分组不会新增前驱类型合并，但会牺牲全局共享 dispatcher 的强度。
 *
 * **寄存器**：`MutableMethodImplementation.getRegisterCount()` 只读。优先用未被任何指令
 * 引用且不在方法参数区的本地寄存器（wide 高半也按引用处理）；不足时由
 * [DexRegisterRemapper] 整体扩容。选不到/扩容失败则跳过，绝不半扩容。
 *
 * **安全**：候选必须由 [DexFlattenTypeVerifier] 验证；没有类型分析上下文时不回退旧粗
 * 守卫，而是按 `type-analysis-failed` 跳过。验证器之外还有保守准入守卫（见其 KDoc）。
 * 分组回退同样以候选通过验证为条件，失败则返回原方法；`Ok.partitioned` 区分弱化形态，
 * 统计计入 `partitionedFlattened`。
 *
 * **跳过**：构造器、过大/块过多，以及任何无法证明安全的形态（普通 throw 已作为终端指令
 * 支持；try/catch 保留异常表并把 handler 作为额外入口块；monitor 视为普通可抛错指令，
 * 由保留的异常表维持配对与异常释放路径）。packed/sparse switch 保留原指令和 payload，
 * case 边仍是直接边；只有 case 目标是 GOTO、payload 共享/布局异常时才跳过。fill-array-data
 * 保留指令和 ArrayPayload，作为普通直线指令处理。任何一步异常都回退到原方法，绝不产出
 * 半成品。
 */
internal object DexControlFlowFlattener {

    /** Budget heading for switch-only methods after lowering; all candidates still pass type verification. */
    private const val LOWERED_SWITCH_MAX_BLOCKS = 64

    /** Target count from which a dispatch group is split into two switch regions. */
    private const val MULTI_REGION_MIN_TARGETS = 4

    /** Upper bound for the per-target retry: one switch region per target. */
    private const val FINE_REGION_MAX_TARGETS = 8

    data class Config(
        val maxBlocks: Int = 24,
        val maxInstructions: Int = 400,
        val skipLoops: Boolean = false,
        /** Retry type-conflict methods with successor-set dispatcher groups. */
        val partitionedFallback: Boolean = true,
        /** Deterministic seed for regular state IDs; mixed with method identity per method. */
        val seed: Int = 0,
    )

    sealed interface SafeFlattenResult {
        /** [blocks] 为 0 表示该方法未改动；[skipReason] 供构建期统计。 */
        data class Ok(
            val implementation: MutableMethodImplementation,
            val blocks: Int,
            val skipReason: String? = null,
            /** True when the candidate uses successor-set dispatcher groups (fallback). */
            val partitioned: Boolean = false,
        ) : SafeFlattenResult
        data class Failed(val reason: String) : SafeFlattenResult
    }

    /** 一次构建/一次扫描的 flatten 统计，必须由调用方按 dex 汇总。 */
    class FlattenStats {
        var attempted: Int = 0
        var flattened: Int = 0
        var partitionedFlattened: Int = 0
        val skipped: MutableMap<String, Int> = linkedMapOf()
        val failed: MutableMap<String, Int> = linkedMapOf()

        fun skip(reason: String) {
            skipped[reason] = (skipped[reason] ?: 0) + 1
        }

        fun fail(reason: String) {
            failed[reason] = (failed[reason] ?: 0) + 1
        }
    }

    /**
     * 尝试平坦化一个方法。
     *
     * 返回 [SafeFlattenResult.Ok] 且 `blocks == 0` 表示"不适用、方法未变"（不算失败）。
     */
    fun flatten(
        method: Method,
        config: Config,
        stats: FlattenStats = FlattenStats(),
        verifier: DexFlattenTypeVerifier? = null,
    ): SafeFlattenResult {
        stats.attempted++
        val switchOnly = lowerSwitchOnlyIfPossible(method, config, verifier)
        val result = if (switchOnly != null) {
            // Lowering one N-case switch creates roughly N comparison blocks plus N case
            // target blocks. Keep the normal 24-block budget for normal methods, but give
            // this explicitly lowered path room to reach the dispatcher/type verifier.
            val loweredConfig = config.copy(
                maxBlocks = maxOf(config.maxBlocks, LOWERED_SWITCH_MAX_BLOCKS),
            )
            val lowered = flattenInternal(switchOnly, loweredConfig, verifier)
            if (lowered is SafeFlattenResult.Ok && lowered.blocks == 0) {
                safeNoOp(
                    method.implementation!!,
                    lowered.skipReason ?: "not-applicable",
                )
            } else {
                lowered
            }
        } else {
            flattenInternal(method, config, verifier)
        }
        when (result) {
            is SafeFlattenResult.Ok -> {
                if (result.blocks > 0) {
                    stats.flattened++
                    if (result.partitioned) stats.partitionedFlattened++
                } else {
                    stats.skip(result.skipReason ?: "not-applicable")
                }
            }
            is SafeFlattenResult.Failed -> stats.fail(result.reason)
        }
        return result
    }

    /**
     * A switch-only method has no GOTO/conditional branch to flatten. Lower its switches
     * to if-eq chains and let the normal dispatcher handle the resulting branches. This
     * path is intentionally conservative:
     *
     * - only if there is no other OffsetInstruction besides switch/fill-array;
     * - only with a type verifier;
     * - widen by 5 so v0/v1 can hold the selector copy/key constant while v3/v4 stay
     *   available to the dispatcher later. The extra register beyond the two temps is
     *   needed because the conservative used-register pass marks each operand's high
     *   neighbour, so a v1 operand also marks v2;
     * - switch shape and fill-array payload layout must already be safe.
     *
     * The returned method becomes the verifier's base. Lowering only introduces int
     * comparisons and branches; candidate semantics are still checked against the full
     * lowered CFG before any artifact is emitted.
     */
    private fun lowerSwitchOnlyIfPossible(
        method: Method,
        config: Config,
        verifier: DexFlattenTypeVerifier?,
    ): Method? {
        if (verifier == null) return null
        if (method.name == "<init>" || method.name == "<clinit>") return null
        val impl = method.implementation ?: return null
        val instructions = impl.instructions.toList()
        if (instructions.none { it.opcode in SWITCH_OPCODES }) return null
        if (instructions.any {
                it is OffsetInstruction &&
                    it.opcode !in SWITCH_OPCODES &&
                    it.opcode != Opcode.FILL_ARRAY_DATA
            }
        ) {
            return null
        }
        if (instructions.size > config.maxInstructions) return null
        if (switchShapeSkip(instructions) != null) return null
        if (fillArrayShapeSkip(instructions) != null) return null

        // The lowered if-eq chain compares the selector and key temps with 22t (4-bit
        // registers), so the temp pair must stay within v0-v15.
        val (widened, tempBase) = widenWithTemps(
            impl,
            extra = 5,
            parameterRegisterCount = MethodUtil.getParameterRegisterCount(method),
            maxBase = 14,
        ) ?: return null
        val widenedImpl: MethodImplementation = if (impl.tryBlocks.isEmpty()) {
            widened
        } else {
            if (!sameInstructionLayout(impl, widened)) return null
            TryBlockPreservingImplementation(widened, impl.tryBlocks)
        }
        val lowered = try {
            DexSwitchLowerer.lower(widenedImpl, selectorTemp = tempBase, keyTemp = tempBase + 1)
        } catch (_: Throwable) {
            null
        } ?: return null
        return methodWithImplementation(method, lowered)
    }

    /**
     * Switch is kept as a direct CFG edge. Its case targets must stay executable
     * instructions: if a target is a GOTO, flattening rewrites that GOTO into a state
     * dispatch and a direct switch edge would skip the state assignment. We also reject
     * shared payloads and malformed targets rather than half-transforming a method.
     */
    private fun switchShapeSkip(instructions: List<Instruction>): String? {
        val switchCount = instructions.count { it.opcode in SWITCH_OPCODES }
        if (switchCount == 0) return null
        val indexToAddress = IntArray(instructions.size)
        val addressToIndex = HashMap<Int, Int>(instructions.size * 2)
        var address = 0
        instructions.forEachIndexed { index, insn ->
            indexToAddress[index] = address
            addressToIndex[address] = index
            address += insn.codeUnits
        }
        val referencedPayloads = HashSet<Int>()
        for ((index, insn) in instructions.withIndex()) {
            if (insn.opcode !in SWITCH_OPCODES) continue
            if (index + 1 >= instructions.size) return "switch-layout"
            var payloadIndex = addressToIndex[indexToAddress[index] + (insn as OffsetInstruction).codeOffset]
                ?: return "switch-layout"
            while (payloadIndex < instructions.size && instructions[payloadIndex].opcode == Opcode.NOP) {
                payloadIndex++
            }
            if (payloadIndex >= instructions.size) return "switch-layout"
            val payload = instructions[payloadIndex]
            val expected = if (insn.opcode == Opcode.PACKED_SWITCH) {
                payload is org.jf.dexlib2.iface.instruction.formats.PackedSwitchPayload
            } else {
                payload is org.jf.dexlib2.iface.instruction.formats.SparseSwitchPayload
            }
            if (!expected) return "switch-layout"
            if (!referencedPayloads.add(payloadIndex)) return "switch-shared-payload"
            for (element in (payload as SwitchPayload).switchElements) {
                val targetIndex = addressToIndex[indexToAddress[index] + element.offset]
                    ?: return "switch-layout"
                val target = instructions[targetIndex]
                if (target.opcode in GOTO_OPCODES) return "switch-goto-target"
                if (target is org.jf.dexlib2.iface.instruction.formats.PackedSwitchPayload ||
                    target is org.jf.dexlib2.iface.instruction.formats.SparseSwitchPayload ||
                    target is org.jf.dexlib2.iface.instruction.formats.ArrayPayload
                ) {
                    return "switch-layout"
                }
            }
        }
        // Any switch payload must be referenced exactly once. Stray data would make the
        // one-to-one instruction mapping after widening ambiguous.
        for ((index, insn) in instructions.withIndex()) {
            if (insn is org.jf.dexlib2.iface.instruction.formats.PackedSwitchPayload ||
                insn is org.jf.dexlib2.iface.instruction.formats.SparseSwitchPayload
            ) {
                if (index !in referencedPayloads) return "switch-layout"
            }
        }
        return null
    }

    /**
     * FILL_ARRAY_DATA is straight-line code; only its payload reference needs to survive
     * address shifts. Shared array payloads are fine because they contain no code targets.
     */
    private fun fillArrayShapeSkip(instructions: List<Instruction>): String? {
        if (instructions.none { it.opcode == Opcode.FILL_ARRAY_DATA }) return null
        val indexToAddress = IntArray(instructions.size)
        val addressToIndex = HashMap<Int, Int>(instructions.size * 2)
        var address = 0
        instructions.forEachIndexed { index, insn ->
            indexToAddress[index] = address
            addressToIndex[address] = index
            address += insn.codeUnits
        }
        val referencedPayloads = HashSet<Int>()
        for ((index, insn) in instructions.withIndex()) {
            if (insn.opcode != Opcode.FILL_ARRAY_DATA) continue
            var payloadIndex = addressToIndex[indexToAddress[index] + (insn as OffsetInstruction).codeOffset]
                ?: return "fill-array-layout"
            while (payloadIndex < instructions.size && instructions[payloadIndex].opcode == Opcode.NOP) {
                payloadIndex++
            }
            if (payloadIndex >= instructions.size) return "fill-array-layout"
            if (instructions[payloadIndex] !is org.jf.dexlib2.iface.instruction.formats.ArrayPayload) {
                return "fill-array-layout"
            }
            referencedPayloads += payloadIndex
        }
        for ((index, insn) in instructions.withIndex()) {
            if (insn is org.jf.dexlib2.iface.instruction.formats.ArrayPayload &&
                index !in referencedPayloads
            ) {
                return "fill-array-layout"
            }
        }
        return null
    }

    private fun flattenInternal(
        method: Method,
        config: Config,
        verifier: DexFlattenTypeVerifier?,
    ): SafeFlattenResult {
        if (method.name == "<init>" || method.name == "<clinit>") {
            return SafeFlattenResult.Ok(MutableMethodImplementation(method.implementation!!), 0, "constructor")
        }
        val impl = method.implementation
            ?: return SafeFlattenResult.Failed("no-impl")

        val instructions = impl.instructions.toList()
        val parameterRegisterCount = MethodUtil.getParameterRegisterCount(method)
        if (instructions.size > config.maxInstructions) return safeNoOp(impl, "too-large")
        switchShapeSkip(instructions)?.let { return safeNoOp(impl, it) }
        fillArrayShapeSkip(instructions)?.let { return safeNoOp(impl, it) }

        for (instruction in instructions) {
            when (instruction.opcode) {
                // Throw is a terminal instruction, like return. It has no normal
                // successor; if it is inside a try range, the preserved exception table
                // still routes it to the handler. The type verifier gates the result.
                else -> Unit
            }
            // 只支持能安全重定位的跳转形态。
            if (instruction is OffsetInstruction &&
                instruction.opcode !in setOf(
                    Opcode.GOTO, Opcode.GOTO_16, Opcode.GOTO_32,
                    Opcode.IF_EQZ, Opcode.IF_NEZ, Opcode.IF_LTZ, Opcode.IF_GEZ,
                    Opcode.IF_GTZ, Opcode.IF_LEZ,
                    Opcode.IF_EQ, Opcode.IF_NE, Opcode.IF_LT, Opcode.IF_GE, Opcode.IF_GT, Opcode.IF_LE,
                    Opcode.PACKED_SWITCH, Opcode.SPARSE_SWITCH, Opcode.FILL_ARRAY_DATA,
                )
            ) {
                return safeNoOp(impl, "unsupported-jump:${instruction.opcode}")
            }

        }

        // 共享 dispatcher（主路径）让**所有块**都成为**所有块**的前驱，ART 在每个 label 处合并
        // 所有路径的寄存器类型；分组回退只缓解此问题，不改变这个保守准入问题。同一个寄存器在不同块里类型不同（例如 int 与 long 的低半）
        // 合并后就是 Conflict，再当 int 用就 VerifyError。真机实测：某个被混淆类中的 v11 既是
        // `or-int/2addr v10, v11` 的 int，又是 `const-wide/16 v11` 的低半。
        // 保守做法：一个寄存器在整个方法里只允许一种"种类"（narrow / wide / ref）。
        // 没有类型验证器时保留旧的粗粒度保护；生产路径会传入 D1 的 dexlib2
        // MethodAnalyzer 验证器，由它逐读取点比较平坦化前后的寄存器类型。
        if (verifier == null && hasMixedRegisterKinds(impl, instructions)) {
            return safeNoOp(impl, "mixed-register-kinds")
        }

        return try {
            val shared = attemptFlatten(
                method, impl, config, parameterRegisterCount, verifier, partitioned = false,
            )
            // The monolithic dispatcher merges every block into every target. If type
            // verification rejects that CFG, retry with successor-set dispatcher groups.
            // Each group contains only sources that originally target all of its targets,
            // so it adds no verifier predecessor while still routing every branch through
            // state dispatch. This is a weaker, partitioned form of flattening. For the
            // same reason, a partitioned candidate may bypass the constant-precision
            // guard; the shared attempt above must still satisfy it.
            if (config.partitionedFallback &&
                shared is SafeFlattenResult.Ok &&
                shared.blocks == 0 &&
                (shared.skipReason?.startsWith("type-conflict:type-analysis") == true ||
                    shared.skipReason == "type-conflict:constant-precision")
            ) {
                val partitionedResult = attemptFlatten(
                    method, impl, config, parameterRegisterCount, verifier, partitioned = true,
                )
                if (partitionedResult is SafeFlattenResult.Ok && partitionedResult.blocks > 0) {
                    return partitionedResult
                }
            }
            shared
        } catch (t: Throwable) {
            // 逐方法回退：任何异常都不把半成品交给 R8/ART。
            SafeFlattenResult.Failed("exception:${t.javaClass.simpleName}:${t.message}")
        }
    }

    /**
     * Run both register-allocation attempts for one dispatcher strategy. Existing
     * strategies stop at the first non-null candidate (including verified skips), same
     * as the original pipeline; only "no free register" (null) escalates to widening.
     */
    private fun attemptFlatten(
        method: Method,
        impl: MethodImplementation,
        config: Config,
        parameterRegisterCount: Int,
        verifier: DexFlattenTypeVerifier?,
        partitioned: Boolean,
    ): SafeFlattenResult {
        val stateEncodingSeed = stateEncodingSeedFor(method, config.seed)
        fun run(
            kind: DispatcherKind,
            input: MethodImplementation,
            forced: Pair<Int, Int>?,
            registerOffset: Int,
            registerMap: IntArray? = null,
            fineRegions: Boolean = false,
        ): SafeFlattenResult? {
            var originalIndexMap: IntArray? = null
            val result = flattenCore(
                input,
                config,
                forcedRegisters = forced,
                parameterRegisterCount = parameterRegisterCount,
                partitioned = partitioned,
                dispatcherKind = kind,
                stateEncodingSeed = stateEncodingSeed,
                fineRegions = fineRegions,
            ) { originalIndexMap = it } ?: return null
            return verifyCandidate(
                method, impl, result, originalIndexMap, verifier, registerOffset,
                allowConstantPrecision = partitioned,
                registerMap = registerMap,
            )
        }
        fun runWithFallback(
            input: MethodImplementation,
            forced: Pair<Int, Int>?,
            registerOffset: Int,
            registerMap: IntArray? = null,
        ): SafeFlattenResult? {
            val switched = run(DispatcherKind.SWITCH, input, forced, registerOffset, registerMap) ?: return null
            if (shouldRetryWithFineRegions(switched)) {
                val fine = run(
                    DispatcherKind.SWITCH, input, forced, registerOffset, registerMap,
                    fineRegions = true,
                )
                if (fine is SafeFlattenResult.Ok && fine.blocks > 0) return fine
            }
            if (!shouldRetryWithIfChain(switched)) return switched
            return run(DispatcherKind.IF_CHAIN, input, forced, registerOffset, registerMap) ?: switched
        }
        // A switch dispatcher only needs the state register; the second register is
        // exclusively for the if-chain fallback.  Methods with exactly one free register
        // used to widen immediately, which can then fail on 4-bit register encodings.
        // Try the switch shape without widening first; if it needs an if-chain fallback,
        // fall through to the widening path below.
        val instructions = impl.instructions.toList()
        val firstFree = findFreeRegister(impl, instructions, parameterRegisterCount)
        val secondFree = firstFree?.let {
            findFreeRegisterExcept(impl, instructions, it, parameterRegisterCount)
        }
        if (firstFree != null && secondFree != null) {
            runWithFallback(impl, firstFree to secondFree, 0)?.let { return it }
        } else if (firstFree != null) {
            val singleRegister = run(DispatcherKind.SWITCH, impl, firstFree to -1, 0)
            if (singleRegister is SafeFlattenResult.Ok && singleRegister.blocks > 0) {
                return singleRegister
            }
        } else if (verifier != null) {
            // No completely unused register. A switch only needs one state register, so
            // try an int-only register that is dead at every rewritten branch point before
            // paying for widening (widening often fails on 4-bit register encodings).
            val reused = verifier.findReusableDispatchRegister(method, impl, parameterRegisterCount)
            if (reused != null) {
                val singleRegister = run(DispatcherKind.SWITCH, impl, reused to -1, 0)
                if (singleRegister is SafeFlattenResult.Ok && singleRegister.blocks > 0) {
                    return singleRegister
                }
            }
        }
        val widenedPair = widenWithTemps(impl, 2, parameterRegisterCount)
        if (widenedPair != null) {
            val (widened, base) = widenedPair
            // DexRegisterRemapper shifts registers only; instruction widths stay the
            // same, so the original try-block code addresses remain valid. Keep the
            // exception table when flattening a widened method.
            val widenedInput: MethodImplementation = if (impl.tryBlocks.isEmpty()) {
                widened
            } else {
                if (!sameInstructionLayout(impl, widened)) {
                    return safeNoOp(impl, "try-catch-layout")
                }
                TryBlockPreservingImplementation(widened, impl.tryBlocks)
            }
            if (base == 0) {
                runWithFallback(widenedInput, 0 to 1, 2)?.let { return it }
            } else {
                val registerMap = IntArray(impl.registerCount) {
                    if (it < base) it else it + 2
                }
                runWithFallback(widenedInput, base to base + 1, 0, registerMap)?.let { return it }
            }
        }
        return SafeFlattenResult.Failed("no-free-register")
    }

    /**
     * Deterministic, method-specific state encoding: distinct random 15-bit keys (they must fit
     * `const/16`). Keys are no longer a permutation of `0 until blockCount`, so a decompiler
     * cannot infer the block count from the largest state constant or map states back to the
     * original block order. The dispatcher therefore usually becomes a sparse switch.
     */
    private fun stateEncodingSeedFor(method: Method, seed: Int): Int {
        var result = seed
        fun mix(value: String) {
            result = 31 * result + value.hashCode()
        }
        mix(method.definingClass)
        mix(method.name)
        mix(method.returnType)
        method.parameterTypes.forEach { mix(it.toString()) }
        return result
    }

    /** Seeded distinct keys in `0 until 0x8000`. Internal so tests can assert determinism. */
    internal fun stateValuesFor(blockCount: Int, seed: Int): IntArray {
        val random = java.util.Random(seed.toLong())
        val used = HashSet<Int>(blockCount * 2)
        return IntArray(blockCount) {
            var value = random.nextInt(STATE_KEY_SPACE)
            // Linear probe keeps the result deterministic and collision-free.
            while (!used.add(value)) value = (value + 1) and (STATE_KEY_SPACE - 1)
            value
        }
    }

    /** Keys stay below 0x8000 so every state fits a `const/16` instruction. */
    private const val STATE_KEY_SPACE = 0x8000

    /**
     * Switch is the primary dispatcher. If the type verifier rejects only the switch-shaped
     * candidate, retry the same method with the legacy if-chain dispatcher so switch does not
     * reduce coverage. Non-type-verification skips/failures are not retried.
     */
    private fun shouldRetryWithIfChain(result: SafeFlattenResult): Boolean {
        if (result !is SafeFlattenResult.Ok || result.blocks != 0) return false
        val reason = result.skipReason ?: return false
        return reason.startsWith("type-conflict:") || reason == "type-analysis-failed"
    }

    /**
     * A dispatcher whose only problem is a register type conflict at a read may be rescued
     * by giving every target its own region: a region entry then has exactly that target's
     * original predecessors instead of the whole group's.
     */
    private fun shouldRetryWithFineRegions(result: SafeFlattenResult): Boolean {
        if (result !is SafeFlattenResult.Ok || result.blocks != 0) return false
        val reason = result.skipReason ?: return false
        return reason.startsWith("type-conflict:type-analysis:read-conflict")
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
    ): SafeFlattenResult = SafeFlattenResult.Ok(MutableMethodImplementation(impl), 0, reason)

    /**
     * 只在真正产生候选方法时做类型验证；返回未改动的结果时（blocks == 0）无需验证。
     * 验证失败必须是 skip，不是 failed。
     */
    private fun typeConflictCategory(reason: String): String = when {
        reason.startsWith("register-family-mix") -> "family-mix"
        reason.startsWith("reference-family-mix") -> "reference-mix"
        reason.startsWith("constant-precision") -> "constant-precision"
        reason.startsWith("base-conflict") -> "base-conflict"
        reason.startsWith("opcode-shape") || reason.startsWith("read-shape") ||
            reason.startsWith("write-shape") -> "register-shape"
        // type-analysis is the dominant bucket; split its diagnostic subcategories
        // without changing which methods are accepted.
        reason.startsWith("conflicted-read") -> "type-analysis:read-conflict"
        reason.startsWith("dispatch-read-type") -> "type-analysis:dispatch-read"
        reason.startsWith("read-type") || reason.startsWith("write-type") ->
            "type-analysis:${reason.substringBefore('@')}"
        else -> "type-analysis"
    }

    private fun verifyCandidate(
        method: Method,
        originalImpl: MethodImplementation,
        result: SafeFlattenResult,
        originalIndexMap: IntArray?,
        verifier: DexFlattenTypeVerifier?,
        registerOffset: Int,
        allowConstantPrecision: Boolean = false,
        registerMap: IntArray? = null,
    ): SafeFlattenResult {
        if (verifier == null || result !is SafeFlattenResult.Ok || result.blocks == 0) return result
        if (originalIndexMap == null) return safeNoOp(originalImpl, "type-analysis-failed")
        val candidate = methodWithImplementation(method, result.implementation)
        return when (
            val verification = verifier.verify(
                method,
                candidate,
                originalIndexMap,
                registerOffset,
                allowConstantPrecision = allowConstantPrecision,
                registerMap = registerMap,
            )
        ) {
            DexFlattenTypeVerifier.Result.Safe -> result
            is DexFlattenTypeVerifier.Result.Conflict ->
                safeNoOp(originalImpl, "type-conflict:${typeConflictCategory(verification.reason)}")
            is DexFlattenTypeVerifier.Result.Unsupported ->
                safeNoOp(originalImpl, "type-analysis-failed")
        }
    }

    private fun methodWithImplementation(method: Method, implementation: MethodImplementation): Method =
        ImmutableMethod(
            method.definingClass,
            method.name,
            method.parameters,
            method.returnType,
            method.accessFlags,
            method.annotations,
            method.hiddenApiRestrictions,
            implementation,
        )

    /**
     * 执行一次平坦化；返回 null 表示"寄存器不够，调用方可以扩了再试"。
     *
     * 与"不适用"（返回 Ok(0)）和"出错"（返回 Failed）区分开：这里只表达
     * "换个寄存器布局也许能行"，不污染跳过统计。
     */
    private fun flattenCore(
        impl: org.jf.dexlib2.iface.MethodImplementation,
        config: Config,
        forcedRegisters: Pair<Int, Int>?,
        parameterRegisterCount: Int,
        partitioned: Boolean,
        dispatcherKind: DispatcherKind,
        stateEncodingSeed: Int,
        fineRegions: Boolean = false,
        onCandidate: ((IntArray) -> Unit)? = null,
    ): SafeFlattenResult? {
        val instructions = impl.instructions.toList()
        val (stateRegister, secondRegister) = if (forcedRegisters != null) {
            forcedRegisters
        } else {
            val first = findFreeRegister(impl, instructions, parameterRegisterCount) ?: return null
            val second = findFreeRegisterExcept(impl, instructions, first, parameterRegisterCount) ?: return null
            first to second
        }
        if (dispatcherKind == DispatcherKind.IF_CHAIN && secondRegister < 0) {
            return SafeFlattenResult.Failed("dispatch-needs-second-register")
        }
        // XOR share: the switch selects on `state ^ share`, so no single register ever
        // holds the block id. It needs the second register, which the switch path may have.
        val shareState = dispatcherKind == DispatcherKind.SWITCH && secondRegister >= 0
        val stateMask = ((stateEncodingSeed ushr 3) and 0x3FFF).or(1)

        // 指令索引 ↔ 代码地址的双向映射。
        // OffsetInstruction.codeOffset 是**代码单元**偏移，不是指令条数偏移——
        // 直接当索引用会把跳转目标算错（这里踩过一次）。
        val indexToAddress = IntArray(instructions.size)
        val addressToIndex = HashMap<Int, Int>(instructions.size * 2)
        var address = 0
        instructions.forEachIndexed { index, instruction ->
            indexToAddress[index] = address
            addressToIndex[address] = index
            address += instruction.codeUnits
        }

        // 1) 切块：以"被跳转引用的地址"和"跳转指令之后"为边界。
        val leaders = linkedSetOf<Int>()
        leaders += 0
        instructions.forEachIndexed { index, instruction ->
            if (instruction is OffsetInstruction) {
                if (instruction.opcode == Opcode.FILL_ARRAY_DATA) {
                    // Straight-line data instruction: neither the payload nor the next
                    // instruction starts a new block.
                } else if (instruction.opcode in SWITCH_OPCODES) {
                    // Switch is preserved with direct edges. Its case targets do not need
                    // dispatch blocks; only the default fallthrough begins a block.
                    if (index + 1 < instructions.size) leaders += index + 1
                } else {
                    addressToIndex[indexToAddress[index] + instruction.codeOffset]?.let { leaders += it }
                    if (index + 1 < instructions.size) leaders += index + 1
                }
            }
        }
        // Exception handlers are alternate block entries; their labels must survive the
        // shared dispatcher. R8 omits move-exception when the exception object is unused,
        // so the handler may start with any instruction. An unconditional GOTO would need
        // its state assignment placed before the handler label; skip that shape for now.
        for (tryBlock in impl.tryBlocks) {
            for (handler in tryBlock.exceptionHandlers) {
                val handlerIndex = addressToIndex[handler.handlerCodeAddress]
                    ?: return safeNoOp(impl, "try-catch-layout")
                if (instructions[handlerIndex].opcode in GOTO_OPCODES) {
                    return safeNoOp(impl, "try-catch-layout")
                }
                leaders += handlerIndex
            }
        }
        val starts = leaders.filter { it in 0 until instructions.size }.sorted()
        if (starts.isEmpty()) return SafeFlattenResult.Failed("no-leaders")
        val blocks = starts.mapIndexed { order, start ->
            val end = if (order + 1 < starts.size) starts[order + 1] else instructions.size
            start to end
        }
        if (blocks.size > config.maxBlocks) return SafeFlattenResult.Failed("too-many-blocks")
        if (blocks.size < 2) return safeNoOp(impl, "single-block")
        // State values are a seeded permutation of block ids. Branch targets persist as
        // block ids for CFG reconstruction/type joins; only the encoded value goes into the
        // state register and switch payload.
        val stateValues = stateValuesFor(blocks.size, stateEncodingSeed)

        // goto 改为"设 state + goto dispatch"；条件跳转在下面展开为 fall/taken
        // 两条 state 赋值再 goto dispatch。每条改写都经过结构验证和类型验证，
        // 验证不通过则整方法原样回退，绝不产出半成品。
        val mmi = MutableMethodImplementation(impl)
        val instructionMap = IntArray(instructions.size) { it }
        fun addTracked(position: Int, instruction: BuilderInstruction) {
            mmi.addInstruction(position, instruction)
            for (i in instructionMap.indices) {
                if (instructionMap[i] >= position) instructionMap[i]++
            }
        }

        // Precompute every supported branch and its successor block IDs. Shared mode uses
        // one dispatcher for all targets. Partitioned mode groups branches by their exact
        // successor set: every source in a group originally targets *all* targets of that
        // group, so dispatch adds no new predecessor to any target. This preserves the ART
        // type joins while still routing every branch through state dispatch.
        val blockIdByStart = blocks.withIndex().associate { (id, range) -> range.first to id }
        fun blockIdOfAddress(address: Int): Int? =
            addressToIndex[address]?.let { blockIdByStart[it] }

        val branchTargets = LinkedHashMap<Int, BranchTargets>()
        for (index in instructions.indices) {
            val instruction = instructions[index]
            if (instruction !is OffsetInstruction) continue
            if (instruction.opcode in SWITCH_OPCODES) continue
            if (instruction.opcode == Opcode.FILL_ARRAY_DATA) continue
            val targetAddress = indexToAddress[index] + instruction.codeOffset
            when {
                instruction.opcode in GOTO_OPCODES -> {
                    val target = blockIdOfAddress(targetAddress)
                        ?: return safeNoOp(impl, "goto-to-non-block")
                    branchTargets[index] = BranchTargets(target, null)
                }
                instruction.isConditionalBranch() -> {
                    val taken = blockIdOfAddress(targetAddress)
                        ?: return safeNoOp(impl, "if-taken-to-non-block")
                    if (index + 1 >= instructions.size) return safeNoOp(impl, "if-fall-to-non-block")
                    val fall = blockIdOfAddress(indexToAddress[index + 1])
                        ?: return safeNoOp(impl, "if-fall-to-non-block")
                    branchTargets[index] = BranchTargets(taken, fall)
                }
                else -> return safeNoOp(impl, "unsupported-jump:${instruction.opcode}")
            }
        }
        if (branchTargets.isEmpty()) return safeNoOp(impl, "no-dispatch-target")

        val groupTargets = mutableListOf<List<Int>>()
        val groupIndexByBranch = HashMap<Int, Int>()
        if (partitioned) {
            val groupIndexByTargets = LinkedHashMap<List<Int>, Int>()
            for ((branchIndex, targets) in branchTargets) {
                val key = listOfNotNull(targets.taken, targets.fall).distinct().sorted()
                val groupIndex = groupIndexByTargets.getOrPut(key) {
                    groupTargets += key
                    groupTargets.size - 1
                }
                groupIndexByBranch[branchIndex] = groupIndex
            }
        } else {
            val allTargets = branchTargets.values
                .flatMap { listOf(it.taken) + listOfNotNull(it.fall) }
                .distinct()
                .sorted()
            groupTargets += allTargets
            branchTargets.keys.forEach { groupIndexByBranch[it] = 0 }
        }

        // 2) 追加 dispatch。主路径用 packed/sparse switch；类型验证拒绝时由 attemptFlatten
        //    用同一 group 的 if 链重试（type-conflict fallback）。switch 的默认路径进入自环，
        //    目标先指向临时 goto，完成分支改写后再修到最终块入口。
        val placeholderLabel = mmi.newLabelForIndex(0)
        // Multi-region dispatcher: a group with enough targets is split into two switch
        // regions. Falsifiable metric: the largest target set per region is at most
        // ceil(N/2), so a single region no longer fans in from every block of the group.
        val groupRegions = groupTargets.map { targets ->
            when {
                dispatcherKind == DispatcherKind.IF_CHAIN -> listOf(targets)
                // One region per target restores each target's original predecessor set
                // exactly; used only as a bounded retry when the coarser dispatcher
                // produces a register type conflict.
                fineRegions && targets.size <= FINE_REGION_MAX_TARGETS -> targets.map { listOf(it) }
                targets.size < MULTI_REGION_MIN_TARGETS -> listOf(targets)
                else -> {
                    val half = (targets.size + 1) / 2
                    listOf(targets.subList(0, half).toList(), targets.subList(half, targets.size).toList())
                }
            }
        }
        val regionIndexByGroupAndBlock: List<Map<Int, Int>> = groupRegions.map { regions ->
            buildMap {
                regions.forEachIndexed { regionIndex, region ->
                    region.forEach { blockId -> put(blockId, regionIndex) }
                }
            }
        }
        val regionEntryLabels = mutableListOf<MutableList<Label>>()
        val groupTargetGotos = mutableListOf<List<Pair<Int, MethodLocation>>>()
        if (dispatcherKind == DispatcherKind.IF_CHAIN) {
            // Legacy safety path: one state-comparison chain per group.
            val groupStartIndices = mutableListOf<Int>()
            val groupCheckIndices = mutableListOf<List<Int>>()
            groupTargets.forEach { targets ->
                groupStartIndices += mmi.instructions.size
                val checkIndices = mutableListOf<Int>()
                val targetGotos = mutableListOf<Pair<Int, MethodLocation>>()
                for (id in targets) {
                    checkIndices += mmi.instructions.size
                    mmi.addInstruction(BuilderInstruction21s(Opcode.CONST_16, secondRegister, stateValues[id]))
                    mmi.addInstruction(BuilderInstruction22t(Opcode.IF_NE, stateRegister, secondRegister, placeholderLabel))
                    val dispatchGoto = BuilderInstruction10t(Opcode.GOTO, placeholderLabel)
                    mmi.addInstruction(dispatchGoto)
                    targetGotos += id to dispatchGoto.location
                }
                groupCheckIndices += checkIndices
                groupTargetGotos += targetGotos
            }
            groupStartIndices.forEach { start ->
                regionEntryLabels += mutableListOf(mmi.newLabelForIndex(start))
            }
            groupCheckIndices.forEach { checkIndices ->
                checkIndices.forEachIndexed { i, checkIndex ->
                    val next = if (i + 1 < checkIndices.size) checkIndices[i + 1] else checkIndex
                    mmi.replaceInstruction(
                        checkIndex + 1,
                        BuilderInstruction22t(Opcode.IF_NE, stateRegister, secondRegister, mmi.newLabelForIndex(next)),
                    )
                }
            }
        } else {
            val regionPlans = groupRegions.flatMapIndexed { groupIndex, regions ->
                regions.mapIndexed { regionIndex, targets -> Triple(groupIndex, regionIndex, targets) }
            }
            regionEntryLabels += groupRegions.map { mutableListOf<Label>() }
            regionPlans.forEach { (groupIndex, regionIndex, targets) ->
                // 先按插入 switch 后的最终布局计算 payload 对齐；switch 3 code units，
                // 默认路径 1，随后是每个目标的临时 goto。
                val startAddress = mmi.instructions.sumOf { it.codeUnits }
                val groupStartIndex = mmi.instructions.size
                if (shareState) {
                    // xor 在 switch 之前：分支边跳到这里，两个 share 都已在边上赋值。
                    mmi.addInstruction(
                        groupStartIndex,
                        BuilderInstruction23x(Opcode.XOR_INT, stateRegister, stateRegister, secondRegister),
                    )
                }
                val switchIndex = mmi.instructions.size
                // Padding 让每个 group 的 payload 偏移不固定；它不改变语义，只改变布局。
                val padding = ((stateEncodingSeed ushr (8 + groupIndex * 2 + regionIndex)) and 0x7FFFFFFF) % 3
                val basePayloadAddress =
                    startAddress + (if (shareState) 3 else 0) + 3 + 1 + targets.size + padding
                val defaultPlaceholder = BuilderInstruction10x(Opcode.NOP)
                mmi.addInstruction(defaultPlaceholder)
                val defaultLabel = mmi.newLabelForIndex(defaultPlaceholder.location.index)
                val targetGotos = mutableListOf<Pair<Int, MethodLocation>>()
                val targetLabels = mutableListOf<Pair<Int, Label>>()
                for (id in targets) {
                    val goto = BuilderInstruction10t(Opcode.GOTO, placeholderLabel)
                    mmi.addInstruction(goto)
                    targetGotos += id to goto.location
                    targetLabels += id to mmi.newLabelForIndex(goto.location.index)
                }
                repeat(padding) { mmi.addInstruction(BuilderInstruction10x(Opcode.NOP)) }
                if (basePayloadAddress % 2 != 0) {
                    mmi.addInstruction(BuilderInstruction10x(Opcode.NOP))
                }
                val payloadPlaceholder = BuilderInstruction10x(Opcode.NOP)
                mmi.addInstruction(payloadPlaceholder)
                val payloadIndex = payloadPlaceholder.location.index
                val payloadLabel = mmi.newLabelForIndex(payloadIndex)

                val targetKeys = targetLabels.map { (id, label) -> stateValues[id] to label }
                val firstKey = targetKeys.minOf { it.first }
                val lastKey = targetKeys.maxOf { it.first }
                val range = lastKey - firstKey + 1
                // Budget-neutral choice: compare final payload code units. Packed is denser when
                // encoded state keys are dense; sparse avoids a huge hole table otherwise.
                val usePacked = 4 + 2 * range <= 2 + 4 * targetKeys.size
                if (usePacked) {
                    val labels = MutableList<Label>(range) { defaultLabel }
                    targetKeys.forEach { (key, label) -> labels[key - firstKey] = label }
                    mmi.replaceInstruction(payloadIndex, BuilderPackedSwitchPayload(firstKey, labels))
                } else {
                    mmi.replaceInstruction(
                        payloadIndex,
                        BuilderSparseSwitchPayload(
                            targetKeys.sortedBy { it.first }
                                .map { (key, label) -> SwitchLabelElement(key, label) },
                        ),
                    )
                }
                val switch = BuilderInstruction31t(
                    if (usePacked) Opcode.PACKED_SWITCH else Opcode.SPARSE_SWITCH,
                    stateRegister,
                    payloadLabel,
                )
                mmi.addInstruction(switchIndex, switch)
                val groupLabel = mmi.newLabelForIndex(groupStartIndex)
                // 不匹配的 state 回到本 group 的 switch（不能回到 xor，否则会重复异或），
                // 形成显式自环而不是误入目标块。
                mmi.replaceInstruction(
                    defaultPlaceholder.location.index,
                    BuilderInstruction10t(Opcode.GOTO, mmi.newLabelForIndex(switchIndex)),
                )
                regionEntryLabels[groupIndex] += groupLabel
                groupTargetGotos += targetGotos
            }
        }

        // 3) 从后往前改写跳转。倒序是为了让"插入"不影响尚未处理的更早索引。
        var rewritten = 0
        val gotoEntryLocations = HashMap<Int, MethodLocation>()
        for (index in instructions.indices.reversed()) {
            val instruction = instructions[index]
            if (instruction !is OffsetInstruction) continue
            val targets = branchTargets[index] ?: continue
            val groupIndex = groupIndexByBranch[index] ?: return safeNoOp(impl, "missing-branch-group")
            fun dispatchLabelFor(blockId: Int): Label? {
                val regionIndex = regionIndexByGroupAndBlock.getOrNull(groupIndex)?.get(blockId)
                    ?: return null
                return regionEntryLabels.getOrNull(groupIndex)?.getOrNull(regionIndex)
            }
            fun encodedState(blockId: Int): Int =
                if (shareState) stateValues[blockId] xor stateMask else stateValues[blockId]
            when {
                instruction.opcode in GOTO_OPCODES -> {
                    val dispatchLabel = dispatchLabelFor(targets.taken)
                        ?: return safeNoOp(impl, "missing-region")
                    // 先插 state 赋值，再改 goto 目标（插入会让 goto 后移一位）。
                    val stateEntry = BuilderInstruction21s(
                        Opcode.CONST_16, stateRegister, encodedState(targets.taken),
                    )
                    addTracked(index, stateEntry)
                    gotoEntryLocations[index] = stateEntry.location
                    var gotoIndex = index + 1
                    if (shareState) {
                        addTracked(
                            index + 1,
                            BuilderInstruction21s(Opcode.CONST_16, secondRegister, stateMask),
                        )
                        gotoIndex = index + 2
                    }
                    mmi.replaceInstruction(gotoIndex, BuilderInstruction10t(Opcode.GOTO, dispatchLabel))
                    rewritten++
                }
                instruction.isConditionalBranch() -> {
                    val taken = targets.taken
                    val fall = targets.fall ?: return safeNoOp(impl, "if-fall-to-non-block")
                    val fallDispatch = dispatchLabelFor(fall)
                        ?: return safeNoOp(impl, "missing-region")
                    val takenDispatch = dispatchLabelFor(taken)
                        ?: return safeNoOp(impl, "missing-region")
                    // 展开：if 的 taken 分支改成"先设 state 再进 dispatch"，
                    // 顺序按 fall 在前、taken 在后（fall 是条件不成立时的路径）。
                    val insertAt = index + 1
                    // fall 路径：设 state 后进 dispatch。
                    addTracked(
                        insertAt,
                        BuilderInstruction21s(Opcode.CONST_16, stateRegister, encodedState(fall)),
                    )
                    var position = insertAt + 1
                    if (shareState) {
                        addTracked(position, BuilderInstruction21s(Opcode.CONST_16, secondRegister, stateMask))
                        position++
                    }
                    addTracked(position, BuilderInstruction10t(Opcode.GOTO, fallDispatch))
                    position++
                    // taken 路径：同样必须先进 dispatch，否则会顺着往下执行 fall 的代码。
                    addTracked(
                        position,
                        BuilderInstruction21s(Opcode.CONST_16, stateRegister, encodedState(taken)),
                    )
                    position++
                    if (shareState) {
                        addTracked(position, BuilderInstruction21s(Opcode.CONST_16, secondRegister, stateMask))
                        position++
                    }
                    addTracked(position, BuilderInstruction10t(Opcode.GOTO, takenDispatch))
                    val takenLabel = mmi.newLabelForIndex(insertAt + if (shareState) 3 else 2)
                    mmi.replaceInstruction(index, retarget(instruction, takenLabel))
                    rewritten++
                }
            }
        }
        if (rewritten == 0) return safeNoOp(impl, "no-branch")

        // When a block starts with a GOTO, its GOTO now has an inserted state assignment
        // before it. Point every dispatch GOTO at the final block entry, never at the
        // rewritten GOTO itself.
        fun finalBlockEntryIndex(blockId: Int): Int? {
            val start = blocks[blockId].first
            val first = instructions[start]
            return if (first is OffsetInstruction && first.opcode in GOTO_OPCODES) {
                gotoEntryLocations[start]?.index
            } else {
                instructionMap[start]
            }
        }
        groupTargetGotos.forEach { targetGotos ->
            for ((id, oldDispatchGoto) in targetGotos) {
                val entryIndex = finalBlockEntryIndex(id) ?: return safeNoOp(impl, "missing-goto-entry")
                if (entryIndex !in 0 until mmi.instructions.size) {
                    return safeNoOp(impl, "invalid-block-entry")
                }
                mmi.replaceInstruction(
                    oldDispatchGoto.index,
                    BuilderInstruction10t(Opcode.GOTO, mmi.newLabelForIndex(entryIndex)),
                )
            }
        }

        onCandidate?.invoke(instructionMap)
        return SafeFlattenResult.Ok(mmi, blocks.size, partitioned = partitioned)
    }


    private fun sameInstructionLayout(
        original: MethodImplementation,
        widened: MethodImplementation,
    ): Boolean {
        val a = original.instructions.iterator()
        val b = widened.instructions.iterator()
        while (a.hasNext() && b.hasNext()) {
            if (a.next().codeUnits != b.next().codeUnits) return false
        }
        return !a.hasNext() && !b.hasNext()
    }

    private data class BranchTargets(val taken: Int, val fall: Int?)

    private enum class DispatcherKind { SWITCH, IF_CHAIN }

    private val GOTO_OPCODES = setOf(Opcode.GOTO, Opcode.GOTO_16, Opcode.GOTO_32)
    private val SWITCH_OPCODES = setOf(Opcode.PACKED_SWITCH, Opcode.SPARSE_SWITCH)

    private fun OffsetInstruction.isConditionalBranch(): Boolean = when (opcode) {
        Opcode.IF_EQZ, Opcode.IF_NEZ, Opcode.IF_LTZ, Opcode.IF_GEZ, Opcode.IF_GTZ, Opcode.IF_LEZ,
        Opcode.IF_EQ, Opcode.IF_NE, Opcode.IF_LT, Opcode.IF_GE, Opcode.IF_GT, Opcode.IF_LE,
        -> true
        else -> false
    }

    /** 重建一条条件跳转，只把目标换成新 label。 */
    private fun retarget(instruction: OffsetInstruction, label: Label): BuilderInstruction = when (instruction) {
        is org.jf.dexlib2.iface.instruction.formats.Instruction21t ->
            BuilderInstruction21t(instruction.opcode, instruction.registerA, label)
        is org.jf.dexlib2.iface.instruction.formats.Instruction22t ->
            BuilderInstruction22t(instruction.opcode, instruction.registerA, instruction.registerB, label)
        else -> error("unexpected branch format: ${instruction.opcode}")
    }

    /** 找第二个空闲寄存器（dispatch 的临时比较用），排除已占用的 [taken]。 */

    /**
     * 一个寄存器在方法里被当作哪些"种类"用过；返回 true = 混用（平坦化不安全）。
     *
     * 这是对 ART 类型合并的**保守近似**：只要发现同一寄存器既当 narrow 又当 wide/ref，
     * 就放弃这个方法。宁可少平坦化，也不产出 VerifyError。
     */
    private fun hasMixedRegisterKinds(
        impl: org.jf.dexlib2.iface.MethodImplementation,
        instructions: List<Instruction>,
    ): Boolean {
        val kinds = IntArray(impl.registerCount)
        for (instruction in instructions) {
            val methodRef = (instruction as? ReferenceInstruction)?.reference as? MethodReference
            if (methodRef != null && instruction.opcode.name.startsWith("invoke-")) {
                recordInvokeKinds(instruction, methodRef, kinds)
                continue
            }
            val kind = kindOf(instruction)
            if (kind < 0) continue
            for (r in registerOperands(instruction)) {
                if (r in kinds.indices) kinds[r] = kinds[r] or (1 shl kind)
            }
        }
        return kinds.any { Integer.bitCount(it) > 1 }
    }

    /**
     * invoke 的参数种类按**方法签名**判定（而不是按 opcode 名字猜）——
     * `invoke-*` 既可能传 int 也可能传引用，之前整类跳过，等于漏判。
     * 宽类型（J/D）占两个寄存器，两个都要记。
     */
    private fun recordInvokeKinds(
        instruction: Instruction,
        reference: MethodReference,
        kinds: IntArray,
    ) {
        val regs = registerOperands(instruction)
        if (regs.isEmpty()) return
        val isStatic = instruction.opcode.name.startsWith("invoke-static")
        var index = 0
        if (!isStatic) {
            mark(kinds, regs[0], KIND_REF)
            index = 1
        }
        for (type in reference.parameterTypes) {
            if (index >= regs.size) break
            val kind = when {
                type == "J" || type == "D" -> KIND_WIDE
                type.startsWith("L") || type.startsWith("[") -> KIND_REF
                else -> KIND_NARROW
            }
            mark(kinds, regs[index], kind)
            if (kind == KIND_WIDE && index + 1 < regs.size) {
                mark(kinds, regs[index + 1], KIND_WIDE)
            }
            index += if (kind == KIND_WIDE) 2 else 1
        }
    }

    private fun mark(kinds: IntArray, register: Int, kind: Int) {
        if (register in kinds.indices) kinds[register] = kinds[register] or (1 shl kind)
    }

    private const val KIND_NARROW = 0
    private const val KIND_WIDE = 1
    private const val KIND_REF = 2

    /** 0 = narrow(int 类)，1 = wide(long/double 占两格)，2 = ref，-1 = 不参与判断。 */
    private fun kindOf(instruction: Instruction): Int {
        val name = instruction.opcode.name
        return when {
            // invoke 的参数类型要看方法签名，这里不判（宁可漏判也不误杀）。
            name.startsWith("invoke-") -> -1
            name.contains("-wide") || name.contains("long") || name.contains("double") ||
                name.startsWith("const-wide") -> 1
            name.contains("-object") || name.startsWith("const-string") ||
                name.startsWith("move-object") || name == "const-class" ||
                name == "check-cast" || name == "instance-of" ||
                name == "new-instance" || name == "new-array" ||
                name.startsWith("filled-new-array") || name == "array-length" ||
                name == "fill-array-data" || name == "move-exception" || name == "throw" ||
                name.startsWith("monitor-") -> 2
            else -> 0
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

    /** DEX formats whose register fields are only 4 bits wide (v0-v15). */
    private val NARROW_FORMATS = setOf(
        org.jf.dexlib2.Format.Format12x,
        org.jf.dexlib2.Format.Format11n,
        org.jf.dexlib2.Format.Format22c,
        org.jf.dexlib2.Format.Format22t,
        org.jf.dexlib2.Format.Format35c,
        org.jf.dexlib2.Format.Format45cc,
    )

    /** Highest register referenced by a 4-bit register encoding, or -1 if there is none. */
    private fun narrowRegisterMax(impl: MethodImplementation): Int {
        var max = -1
        for (instruction in impl.instructions) {
            if (instruction.opcode.format !in NARROW_FORMATS) continue
            for (register in registerOperands(instruction)) {
                if (register > max) max = register
            }
        }
        return max
    }

    /**
     * Widen [impl] by [extra] registers and return the widened method with the first
     * register of the new range.
     *
     * The bottom insertion is tried first so the common layout is unchanged. When it would
     * push a 4-bit register encoding above v15, search upward from just above the highest
     * narrow operand: registers below the insertion point keep their number, which is what
     * makes the narrow encodings stay valid. [maxBase] bounds the new range for callers whose
     * own inserted instructions still use 4-bit encodings (switch lowering's if-eq chain).
     */
    private fun widenWithTemps(
        impl: MethodImplementation,
        extra: Int,
        parameterRegisterCount: Int,
        maxBase: Int = Int.MAX_VALUE,
    ): Pair<MutableMethodImplementation, Int>? {
        DexRegisterRemapper.widen(impl, extra)?.let { return it to 0 }
        val parameterStart = (impl.registerCount - parameterRegisterCount).coerceAtLeast(0)
        val narrowMax = narrowRegisterMax(impl)
        val limit = minOf(parameterStart, maxBase)
        var point = (narrowMax + 1).coerceAtLeast(1)
        while (point <= limit) {
            DexRegisterRemapper.widen(impl, extra, point)?.let { return it to point }
            point++
        }
        return null
    }

    private fun findFreeRegisterExcept(
        impl: org.jf.dexlib2.iface.MethodImplementation,
        instructions: List<Instruction>,
        taken: Int,
        parameterRegisterCount: Int,
    ): Int? {
        val used = usedRegisters(impl, instructions, parameterRegisterCount)
        for (r in impl.registerCount - 1 downTo 0) {
            if (r != taken && (r >= used.size || !used[r])) return r
        }
        return null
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
        parameterRegisterCount: Int,
    ): Int? {
        val used = usedRegisters(impl, instructions, parameterRegisterCount)
        for (r in impl.registerCount - 1 downTo 0) {
            if (!used[r]) return r
        }
        return null
    }

    private fun usedRegisters(
        impl: org.jf.dexlib2.iface.MethodImplementation,
        instructions: List<Instruction>,
        parameterRegisterCount: Int,
    ): BooleanArray {
        val used = BooleanArray(impl.registerCount)
        // Never allocate a state register over a method parameter (including this and
        // both halves of J/D parameters). The old code only looked at explicit
        // instruction operands, so high halves were considered free.
        val parameterStart = (impl.registerCount - parameterRegisterCount).coerceAtLeast(0)
        for (r in parameterStart until impl.registerCount) used[r] = true
        fun mark(register: Int) {
            if (register !in used.indices) return
            used[register] = true
            // A wide value's high half may never appear explicitly in the instruction.
            // Mark it conservatively for every operand; this can over-approximate
            // narrow operands, but never under-approximates a wide pair.
            if (register + 1 in used.indices) used[register + 1] = true
        }
        instructions.forEach { instruction ->
            if (instruction is OneRegisterInstruction) mark(instruction.registerA)
            if (instruction is TwoRegisterInstruction) {
                mark(instruction.registerA)
                mark(instruction.registerB)
            }
            if (instruction is ThreeRegisterInstruction) {
                mark(instruction.registerA)
                mark(instruction.registerB)
                mark(instruction.registerC)
            }
            if (instruction is FiveRegisterInstruction) {
                val regs = intArrayOf(
                    instruction.registerC, instruction.registerD, instruction.registerE,
                    instruction.registerF, instruction.registerG,
                )
                for (i in 0 until instruction.registerCount) mark(regs[i])
            }
            if (instruction is RegisterRangeInstruction) {
                for (r in instruction.startRegister until instruction.startRegister + instruction.registerCount) {
                    mark(r)
                }
            }
        }
        return used
    }
}

/**
 * Wraps a register-widened implementation while retaining the source try/catch table.
 * The code addresses are valid because [DexRegisterRemapper] never changes instruction
 * widths; callers verify that invariant before constructing this wrapper.
 */
private class TryBlockPreservingImplementation(
    private val delegate: MethodImplementation,
    private val sourceTryBlocks: List<TryBlock<out ExceptionHandler>>,
) : MethodImplementation {
    override fun getRegisterCount(): Int = delegate.registerCount
    override fun getInstructions(): Iterable<Instruction> = delegate.instructions
    override fun getTryBlocks(): List<TryBlock<out ExceptionHandler>> = sourceTryBlocks
    override fun getDebugItems(): Iterable<DebugItem> = delegate.debugItems
}
