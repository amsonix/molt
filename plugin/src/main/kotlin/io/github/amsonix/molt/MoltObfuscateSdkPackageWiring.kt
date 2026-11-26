package io.github.amsonix.molt

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.Variant
import io.github.amsonix.molt.internal.util.variantCapitalizedName
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.tasks.TaskProvider
import java.io.File
import org.gradle.kotlin.dsl.register

/**
 * SDK 整包模式的接线。
 *
 * 入口 AAR 取 `SingleArtifact.AAR`（library 模块不再有单模块变换，这里拿到的是原始 AAR）；
 * embed 的 AAR 跨工程取 `bundle<Variant>Aar` 的输出，并显式建立任务依赖——embed 是用户显式
 * 声明的列表而不是隐式推断，所以可以接受 `evaluationDependsOn` 的代价。
 */
internal object MoltObfuscateSdkPackageWiring {

    fun wire(
        project: Project,
        extension: MoltObfuscateExtension,
        variant: Variant,
        namespace: String,
        seed: Int,
        resourceKeepFiles: org.gradle.api.file.ConfigurableFileCollection,
        androidBootClasspath: org.gradle.api.provider.Provider<List<org.gradle.api.file.RegularFile>>,
    ): TaskProvider<MoltObfuscateSdkPackageTask> {
        val capitalized = variantCapitalizedName(variant.name)
        val embedPaths = extension.sdkPackage.embed.get()
        val settings = extension.resolveVariantSettings(variant.name)
        val artifactId = extension.sdkPackage.artifactId.getOrElse(project.name)
        val version = extension.sdkPackage.version.getOrElse(project.version.toString())
        val embedAarTasks = resolveEmbedAarTasks(project, embedPaths, variant.name)

        return project.tasks.register<MoltObfuscateSdkPackageTask>("moltSdkPackage$capitalized") {
            description = "Merge ${namespace} and its embedded dependencies into one protected AAR"
            group = "molt"
            this.namespace.set(namespace)
            this.seed.set(seed)
            // 整包模式的核心价值就是在这个"唯一能看见全图"的包里做资源名混淆。
            resourceNameObfuscateEnabled.set(true)
            this.resourceKeepFiles.from(resourceKeepFiles)
            entryLabel.set(project.path)
            conflictPolicy.set(extension.sdkPackage.resourceConflictPolicy)
            artifactFileName.set("$artifactId-$version.aar")
            pomGroupId.set(project.group.toString().ifBlank { namespace })
            pomArtifactId.set(artifactId)
            pomVersion.set(version)
            pomDependencies.set(collectPomDependencies(variant))
            projectPackagePrefixes.set(extension.projectPackagePrefixes)
            stringEncryptEnabled.set(extension.stringEncrypt.enabled)
            stringEncryptExcludePatterns.set(extension.stringEncrypt.excludePatterns)
            stringEncryptKeepStrings.set(extension.stringEncrypt.keepStrings)
            fogDescriptor.set(
                io.github.amsonix.molt.internal.bundle.DexStringEncryptor.fogDescriptor(namespace, seed),
            )
            dexPerturbEnabled.set(extension.dexPerturb.enabled)
            dexPerturbIntensity.set(extension.dexPerturb.intensity)
            assetsProtectEnabled.set(settings.assetsProtectEnabled)
            assetsProtectFilePatterns.set(extension.assetsProtect.filePatterns)
            assetsProtectJunkFileCount.set(extension.assetsProtect.junkFileCount)
            assetsProtectExcludePatterns.set(extension.assetsProtect.excludePatterns)
            assetsEncryptEnabled.set(settings.assetsEncryptEnabled)
            assetsEncryptFilePatterns.set(extension.assetsEncrypt.filePatterns)
            fogAssetsDescriptor.set(
                io.github.amsonix.molt.internal.bundle.FogAssetsSource.fogAssetsDescriptor(namespace, seed),
            )
            r8Enabled.set(extension.sdkPackage.r8Enabled)
            publicApiPackages.set(extension.sdkPackage.publicApiPackages)
            val junk = extension.resolveJunkConfig(variant.name, namespace)
            junkPackagePrefix.set(if (junk.enabled) junk.packagePrefix else "")
            verifyAarKeep.set(extension.verifyAarKeep)
            failOnMissingAarKeep.set(extension.failOnMissingAarKeep)
            componentRenameEnabled.set(settings.componentRenameEnabled)
            viewRenameEnabled.set(settings.viewRenameEnabled)
            axmlStrictMode.set(extension.axmlStrictMode)
            excludeResXmlEntryPatterns.set(extension.viewRename.excludeResXmlEntryPatterns)
            if (extension.sdkPackage.r8Enabled.getOrElse(false)) {
                r8Classpath.from(resolveR8(project, extension.sdkPackage.r8Version.get()))
                this.androidBootClasspath.from(androidBootClasspath)
            }
            outputDirectory.set(project.layout.buildDirectory.dir("molt-sdk/${variant.name}"))
            entryAar.set(variant.artifacts.get(SingleArtifact.AAR))
            embedLabels.set(embedPaths)
            embedAarTasks.forEach { (embedProject, bundleTask) ->
                dependsOn(bundleTask)
                this.embedAars.from(embedProject.provider { bundleTask.get().outputs.files })
            }
        }
    }

