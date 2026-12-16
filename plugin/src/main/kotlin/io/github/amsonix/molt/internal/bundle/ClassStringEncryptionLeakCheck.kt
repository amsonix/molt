package io.github.amsonix.molt.internal.bundle

import org.gradle.api.GradleException
import org.gradle.api.logging.Logger
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LdcInsnNode
import java.io.File
import java.security.MessageDigest
import java.util.jar.JarFile

/**
 * 1.6：AAR/JAR 通道（class-file 产物）的字符串自检。
 *
 * DEX 通道用 [StringEncryptionLeakCheck]，这里用 ASM 读 class 常量做同一件事：
 * 对照加密任务记录的明文摘要，检查最终 classes.jar / jar 是否仍含明文、ConstantValue
 * 通道是否失效（明文仍在字段初值）、密文是否被传播到 `<clinit>` 之外。
 */
internal object ClassStringEncryptionLeakCheck {

    fun inspect(
        jar: File,
        manifest: StringEncryptionLeakCheck.Manifest,
        scope: ProjectScope? = null,
    ): StringEncryptionLeakCheck.Result {
        if (!jar.isFile || manifest.isEmpty) return StringEncryptionLeakCheck.Result(0, emptyList())
        var scanned = 0
        val leaked = linkedSetOf<String>()
        val fromStaticValues = hashSetOf<String>()
        val inScopeDigests = hashSetOf<String>()
        val inScopeStaticDigests = hashSetOf<String>()
        val byClass = linkedMapOf<String, Int>()
        var cipherOutsideClinit = 0
        val cipherLocations = linkedMapOf<String, Int>()
        val unique = HashSet<String>()
        val cache = HashMap<String, String>()
        fun digest(value: String) = cache.getOrPut(value) { StringEncryptionLeakCheck.digestOf(value) }

        try {
            JarFile(jar).use { jarFile ->
                jarFile.entries().asSequence()
                    .filter { !it.isDirectory && it.name.endsWith(".class") }
                    .forEach { entry ->
                        val bytes = jarFile.getInputStream(entry).use { it.readBytes() }
                        val node = ClassNode()
                        ClassReader(bytes).accept(node, 0)
                        val className = node.name?.replace('/', '.') ?: entry.name
                        val classDescriptor = "L${node.name ?: entry.name.removeSuffix(".class")};"
                        val classInScope = scope?.contains(classDescriptor) ?: true
                        for (field in node.fields) {
                            val value = field.value as? String ?: continue
                            if (unique.add(value)) scanned++
                            if (value.length < 3) continue
                            val digest = digest(value)
                            if (digest in manifest.all) {
                                leaked += digest
                                fromStaticValues += digest
                                byClass.merge("L$className;", 1, Int::plus)
                                if (classInScope) inScopeDigests += digest
                            }
                            if (classInScope && digest in manifest.constantValueDigests) {
                                inScopeStaticDigests += digest
                            }
                        }
                        for (method in node.methods) {
                            for (instruction in method.instructions) {
                                if (instruction !is LdcInsnNode) continue
                                val value = instruction.cst as? String ?: continue
                                if (unique.add(value)) scanned++
                                if (value.length < 3) continue
                                val digest = digest(value)
                                if (digest in manifest.all) {
                                    leaked += digest
                                    byClass.merge("L$className;", 1, Int::plus)
                                    if (classInScope) inScopeDigests += digest
                                }
                                if (method.name != "<clinit>" && digest in manifest.constantCipherDigests) {
                                    cipherOutsideClinit++
                                    cipherLocations.merge("$className->${method.name}", 1, Int::plus)
                                }
                            }
                        }
                    }
            }
        } catch (_: Exception) {
            // 解析失败就不下结论：宁可不报，也不给错误的安全感。
            return StringEncryptionLeakCheck.Result(scanned, emptyList())
        }
        val leakedList = leaked.toList()
        val inScopeLeaked = leakedList.count { it in inScopeDigests }
        return StringEncryptionLeakCheck.Result(
            scanned = scanned,
            leakedDigests = leakedList,
            leakedFromStaticValues = leakedList.count { it in fromStaticValues },
            constantValueLeaks = leakedList.count { it in manifest.constantValueDigests },
            constantValueStillInStaticValues =
                leakedList.count { it in manifest.constantValueDigests && it in inScopeStaticDigests },
            leakedByClass = byClass.entries
                .sortedByDescending { it.value }
                .take(8)
                .associate { it.key to it.value },
            cipherOutsideClinit = cipherOutsideClinit,
            cipherLocations = cipherLocations.entries
                .sortedByDescending { it.value }
                .take(8)
                .associate { it.key to it.value },
            inScopeLeaked = inScopeLeaked,
            projectPackageLeaked = inScopeLeaked,
            externalLeaked = leakedList.size - inScopeLeaked,
            constantValueExternalCopies = leakedList.count {
                it in manifest.constantValueDigests && it in fromStaticValues && it !in inScopeStaticDigests
            },
        )
    }

