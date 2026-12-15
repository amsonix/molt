package io.github.amsonix.molt.internal.jar

import io.github.amsonix.molt.internal.transform.StringEncryptVisitor
import io.github.amsonix.molt.internal.transform.StringEncryptor
import io.github.amsonix.molt.internal.transform.StringEncryptionConfig
import io.github.amsonix.molt.internal.cff.CffClassTransformer
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.Remapper
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry

/**
 * JAR 通道的 class 层混淆（纯 JVM，无 Android/AGP 依赖）。
 *
 * 三类变换，全部可选：
 *  - CFF：按 include 列表做控制流平坦化（复用 CffClassTransformer）
 *  - 字符串加密：LDC(String) → cipher + StringFog.d()（复用 StringEncryptVisitor），
 *    helper class 由 JarStringFog 编译后打进 jar
 *  - 类名改名：ASM ClassRemapper，opt-in（默认关——反射/ServiceLoader 风险）
 *
 * 输出保持输入条目顺序与压缩方式；原地替换（input==output）安全（先读后写）。
 */
internal object JarClassObfuscator {

    data class Config(
        val cffEnabled: Boolean = false,
        val includeClasses: Set<String> = emptySet(),
        val excludeMethods: List<Regex> = emptyList(),
        val maxInstructions: Int = 120,
        val maxBlocks: Int = 12,
        val skipLoops: Boolean = true,
        val stringEncryptEnabled: Boolean = false,
        /** 解密入口数量；默认 1 保持直调 Config 的老行为，任务侧默认 4。 */
        val decryptVariants: Int = 1,
        /** 字符串加密主密钥（32 位十六进制）；null 时回退到 seed 派生（仅兼容旧调用）。 */
        val keyHex: String? = null,
        /** 命中正则的字符串按站点用独立 key（1.6）。 */
        val perSitePatterns: List<String> = emptyList(),
        val seed: Int = 0,
        val projectPackagePrefixes: List<String> = emptyList(),
        val renameClasses: Boolean = false,
        val classMapping: Map<String, String> = emptyMap(), // internal name -> internal name
    )

    data class Result(
        val classCount: Int,
        val transformedCount: Int,
        val methodCount: Int,
        val encryptedStrings: Int,
        val renamedClasses: Int,
        /** 加密过的明文/ConstantValue/ConstantValue 密文（供 class-file 门禁对账）。 */
        val plaintexts: Set<String> = emptySet(),
        val constants: Set<String> = emptySet(),
        val constantCiphers: Set<String> = emptySet(),
    )

