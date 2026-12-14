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
     * 把真实密钥拆成三段，使 dex 常量池里**没有**直接可用的 key。
     *
     * 还原式：`k[i] = Integer.rotateLeft(A[i] ^ B[i], C[i] & 31)`
     * 因此生成时先取 `rotateRight(k[i], r)` 作为 `A[i] ^ B[i]` 的目标值，再用随机掩码 `B[i]` 拆开。
     * 静态 dump 得到三条互不相关的数组，必须理解组合逻辑才能还原——抬高的是"机械复制"的门槛，
     * 不是密码学强度（PLAN-1.6 §6 已诚实标注）。
     */
    private fun splitKey(key: IntArray, seed: Int): Triple<IntArray, IntArray, ByteArray> {
        val random = SeedRandom.create(seed, "fog-mask")
        val a = IntArray(key.size)
        val b = IntArray(key.size)
        val c = ByteArray(key.size)
        for (i in key.indices) {
            val rotate = random.nextInt() and 31
            val mask = random.nextInt()
            val combined = Integer.rotateRight(key[i], rotate)
            a[i] = combined xor mask
            b[i] = mask
            c[i] = rotate.toByte()
        }
        return Triple(a, b, c)
    }

    /**
     * 解密入口名。**生成端与调用端必须用同一个函数**，否则会 NoSuchMethodError。
     *
     * 按密文的 hash 分配：相同明文→相同密文→相同入口，行为确定、可复现。
     */
    fun decryptMethodName(cipher: String, variants: Int): String =
        if (variants <= 1) "d" else "d" + ((cipher.hashCode() and 0x7fffffff) % variants)

    /** 密钥数组声明（所有解密入口共用一份）+ 由 K 导出的 32 字节 ChaCha20 key。 */
    private fun fogKeyArraysSource(key: IntArray, seed: Int): String {
        val (a, b, c) = splitKey(key, seed)
        return """
            private static final int[] A = {${a.joinToString()}};
            private static final int[] B = {${b.joinToString()}};
            private static final byte[] C = {${c.joinToString()}};
            private static final byte[] KEY = key256();

            private static byte[] key256() {
                int[] k = {
                    Integer.rotateLeft(A[0] ^ B[0], C[0] & 31),
                    Integer.rotateLeft(A[1] ^ B[1], C[1] & 31),
                    Integer.rotateLeft(A[2] ^ B[2], C[2] & 31),
                    Integer.rotateLeft(A[3] ^ B[3], C[3] & 31),
                };
                byte[] raw = new byte[16];
                for (int i = 0; i < 4; i++) {
                    raw[i * 4] = (byte) k[i];
                    raw[i * 4 + 1] = (byte) (k[i] >>> 8);
                    raw[i * 4 + 2] = (byte) (k[i] >>> 16);
                    raw[i * 4 + 3] = (byte) (k[i] >>> 24);
                }
                try {
                    return java.security.MessageDigest.getInstance("SHA-256").digest(raw);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        """.trimIndent()
    }

    /**
     * 一个解密入口的完整实现：ChaCha20 流 + 流式扩散。
     *
     * 每个入口带自己的 helper（`qr<后缀>` / `cb<后缀>` / `ks<后缀>`）——共用 helper 会让
     * "hook 一个入口只拿到 1/N" 失效：hook 共用 block 就能看到所有入口的密文流。
     *
     * 密文仍是 `[4-char nonce][chars]`，总长度不变：明文 char 拆成 2 字节，加密后再拼回 char。
     * 扩散：`c[i] = p[i] ^ ks[i] ^ c[i-1]`（c[-1]=0）——改一个密文字节，后面全崩。
     */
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

            public static String $methodName(String s) {
                if (s == null) return null;
                if (s.length() < 4) return s;
                int len = s.length() - 4;
                byte[] in = new byte[len * 2];
                for (int i = 0; i < len; i++) {
                    char c = s.charAt(4 + i);
                    in[i * 2] = (byte) c;
                    in[i * 2 + 1] = (byte) (c >>> 8);
                }
                byte[] stream = ks$suffix(KEY, s.charAt(0) & 0xFF, s.charAt(1) & 0xFF,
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
     * 生成解密类源码片段：数组 + KEY + N 个解密入口（每个入口自带 ChaCha20 helper）。
     */
    fun fogDecryptMethodSource(key: IntArray, seed: Int, variants: Int = 1): String {
        val names = if (variants <= 1) listOf("d") else (0 until variants).map { "d$it" }
        return buildString {
            appendLine(fogKeyArraysSource(key, seed))
            appendLine()
            names.forEachIndexed { index, name ->
                val suffix = if (variants <= 1) "" else index.toString()
                appendLine(fogDecryptMethodSource(name, suffix))
                appendLine()
            }
        }.trimEnd()
    }

    fun buildFogSource(applicationId: String, key: IntArray, seed: Int, variants: Int = 1): String = """
        package ${fogPackagePrefix(applicationId)};

        public final class ${fogClassName(seed)} {
${fogDecryptMethodSource(key, seed, variants)}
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
    private fun expandKey(key: IntArray): ByteArray {
        val raw = ByteArray(16)
        for (i in 0..3) {
            raw[i * 4] = (key[i] and 0xFF).toByte()
            raw[i * 4 + 1] = ((key[i] ushr 8) and 0xFF).toByte()
            raw[i * 4 + 2] = ((key[i] ushr 16) and 0xFF).toByte()
            raw[i * 4 + 3] = ((key[i] ushr 24) and 0xFF).toByte()
        }
        return java.security.MessageDigest.getInstance("SHA-256").digest(raw)
    }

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
     * 第三步（PLAN-1.6 §6.3）：ChaCha20 流 + 流式扩散 `c[i] = p[i] ^ ks[i] ^ c[i-1]`。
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

    /** classDef 为 DexRewriter 改写后的（lazy，类型已改名）；只对需加密的类做字符串替换。 */
    fun rewriteClassStrings(classDef: ClassDef, config: StringEncryptionConfig): ClassDef {
        val direct = classDef.directMethods.map { rewriteMethod(it, config) }
        val virtual = classDef.virtualMethods.map { rewriteMethod(it, config) }
        val withStrings = ImmutableClassDef(
            classDef.type,
            classDef.accessFlags,
            classDef.superclass,
            classDef.interfaces,
            classDef.sourceFile,
            classDef.annotations,
            classDef.staticFields,
            classDef.instanceFields,
            direct,
            virtual,
        )
        // `static final String` 的 ConstantValue 通道**不在这里**：它在 R8 之前的 class 层
        // （[StringEncryptVisitor.visitField]）处理——初值换密文 + `<clinit>` 还原。
        // 曾经在这里写过一份 dex 层实现，但这条路径在 12-09 迁到 class 层后就不再被调用
        // （PostR8ConfigFactory 传 null），单测全绿而产物完全没变化。一条通道只能有一个实现处。
        return withStrings
    }

    private fun rewriteMethod(method: Method, config: StringEncryptionConfig): Method {
        val implementation = method.implementation ?: return method
        val rewritten = rewriteImplementation(implementation, config) ?: return method
        return ImmutableMethod(
            method.definingClass,
            method.name,
            method.parameters,
            method.returnType,
            method.accessFlags,
            method.annotations,
            method.hiddenApiRestrictions,
            rewritten,
        )
    }

    private fun rewriteImplementation(
        implementation: MethodImplementation,
        config: StringEncryptionConfig,
    ): MethodImplementation? {
        // 用 dexlib2 builder 重写：构造时所有分支/switch/try/debug 偏移都已转为 Label 引用，
        // 插入指令后 getInstructions()/getTryBlocks() 触发 fixInstructions() 自动重算全部偏移。
        // 手工拼 Immutable 指令并同步平移偏移的方式（旧实现）会漏掉分支跳转目标，
        // 导致 "target dex pc 0xXX is not at instruction start" VerifyError。
        val mmi = MutableMethodImplementation(implementation)
        val fogMethod = ImmutableMethodReference(
            config.fogDescriptor,
            "d",
            listOf("Ljava/lang/String;"),
            "Ljava/lang/String;",
        )
        var changed = false
        val instructions = mmi.instructions
        for (index in instructions.indices.reversed()) {
            val instruction = instructions[index]
            if (instruction !is ReferenceInstruction || instruction.reference !is StringReference) continue
            val string = (instruction.reference as StringReference).string
            if (!shouldEncrypt(string, config)) continue
            val register = (instruction as OneRegisterInstruction).registerA
            mmi.replaceInstruction(
                index,
                BuilderInstruction31c(
                    Opcode.CONST_STRING_JUMBO,
                    register,
                    ImmutableStringReference(encrypt(string, config.key)),
                ),
            )
            // INVOKE_STATIC 35c 格式的寄存器只能编码 v0-v15（nibble）；
            // 原 const-string 寄存器可能 >= v16（16 位编码），此时必须用
            // invoke-static/range（3rc，short 寄存器），否则写入会报
            // "Invalid register: v16. Must be between v0 and v15"。
            if (register < 16) {
                mmi.addInstruction(
                    index + 1,
                    BuilderInstruction35c(Opcode.INVOKE_STATIC, 1, register, 0, 0, 0, 0, fogMethod),
                )
            } else {
                mmi.addInstruction(
                    index + 1,
                    BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, register, 1, fogMethod),
                )
            }
            mmi.addInstruction(index + 2, BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, register))
            changed = true
        }
        return if (changed) mmi else null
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