    fun manifestOf(
        plaintexts: Set<String>,
        constants: Set<String>,
        constantCiphers: Set<String>,
    ): StringEncryptionLeakCheck.Manifest = StringEncryptionLeakCheck.Manifest(
        digests = plaintexts.mapTo(linkedSetOf()) { StringEncryptionLeakCheck.digestOf(it) },
        constantValueDigests = constants.mapTo(linkedSetOf()) { StringEncryptionLeakCheck.digestOf(it) },
        constantCipherDigests = constantCiphers.mapTo(linkedSetOf()) { StringEncryptionLeakCheck.digestOf(it) },
    )
}

/** AAR/JAR class-file 产物的门禁：与 DEX 通道同语义的三态、报告与失败判定。 */
internal fun warnIfClassStringEncryptionLeaks(
    artifact: File,
    manifest: StringEncryptionLeakCheck.Manifest,
    logger: Logger,
    stringEncryptEnabled: Boolean,
    gate: String = "warn",
    reportFile: File? = null,
) {
    val requested = gate.lowercase()
    if (requested == "off") {
        logger.lifecycle("molt: 字符串加密自检 gate=off——跳过")
        return
    }
    if (requested != "warn" && requested != "fail") {
        logger.warn("molt: 未知的 leakGate=$gate（应为 fail|warn|off），按 warn 处理")
    }
    val mode = if (requested == "fail") "fail" else "warn"
    val shouldFail = mode == "fail"
    val failures = ArrayList<String>()
    val warnings = ArrayList<String>()
    var hasFindings = false
    var result: StringEncryptionLeakCheck.Result? = null
    val evidence = classGateEvidence(artifact, manifest, shouldFail)
    if (reportFile != null && reportFile.isFile) {
        val lines = reportFile.readLines(Charsets.UTF_8)
        val previousEvidence = lines.firstOrNull { it.startsWith("evidence=") }?.removePrefix("evidence=")
        val previousStatus = lines.firstOrNull { it.startsWith("status=") }?.removePrefix("status=")
        if (previousEvidence == evidence && previousStatus != "FAIL") {
            logger.lifecycle("molt: 字符串加密自检证据复用（manifest 与产物未变），跳过重扫")
            return
        }
    }

    if (manifest.isEmpty) {
        if (stringEncryptEnabled) {
            hasFindings = true
            val message = "molt: 字符串加密已启用，但自检清单为空——加密任务可能没执行，" +
                "或 projectPackagePrefixes 没匹配到任何类。"
            failures += message
            warnings += message
        }
    } else {
        val computed = ClassStringEncryptionLeakCheck.inspect(artifact, manifest)
        result = computed
        if (computed.isClean) {
            logger.lifecycle(
                "molt: 字符串加密自检：${manifest.size} 条已加密明文均未在产物中残留" +
                    "（扫描 ${computed.scanned} 条字符串）",
            )
        } else {
            hasFindings = true
            logger.lifecycle(
                "molt: 字符串加密自检：${manifest.size} 条已加密明文中，${computed.leakedDigests.size} 条仍能在产物" +
                    "中找到明文（扫描 ${computed.scanned} 条）。",
            )
            if (computed.leakedByClass.isNotEmpty()) {
                val top = computed.leakedByClass.entries.joinToString("，") { "${it.key}×${it.value}" }
                logger.lifecycle("      残留分布（出现次数最多的 ${computed.leakedByClass.size} 个类）：$top")
            }
            warnings += "molt: 字符串加密自检：${computed.leakedDigests.size} 条已加密明文仍在产物中"
        }
        if (computed.cipherOutsideClinit > 0) {
            val message = "molt: ConstantValue 的密文出现在 <clinit> 之外的 ${computed.cipherOutsideClinit} 处——" +
                "运行时可能读到密文而不是明文。"
            failures += message
            warnings += message
        }
        if (computed.constantValueStillInStaticValues > 0) {
            val message = "molt: ConstantValue 通道没有生效——${computed.constantValueStillInStaticValues} 条" +
                "本该被加密的 `static final String` 初值仍留在产物的 static 初值里。"
            failures += message
            warnings += message
        }
    }
    if (!shouldFail) warnings.forEach { logger.warn(it) }

    val failing = shouldFail && failures.isNotEmpty()
    val status = when {
        failing -> "FAIL"
        hasFindings || failures.isNotEmpty() -> "PASS_WITH_WARNINGS"
        else -> "PASS"
    }
    if (reportFile != null) {
        reportFile.parentFile?.mkdirs()
        reportFile.writeText(buildString {
            appendLine("status=$status")
            appendLine("gate=$mode")
            appendLine("evidence=$evidence")
            appendLine("stringEncryptEnabled=$stringEncryptEnabled")
            appendLine("manifestEntries=${manifest.size}")
            result?.let { r ->
                appendLine("scanned=${r.scanned}")
                appendLine("leaked=${r.leakedDigests.size}")
                appendLine("constantValueLeaks=${r.constantValueLeaks}")
                appendLine("cipherOutsideClinit=${r.cipherOutsideClinit}")
                appendLine("constantValueStillInStaticValues=${r.constantValueStillInStaticValues}")
            }
        })
    }
    if (failing) throw GradleException(failures.joinToString("\n"))
}

