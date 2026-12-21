package io.github.amsonix.molt.internal.bundle

import io.github.amsonix.molt.internal.util.SeedRandom
import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.analysis.ClassPath
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.BuilderInstruction
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.builder.instruction.BuilderInstruction10t
import org.jf.dexlib2.builder.instruction.BuilderInstruction12x
import org.jf.dexlib2.builder.instruction.BuilderInstruction21s
import org.jf.dexlib2.builder.instruction.BuilderInstruction21t
import org.jf.dexlib2.builder.instruction.BuilderInstruction22b
import org.jf.dexlib2.builder.instruction.BuilderInstruction23x
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction
import org.jf.dexlib2.iface.instruction.ThreeRegisterInstruction
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.util.MethodUtil
import java.util.Random

/**
 * post-R8 控制流混淆（P1）：L2 指令替换 + L1 不透明谓词。
 *
 * ## L2 指令替换（语义严格等价，不改控制流）
 *
 * ```
 * add-int vA, vB, vC  →  not-int vA, vC; sub-int vA, vB, vA; add-int/lit8 vA, vA, -1
 * sub-int vA, vB, vC  →  not-int vA, vC; add-int vA, vB, vA; add-int/lit8 vA, vA,  1
 * ```
 *
 * 依据 `~x = -x - 1`：`a - ~b - 1 = a + b`，`a + ~b + 1 = a - b`，补码回绕下逐位等价。
 * 用**目标寄存器**当临时寄存器，因此要求 `dest != 第一个源寄存器`（否则会提前覆盖源值）；
 * 这类形态在 R8 输出里最常见，代价是少改一部分指令——不引入寄存器分配，风险最低。
 *
 * ## L1 不透明谓词
 *
 * 在「只写不读」的常量指令前插入（两条路径等价，不留下语法上的死分支）：
 *
 * ```
 * const/16 vA, 0
 * if-eqz  vA, :live     # 恒成立
 * goto    :alias
 * :alias
 * const/16 vA, 0       # 等价别名路径：与 taken 路径写入同一个值
 * :live
 * <原常量指令，重新写 vA>
 * ```
 *
 * 旧形态的 `const/16 vA, 1; goto :live` 是明显的死分支；现在 fallthrough 经过一个
 * 可达的 alias 块再汇合。常量传播仍能看穿它，收益未验证（见 ACCEPTANCE G29）。
 *
 * 两条路径在 `:live` 汇合时 vA 都是 int，原指令随后覆盖它，语义不变。
 *
 * **只选没有标签的指令位置**：带标签的位置是分支/try 的汇合点，把 vA 的读提前到汇合点会
 * 让不同前驱的寄存器类型参与合并，可能触发 ART 的 merge 类型冲突（VerifyError）。
 * 这是本实现最重要的安全边界。
 *
 * `move-result*` / `move-exception` 永远不是锚点（必须紧邻其 invoke/异常头）。
 * `<init>` / `<clinit>` 整体跳过（未初始化 this 与分支合并的交互不值得为这点覆盖率冒险）。
 */
internal data class DexControlFlowConfig(
    val seed: Int,
    val intensity: String = "light",

    /**
     * L1 谓词档位：`xorShare`（默认）或 `flt`（费马小定理）。
     *
     * 非法值按 `xorShare` 处理——默认必须是便宜的、已验证的那个。
     */
    val predicateTier: String = "xorShare",
    val excludeMethods: List<Regex> = emptyList(),
    /**
     * dex 层基本块平坦化开关。
     *
     * **默认关闭**：D1 安全切片已通过真实工程 full-feature APK 冷启动与全类 ART 验证，
     * 但覆盖仍受保守准入限制，AAB/第二台真机/业务遍历也尚未完成；因此仍保持 opt-in。
     * 该功能依赖类型分析上下文，拿不到上下文时会跳过 flatten 而不是退回旧粗守卫。
     */
    val flattenEnabled: Boolean = false,
    val flattenMaxBlocks: Int = 24,
    val flattenMaxInstructions: Int = 400,
) {
    val maxSitesPerMethod: Int = if (intensity == "full") 3 else 1
    private val l2Percent: Int = if (intensity == "full") 100 else 50
    private val l1Percent: Int = if (intensity == "full") 100 else 35

    fun l2Selected(random: Random): Boolean = random.nextInt(100) < l2Percent
    fun l1Selected(random: Random): Boolean = random.nextInt(100) < l1Percent
}

