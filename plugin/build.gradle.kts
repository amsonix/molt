plugins {
    `kotlin-dsl`
    java
    jacoco
    `maven-publish`
    signing
}

import groovy.util.Node
import groovy.util.NodeList
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.publish.tasks.GenerateModuleMetadata
import org.gradle.api.tasks.bundling.Jar
import org.gradle.plugins.signing.Sign
import org.gradle.plugins.signing.SigningExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.plugin.devel.tasks.PluginUnderTestMetadata
import java.util.Properties

group = "io.github.amsonix.molt"
version = providers.gradleProperty("moltVersion").orElse("1.7.0").get()

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_0)
        apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_0)
    }
}

tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    maxHeapSize = "2g"
    dependsOn("compileKotlin", "pluginUnderTestMetadata")
    doFirst {
        val metadata = layout.buildDirectory
            .file("pluginUnderTestMetadata/plugin-under-test-metadata.properties")
            .get().asFile
        check(metadata.isFile) {
            "Missing $metadata — pluginUnderTestMetadata must run before TestKit probes"
        }
        val props = Properties().apply { metadata.inputStream().use { load(it) } }
        val agpVersion = providers.gradleProperty("testAgp").orElse("8.13.2").get()
        systemProperty("MOLT_TEST_AGP", agpVersion)
        systemProperty("MOLT_TEST_GRADLE", providers.gradleProperty("testGradle").orElse("8.13").get())
        systemProperty(
            "MOLT_PLUGIN_CLASSPATH",
            probePluginClasspath(
                moltClasspath = filterPluginUnderTestClasspath(props),
                agpVersion = agpVersion,
            ),
        )
        systemProperty("MOLT_REPO_ROOT", rootProject.projectDir.absolutePath)
        // 测试 worker 不继承客户端环境，显式转发 transform E2E 开关。
        providers.environmentVariable("RUN_SHELL_TRANSFORM_E2E").orNull?.let { enabled ->
            systemProperty("RUN_SHELL_TRANSFORM_E2E", enabled)
        }
        providers.environmentVariable("MOLT_PROBE_JAVA_HOME").orNull
            ?.takeIf { it.isNotBlank() }
            ?.let { javaHome -> systemProperty("MOLT_PROBE_JAVA_HOME", javaHome) }
        providers.gradleProperty("moltFeature").orNull?.let { featureId ->
            systemProperty("MOLT_FEATURE_PROBE", featureId)
        }
        if (providers.environmentVariable("MOLT_PROBE_CHINA_MIRROR").orNull != "0") {
            systemProperty("MOLT_PROBE_CHINA_MIRROR", "1")
        }
    }
}

fun isHostGradleToolchainJar(path: String): Boolean {
    val normalized = path.replace('\\', '/')
    if (normalized.contains("generated-gradle-jars")) return true
    if (Regex("""/\.gradle/(caches|wrapper/dists)/8\.1[3-9]/""").containsMatchIn(normalized)) return true
    if (Regex("""/gradle-8\.1[3-9]-""").containsMatchIn(normalized)) return true
    val name = File(path).name
    return name.startsWith("gradle-api-") ||
        name.startsWith("gradle-kotlin-dsl-") ||
        name.startsWith("gradle-installation-beacon-") ||
        name.startsWith("gradle-worker-services-") ||
        name.startsWith("gradle-runtime-api-info-")
}

/** 宿主 AGP 8.13 的 aapt2-proto 为 Java 21；Gradle 8.0–8.4 TestKit 无法加载，改由 probe AGP 传递依赖提供。 */
fun isHostPinnedAapt2Proto(path: String): Boolean =
    path.replace('\\', '/').contains("aapt2-proto")

fun filterPluginUnderTestClasspath(props: Properties): String =
    props.getProperty("implementation-classpath")
        .split(File.pathSeparatorChar)
        .filter { path ->
            path.isNotBlank() &&
                !path.contains("${File.separator}com.android.tools.build${File.separator}gradle${File.separator}") &&
                !path.contains("firebase-crashlytics-gradle") &&
                !isHostGradleToolchainJar(path) &&
                !isHostPinnedAapt2Proto(path)
        }
        .joinToString(File.pathSeparator)

/** Molt jar + runtime deps + AGP version under probe (must match -PtestAgp for TestKit to load AppExtension). */
fun probePluginClasspath(moltClasspath: String, agpVersion: String): String {
    val agpArtifacts = configurations.detachedConfiguration(
        dependencies.create("com.android.tools.build:gradle:$agpVersion"),
    ).apply { isTransitive = true }.resolve().map { it.absolutePath }
    return (moltClasspath.split(File.pathSeparatorChar).filter { it.isNotBlank() } + agpArtifacts)
        .distinct()
        .joinToString(File.pathSeparator)
}

