package io.github.amsonix.molt.internal.bundle

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * `res/raw` 加密格式与运行期类的往返校验（P0 第 3/3 步）。
 *
 * 这一层是**新增的运行期解密路径**，所以验证分两段：
 * 1. 编解码往返（纯 JVM）
 * 2. 把生成的 `RawAssets` Java 源码真的编译并跑一遍（需要 android.jar，缺则跳过）
 */
class RawAssetCodecTest {

    private val seed = 7
    private val path = "res/raw/config.json"
    private val plaintext = """{"endpoint":"https://example.invalid/api","token":"secret"}""".toByteArray()

    @Test
    fun encryptThenDecryptRoundTrips() {
        val key = RawAssetCodec.keyFor(seed, path)
        val encoded = RawAssetCodec.encrypt(plaintext, key)

        assertFalse("密文不得包含明文片段", String(encoded, Charsets.ISO_8859_1).contains("endpoint"))

        val decoded = RawAssetCodec.decryptIfEncrypted(encoded)
        assertArrayEquals(plaintext, decoded)
    }

    @Test
    fun samePlaintextAtDifferentOffsetsYieldsDifferentCiphertext() {
        // 1.5.0 F1：位置扩散 keystream 不再 16 字节循环。
        // 旧的 key ^ (i & 0xFF) 会让相同明文在相隔 16 的位置产生相同密文；
        // 现在 golden-ratio 乘法让每个位置的 keystream 都不同。
        val key = RawAssetCodec.keyFor(seed, path)
        val repeated = ByteArray(128) { 0x41 } // 128 个相同字节 'A'
        val encoded = RawAssetCodec.encrypt(repeated, key)
        val cipher = encoded.copyOfRange(RawAssetCodec.HEADER_SIZE, encoded.size)
        assertEquals("相同明文不应产生相同密文字节", cipher.toSet().size, 128)
        assertArrayEquals(repeated, RawAssetCodec.decryptIfEncrypted(encoded))
    }

    @Test
    fun headerCarriesMagicAndKey() {
        val key = RawAssetCodec.keyFor(seed, path)
        val encoded = RawAssetCodec.encrypt(plaintext, key)

        assertEquals(RawAssetCodec.HEADER_SIZE + plaintext.size, encoded.size)
        for (i in RawAssetCodec.MAGIC.indices) {
            assertEquals("魔数第 $i 字节", RawAssetCodec.MAGIC[i], encoded[i])
        }
        val decodedKey = ((encoded[8].toInt() and 0xFF) shl 24) or
            ((encoded[9].toInt() and 0xFF) shl 16) or
            ((encoded[10].toInt() and 0xFF) shl 8) or
            (encoded[11].toInt() and 0xFF)
        assertEquals(key, decodedKey)
    }

    /** 明文（不以魔数开头）必须被判为"未加密"，保证透传路径正确。 */
    @Test
    fun plainContentIsNotMistakenForCiphertext() {
        assertNull(RawAssetCodec.decryptIfEncrypted(plaintext))
        assertNull("过短的内容也不能崩", RawAssetCodec.decryptIfEncrypted(byteArrayOf(1, 2, 3)))
    }

    /** 不同文件路径派生出不同密钥（避免整包共用一条 keystream）。 */
    @Test
    fun differentPathsYieldDifferentKeys() {
        assertTrue(RawAssetCodec.keyFor(seed, "res/raw/a.json") != RawAssetCodec.keyFor(seed, "res/raw/b.json"))
    }

