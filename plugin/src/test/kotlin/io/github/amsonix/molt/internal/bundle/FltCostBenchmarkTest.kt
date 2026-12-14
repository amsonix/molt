package io.github.amsonix.molt.internal.bundle

import org.junit.Test

/**
 * FLT 谓词的运行时开销**量级估计**。
 *
 * 这里是 JVM 上的 Kotlin 复算，不是 ART 实测——`%`（lrem）与 ART 的 `rem-long` 语义相同，
 * 但两者的除法实现与 JIT 优化差异很大。所以这只能回答"是不是微秒级"，不能当性能承诺。
 * 真正的开销必须上真机（设备不在时做不了）。
 *
 * 每个站点 = 12 轮 × (2 次 mul + 2 次 rem)。64 位取模是这里最贵的指令。
 */
class FltCostBenchmarkTest {

    private fun expandSquare(x0: Long, p: Long): Long {
        var x = x0 % p
        if (x < 0) x += p
        var r = x
        var b = x
        repeat(12) {
            b = (b * b) % p
            r = (r * b) % p
        }
        return r % p
    }

    @Test
    fun estimatePerSiteCost() {
        val p = 8191L
        // 预热，让 JIT 先把热点编译掉。
        var sink = 0L
        repeat(200_000) { sink += expandSquare(it.toLong(), p) }

        val iterations = 1_000_000
        val start = System.nanoTime()
        repeat(iterations) { sink += expandSquare(it.toLong(), p) }
        val elapsedNs = System.nanoTime() - start

        val perSiteNs = elapsedNs.toDouble() / iterations
        println(
            "FLT 量级估计（JVM，非 ART）：$iterations 次 12 轮幂模耗时 " +
                "${elapsedNs / 1_000_000} ms，每站点约 %.1f ns（sink=%d）".format(perSiteNs, sink),
        )

        // 只做量级断言：确认它没有慢到毫秒级——那是明显不合理的实现错误。
        org.junit.Assert.assertTrue("每站点超过 1ms，实现可能有误：$perSiteNs ns", perSiteNs < 1_000_000)
    }
}
