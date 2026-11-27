package io.github.amsonix.molt.internal.aar

import io.github.amsonix.molt.internal.bundle.AarZipEntries
import java.io.File
import java.util.zip.ZipFile

/**
 * 把多个 raw AAR 合并成一个自包含的 AAR。
 *
 * 输入必须是**未经 molt 变换**的 AAR（`bundle<Variant>Aar` 的输出），否则会重复生成
 * Fog / FogAssets 类与 ContentProvider。
 *
 * 合并只做结构层面的归一（命名空间、R 引用、资源、manifest），不做任何混淆。
 */
internal object AarPackageMerger {

    data class Result(
        val namespace: String,
        val resourceNames: Set<String>,
        val report: String,
        val stageDir: File,
        /** 被合并进整包的依赖 namespace（不含入口）；单模块模式为空集。 */
        val mergedNamespaces: Set<String>,
    )

    private val R_TXT_LINE = Regex("""^(?:public\s+|int(?:\[\])?\s+)([a-z-]+)\s+(\S+)""")
    private val FILE_RESOURCE_TYPES = setOf(
        "anim", "animator", "color", "drawable", "font", "interpolator", "layout",
        "menu", "mipmap", "navigation", "raw", "transition", "xml",
    )

    fun merge(
        sources: List<AarPackageSource>,
        namespace: String,
        policy: AarResourceConflictPolicy,
        workDir: File,
    ): Result {
        require(sources.isNotEmpty()) { "sdk package merge requires at least one source" }
        val ordered = sources.sortedBy { it.priority }
        val entry = ordered.first()
        val report = AarMergeReport()

        val resFiles = LinkedHashMap<String, ByteArray>()
        val assets = LinkedHashMap<String, ByteArray>()
        val jniFiles = LinkedHashMap<String, ByteArray>()
        val classEntries = LinkedHashMap<String, ByteArray>()
        val rTxtLines = LinkedHashMap<String, String>()
        // 按**整份文件**去重，不按行：consumer rules 是块结构（-keep class X { ... }），
        // 逐行去重会把各块共用的 `public *;` / `}` 吃掉，留下未闭合的花括号。
        val proguardChunks = LinkedHashSet<String>()
        val libsJars = mutableListOf<Pair<String, ByteArray>>()
        val metadata = LinkedHashMap<String, String>()
        val valuesMerger = AarResValuesMerger(policy, report)

        var entryManifest: ByteArray? = null
        val dependencyManifests = mutableListOf<Pair<String, ByteArray>>()
        val allNamespaces = ordered.map { it.namespace }.distinct()
        val rRenames = allNamespaces.filter { it != namespace }.associateWith { namespace }

        for (source in ordered) {
            val isEntry = source === entry
            ZipFile(source.aar).use { zip ->
                for (zipEntry in zip.entries()) {
                    val name = zipEntry.name
                    if (zipEntry.isDirectory) continue
                    val bytes = zip.getInputStream(zipEntry).use { it.readBytes() }
                    when {
                        name == "AndroidManifest.xml" ->
                            if (isEntry) entryManifest = bytes
                            else dependencyManifests += source.label to bytes

                        name == "R.txt" -> mergeRTxt(rTxtLines, source.label, bytes, policy, report)

                        name == "classes.jar" -> mergeClassesJar(
                            classEntries, source.label, bytes, rRenames, allNamespaces, policy, report,
                        )

                        name == "proguard.txt" || name == "consumer-rules.txt" -> {
                            val chunk = bytes.toString(Charsets.UTF_8).trim()
                            if (chunk.isNotEmpty()) proguardChunks += chunk
                        }

                        name.startsWith("libs/") && name.endsWith(".jar") ->
                            libsJars += source.label to bytes

                        name.startsWith("res/") && name.endsWith(".xml") && isValuesPath(name) ->
                            valuesMerger.add(source.label, name, bytes)

                        name.startsWith("res/") ->
                            putOrConflict(resFiles, name, bytes, source.label, policy, report, "资源文件")

                        name.startsWith("assets/") ->
                            putOrConflict(assets, name, bytes, source.label, policy, report, "asset")

                        name.startsWith("jni/") ->
                            putOrConflict(jniFiles, name, bytes, source.label, policy, report, "native 库")

                        name == "META-INF/com/android/build/gradle/aar-metadata.properties" ->
                            mergeMetadata(metadata, bytes)

                        name.startsWith("META-INF/molt/") ->
                            report.note("${source.label}: 丢弃 $name（mapping 不允许进入产物）")

                        name == "public.txt" || name == "lint.jar" || name == "annotations.zip" ->
                            report.note("${source.label}: 丢弃 $name")

                        else -> report.note("${source.label}: 忽略未知条目 $name")
                    }
                }
            }
        }

        for ((label, jarBytes) in libsJars) {
            mergeClassesJar(
                classEntries, "$label/libs", jarBytes, rRenames, allNamespaces, policy, report,
            )
        }

        val manifest = entryManifest
            ?: throw AarPackageBuildException("${entry.label}: AAR 内没有 AndroidManifest.xml")
        val mergedManifest = AarManifestMerger.merge(
            entryNamespace = namespace,
            entryLabel = entry.label,
            entryManifest = manifest,
            dependencies = dependencyManifests,
            report = report,
        )

        val stage = File(workDir, "stage").apply {
            deleteRecursively()
            mkdirs()
        }
        resFiles.forEach { (path, bytes) -> stageFile(stage, path, bytes) }
        valuesMerger.writeTo(File(stage, "res"))
        assets.forEach { (path, bytes) -> stageFile(stage, path, bytes) }
        jniFiles.forEach { (path, bytes) -> stageFile(stage, path, bytes) }
        stageFile(stage, "AndroidManifest.xml", mergedManifest)
        stageFile(stage, "classes.jar", buildClassesJar(classEntries))
        stageFile(stage, "R.txt", renderRTxt(rTxtLines))
        if (proguardChunks.isNotEmpty()) {
            stageFile(stage, "proguard.txt", proguardChunks.joinToString("\n").toByteArray(Charsets.UTF_8))
        }
        if (metadata.isNotEmpty()) {
            stageFile(
                stage,
                "META-INF/com/android/build/gradle/aar-metadata.properties",
                metadata.entries.joinToString("\n") { "${it.key}=${it.value}" }.toByteArray(Charsets.UTF_8),
            )
        }

        val resourceNames = linkedSetOf<String>()
        resourceNames += valuesMerger.resourceNames
        resFiles.keys.forEach { path -> AarXml.fileResourceKey(path)?.let { resourceNames += it } }

        return Result(
            namespace = namespace,
            resourceNames = resourceNames,
            report = report.render(),
            stageDir = stage,
            mergedNamespaces = rRenames.keys.toSet(),
        )
    }