    /**
     * 把生成的 `RawAssets` 源码真的编译并跑一遍。
     *
     * 为什么用**本地 stub** 而不是 android.jar：android.jar 里的方法是 `throw new RuntimeException("Stub!")`，
     * 连 `new FakeResources()` 都会在构造时抛（父类构造器就是 stub），运行期无法验证。
     * 所以这里自带一份**签名一致**的 `android.content.res.Resources` 桩，与生成代码一起编译。
     *
     * 这验证的是：生成的 Java 能编译、魔数/密钥/keystream 与 [RawAssetCodec] 一致、
     * 命中解密且未命中透传。**它不验证 Android 真机行为**，那需要真机端到端。
     */
    @Test
    fun generatedRuntimeClassDecryptsEndToEnd() {
        val srcDir = createTempDir("rawassets-src")
        val outDir = createTempDir("rawassets-out")
        val pkg = "com.example.shell.fogassets"
        val pkgDir = File(srcDir, pkg.replace('.', '/')).apply { mkdirs() }
        val srcFile = File(pkgDir, "${RawAssetsSource.className()}.java")
        srcFile.writeText(RawAssetsSource.buildSource(pkg))

        // 与真实签名一致的桩：public InputStream openRawResource(int id) 与 TypedValue 两参形态
        val resourcesStub = File(srcDir, "android/content/res/Resources.java").apply { parentFile.mkdirs() }
        resourcesStub.writeText(
            """
            package android.content.res;
            public class Resources {
                public java.io.InputStream openRawResource(int id) {
                    throw new UnsupportedOperationException("stub");
                }
                public java.io.InputStream openRawResource(int id, android.util.TypedValue outValue) {
                    throw new UnsupportedOperationException("stub");
                }
            }
            """.trimIndent(),
        )
        val typedValueStub = File(srcDir, "android/util/TypedValue.java").apply { parentFile.mkdirs() }
        typedValueStub.writeText(
            """
            package android.util;
            public class TypedValue {
                public int type;
            }
            """.trimIndent(),
        )

        val encoded = RawAssetCodec.encrypt(plaintext, RawAssetCodec.keyFor(seed, path))
        val fakeResFile = File(srcDir, "fake/FakeResources.java").apply { parentFile.mkdirs() }
        fakeResFile.writeText(
            """
            package fake;
            import java.io.ByteArrayInputStream;
            import java.io.InputStream;
            public class FakeResources extends android.content.res.Resources {
                private final byte[] data;
                public FakeResources(byte[] data) { this.data = data; }
                @Override public InputStream openRawResource(int id) {
                    return new ByteArrayInputStream(data);
                }
                @Override public InputStream openRawResource(int id, android.util.TypedValue outValue) {
                    if (outValue != null) outValue.type = 3;
                    return new ByteArrayInputStream(data);
                }
            }
            """.trimIndent(),
        )

        assertTrue("生成代码必须能编译:\n$lastCompileErrors", compile(listOf(srcFile, resourcesStub, typedValueStub, fakeResFile), outDir))
        assertTrue("编译诊断应为空:\n$lastCompileErrors", lastCompileErrors.isBlank())

        val loader = java.net.URLClassLoader(arrayOf(outDir.toURI().toURL()), javaClass.classLoader)
        val resourcesCls = loader.loadClass("android.content.res.Resources")
        val rawAssets = loader.loadClass("$pkg.${RawAssetsSource.className()}")
        val fakeCls = loader.loadClass("fake.FakeResources")
        val openMethod = rawAssets.getMethod("open", resourcesCls, Integer.TYPE)
        val typedValueCls = loader.loadClass("android.util.TypedValue")
        val openTypedMethod = rawAssets.getMethod("open", resourcesCls, Integer.TYPE, typedValueCls)
        val fakeCtor = fakeCls.getConstructor(ByteArray::class.java)

        // ① 密文 → 解出原文
        val cipherRes = fakeCtor.newInstance(encoded as Any)
        val decrypted = openMethod.invoke(null, cipherRes, 42 as Any) as java.io.InputStream
        assertArrayEquals("运行期类必须解出原文", plaintext, decrypted.readBytes())

        // ② 明文 → 原样透传（不能被误当成密文）
        val plainRes = fakeCtor.newInstance(plaintext as Any)
        val passthrough = openMethod.invoke(null, plainRes, 43 as Any) as java.io.InputStream
        assertArrayEquals("明文必须原样透传", plaintext, passthrough.readBytes())

        // ③ 两参形态：framework 填充 TypedValue 后，返回的流仍必须解密。
        val typedCipherRes = fakeCtor.newInstance(encoded as Any)
        val typedValue = typedValueCls.getConstructor().newInstance()
        val typedStream = openTypedMethod.invoke(null, typedCipherRes, 44 as Any, typedValue) as java.io.InputStream
        assertArrayEquals("TypedValue 形态必须解出原文", plaintext, typedStream.readBytes())
        assertEquals("TypedValue 必须由 framework 填充", 3, typedValueCls.getField("type").getInt(typedValue))
    }

    private fun createTempDir(prefix: String): File =
        File.createTempFile(prefix, "").let { it.delete(); it.mkdirs(); it }

    private var lastCompileErrors: String = ""

    private fun compile(sources: List<File>, outDir: File): Boolean {
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler() ?: return false
        val diagnostics = javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>()
        val fileManager = compiler.getStandardFileManager(diagnostics, null, null)
        val units = fileManager.getJavaFileObjectsFromFiles(sources)
        val options = listOf("-d", outDir.absolutePath)
        val ok = compiler.getTask(null, fileManager, diagnostics, options, null, units).call()
        lastCompileErrors = diagnostics.diagnostics.joinToString("\n") { it.toString() }
        return ok
    }
}