tasks.withType<PluginUnderTestMetadata>().configureEach {
    // Jar + runtime only — never compileOnly AGP (would break multi-AGP matrix probes).
    pluginClasspath.setFrom(
        tasks.named<Jar>("jar").flatMap { it.archiveFile },
        configurations.runtimeClasspath,
    )
    doLast {
        val propsFile = outputDirectory.file("plugin-under-test-metadata.properties").get().asFile
        val props = Properties().apply { propsFile.inputStream().use { load(it) } }
        val filtered = filterPluginUnderTestClasspath(props)
        props.setProperty("implementation-classpath", filtered)
        propsFile.outputStream().use { props.store(it, "molt plugin under test — AGP added per probe row") }
    }
}

dependencies {
    implementation(project(":resource-keep"))
    compileOnly(libs.android.gradle.plugin)
    compileOnly(libs.firebase.crashlytics.gradle.plugin)
    implementation("com.google.code.gson:gson:2.13.0")
    // 1.5.0 阶段 B：compileOnly 化，避免纯 java 项目解析插件 classpath 时需 google() 仓库。
    // Android 通道运行时由 AGP 传递提供 bundletool（需 AGP ≥ 8.0.2）。
    compileOnly("com.android.tools.build:bundletool:1.17.2")
    testImplementation("com.android.tools.build:bundletool:1.17.2")
    // compileOnly：避免 Java 21 的 8.13 proto 进入发布 classpath（Gradle 8.0 / AGP 8.0 宿主无法加载）。
    // 运行时由宿主 AGP 传递依赖提供；bundle/apk transform 需 AGP ≥ 8.0.2。
    compileOnly("com.android.tools.build:aapt2-proto:8.13.2-14304508")
    // 单元测试直接构建 com.android.aapt.Resources；不进 pluginUnderTestMetadata runtime。
    testImplementation("com.android.tools.build:aapt2-proto:8.13.2-14304508")
    implementation("com.google.guava:guava:32.1.3-jre")
    implementation("commons-io:commons-io:2.15.1")
    implementation("commons-codec:commons-codec:1.16.0")
    implementation("com.google.protobuf:protobuf-java:3.25.5")
    implementation("org.smali:dexlib2:2.5.2")
    // AAR 通道的 classes.jar 改写（ClassRemapper 在 asm-commons）；AGP 提供了 asm core，但不一定含 commons。
    implementation("org.ow2.asm:asm-commons:9.8")
    compileOnly("org.ow2.asm:asm-analysis:9.8")
    compileOnly("org.jetbrains:annotations:24.1.0")
    testImplementation(libs.android.gradle.plugin)
    testImplementation(libs.firebase.crashlytics.gradle.plugin)
    testImplementation(libs.junit)
    testImplementation(gradleTestKit())
}

// TestKit pluginClasspath = molt jar + runtime deps + matching AGP (-PtestAgp).
// Strip host Gradle 8.13 API jars so Gradle 8.0–8.2 TestKit can instrument the classpath.

