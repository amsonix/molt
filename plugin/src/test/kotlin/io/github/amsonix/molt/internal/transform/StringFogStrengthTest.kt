package io.github.amsonix.molt.internal.transform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URLClassLoader
import javax.tools.ToolProvider
import kotlin.io.path.createTempDirectory

/**
 * 字符串加密强度回归。
 *
 * 改造前：每明文 key 作为密文前 4 个 char 一起输出，`d()` 直接从密文取 key，
 * 因此**任意密文无需任何额外信息即可自解**（离线脚本即可批量还原全部明文）。
 *
 * 改造后：前 4 个 char 降级为 nonce（去重标识），真正密钥只在生成的 K 数组里。
 * 本测试的核心断言就是"只拿到密文，解不出来"。
 */
class StringFogStrengthTest {

    private val key = StringEncryptor.deriveKey(7)

    // P1：每类一份 key（KDF(主密钥, 类名)）。测试固定同一个类名。
    private val classType = "com/example/Probe"
    private val classKey = StringEncryptor.classKey(key, classType)
    private val classKeyHex = StringEncryptor.chachaKeyHex(classKey)

    /** 编译 buildFogSource 生成的类，返回 d(String) 的调用入口。 */
    private fun compileDecryptor(
        applicationId: String = "com.example.app",
        key: IntArray = this.key,
        seed: Int = 7,
        variants: Int = 1,
        keyType: String = classType,
    ): (String) -> String {
        val compiler = ToolProvider.getSystemJavaCompiler()
            ?: error("需要 JDK 编译器（测试必须在 JDK 而非 JRE 下运行）")
        val source = StringEncryptor.buildFogSource(applicationId, seed, variants)
        val className = StringEncryptor.fogClassName(seed)
        val packagePath = StringEncryptor.fogPackagePrefix(applicationId)
        val dir = createTempDirectory("fog-strength").toFile()
        try {
            val pkgDir = File(dir, packagePath.replace('.', '/')).apply { mkdirs() }
            val src = File(pkgDir, "$className.java").apply { writeText(source) }
            val rc = compiler.run(null, null, null, "-d", dir.absolutePath, src.absolutePath)
            check(rc == 0) { "Fog 源码编译失败: rc=$rc" }
            // 必须用指向输出目录的 URLClassLoader——系统 ClassLoader 看不到临时目录里的 class。
            // 不能 close()：返回的 lambda 之后还要 invoke，关闭会让类加载失效。
            // 测试进程结束即释放，临时目录由外层 finally 删除。
            val loader = URLClassLoader(arrayOf(dir.toURI().toURL()), javaClass.classLoader)
            val clazz = Class.forName("$packagePath.$className", true, loader)
            // 入口名按密文算，与生成端同一个函数——变体模式下不能写死 "d"。
            return { cipher ->
                val name = StringEncryptor.decryptMethodName(cipher, variants)
                clazz.getMethod(name, String::class.java, String::class.java)
                    .invoke(null, cipher, StringEncryptor.chachaKeyHex(StringEncryptor.classKey(key, keyType))) as String
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun encryptThenDecryptRestoresPlaintext() {
        val d = compileDecryptor()
        listOf(
            "molt-acceptance",
            "hello world",
            "https://example.com/path?q=1",
            "中文明文也要能还原",
            "a".repeat(200),
        ).forEach { plain ->
            assertEquals("round-trip failed: $plain", plain, d(StringEncryptor.encrypt(plain, classKey)))
        }
    }

    /**
     * 核心断言：**密文本身不含密钥，因此无法自解**。
     *
     * 用错误密钥生成的 d() 去解同一份密文，结果必须与原明文不同。
     * 改造前这里必然失败——key 就在密文前 4 个 char 里，换谁都解得出原文。
     */
    @Test
    fun cipherIsNotSelfDecryptable() {
        val plain = "molt-acceptance"
        val cipher = StringEncryptor.encrypt(plain, classKey)

        val wrongKey = StringEncryptor.deriveKey(999)
        val dWrong = compileDecryptor(key = wrongKey)
        assertFalse(
            "错误密钥不应解得原文——说明密钥仍随密文一起输出",
            plain == dWrong(cipher),
        )

        val correct = compileDecryptor()
        assertEquals("正确密钥应能还原", plain, correct(cipher))
    }

    /**
     * 流式扩散：密文里改一个字节，解出来的就不是原文了。
     *
     * 旧方案逐字节独立，改一位只错一位；新方案 `c[i] = p[i] ^ ks[i] ^ c[i-1]`，
     * 这一位之后全崩。
     */
    @Test
    fun tamperingOneCiphertextByteBreaksDecryption() {
        val d = compileDecryptor()
        val plain = "molt-acceptance-string-0123456789"
        val cipher = StringEncryptor.encrypt(plain, classKey)
        val chars = cipher.toCharArray()
        chars[6] = (chars[6].code xor 0x01).toChar()

        assertFalse("改一个密文字节不应还能解出原文", d(String(chars)) == plain)
    }

    /** 去重保留：相同明文 → 相同密文（这是用确定性 nonce 而非随机 IV 的原因）。 */
    @Test
    fun samePlaintextYieldsIdenticalCiphertext() {
        val plain = "dedup-me"
        assertEquals(
            "相同明文应产出相同密文以保留字符串池去重",
            StringEncryptor.encrypt(plain, classKey),
            StringEncryptor.encrypt(plain, classKey),
        )
    }

    @Test
    fun differentPlaintextYieldsDifferentCiphertext() {
        assertFalse(
            StringEncryptor.encrypt("alpha", classKey) == StringEncryptor.encrypt("bravo", classKey),
        )
    }

    /**
     * 生成的源码里没有任何密钥材料：主密钥不进 dex，Fog 只接受调用点传入的类 key。
     *
     * 改造前这里断言 A/B/C 三段；P0+P1 之后整体取消——类 key 是 KDF(主密钥, 类名)
     * 的派生值，以 32 位 hex 常量出现在调用点，Fog 类本身与密钥无关。
     */
    @Test
    fun generatedSourceDoesNotContainAnyKey() {
        val source = StringEncryptor.buildFogSource("com.example.app", 7)

        assertFalse("不应再内嵌 A/B/C 密钥数组", source.contains("private static final int[] A ="))
        assertFalse("不应有静态 KEY 字段", source.contains("private static final byte[] KEY ="))
        assertTrue("入口应接受调用点传入的类 key", source.contains("public static String d(String s, String kh)"))
        assertTrue("应把 hex key 展开", source.contains("private static byte[] key256(String kh)"))
        assertFalse("源码不应包含任何密钥 hex", source.contains(classKeyHex) || source.contains(StringEncryptor.chachaKeyHex(key)))
    }

    /**
     * 每类一份 key：KDF(主密钥, 类名)。拿到一个类的 key 推不出别的类，也推不出主密钥。
     */
    @Test
    fun perClassKeysAreCompartmentalized() {
        val otherKey = StringEncryptor.classKey(key, "com/example/Other")
        assertEquals(4, otherKey.size)
        assertFalse("不同类应得到不同 key", classKey.contentEquals(otherKey))
        assertFalse("派生 key 不应等于主密钥", classKeyHex == StringEncryptor.chachaKeyHex(key))

        // 同一个解密器（Fog）只按调用点传入的 key 解；换成别的类的 key 就解不出。
        val cipher = StringEncryptor.encrypt("per-class secret", classKey)
        assertEquals("同一类 key 应能解密", "per-class secret", compileDecryptor()(cipher))
        assertFalse(
            "别的类的 key 不应解出原文",
            "per-class secret" == compileDecryptor(keyType = "com/example/Other")(cipher),
        )

        // 同一明文在不同类里密文不同：跨类去重丢失（R4 测量过的代价）。
        assertFalse(
            "同一明文在不同类中应产出不同密文",
            StringEncryptor.encrypt("dedup-me", classKey) == StringEncryptor.encrypt("dedup-me", otherKey),
        )
    }

    /** per-site key：同一个类里不同站点用不同 key，确定性且不跨类复用。 */
    @Test
    fun perSiteKeysAreDistinctAndDeterministic() {
        val key0 = StringEncryptor.siteKey(classKey, 0)
        val key1 = StringEncryptor.siteKey(classKey, 1)
        assertFalse("不同站点应得到不同 key", key0.contentEquals(key1))
        assertTrue(
            "同一站点应得到同一 key",
            StringEncryptor.chachaKeyHex(key0) == StringEncryptor.chachaKeyHex(StringEncryptor.siteKey(classKey, 0)),
        )
        assertFalse(
            "站点 key 不应等于类 key",
            StringEncryptor.chachaKeyHex(key0) == StringEncryptor.chachaKeyHex(classKey),
        )
        assertFalse(
            "同一明文用不同站点 key 加密应得到不同密文",
            StringEncryptor.encrypt("per-site secret", key0) == StringEncryptor.encrypt("per-site secret", key1),
        )
    }

    /** seed 只影响 Fog 类名/入口命名，不再决定密钥。 */
    @Test
    fun seedOnlyAffectsFogClassNameNotKey() {
        val sourceA = StringEncryptor.buildFogSource("com.example.app", 7)
        val sourceB = StringEncryptor.buildFogSource("com.example.app", 8)
        assertFalse("不同 seed 应产出不同的 Fog 类名", sourceA == sourceB)

        val cipher = StringEncryptor.encrypt("molt-acceptance", classKey)
        assertEquals("molt-acceptance", compileDecryptor(seed = 7)(cipher))
        assertEquals("molt-acceptance", compileDecryptor(seed = 8)(cipher))
    }

    /**
     * 入口要真的分散开：hook 一个方法拿到的明文上限 = 最大那一档的占比。
     *
     * 用固定输入做确定性断言（不依赖随机），否则这条断言本身就是噪声。
     */
    @Test
    fun decryptVariantsDistributeAcrossEntries() {
        val variants = 4
        val counts = (0 until 400)
            .map { i -> StringEncryptor.decryptMethodName(StringEncryptor.encrypt("secret value $i", classKey), variants) }
            .groupingBy { it }
            .eachCount()

        assertEquals("四个入口都应被用到", variants, counts.size)
        val maxShare = counts.values.max() * 100 / 400
        assertTrue("最大占比 $maxShare% 超过 40%——入口分配没起到分散作用", maxShare <= 40)
        assertEquals("variants=1 时必须仍是单入口 d", "d",
            StringEncryptor.decryptMethodName(StringEncryptor.encrypt("secret value 0", classKey), 1))
    }

    /**
     * 轮换入口：生成端与调用端必须用同一个函数算方法名。
     *
     * 这是 variants>1 的唯一风险点——名字算错就是运行时 NoSuchMethodError，
     * 而且只会在跑起来之后才暴露。
     */
    @Test
    fun decryptVariantsShareTheSameNamingFunction() {
        val variants = 4
        val source = StringEncryptor.buildFogSource("com.example.app", 7, variants)
        // 四个入口都要被生成出来。
        (0 until variants).forEach { i ->
            assertTrue("应生成 d$i", source.contains("public static String d$i(String s, String kh)"))
        }

        // 每个密文算出的入口名，都必须真的存在于生成源码里。
        listOf("alpha", "molt-acceptance", "中文明文", "another_message").forEach { plain ->
            val cipher = StringEncryptor.encrypt(plain, classKey)
            val name = StringEncryptor.decryptMethodName(cipher, variants)
            assertTrue(
                "入口名 $name 必须存在于生成源码（密文=$plain）",
                source.contains("public static String $name(String s, String kh)"),
            )
        }

        // 编译后逐个入口验证解密正确——覆盖"名字对但方法体不认这个密文"的情况。
        val d = compileDecryptor(variants = variants)
        listOf("alpha", "molt-acceptance", "中文明文", "another_message").forEach { plain ->
            val cipher = StringEncryptor.encrypt(plain, classKey)
            assertEquals("入口轮换后仍应正确解密", plain, d(cipher))
        }
    }

    /** 默认 variants=1 仍生成单一 `d`，不改动旧行为。 */
    @Test
    fun defaultVariantCountKeepsSingleEntryPoint() {
        val source = StringEncryptor.buildFogSource("com.example.app", 7)
        assertTrue(source.contains("public static String d(String s, String kh)"))
        assertFalse("默认不应生成 d0", source.contains("public static String d0(String s, String kh)"))
    }

    /** 短于 4 的密文原样返回（与 d() 的边界保护对齐）。 */
    @Test
    fun shortCiphertextIsReturnedAsIs() {
        val d = compileDecryptor()
        assertEquals("abc", d("abc"))
        assertEquals("", d(""))
    }
}