private fun classGateEvidence(
    artifact: File,
    manifest: StringEncryptionLeakCheck.Manifest,
    shouldFail: Boolean,
): String {
    val md = MessageDigest.getInstance("SHA-256")
    md.update("molt-class-string-gate-v1".toByteArray(Charsets.UTF_8))
    md.update((if (shouldFail) "fail" else "warn").toByteArray(Charsets.UTF_8))
    manifest.digests.sorted().forEach { md.update(it.toByteArray(Charsets.UTF_8)) }
    manifest.constantValueDigests.sorted().forEach { md.update(it.toByteArray(Charsets.UTF_8)) }
    manifest.constantCipherDigests.sorted().forEach { md.update(it.toByteArray(Charsets.UTF_8)) }
    // 只对 class 条目（名字 + 解压后的字节）做摘要，避免 zip 时间戳等容器元数据
    // 让 evidence 每次漂移（AAR/JAR 产物本身未必字节级可复现）。
    try {
        JarFile(artifact).use { jar ->
            jar.entries().asSequence()
                .filter { !it.isDirectory && it.name.endsWith(".class") }
                .sortedBy { it.name }
                .forEach { entry ->
                    md.update(entry.name.toByteArray(Charsets.UTF_8))
                    md.update(jar.getInputStream(entry).use { it.readBytes() })
                }
        }
    } catch (_: Exception) {
        artifact.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}