tasks.named<Jar>("jar") {
    dependsOn(":resource-keep:classes")
    from(project(":resource-keep").sourceSets.main.get().output)
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

gradlePlugin {
    plugins {
        create("molt") {
            id = "io.github.amsonix.molt"
            implementationClass = "io.github.amsonix.molt.MoltPlugin"
            displayName = "Molt"
            description =
                "Build-time code & resource obfuscation for Android and pure JVM projects. One id, auto-dispatches by project type."
            tags.set(listOf("android", "jvm", "obfuscation", "protection", "molt"))
        }
        // 内部实现 id：由 MoltPlugin 按项目类型委托，用户无需直接使用。
        create("moltAndroid") {
            id = "io.github.amsonix.molt-android"
            implementationClass = "io.github.amsonix.molt.MoltObfuscatePlugin"
            displayName = "Molt Android"
            description = "Internal implementation for Android projects (use io.github.amsonix.molt)."
            tags.set(listOf("android", "obfuscation", "molt"))
        }
        create("moltJar") {
            id = "io.github.amsonix.molt-jar"
            implementationClass = "io.github.amsonix.molt.MoltJarPlugin"
            displayName = "Molt for JVM"
            description = "Internal implementation for pure JVM projects (use io.github.amsonix.molt)."
            tags.set(listOf("jvm", "java", "obfuscation", "molt"))
        }
    }
}

val rootGradleProperties = Properties().apply {
    file("../gradle.properties").takeIf { it.isFile }?.inputStream()?.use { stream ->
        load(stream)
    }
}

fun nexusCredential(name: String): String? =
    providers.gradleProperty(name)
        .orElse(providers.environmentVariable(name))
        .orNull
        ?: rootGradleProperties.getProperty(name)

val sourcesJar by tasks.registering(Jar::class) {
    archiveClassifier.set("sources")
    from(sourceSets.main.get().allSource)
}

// Central 要求同时发布 sources 与 javadoc。Kotlin 源码没有 javadoc，这里给一个空 jar：
// 校验只要求分类器存在，不要求内容非空。
val javadocJar by tasks.registering(Jar::class) {
    archiveClassifier.set("javadoc")
}

// 发布产物敏感信息门禁（1.6.0 P0-2）。
//
// 为什么必须挡在 publish 之前：Maven Central 的 release 不可撤回，一行含真实
// 标识的源码注释会永久留在 *-sources.jar 里（1.4.0 已发生）。
//
// 规则不写在本仓库：内置的只有结构性规则（绝对路径 / 私网地址 / 令牌形态），
// 真实标识必须经 MOLT_SENSITIVE_PATTERNS 或 --patterns 注入，避免门禁自身成为泄露源。
val scanPublishArtifactsScript = rootProject.file("scripts/scan_publish_artifacts.py")

tasks.register<Exec>("verifyPublishArtifacts") {
    description = "Scan publishable jars for sensitive identifiers before they are published"
    group = "verification"
    dependsOn(sourcesJar, javadocJar, tasks.named("jar"))
    val libsDir = layout.buildDirectory.dir("libs")
    inputs.files(sourcesJar, javadocJar, tasks.named("jar"))
    doFirst {
        if (!scanPublishArtifactsScript.isFile) {
            throw GradleException("缺少门禁脚本: ${scanPublishArtifactsScript.absolutePath}")
        }
        // 优先 Gradle 属性（`-PmoltSensitivePatterns=...`）：环境变量在 Gradle daemon
        // 下会被复用配置期的快照，CI 注入的规则会被静默忽略，门禁形同虚设。
        // 环境变量仅作回退（`--no-daemon` 或直接调脚本时有效）。
        val patterns = providers.gradleProperty("moltSensitivePatterns").orNull
            ?: providers.environmentVariable("MOLT_SENSITIVE_PATTERNS").orNull
        patterns?.takeIf { it.isNotBlank() }
            ?.let { environment("MOLT_SENSITIVE_PATTERNS", it) }
    }
    commandLine(
        "python3",
        scanPublishArtifactsScript.absolutePath,
        libsDir.get().asFile.absolutePath,
    )
}

// 所有 Maven 发布路径都必须先过门禁。
// 用 matching 而非 named：publishPlugins 只在 Portal init script 应用 plugin-publish 后才存在，
// named 会在普通构建里提前实例化并报错。
tasks.matching { it.name == "publishPlugins" || it.name == "publishMoltToGradlePortal" }
    .configureEach { dependsOn("verifyPublishArtifacts") }
tasks.withType<org.gradle.api.publish.maven.tasks.PublishToMavenRepository>()
    .configureEach { dependsOn("verifyPublishArtifacts") }

publishing {
    repositories {
        // Maven Central（Sonatype Central Portal 的兼容 staging 端点）。
        // 凭据只从环境/属性读取；缺凭据时仓库不注册，普通构建与 publishToMavenLocal 不受影响。
        val centralUser = nexusCredential("MAVEN_CENTRAL_USERNAME")
        val centralPass = nexusCredential("MAVEN_CENTRAL_PASSWORD")
        if (centralUser != null && centralPass != null) {
            maven {
                name = "central"
                url = uri(
                    "https://ossrh-staging-api.central.sonatype.com/service/local/staging/deploy/maven2/",
                )
                credentials {
                    username = centralUser
                    password = centralPass
                }
            }
        }
        // Internal repository host is supplied via NEXUS_URL; do not hard-code it in the public repo.
        val nexusUrl = nexusCredential("NEXUS_URL")?.trimEnd('/')
        val nexusUser = nexusCredential("NEXUS_USERNAME")
        val nexusPass = nexusCredential("NEXUS_PASSWORD")
        if (nexusUrl != null && nexusUser != null && nexusPass != null) {
            maven {
                val isSnapshot = version.toString().endsWith("SNAPSHOT")
                url = uri(
                    if (isSnapshot) {
                        "$nexusUrl/repository/gradle-snapshots/"
                    } else {
                        "$nexusUrl/repository/gradle/"
                    },
                )
                credentials {
                    username = nexusUser
                    password = nexusPass
                }
                isAllowInsecureProtocol = true
            }
        }
    }
    publications.withType<MavenPublication>().configureEach {
        // 所有 publication（含 Gradle plugin marker）都要带完整 POM 元数据，Central 才收。
        pom {
            name.set("molt")
            description.set(
                "Reproducible build-time Android obfuscation: R8 overlay, resource-name " +
                    "obfuscation (APK/AAB/AAR), string/asset encryption, junk code, kernel-level " +
                    "verification.",
            )
            url.set("https://github.com/amsonix/molt")
            licenses {
                license {
                    name.set("Apache-2.0")
                    url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    distribution.set("repo")
                }
            }
            developers {
                developer {
                    id.set("amsonix")
                    name.set("amsonix")
                    url.set("https://github.com/amsonix")
                }
            }
            scm {
                connection.set("scm:git:https://github.com/amsonix/molt.git")
                developerConnection.set("scm:git:ssh://git@github.com/amsonix/molt.git")
                url.set("https://github.com/amsonix/molt")
            }
        }
        if (name != "pluginMaven") return@configureEach
        // sources/javadoc 只在 Maven Central 发布时加：
        // Central 要求 classifier 齐全；Plugin Portal 的 plugin-publish 会自己从
        // java component 提供同名 artifact，这里再加会让 Portal 收到两份而拒绝。
        if (providers.gradleProperty("centralPublish").isPresent) {
            artifact(sourcesJar)
            artifact(javadocJar)
        }
        pom.withXml {
            val deps = asNode().get("dependencies") as? NodeList ?: return@withXml
            val depsNode = deps.firstOrNull() as? Node ?: return@withXml
            depsNode.children()
                .filterIsInstance<Node>()
                .filter { dep ->
                    (dep.get("artifactId") as? NodeList)?.text() == "resource-keep"
                }
                .forEach { depsNode.remove(it) }
        }
    }
}

// 签名按需启用：本地/CI 无密钥时跳过（publishToMavenLocal 不应被 GPG 卡住）。
val signingKey = providers.environmentVariable("SIGNING_KEY")
    .orElse(providers.gradleProperty("signingKey"))
    .orNull
val signingPassword = providers.environmentVariable("SIGNING_PASSWORD")
    .orElse(providers.gradleProperty("signingPassword"))
    .orNull
if (!signingKey.isNullOrBlank() && !signingPassword.isNullOrBlank()) {
    configure<SigningExtension> {
        useInMemoryPgpKeys(signingKey, signingPassword)
        sign(publishing.publications)
    }
}

// 无密钥时**跳过**签名任务，而不是让它带着 "no configured signatory" 崩掉。
// 背景：`com.gradle.plugin-publish` 会为 marker publication 自动注册 sign 任务
// （`signMoltAndroidPluginMarkerMavenPublication`），即使本工程从未调用 sign()。
// 缺 SIGNING_KEY 时那类任务没有 signatory，会在 Gradle Plugin Portal 发布路径上
// 以一句无关的签名错误终止，把"凭证没配"伪装成"发布逻辑有问题"。
// 有密钥时行为不变（仍然签名）；没密钥时签名产物缺席，Portal 上传仍会明确失败。
tasks.withType<Sign>().configureEach {
    val hasSigningKey = !signingKey.isNullOrBlank() && !signingPassword.isNullOrBlank()
    onlyIf("signing key present") { hasSigningKey }
}

tasks.withType<GenerateModuleMetadata>().configureEach {
    if (name != "generateMetadataFileForPluginMavenPublication") return@configureEach
    doLast {
        val moduleFile = outputFile.asFile.get()
        @Suppress("UNCHECKED_CAST")
        val module = groovy.json.JsonSlurper().parseText(moduleFile.readText()) as MutableMap<String, Any>
        @Suppress("UNCHECKED_CAST")
        val variants = module["variants"] as? MutableList<MutableMap<String, Any>> ?: return@doLast
        variants.forEach { variant ->
            @Suppress("UNCHECKED_CAST")
            val deps = variant["dependencies"] as? MutableList<MutableMap<String, Any>> ?: return@forEach
            deps.removeIf { it["module"] == "resource-keep" }
            if (deps.isEmpty()) variant.remove("dependencies")
        }
        moduleFile.writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(module)))
    }
}

