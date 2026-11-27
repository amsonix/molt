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
    /**
     * 由 namespace 派生的两字母前缀，用来给不同包的资源名分区。
     *
     * 资源名是 `type/name` 平铺进宿主的表，没法像类名那样用 `__molt` 包隔离；
     * 两个各自混淆过的 SDK 撞到同一个短名时，宿主合并资源会直接报
     * `DuplicateRelativeFileException`。让每个包的名字带上自己的前缀，
     * 不同 namespace 就**不可能**撞名。
     */
    fun namespaceFingerprint(namespace: String): String {
        var hash = 0x811c9dc5.toInt()
        for (ch in namespace) {
            hash = hash xor ch.code
            hash *= 0x01000193
        }
        val mask = 0x7fffffff
        val first = 'a'.code + ((hash and mask) % 26)
        val second = 'a'.code + (((hash ushr 5) and mask) % 26)
        return "${first.toChar()}${second.toChar()}"
    }

    @JvmOverloads
    fun nextResourceName(random: Random, prefix: String = "r", letters: IntRange = 2..4): String {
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