internal object DexControlFlow {

    /** 只写寄存器、不读原值的常量指令；插入不透明谓词不会改变语义。 */
    private val L1_ANCHORS = setOf(
        Opcode.CONST_4,
        Opcode.CONST_16,
        Opcode.CONST,
        Opcode.CONST_HIGH16,
        Opcode.CONST_WIDE_16,
        Opcode.CONST_WIDE_32,
        Opcode.CONST_WIDE,
        Opcode.CONST_WIDE_HIGH16,
        // 引用类型常量（String/Class/new-instance）不能作为 L1 锚点：
        // 谓词插入的 `const/16 v,0`(int) 会污染本应承载引用的寄存器，
        // 真实工程 AppsFlyer 类因此抛 `register v0 has type Conflict but expected
        // Precise Reference: java.lang.String` 的 VerifyError。
    )

    data class Outcome(
        val classDef: ClassDef,
        val l1Sites: Int,
        val l2Sites: Int,
        /** 被平坦化的方法数（与 L1/L2 互斥执行，见 [rewriteMethod]）。 */
        val flattenedMethods: Int = 0,
        /** Among [flattenedMethods], those using successor-set dispatcher groups. */
        val flattenPartitioned: Int = 0,
        /** flatten 尝试的方法总数（过滤生成的包/构造器/显式 exclude 之后）。 */
        val flattenAttempted: Int = 0,
        val flattenSkipped: Map<String, Int> = emptyMap(),
        val flattenFailed: Map<String, Int> = emptyMap(),
    ) {
        val changed: Boolean get() = l1Sites > 0 || l2Sites > 0 || flattenedMethods > 0
    }

    fun rewriteClass(
        classDef: ClassDef,
        config: DexControlFlowConfig,
        classPath: ClassPath? = null,
    ): Outcome {
        val typeVerifier = if (config.flattenEnabled && classPath != null) {
            DexFlattenTypeVerifier(classPath)
        } else {
            null
        }
        var l1 = 0
        var l2 = 0
        var flattened = 0
        val flattenStats = DexControlFlowFlattener.FlattenStats()
        val direct = classDef.directMethods.map { method ->
            val outcome = rewriteMethod(method, config, flattenStats, typeVerifier)
            l1 += outcome.l1Sites
            l2 += outcome.l2Sites
            if (outcome.flattened) flattened++
            outcome.method
        }
        val virtual = classDef.virtualMethods.map { method ->
            val outcome = rewriteMethod(method, config, flattenStats, typeVerifier)
            l1 += outcome.l1Sites
            l2 += outcome.l2Sites
            if (outcome.flattened) flattened++
            outcome.method
        }
        if (l1 == 0 && l2 == 0 && flattened == 0 && flattenStats.attempted == 0) {
            return Outcome(classDef, 0, 0, 0)
        }
        val rewritten = ImmutableClassDef(
            classDef.type,
            classDef.accessFlags,
            classDef.superclass,
            classDef.interfaces,
            classDef.sourceFile,
            classDef.annotations,
            classDef.staticFields,
            classDef.instanceFields,
            direct,
            virtual,
        )
        return Outcome(
            classDef = rewritten,
            l1Sites = l1,
            l2Sites = l2,
            flattenedMethods = flattened,
            flattenPartitioned = flattenStats.partitionedFlattened,
            flattenAttempted = flattenStats.attempted,
            flattenSkipped = flattenStats.skipped.toMap(),
            flattenFailed = flattenStats.failed.toMap(),
        )
    }

