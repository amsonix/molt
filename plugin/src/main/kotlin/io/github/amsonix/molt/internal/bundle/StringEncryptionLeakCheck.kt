package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.reference.StringReference
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile

/**
 * 检查"确实被加密过的明文"是否还有副本以明文留在最终产物里，并回答两个归因问题：
 * **留在哪**（哪些类）、**通道有没有被下游优化破坏**（R8 常量传播）。
 *
 * **判定基准是加密任务输出的摘要清单**，不是重新推断选择集。
 * 这一点很关键：曾经试着用 [io.github.amsonix.molt.internal.transform.StringEncryptor.shouldEncrypt]
 * 在产物上重算一遍"本该加密的字符串"，结果两头都不对——密文也满足那套规则会被误报，
 * 而 `api_secret_key` 这类被"纯标识符"规则排除的明文反而漏报。只有加密时记录的清单是准的。
 *
 * 清单里两种通道分开标记（见 [Manifest]）：指令流里的 `const-string`，与
 * `static final String` 的 `ConstantValue`。**必须分开**——前者漏网大多是"某个依赖库也有
 * 同样的字符串"这类覆盖率噪音，后者漏网说明这条通道本身没生效，是要拦下来的缺陷。
 */
internal object StringEncryptionLeakCheck {

    /** 清单里 ConstantValue 通道（明文）的标记前缀。 */
    const val CONSTANT_VALUE_PREFIX = "sv:"

    /** 清单里 ConstantValue 通道（密文）的标记前缀——用来检测 R8 的常量传播。 */
    const val CONSTANT_CIPHER_PREFIX = "cv:"

    /**
     * 加密任务写下的摘要清单。
     *
     * 每行一个 SHA-256，可带前缀：[CONSTANT_VALUE_PREFIX] 表示明文来自 `static final String`
     * 的 ConstantValue 通道，[CONSTANT_CIPHER_PREFIX] 表示这条是**密文**（用于检测下游是否
     * 把字段初值传播到了读取点）。
     */
    data class Manifest(
        val digests: Set<String> = emptySet(),
        val constantValueDigests: Set<String> = emptySet(),
        val constantCipherDigests: Set<String> = emptySet(),
    ) {
        val all: Set<String> get() = digests + constantValueDigests
        val size: Int get() = all.size
        val isEmpty: Boolean get() = all.isEmpty() && constantCipherDigests.isEmpty()
    }

    data class Result(
        /** 产物里扫到的字符串总数。 */
        val scanned: Int,
        /** 命中的明文摘要（不保留明文，避免把敏感值写进日志）。 */
        val leakedDigests: List<String>,
        /** 其中来自 `static_values`（即 `static final String` 的 ConstantValue）的条数。 */
        val leakedFromStaticValues: Int = 0,
        /** 走 ConstantValue 通道加密、但产物里仍有副本的条数（任何位置）。 */
        val constantValueLeaks: Int = 0,
        /**
         * 其中仍留在 `static_values` 里的条数。
         *
         * 这一条非零 = **ConstantValue 通道没生效**：加密端已经认定这个字段的初值该被换掉，
         * 产物里却还能按字段初值读到它。D4 上一版就是死在这里而没人发现。
         */
        val constantValueStillInStaticValues: Int = 0,
        /**
         * 残留明文的**类分布**（类描述符 -> 出现次数，含字段初值与指令流，降序前 8）。
         *
         * 只有数字看不出该不该扩加密范围：39 条散在 39 个类，和堆在 2 个类，处理方式完全不同。
         */
        val leakedByClass: Map<String, Int> = emptyMap(),
        /**
         * ConstantValue 通道的**密文**出现在 `<clinit>` 之外的位置数。
         *
         * 正常必须是 0：密文只该作为字段初值和 `<clinit>` 里的解密入参存在。
         * 非 0 说明 R8 把 ConstantValue 传播到了读取点——运行时读到的是密文，不是明文。
         */
        val cipherOutsideClinit: Int = 0,
        /** 上面那些位置的分布：`L类;->方法` -> 次数（降序前 8）。 */
        val cipherLocations: Map<String, Int> = emptyMap(),
    ) {
        val isClean: Boolean get() = leakedDigests.isEmpty()

        /** 其余来源：加密范围外的类、R8 之后新增的字符串等。 */
        val leakedFromOther: Int get() = leakedDigests.size - leakedFromStaticValues
    }

