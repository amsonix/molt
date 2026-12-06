package io.github.amsonix.molt.internal.util

import java.io.File

/**
 * 产物输出路径的命名与向下兼容。
 *
 * 1.4.0 起目录名从历史遗留的 `shell-obfuscate` 改为 `molt`，merged mapping 文件名改为
 * `molt-mapping.txt`。两者都只是**路径**：产物内部标记（图片 metadata 的 marker、XML 注释、
 * 缓存 key）保持不变，否则旧产物的校验与增量复用会失效。
 *
 * 兼容策略：
 * - 写入：一律走新路径；
 * - 读取：新路径优先，不存在时回退旧路径（保证升级时 resources-mapping 不重滚；
 *   这是"已发布资源名不变"的关键）；
 * - merged mapping：同时镜像一份旧文件名，老 CI/符号工具不会因为改名而断。
 */
internal object MoltOutputPaths {
    const val ROOT = "molt"
    const val LEGACY_ROOT = "shell-obfuscate"
    const val MAPPING_FILE = "molt-mapping.txt"
    const val LEGACY_MAPPING_FILE = "shell-obfuscate-mapping.txt"

    /** 新 root 下的相对路径 → 旧 root 下的同相对路径。 */
    fun legacyOf(newRoot: File, relative: String): File =
        File(File(newRoot.parentFile, LEGACY_ROOT), relative)

    /** 新路径存在就用新的，否则用存在的旧路径，否则返回新路径（供首次构建决定写入位置）。 */
    fun preferExisting(new: File, legacy: File): File =
        if (new.isFile) new else if (legacy.isFile) legacy else new

    /** 把 merged mapping 镜像成旧文件名；同盘用硬链接避免 246MB 翻一倍，跨盘退回复制。 */
    fun mirrorLegacy(source: File, legacy: File) {
        if (source.canonicalFile == legacy.canonicalFile) return
        legacy.parentFile?.mkdirs()
        try {
            if (legacy.exists() && !legacy.delete()) error("cannot delete $legacy")
            java.nio.file.Files.createLink(legacy.toPath(), source.toPath())
        } catch (_: Throwable) {
            source.copyTo(legacy, overwrite = true)
        }
    }
}
