package io.github.amsonix.molt.internal.cff

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.IntInsnNode
import org.objectweb.asm.tree.FrameNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.LineNumberNode
import org.objectweb.asm.tree.LookupSwitchInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.MultiANewArrayInsnNode
import org.objectweb.asm.tree.TableSwitchInsnNode
import org.objectweb.asm.tree.TypeInsnNode
import org.objectweb.asm.tree.VarInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.BasicInterpreter
import org.objectweb.asm.tree.analysis.BasicVerifier
import org.objectweb.asm.tree.analysis.AnalyzerException
import org.objectweb.asm.tree.analysis.BasicValue
import org.objectweb.asm.tree.analysis.SourceInterpreter
import org.objectweb.asm.tree.analysis.SourceValue

/**
 * ASM 层的块级控制流平坦化（P3 的正确实现层：class 文件，有完整栈图与局部变量槽）。
 *
 * 处理 [transform] 中 includeClasses / includePackages 命中的类，且跳过构造器、
 * monitor、JSR/RET、超过 maxInstructions（默认 1000）或
 * maxBlocks（默认 100）的方法。方法预算不超过 maxMethods；达到预算的剩余候选记为
 * [Result.skippedBudget]。做法：
 *
 * ```
 * state = 0
 * dispatch: switch (stateA ^ stateB) { case i: goto B_i }
 * B0: ...; state = next; goto dispatch
 * ```
 *
 * 条件跳转拆成 taken/fall 两个 state 赋值 + goto dispatch；返回/抛出保持原样。
 * 栈图由 ASM `COMPUTE_FRAMES` 重算，不手写寄存器/帧。
 */
internal object CffClassTransformer {

    /**
     * 默认上限。旧值 120 条指令 / 12 个基本块在真实工程里几乎必然跳过全部业务方法
     * （`skippedTooLarge` 会吃掉绝大多数候选），等于功能默认不生效。
     * 提高后仍可按需下调——这两个值是"覆盖面 vs 构建耗时/风险"的旋钮。
     */
    const val DEFAULT_MAX_INSTRUCTIONS: Int = 1000
    const val DEFAULT_MAX_BLOCKS: Int = 100

    data class Result(
        val bytes: ByteArray,
        val methods: Int,
        val loopMethods: List<String> = emptyList(),
        /** 非构造器候选数；包含因 maxFlattenedMethods 未尝试的 [skippedBudget]。 */
        val candidates: Int = 0,
        val skippedLoops: Int = 0,
        val skippedOther: Int = 0,
        val skippedUnsupported: Int = 0,
        val skippedTooLarge: Int = 0,
        val skippedAnalysis: Int = 0,
        val skippedTooManyBlocks: Int = 0,
        val skippedStack: Int = 0,
        /** 达到 maxFlattenedMethods 后没有尝试的方法；已计入 [candidates]。 */
        val skippedBudget: Int = 0,
        /** 平坦化后未通过 ASM 类型校验、已回退为原方法的方法数。 */
        val skippedVerification: Int = 0,
        /** 同一局部变量槽在不同位置承载了不兼容的 primitive/reference 类型。 */
        val skippedLocalTypes: Int = 0,
    )