fun integrationVariant(): String =
    providers.gradleProperty("integrationVariant").orElse("googleRelease").get()

fun sampleProjectDir(): File = rootProject.projectDir.resolve("sample")

fun optionalIntegrationRoot(): File? {
    providers.gradleProperty("integrationRoot").orNull?.let { return File(it) }
    System.getenv("MOLT_INTEGRATION_ROOT")?.takeIf { it.isNotBlank() }?.let { return File(it) }
    return null
}

fun integrationApkReleaseDir(root: File): File =
    File(root, "app/build/outputs/apk/google/release")

fun hasIntegrationReleaseApk(root: File): Boolean =
    integrationApkReleaseDir(root).listFiles()
        .orEmpty()
        .any { it.isFile && it.name.endsWith(".apk") && !it.name.startsWith("mapping-rewrite-") }

/** 插件模块自定义任务名（非 moltObfuscate* 前缀）也归入 molt 分组。 */
private val moltPluginTaskNames = setOf(
    "publishMoltObfuscatePlugin",
    "publishMoltToGradlePortal",
    "quickDexVerify",
    "dexComponentRenameIntegrationTest",
    "dexMappingRewriteApkGeneratorTest",
    "dexIdentityRoundTripApkGeneratorTest",
    "moltObfuscateAgpCompatTest",
    "moltObfuscateAgpCompatE2eTest",
    "moltObfuscateAgpCompatBundleE2eTest",
    "moltObfuscateAgpCompatRenameApkE2eTest",
    "moltObfuscateAgpCompatRenameAabE2eTest",
    "moltObfuscateAgpCompat16Test",
    "moltObfuscateAgpCompatR6Test",
    "moltObfuscateAgpCompatMatrix",
    "moltObfuscateFeatureProbeTest",
    "moltObfuscateFeatureProbeMatrix",
    "moltObfuscateFeatureProbeNightly",
)

