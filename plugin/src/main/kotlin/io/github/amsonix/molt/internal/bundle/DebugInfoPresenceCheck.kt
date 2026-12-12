package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.dexbacked.DexBackedMethodImplementation
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile

/**
 * 检查构建产物是否**保留了可还原崩溃堆栈的调试信息**。
 *
 * 背景：AGP 默认的 `proguard-android-optimize.txt` 里 `-keepattributes` **不含**
 * `SourceFile` 与 `LineNumberTable`，因此 R8 产出的 DEX 里方法普遍没有 debug items，
 * `mapping.txt` 的行号区间右侧是 `0:0`——retrace 只能还原类名/方法名，**还原不到源码行**。
 *
 * 判定直接看**产物本身**（APK 内各 `classes*.dex` 的方法是否带 debug items），
 * 不依赖 `mapping.txt` 是否可达——mapping 只在启用 merge task 时才有，覆盖面太窄。
 */
internal object DebugInfoPresenceCheck {

    data class Result(
        /** 带实现的普通方法总数（不含 abstract/native）。 */
        val methods: Int,
        /** 其中带 debug items（含行号）的方法数。 */
        val withDebugInfo: Int,
    ) {
        val isEmpty: Boolean get() = methods == 0

        val ratio: Double get() = if (methods == 0) 0.0 else withDebugInfo.toDouble() / methods

        /**
         * 是否值得告警：绝大多数方法都没有调试信息。
         *
         * 阈值取"带调试信息的比例 < 20%"且样本 ≥ 20 个方法：保留行号的构建里这个比例通常接近 1；
         * 而完全没有行号时接近 0。取 20% 留出余量，避免少数合成方法造成噪音。
         */
        fun shouldWarn(minSamples: Int = 20, minCoveredRatio: Double = 0.2): Boolean =
            methods >= minSamples && ratio < minCoveredRatio
    }

    /** 扫描 APK 内所有 dex。读不了的文件跳过，不抛异常。 */
    fun inspect(apk: File?): Result {
        if (apk == null || !apk.isFile) return Result(0, 0)
        var methods = 0
        var withDebug = 0
        try {
            ZipFile(apk).use { zip ->
                val dexEntries = zip.entries().asSequence()
                    .filter { it.name.matches(Regex("classes[0-9]*\\.dex")) }
                    .toList()
                for (entry in dexEntries) {
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    val dex = DexBackedDexFile.fromInputStream(null, ByteArrayInputStream(bytes))
                    for (classDef in dex.classes) {
                        for (method in classDef.methods) {
                            val impl = method.implementation as? DexBackedMethodImplementation ?: continue
                            methods++
                            if (impl.debugItems.iterator().hasNext()) withDebug++
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // 解析失败说明不了任何问题，返回已统计到的部分。
        }
        return Result(methods, withDebug)
    }
}