    fun inspect(apk: File?, manifest: Manifest): Result {
        if (apk == null || !apk.isFile || manifest.isEmpty) return Result(0, emptyList())
        val leaked = linkedSetOf<String>()
        // `static_values` 里的字符串是 `static final String` 的 ConstantValue。
        val fromStaticValues = hashSetOf<String>()
        val byClass = linkedMapOf<String, Int>()
        var scanned = 0
        var cipherOutsideClinit = 0
        val cipherLocations = linkedMapOf<String, Int>()
        try {
            ZipFile(apk).use { zip ->
                val dexEntries = zip.entries().asSequence()
                    // APK: classes*.dex；AAB: base/dex/classes*.dex（模块前缀任意）。
                    .filter { it.name.substringAfterLast('/').matches(Regex("classes[0-9]*\\.dex")) }
                    .toList()
                for (entry in dexEntries) {
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    val dex = DexBackedDexFile.fromInputStream(null, ByteArrayInputStream(bytes))
                    for (classDef in dex.classes) {
                        for (field in classDef.staticFields) {
                            val value = field.initialValue
                            if (value is org.jf.dexlib2.iface.value.StringEncodedValue) {
                                val digest = digestOf(value.value)
                                fromStaticValues += digest
                                if (digest in manifest.all) byClass.merge(classDef.type, 1, Int::plus)
                            }
                        }
                    }
                    val section = dex.stringSection
                    for (index in 0 until section.size) {
                        val value = section[index] ?: continue
                        scanned++
                        // 只有长度对得上才值得算摘要——大多数池内字符串远短于候选。
                        if (value.length < MIN_CANDIDATE_LENGTH) continue
                        val digest = digestOf(value)
                        if (digest in manifest.all) leaked += digest
                    }
                    // 有东西要解释才走一遍指令流：全量遍历是这趟检查里最贵的一步。
                    if (leaked.isNotEmpty() || manifest.constantCipherDigests.isNotEmpty()) {
                        val attribution = attributeInstructions(dex, manifest)
                        attribution.byClass.forEach { (type, count) -> byClass.merge(type, count, Int::plus) }
                        cipherOutsideClinit += attribution.cipherOutsideClinit
                        attribution.cipherLocations.forEach { (k, v) -> cipherLocations.merge(k, v, Int::plus) }
                    }
                }
            }
        } catch (_: Exception) {
            // 解析失败就不下结论：宁可不报，也不给错误的安全感。
            return Result(scanned, emptyList())
        }
        val leakedList = leaked.toList()
        return Result(
            scanned = scanned,
            leakedDigests = leakedList,
            leakedFromStaticValues = leakedList.count { it in fromStaticValues },
            constantValueLeaks = leakedList.count { it in manifest.constantValueDigests },
            constantValueStillInStaticValues =
                leakedList.count { it in manifest.constantValueDigests && it in fromStaticValues },
            leakedByClass = byClass.entries
                .sortedByDescending { it.value }
                .take(MAX_REPORTED_CLASSES)
                .associate { it.key to it.value },
            cipherOutsideClinit = cipherOutsideClinit,
            cipherLocations = cipherLocations.entries
                .sortedByDescending { it.value }
                .take(MAX_REPORTED_CLASSES)
                .associate { it.key to it.value },
        )
    }

    private class Attribution(
        val byClass: Map<String, Int>,
        val cipherOutsideClinit: Int,
        val cipherLocations: Map<String, Int>,
    )

    /**
     * 走一遍指令流，回答两件事：
     * 1. 命中明文的 `const-string` 在哪个类（残留分布归因）；
     * 2. ConstantValue 的密文有没有出现在 `<clinit>` 之外（R8 常量传播检测）。
     */
    private fun attributeInstructions(dex: DexBackedDexFile, manifest: Manifest): Attribution {
        val byClass = linkedMapOf<String, Int>()
        val cipherLocations = linkedMapOf<String, Int>()
        var cipherOutside = 0
        val cache = HashMap<String, String>()
        fun digest(value: String): String = cache.getOrPut(value) { digestOf(value) }

        for (classDef in dex.classes) {
            for (method in methodsOf(classDef)) {
                val inClinit = method.name == "<clinit>"
                for (instruction in method.implementation?.instructions ?: continue) {
                    if (instruction !is ReferenceInstruction) continue
                    val reference = instruction.reference as? StringReference ?: continue
                    val digest = digest(reference.string)
                    if (digest in manifest.all) byClass.merge(classDef.type, 1, Int::plus)
                    if (!inClinit && digest in manifest.constantCipherDigests) {
                        cipherOutside++
                        cipherLocations.merge("${classDef.type}->${method.name}", 1, Int::plus)
                    }
                }
            }
        }
        return Attribution(byClass, cipherOutside, cipherLocations)
    }

    private fun methodsOf(classDef: ClassDef) = classDef.directMethods + classDef.virtualMethods

    /** 加密的最小长度是 3（`StringEncryptionConfig.minLength` 默认值），短于此不可能在清单里。 */
    private const val MIN_CANDIDATE_LENGTH = 3

    /** 报告里最多列多少个类——够看出"散着漏"还是"堆在一处"。 */
    private const val MAX_REPORTED_CLASSES = 8

    fun digestOf(value: String): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        return md.digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /** 读加密任务写下的摘要清单。 */
    fun readManifest(file: File?): Manifest {
        if (file == null || !file.isFile) return Manifest()
        val hex = Regex("[0-9a-f]{64}")
        val digests = linkedSetOf<String>()
        val constants = linkedSetOf<String>()
        val ciphers = linkedSetOf<String>()
        for (raw in file.readLines(Charsets.UTF_8)) {
            val line = raw.trim()
            when {
                line.startsWith(CONSTANT_VALUE_PREFIX) -> {
                    val digest = line.removePrefix(CONSTANT_VALUE_PREFIX)
                    if (hex.matches(digest)) constants += digest
                }
                line.startsWith(CONSTANT_CIPHER_PREFIX) -> {
                    val digest = line.removePrefix(CONSTANT_CIPHER_PREFIX)
                    if (hex.matches(digest)) ciphers += digest
                }
                hex.matches(line) -> digests += line
            }
        }
        return Manifest(digests, constants, ciphers)
    }
}
