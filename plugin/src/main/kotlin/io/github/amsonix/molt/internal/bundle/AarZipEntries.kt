package io.github.amsonix.molt.internal.bundle

import java.util.zip.ZipEntry

/**
 * AAR 变换中新写入的 zip/jar 条目统一使用固定时间戳，保证产物字节级可复现，
 * 也是把 AAR transform 标记为 @CacheableTask 的前提。
 */
internal object AarZipEntries {
    /** 1980-01-01 00:00:00 UTC：zip 时间戳下限，避免部分工具链对 0 的兼容问题。 */
    private const val FIXED_TIME = 315_532_800_000L

    fun entry(name: String): ZipEntry = ZipEntry(name).apply { time = FIXED_TIME }
}