    fun obfuscate(inputJar: File, outputJar: File, config: Config): Result {
        outputJar.parentFile?.mkdirs()
        data class Entry(val name: String, val time: Long, val stored: Boolean, val bytes: ByteArray)
        val entriesIn: List<Entry>
        JarFile(inputJar).use { inJar ->
            entriesIn = inJar.entries().toList().map { entry ->
                Entry(entry.name, entry.time, entry.method == ZipEntry.STORED,
                    inJar.getInputStream(entry).use { it.readBytes() })
            }
        }

        // 加密与 helper 编译必须用同一份 key，否则运行时解密失配。
        val fogKey = config.keyHex?.let(StringEncryptor::keyFromHex) ?: StringEncryptor.deriveKey(config.seed)
        val encryptConfig = if (config.stringEncryptEnabled) StringEncryptionConfig(
            fogDescriptor = JarStringFog.DESCRIPTOR,
            key = fogKey,
            encryptableR8Types = emptySet(),
            projectPackagePrefixes = config.projectPackagePrefixes,
            excludeClassPatterns = emptyList(),
            keepStrings = emptyList(),
            decryptVariants = config.decryptVariants,
            perSitePatterns = config.perSitePatterns,
        ) else null

        val helperBytes = if (config.stringEncryptEnabled) {
            JarStringFog.compile(config.seed, config.decryptVariants)
        } else null

        var classCount = 0
        var transformed = 0
        var methods = 0
        var encrypted = 0
        var renamed = 0
        val plaintexts = linkedSetOf<String>()
        val constants = linkedSetOf<String>()
        val constantCiphers = linkedSetOf<String>()

        val remapper = object : Remapper() {
            override fun map(internalName: String): String =
                config.classMapping[internalName] ?: internalName
        }

        JarOutputStream(outputJar.outputStream().buffered()).use { outJar ->
            for (entry in entriesIn) {
                var outBytes = entry.bytes
                var outName = entry.name
                if (!entry.name.endsWith("/") && entry.name.endsWith(".class")) {
                    classCount++
                    var changed = false
                    var bytes = entry.bytes

                    // 1) CFF
                    if (config.cffEnabled) {
                        val r = CffClassTransformer.transform(
                            classBytes = bytes,
                            includeClasses = config.includeClasses,
                            excludeMethods = config.excludeMethods,
                            maxInstructions = config.maxInstructions,
                            maxBlocks = config.maxBlocks,
                            skipLoops = config.skipLoops,
                        )
                        if (r.methods > 0) { bytes = r.bytes; methods += r.methods; changed = true }
                    }

                    // 2) 字符串加密（只对工程包内的类）
                    if (encryptConfig != null && helperBytes != null) {
                        val classType = "L${ClassReader(bytes).className};"
                        if (StringEncryptor.shouldEncryptClass(classType, encryptConfig)) {
                            val before = bytes
                            val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
                            val visitor = StringEncryptVisitor(writer, encryptConfig, JarStringFog.DESCRIPTOR, true)
                            ClassReader(before).accept(visitor, 0)
                            plaintexts += visitor.encryptedPlaintexts
                            constants += visitor.encryptedConstants
                            constantCiphers += visitor.encryptedConstantCiphers
                            bytes = writer.toByteArray()
                            if (!bytes.contentEquals(before)) {
                                changed = true
                                encrypted += countEncryptedStrings(before, encryptConfig)
                            }
                        }
                    }

                    // 3) 类名改名：所有 class 都过 ClassRemapper（未映射的名字保持不变），
                    //    这样其他 class 对改名类的引用（NEW/INVOKESPECIAL 等）才会同步改写。
                    if (config.renameClasses && config.classMapping.isNotEmpty()) {
                        val reader = ClassReader(bytes)
                        val internalName = reader.className
                        val mapped = config.classMapping[internalName]
                        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
                        reader.accept(ClassRemapper(writer, remapper), 0)
                        val remappedBytes = writer.toByteArray()
                        if (!remappedBytes.contentEquals(bytes)) {
                            bytes = remappedBytes
                            changed = true
                        }
                        if (mapped != null && mapped != internalName) {
                            outName = "$mapped.class"
                            renamed++
                        }
                    }

                    if (changed) { outBytes = bytes; transformed++ }
                }
                writeEntry(outJar, entry.name, entry.time, entry.stored, outBytes, outName)
            }

            // helper class：字符串加密开启且编译成功时打进 jar（避免与已有条目冲突）
            if (helperBytes != null && entriesIn.none { it.name == "molt/jvm/StringFog.class" }) {
                writeEntry(outJar, "molt/jvm/StringFog.class", 0L, false, helperBytes, "molt/jvm/StringFog.class")
            }
        }
        return Result(classCount, transformed, methods, encrypted, renamed, plaintexts, constants, constantCiphers)
    }

    private fun countEncryptedStrings(bytes: ByteArray, config: StringEncryptionConfig): Int {
        var count = 0
        val reader = ClassReader(bytes)
        reader.accept(object : org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
            override fun visitMethod(access: Int, name: String?, descriptor: String?, signature: String?, exceptions: Array<out String?>?): org.objectweb.asm.MethodVisitor? =
                object : org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                    override fun visitLdcInsn(value: Any?) {
                        if (value is String && StringEncryptor.shouldEncrypt(value, config)) count++
                    }
                }
        }, 0)
        return count
    }

    private fun writeEntry(
        out: JarOutputStream, name: String, time: Long, stored: Boolean,
        bytes: ByteArray, outName: String = name,
    ) {
        val e = JarEntry(outName)
        e.time = time
        e.method = if (stored) ZipEntry.STORED else ZipEntry.DEFLATED
        if (stored) {
            val crc = CRC32().apply { update(bytes) }
            e.size = bytes.size.toLong(); e.compressedSize = bytes.size.toLong(); e.crc = crc.value
        }
        out.putNextEntry(e); out.write(bytes); out.closeEntry()
    }
}
