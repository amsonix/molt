package io.github.amsonix.molt.internal.bundle
import io.github.amsonix.molt.internal.transform.StringEncryptionConfig
import io.github.amsonix.molt.internal.transform.StringEncryptor
import io.github.amsonix.molt.internal.transform.AarAssetsCallSiteConfig


import io.github.amsonix.molt.internal.rename.RenameMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes.ACC_PUBLIC
import org.objectweb.asm.Opcodes.ACC_STATIC
import org.objectweb.asm.Opcodes.ARETURN
import org.objectweb.asm.Opcodes.ASM9
import org.objectweb.asm.Opcodes.NOP
import org.objectweb.asm.Opcodes.V1_8
import java.io.File
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

class AarClassTransformVisitorsTest {

    @Test
    fun encryptsLdcStringsWithFogAndCanBeDecrypted() {
        val (input, output) = jarWithSecretClass("encrypt")
        val config = StringEncryptionConfig(
            fogDescriptor = StringEncryptor.fogDescriptor("com.example.lib", 7),
            key = StringEncryptor.deriveKey(7),
            encryptableR8Types = emptySet(),
            projectPackagePrefixes = listOf("com.example."),
            excludeClassPatterns = emptyList(),
            keepStrings = emptyList(),
        )

        AarClassRenamer.rewriteJar(input, output, RenameMapping.fromForward(emptyMap()), stringEncrypt = config)

        val bytes = readClass(output, "com/example/Secret.class")
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains(PLAINTEXT))
        val ldcValues = collectLdcStrings(bytes)
        assertTrue("ciphertext should be decryptable by Fog.d", ldcValues.any { fogDecrypt(it) == PLAINTEXT })
        assertTrue(String(bytes, Charsets.ISO_8859_1).contains("shell/fog"))
    }

    @Test
    fun injectsDeterministicNops() {
        val (input, output) = jarWithSecretClass("perturb")
        AarClassRenamer.rewriteJar(
            input,
            output,
            RenameMapping.fromForward(emptyMap()),
            perturb = DexPerturbationConfig(seed = 7, intensity = "heavy"),
        )
        val nops = countNops(readClass(output, "com/example/Secret.class"))
        assertTrue("expected nops, got $nops", nops in 8..20)

        val (input2, output2) = jarWithSecretClass("perturb-again")
        AarClassRenamer.rewriteJar(
            input2,
            output2,
            RenameMapping.fromForward(emptyMap()),
            perturb = DexPerturbationConfig(seed = 7, intensity = "heavy"),
        )
        assertEquals(nops, countNops(readClass(output2, "com/example/Secret.class")))
    }

    @Test
    fun rewritesAssetManagerOpenToFogAssetsOpen() {
        val dir = Files.createTempDirectory("molt-aar-callsite").toFile()
        val input = File(dir, "in.jar")
        val output = File(dir, "out.jar")
        JarOutputStream(input.outputStream().buffered()).use { jar ->
            jar.putNextEntry(JarEntry("fixture/lib/Reader.class"))
            jar.write(assetReaderClass())
            jar.closeEntry()
        }

        val fogDescriptor = "Lfixture/lib/shell/fogassets/Fog1;"
        AarClassRenamer.rewriteJar(
            input,
            output,
            RenameMapping.fromForward(emptyMap()),
            assetsCallSite = AarAssetsCallSiteConfig(fogDescriptor),
        )

        val calls = collectMethodInsns(readClass(output, "fixture/lib/Reader.class"))
        assertFalse("AssetManager.open should be rewritten", calls.any {
            it.second == "android/content/res/AssetManager" && it.third == "open"
        })
        assertTrue(
            "should call FogAssets.open statically",
            calls.any {
                it.first == org.objectweb.asm.Opcodes.INVOKESTATIC &&
                    it.second == "fixture/lib/shell/fogassets/Fog1" &&
                    it.third == "open"
            },
        )
    }

    @Test
    fun doesNotRewriteInsideDependencyFogAssetsCopy() {
        // 整包合并后，依赖模块也会各有一份 <dep-pkg>.shell.fogassets.X。
        // 它们内部的 getAssets().open() 是解密实现，被改写就会变成对**入口类**的自调用，
        // 产出的 AAR 一启动就 VerifyError（Pixel 4 / Android 13 实测）。
        val dir = Files.createTempDirectory("molt-aar-fog-guard").toFile()
        val input = File(dir, "in.jar")
        val output = File(dir, "out.jar")
        JarOutputStream(input.outputStream().buffered()).use { jar ->
            jar.putNextEntry(JarEntry("fixture/res/shell/fogassets/Fog2.class"))
            jar.write(assetReaderClass("fixture/res/shell/fogassets/Fog2"))
            jar.closeEntry()
        }

        AarClassRenamer.rewriteJar(
            input,
            output,
            RenameMapping.fromForward(emptyMap()),
            assetsCallSite = AarAssetsCallSiteConfig("Lfixture/lib/shell/fogassets/Fog1;"),
        )

        val calls = collectMethodInsns(
            readClass(output, "fixture/res/shell/fogassets/Fog2.class"),
        )
        assertTrue(
            "依赖模块自己的 FogAssets 内部必须保留 AssetManager.open：$calls",
            calls.any {
                it.second == "android/content/AssetManager" || it.second == "android/content/res/AssetManager"
            },
        )
        assertFalse(
            "不得改写成对入口 FogAssets 的调用（会自递归）：$calls",
            calls.any {
                it.first == org.objectweb.asm.Opcodes.INVOKESTATIC &&
                    it.second == "fixture/lib/shell/fogassets/Fog1"
            },
        )
    }

    @Test
    fun assetsRewriteKeepsStackBalanced() {
        // 曾经的 bug：参数已在栈上，却先 POP 再 invokestatic，
        // 弹掉的是 path 而不是 AssetManager → VerifyError。
        // 正确做法是 SWAP;POP（1 参）后再 invokestatic。
        val dir = Files.createTempDirectory("molt-aar-callsite-stack").toFile()
        val input = File(dir, "in.jar")
        val output = File(dir, "out.jar")
        JarOutputStream(input.outputStream().buffered()).use { jar ->
            jar.putNextEntry(JarEntry("fixture/lib/Reader.class"))
            jar.write(assetReaderClass("fixture/lib/Reader"))
            jar.closeEntry()
        }
        AarClassRenamer.rewriteJar(
            input,
            output,
            RenameMapping.fromForward(emptyMap()),
            assetsCallSite = AarAssetsCallSiteConfig("Lfixture/lib/shell/fogassets/Fog1;"),
        )

        val opcodes = collectOpcodes(readClass(output, "fixture/lib/Reader.class"))
        val swapIndex = opcodes.indexOf(org.objectweb.asm.Opcodes.SWAP)
        assertTrue("改写必须用 SWAP 丢掉 receiver：$opcodes", swapIndex >= 0)
        val popIndex = opcodes.drop(swapIndex).indexOf(org.objectweb.asm.Opcodes.POP) + swapIndex
        assertTrue("SWAP 之后应紧跟 POP：$opcodes", popIndex == swapIndex + 1)
    }

    @Test
    fun perSitePatternGivesEachOccurrenceItsOwnKey() {
        val dir = Files.createTempDirectory("molt-aar-persite").toFile()
        val input = File(dir, "in.jar")
        JarOutputStream(input.outputStream().buffered()).use { jar ->
            jar.putNextEntry(JarEntry("com/example/Secret.class"))
            jar.write(twoSecretsClass())
            jar.closeEntry()
        }
        val output = File(dir, "out.jar")
        val config = StringEncryptionConfig(
            fogDescriptor = StringEncryptor.fogDescriptor("com.example.lib", 7),
            key = StringEncryptor.deriveKey(7),
            encryptableR8Types = emptySet(),
            projectPackagePrefixes = listOf("com.example."),
            excludeClassPatterns = emptyList(),
            keepStrings = emptyList(),
            perSitePatterns = listOf("hello world"),
        )
        AarClassRenamer.rewriteJar(input, output, RenameMapping.fromForward(emptyMap()), stringEncrypt = config)

        val ldcs = collectLdcStrings(readClass(output, "com/example/Secret.class"))
        val classKey = StringEncryptor.classKey(config.key, "com/example/Secret")
        // 只有两个站点：编号 0 / 1，各自加密一次。
        val siteKeys = (0..1).map { StringEncryptor.siteKey(classKey, it) }
        val decrypted = siteKeys.mapNotNull { key ->
            ldcs.firstOrNull { StringEncryptor.decrypt(it, key) == PLAINTEXT }
        }
        assertEquals("两个站点应各用自己的 key 解出原文", 2, decrypted.size)
        assertFalse("两处密文不应相同", decrypted[0] == decrypted[1])
    }

    private fun twoSecretsClass(): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(V1_8, ACC_PUBLIC, "com/example/Secret", null, "java/lang/Object", null)
        val method = writer.visitMethod(ACC_PUBLIC or ACC_STATIC, "secret", "()Ljava/lang/String;", null, null)
        method.visitCode()
        method.visitLdcInsn(PLAINTEXT)
        method.visitInsn(org.objectweb.asm.Opcodes.POP)
        method.visitLdcInsn(PLAINTEXT)
        method.visitInsn(ARETURN)
        method.visitMaxs(2, 0)
        method.visitEnd()
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun jarWithSecretClass(tag: String): Pair<File, File> {
        val dir = Files.createTempDirectory("molt-aar-visitors-$tag").toFile()
        val input = File(dir, "in.jar")
        JarOutputStream(input.outputStream().buffered()).use { jar ->
            jar.putNextEntry(JarEntry("com/example/Secret.class"))
            jar.write(secretClass())
            jar.closeEntry()
        }
        return input to File(dir, "out.jar")
    }

    private fun secretClass(): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(V1_8, ACC_PUBLIC, "com/example/Secret", null, "java/lang/Object", null)
        val method = writer.visitMethod(ACC_PUBLIC or ACC_STATIC, "secret", "()Ljava/lang/String;", null, null)
        method.visitCode()
        method.visitLdcInsn(PLAINTEXT)
        method.visitInsn(ARETURN)
        method.visitMaxs(1, 0)
        method.visitEnd()
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun assetReaderClass(
        className: String = "fixture/lib/Reader",
    ): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(V1_8, ACC_PUBLIC, className, null, "java/lang/Object", null)
        val method = writer.visitMethod(
            ACC_PUBLIC or ACC_STATIC,
            "read",
            "(Landroid/content/res/AssetManager;Ljava/lang/String;)Ljava/io/InputStream;",
            null,
            arrayOf("java/io/IOException"),
        )
        method.visitCode()
        method.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0)
        method.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 1)
        method.visitMethodInsn(
            org.objectweb.asm.Opcodes.INVOKEVIRTUAL,
            "android/content/res/AssetManager",
            "open",
            "(Ljava/lang/String;)Ljava/io/InputStream;",
            false,
        )
        method.visitInsn(ARETURN)
        method.visitMaxs(2, 2)
        method.visitEnd()
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun collectOpcodes(bytes: ByteArray): List<Int> {
        val result = mutableListOf<Int>()
        ClassReader(bytes).accept(object : ClassVisitor(ASM9) {
            override fun visitMethod(
                access: Int,
                name: String?,
                descriptor: String?,
                signature: String?,
                exceptions: Array<out String?>?,
            ): MethodVisitor = object : MethodVisitor(ASM9) {
                override fun visitInsn(opcode: Int) {
                    result += opcode
                }
            }
        }, 0)
        return result
    }

    private fun collectMethodInsns(bytes: ByteArray): List<Triple<Int, String, String>> {
        val result = mutableListOf<Triple<Int, String, String>>()
        ClassReader(bytes).accept(object : ClassVisitor(ASM9) {
            override fun visitMethod(
                access: Int,
                name: String?,
                descriptor: String?,
                signature: String?,
                exceptions: Array<out String?>?,
            ): MethodVisitor = object : MethodVisitor(ASM9) {
                override fun visitMethodInsn(
                    opcode: Int,
                    owner: String?,
                    name: String?,
                    descriptor: String?,
                    isInterface: Boolean,
                ) {
                    result += Triple(opcode, owner.orEmpty(), name.orEmpty())
                }
            }
        }, 0)
        return result
    }

    private fun readClass(jarFile: File, entry: String): ByteArray =
        JarFile(jarFile).use { it.getInputStream(it.getJarEntry(entry)).use { stream -> stream.readBytes() } }

    private fun collectLdcStrings(bytes: ByteArray): List<String> {
        val result = mutableListOf<String>()
        ClassReader(bytes).accept(object : ClassVisitor(ASM9) {
            override fun visitMethod(
                access: Int,
                name: String?,
                descriptor: String?,
                signature: String?,
                exceptions: Array<out String?>?,
            ): MethodVisitor = object : MethodVisitor(ASM9) {
                override fun visitLdcInsn(value: Any?) {
                    if (value is String) result += value
                }
            }
        }, 0)
        return result
    }

    private fun countNops(bytes: ByteArray): Int {
        var count = 0
        ClassReader(bytes).accept(object : ClassVisitor(ASM9) {
            override fun visitMethod(
                access: Int,
                name: String?,
                descriptor: String?,
                signature: String?,
                exceptions: Array<out String?>?,
            ): MethodVisitor = object : MethodVisitor(ASM9) {
                override fun visitInsn(opcode: Int) {
                    if (opcode == NOP) count++
                }
            }
        }, 0)
        return count
    }

    /** 与 Fog.d 相同的解密逻辑，用于验证密文格式兼容。 */
    private fun fogDecrypt(input: String): String =
        StringEncryptor.decrypt(
            input,
            // P1：访客按类名派生 key（测试类是 com/example/Secret）。
            StringEncryptor.classKey(StringEncryptor.deriveKey(7), "com/example/Secret"),
        )

    private companion object {
        // 不能是纯标识符（molt 的 shouldEncrypt 会跳过），带空格与感叹号
        const val PLAINTEXT = "hello world secret!"
    }
}
