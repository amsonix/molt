package io.github.amsonix.molt.internal.transform

import io.github.amsonix.molt.internal.mapping.R8MappingAliasExpander
import io.github.amsonix.molt.internal.util.SeedRandom
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.builder.instruction.BuilderInstruction11x
import org.jf.dexlib2.builder.instruction.BuilderInstruction31c
import org.jf.dexlib2.builder.instruction.BuilderInstruction35c
import org.jf.dexlib2.builder.instruction.BuilderInstruction3rc
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.MethodImplementation
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.reference.StringReference
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import java.io.File

/**
 * post-R8 DEX 字符串加密配置。
 *
 * [encryptableR8Types]：R8 改名后属于工程包（projectPackagePrefixes）的类描述符集合，
 * 由 [StringEncryptConfigFactory] 按 R8 mapping 的 original 名计算。
 */
internal data class StringEncryptionConfig(
    val fogDescriptor: String,
    val key: IntArray,
    val encryptableR8Types: Set<String>,
    val projectPackagePrefixes: List<String>,
    val excludeClassPatterns: List<String>,
    val keepStrings: List<Regex>,
    val minLength: Int = 3,
    /**
     * 解密入口数量（DSL 默认 4，见 [io.github.amsonix.molt.StringEncryptExtension.decryptVariants]）。
     *
     * `1` = 单一 `d()`。大于 1 时生成 `d0..dN-1`，调用点按密文哈希分配：动态 hook 一个入口
     * 只能拿到该入口覆盖的明文。**分布不是严格的 1/N**——sample 实测（27 条去重明文 / 4 入口）
     * 最大一档占 40%；入口越多，单点上限越小，但小样本下会明显偏斜。
     *
     * 这里默认仍是 1：JAR 通道的 `JarStringFog` 按 1 编译，改默认值会让它引用不存在的方法。
     */
    val decryptVariants: Int = 1,
    /** 命中这些正则的字符串走 per-site key（默认空）。见 `StringEncryptExtension.perSitePatterns`。 */
    val perSitePatterns: List<String> = emptyList(),
)

/**
 * post-R8 DEX 字符串加密：将 const-string 替换为
 * `const-string-jumbo` + `invoke-static Fog.d` + `move-result-object`（复用同一寄存器）。
 * 与组件/View 改名共用同一趟 dexlib2 重建（见 [DexBinaryPatchWriter]）。
 */
internal object StringEncryptor {

    /** 字段初值通道的 nonce 域（见 [encrypt]）。 */
    const val CONSTANT_VALUE_DOMAIN = "cv"

    /** 类全名形态（反射/Intent 组件名等，不可加密）。 */
    private val CLASS_NAME = Regex("""^[A-Za-z_$][A-Za-z0-9_$]*(\.[A-Za-z_$][A-Za-z0-9_$]*)+$""")

    /** dex 描述符形态（`Lcom/x/y;`）。 */
    private val DESCRIPTOR = Regex("""^L[A-Za-z0-9_/$]+;$""")

    /** 纯标识符（枚举名、字段名、JSON key 等，保守跳过）。 */
    private val IDENTIFIER = Regex("""^[A-Za-z_$][A-Za-z0-9_$]*$""")

    /**
     * 字符串加密**主密钥**：32 位十六进制 = 16 字节（128-bit）→ 4 个 key 字。
     *
     * 不再从 seed 派生：`seed` 的默认值是 `applicationId.hashCode()`（公开），且只有 32 bit 熵，
     * A/B/C 的拆分因此只是障眼法。主密钥由 DSL `stringEncrypt.key` 提供；未提供时构建随机生成。
     * 字序与 [expandKey] 的写出顺序一致（每 4 字节小端打包）。
     */
    fun keyFromHex(hex: String): IntArray {
        val clean = hex.trim().lowercase()
        require(clean.length == 32 && clean.all { it in "0123456789abcdef" }) {
            "stringEncrypt.key 必须是 32 位十六进制（16 字节），当前长度=${clean.length}"
        }
        return IntArray(4) { i ->
            var word = 0
            for (j in 0 until 8) {
                word = (word shl 4) or Character.digit(clean[i * 8 + j], 16)
            }
            Integer.reverseBytes(word)
        }
    }