fun registerAgpCompatTest(
    name: String,
    description: String,
    testMethod: String,
    requireE2e: Boolean = false,
    testClass: String = "io.github.amsonix.molt.AgpCompatibilityTest",
    minAgp: String? = null,
) {
    tasks.register<Test>(name) {
        this.description = description
        group = "molt"
        dependsOn("testClasses", "pluginUnderTestMetadata")
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        filter.includeTestsMatching("$testClass.$testMethod")
        val testAgp = providers.gradleProperty("testAgp").orElse("8.13.2")
        val testGradle = providers.gradleProperty("testGradle").orElse("8.13")
        inputs.property("agp", testAgp)
        inputs.property("gradle", testGradle)
        doFirst {
            if (requireE2e) {
                systemProperty("RUN_SHELL_TRANSFORM_E2E", "1")
            }
            if (minAgp != null) {
                fun versionParts(raw: String): List<Int> =
                    raw.split('.').mapNotNull { it.toIntOrNull() }
                val required = versionParts(minAgp)
                val actual = versionParts(testAgp.get())
                val actualAtLeast =
                    actual.getOrElse(0) { 0 } > required.getOrElse(0) { 0 } ||
                        (actual.getOrElse(0) { 0 } == required.getOrElse(0) { 0 } &&
                            actual.getOrElse(1) { 0 } >= required.getOrElse(1) { 0 })
                check(actualAtLeast) {
                    "$name requires -PtestAgp>=$minAgp (got ${testAgp.get()}); refusing to let R6 silently skip"
                }
            }
        }
    }
}

registerAgpCompatTest(
    name = "moltObfuscateAgpCompatTest",
    description = "AGP matrix smoke: molt prepare/resources/junk (-PtestAgp -PtestGradle)",
    testMethod = "smoke_moltTasksRunAgainstConfiguredAgp",
)

registerAgpCompatTest(
    name = "moltObfuscateAgpCompatE2eTest",
    description = "AGP probe E2E: assemble + APK transform (-PtestAgp -PtestGradle)",
    testMethod = "smoke_assembleReleaseApkTransformAgainstConfiguredAgp",
    requireE2e = true,
)

registerAgpCompatTest(
    name = "moltObfuscateAgpCompatBundleE2eTest",
    description = "AGP probe E2E: bundle + AAB transform (-PtestAgp -PtestGradle)",
    testMethod = "smoke_bundleReleaseAabTransformAgainstConfiguredAgp",
    requireE2e = true,
)

registerAgpCompatTest(
    name = "moltObfuscateAgpCompatRenameApkE2eTest",
    description = "AGP probe E2E: assemble + APK transform with rename (-PtestAgp -PtestGradle)",
    testMethod = "smoke_assembleReleaseApkTransformWithRenameAgainstConfiguredAgp",
    requireE2e = true,
)

registerAgpCompatTest(
    name = "moltObfuscateAgpCompatRenameAabE2eTest",
    description = "AGP probe E2E: bundle + AAB transform with rename (-PtestAgp -PtestGradle)",
    testMethod = "smoke_bundleReleaseAabTransformWithRenameAgainstConfiguredAgp",
    requireE2e = true,
)

registerAgpCompatTest(
    name = "moltObfuscateAgpCompat16Test",
    description = "AGP matrix smoke: 1.6 string encryption key/per-site/gate/DEX verification (-PtestAgp -PtestGradle)",
    testMethod = "smoke_1_6StringEncryptionAgainstConfiguredAgp",
)

registerAgpCompatTest(
    name = "moltObfuscateAgpCompatR6Test",
    description = "AGP 9.1 R6 probes: -applymapping x repackageclasses; optimizedResourceShrinking x resource rewrite",
    testMethod = "*",
    requireE2e = true,
    testClass = "io.github.amsonix.molt.R6InteractionTest",
    minAgp = "9.1",
)

tasks.register<Exec>("moltObfuscateAgpCompatMatrix") {
    description = "Probe AGP support range (tools/agp-compat.sh → build/reports/agp-compat/report.md)"
    group = "molt"
    workingDir = rootProject.projectDir
    commandLine(rootProject.projectDir.resolve("tools/agp-compat.sh").absolutePath)
}