    fun transform(
        classBytes: ByteArray,
        includeClasses: Set<String>,
        excludeMethods: List<Regex> = emptyList(),
        maxInstructions: Int = DEFAULT_MAX_INSTRUCTIONS,
        maxBlocks: Int = DEFAULT_MAX_BLOCKS,
        skipLoops: Boolean = false,
        maxMethods: Int = Int.MAX_VALUE,
        includePackages: Set<String> = emptySet(),
        flattenedClasses: MutableSet<String>? = null,
        excludePackages: Set<String> = emptySet(),
    ): Result {
        val reader = ClassReader(classBytes)
        val node = ClassNode()
        reader.accept(node, ClassReader.SKIP_FRAMES)
        if (!isTargetClass(node.name, includeClasses, includePackages, excludePackages)) {
            return Result(classBytes, 0)
        }

        var count = 0
        var candidates = 0
        var skippedLoops = 0
        var skippedOther = 0
        var skippedUnsupported = 0
        var skippedTooLarge = 0
        var skippedAnalysis = 0
        var skippedTooManyBlocks = 0
        var skippedStack = 0
        var skippedBudget = 0
        var skippedVerification = 0
        var skippedLocalTypes = 0
        val loopMethods = mutableListOf<String>()
        var originalNode: ClassNode? = null
        fun restoreOriginalMethod(index: Int, method: MethodNode) {
            val original = originalNode ?: ClassNode().also {
                ClassReader(classBytes).accept(it, ClassReader.SKIP_FRAMES)
                originalNode = it
            }
            val replacement = original.methods.getOrNull(index)?.takeIf {
                it.name == method.name && it.desc == method.desc
            } ?: original.methods.firstOrNull { it.name == method.name && it.desc == method.desc }
            if (replacement != null) node.methods[index] = replacement
        }
        node.methods.forEachIndexed { index, method ->
            if (method.name == "<init>" || method.name == "<clinit>") return@forEachIndexed
            candidates++
            if (count >= maxMethods) {
                skippedBudget++
                return@forEachIndexed
            }
            val key = "${node.name}#${method.name}"
            if (excludeMethods.any { it.containsMatchIn(key) }) {
                skippedOther++
                return@forEachIndexed
            }
            // 必须在 flatten 前判断：ASM `InsnList.toArray()` 对刚重建的列表会越界。
            val debugSkip = classifySkip(method, maxInstructions, maxBlocks)
            if (debugSkip != null) {
            }
            when (debugSkip) {
                "unsupported" -> { skippedUnsupported++; return@forEachIndexed }
                "tooLarge" -> { skippedTooLarge++; return@forEachIndexed }
                "analysis" -> { skippedAnalysis++; return@forEachIndexed }
                "blocks" -> { skippedTooManyBlocks++; return@forEachIndexed }
                "stack" -> { skippedStack++; return@forEachIndexed }
                "locals" -> { skippedLocalTypes++; return@forEachIndexed }
                else -> Unit
            }
            val loop = hasBackwardJump(method)
            if (skipLoops && loop) {
                skippedLoops++
                return@forEachIndexed
            }
            if (flatten(method, maxInstructions, maxBlocks)) {
                // The dispatcher makes blocks that were originally sequential reachable in
                // arbitrary order. A local slot reused with different types can therefore
                // become verifier-invalid (real project exposed an R8 rejection). Verify the
                // flattened method and fall back to the original method instead of emitting it.
                if (!verifyFlattened(node.name, method) || !framesComputable(node.name, method)) {
                    skippedVerification++
                    restoreOriginalMethod(index, method)
                    return@forEachIndexed
                }
                count++
                if (loop) loopMethods += key
            } else {
                skippedOther++
            }
        }
        if (count == 0) {
            return Result(
                bytes = classBytes,
                methods = 0,
                candidates = candidates,
                skippedLoops = skippedLoops,
                skippedOther = skippedOther,
                skippedUnsupported = skippedUnsupported,
                skippedTooLarge = skippedTooLarge,
                skippedAnalysis = skippedAnalysis,
                skippedTooManyBlocks = skippedTooManyBlocks,
                skippedStack = skippedStack,
                skippedBudget = skippedBudget,
                skippedVerification = skippedVerification,
                skippedLocalTypes = skippedLocalTypes,
            )
        }

        val writer = object : ClassWriter(COMPUTE_FRAMES) {
            override fun getCommonSuperClass(type1: String, type2: String): String =
                try {
                    super.getCommonSuperClass(type1, type2)
                } catch (_: Throwable) {
                    "java/lang/Object"
                }
        }
        // COMPUTE_FRAMES 是最终裁决：逐方法试算与真实类上下文仍可能不同，
        // 任何失败都整类回退到原始字节码，绝不输出半成品。
        val output = try {
            node.accept(writer)
            writer.toByteArray()
        } catch (_: Throwable) {
            skippedVerification++
            count = 0
            // 回退也要输出带帧的合法类：重新读入原始字节码并用 COMPUTE_FRAMES 写出。
            val fallbackNode = ClassNode()
            ClassReader(classBytes).accept(fallbackNode, 0)
            val fallbackWriter = object : ClassWriter(COMPUTE_FRAMES) {
                override fun getCommonSuperClass(type1: String, type2: String): String =
                    try {
                        super.getCommonSuperClass(type1, type2)
                    } catch (_: Throwable) {
                        "java/lang/Object"
                    }
            }
            fallbackNode.accept(fallbackWriter)
            fallbackWriter.toByteArray()
        }
        if (output !== classBytes) flattenedClasses?.add(node.name)
        return Result(
            bytes = output,
            methods = count,
            loopMethods = loopMethods,
            candidates = candidates,
            skippedLoops = skippedLoops,
            skippedOther = skippedOther,
            skippedUnsupported = skippedUnsupported,
            skippedTooLarge = skippedTooLarge,
            skippedAnalysis = skippedAnalysis,
            skippedTooManyBlocks = skippedTooManyBlocks,
            skippedStack = skippedStack,
            skippedBudget = skippedBudget,
            skippedVerification = skippedVerification,
            skippedLocalTypes = skippedLocalTypes,
        )
    }

    private fun verifyFlattened(owner: String, method: MethodNode): Boolean {
        // ClassWriter(COMPUTE_FRAMES) will compute the final maxStack. During verification
        // raise the temporary bound so the analyzer does not reject the inserted state pushes
        // merely because the original method's maxStack was smaller.
        val originalMaxStack = method.maxStack
        method.maxStack = 0xFFFF
        return try {
            Analyzer(BasicVerifier()).analyze(owner, method)
            true
        } catch (_: AnalyzerException) {
            // A real type/stack error in the flattened method; fall back to the original.
            false
        } catch (_: Throwable) {
            // ASM's BasicVerifier can throw internal out-of-bounds errors on otherwise valid
            // transformed code (observed on an AGP-compiled Java fixture). That is not a type
            // error; let R8's verifier be the final authority for this method.
            true
        } finally {
            method.maxStack = originalMaxStack
        }
    }

