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

        // 边读边落盘：内容直接写进 stage（资源 / assets / native 库）或临时的 class 目录，
        // 只在冲突时把已有文件读回来比较。这样峰值内存是"单个条目"，而不是整个 fat AAR。
        val stage = File(workDir, "stage").apply {
            deleteRecursively()
            mkdirs()
        }
        val classDir = File(workDir, "tmp-classes").apply {
            deleteRecursively()
            mkdirs()
        }
        val resourceKeys = linkedSetOf<String>()
        val rTxtLines = LinkedHashMap<String, String>()
        // 按**整份文件**去重，不按行：consumer rules 是块结构（-keep class X { ... }），
        // 逐行去重会把各块共用的 `public *;` / `}` 吃掉，留下未闭合的花括号。
        val proguardChunks = LinkedHashSet<String>()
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
                    // 懒读：资源 / asset / native 库走流式搬运，只有需要内容分析的分支才整体读入
                    val bytes: ByteArray by lazy { zip.getInputStream(zipEntry).use { it.readBytes() } }
                    val open: () -> java.io.InputStream = { zip.getInputStream(zipEntry) }
                    when {
                        name == "AndroidManifest.xml" ->
                            if (isEntry) entryManifest = bytes
                            else dependencyManifests += source.label to bytes

                        name == "R.txt" -> mergeRTxt(rTxtLines, source.label, bytes, policy, report)

                        name == "classes.jar" -> mergeClassesJar(
                            classDir, source.label, bytes, rRenames, allNamespaces, policy, report,
                        )

                        name == "proguard.txt" || name == "consumer-rules.txt" -> {
                            val chunk = bytes.toString(Charsets.UTF_8).trim()
                            if (chunk.isNotEmpty()) proguardChunks += chunk
                        }

                        name.startsWith("libs/") && name.endsWith(".jar") -> mergeClassesJar(
                            classDir, "${source.label}/libs", bytes, rRenames, allNamespaces, policy, report,
                        )

                        name.startsWith("res/") && name.endsWith(".xml") && isValuesPath(name) ->
                            valuesMerger.add(source.label, name, bytes)

                        name.startsWith("res/") -> {
                            stageOrConflict(stage, name, open, source.label, policy, report, "资源文件")
                            AarXml.fileResourceKey(name)?.let { resourceKeys += it }
                        }

                        name.startsWith("assets/") ->
                            stageOrConflict(stage, name, open, source.label, policy, report, "asset")

                        name.startsWith("jni/") ->
                            stageOrConflict(stage, name, open, source.label, policy, report, "native 库")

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

        val manifest = entryManifest
            ?: throw AarPackageBuildException("${entry.label}: AAR 内没有 AndroidManifest.xml")
        val mergedManifest = AarManifestMerger.merge(
            entryNamespace = namespace,
            entryLabel = entry.label,
            entryManifest = manifest,
            dependencies = dependencyManifests,
            report = report,
        )

        valuesMerger.writeTo(File(stage, "res"))
        stageFile(stage, "AndroidManifest.xml", mergedManifest)
        buildClassesJar(classDir, File(stage, "classes.jar"))
        classDir.deleteRecursively()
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
        resourceNames += resourceKeys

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
        classDir: File,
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
                stageOrConflict(classDir, name, { java.io.ByteArrayInputStream(bytes) }, sourceLabel, policy, report, "class")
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

    /** 把 classDir 里的类流式打成一个 classes.jar（不整体驻留内存）。 */
    private fun buildClassesJar(classDir: File, target: File) {
        val entries = classDir.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(classDir).invariantSeparatorsPath to it }
            .sortedBy { it.first }
            .toList()
        java.util.zip.ZipOutputStream(target.outputStream().buffered()).use { zip ->
            entries.forEach { (name, file) ->
                zip.putNextEntry(AarZipEntries.entry(name))
                file.inputStream().buffered().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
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

    /** 按点分数字段比较版本号（`8.0` vs `8.5.1`）；非数字段按字典序兜底。 */
    private fun compareVersions(a: String, b: String): Int {
        val left = a.split('.')
        val right = b.split('.')
        for (index in 0 until maxOf(left.size, right.size)) {
            val l = left.getOrNull(index) ?: "0"
            val r = right.getOrNull(index) ?: "0"
            val ln = l.toIntOrNull()
            val rn = r.toIntOrNull()
            val result = if (ln != null && rn != null) ln.compareTo(rn) else l.compareTo(r)
            if (result != 0) return result
        }
        return 0
    }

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
                // 合并后的包必须满足**所有**被合并模块的要求：只取第一个会出现
                // "入口模块写 8.0、依赖要求 8.5，产物按 8.0 交付"——消费方在旧 AGP 上
                // 撞出一堆难懂的错，而不是一句"需要 AGP 8.5"。
                key == "minCompileSdk" || key == "aarFormatVersion" || key == "aarMetadataVersion" ->
                    maxOf(existing.toIntOrNull() ?: 0, value.toIntOrNull() ?: 0).toString()
                key == "minAndroidGradlePluginVersion" ->
                    if (compareVersions(existing, value) >= 0) existing else value
                else -> existing
            }
        }
    }

    // ------------------------------------------------------------- common

    /**
     * 落盘 + 冲突判定。
     *
     * 内容直接写文件，冲突时把已有文件读回来比较——峰值内存因此是"单个条目"，
     * 而不是整个 fat AAR（旧实现把所有条目都留在 map 里）。
     */
    private fun stageOrConflict(
        root: File,
        key: String,
        open: () -> java.io.InputStream,
        sourceLabel: String,
        policy: AarResourceConflictPolicy,
        report: AarMergeReport,
        what: String,
    ) {
        val target = safeChild(root, key)
        if (!target.isFile) {
            target.parentFile?.mkdirs()
            open().use { input -> target.outputStream().use { input.copyTo(it) } }
            return
        }
        // 冲突才比较内容；流式比较，避免把大 asset 整个读进内存
        val same = runCatching {
            open().use { incoming -> target.inputStream().use { exists -> streamsEqual(incoming, exists) } }
        }.getOrElse { error ->
            throw AarPackageBuildException("$what 读取失败：$key（$sourceLabel）：${error.message}")
        }
        if (same) return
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

    /** 两路流逐块比较。 */
    private fun streamsEqual(a: java.io.InputStream, b: java.io.InputStream): Boolean {
        val bufferA = ByteArray(64 * 1024)
        val bufferB = ByteArray(64 * 1024)
        while (true) {
            val readA = a.readNBytes(bufferA, 0, bufferA.size)
            val readB = b.readNBytes(bufferB, 0, bufferB.size)
            if (readA != readB) return false
            if (readA == 0) return true
            if (!bufferA.copyOf(readA).contentEquals(bufferB.copyOf(readB))) return false
        }
    }

    /**
     * 只允许把条目写到 root 之内。
     *
     * AAR 的条目名来自被合并的产物，理论上可能带 `../` 或绝对路径（zip slip）。
     * 越界直接拒绝——否则合并会把文件写到 work 目录外面。
     */
    private fun safeChild(root: File, key: String): File {
        val normalized = key.replace('\\', '/').trimStart('/')
        if (normalized.split('/').any { it == ".." }) {
            throw AarPackageBuildException("AAR 条目路径越界（zip slip）：$key")
        }
        val target = File(root, normalized)
        val rootPath = root.canonicalFile.toPath()
        if (!target.canonicalFile.toPath().startsWith(rootPath)) {
            throw AarPackageBuildException("AAR 条目路径越界（zip slip）：$key")
        }
        return target
    }

    private fun stageFile(root: File, path: String, bytes: ByteArray) {
        val file = File(root, path)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
    }
}
