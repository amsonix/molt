package io.github.amsonix.molt.internal.util

import com.android.build.api.dsl.CommonExtension
import io.github.amsonix.molt.internal.util.SourceSetDirectoriesCompat
import org.gradle.api.Project
import java.io.File

/**
 * 从 app 与依赖图上的 android.library 模块收集资源 keep 文件。
 *
 * 兼容两条路径：
 * - 固定名 `res/raw/keep.xml`（历史行为，无论内容如何都收集）；
 * - aapt2 按内容识别的 keep 文件：res/raw 目录下含 `tools:keep` / `tools:discard` 的任意 XML 文件。
 */
internal object KeepXmlDiscovery {

    const val KEEP_XML_RELATIVE_PATH = "raw/keep.xml"

    private val KEEP_ATTRIBUTE = Regex("""tools\s*:\s*(keep|discard)\s*=""")

    fun keepXmlFilesInResDirs(resDirs: Iterable<File>): List<File> {
        val result = linkedSetOf<File>()
        resDirs.forEach { resDir ->
            val rawDir = File(resDir, "raw")
            val fixed = File(rawDir, "keep.xml")
            if (fixed.isFile) result += fixed
            rawDir.listFiles { file -> file.isFile && file.extension.equals("xml", ignoreCase = true) }
                ?.filter { file ->
                    file.name != "keep.xml" && KEEP_ATTRIBUTE.containsMatchIn(file.readText())
                }
                ?.forEach { result += it }
        }
        return result.distinctBy { it.absoluteFile.normalize() }
    }

    // AGP 8/9 的 app 与 library 扩展都实现新 DSL CommonExtension
    // （AGP 9 移除了旧 com.android.build.gradle.AppExtension / BaseExtension 注册）。
    fun discoverInAndroidProject(
        project: Project,
        android: CommonExtension<*, *, *, *, *, *>?,
    ): List<File> {
        if (android == null) return emptyList()
        return keepXmlFilesInResDirs(
            android.sourceSets.flatMap { SourceSetDirectoriesCompat.of(project, it, "getRes") },
        )
    }

    fun discoverInProject(project: Project): List<File> {
        val ext = project.extensions.findByType(CommonExtension::class.java)
        return discoverInAndroidProject(project, ext)
    }

    fun discoverForVariant(appProject: Project, variantName: String): List<File> {
        val result = linkedSetOf<File>()
        val appAndroid = appProject.extensions.findByType(CommonExtension::class.java)
        discoverInAndroidProject(appProject, appAndroid).forEach { result.add(it) }
        AppLibraryDependencyGraph.resolveLibraryProjects(appProject, listOf(variantName))
            .forEach { library -> discoverInProject(library).forEach { result.add(it) } }
        return result.toList()
    }
}