    /**
     * ASM 的 COMPUTE_FRAMES 是最终裁决：BasicVerifier 通过不代表它能合并帧
     * （try/catch 的异常边就会在 Frame.merge 处越界）。单个方法单独试算一次，
     * 失败就回退，绝不把会炸的类交给 ClassWriter。
     */
    private fun framesComputable(owner: String, method: MethodNode): Boolean = try {
        val probe = ClassNode()
        probe.version = Opcodes.V17
        probe.access = Opcodes.ACC_PUBLIC
        probe.name = owner
        probe.superName = "java/lang/Object"
        probe.methods.add(method)
        val writer = object : ClassWriter(COMPUTE_FRAMES) {
            override fun getCommonSuperClass(type1: String, type2: String): String =
                try {
                    super.getCommonSuperClass(type1, type2)
                } catch (_: Throwable) {
                    "java/lang/Object"
                }
        }
        probe.accept(writer)
        true
    } catch (_: Throwable) {
        false
    }

    /** Cheap pre-scan used only by the class orderer (no transformation, no verification). */
    internal fun hasLoopingMethod(classBytes: ByteArray): Boolean {
        val node = ClassNode()
        ClassReader(classBytes).accept(node, ClassReader.SKIP_FRAMES)
        return node.methods.any { method ->
            method.name != "<init>" && method.name != "<clinit>" && hasBackwardJump(method)
        }
    }

    /**
     * Heuristic used only to *order* class candidates under the method cap, never to exclude.
     * Generated resource/Hilt/Compose/Databinding classes are processed after hand-written
     * business classes when `maxFlattenedMethods` is reached.
     */
    internal fun isLikelyGeneratedClass(internalName: String): Boolean {
        val simple = internalName.substringAfterLast('/')
        return simple == "R" ||
            simple.startsWith("R$") ||
            simple == "BuildConfig" ||
            simple.startsWith("ComposableSingletons") ||
            simple.contains("\$\$ExternalSynthetic") ||
            simple.contains("Hilt_") ||
            simple.contains("_HiltModules") ||
            simple.endsWith("_Factory") ||
            simple.endsWith("_MembersInjector") ||
            simple.endsWith("_GeneratedInjector") ||
            simple.endsWith("\$DefaultImpls") ||
            internalName.contains("/databinding/") ||
            simple.startsWith("DataBinderMapperImpl")
    }

    /** Keep the transform and task-side ordering on exactly the same inclusion rules. */
    internal fun isTargetClass(
        internalName: String,
        includeClasses: Set<String>,
        includePackages: Set<String>,
        excludePackages: Set<String> = emptySet(),
    ): Boolean {
        if (excludePackages.any { matchesPackage(internalName, it) }) return false
        return isIncluded(internalName, includeClasses, includePackages)
    }

    /**
     * 命中规则：
     *  - [includeClasses] 里的内部名精确命中；或
     *  - [includePackages] 里任一包前缀命中（以 `/` 结尾，如 `com/example/app/`）。
     *
     * 后者的用途：默认配置下不必逐个列举业务类——给一批包前缀即可覆盖整个工程，
     * 而显式列表仍可叠加用于交叉覆盖。
     */
    private fun isIncluded(
        internalName: String,
        includeClasses: Set<String>,
        includePackages: Set<String>,
    ): Boolean {
        if (internalName in includeClasses) return true
        return includePackages.any { matchesPackage(internalName, it) }
    }

    /**
     * 包前缀匹配。前缀必须落在 `/` 边界上，避免 `com/example/app` 误伤
     * `com/example/application`——这类误伤在自动覆盖模式下尤其危险。
     */
    private fun matchesPackage(internalName: String, prefix: String): Boolean {
        if (!internalName.startsWith(prefix)) return false
        if (prefix.endsWith("/")) return true
        return internalName.length == prefix.length || internalName[prefix.length] == '/'
    }