    private data class MethodOutcome(
        val method: Method,
        val l1Sites: Int,
        val l2Sites: Int,
        val flattened: Boolean = false,
    )

    /**
     * 插件自己生成的辅助类不参与平坦化或 FLT 谓词：它们不是混淆目标，而且方法里有
     * 循环/数组，改写后 ART 会拒绝验证——真机实测 `Fog` 的 ChaCha20 helper 在平坦化时报
     * "register v11 has type Conflict but expected Integer"（ks0..ks3），FLT 档又报
     * `Flze2.qr0` 的 "type Undefined unexpected as arg to if-eqz"，均启动即崩。
     */
    private fun isFlattenExcluded(classType: String): Boolean =
        classType.contains("/shell/fog/") ||
            classType.contains("/shell/fogassets/") ||
            classType.contains("/shell/junk/")

    private fun rewriteMethod(
        method: Method,
        config: DexControlFlowConfig,
        flattenStats: DexControlFlowFlattener.FlattenStats,
        typeVerifier: DexFlattenTypeVerifier?,
    ): MethodOutcome {
        val implementation = method.implementation ?: return MethodOutcome(method, 0, 0)
        if (method.name == "<init>" || method.name == "<clinit>") return MethodOutcome(method, 0, 0)
        if (config.excludeMethods.any { it.containsMatchIn(signatureOf(method)) }) {
            return MethodOutcome(method, 0, 0)
        }
        // 平坦化与 L1/L2 互斥：平坦化已经重写了整个控制流，再插谓词只会互相破坏。
        if (config.flattenEnabled && !isFlattenExcluded(method.definingClass)) {
            if (typeVerifier == null) {
                // 没有类型分析上下文时不能退回旧的粗守卫：真实工程验证证明它挡不住
                // ART 的常量精度/引用层级冲突。宁可本方法不 flatten，继续走 L1/L2。
                flattenStats.attempted++
                flattenStats.skip("type-analysis-failed")
            } else {
                val flattenerConfig = DexControlFlowFlattener.Config(
                    maxBlocks = config.flattenMaxBlocks,
                    maxInstructions = config.flattenMaxInstructions,
                    seed = config.seed,
                )
                val result = DexControlFlowFlattener.flatten(method, flattenerConfig, flattenStats, typeVerifier)
                if (result is DexControlFlowFlattener.SafeFlattenResult.Ok && result.blocks > 0) {
                    return MethodOutcome(
                        ImmutableMethod(
                            method.definingClass,
                            method.name,
                            method.parameters,
                            method.returnType,
                            method.accessFlags,
                            method.annotations,
                            method.hiddenApiRestrictions,
                            result.implementation,
                        ),
                        0,
                        0,
                        flattened = true,
                    )
                }
            }
        }

        val mmi = MutableMethodImplementation(implementation)
        if (mmi.instructions.isEmpty()) return MethodOutcome(method, 0, 0)
        val random = SeedRandom.create(
            config.seed,
            "dex-control-flow-${method.definingClass}->${method.name}(${method.parameters.size})",
        )
        val l2Sites = rewriteArithmetic(mmi, config, random, MethodUtil.getParameterRegisterCount(method))

        // L1 换成费马小定理谓词：要 9 个寄存器（long 各占两个），不够就整体平移。
        // 平移会让原本合法的 4 位寄存器指令（12x/35c）越界——这正是序列化验证要接住的。
        var result = mmi
        var l1Sites = 0
        // 先预估：平移会不会让 4 位寄存器编码的指令越界。会就完全不 widen——否则原本
        // 合法的方法会变成非法 dex，而 DexPool 写单方法时并不校验寄存器范围
        // （序列化验证接不住，实测过）。
        // 档位不是 flt 时**不做任何扩容**——直接走旧谓词。默认必须是便宜的、已验证的那个。
        // FLT 是重形态谓词；生成类里的方法已有固定的混淆形态，不值得冒验证风险。
        val useFlt = config.predicateTier == "flt" && !isFlattenExcluded(method.definingClass)
        if (useFlt) {
            // 先用活跃性挑死的临时寄存器：不扩容就能插入 FLT 时优先这样做，
            // 因为整体平移会把 4 位编码的操作数推出 v15。
            val base = firstIntParameterRegister(method, mmi.registerCount)
            if (base != null) {
                val sites = insertFltPredicates(mmi, config, random, base)
                if (sites > 0) {
                    result = mmi
                    l1Sites = sites
                }
            }
        }
        if (l1Sites == 0) {
            // DexRegisterRemapper 只平移寄存器、不复制异常表；带 try/catch 的方法不扩容，
            // 否则 handler 会消失（真实工程里 protobuf 的 UnsafeUtil 探测方法因此崩溃）。
            val widened = if (!useFlt ||
                mmi.tryBlocks.isNotEmpty() ||
                hasNarrowRegisterOverflow(mmi, FltPredicate.REGISTERS_NEEDED)
            ) {
                null
            } else {
                DexRegisterRemapper.widen(mmi, FltPredicate.REGISTERS_NEEDED)
            }
            if (widened != null) {
                val base = firstIntParameterRegister(method, widened.registerCount)
                if (base != null) {
                    val sites = insertFltPredicates(widened, config, random, base)
                    if (sites > 0) {
                        result = widened
                        l1Sites = sites
                    }
                } else {
                    // 没有 int 参数就没有符号值可用，退回旧谓词（弱，但至少不是什么都不插）。
                    val sites = insertOpaquePredicates(widened, config, random)
                    if (sites > 0) {
                        result = widened
                        l1Sites = sites
                    }
                }
            }
        }
        if (l1Sites == 0) {
            // 档位是 xorShare，或者 FLT 不可用（寄存器会越界/不够）——两种情况都用旧谓词。
            val sites = insertOpaquePredicates(mmi, config, random)
            if (sites > 0) {
                result = mmi
                l1Sites = sites
            }
        }
        if (l1Sites == 0 && l2Sites == 0) return MethodOutcome(method, 0, 0)
        val rewritten = ImmutableMethod(
            method.definingClass,
            method.name,
            method.parameters,
            method.returnType,
            method.accessFlags,
            method.annotations,
            method.hiddenApiRestrictions,
            result,
        )
        // 改写后立刻单独序列化一次。等 dexlib2 在写整个 APK 时才报
        // "Invalid register: v24" 的话，连是哪个方法都看不出——这个验证把失败点
        // 收敛到单个方法，失败就回退，绝不污染产物。
        if (!isSerializable(rewritten)) {
            return MethodOutcome(method, 0, 0)
        }
        // 序列化只校验结构，不校验类型。真机上的 FLT VerifyError 说明结构合法不等于
        // 类型正确；有类型上下文时再过一遍 dexlib2 分析，失败就保留原方法。
        if (typeVerifier != null && !typeVerifier.analyzesCleanly(rewritten)) {
            return MethodOutcome(method, 0, 0)
        }
        return MethodOutcome(rewritten, l1Sites, l2Sites)
    }

