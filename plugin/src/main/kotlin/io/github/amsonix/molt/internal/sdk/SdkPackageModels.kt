package io.github.amsonix.molt.internal.sdk

import java.io.File

/**
 * 参与 SDK 整包合并的一个 AAR。
 *
 * [priority] 越小优先级越高（入口 = 0，embed 按声明顺序递增）。
 */
internal data class AarPackageSource(
    val label: String,
    val aar: File,
    val namespace: String,
    val priority: Int,
)

internal enum class SdkResourceConflictPolicy {
    /** 同名资源/路径内容不同即构建失败。 */
    FAIL,

    /** 低优先级条目被丢弃，冲突写进 merge-report。 */
    HOST_WINS,
    ;

    companion object {
        fun from(raw: String): SdkResourceConflictPolicy = when (raw.trim().lowercase()) {
            "hostwins", "host_wins" -> HOST_WINS
            else -> FAIL
        }
    }
}

internal class SdkPackageBuildException(message: String) : RuntimeException(message)

/** 合并过程中记录的覆盖/冲突，最终写入 merge-report.txt（通过的构建也保留）。 */
internal class SdkMergeReport {
    private val lines = mutableListOf<String>()

    fun note(message: String) {
        lines += message
    }

    fun overridden(message: String) {
        lines += "override: $message"
    }

    fun conflict(message: String) {
        lines += "conflict: $message"
    }

    fun render(): String = buildString {
        appendLine("# molt sdk package merge report")
        if (lines.isEmpty()) appendLine("no conflicts") else lines.forEach { appendLine(it) }
    }
}