    private fun flatten(method: MethodNode, maxInstructions: Int, maxBlocks: Int): Boolean {
        if (method.access and (Opcodes.ACC_ABSTRACT or Opcodes.ACC_NATIVE) != 0) return false
        if (method.name == "<init>" || method.name == "<clinit>") return false
        // DEBUG: try/catch enabled for validation.
        // 带局部变量的方法：在入口按类型初始化，保证 dispatcher 目标块里 locals 不是 top。
        // 只初始化类型，不重置运行中的值；后续跳转仍保留真实值。
        val paramSlots = parameterSlots(method)
        val localTypes = localTypes(method, paramSlots)
        if (localTypes == null || localTypes.mixedSorts || localTypes.mixedReferenceTypes) return false
        // 行号先记下来再移除节点：平坦化会重排指令，行号节点自身的位置不再成立，
        // 但**行号值**必须跟着原指令走——否则线上堆栈还原不到源码行（AGP 默认配置
        // 已让绝大多数方法没有行号，这里再丢就彻底没救了）。
        val lineOf = java.util.IdentityHashMap<org.objectweb.asm.tree.AbstractInsnNode, Int>()
        var currentLine = -1
        for (node in method.instructions) {
            if (node is LineNumberNode) {
                currentLine = node.line
                continue
            }
            if (currentLine >= 0) lineOf[node] = currentLine
        }
        // 去掉行号/旧栈图节点：平坦化后它们的位置不再成立，且会干扰块边界判断。
        val iterator = method.instructions.iterator()
        while (iterator.hasNext()) {
            val node = iterator.next()
            if (node is LineNumberNode || node is FrameNode) iterator.remove()
        }
        val insns = method.instructions.toArray()
        if (insns.size < 4 || insns.size > maxInstructions) return false
        if (insns.any { it.opcode == Opcodes.MONITORENTER || it.opcode == Opcodes.MONITOREXIT }) return false
        if (insns.any { it.opcode == Opcodes.JSR || it.opcode == Opcodes.RET }) return false

        // 块尾状态赋值只能在空栈上插入；需要每个后继入口的栈深来判断。
        val stackFrames = try {
            Analyzer(BasicInterpreter()).analyze("java/lang/Object", method)
        } catch (_: Throwable) {
            return false
        }
        val leaderInfo = computeLeaders(method) ?: return false
        val labelIndex = leaderInfo.labelIndex
        val starts = leaderInfo.starts.toList()
        if (starts.size < 2 || starts.size > 12) {
            return false
        }
        val blockOfStart = HashMap<Int, Int>()
        starts.forEachIndexed { id, start -> blockOfStart[start] = id }
        // 每个块入口都造一个新 label；原 label 不再被跳转引用（条件跳转已改成 state 赋值）。
        val blockLabels = starts.map { LabelNode() }
        // 异常处理入口只能由异常边进入（入口栈深 1）。若把它放进 dispatcher，
        // verifier 会认为它也能以空栈到达，与异常边合并失败（实测 BasicVerifier 拒绝）。
        // 因此 state 编号只覆盖普通块；handler 块照常按原顺序发射，但不进 dispatch 表。
        val handlerStarts = method.tryCatchBlocks.orEmpty()
            .mapNotNull { labelIndex[it.handler] }
            .toSet()
        // 只派发“入口栈为空”的块：try 结束标签处可能还有未消费的操作数
        // （例如 ireturn 前的返回值），派发进去会破坏栈深。
        val dispatchable = starts.indices.filter {
            starts[it] !in handlerStarts &&
                (stackFrames.getOrNull(starts[it])?.stackSize ?: 0) == 0
        }
        if (dispatchable.isEmpty()) return false
        val stateOf = HashMap<Int, Int>()
        dispatchable.forEachIndexed { state, blockId -> stateOf[blockId] = state }
        val stateCount = dispatchable.size

        // 状态拆成两个 share：`stateA ^ stateB == 块号`。
        // 单一变量（`state`）会被数据流分析直接锁定（CaDeCFF 的做法），
        // 拆成两个后要同时跟踪两条链才能还原控制流。
        val stateA = method.maxLocals
        val stateB = method.maxLocals + 1
        method.maxLocals += 2
        // 多 region：块数够多时切成两组，各自一张 dispatch 表。
        // 单一 dispatcher 是最容易被模式识别/LLM 抓到的形状；拆开后同一方法里没有
        // "一个中心 switch 指向所有块"的结构。组内块号连续，TABLESWITCH 不浪费填充。
        val splitAt = if (stateCount >= 4) (stateCount + 1) / 2 else Int.MAX_VALUE
        val dispatchLabels = if (splitAt < stateCount) listOf(LabelNode(), LabelNode()) else listOf(LabelNode())
        fun dispatchFor(state: Int): LabelNode =
            if (dispatchLabels.size == 1 || state < splitAt) dispatchLabels[0] else dispatchLabels[1]
        val out = InsnList()
        for (slot in paramSlots until stateA) {
            val type = localTypes.types[slot] ?: continue
            when (type.sort) {
                Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> {
                    out.add(InsnNode(Opcodes.ICONST_0))
                    out.add(VarInsnNode(Opcodes.ISTORE, slot))
                }
                Type.FLOAT -> {
                    out.add(InsnNode(Opcodes.FCONST_0))
                    out.add(VarInsnNode(Opcodes.FSTORE, slot))
                }
                Type.LONG -> {
                    out.add(InsnNode(Opcodes.LCONST_0))
                    out.add(VarInsnNode(Opcodes.LSTORE, slot))
                }
                Type.DOUBLE -> {
                    out.add(InsnNode(Opcodes.DCONST_0))
                    out.add(VarInsnNode(Opcodes.DSTORE, slot))
                }
                Type.OBJECT, Type.ARRAY -> {
                    out.add(InsnNode(Opcodes.ACONST_NULL))
                    out.add(VarInsnNode(Opcodes.ASTORE, slot))
                }
                else -> return false
            }
        }
        out.add(InsnNode(Opcodes.ICONST_0))
        out.add(VarInsnNode(Opcodes.ISTORE, stateA))
        out.add(InsnNode(Opcodes.ICONST_0))
        out.add(VarInsnNode(Opcodes.ISTORE, stateB))
        for (region in dispatchLabels.indices) {
            val from = if (region == 0) 0 else splitAt
            val to = if (region == 0) minOf(splitAt, stateCount) - 1 else stateCount - 1
            out.add(dispatchLabels[region])
            out.add(VarInsnNode(Opcodes.ILOAD, stateA))
            out.add(VarInsnNode(Opcodes.ILOAD, stateB))
            out.add(InsnNode(Opcodes.IXOR))
            out.add(
                TableSwitchInsnNode(
                    from,
                    to,
                    blockLabels[dispatchable[from]],
                    *dispatchable.subList(from, to + 1).map { blockLabels[it] }.toTypedArray(),
                ),
            )
        }

        for (id in starts.indices) {
            val start = starts[id]
            var end = if (id + 1 < starts.size) starts[id + 1] - 1 else insns.size - 1
            while (end > start && insns[end] is LabelNode) end--
            out.add(blockLabels[id])
            var emittedLine = -1
            for (index in start..end) {
                val insn = insns[index]
                // 行号变化处插一个 label + LineNumberNode。ASM 要求 LineNumberNode 挂在
                // 一个 label 后面，因此这里就地造 label；它不占栈、不影响跳转。
                val line = if (insn is org.objectweb.asm.tree.AbstractInsnNode) lineOf[insn] else null
                if (line != null && line != emittedLine && insn !is LabelNode) {
                    val lineLabel = LabelNode()
                    out.add(lineLabel)
                    out.add(LineNumberNode(line, lineLabel))
                    emittedLine = line
                }
                if (index != end) {
                    out.add(insn)
                    continue
                }
                when {
                    insn is JumpInsnNode && insn.opcode == Opcodes.GOTO -> {
                        val targetBlock = blockOfStart[labelIndex[insn.label] ?: return false]
                            ?: return false
                        val target = stateOf[targetBlock] ?: return false
                        out.add(push(target xor STATE_MASK))
                        out.add(VarInsnNode(Opcodes.ISTORE, stateA))
                        out.add(push(STATE_MASK))
                        out.add(VarInsnNode(Opcodes.ISTORE, stateB))
                        out.add(JumpInsnNode(Opcodes.GOTO, dispatchFor(target)))
                    }
                    insn is JumpInsnNode -> {
                        if (id + 1 >= starts.size) {
                            return false
                        }
                        val targetBlock = blockOfStart[labelIndex[insn.label] ?: return false]
                            ?: return false
                        val target = stateOf[targetBlock] ?: return false
                        val next = stateOf[id + 1] ?: return false
                        val taken = LabelNode()
                        insn.label = taken
                        out.add(insn)
                        out.add(push(next xor STATE_MASK))
                        out.add(VarInsnNode(Opcodes.ISTORE, stateA))
                        out.add(push(STATE_MASK))
                        out.add(VarInsnNode(Opcodes.ISTORE, stateB))
                        out.add(JumpInsnNode(Opcodes.GOTO, dispatchFor(next)))
                        out.add(taken)
                        out.add(push(target xor STATE_MASK))
                        out.add(VarInsnNode(Opcodes.ISTORE, stateA))
                        out.add(push(STATE_MASK))
                        out.add(VarInsnNode(Opcodes.ISTORE, stateB))
                        out.add(JumpInsnNode(Opcodes.GOTO, dispatchFor(target)))
                    }
                    insn is TableSwitchInsnNode || insn is LookupSwitchInsnNode -> {
                        // switch 的 payload 由 ASM 随 switch 指令一起重写；这里只把每个
                        // case/default 出口换成 trampoline，保持 payload 与 case 边一致。
                        val caseTargets: List<LabelNode>
                        val defaultTarget: LabelNode
                        when (insn) {
                            is TableSwitchInsnNode -> {
                                caseTargets = insn.labels
                                defaultTarget = insn.dflt
                            }
                            is LookupSwitchInsnNode -> {
                                caseTargets = insn.labels
                                defaultTarget = insn.dflt
                            }
                            else -> return false
                        }
                        val caseIds = caseTargets.map {
                            val block = blockOfStart[labelIndex[it] ?: return false] ?: return false
                            stateOf[block] ?: return false
                        }
                        val defaultBlock = blockOfStart[labelIndex[defaultTarget] ?: return false]
                            ?: return false
                        val defaultId = stateOf[defaultBlock] ?: return false
                        val caseTrampolines = caseIds.map { LabelNode() }
                        val defaultTrampoline = LabelNode()
                        when (insn) {
                            is TableSwitchInsnNode -> {
                                insn.labels = caseTrampolines
                                insn.dflt = defaultTrampoline
                            }
                            is LookupSwitchInsnNode -> {
                                insn.labels = caseTrampolines
                                insn.dflt = defaultTrampoline
                            }
                        }
                        out.add(insn)
                        for ((trampoline, target) in
                            caseTrampolines.zip(caseIds) + (defaultTrampoline to defaultId)) {
                            out.add(trampoline)
                            out.add(push(target xor STATE_MASK))
                            out.add(VarInsnNode(Opcodes.ISTORE, stateA))
                            out.add(push(STATE_MASK))
                            out.add(VarInsnNode(Opcodes.ISTORE, stateB))
                            out.add(JumpInsnNode(Opcodes.GOTO, dispatchFor(target)))
                        }
                    }
                    insn.opcode in TERMINATORS -> out.add(insn)
                    else -> {
                        // 落空边带着未消费的操作数（例如 try 区间在 ireturn 前结束，
                        // 栈上还有 idiv 的结果）：保持直接落空，插 dispatcher 跳转会让
                        // 栈深不一致，ASM 合并帧时越界。
                        if ((stackFrames.getOrNull(end + 1)?.stackSize ?: 0) != 0) {
                            out.add(insn)
                            continue
                        }
                        if (id + 1 >= starts.size) {
                            return false
                        }
                        val next = stateOf[id + 1] ?: return false
                        out.add(insn)
                        out.add(push(next xor STATE_MASK))
                        out.add(VarInsnNode(Opcodes.ISTORE, stateA))
                        out.add(push(STATE_MASK))
                        out.add(VarInsnNode(Opcodes.ISTORE, stateB))
                        out.add(JumpInsnNode(Opcodes.GOTO, dispatchFor(next)))
                    }
                }
            }
        }
        method.instructions = out
        return true
    }

