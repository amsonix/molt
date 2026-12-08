package io.github.amsonix.molt

import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * 统一入口插件：`io.github.amsonix.molt` 指向本类。
 *
 * 本类**零 AGP 引用**——纯 java 项目也能加载（Gradle 生成 decorated class 时解析
 * 方法签名/常量池，若直接指向 MoltObfuscatePlugin 会因 AGP 类型加载失败）。
 * 按项目实际应用的插件，用字符串 id 委托到内部实现：
 *  - com.android.application / com.android.library → io.github.amsonix.molt-android
 *  - java-library / java → io.github.amsonix.molt-jar
 *
 * 字符串 id 经 PluginManager 解析，不会让本类常量池静态引用任何实现插件类。
 */
class MoltPlugin : Plugin<Project> {

    override fun apply(target: Project) {
        var delegated = false
        fun delegate(id: String) {
            if (delegated) return
            delegated = true
            target.pluginManager.apply(id)
        }
        target.plugins.withId("com.android.application") { delegate("io.github.amsonix.molt-android") }
        target.plugins.withId("com.android.library") { delegate("io.github.amsonix.molt-android") }
        // java-library 隐含 java 插件，两个回调都会触发；delegate 只执行一次。
        target.plugins.withId("java-library") { delegate("io.github.amsonix.molt-jar") }
        target.plugins.withId("java") { delegate("io.github.amsonix.molt-jar") }
    }
}
