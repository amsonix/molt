package io.github.amsonix.molt

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.bundling.Jar
import org.gradle.kotlin.dsl.named
import javax.inject.Inject

/**
 * 独立 JAR 通道插件（1.5.0）：纯 java-library / java 项目，jar 产物 class 层混淆。
 *
 * 为什么独立于 [MoltObfuscatePlugin]：后者的方法签名/常量池带 AGP 类型
 * （ApplicationExtension 等），Gradle 生成 decorated class 时会解析这些类型，
 * 纯 java 项目无法加载。独立插件只引用 Gradle 原生 API，不碰 AGP。
 */
class MoltJarPlugin : Plugin<Project> {

    override fun apply(target: Project) {
        val ext = target.extensions.create("moltJar", MoltJarExtension::class.java)
        listOf("java-library", "java").forEach { pluginId ->
            target.plugins.withId(pluginId) {
                configureJar(target, ext)
            }
        }
    }

    private fun configureJar(project: Project, ext: MoltJarExtension) {
        if (!ext.enabled.get()) return
        // java-library 会自动应用 java 插件，两个 withId 分支都会触发；只配一次。
        if (project.tasks.findByName("moltObfuscateJar") != null) return
        // 原地替换 jar 归档：jar task 产出后读入、混淆、写回同路径，
        // 下游消费 jar 的 provider 指向混淆后内容。输入输出同路径，关闭 up-to-date。
        val taskProvider = project.tasks.register(
            "moltObfuscateJar",
            MoltObfuscateJarTask::class.java,
        ) {
            cffEnabled.set(ext.cffEnabled)
            includeClasses.set(ext.includeClasses)
            excludeMethods.set(ext.excludeMethods)
            maxInstructions.set(ext.maxInstructions)
            maxBlocks.set(ext.maxBlocks)
            skipLoops.set(ext.skipLoops)
            outputs.upToDateWhen { false }
        }
        project.afterEvaluate {
            val jar = project.tasks.findByName("jar") as? Jar ?: return@afterEvaluate
            val archive = jar.archiveFile
            val moltTask = taskProvider.get()
            moltTask.inputJar.set(archive)
            moltTask.outputJar.set(archive)
            jar.finalizedBy(moltTask)
        }
    }
}

abstract class MoltJarExtension @Inject constructor(project: Project) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)

    /** 当前阶段只有 CFF；改名/字符串加密属阶段 B。 */
    val cffEnabled: Property<Boolean> = project.objects.property(Boolean::class.java).convention(true)

    /** 内部名，如 `com/example/Foo`；为空则不处理任何类。 */
    val includeClasses: ListProperty<String> =
        project.objects.listProperty(String::class.java).convention(emptyList())

    val excludeMethods: ListProperty<String> =
        project.objects.listProperty(String::class.java).convention(emptyList())

    val maxInstructions: Property<Int> = project.objects.property(Int::class.java).convention(120)
    val maxBlocks: Property<Int> = project.objects.property(Int::class.java).convention(12)
    val skipLoops: Property<Boolean> = project.objects.property(Boolean::class.java).convention(false)
}