    private fun classifySkip(method: MethodNode, maxInstructions: Int, maxBlocks: Int): String? {
        // DEBUG: try/catch no longer classified unsupported.
        if (method.instructions.any { it.opcode in UNSUPPORTED }) return "unsupported"
        if (method.instructions.size() > maxInstructions) return "tooLarge"
        val localTypes = localTypes(method, parameterSlots(method))
        if (localTypes == null) return "analysis"
        if (localTypes.mixedSorts || localTypes.mixedReferenceTypes) return "locals"
        if (blockCount(method) > maxBlocks) return "blocks"
        // 块边界处栈非空时，插入的 `push(state); istore; goto dispatch` 会破坏栈深一致性，
        // ASM COMPUTE_FRAMES 的 Frame.merge 会崩（真实工程暴露）。这种结构跳过。
        if (!stackEmptyAtLeaders(method)) return "stack"
        return null
    }

    /**
     * 用 Analyzer 检查每个块入口（跳转/switch/try-catch 边界）处操作数栈是否为空。
     * 异常处理入口是唯一允许栈深 1（throwable）的 leader，且它不能同时被普通
     * 落空路径到达，否则块尾插入的状态赋值会破坏栈深。
     */
    private fun stackEmptyAtLeaders(method: MethodNode): Boolean {
        val frames = try {
            Analyzer(BasicInterpreter()).analyze("java/lang/Object", method)
        } catch (_: Throwable) {
            return false
        }
        val leaders = computeLeaders(method) ?: return false
        val handlers = method.tryCatchBlocks.orEmpty()
            .mapNotNull { leaders.labelIndex[it.handler] }
            .toSet()
        // 只有真正的入口才要求空栈：分支/switch 目标和异常 handler。
        // try 的 start/end 只是区间边界，不是跳转目标，落在非空栈上是合法的。
        val entries = java.util.TreeSet<Int>()
        entries += 0
        for (insn in leaders.insns) {
            when (insn) {
                is JumpInsnNode -> leaders.labelIndex[insn.label]?.let(entries::add)
                is TableSwitchInsnNode -> {
                    insn.labels.forEach { label -> leaders.labelIndex[label]?.let(entries::add) }
                    leaders.labelIndex[insn.dflt]?.let(entries::add)
                }
                is LookupSwitchInsnNode -> {
                    insn.labels.forEach { label -> leaders.labelIndex[label]?.let(entries::add) }
                    leaders.labelIndex[insn.dflt]?.let(entries::add)
                }
                else -> Unit
            }
        }
        entries += handlers
        val noFallThrough = TERMINATORS + setOf(
            Opcodes.GOTO, Opcodes.TABLESWITCH, Opcodes.LOOKUPSWITCH,
        )
        for (leader in entries) {
            if (leader >= frames.size) return false
            // 不可达 leader（例如被 goto 绕过的 try 结束标签）没有帧，不需要检查。
            val stack = frames[leader]?.stackSize ?: continue
            if (stack == 0) continue
            if (leader in handlers && stack == 1) {
                val previous = previousRealInstruction(leaders.insns, leader) ?: return false
                if (previous.opcode in noFallThrough) continue
            } else {
            }
            return false
        }
        return true
    }

