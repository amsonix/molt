package io.github.amsonix.molt.internal.aar

import java.io.File

/**
 * 参与 AAR 整包合并的一个 AAR。
 *
 * [priority] 越小优先级越高（入口 = 0，embed 按声明顺序递增）。
 */
internal data class AarPackageSource(
    val label: String,
    val aar: File,
    val namespace: String,
    val priority: Int,
)

/** 整包模式：关闭 / 单模块 / 整包。 */
internal enum class AarPackageMode {
    /** 不启用 aarPackage：library 只享受编译期能力，产物不被触碰。 */
    OFF,

    /** 只处理入口模块自己，不合并任何工程依赖。 */
    SINGLE,

    /** 合并运行时闭包里的工程依赖（含传递），产出自包含 AAR。 */
    MERGE,
    ;

    companion object {
        /** 只接受 `off` / `single` / `merge`；写错直接失败，避免静默退化成某个默认模式。 */
        fun from(raw: String): AarPackageMode? = when (raw.trim().lowercase()) {
            "off", "none", "disabled" -> OFF
            "single" -> SINGLE
            "merge" -> MERGE
            else -> null
        }
    }
}

internal enum class AarResourceConflictPolicy {
    /** 同名资源/路径内容不同即构建失败。 */
    FAIL,

    /** 低优先级条目被丢弃，冲突写进 merge-report。 */
    FIRST_WINS,
    ;

    companion object {
        fun from(raw: String): AarResourceConflictPolicy = when (raw.trim().lowercase()) {
            // hostWins 是旧名（host 容易被读成"宿主 app"），保留别名不破坏现有配置
            "firstwins", "first_wins", "hostwins", "host_wins" -> FIRST_WINS
            else -> FAIL
        }
    }
}

internal class AarPackageBuildException(message: String) : RuntimeException(message)

/** 合并过程中记录的覆盖/冲突，最终写入 merge-report.txt（通过的构建也保留）。 */
internal class AarMergeReport {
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
        appendLine("# molt aar package merge report")
        if (lines.isEmpty()) appendLine("no conflicts") else lines.forEach { appendLine(it) }
    }
}
