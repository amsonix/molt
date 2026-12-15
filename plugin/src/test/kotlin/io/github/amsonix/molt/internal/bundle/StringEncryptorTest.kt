package io.github.amsonix.molt.internal.bundle
import io.github.amsonix.molt.internal.transform.StringEncryptionConfig
import io.github.amsonix.molt.internal.transform.StringEncryptor


import io.github.amsonix.molt.internal.rename.RenameMapping
import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableExceptionHandler
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.ImmutableTryBlock
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction31c
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.iface.reference.StringReference
import org.jf.dexlib2.writer.io.MemoryDataStore
import org.jf.dexlib2.writer.pool.DexPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class StringEncryptorTest {

    private val config = StringEncryptionConfig(
        fogDescriptor = "Lcom/example/app/shell/fog/Fog;",
        key = intArrayOf(1, 2, 3, 4),
        encryptableR8Types = setOf("Lcom/example/app/renamed/a;"),
        projectPackagePrefixes = listOf("com.example.app."),
        excludeClassPatterns = listOf("*.debug.*"),
        keepStrings = listOf(Regex("""^KEEP_""")),
    )

    /**
     * 插件自己生成的固定字面量不加密。
     *
     * 它们没有保密收益，却会污染残留指标（sample 上 39 条残留全是这些）并给生成类的
     * `<clinit>` 加几十次解密。媒体扩展名大小写都跳过。
     */
    @Test
    fun generatedLiteralsAreNotEncrypted() {
        assertFalse(StringEncryptor.shouldEncrypt(".jpg", config))
        assertFalse(StringEncryptor.shouldEncrypt(".JPG", config))
        assertFalse(StringEncryptor.shouldEncrypt("Time travelling, woo hoo!", config))
        assertFalse(StringEncryptor.shouldEncrypt("FogAssets not initialized", config))
        assertTrue("业务字符串仍应加密", StringEncryptor.shouldEncrypt("user token 12345", config))
    }

    @Test
    fun encrypt_fogDecrypt_roundTrip_andDeduplicating_andPerPlaintextKey() {
        val plain = "user_token_12345"
        val cipher = StringEncryptor.encrypt(plain, config.key)
        assertFalse("cipher must differ from plaintext", cipher == plain)
        assertEquals("fogDecrypt must restore plaintext", plain, fogDecrypt(cipher))

        assertEquals(
            "identical plaintext must produce identical ciphertext (string pool dedup)",
            StringEncryptor.encrypt(plain, config.key),
            StringEncryptor.encrypt(plain, config.key),
        )

        // 每明文独立 nonce：不同明文 -> 密文前缀不同（避免 keystream 跨字符串复用）。
        val other = StringEncryptor.encrypt("another_message", config.key)
        assertTrue(
            "different plaintexts must embed different nonces",
            cipher.take(4) != other.take(4),
        )
    }

    /** 第三步：ChaCha20 + 流式扩散；每个入口自带 helper（共用会让"hook 一个入口"失效）。 */
    @Test
    fun buildFogSource_usesChaCha20WithPerVariantHelpers() {
        val key = intArrayOf(0x1234, 0x5678, 0x9ABC, 0xDEF0)
        val source = StringEncryptor.buildFogSource("com.example.app", 42, variants = 4)
        assertTrue("应生成 ChaCha20 常量", source.contains("0x61707865"))
        assertTrue("每个入口要有自己的 ChaCha helper", source.contains("cb0") && source.contains("cb1"))
        assertTrue(source.contains("public static String d0(String s, String kh)"))
    }

    /** 镜像 Fog.d：前 4 个 char 是 nonce，密钥取 config.key（与 encrypt 对称）。 */
    private val KEY = config.key

    private fun fogDecrypt(cipher: String, key: IntArray = KEY): String =
        StringEncryptor.decrypt(cipher, key)

    @Test
    fun shouldEncrypt_skipsClassNamesDescriptorsIdentifiersPathsAndKeepList() {
        val encryptable = "visit vip page"
        assertTrue(StringEncryptor.shouldEncrypt(encryptable, config))

        assertFalse(StringEncryptor.shouldEncrypt("com.example.app.MainActivity", config))
        assertFalse(StringEncryptor.shouldEncrypt("Lcom/example/app/MainActivity;", config))
        assertFalse(StringEncryptor.shouldEncrypt("userId", config))
        assertFalse(StringEncryptor.shouldEncrypt("/data/data/com.example.app/cache", config))
        assertFalse(StringEncryptor.shouldEncrypt("KEEP_REFERENCE_TARGET", config))
        assertFalse(StringEncryptor.shouldEncrypt("ab", config))
        assertFalse(StringEncryptor.shouldEncrypt("", config))
    }

    @Test
    fun shouldEncryptClass_matchesKeptPrefixAndR8MappedTypes_butHonorsExcludes() {
        assertTrue("kept class under prefix must encrypt", StringEncryptor.shouldEncryptClass("Lcom/example/app/Main;", config))
        assertTrue("R8-mapped project type must encrypt", StringEncryptor.shouldEncryptClass("Lcom/example/app/renamed/a;", config))
        assertFalse("debug class must be excluded", StringEncryptor.shouldEncryptClass("Lcom/example/app/debug/Tools;", config))
        assertFalse("library class outside prefix must not encrypt", StringEncryptor.shouldEncryptClass("Lcom/other/lib/Thing;", config))
    }

}