fun registerFeatureProbeTest(
    name: String,
    description: String,
    featureId: String,
) {
    tasks.register<Test>(name) {
        this.description = description
        group = "molt"
        dependsOn("testClasses", "pluginUnderTestMetadata")
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        filter.includeTestsMatching("io.github.amsonix.molt.FeatureProbeTest.featureProbeRunsConfiguredRow")
        val testAgp = providers.gradleProperty("testAgp").orElse("8.13.2")
        val testGradle = providers.gradleProperty("testGradle").orElse("8.13")
        inputs.property("feature", featureId)
        inputs.property("agp", testAgp)
        inputs.property("gradle", testGradle)
        doFirst {
            systemProperty("MOLT_FEATURE_PROBE", featureId)
            systemProperty("MOLT_TEST_AGP", testAgp.get())
            systemProperty("MOLT_TEST_GRADLE", testGradle.get())
            systemProperty("RUN_SHELL_TRANSFORM_E2E", "1")
        }
    }
}

tasks.register<Test>("moltObfuscateFeatureProbeTest") {
    description = "Feature matrix probe (-PmoltFeature=F01-overlay-rename -PtestAgp -PtestGradle)"
    group = "molt"
    dependsOn("testClasses", "pluginUnderTestMetadata")
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("io.github.amsonix.molt.FeatureProbeTest.featureProbeRunsConfiguredRow")
    // 缺参数时不要在这里 error：任务配置会在**任何**构建里被 realize（例如 publishPlugins），
    // 那样连发布都被挡住。改成 onlyIf 跳过 + 执行期再报错。
    val feature = providers.gradleProperty("moltFeature")
        .orElse(providers.environmentVariable("MOLT_FEATURE_PROBE"))
        .orNull
    val testAgp = providers.gradleProperty("testAgp").orElse("8.13.2")
    val testGradle = providers.gradleProperty("testGradle").orElse("8.13")
    inputs.property("feature", feature ?: "")
    inputs.property("agp", testAgp)
    inputs.property("gradle", testGradle)
    onlyIf("moltFeature 或 MOLT_FEATURE_PROBE 已设置") { feature != null }
    doFirst {
        checkNotNull(feature) {
            "Set -PmoltFeature=<feature_id> or MOLT_FEATURE_PROBE"
        }
        systemProperty("MOLT_FEATURE_PROBE", feature)
        systemProperty("MOLT_TEST_AGP", testAgp.get())
        systemProperty("MOLT_TEST_GRADLE", testGradle.get())
        systemProperty("RUN_SHELL_TRANSFORM_E2E", "1")
    }
}

registerFeatureProbeTest(
    name = "moltObfuscateTransformE2eTest",
    description = "Alias → feature probe F05-arsc-apk (APK transform E2E)",
    featureId = "F05-arsc-apk",
)

registerFeatureProbeTest(
    name = "moltObfuscateTransformBundleE2eTest",
    description = "Alias → feature probe F06-arsc-aab (AAB transform E2E)",
    featureId = "F06-arsc-aab",
)

registerFeatureProbeTest(
    name = "moltObfuscateTransformRenameE2eTest",
    description = "Alias → feature probe F09-rename-apk (APK transform + rename E2E)",
    featureId = "F09-rename-apk",
)

tasks.register<Exec>("moltObfuscateFeatureProbeMatrix") {
    description = "Probe molt feature presets (tools/feature-probe.sh → build/reports/feature-probe/report.md)"
    group = "molt"
    workingDir = rootProject.projectDir
    commandLine(rootProject.projectDir.resolve("tools/feature-probe.sh").absolutePath)
    environment(
        "FEATURE_PROBE_TIER" to providers.gradleProperty("featureProbeTier").orElse("all").get(),
    )
}

tasks.register<Exec>("moltObfuscateFeatureProbeNightly") {
    description = "Feature probe nightly tier (tools/feature-probe.sh FEATURE_PROBE_TIER=nightly)"
    group = "molt"
    workingDir = rootProject.projectDir
    commandLine(rootProject.projectDir.resolve("tools/feature-probe.sh").absolutePath)
    environment("FEATURE_PROBE_TIER" to "nightly")
}

tasks.register("publishMoltObfuscatePlugin") {
    description = "Publish resource-keep + Molt plugin to Nexus"
    dependsOn(
        project(":resource-keep").tasks.named("publish"),
        tasks.named("publish"),
    )
}

tasks.register<Exec>("publishMoltToGradlePortal") {
    description = "Publish Molt plugin to Gradle Plugin Portal (uses gradle/portal-publish.init.gradle)"
    group = "molt"
    workingDir = rootProject.projectDir
    val initScript = rootProject.file("gradle/portal-publish.init.gradle")
    val publishArgs = mutableListOf(
        rootProject.projectDir.resolve("gradlew").absolutePath,
        "-I",
        initScript.absolutePath,
        ":plugin:publishPlugins",
        "--no-daemon",
    )
    listOf("gradle.publish.key", "gradle.publish.secret").forEach { propertyName ->
        providers.gradleProperty(propertyName).orNull?.let { value ->
            publishArgs += listOf("-P$propertyName=$value")
        }
    }
    commandLine(publishArgs)
}

