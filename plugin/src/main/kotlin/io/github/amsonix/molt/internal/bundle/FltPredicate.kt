package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.Label
import org.jf.dexlib2.builder.instruction.BuilderInstruction11x
import org.jf.dexlib2.builder.instruction.BuilderInstruction12x
import org.jf.dexlib2.builder.instruction.BuilderInstruction21s
import org.jf.dexlib2.builder.instruction.BuilderInstruction21t
import org.jf.dexlib2.builder.instruction.BuilderInstruction22x
import org.jf.dexlib2.builder.instruction.BuilderInstruction23x
import org.jf.dexlib2.builder.BuilderInstruction

/**
 * 基于费马小定理的不透明谓词：对素数 p，`x^p mod p == x mod p` 恒成立。
 *
 * 为什么用它：实测里这是唯一让约束求解器**真的超时**的构造——教科书式的
 * `const 0; if-eqz` 是 0.112 s，而 13 轮幂模（p=8191、64 位）超过 120 s。
 *
 * 两条决定成败的细节：
 * 1. **base 必须是符号值**（方法参数或运行时派生）。base 取常量时 0.0003 s 就被解掉。
 * 2. **不写循环**。展开成定长序列，否则循环结构本身会成为识别特征。
 *
 * 算法：`r = b = x`，重复 12 次 `b = b² mod p; r = r·b mod p`，得到 `r = x^(2^13-1) = x^8191`。
 *
 * 代价：约 55 条指令、9 个寄存器（long 各占两个）。调用方要先用
 * [DexRegisterRemapper] 腾位置。
 *
 * 局限：FLT 是已知定理，写一条 `a^p mod p → a` 的重写规则就能绕过 solver。
 * 它抗的是自动化符号执行，不抗有领域知识的分析者。
 */
internal object FltPredicate {

    /**
     * 每站点轮换，避免求解器复用同一条引理。
     *
     * 都取梅森素数 `2^k - 1`：这样"平方展开 k-1 轮"恰好得到 `x^(2^k - 1)`，
     * 与费马小定理要求的形式一致。非梅森素数需要 square-and-multiply 的特化展开，另说。
     */
    val PRIMES = intArrayOf(8191, 131071, 524287)

    /** 平方展开的轮数：p = 2^k - 1 时，k-1 轮。 */
    fun roundsFor(prime: Int): Int = 31 - Integer.numberOfLeadingZeros(prime + 1) - 1

    /** x(2) + r(2) + b(2) + p(2) + cmp(1)。 */
    const val REGISTERS_NEEDED = 9

    /**
     * 生成 `if (x^p mod p == x mod p) goto live`。
     *
     * @param baseRegister 符号值来源，必须是 int 寄存器。
     * @param scratch 至少 [REGISTERS_NEEDED] 个寄存器，且与 [baseRegister] 不重叠。
     * @return 指令序列；scratch 不够时返回 null（调用方跳过该方法）。
     */
    fun build(
        baseRegister: Int,
        scratch: IntArray,
        prime: Int,
        live: Label,
    ): List<BuilderInstruction>? {
        if (scratch.size < REGISTERS_NEEDED) return null
        val x = scratch[0]
        val r = scratch[2]
        val b = scratch[4]
        val p = scratch[6]
        val cmp = scratch[8]

        val out = mutableListOf<BuilderInstruction>()

        // int-to-long 是 12x 格式，**只能访问 v0–v15**。参数寄存器在高位，widen 后
        // 很容易超过 15（实测 sample 上就报了 "Invalid register: v24"）。
        // 先用 move/from16（22x，上限 255）把它搬到低位暂存，再转换。
        val source = if (baseRegister <= 15) {
            baseRegister
        } else {
            out += BuilderInstruction22x(Opcode.MOVE_FROM16, cmp, baseRegister)
            cmp
        }
        out += BuilderInstruction12x(Opcode.INT_TO_LONG, x, source)
        // r = x（wide 复制）
        out += BuilderInstruction22x(Opcode.MOVE_WIDE_FROM16, r, x)
        // b = x
        out += BuilderInstruction22x(Opcode.MOVE_WIDE_FROM16, b, x)
        // p = prime（16 位足够：8191 / 65521 都在范围内；131071 需要 const-wide/32）
        if (prime <= Short.MAX_VALUE) {
            out += BuilderInstruction21s(Opcode.CONST_WIDE_16, p, prime)
        } else {
            out += BuilderInstruction31iLike(Opcode.CONST_WIDE_32, p, prime)
        }

        // 轮数随素数变化：p = 2^k - 1 时 k-1 轮。
        repeat(roundsFor(prime)) {
            out += BuilderInstruction12x(Opcode.MUL_LONG_2ADDR, b, b)
            out += BuilderInstruction12x(Opcode.REM_LONG_2ADDR, b, p)
            out += BuilderInstruction12x(Opcode.MUL_LONG_2ADDR, r, b)
            out += BuilderInstruction12x(Opcode.REM_LONG_2ADDR, r, p)
        }

        // r = r % p；x = x % p；cmp = compare(r, x)
        out += BuilderInstruction12x(Opcode.REM_LONG_2ADDR, r, p)
        out += BuilderInstruction12x(Opcode.REM_LONG_2ADDR, x, p)
        out += BuilderInstruction23x(Opcode.CMP_LONG, cmp, r, x)
        // 恒相等 → 跳转到 live
        out += BuilderInstruction21t(Opcode.IF_EQZ, cmp, live)

        return out
    }

    /** const-wide/32 的便捷构造（51i 格式，直接用宽字面量）。 */
    private fun BuilderInstruction31iLike(opcode: Opcode, register: Int, literal: Int): BuilderInstruction =
        org.jf.dexlib2.builder.instruction.BuilderInstruction31i(opcode, register, literal)
}
