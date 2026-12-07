package io.github.amsonix.molt.internal.bundle

/**
 * `res/raw` 加密的编解码格式（P0 第 3/3 步）。
 *
 * ## 格式
 *
 * ```
 * MAGIC(8) + KEY(4, big-endian) + XOR(数据)
 * ```
 *
 * XOR 的密钥流与 [FogAssets][AssetsEncrypt] 保持同一算法（1.5.0 起）：
 * `byte[i] ^= keystream(i, key)`，`i` 相对**数据段**从 0 开始（不含 12 字节头）。
 *
 * keystream 用位置扩散（黄金比例乘法 + 移位混合），不再像旧的 `key ^ (i & 0xFF)`
 * 那样 16 字节一循环——相同明文在不同偏移产生不同密文，抗"同密文=同明文"分析。
 * 公式必须与生成的 `RawAssets` / `FogAssets` Java 类逐字一致（见 RawAssetsSource）。
 *
 * ## 为什么把 KEY 写在头里
 *
 * 运行时只有 `Resources` 和资源 id，拿不到文件路径，因此无法像 assets 那样用
 * `seed ^ path.hashCode()` 派生密钥。把密钥随文件带走，解除了对路径的依赖，
 * 同时避免"整个包共用一条 keystream"。
 *
 * ## 为什么需要 MAGIC
 *
 * `openRawResource` 也会被用来读**未加密**的明文文件。运行时不能靠"这张表里有没有"判断
 * （表在编译期生成，那时资源 id 还没分配），只能探测文件头：
 * 命中 MAGIC 才解密，否则原样透传。
 */
internal object RawAssetCodec {

    /** 8 字节魔数。选一个在正常文本资源里不会出现的组合。 */
    val MAGIC: ByteArray = byteArrayOf(
        0x4D, 0x4F, 0x4C, 0x54, // "MOLT"
        0x52, 0x41, 0x57, 0x00, // "RAW\0"
    )

    const val HEADER_SIZE = 12

    /**
     * 位置扩散 keystream（1.5.0）。纯 32-bit int 运算，Java/Kotlin 逐字一致。
     * 黄金比例乘法让相邻位置的 keystream 相差巨大，不再 16 字节循环；
     * 加入 key 的移位项使不同 key 的序列不相关。
     */
    fun keystream(i: Int, key: Int): Int =
        key xor ((i * 0x9E3779B1.toInt()) + (i ushr 7) + (key ushr 11))

    /** 生成的 Java 解密类里必须写的 keystream 表达式（与 [keystream] 等价）。 */
    const val JAVA_KEYSTREAM = "key ^ ((i * -1640531535) + (i >>> 7) + (key >>> 11))"

    fun keyFor(seed: Int, path: String): Int = seed xor path.hashCode()

    /** 加密：返回 `MAGIC + KEY + 密文`。 */
    fun encrypt(data: ByteArray, key: Int): ByteArray {
        val out = ByteArray(HEADER_SIZE + data.size)
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.size)
        out[8] = ((key ushr 24) and 0xFF).toByte()
        out[9] = ((key ushr 16) and 0xFF).toByte()
        out[10] = ((key ushr 8) and 0xFF).toByte()
        out[11] = (key and 0xFF).toByte()
        for (i in data.indices) {
            out[HEADER_SIZE + i] = (data[i].toInt() xor keystream(i, key)).toByte()
        }
        return out
    }

    /**
     * 解密（与生成的 `RawAssets` 运行时类同一算法，供测试做往返校验）。
     *
     * 返回 null 表示不是本格式——调用方应原样透传。
     */
    fun decryptIfEncrypted(encoded: ByteArray): ByteArray? {
        if (encoded.size < HEADER_SIZE) return null
        for (i in MAGIC.indices) {
            if (encoded[i] != MAGIC[i]) return null
        }
        val key = ((encoded[8].toInt() and 0xFF) shl 24) or
            ((encoded[9].toInt() and 0xFF) shl 16) or
            ((encoded[10].toInt() and 0xFF) shl 8) or
            (encoded[11].toInt() and 0xFF)
        val size = encoded.size - HEADER_SIZE
        val out = ByteArray(size)
        for (i in 0 until size) {
            out[i] = (encoded[HEADER_SIZE + i].toInt() xor keystream(i, key)).toByte()
        }
        return out
    }
}