    // ---------------------------------------------------------------- res

    private fun isValuesPath(name: String): Boolean =
        name.substringBeforeLast('/').substringAfterLast('/').startsWith("values")


    // ------------------------------------------------------------ classes

    private fun mergeClassesJar(
        target: LinkedHashMap<String, ByteArray>,
        sourceLabel: String,
        jarBytes: ByteArray,
        rRenames: Map<String, String>,
        namespaces: List<String>,
        policy: AarResourceConflictPolicy,
        report: AarMergeReport,
    ) {
        zipBytes(jarBytes).use { jar ->
            while (true) {
                val jarEntry = jar.nextJarEntry ?: break
                if (jarEntry.isDirectory) continue
                val name = jarEntry.name
                if (name.startsWith("META-INF/")) continue
                if (AarRClassRemapper.isStaleRClass(name, namespaces)) {
                    report.note("$sourceLabel: 丢弃陈旧 R 类 $name")
                    continue
                }
                val raw = jar.readCurrentEntry()
                val bytes = AarRClassRemapper.remap(raw, rRenames)
                putOrConflict(target, name, bytes, sourceLabel, policy, report, "class")
            }
        }
    }

    private fun zipBytes(bytes: ByteArray): java.util.jar.JarInputStream =
        java.util.jar.JarInputStream(java.io.ByteArrayInputStream(bytes))

    private fun java.util.jar.JarInputStream.readCurrentEntry(): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun buildClassesJar(entries: Map<String, ByteArray>): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(output).use { zip ->
            entries.toSortedMap().forEach { (name, bytes) ->
                zip.putNextEntry(AarZipEntries.entry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    // -------------------------------------------------------------- R.txt

    private fun mergeRTxt(
        target: LinkedHashMap<String, String>,
        sourceLabel: String,
        bytes: ByteArray,
        policy: AarResourceConflictPolicy,
        report: AarMergeReport,
    ) {
        bytes.toString(Charsets.UTF_8).lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@forEach
            val match = R_TXT_LINE.find(trimmed) ?: run {
                report.note("$sourceLabel: R.txt 无法解析的行已跳过：$trimmed")
                return@forEach
            }
            val key = "${match.groupValues[1]}/${match.groupValues[2]}"
            val existing = target[key]
            when {
                existing == null -> target[key] = trimmed
                existing == trimmed -> Unit
                policy == AarResourceConflictPolicy.FIRST_WINS ->
                    report.overridden("R.txt $key: $sourceLabel 被更高优先级条目覆盖")
                else -> throw AarPackageBuildException(
                    "R.txt 冲突：$key 在多个 AAR 中定义不同（$existing vs $trimmed）",
                )
            }
        }
    }

    private fun renderRTxt(lines: Map<String, String>): ByteArray =
        lines.values.joinToString("\n").toByteArray(Charsets.UTF_8)

    // ----------------------------------------------------------- metadata

    private fun mergeMetadata(target: LinkedHashMap<String, String>, bytes: ByteArray) {
        bytes.toString(Charsets.UTF_8).lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val key = trimmed.substringBefore('=').trim()
            val value = trimmed.substringAfter('=', "").trim()
            if (key.isEmpty()) return@forEach
            val existing = target[key]
            target[key] = when {
                existing == null -> value
                key == "minCompileSdk" ->
                    maxOf(existing.toIntOrNull() ?: 0, value.toIntOrNull() ?: 0).toString()
                else -> existing
            }
        }
    }

    // ------------------------------------------------------------- common

    private fun putOrConflict(
        target: LinkedHashMap<String, ByteArray>,
        key: String,
        bytes: ByteArray,
        sourceLabel: String,
        policy: AarResourceConflictPolicy,
        report: AarMergeReport,
        what: String,
    ) {
        val existing = target[key]
        if (existing == null) {
            target[key] = bytes
            return
        }
        if (existing.contentEquals(bytes)) return
        if (policy == AarResourceConflictPolicy.FIRST_WINS) {
            report.overridden("$what $key：$sourceLabel 的版本被更高优先级条目覆盖")
            return
        }
        throw AarPackageBuildException(
            "$what 冲突：$key 在多个 AAR 中内容不同（最后一次来自 $sourceLabel）。\n" +
                "可在 molt { aarPackage { conflictPolicy.set(\"firstWins\") } } 下按优先级取其一，" +
                "或先消除重复定义。",
        )
    }

    private fun stageFile(root: File, path: String, bytes: ByteArray) {
        val file = File(root, path)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
    }
}
