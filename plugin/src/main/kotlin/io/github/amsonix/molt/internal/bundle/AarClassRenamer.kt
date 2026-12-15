package io.github.amsonix.molt.internal.bundle

import io.github.amsonix.molt.internal.transform.StringEncryptionConfig
import io.github.amsonix.molt.internal.transform.StringEncryptor
import io.github.amsonix.molt.internal.transform.StringEncryptVisitor
import io.github.amsonix.molt.internal.transform.PerturbVisitor
import io.github.amsonix.molt.internal.transform.AssetsCallSiteVisitor
import io.github.amsonix.molt.internal.transform.AarAssetsCallSiteConfig

import io.github.amsonix.molt.internal.rename.RenameMapping
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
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
 * AAR 通道的 class 文件改名：APK/AAB 走 DEX（dexlib2），AAR 的 classes.jar 走 ASM。
 *
 * 输入的 mapping 必须是已经过 [io.github.amsonix.molt.internal.mapping.R8MappingAliasExpander]
 * 展开的「产物中实际类名 -> shell 目标名」。公共 API（@Keep / 显式包排除）不会出现在 mapping 中。
 */
internal object AarClassRenamer {

    data class Result(
        val classCount: Int,
        val renamedCount: Int,
        val plaintexts: Set<String> = emptySet(),
        val constants: Set<String> = emptySet(),
        val constantCiphers: Set<String> = emptySet(),
    )

    fun rewriteJar(
        inputJar: File,
        outputJar: File,
        mapping: RenameMapping,
        resourceFieldMapping: Map<String, String> = emptyMap(),
        stringEncrypt: StringEncryptionConfig? = null,
        perturb: DexPerturbationConfig? = null,
        assetsCallSite: AarAssetsCallSiteConfig? = null,
    ): Result {
        if (mapping.entries().isEmpty() && resourceFieldMapping.isEmpty() &&
            stringEncrypt == null && perturb == null && assetsCallSite == null
        ) {
            inputJar.copyTo(outputJar, overwrite = true)
            return Result(0, 0)
        }
        val remapper = object : Remapper() {
            override fun map(internalName: String): String {
                val mapped = mapping.resolve(internalName.replace('/', '.')) ?: return internalName
                return mapped.replace('.', '/')
            }

            /** R$<type> 类的字段对应资源名；R 类本身不参与类名混淆。 */
            override fun mapFieldName(owner: String?, name: String?, desc: String?): String {
                if (owner == null || name == null) return name ?: ""
                val type = owner.substringAfter('$')
                return resourceFieldMapping["$type/$name"] ?: name
            }
        }
        val rClass = Regex("""(^|.*/)R(\$[^/]+)?$""")

        var classCount = 0
        var renamedCount = 0
        val plaintexts = linkedSetOf<String>()
        val constants = linkedSetOf<String>()
        val constantCiphers = linkedSetOf<String>()
        JarFile(inputJar).use { jarIn ->
            outputJar.parentFile?.mkdirs()
            JarOutputStream(outputJar.outputStream().buffered()).use { jarOut ->
                jarIn.entries().asSequence().forEach { entry ->
                    val original = jarIn.getInputStream(entry).use { it.readBytes() }
                    var outputName = entry.name
                    val output = if (!entry.isDirectory && entry.name.endsWith(".class")) {
                        classCount++
                        val reader = ClassReader(original)
                        val originalFqcn = reader.className.replace('/', '.')
                        val mapped = mapping.resolve(originalFqcn)
                        // R 类自身要改字段声明；引用 R 字段的业务类也要改字段引用，
                        // 所以只要存在资源字段映射，所有 class 都过一遍 ClassRemapper。
                        val needsFieldRewrite = resourceFieldMapping.isNotEmpty()
                        if (mapped != null || needsFieldRewrite || stringEncrypt != null ||
                            perturb != null || assetsCallSite != null
                        ) {
                            // COMPUTE_MAXS：assets 调用点改写会临时多压两层（DUP2_X1），
                            // 原来的 max_stack 可能不够；只重算 maxs、不动栈帧映射。
                            val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
                            var visitor: ClassVisitor = ClassRemapper(writer, remapper)
                            var stringVisitor: StringEncryptVisitor? = null
                            if (assetsCallSite != null) {
                                visitor = AssetsCallSiteVisitor(visitor, assetsCallSite, reader.className)
                            }
                            if (perturb != null) {
                                visitor = PerturbVisitor(visitor, perturb, reader.className)
                            }
                            if (stringEncrypt != null) {
                                val sv = StringEncryptVisitor(
                                    visitor,
                                    stringEncrypt,
                                    stringEncrypt.fogDescriptor,
                                    StringEncryptor.shouldEncryptClass(
                                        "L${reader.className};",
                                        stringEncrypt,
                                    ),
                                )
                                stringVisitor = sv
                                visitor = sv
                            }
                            reader.accept(visitor, 0)
                            stringVisitor?.let { sv ->
                                plaintexts += sv.encryptedPlaintexts
                                constants += sv.encryptedConstants
                                constantCiphers += sv.encryptedConstantCiphers
                            }
                            if (mapped != null) {
                                outputName = "${mapped.replace('.', '/')}.class"
                                renamedCount++
                            }
                            writer.toByteArray()
                        } else {
                            original
                        }
                    } else {
                        original
                    }
                    val outEntry = AarZipEntries.entry(outputName)
                    if (entry.method == ZipEntry.STORED) {
                        outEntry.method = ZipEntry.STORED
                        outEntry.size = output.size.toLong()
                        outEntry.compressedSize = output.size.toLong()
                        outEntry.crc = CRC32().apply { update(output) }.value
                    } else {
                        outEntry.method = ZipEntry.DEFLATED
                    }
                    jarOut.putNextEntry(outEntry)
                    if (!entry.isDirectory) jarOut.write(output)
                    jarOut.closeEntry()
                }
            }
        }
        return Result(classCount, renamedCount, plaintexts, constants, constantCiphers)
    }
}
