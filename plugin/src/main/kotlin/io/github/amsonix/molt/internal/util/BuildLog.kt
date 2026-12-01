package io.github.amsonix.molt.internal.util

/**
 * 构建期日志出口。
 *
 * 为什么需要它：插件里有若干处（`ArtProfileSync`、`FileOperation`、
 * `AndroidDebugKeyStoreHelper`、`ResourcesObfuscator`、`OpenJDKJarSigner`）用的是
 * `java.util.logging`，而 Gradle 不桥接 JUL——**这些告警在构建输出里根本看不见**。
 * 结果是失败被静默吞掉，用户只能看到"构建成功但产物不对"。
 *
 * 设计取舍：**显式传参**，不做全局静态 sink。
 * 静态 sink 在 Gradle 里会跨任务泄漏（daemon 复用、并行执行），
 * 且忘记安装时又退回"静默"——那正是要修的问题。
 */
internal interface BuildLog {

    fun info(message: String)

    fun warn(message: String)

    fun error(message: String)

    companion object {
        /** 不输出。用于不关心日志的测试或内部调用。 */
        @JvmField
        val NONE: BuildLog = object : BuildLog {
            override fun info(message: String) = Unit
            override fun warn(message: String) = Unit
            override fun error(message: String) = Unit
        }
    }
}

/**
 * 用回调构造 [BuildLog]。Kotlin 侧通常直接接 Gradle 的 `logger`：
 *
 * ```
 * buildLogOf(
 *     info = { logger.info("molt: $it") },
 *     warn = { logger.warn("molt: $it") },
 *     error = { logger.error("molt: $it") },
 * )
 * ```
 */
internal fun buildLogOf(
    info: (String) -> Unit = {},
    warn: (String) -> Unit = {},
    error: (String) -> Unit = warn,
): BuildLog = object : BuildLog {
    override fun info(message: String) = info(message)
    override fun warn(message: String) = warn(message)
    override fun error(message: String) = error(message)
}