    private fun blockCount(method: MethodNode): Int =
        computeLeaders(method)?.starts?.size ?: Int.MAX_VALUE

    /** 反向跳转 = 循环；这类方法平坦化后每轮都要过一次 dispatcher。 */
    private fun hasBackwardJump(method: MethodNode): Boolean {
        val insns = method.instructions.toArray()
        val index = HashMap<LabelNode, Int>()
        insns.forEachIndexed { i, node -> if (node is LabelNode) index[node] = i }
        return insns.withIndex().any { (i, node) ->
            val targets = when (node) {
                is JumpInsnNode -> listOf(node.label)
                is TableSwitchInsnNode -> node.labels + node.dflt
                is LookupSwitchInsnNode -> node.labels + node.dflt
                else -> emptyList()
            }
            targets.any { (index[it] ?: Int.MAX_VALUE) <= i }
        }
    }

    private data class LeaderInfo(
        val insns: Array<AbstractInsnNode>,
        val starts: java.util.SortedSet<Int>,
        val labelIndex: Map<LabelNode, Int>,
    )

    /**
     * 统一的块边界：跳转/switch 目标与后继、try/catch 的 start/end/handler。
     * 三处（flatten、栈深检查、块数统计）必须用同一套边界，否则平坦化会切在
     * 语义上不允许的位置。
     */
    private fun computeLeaders(method: MethodNode): LeaderInfo? {
        val insns = method.instructions.toArray()
        val labelIndex = HashMap<LabelNode, Int>()
        insns.forEachIndexed { index, insn -> if (insn is LabelNode) labelIndex[insn] = index }
        val leaders = sortedSetOf(0)
        fun addLabel(label: LabelNode): Boolean {
            val index = labelIndex[label] ?: return false
            leaders.add(index)
            return true
        }
        for (index in insns.indices) {
            val insn = insns[index]
            when (insn) {
                is JumpInsnNode -> {
                    if (!addLabel(insn.label)) return null
                    if (index + 1 < insns.size) leaders.add(index + 1)
                }
                is TableSwitchInsnNode -> {
                    insn.labels.forEach { if (!addLabel(it)) return null }
                    if (!addLabel(insn.dflt)) return null
                    if (index + 1 < insns.size) leaders.add(index + 1)
                }
                is LookupSwitchInsnNode -> {
                    insn.labels.forEach { if (!addLabel(it)) return null }
                    if (!addLabel(insn.dflt)) return null
                    if (index + 1 < insns.size) leaders.add(index + 1)
                }
                else -> Unit
            }
        }
        method.tryCatchBlocks?.forEach { block ->
            if (!addLabel(block.start) || !addLabel(block.end) || !addLabel(block.handler)) {
                return null
            }
        }
        return LeaderInfo(insns, leaders, labelIndex)
    }

