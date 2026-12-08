package io.github.amsonix.molt.internal.jar

import io.github.amsonix.molt.internal.cff.CffClassTransformer
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry

/**
 * JAR 通道的 class 层混淆（1.5.0 阶段 A 最小可用版）。
 *
 * 纯 ASM / JVM 侧实现，不依赖 Android：遍历 jar 里的 .class，按 include 列表做 CFF，
 * 其余条目原样复制。class 层改名/字符串加密属于阶段 B，本版不做。
 *
 * 输出 jar 保持输入条目的顺序与压缩方式；目录条目、META-INF 等原样保留。
 */
internal object JarClassObfuscator {

    data class Config(
        val cffEnabled: Boolean = false,
        val includeClasses: Set<String> = emptySet(),
        val excludeMethods: List<Regex> = emptyList(),
        val maxInstructions: Int = 120,
        val maxBlocks: Int = 12,
        val skipLoops: Boolean = true,
    )

    data class Result(
        val classCount: Int,
        val transformedCount: Int,
        val methodCount: Int,
    )

    fun obfuscate(inputJar: File, outputJar: File, config: Config): Result {
        outputJar.parentFile?.mkdirs()
        // 先完整读入并关闭输入（支持 outputJar == inputJar 的原地替换），再写输出。
        data class Entry(val name: String, val time: Long, val stored: Boolean, val bytes: ByteArray)
        val entriesIn: List<Entry>
        JarFile(inputJar).use { inJar ->
            entriesIn = inJar.entries().toList().map { entry ->
                Entry(
                    name = entry.name,
                    time = entry.time,
                    stored = entry.method == ZipEntry.STORED,
                    bytes = inJar.getInputStream(entry).use { it.readBytes() },
                )
            }
        }
        var classCount = 0
        var transformed = 0
        var methods = 0
        JarOutputStream(outputJar.outputStream().buffered()).use { outJar ->
            for (entry in entriesIn) {
                var outBytes = entry.bytes
                if (!entry.name.endsWith("/") && entry.name.endsWith(".class") && config.cffEnabled) {
                    classCount++
                    val result = CffClassTransformer.transform(
                        classBytes = entry.bytes,
                        includeClasses = config.includeClasses,
                        excludeMethods = config.excludeMethods,
                        maxInstructions = config.maxInstructions,
                        maxBlocks = config.maxBlocks,
                        skipLoops = config.skipLoops,
                    )
                    if (result.methods > 0) {
                        outBytes = result.bytes
                        transformed++
                        methods += result.methods
                    }
                }
                val outEntry = JarEntry(entry.name)
                outEntry.time = entry.time
                outEntry.method = if (entry.stored) ZipEntry.STORED else ZipEntry.DEFLATED
                if (entry.stored) {
                    val crc = CRC32().apply { update(outBytes) }
                    outEntry.size = outBytes.size.toLong()
                    outEntry.compressedSize = outBytes.size.toLong()
                    outEntry.crc = crc.value
                }
                outJar.putNextEntry(outEntry)
                outJar.write(outBytes)
                outJar.closeEntry()
            }
        }
        return Result(classCount, transformed, methods)
    }
}