    /**
     * 把单个方法包成最小 class 写一遍 dex。
     *
     * 只验证结构合法性（寄存器范围、指令格式），不验证语义——目的就是把
     * "整包写 dex 时才炸"收敛成"这个方法写不出来"，失败即可精确回退。
     */
    private fun isSerializable(method: Method): Boolean = try {
        val classDef = org.jf.dexlib2.immutable.ImmutableClassDef(
            method.definingClass,
            AccessFlags.PUBLIC.value,
            "Ljava/lang/Object;",
            emptyList(),
            null,
            emptySet(),
            emptyList(),
            listOf(method),
        )
        val pool = org.jf.dexlib2.writer.pool.DexPool(org.jf.dexlib2.Opcodes.getDefault())
        pool.internClass(classDef)
        val store = org.jf.dexlib2.writer.io.MemoryDataStore()
        pool.writeTo(store)
        store.data.isNotEmpty()
    } catch (t: Throwable) {
        false
    }

    /**
     * 找第一个 int 参数在**扩容后**的位置。
     *
     * FLT 的 base 必须是符号值——实测取常量时 0.0003 s 就被解掉。参数是最现成的符号源，
     * 而参数贴着最高位，扩容后整体右移，所以用新的 registerCount 反推。
     */
    /**
     * 平移 [extra] 之后，是否会有 4 位寄存器编码的指令越界。
     *
     * 只有 12x、35c、11n 三种格式把寄存器编码成 4 位（v0–v15）；其余至少 8 位。
     */
    private fun hasNarrowRegisterOverflow(
        mmi: MutableMethodImplementation,
        extra: Int,
    ): Boolean {
        val limit = 15 - extra
        if (limit < 0) return true
        return mmi.instructions.any { instruction ->
            when (instruction.opcode.format) {
                org.jf.dexlib2.Format.Format12x, org.jf.dexlib2.Format.Format11n ->
                    instruction is TwoRegisterInstruction &&
                        (instruction.registerA > limit || instruction.registerB > limit)
                org.jf.dexlib2.Format.Format35c -> {
                    val invoke = instruction as org.jf.dexlib2.iface.instruction.formats.Instruction35c
                    val regs = intArrayOf(
                        invoke.registerC, invoke.registerD, invoke.registerE,
                        invoke.registerF, invoke.registerG,
                    )
                    (0 until invoke.registerCount).any { regs[it] > limit }
                }
                else -> false
            }
        }
    }

