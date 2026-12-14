package io.github.amsonix.molt.internal.transform

import io.github.amsonix.molt.internal.bundle.FogAssetsSource
import io.github.amsonix.molt.internal.bundle.ZipAssetEncryptor
import io.github.amsonix.molt.internal.junk.JunkMethodBodyTemplates

/**
 * 插件自己生成的**固定字面量**——加密它们没有任何保密收益，却有两个实际代价：
 *
 *  1. 污染"残留"指标：sample 上 39 条残留全是这些（35 个媒体扩展名 + 4 条生成器文案），
 *     它们的明文本来就会出现在未受保护的库模块里；
 *  2. 启动开销：媒体扩展名表被加密后，每个生成类的 `<clinit>` 要多做 35 次 `d()` 解密。
 *
 * 所以默认跳过。集合直接引用生成器的同一份定义，避免"改了生成器忘了这里"的漂移。
 */
internal object GeneratedLiterals {

    val values: Set<String> = buildSet {
        addAll(ZipAssetEncryptor.AAPT_NO_COMPRESS_EXTENSIONS)
        addAll(JunkMethodBodyTemplates.DECOY_MESSAGES)
        add(FogAssetsSource.NOT_INITIALIZED)
        // Fog 的 key 派生用 MessageDigest.getInstance("SHA-256")：算法名会出现在生成的 Fog 类里，
        // 库模块的 Fog 不在 app 的加密范围内，加密它只会制造一条假残留。
        add("SHA-256")
    }

    fun contains(value: String): Boolean = value in values || value.lowercase() in values
}
