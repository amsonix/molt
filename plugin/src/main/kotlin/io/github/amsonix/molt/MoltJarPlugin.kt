package io.github.amsonix.molt

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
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
        check(target.extensions.findByName("molt") == null) {
            "molt-jar 与 molt(Android) 插件不能同时应用（extension 名冲突）"
        }
        val ext = target.extensions.create("molt", MoltJarExtension::class.java)
        listOf("java-library", "java").forEach { pluginId ->
            target.plugins.withId(pluginId) {
                configureJar(target, ext)
            }
        }
    }

    private fun configureJar(project: Project, ext: MoltJarExtension) {
        // 不在注册时读 enabled：withId 回调发生在用户 molt{} DSL 之前，此时读到的还是默认值。
        // 用 onlyIf 在执行期判断，配置顺序无关。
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
            stringEncryptEnabled.set(ext.stringEncryptEnabled)
            decryptVariants.set(ext.decryptVariants)
            // 主密钥与 seed 解耦：未配置时每次构建随机生成（懒生成一次，避免多次求值出不同 key）。
            val generatedKey = lazy {
                io.github.amsonix.molt.internal.transform.StringEncryptor.randomKeyHex().also {
                    project.logger.warn(
                        "molt: stringEncrypt.key 未设置——本次构建随机生成 128-bit 字符串加密主密钥" +
                            "（产物不可复现）；CI 请显式固定 stringEncrypt.key",
                    )
                }
            }
            keyHex.set(
                ext.key.map { it.lowercase() }.orElse(project.provider { generatedKey.value }),
            )
            perSitePatterns.set(ext.perSitePatterns)
            if (project.providers.gradleProperty("molt.failOnConstantValueLeak")
                    .orNull?.toBoolean() == true
            ) {
                leakGate.set("fail")
            } else {
                leakGate.set(ext.leakGate)
            }
            seed.set(ext.seed)
            projectPackagePrefixes.set(ext.projectPackagePrefixes)
            renameClasses.set(ext.renameClasses)
            classMapping.set(ext.classMapping)
            onlyIf { ext.enabled.get() }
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

    /** 字符串加密（opt-in）：LDC 密文化，StringFog helper 打进 jar。 */
    val stringEncryptEnabled: Property<Boolean> =
        project.objects.property(Boolean::class.java).convention(false)

    /**
     * 解密入口数量（与 Android `stringEncrypt.decryptVariants` 同默认 4）：生成 `d0..dN-1`，
     * 调用点按密文哈希分配——hook 单个入口只拿到它覆盖的那部分明文。
     */
    val decryptVariants: Property<Int> =
        project.objects.property(Int::class.java).convention(4)

    /**
     * 字符串加密主密钥（32 位十六进制 = 16 字节）。不设置时每次构建随机生成（产物不可复现）。
     * seed 只影响名字/随机化，不再决定密钥。
     */
    val key: Property<String> =
        project.objects.property(String::class.java)

    /** 命中这些正则的字符串按站点用独立 key（1.6，与 Android stringEncrypt.perSitePatterns 同义）。 */
    val perSitePatterns: ListProperty<String> =
        project.objects.listProperty(String::class.java).convention(emptyList())

    /** 字符串自检门禁：fail / warn（默认）/ off（1.6，JAR 的 class-file 产物）。 */
    val leakGate: Property<String> =
        project.objects.property(String::class.java).convention("warn")

    /** 混淆 seed：决定密文 key；同一 seed 可复现。 */
    val seed: Property<Int> = project.objects.property(Int::class.java).convention(7)

    /** 工程包前缀（内部名，如 com/example）——只有这些包内的类参与字符串加密。 */
    val projectPackagePrefixes: ListProperty<String> =
        project.objects.listProperty(String::class.java).convention(emptyList())

    /** 类名改名（opt-in，默认关——反射/ServiceLoader 风险，用户需自行 keep）。 */
    val renameClasses: Property<Boolean> = project.objects.property(Boolean::class.java).convention(false)

    /** 显式类名映射（internal name -> internal name）；只改这里列出的类。 */
    val classMapping: MapProperty<String, String> =
        project.objects.mapProperty(String::class.java, String::class.java).convention(emptyMap())
}