tasks.register<JavaExec>("quickDexVerify") {
    description = "Fast verify: patch classes.dex only + dexdump"
    dependsOn("testClasses")
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("io.github.amsonix.molt.internal.bundle.QuickDexVerifyKt")
    standardOutput = System.out
    errorOutput = System.err
    val dexFilter = providers.gradleProperty("quickDex").orElse("classes.dex").get()
    args(dexFilter)
    providers.gradleProperty("integrationApk").orNull?.let { args(it) }
    systemProperty("molt.integrationVariant", integrationVariant())
    providers.gradleProperty("integrationApk").orNull?.let { apkPath ->
        systemProperty("molt.integrationApk", apkPath)
    }
    onlyIf {
        val explicit = providers.gradleProperty("integrationApk").orNull
        if (explicit != null) return@onlyIf true
        optionalIntegrationRoot()?.let(::hasIntegrationReleaseApk) == true ||
            hasIntegrationReleaseApk(sampleProjectDir())
    }
}

tasks.named<Test>("test") {
    exclude("**/DexComponentRenameIntegrationTest.class")
    exclude("**/DexMappingRewriteApkGeneratorTest.class")
    exclude("**/DexIdentityRoundTripApkGeneratorTest.class")
}

tasks.register<Test>("dexComponentRenameIntegrationTest") {
    description = "Real-APK DEX component rename integration (requires integration APK)"
    dependsOn("testClasses")
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching(
        "io.github.amsonix.molt.internal.bundle.DexComponentRenameIntegrationTest",
    )
    systemProperty("molt.integrationVariant", integrationVariant())
    providers.gradleProperty("integrationApk").orNull?.let { apkPath ->
        systemProperty("molt.integrationApk", apkPath)
    }
}

tasks.register<JavaExec>("moltObfuscateApkSpotCheck") {
    description = "Spot-check Firebase/ad SDK keep resources in a built APK (-PspotCheckApk=...)"
    dependsOn("testClasses")
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("io.github.amsonix.molt.internal.keep.ApkSpotCheckKt")
    val apkPath = providers.gradleProperty("spotCheckApk")
    doFirst {
        require(apkPath.isPresent) { "Set -PspotCheckApk=/path/to/app.apk" }
    }
    args(apkPath)
}

tasks.register<Test>("dexMappingRewriteApkGeneratorTest") {
    description = "Generate mapping-rewrite APK for device verification (requires integration APK)"
    dependsOn("testClasses")
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching(
        "io.github.amsonix.molt.internal.bundle.DexMappingRewriteApkGeneratorTest",
    )
    systemProperty("molt.integrationVariant", integrationVariant())
}

tasks.register<Test>("dexIdentityRoundTripApkGeneratorTest") {
    description = "Generate identity round-trip APK for device verification (requires integration APK)"
    dependsOn("testClasses")
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching(
        "io.github.amsonix.molt.internal.bundle.DexIdentityRoundTripApkGeneratorTest",
    )
    systemProperty("molt.integrationVariant", integrationVariant())
}

tasks.register<Exec>("moltObfuscateSampleAssemble") {
    description = "Build sample app (googleRelease); requires Android SDK"
    workingDir = rootProject.projectDir
    commandLine(
        rootProject.projectDir.resolve("gradlew").absolutePath,
        "-p",
        "sample",
        ":app:assembleGoogleRelease",
        "--no-daemon",
    )
}

tasks.register<Exec>("moltObfuscateIntegrationPrepare") {
    description = "Optional: build host app googleRelease APK/AAB (-PintegrationRoot= or MOLT_INTEGRATION_ROOT)"
    onlyIf {
        optionalIntegrationRoot()?.let { File(it, "app/build.gradle.kts").isFile } == true
    }
    doFirst {
        val root = optionalIntegrationRoot() ?: error("Integration root not found")
        workingDir = root
        commandLine(
            root.resolve("gradlew").absolutePath,
            ":app:assembleGoogleRelease",
            ":app:bundleGoogleRelease",
            "--no-daemon",
        )
    }
}

tasks.register("moltObfuscateNightlyDexIntegration") {
    description = "DEX integration probes (skipped when integration APK missing)"
    dependsOn(
        "moltObfuscateSampleAssemble",
        "dexComponentRenameIntegrationTest",
        "dexMappingRewriteApkGeneratorTest",
    )
    if (optionalIntegrationRoot() != null || sampleProjectDir().let { File(it, "app/build.gradle.kts").isFile }) {
        dependsOn("quickDexVerify")
    }
}