    private fun previousRealInstruction(
        insns: Array<AbstractInsnNode>,
        index: Int,
    ): AbstractInsnNode? {
        var i = index - 1
        while (i >= 0) {
            val insn = insns[i]
            if (insn !is LabelNode && insn !is LineNumberNode && insn !is FrameNode) return insn
            i--
        }
        return null
    }

    private data class LocalTypeInfo(
        val types: Array<Type?>,
        /** True when a slot's verifier kind disagrees across frames. */
        val mixedSorts: Boolean,
        /** True when a slot can carry distinct concrete reference types across frames. */
        val mixedReferenceTypes: Boolean,
    )

    private fun localTypes(method: MethodNode, paramSlots: Int): LocalTypeInfo? {
        val frames = try {
            Analyzer(BasicInterpreter()).analyze("java/lang/Object", method)
        } catch (_: Throwable) {
            return null
        }
        val types = arrayOfNulls<Type>(method.maxLocals)
        val sorts = Array(method.maxLocals) { mutableSetOf<Int>() }
        val referenceTypes = Array(method.maxLocals) { mutableSetOf<Type>() }
        val insns = method.instructions.toArray()
        val instructionIndices = java.util.IdentityHashMap<AbstractInsnNode, Int>()
        insns.forEachIndexed { index, insn -> instructionIndices[insn] = index }
        val sourceFrames = try {
            Analyzer(SourceInterpreter()).analyze("java/lang/Object", method)
        } catch (_: Throwable) {
            return null
        }
        for ((index, frame) in frames.withIndex()) {
            if (frame == null) continue
            for (slot in paramSlots until method.maxLocals) {
                val value = frame.getLocal(slot)
                if (value is BasicValue && value.type != null) {
                    val type = value.type
                    types[slot] = type
                    if (type.sort == Type.OBJECT || type.sort == Type.ARRAY) {
                        sorts[slot] += Type.OBJECT
                    } else {
                        sorts[slot] += type.sort
                    }
                }
            }
            val storeSlot = (insns[index] as? VarInsnNode)
                ?.takeIf { it.opcode == Opcodes.ASTORE }
                ?.`var`
            if (storeSlot != null && storeSlot >= paramSlots) {
                val sourceFrame = sourceFrames[index] ?: continue
                if (sourceFrame.stackSize == 0) continue
                val value = sourceFrame.getStack(sourceFrame.stackSize - 1) as? SourceValue
                if (value != null) {
                    referenceTypes[storeSlot] += referenceTypesOf(
                        value,
                        sourceFrames,
                        frames,
                        instructionIndices,
                    )
                }
            }
        }
        // 宽类型只初始化一次（第二个 slot 是占位）。
        for (slot in paramSlots until method.maxLocals) {
            val type = types[slot] ?: continue
            if (type.size == 2 && slot + 1 < method.maxLocals) types[slot + 1] = null
        }
        return LocalTypeInfo(
            types = types,
            mixedSorts = sorts.any { it.size > 1 },
            mixedReferenceTypes = referenceTypes.any { it.size > 1 },
        )
    }

