package io.github.amsonix.molt.internal.util

import java.util.Random

internal object SeedRandom {

    fun create(seed: Int): Random = Random(seed.toLong())

    fun create(seed: Int, salt: String): Random = Random(seed.toLong() xor salt.hashCode().toLong())
}

internal object ObfuscateNaming {

    /** 基于 seed 生成短随机段名，如 a3.b7 */
    fun nextClassName(random: Random): String {
        val segmentCount = 2 + random.nextInt(2)
        return (0 until segmentCount).joinToString(".") { segment(random) }
    }

    /**
     * layout/drawable 等资源短名。
     *
     * 总长度 = 1(前缀) + letters + 1(数字)。默认 2..4 个字母（总长 4..6），
     * 单类型空间约 158 万；AAR 交付物要求 [letters] = 3..5（总长 5..7），
     * 空间约 4100 万——两个各自混淆过的包同时被消费时，资源短名撞名的概率
     * 从 ~1.3% 降到 ~0.05%（20 包 × 10 个同类型资源口径）。
     */
    @JvmOverloads
    fun nextResourceName(random: Random, prefix: Char = 'r', letters: IntRange = 2..4): String {
        val span = letters.last - letters.first + 1
        val length = letters.first + random.nextInt(span)
        return buildString {
            append(prefix)
            repeat(length) { append(('a'.code + random.nextInt(26)).toChar()) }
            append(random.nextInt(10))
        }
    }

    private fun segment(random: Random): String {
        val length = 1 + random.nextInt(2)
        return buildString {
            append(('a'.code + random.nextInt(26)).toChar())
            repeat(length - 1) { append(('a'.code + random.nextInt(26)).toChar()) }
            append(random.nextInt(10))
        }
    }
}

internal fun variantCapitalizedName(variantName: String): String =
    variantName.split(Regex("[^a-zA-Z0-9]")).joinToString("") { part ->
        part.replaceFirstChar { ch -> ch.uppercaseChar() }
    }

internal fun normalizePath(path: String): String = path.replace('\\', '/')