    /** [keyFromHex] 的逆运算：把 4 个 key 字写成 32 位十六进制。 */
    fun keyToHex(key: IntArray): String = buildString {
        for (w in key) {
            var v = w
            for (j in 0 until 4) {
                append("%02x".format(v and 0xFF))
                v = v ushr 8
            }
        }
    }

    /**
     * 类 key 展开后的 ChaCha20 key（SHA-256 → 32 字节）的 hex。
     *
     * 调用点直接传这个已展开的 key，Fog 每次解密不再做一次 SHA-256（P1 实测 2.6µs→7.8µs
     * 的回归来自每次调用重算摘要）。安全性不变：类 key 本来就在 dex 里。
     */
    fun chachaKeyHex(classKey: IntArray): String =
        expandKey(classKey).joinToString("") { "%02x".format(it) }

    /** 每次构建随机生成一个 128-bit 主密钥（未显式配置 `stringEncrypt.key` 时的默认）。 */
    fun randomKeyHex(): String {
        val bytes = ByteArray(16)
        java.security.SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun deriveKey(seed: Int): IntArray {
        val random = SeedRandom.create(seed, "string-fog")
        // 掩码 16 位：与 char 逐位 XOR 后 toChar 截断，否则高位污染导致不可逆。
        return IntArray(4) { random.nextInt() and 0xFFFF }
    }

    fun fogPackagePrefix(applicationId: String): String = "$applicationId.shell.fog"

    /** 解密类名由 seed 派生（每次构建不同）——防"grep 固定类名"的自动化提取。 */
    fun fogClassName(seed: Int): String {
        val random = SeedRandom.create(seed, "fog-class")
        val letters = "abcdefghijklmnopqrstuvwxyz"
        return buildString {
            append('F')
            repeat(3 + random.nextInt(3)) { append(letters[random.nextInt(letters.length)]) }
            append(random.nextInt(10))
        }
    }

    fun fogDescriptor(applicationId: String, seed: Int): String =
        "L${fogPackagePrefix(applicationId).replace('.', '/')}/${fogClassName(seed)};"

    /**
     * 解密方法体（唯一真相源）——Android 的 [buildFogSource] 与 JAR 通道的
     * JarStringFog 都复用它，避免两处 d() 逻辑漂移导致解密失配。
     * 与 [encrypt] 的密文格式严格对应：4-char 前缀 key + salt + 位置 XOR。
     */
    /**
     * 解密方法体（唯一真相源）——Android 的 [buildFogSource] 与 JAR 通道的
     * JarStringFog 都复用它，避免两处 d() 逻辑漂移导致解密失配。
     *
     * 密文格式 `[4-char nonce][cipher]`：**nonce 不是密钥**，只是每明文的去重标识；
     * 真正的密钥在 [key] 参数生成的 `K` 数组里（落在宿主 dex/jar 的常量池）。
     * 使相同明文产出相同密文（保留字符串池去重）的同时，让"只拿到密文"无法解密。
     */
    /**
     * 解密入口名。**生成端与调用端必须用同一个函数**，否则会 NoSuchMethodError。
     *
     * 按密文的 hash 分配：相同明文→相同密文→相同入口，行为确定、可复现。
     */
    fun decryptMethodName(cipher: String, variants: Int): String =
        if (variants <= 1) "d" else "d" + ((cipher.hashCode() and 0x7fffffff) % variants)

    /**
     * 每类一份独立的 key：KDF(主密钥, 类名) 的前 16 字节。
     *
     * 主密钥（[keyFromHex] / `stringEncrypt.key`）只在构建期存在——dex 里只有派生出来的
     * 各类 key（32 位十六进制常量）。拿到一个类的 key 推不出其它类，也推不出主密钥。
     */
    fun classKey(master: IntArray, classType: String): IntArray {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        md.update(keyBytes(master))
        md.update(classType.toByteArray(Charsets.UTF_8))
        return keyFromDigest(md.digest())
    }

    /**
     * 每**站点**一份 key：KDF(类 key, 站点序号)。同一明文的多次出现会各自加密成不同密文
     * （per-site 模式只给少数高价值串用，代价是这几条失去去重）。
     */
    fun siteKey(classKey: IntArray, site: Int): IntArray {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        md.update(keyBytes(classKey))
        md.update(("site:" + site).toByteArray(Charsets.UTF_8))
        return keyFromDigest(md.digest())
    }

    private fun keyFromDigest(digest: ByteArray): IntArray = IntArray(4) { i ->
        (digest[i * 4].toInt() and 0xFF) or
            ((digest[i * 4 + 1].toInt() and 0xFF) shl 8) or
            ((digest[i * 4 + 2].toInt() and 0xFF) shl 16) or
            ((digest[i * 4 + 3].toInt() and 0xFF) shl 24)
    }

    private fun keyBytes(key: IntArray): ByteArray {
        val raw = ByteArray(16)
        for (i in 0..3) {
            raw[i * 4] = (key[i] and 0xFF).toByte()
            raw[i * 4 + 1] = ((key[i] ushr 8) and 0xFF).toByte()
            raw[i * 4 + 2] = ((key[i] ushr 16) and 0xFF).toByte()
            raw[i * 4 + 3] = ((key[i] ushr 24) and 0xFF).toByte()
        }
        return raw
    }

    /** 生成类里的 `key256(String)`：把调用点传进来的 ChaCha20 key（64 位 hex = 32 字节）直接展开。 */
    private fun fogKeyHelperSource(): String = """
            private static int hexDigit(char c) {
                return c <= '9' ? c - '0' : ((c | 32) - 'a' + 10);
            }

            private static byte[] key256(String kh) {
                byte[] raw = new byte[32];
                for (int i = 0; i < 64; i += 2) {
                    raw[i / 2] = (byte) ((hexDigit(kh.charAt(i)) << 4) | hexDigit(kh.charAt(i + 1)));
                }
                return raw;
            }
    """.trimIndent()

    private fun fogDecryptMethodSource(methodName: String, suffix: String): String = """
            private static void qr$suffix(int[] x, int a, int b, int c, int d) {
                x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] ^ x[a], 16);
                x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] ^ x[c], 12);
                x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] ^ x[a], 8);
                x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] ^ x[c], 7);
            }

            private static int[] cb$suffix(int[] state) {
                int[] x = state.clone();
                for (int i = 0; i < 10; i++) {
                    qr$suffix(x, 0, 4, 8, 12); qr$suffix(x, 1, 5, 9, 13);
                    qr$suffix(x, 2, 6, 10, 14); qr$suffix(x, 3, 7, 11, 15);
                    qr$suffix(x, 0, 5, 10, 15); qr$suffix(x, 1, 6, 11, 12);
                    qr$suffix(x, 2, 7, 8, 13); qr$suffix(x, 3, 4, 9, 14);
                }
                for (int i = 0; i < 16; i++) x[i] += state[i];
                return x;
            }

            private static byte[] ks$suffix(byte[] key, int n0, int n1, int n2, int n3, int len) {
                int[] state = new int[16];
                state[0] = 0x61707865; state[1] = 0x3320646e;
                state[2] = 0x79622d32; state[3] = 0x6b206574;
                for (int i = 0; i < 8; i++) {
                    state[4 + i] = (key[i * 4] & 0xFF) | ((key[i * 4 + 1] & 0xFF) << 8)
                        | ((key[i * 4 + 2] & 0xFF) << 16) | ((key[i * 4 + 3] & 0xFF) << 24);
                }
                state[14] = n0 | (n1 << 8) | (n2 << 16) | (n3 << 24);
                byte[] out = new byte[len];
                long counter = 1L;
                int off = 0;
                while (off < len) {
                    state[12] = (int) counter;
                    state[13] = (int) (counter >>> 32);
                    int[] block = cb$suffix(state);
                    int n = Math.min(64, len - off);
                    for (int i = 0; i < n; i++) out[off + i] = (byte) (block[i / 4] >>> ((i % 4) * 8));
                    off += 64;
                    counter++;
                }
                return out;
            }

            public static String $methodName(String s, String kh) {
                if (s == null) return null;
                if (s.length() < 4) return s;
                int len = s.length() - 4;
                byte[] in = new byte[len * 2];
                for (int i = 0; i < len; i++) {
                    char c = s.charAt(4 + i);
                    in[i * 2] = (byte) c;
                    in[i * 2 + 1] = (byte) (c >>> 8);
                }
                byte[] stream = ks$suffix(key256(kh), s.charAt(0) & 0xFF, s.charAt(1) & 0xFF,
                        s.charAt(2) & 0xFF, s.charAt(3) & 0xFF, in.length);
                byte[] plain = new byte[in.length];
                int prev = 0;
                for (int i = 0; i < in.length; i++) {
                    int c = in[i] & 0xFF;
                    plain[i] = (byte) (c ^ (stream[i] & 0xFF) ^ prev);
                    prev = c;
                }
                char[] chars = new char[len];
                for (int i = 0; i < len; i++) {
                    chars[i] = (char) ((plain[i * 2] & 0xFF) | ((plain[i * 2 + 1] & 0xFF) << 8));
                }
                return new String(chars);
            }
    """.trimIndent()

    /**
     * 生成解密类源码片段：`key256` 帮助方法 + N 个解密入口（每个入口自带 ChaCha20 helper）。
     * 类里**没有**主密钥：每次调用由调用点传入该类的 key（hex），入口签名 `(String, String)`。
     */
    fun fogDecryptMethodSource(variants: Int = 1): String {
        val names = if (variants <= 1) listOf("d") else (0 until variants).map { "d$it" }
        return buildString {
            appendLine(fogKeyHelperSource())
            appendLine()
            names.forEachIndexed { index, name ->
                val suffix = if (variants <= 1) "" else index.toString()
                appendLine(fogDecryptMethodSource(name, suffix))
                appendLine()
            }
        }.trimEnd()
    }

    fun buildFogSource(applicationId: String, seed: Int, variants: Int = 1): String = """
        package ${fogPackagePrefix(applicationId)};

        public final class ${fogClassName(seed)} {
${fogDecryptMethodSource(variants)}
        }
    """.trimIndent()

    /** ChaCha20 quarter round（与生成端 Java 逐位一致）。 */
    private fun qr(x: IntArray, a: Int, b: Int, c: Int, d: Int) {
        x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] xor x[a], 16)
        x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] xor x[c], 12)
        x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] xor x[a], 8)
        x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] xor x[c], 7)
    }

    private fun chachaBlock(state: IntArray): IntArray {
        val x = state.copyOf()
        repeat(10) {
            qr(x, 0, 4, 8, 12); qr(x, 1, 5, 9, 13); qr(x, 2, 6, 10, 14); qr(x, 3, 7, 11, 15)
            qr(x, 0, 5, 10, 15); qr(x, 1, 6, 11, 12); qr(x, 2, 7, 8, 13); qr(x, 3, 4, 9, 14)
        }
        for (i in 0 until 16) x[i] += state[i]
        return x
    }

    /** 32 字节密钥：K（4 个 16-bit）→ 16 字节 → SHA-256。生成端 Java 用同一算式。 */
    private fun expandKey(key: IntArray): ByteArray =
        java.security.MessageDigest.getInstance("SHA-256").digest(keyBytes(key))

    private fun chachaKeystream(
        key32: ByteArray,
        n0: Int,
        n1: Int,
        n2: Int,
        n3: Int,
        length: Int,
    ): ByteArray {
        val state = IntArray(16)
        state[0] = 0x61707865; state[1] = 0x3320646e
        state[2] = 0x79622d32; state[3] = 0x6b206574
        for (i in 0 until 8) {
            state[4 + i] = (key32[i * 4].toInt() and 0xFF) or
                ((key32[i * 4 + 1].toInt() and 0xFF) shl 8) or
                ((key32[i * 4 + 2].toInt() and 0xFF) shl 16) or
                ((key32[i * 4 + 3].toInt() and 0xFF) shl 24)
        }
        state[14] = n0 or (n1 shl 8) or (n2 shl 16) or (n3 shl 24)
        val out = ByteArray(length)
        var counter = 1L
        var off = 0
        while (off < length) {
            state[12] = counter.toInt()
            state[13] = (counter ushr 32).toInt()
            val block = chachaBlock(state)
            val n = minOf(64, length - off)
            for (i in 0 until n) {
                out[off + i] = (block[i / 4] ushr ((i % 4) * 8)).toByte()
            }
            off += 64
            counter++
        }
        return out
    }

    /**
     * 密文格式 `[4-char nonce][密文 char]`，与 [fogDecryptMethodSource] 严格互逆。
     *
     * 第三步（docs/releases/1.6.0.zh-CN.md）：ChaCha20 流 + 流式扩散 `c[i] = p[i] ^ ks[i] ^ c[i-1]`。
     * - 已知一对明密文不再能"同长度照抄"——keystream 由 key+nonce 生成，不随明文走；
     * - 改任一密文字节，后面全崩（扩散），不再逐字节独立。
     *
     * nonce 仍由 (seed 派生密钥, 明文 hash, [domain]) 派生，所以相同明文 → 相同密文，
     * dex 字符串池去重保留。
     */
    fun encrypt(plain: String, key: IntArray, domain: String = ""): String {
        val perStringRandom = SeedRandom.create(
            key[0] xor key[1] xor key[2] xor key[3],
            "fog-nonce-${domain}-${plain.hashCode()}",
        )
        val n0 = perStringRandom.nextInt() and 0xFF
        val n1 = perStringRandom.nextInt() and 0xFF
        val n2 = perStringRandom.nextInt() and 0xFF
        val n3 = perStringRandom.nextInt() and 0xFF
        // UTF-16 code unit -> 2 字节（小端），加密后拼回 char：总长度不变。
        val bytes = ByteArray(plain.length * 2)
        for (i in plain.indices) {
            val c = plain[i].code
            bytes[i * 2] = (c and 0xFF).toByte()
            bytes[i * 2 + 1] = (c ushr 8).toByte()
        }
        val stream = chachaKeystream(expandKey(key), n0, n1, n2, n3, bytes.size)
        val out = ByteArray(bytes.size)
        var prev = 0
        for (i in bytes.indices) {
            val c = (bytes[i].toInt() and 0xFF) xor (stream[i].toInt() and 0xFF) xor prev
            out[i] = c.toByte()
            prev = c
        }
        val chars = CharArray(plain.length)
        for (i in plain.indices) {
            chars[i] = ((out[i * 2].toInt() and 0xFF) or ((out[i * 2 + 1].toInt() and 0xFF) shl 8)).toChar()
        }
        val prefix = charArrayOf(n0.toChar(), n1.toChar(), n2.toChar(), n3.toChar())
        return String(prefix) + String(chars)
    }

    /**
     * 参考解密（与生成端 Java 逐位一致）：测试与对称性校验用。
     * 运行时真正的解密在生成的 Fog 类里，并不依赖这段代码。
     */
    fun decrypt(cipher: String, key: IntArray): String {
        if (cipher.length < 4) return cipher
        val len = cipher.length - 4
        val bytes = ByteArray(len * 2)
        for (i in 0 until len) {
            val c = cipher[4 + i].code
            bytes[i * 2] = (c and 0xFF).toByte()
            bytes[i * 2 + 1] = (c ushr 8).toByte()
        }
        val stream = chachaKeystream(
            expandKey(key),
            cipher[0].code and 0xFF,
            cipher[1].code and 0xFF,
            cipher[2].code and 0xFF,
            cipher[3].code and 0xFF,
            bytes.size,
        )
        val out = ByteArray(bytes.size)
        var prev = 0
        for (i in bytes.indices) {
            val c = bytes[i].toInt() and 0xFF
            out[i] = (c xor (stream[i].toInt() and 0xFF) xor prev).toByte()
            prev = c
        }
        val chars = CharArray(len)
        for (i in 0 until len) {
            chars[i] = ((out[i * 2].toInt() and 0xFF) or ((out[i * 2 + 1].toInt() and 0xFF) shl 8)).toChar()
        }
        return String(chars)
    }

    fun shouldEncrypt(string: String, config: StringEncryptionConfig): Boolean {
        // 插件自己生成的固定字面量（媒体扩展名表、junk 文案、FogAssets 错误文案）不加密：
        // 没有保密收益，只会污染残留指标、给生成类的 <clinit> 加几十次解密。
        if (GeneratedLiterals.contains(string)) return false
        if (string.isEmpty() || string.length < config.minLength) return false
        if (config.keepStrings.any { it.containsMatchIn(string) }) return false
        if (CLASS_NAME.matches(string) || DESCRIPTOR.matches(string)) return false
        if (string.contains('/')) return false
        if (IDENTIFIER.matches(string)) return false
        return true
    }

    /** 类是否参与加密：R8 改名后属工程包（[encryptableR8Types]），或未被 R8 改名且仍带工程包前缀（keep 类）。 */
    fun shouldEncryptClass(classType: String, config: StringEncryptionConfig): Boolean {
        if (config.encryptableR8Types.contains(classType)) return true
        val dotName = classType.removePrefix("L").removeSuffix(";").replace('/', '.')
        for (prefix in config.projectPackagePrefixes) {
            if (!dotName.startsWith(prefix)) continue
            return !excluded(dotName, config.excludeClassPatterns)
        }
        return false
    }

    private fun excluded(dotName: String, patterns: List<String>): Boolean =
        patterns.any { pattern ->
            pattern.replace(".", "\\.").replace("*", ".*").toRegex().containsMatchIn(dotName)
        }
}

/** 由 R8 mapping 计算工程包下 R8 改名类的描述符集合（original 名匹配 prefix 且未被 exclude）。 */
internal object StringEncryptConfigFactory {

    fun buildEncryptableR8Types(
        r8MappingFile: File?,
        projectPackagePrefixes: List<String>,
        excludeClassPatterns: List<String>,
    ): Set<String> {
        if (r8MappingFile == null || !r8MappingFile.isFile) return emptySet()
        val result = linkedSetOf<String>()
        R8MappingAliasExpander.parseClassMappings(r8MappingFile).forEach { (original, r8Name) ->
            if (original.isBlank() || original == r8Name) return@forEach
            if (projectPackagePrefixes.none { original.startsWith(it) }) return@forEach
            if (excluded(original, excludeClassPatterns)) return@forEach
            result += "L${r8Name.replace('.', '/')};"
        }
        return result
    }

    private fun excluded(dotName: String, patterns: List<String>): Boolean =
        patterns.any { pattern ->
            pattern.replace(".", "\\.").replace("*", ".*").toRegex().containsMatchIn(dotName)
        }
}