tasks.register<JavaExec>("moltObfuscateMappingParityCheck") {
    description = "Compare APK/AAB resources-mapping rename counts (-PapkMapping= -PaabMapping=)"
    dependsOn("compileKotlin")
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.github.amsonix.molt.internal.bundle.ResourceMappingParityKt")
    val apkMapping = providers.gradleProperty("apkMapping")
    val aabMapping = providers.gradleProperty("aabMapping")
    val variant = providers.gradleProperty("variant").orElse(integrationVariant())
    doFirst {
        fun resolveMappingPath(raw: String): File {
            val direct = File(raw)
            if (direct.isAbsolute) {
                if (direct.isFile) return direct
                error("Mapping not found: $raw")
            }
            // Gradle daemon 的 cwd 不是仓库根；相对路径一律先按仓库根解析，
            // 否则会拼成 <daemon cwd>/sample/build/... 而找不到（历史缺陷）。
            val fromRepo = rootProject.projectDir.resolve(raw)
            if (fromRepo.isFile) return fromRepo
            optionalIntegrationRoot()?.let { integrationRoot ->
                val fromIntegration = File(integrationRoot, raw)
                if (fromIntegration.isFile) return fromIntegration
            }
            if (direct.isFile) return direct.absoluteFile
            error(
                "Mapping not found: $raw (tried ${fromRepo.absolutePath}" +
                    optionalIntegrationRoot()?.let { ", ${File(it, raw).absolutePath}" }.orEmpty() + ")",
            )
        }
        fun defaultMapping(kind: String): File {
            val v = variant.get()
            val relative = "build/molt/$v/$kind/resources-mapping.txt"
            val legacyRelative = "build/shell-obfuscate/$v/$kind/resources-mapping.txt"
            // 默认路径是 sample 工程的产物：先按 sample/ 找，再按仓库根找（兼容旧布局）。
            val candidates = listOf(
                rootProject.projectDir.resolve("sample/$relative"),
                rootProject.projectDir.resolve(relative),
                rootProject.projectDir.resolve("sample/$legacyRelative"),
                rootProject.projectDir.resolve(legacyRelative),
            )
            return candidates.firstOrNull { it.isFile }
                ?: error("Mapping not found: sample/$relative (tried ${candidates.joinToString { it.absolutePath }})")
        }
        val apkPath = if (apkMapping.isPresent) resolveMappingPath(apkMapping.get()) else defaultMapping("apk-resource")
        val aabPath = if (aabMapping.isPresent) resolveMappingPath(aabMapping.get()) else defaultMapping("bundle-resource")
        setArgs(listOf(apkPath.absolutePath, aabPath.absolutePath))
    }
}

tasks.register("moltObfuscateMappingParityCheckNightly") {
    description = "Mapping parity after host build (optional; requires moltObfuscateIntegrationPrepare)"
    dependsOn("moltObfuscateIntegrationPrepare", "moltObfuscateMappingParityCheck")
    onlyIf { optionalIntegrationRoot() != null }
}

tasks.register("moltObfuscateNightlyVerify") {
    description = "Nightly: unit tests + feature probe nightly + sample (+ optional host DEX/parity)"
    dependsOn(
        "test",
        "moltObfuscateFeatureProbeNightly",
        "moltObfuscateSampleAssemble",
        "moltObfuscateNightlyDexIntegration",
    )
    if (providers.gradleProperty("runMappingParityCheck").orElse("0").get() == "1") {
        dependsOn("moltObfuscateMappingParityCheckNightly")
    }
}

tasks.register("moltObfuscateCheck") {
    description = "Alias for unit tests only (fast PR gate)"
    dependsOn("test")
}

tasks.named("check") {
    dependsOn("test")
    if (providers.environmentVariable("RUN_QUICK_DEX").orElse("0").get() == "1") {
        dependsOn("quickDexVerify")
    }
}

tasks.matching {
    it.name.startsWith("moltObfuscate") || it.name in moltPluginTaskNames
}.configureEach {
    group = "molt"
}


// 代码覆盖率门禁：先产出报告，再由 jacocoCoverageVerification 按行覆盖率下限判定。
jacoco {
    toolVersion = "0.8.12"
}

tasks.withType<Test>().configureEach {
    extensions.configure<org.gradle.testing.jacoco.plugins.JacocoTaskExtension> {
        isEnabled = true
    }
}

val jacocoClasses = files(
    layout.buildDirectory.dir("classes/kotlin/main"),
    layout.buildDirectory.dir("classes/java/main"),
)
val jacocoSources = files("src/main/kotlin", "src/main/java")

tasks.named<org.gradle.testing.jacoco.tasks.JacocoReport>("jacocoTestReport") {
    dependsOn(tasks.named("test"))
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
    classDirectories.from(jacocoClasses)
    sourceDirectories.from(jacocoSources)
    executionData.from(layout.buildDirectory.file("jacoco/test.exec"))
}

tasks.named<org.gradle.testing.jacoco.tasks.JacocoCoverageVerification>("jacocoTestCoverageVerification") {
    dependsOn(tasks.named("test"))
    classDirectories.from(jacocoClasses)
    sourceDirectories.from(jacocoSources)
    executionData.from(layout.buildDirectory.file("jacoco/test.exec"))
    violationRules {
        rule {
            limit {
                counter = "LINE"
                value = "COVEREDRATIO"
                minimum = BigDecimal("0.55")
            }
        }
    }
}
