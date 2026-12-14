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

    /** 密钥数组声明（所有解密入口共用一份）。 */
    private fun fogKeyArraysSource(key: IntArray, seed: Int): String {
        val (a, b, c) = splitKey(key, seed)
        return """
            private static final int[] A = {${a.joinToString()}};
            private static final int[] B = {${b.joinToString()}};
            private static final byte[] C = {${c.joinToString()}};
        """.trimIndent()
    }

    private fun fogDecryptMethodSource(methodName: String): String = """
            public static String $methodName(String s) {
                if (s == null) {
                    return null;
                }
                char[] chars = s.toCharArray();
                if (chars.length < 4) {
                    return s;
                }
                // 密钥在调用时才组合出来，常量池里没有直接可用的 key。
                int[] K = {
                    Integer.rotateLeft(A[0] ^ B[0], C[0] & 31),
                    Integer.rotateLeft(A[1] ^ B[1], C[1] & 31),
                    Integer.rotateLeft(A[2] ^ B[2], C[2] & 31),
                    Integer.rotateLeft(A[3] ^ B[3], C[3] & 31),
                };
                // 前 4 个 char 是 nonce（公开参数），不是密钥。
                int n0 = chars[0] & 0xFF;
                int n1 = chars[1] & 0xFF;
                int n2 = chars[2] & 0xFF;
                int n3 = chars[3] & 0xFF;
                int salt = (chars.length - 4) & 0xFF;
                // 位置项必须用明文索引 (i - 4)：encrypt 按明文位置派生。
                for (int i = 4; i < chars.length; i++) {
                    int p = i - 4;
                    int kb = (K[p & 3] >>> (((p >> 2) & 3) << 3)) & 0xFF;
                    int n = p % 4 == 0 ? n0 : p % 4 == 1 ? n1 : p % 4 == 2 ? n2 : n3;
                    chars[i] ^= (char) (kb ^ n ^ salt ^ (p & 0xFF));
                }
                return new String(chars, 4, chars.length - 4);
            }
    """.trimIndent()

    /**
     * 生成解密类源码片段：数组声明 + N 个解密入口。
     *
     * N=1 时只生成 `d`（与旧行为一致）；N>1 时生成 `d0..dN-1`，方法体相同、名字不同——
     * 这挡住的是"hook 一个方法 dump 全部明文"，不是静态分析。
     */
    fun fogDecryptMethodSource(key: IntArray, seed: Int, variants: Int = 1): String {
        val names = if (variants <= 1) listOf("d") else (0 until variants).map { "d$it" }
        return buildString {
            appendLine(fogKeyArraysSource(key, seed))
            appendLine()
            names.forEach { name ->
                appendLine(fogDecryptMethodSource(name))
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

    /**
     * 密文格式 `[4-char nonce][cipher]`，与 [fogDecryptMethodSource] 严格互逆。
     *
     * nonce 由 (seed 派生密钥, 明文 hash) 派生：相同明文 → 相同 nonce → 相同密文，
     * 因此保留 dex 字符串池去重。密钥本身**不出现在密文里**，只存在于生成的
     * `K` 数组，所以仅凭密文无法解密（改造前每明文 key 就是密文前 4 个 char）。
     */
    /**
     * [domain] 把**同一明文在不同通道**的密文分开：字段初值用 [CONSTANT_VALUE_DOMAIN]，
     * 指令流用空串（历史行为）。nonce 从密文前缀读回，解密方法与 domain 无关，所以不影响运行时。
     *
     * 为什么值得：内容寻址的密文让"同一明文 → 同一密文"，产物里看到密文也分不出它来自
     * 字段初值还是代码里的 LDC——就没法判断 R8 有没有把 ConstantValue 传播到读取点。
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
        val salt = plain.length and 0xFF
        val prefix = charArrayOf(n0.toChar(), n1.toChar(), n2.toChar(), n3.toChar())
        val chars = plain.toCharArray()
        for (i in chars.indices) {
            val kb = (key[i and 3] ushr (((i shr 2) and 3) shl 3)) and 0xFF
            val n = when (i and 3) {
                0 -> n0
                1 -> n1
                2 -> n2
                else -> n3
            }
            chars[i] = (chars[i].code xor kb xor n xor salt xor (i and 0xFF)).toChar()
        }
        return String(prefix) + String(chars)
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