    private fun firstIntParameterRegister(method: Method, registerCount: Int): Int? {
        val isStatic = method.accessFlags and AccessFlags.STATIC.value != 0
        var slots = if (isStatic) 0 else 1
        for (parameter in method.parameters) {
            slots += if (parameter.type == "J" || parameter.type == "D") 2 else 1
        }
        var register = registerCount - slots
        if (!isStatic) register++ // 跳过 this
        for (parameter in method.parameters) {
            if (parameter.type == "I") return register
            register += if (parameter.type == "J" || parameter.type == "D") 2 else 1
        }
        return null
    }

    /** 在锚点前插入 FLT 谓词；返回站点数。 */
    private fun insertFltPredicates(
        mmi: MutableMethodImplementation,
        config: DexControlFlowConfig,
        random: java.util.Random,
        baseRegister: Int,
    ): Int {
        // FLT 用 int 参数作符号 base。参数寄存器在方法体内可能被复用成引用/宽值
        // （真实工程 Flze2/kotlin.text.b 都出现过），此时 int-to-long 会读到错误类型。
        if (!stablyHoldsInt(baseRegister, mmi)) return 0
        var inserted = 0
        var index = 0
        val used = usedRegisters(mmi)
        while (index < mmi.instructions.size && inserted < config.maxSitesPerMethod) {
            val instruction = mmi.instructions[index]
            if (instruction.opcode !in L1_ANCHORS || instruction !is OneRegisterInstruction) {
                index++
                continue
            }
            if (!config.l1Selected(random)) {
                index++
                continue
            }
            val scratch = selectFltScratch(used, baseRegister, instruction)
            if (scratch == null) {
                index++
                continue
            }
            // label 指向原 index 处的指令：序列插在它前面，label 会跟着它后移。
            val live = mmi.newLabelForIndex(index)
            val prime = FltPredicate.PRIMES[random.nextInt(FltPredicate.PRIMES.size)]
            val seq = FltPredicate.build(baseRegister, scratch, prime, live) ?: break
            // 顺序插入：每次都插在 index 会把后一条放到前面，整个 FLT 序列会反序，
            // 真机上表现为 if-eqz 读到尚未定义的寄存器（Flze2.qr0）。
            seq.forEachIndexed { offset, fltInstruction -> mmi.addInstruction(index + offset, fltInstruction) }
            inserted++
            index += seq.size + 1
        }
        return inserted
    }