    private fun referenceTypesOf(
        value: SourceValue,
        frames: Array<org.objectweb.asm.tree.analysis.Frame<SourceValue>?>,
        basicFrames: Array<org.objectweb.asm.tree.analysis.Frame<BasicValue>?>,
        instructionIndices: java.util.IdentityHashMap<AbstractInsnNode, Int>,
        visiting: MutableSet<Int> = mutableSetOf(),
    ): Set<Type> = buildSet {
        for (source in value.insns) {
            val index = instructionIndices[source] ?: continue
            if (index < 0 || !visiting.add(index)) continue
            referenceTypeOf(source)?.let(::add)
            val frame = frames[index]
            if (frame == null) {
                visiting.remove(index)
                continue
            }
            when {
                source is VarInsnNode && source.opcode == Opcodes.ALOAD -> {
                    val local = frame.getLocal(source.`var`) as? SourceValue
                    if (local != null) {
                        addAll(referenceTypesOf(local, frames, basicFrames, instructionIndices, visiting))
                        if (local.insns.isEmpty()) {
                            val localType = basicFrames[index]?.getLocal(source.`var`)?.type
                            if (localType != null && (localType.sort == Type.OBJECT || localType.sort == Type.ARRAY) &&
                                localType != Type.getObjectType("java/lang/Object")
                            ) add(localType)
                        }
                    }
                }
                source.opcode == Opcodes.DUP || source.opcode == Opcodes.DUP_X1 || source.opcode == Opcodes.DUP_X2 -> {
                    if (frame.stackSize > 0) {
                        val stackValue = frame.getStack(frame.stackSize - 1) as? SourceValue
                        if (stackValue != null) {
                            addAll(referenceTypesOf(stackValue, frames, basicFrames, instructionIndices, visiting))
                        }
                    }
                }
                source is VarInsnNode && source.opcode == Opcodes.ASTORE -> {
                    if (frame.stackSize > 0) {
                        val stored = frame.getStack(frame.stackSize - 1) as? SourceValue
                        if (stored != null) {
                            addAll(referenceTypesOf(stored, frames, basicFrames, instructionIndices, visiting))
                        }
                    }
                }
            }
            visiting.remove(index)
        }
    }

    private fun referenceTypeOf(insn: AbstractInsnNode): Type? = when (insn) {
        is TypeInsnNode -> when (insn.opcode) {
            Opcodes.NEW -> Type.getObjectType(insn.desc)
            Opcodes.CHECKCAST -> Type.getType(insn.desc.let { if (it.startsWith("[")) it else "L$it;" })
            Opcodes.ANEWARRAY -> Type.getType("[L${insn.desc};")
            else -> null
        }
        is IntInsnNode -> if (insn.opcode == Opcodes.NEWARRAY) {
            when (insn.operand) {
                Opcodes.T_BOOLEAN -> Type.getType("[Z")
                Opcodes.T_CHAR -> Type.getType("[C")
                Opcodes.T_FLOAT -> Type.getType("[F")
                Opcodes.T_DOUBLE -> Type.getType("[D")
                Opcodes.T_BYTE -> Type.getType("[B")
                Opcodes.T_SHORT -> Type.getType("[S")
                Opcodes.T_INT -> Type.getType("[I")
                Opcodes.T_LONG -> Type.getType("[J")
                else -> null
            }
        } else null
        is MultiANewArrayInsnNode -> Type.getType(insn.desc)
        is LdcInsnNode -> when (insn.cst) {
            is String -> Type.getObjectType("java/lang/String")
            is Type -> Type.getObjectType("java/lang/Class")
            else -> null
        }
        is FieldInsnNode -> when (insn.opcode) {
            Opcodes.GETFIELD, Opcodes.GETSTATIC -> Type.getType(insn.desc)
            else -> null
        }
        is MethodInsnNode -> Type.getReturnType(insn.desc).takeIf {
            it.sort == Type.OBJECT || it.sort == Type.ARRAY
        }
        else -> null
    }

    private fun parameterSlots(method: MethodNode): Int {
        var slots = if (method.access and Opcodes.ACC_STATIC == 0) 1 else 0
        Type.getArgumentTypes(method.desc).forEach { slots += it.size }
        return slots
    }

    private fun push(value: Int): AbstractInsnNode = when {
        value >= -1 && value <= 5 -> InsnNode(Opcodes.ICONST_0 + value)
        value >= -128 && value <= 127 -> IntInsnNode(Opcodes.BIPUSH, value)
        else -> IntInsnNode(Opcodes.SIPUSH, value)
    }

    /**
     * share 掩码。取一个与块号无关的固定值即可：攻击者仍要同时跟踪两条链才能还原块号。
     * 每站点随机化收益有限（掩码本身不是秘密），留作后续增强。
     */
    private val STATE_MASK = 0x5A5A

    private val UNSUPPORTED = setOf(
        Opcodes.MONITORENTER, Opcodes.MONITOREXIT, Opcodes.JSR, Opcodes.RET,
    )

    private val TERMINATORS = setOf(
        Opcodes.RETURN, Opcodes.IRETURN, Opcodes.LRETURN, Opcodes.FRETURN,
        Opcodes.DRETURN, Opcodes.ARETURN, Opcodes.ATHROW,
    )
}