    /** 把整包产物拷进本地 Maven 仓库（`~/.m2/repository` 或 `-Dmaven.repo.local`）。 */
    fun registerPublishToMavenLocal(
        project: Project,
        extension: MoltObfuscateExtension,
        variant: Variant,
        sdkTask: TaskProvider<MoltObfuscateSdkPackageTask>,
    ): TaskProvider<org.gradle.api.tasks.Copy> {
        val capitalized = variantCapitalizedName(variant.name)
        val artifactId = extension.sdkPackage.artifactId.getOrElse(project.name)
        val version = extension.sdkPackage.version.getOrElse(project.version.toString())
        val publicationGroup = project.group.toString().ifBlank { extension.resolveVariantSettings(variant.name).toString() }
        val repoRoot = File(
            System.getProperty("maven.repo.local")
                ?: File(System.getProperty("user.home"), ".m2/repository").path,
        )
        return project.tasks.register<org.gradle.api.tasks.Copy>(
            "moltPublishSdkPackage${capitalized}ToMavenLocal",
        ) {
            group = "molt"
            description = "Copy the SDK package AAR and POM into the local Maven repository"
            from(sdkTask.map { it.outputDirectory })
            include("*.aar", "*.pom")
            into(File(repoRoot, publicationGroup.replace('.', '/') + "/" + artifactId + "/" + version))
        }
    }

    /**
     * POM 的 `<dependencies>`：只保留**未内联**的外部模块依赖。
     * 工程依赖（embed 的那些）已经被合并进整包，不能再出现在 POM 里，否则消费方会重复引入。
     */
    private fun collectPomDependencies(variant: Variant): List<String> =
        runCatching {
            variant.compileConfiguration.dependencies
                .filterIsInstance<org.gradle.api.artifacts.ModuleDependency>()
                .mapNotNull { dependency ->
                    val version = dependency.version ?: return@mapNotNull null
                    "${dependency.group}:${dependency.name}:$version"
                }
                .distinct()
                .sorted()
        }.getOrElse { emptyList() }

    /** R8 只在真正开启时才解析，避免默认构建多下载一个 30MB 的依赖。 */
    private fun resolveR8(project: Project, version: String): org.gradle.api.file.FileCollection {
        val configuration = project.configurations.findByName(R8_CONFIGURATION)
            ?: project.configurations.create(R8_CONFIGURATION) {
                isCanBeConsumed = false
                isCanBeResolved = true
                isVisible = false
                description = "molt: R8 used by the SDK package mode"
            }
        if (configuration.dependencies.isEmpty()) {
            project.dependencies.add(R8_CONFIGURATION, "com.android.tools:r8:$version")
        }
        return configuration
    }

    private const val R8_CONFIGURATION = "moltR8"

    private fun resolveEmbedAarTasks(
        project: Project,
        paths: List<String>,
        variantName: String,
    ): List<Pair<Project, TaskProvider<Task>>> {
        if (paths.isEmpty()) return emptyList()
        val taskName = "bundle${variantCapitalizedName(variantName)}Aar"
        return paths.map { path ->
            val embedProject = project.project(path)
            project.evaluationDependsOn(path)
            if (embedProject.tasks.findByName(taskName) == null) {
                val available = embedProject.tasks.names
                    .filter { it.startsWith("bundle") && it.endsWith("Aar") }
                    .sorted()
                throw GradleException(
                    "molt: sdkPackage.embed 中的 $path 没有 $taskName 任务。" +
                        "该模块可能不是 com.android.library，或变体名与入口模块（$variantName）不一致。" +
                        "可用的 AAR 任务：${available.ifEmpty { listOf("（无，检查是否应用了 com.android.library）") }}",
                )
            }
            embedProject to embedProject.tasks.named(taskName)
        }
    }
}