    /** True when [register] is never written (nor used as a wide high half) in [mmi]. */
    private fun stablyHoldsInt(register: Int, mmi: MutableMethodImplementation): Boolean =
        mmi.instructions.none { instruction ->
            val destination = destinationOf(instruction)
            destination == register ||
                (destination != null && instruction.opcode.setsWideRegister() && destination + 1 == register)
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

    /**
     * FLT 的 9 个临时寄存器必须都在 v0-v15（12x 编码），而且**整个方法里从未被引用**。
     * 只用未引用寄存器是平凡安全的：没有任何原路径会读它们，锚点又没有分支目标，
     * 因此所有到达锚点的路径都先经过 FLT 序列。四个 long 值各占一对相邻寄存器，
     * 最后一个是 compare 结果。
     */
    private fun selectFltScratch(
        used: BooleanArray,
        baseRegister: Int,
        anchor: Instruction,
    ): IntArray? {
        val registerCount = used.size
        val excluded = registerOperands(anchor).toMutableSet()
        excluded += baseRegister
        val scratch = IntArray(FltPredicate.REGISTERS_NEEDED)
        var next = 0
        repeat(4) {
            var pair = -1
            // 12x only addresses v0-v15, and a pair must fit inside the register file.
            for (candidate in 0..minOf(13, registerCount - 2)) {
                if (candidate in excluded || candidate + 1 in excluded) continue
                if (used[candidate] || used[candidate + 1]) continue
                pair = candidate
                break
            }
            if (pair < 0) return null
            scratch[next++] = pair
            scratch[next++] = pair + 1
            excluded += pair
            excluded += pair + 1
        }
        for (candidate in 0..minOf(15, registerCount - 1)) {
            if (candidate in excluded || used[candidate]) continue
            scratch[next] = candidate
            return scratch
        }
        return null
    }

    /** Registers referenced by any instruction, with a conservative high half for wide values. */
    private fun usedRegisters(mmi: MutableMethodImplementation): BooleanArray {
        val used = BooleanArray(mmi.registerCount)
        for (instruction in mmi.instructions) {
            for (register in registerOperands(instruction)) {
                if (register in used.indices) used[register] = true
                if (register + 1 in used.indices) used[register + 1] = true
            }
        }
        return used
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

    private fun signatureOf(method: Method): String =
        "${method.definingClass}->${method.name}(" +
            method.parameters.joinToString("") { it.type } + ")" + method.returnType

    /**
     * Every `/2addr` arithmetic opcode has an equivalent 23x form: `x op= y` is exactly
     * `x = x op y`, only the encoding differs. The 12x source limits are narrower than 23x,
     * so the conversion is always representable.
     */
    private val TWO_ADDRESS_TO_THREE: Map<Opcode, Opcode> = mapOf(
        Opcode.ADD_INT_2ADDR to Opcode.ADD_INT,
        Opcode.SUB_INT_2ADDR to Opcode.SUB_INT,
        Opcode.MUL_INT_2ADDR to Opcode.MUL_INT,
        Opcode.DIV_INT_2ADDR to Opcode.DIV_INT,
        Opcode.REM_INT_2ADDR to Opcode.REM_INT,
        Opcode.AND_INT_2ADDR to Opcode.AND_INT,
        Opcode.OR_INT_2ADDR to Opcode.OR_INT,
        Opcode.XOR_INT_2ADDR to Opcode.XOR_INT,
        Opcode.SHL_INT_2ADDR to Opcode.SHL_INT,
        Opcode.SHR_INT_2ADDR to Opcode.SHR_INT,
        Opcode.USHR_INT_2ADDR to Opcode.USHR_INT,
        Opcode.ADD_FLOAT_2ADDR to Opcode.ADD_FLOAT,
        Opcode.SUB_FLOAT_2ADDR to Opcode.SUB_FLOAT,
        Opcode.MUL_FLOAT_2ADDR to Opcode.MUL_FLOAT,
        Opcode.DIV_FLOAT_2ADDR to Opcode.DIV_FLOAT,
        Opcode.REM_FLOAT_2ADDR to Opcode.REM_FLOAT,
        Opcode.ADD_LONG_2ADDR to Opcode.ADD_LONG,
        Opcode.SUB_LONG_2ADDR to Opcode.SUB_LONG,
        Opcode.MUL_LONG_2ADDR to Opcode.MUL_LONG,
        Opcode.DIV_LONG_2ADDR to Opcode.DIV_LONG,
        Opcode.REM_LONG_2ADDR to Opcode.REM_LONG,
        Opcode.AND_LONG_2ADDR to Opcode.AND_LONG,
        Opcode.OR_LONG_2ADDR to Opcode.OR_LONG,
        Opcode.XOR_LONG_2ADDR to Opcode.XOR_LONG,
        Opcode.SHL_LONG_2ADDR to Opcode.SHL_LONG,
        Opcode.SHR_LONG_2ADDR to Opcode.SHR_LONG,
        Opcode.USHR_LONG_2ADDR to Opcode.USHR_LONG,
        Opcode.ADD_DOUBLE_2ADDR to Opcode.ADD_DOUBLE,
        Opcode.SUB_DOUBLE_2ADDR to Opcode.SUB_DOUBLE,
        Opcode.MUL_DOUBLE_2ADDR to Opcode.MUL_DOUBLE,
        Opcode.DIV_DOUBLE_2ADDR to Opcode.DIV_DOUBLE,
        Opcode.REM_DOUBLE_2ADDR to Opcode.REM_DOUBLE,
    )

    /**
     * L2: rewrite `add-int` / `sub-int` (23x) into three equivalent instructions.
     *
     * Rewrites are collected against the original instruction list and applied from the end,
     * so liveness indices stay valid even when several sites are rewritten in one method.
     */
    private fun rewriteArithmetic(
        mmi: MutableMethodImplementation,
        config: DexControlFlowConfig,
        random: Random,
        parameterRegisterCount: Int,
    ): Int {
        val instructions = mmi.instructions
        val rewrites = ArrayList<Pair<Int, List<BuilderInstruction>>>()
        var liveness: DexRegisterLiveness.Analysis? = null
        var livenessComputed = false
        fun analysis(): DexRegisterLiveness.Analysis? {
            if (!livenessComputed) {
                liveness = DexRegisterLiveness.analyze(mmi)
                livenessComputed = true
            }
            return liveness
        }

        var index = 0
        while (index < instructions.size) {
            val instruction = instructions[index]
            val threeAddress = TWO_ADDRESS_TO_THREE[instruction.opcode]
            if (threeAddress != null) {
                if (instruction is TwoRegisterInstruction && config.l2Selected(random)) {
                    rewrites += index to listOf(
                        BuilderInstruction23x(
                            threeAddress,
                            instruction.registerA,
                            instruction.registerA,
                            instruction.registerB,
                        ),
                    )
                }
                index++
                continue
            }
            val opcode = instruction.opcode
            if (opcode != Opcode.ADD_INT && opcode != Opcode.SUB_INT) {
                index++
                continue
            }
            if (instruction !is ThreeRegisterInstruction) {
                index++
                continue
            }
            val dest = instruction.registerA
            val left = instruction.registerB
            val right = instruction.registerC
            if (!config.l2Selected(random)) {
                index++
                continue
            }
            // 替换用 12x(NOT_INT) / 22b(ADD_INT_LIT8)：寄存器字段仅 4 位，v0–v15。
            // 真实工程大方法有 v16+ 寄存器，构造窄格式指令会抛 Invalid register。
            // 等价替换是可选优化，跳过不影响正确性（PLAN 的「零寄存器分配风险」原则）。
            if (right > 15) {
                index++
                continue
            }
            val scratch: Int
            if (dest == left) {
                // `x op= y` written as 23x: the triple overwrites the destination before its
                // old value is consumed, so a register that is dead afterwards is required.
                if (dest > 255) {
                    index++
                    continue
                }
                val registerCount = mmi.registerCount
                val parameterStart = (registerCount - parameterRegisterCount).coerceAtLeast(0)
                val excluded = buildSet {
                    add(dest)
                    add(right)
                    addAll(parameterStart until registerCount)
                }
                // NOT_INT is 12x: the scratch register must fit four bits.
                val found = analysis()?.findDeadRegister(index, excluded, limit = 15)
                if (found == null) {
                    index++
                    continue
                }
                scratch = found
            } else {
                if (dest > 15) {
                    index++
                    continue
                }
                scratch = dest
            }
            rewrites += index to arithmeticTriple(opcode, dest, left, right, scratch)
            index++
        }
        var applied = 0
        for ((at, replacement) in rewrites.sortedByDescending { it.first }) {
            mmi.replaceInstruction(at, replacement[0])
            for (offset in 1 until replacement.size) {
                mmi.addInstruction(at + offset, replacement[offset])
            }
            applied++
        }
        return applied
    }

    /**
     * `a + b = a - ~b - 1` and `a - b = a + ~b + 1` (`~x = -x - 1`), bit-exact under
     * two's-complement wraparound.
     */
    private fun arithmeticTriple(
        opcode: Opcode,
        dest: Int,
        left: Int,
        right: Int,
        scratch: Int,
    ): List<BuilderInstruction> = if (opcode == Opcode.ADD_INT) {
        listOf(
            BuilderInstruction12x(Opcode.NOT_INT, scratch, right),
            BuilderInstruction23x(Opcode.SUB_INT, dest, left, scratch),
            BuilderInstruction22b(Opcode.ADD_INT_LIT8, dest, dest, -1),
        )
    } else {
        listOf(
            BuilderInstruction12x(Opcode.NOT_INT, scratch, right),
            BuilderInstruction23x(Opcode.ADD_INT, dest, left, scratch),
            BuilderInstruction22b(Opcode.ADD_INT_LIT8, dest, dest, 1),
        )
    }

    /** L1：在「只写不读」的常量指令前插入恒真的 `if-eqz` 与等价别名路径。 */
    private fun insertOpaquePredicates(
        mmi: MutableMethodImplementation,
        config: DexControlFlowConfig,
        random: Random,
    ): Int {
        var inserted = 0
        var index = 0
        while (index < mmi.instructions.size && inserted < config.maxSitesPerMethod) {
            val instruction = mmi.instructions[index]
            if (instruction.opcode !in L1_ANCHORS || instruction !is OneRegisterInstruction) {
                index++
                continue
            }
            val register = instruction.registerA
            // const/16、if-eqz 的寄存器字段是 8 位；超出范围说明锚点本身也用了特殊编码，跳过。
            if (register > 255) {
                index++
                continue
            }
            // 带标签的位置是分支 / try / switch 的汇合点：在这里提前读 register 会把
            // 不同前驱的类型拉进合并，可能触发 ART 的 merge 冲突。只选无标签位置。
            if (instruction.location.labels.isNotEmpty()) {
                index++
                continue
            }
            if (!config.l1Selected(random)) {
                index++
                continue
            }
            val live = mmi.newLabelForIndex(index)
            mmi.addInstruction(index, BuilderInstruction21s(Opcode.CONST_16, register, 0))
            mmi.addInstruction(index + 1, BuilderInstruction21t(Opcode.IF_EQZ, register, live))
            mmi.addInstruction(index + 2, BuilderInstruction21s(Opcode.CONST_16, register, 0))
            // 先插入别名路径的常量，再把 label 绑到它上面，最后在它前面放 goto：
            // 这样顺序是 goto -> :alias -> const/16 vA, 0 -> :live。
            val alias = mmi.newLabelForIndex(index + 2)
            mmi.addInstruction(index + 2, BuilderInstruction10t(Opcode.GOTO, alias))
            inserted++
            // 跳过插入的 4 条与原锚点，避免在原锚点前反复下钩。
            index += 5
        }
        return inserted
    }
}
