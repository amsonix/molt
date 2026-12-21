package io.github.amsonix.molt.internal.transform

import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Type
import org.objectweb.asm.Opcodes.ACC_ABSTRACT
import org.objectweb.asm.Opcodes.ACC_FINAL
import org.objectweb.asm.Opcodes.ACC_NATIVE
import org.objectweb.asm.Opcodes.ACC_PRIVATE
import org.objectweb.asm.Opcodes.ACC_SYNTHETIC
import org.objectweb.asm.Opcodes.ACC_STATIC
import org.objectweb.asm.Opcodes.ASM9
import org.objectweb.asm.Opcodes.INVOKESTATIC
import org.objectweb.asm.Opcodes.PUTSTATIC
import org.objectweb.asm.Opcodes.RETURN
import org.objectweb.asm.Opcodes.INVOKEVIRTUAL
import org.objectweb.asm.Opcodes.NOP
import org.objectweb.asm.Opcodes.POP
import org.objectweb.asm.Opcodes.POP2
import org.objectweb.asm.Opcodes.DUP2_X1
import org.objectweb.asm.Opcodes.SWAP
import org.objectweb.asm.Opcodes.ARETURN
import org.objectweb.asm.Opcodes.DUP
import org.objectweb.asm.Opcodes.ILOAD
import org.objectweb.asm.Opcodes.INVOKESPECIAL
import org.objectweb.asm.Opcodes.NEW

/**
 * class 文件层的字符串加密：LDC(String) -> LDC(cipher) + INVOKESTATIC Fog.d。
 * 复用 DEX 通道的密钥派生、判定规则与密文格式，运行时同样由生成的 Fog 类解密。
 */
internal class StringEncryptVisitor(
    delegate: ClassVisitor,
    config: StringEncryptionConfig,
    fogDescriptor: String,
    enabledForClass: Boolean,
) : ClassVisitor(ASM9, delegate) {

    private val masterKey = config.key
    private val decryptVariants = config.decryptVariants

    /** 本类专属 key：KDF(主密钥, 类名)。主密钥不进 dex，dex 里只有这个派生值（以 hex 常量出现在调用点）。 */
    private var classKey: IntArray = config.key
    private var classKeyHex: String = ""

    /** per-site 正则（匹配的字符串按站点用独立 key）。 */
    private val perSiteRegexes = config.perSitePatterns.map(::Regex)

    /** 本类已加密站点计数（给 per-site key 的站点序号用，确定但不跨类共享）。 */
    private var siteIndex = 0

    /** 走 per-site key 的加密次数（日志/测试用）。 */
    var perSiteEncryptions = 0
        private set

    private data class ConstantTarget(val cipher: String, val keyHex: String)

    /**
     * 本类里**实际被加密**的明文。供"明文泄露自检"使用：门禁必须比对真正的选择集，
     * 而不是拿 [StringEncryptor.shouldEncrypt] 重新算一遍——那样既会命中密文
     * （密文同样满足规则），又会漏掉被"纯标识符"规则排除的明文。
     */
    val encryptedPlaintexts = linkedSetOf<String>()

    /**
     * 其中走 **ConstantValue 通道**（`static final String` 字段初值）的那部分。
     *
     * 门禁必须单独认这一类：它们的明文如果还在产物里，说明**这条通道本身没生效**
     * （实现写在死层、被过滤、R8 又把它变回常量……），而不是"某个依赖库里也有同样的
     * 字符串"这种覆盖率问题。两类混在一起报，真问题就会被噪音埋掉。
     */
    val encryptedConstants = linkedSetOf<String>()

    /**
     * 每个明文被加密的**次数**（LDC 站点 + 字段初值）。
     *
     * R4 问的是"放弃字符串池去重要多付多少体积"：同明文每多出现一次，随机化后就会多一个
     * 字符串池条目。这个表就是那份分母。
     */
    val plaintextCounts = linkedMapOf<String, Int>()

    /**
     * 各解密入口的调用点计数（d0=12, d1=15, …）。
     *
     * 这是"hook 一个方法能拿到多少明文"的**直方图**：最大那一档占总数的比例，
     * 就是单点 hook 的上限。改 `decryptVariants` 的默认值时要看它，而不是凭感觉。
     */
    val decryptCallsByEntry = linkedMapOf<String, Int>()

    /** 每个入口覆盖的**去重明文**（判断"hook 一个入口能拿到多少明文"要用这个，不是调用点数量）。 */
    val plaintextsByEntry = linkedMapOf<String, MutableSet<String>>()

    /**
     * 上面那些明文的密文。
     *
     * 用途是产物侧的一条断言：密文只该出现在**字段初值**和 `<clinit>` 的还原调用里。
     * 如果它也出现在别的指令流位置，说明 R8 把 ConstantValue 传播到了读取点——
     * 运行时读到的会是密文，而不是明文。
     */
    val encryptedConstantCiphers = linkedSetOf<String>()
    private val keepStrings = config.keepStrings
    private val fogOwner = fogDescriptor.removePrefix("L").removeSuffix(";")
    private val enabled = enabledForClass
    private val filterConfig = StringEncryptionConfig(
        fogDescriptor = fogDescriptor,
        key = config.key,
        encryptableR8Types = config.encryptableR8Types,
        projectPackagePrefixes = config.projectPackagePrefixes,
        excludeClassPatterns = config.excludeClassPatterns,
        keepStrings = config.keepStrings,
        decryptVariants = config.decryptVariants,
        perSitePatterns = config.perSitePatterns,
    )

    /**
     * `static final String` 的 ConstantValue 通道：字段名 -> 密文。
     *
     * 这类字段的初值存在 class 文件的 `ConstantValue` 属性里（R8 之后是 dex 的
     * `static_values`），**不在任何方法体中**，所以下面的 LDC 扫描碰不到它——
     * 这正是 D4 曾经漏掉的那条通道。
     *
     * class 文件里字段先于方法出现，所以填完这个表之后 `visitMethod("<clinit>")`
     * 才会被调用，还原代码可以安全地依赖它已就绪。
     */
    private val constantTargets = LinkedHashMap<String, ConstantTarget>()
    private var clinitVisited = false
    private var ownerInternalName: String? = null

    private val methodNames = HashSet<String>()
    private var concatHelperSerial = 0
    private val concatPlans = ArrayList<ConcatPlan>()

    private sealed interface ConcatPart {
        data class Arg(val index: Int) : ConcatPart
        data class Literal(
            val value: String,
            val cipher: String? = null,
            val keyHex: String? = null,
            val entry: String? = null,
        ) : ConcatPart
    }

    private data class ConcatPlan(
        val helperName: String,
        val descriptor: String,
        val parts: List<ConcatPart>,
    )

    override fun visit(
        version: Int,
        access: Int,
        name: String,
        signature: String?,
        superName: String?,
        interfaces: Array<out String>?,
    ) {
        // <clinit> 里的 PUTSTATIC 需要本类名。
        ownerInternalName = name
        classKey = StringEncryptor.classKey(masterKey, name)
        classKeyHex = StringEncryptor.chachaKeyHex(classKey)
        super.visit(version, access, name, signature, superName, interfaces)
    }

    override fun visitField(
        access: Int,
        name: String?,
        descriptor: String?,
        signature: String?,
        value: Any?,
    ): FieldVisitor? {
        val fieldName = name ?: return super.visitField(access, name, descriptor, signature, value)
        if (enabled
            && value is String
            && descriptor == "Ljava/lang/String;"
            && access and ACC_STATIC != 0
            && access and ACC_FINAL != 0
            && StringEncryptor.shouldEncrypt(value, filterConfig)
        ) {
            // 用独立 nonce 域：产物里"这个密文只可能来自字段初值"，传播检测才成立。
            val (key, keyHex) = nextKey(value)
            val cipher = StringEncryptor.encrypt(value, key, StringEncryptor.CONSTANT_VALUE_DOMAIN)
            encryptedPlaintexts += value
            plaintextCounts.merge(value, 1, Int::plus)
            encryptedConstants += value
            encryptedConstantCiphers += cipher
            constantTargets[fieldName] = ConstantTarget(cipher, keyHex)
            // 初值换密文：产物里只剩密文，运行时由 <clinit> 还原。
            return super.visitField(access, fieldName, descriptor, signature, cipher)
        }
        return super.visitField(access, fieldName, descriptor, signature, value)
    }

    override fun visitMethod(
        access: Int,
        name: String?,
        descriptor: String?,
        signature: String?,
        exceptions: Array<out String?>?,
    ): MethodVisitor? {
        name?.let { methodNames += it }
        val mv = super.visitMethod(access, name, descriptor, signature, exceptions) ?: return null
        if (name == "<clinit>") clinitVisited = true
        if (!enabled || access and (ACC_ABSTRACT or ACC_NATIVE) != 0) return mv
        val isClinit = name == "<clinit>"
        return object : MethodVisitor(ASM9, mv) {
            override fun visitLdcInsn(value: Any?) {
                if (value is String && StringEncryptor.shouldEncrypt(value, filterConfig)) {
                    val (key, keyHex) = nextKey(value)
                    val cipher = StringEncryptor.encrypt(value, key)
                    encryptedPlaintexts += value
                    plaintextCounts.merge(value, 1, Int::plus)
                    super.visitLdcInsn(cipher)
                    // 入口名必须与生成端用同一函数算，否则运行时 NoSuchMethodError。
                    val entry = StringEncryptor.decryptMethodName(cipher, decryptVariants)
                    decryptCallsByEntry.merge(entry, 1, Int::plus)
                    plaintextsByEntry.getOrPut(entry) { linkedSetOf() } += cipher
                    // 第二个参数是本类 key 或 per-site key（hex）。主密钥不在 dex 里。
                    super.visitLdcInsn(keyHex)
                    super.visitMethodInsn(
                        INVOKESTATIC,
                        fogOwner,
                        entry,
                        "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                        false,
                    )
                } else {
                    super.visitLdcInsn(value)
                }
            }

            override fun visitInvokeDynamicInsn(
                name: String?,
                descriptor: String?,
                bootstrapMethodHandle: Handle?,
                vararg bootstrapMethodArguments: Any?,
            ) {
                val owner = ownerInternalName
                if (owner != null) {
                    val helper = tryRewriteStringConcat(name, descriptor, bootstrapMethodHandle, bootstrapMethodArguments)
                    if (helper != null) {
                        super.visitMethodInsn(INVOKESTATIC, owner, helper, descriptor!!, false)
                        return
                    }
                }
                super.visitInvokeDynamicInsn(
                    name, descriptor, bootstrapMethodHandle, *bootstrapMethodArguments,
                )
            }

            override fun visitInsn(opcode: Int) {
                // 初值还原必须在 <clinit> 返回之前完成。有多个 return 出口时每个都插：
                // putstatic 到本类的 static final 字段在 <clinit> 内合法且可重复，代价可忽略。
                if (isClinit && opcode == RETURN) emitConstantRestores(mv)
                super.visitInsn(opcode)
            }
        }
    }

    override fun visitEnd() {
        // 类没有 <clinit> 时要新建一个——否则字段值停在密文上，语义直接错。
        if (enabled && !clinitVisited && constantTargets.isNotEmpty()) {
            val mv = super.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null)
            mv.visitCode()
            emitConstantRestores(mv)
            mv.visitInsn(RETURN)
            mv.visitMaxs(0, 0)
            mv.visitEnd()
        }
        if (enabled && concatPlans.isNotEmpty()) emitConcatHelpers()
        super.visitEnd()
    }

    /**
     * Java 17 / Kotlin 的字符串拼接会编译成 invokedynamic(StringConcatFactory)。字面量此时不是
     * LDC 指令，而是 bootstrap method 的 recipe 参数；只扫描 LDC 会漏掉它们，R8/D8 把它们降级后
     * 又以明文出现在 project 类里。这里把每个 invokedynamic 替换成同描述符的私有静态 helper：
     * helper 用 StringBuilder 重建拼接，字面量走正常 LDC 加密路径，原 recipe 不再进入产物。
     */
    private fun tryRewriteStringConcat(
        name: String?,
        descriptor: String?,
        handle: Handle?,
        arguments: Array<out Any?>,
    ): String? {
        if (handle == null || handle.owner != "java/lang/invoke/StringConcatFactory") return null
        if (name != "makeConcatWithConstants" || descriptor == null) return null
        if (Type.getReturnType(descriptor).descriptor != "Ljava/lang/String;") return null
        val argTypes = Type.getArgumentTypes(descriptor)
        if (argTypes.any { appendDescriptor(it) == null }) return null
        val recipe = arguments.firstOrNull() as? String ?: return null
        val parts = parseConcatRecipe(recipe, arguments, argTypes.size) ?: return null
        if (parts.none { it is ConcatPart.Literal && StringEncryptor.shouldEncrypt(it.value, filterConfig) }) {
            return null
        }
        val encryptedParts = parts.map { part ->
            if (part is ConcatPart.Literal && StringEncryptor.shouldEncrypt(part.value, filterConfig)) {
                val (key, keyHex) = nextKey(part.value)
                val cipher = StringEncryptor.encrypt(part.value, key)
                encryptedPlaintexts += part.value
                plaintextCounts.merge(part.value, 1, Int::plus)
                val entry = registerDecryptEntry(cipher)
                part.copy(cipher = cipher, keyHex = keyHex, entry = entry)
            } else {
                part
            }
        }
        val helperName = nextConcatHelperName()
        concatPlans += ConcatPlan(helperName, descriptor, encryptedParts)
        return helperName
    }

    private fun parseConcatRecipe(
        recipe: String,
        arguments: Array<out Any?>,
        expectedArgs: Int,
    ): List<ConcatPart>? {
        val parts = ArrayList<ConcatPart>()
        val literal = StringBuilder()
        fun flush() {
            if (literal.isNotEmpty()) {
                parts += ConcatPart.Literal(literal.toString())
                literal.setLength(0)
            }
        }
        var argIndex = 0
        var constantIndex = 1
        for (ch in recipe) {
            when (ch) {
                '\u0001' -> {
                    flush()
                    if (argIndex >= expectedArgs) return null
                    parts += ConcatPart.Arg(argIndex++)
                }
                '\u0002' -> {
                    flush()
                    val constant = arguments.getOrNull(constantIndex++) ?: return null
                    val text = when (constant) {
                        is String -> constant
                        is Char -> constant.toString()
                        is Boolean -> constant.toString()
                        is Byte -> constant.toString()
                        is Short -> constant.toString()
                        is Int -> constant.toString()
                        is Long -> constant.toString()
                        is Float -> constant.toString()
                        is Double -> constant.toString()
                        else -> return null
                    }
                    parts += ConcatPart.Literal(text)
                }
                else -> literal.append(ch)
            }
        }
        flush()
        return if (argIndex == expectedArgs) parts else null
    }

    private fun nextConcatHelperName(): String {
        while (true) {
            // 带类名盐：R8 垂直合并类时，不同类的同名 helper 会互相混淆/覆盖，
            // 调用点最终可能引用一个不存在的方法（NoSuchMethodError）。
            val salt = (ownerInternalName ?: "").hashCode().toUInt().toString(16)
            val name = "\$\$molt_concat_${salt}_${concatHelperSerial++}"
            if (name !in methodNames) {
                methodNames += name
                return name
            }
        }
    }

    private fun registerDecryptEntry(cipher: String): String {
        val entry = StringEncryptor.decryptMethodName(cipher, decryptVariants)
        decryptCallsByEntry.merge(entry, 1, Int::plus)
        plaintextsByEntry.getOrPut(entry) { linkedSetOf() } += cipher
        return entry
    }

    private fun appendDescriptor(type: Type): String? = when (type.sort) {
        Type.BOOLEAN -> "(Z)Ljava/lang/StringBuilder;"
        Type.CHAR -> "(C)Ljava/lang/StringBuilder;"
        Type.BYTE, Type.SHORT, Type.INT -> "(I)Ljava/lang/StringBuilder;"
        Type.LONG -> "(J)Ljava/lang/StringBuilder;"
        Type.FLOAT -> "(F)Ljava/lang/StringBuilder;"
        Type.DOUBLE -> "(D)Ljava/lang/StringBuilder;"
        Type.OBJECT -> if (type.internalName == "java/lang/String") {
            "(Ljava/lang/String;)Ljava/lang/StringBuilder;"
        } else {
            "(Ljava/lang/Object;)Ljava/lang/StringBuilder;"
        }
        Type.ARRAY -> if (type.descriptor == "[C") {
            "([C)Ljava/lang/StringBuilder;"
        } else {
            "(Ljava/lang/Object;)Ljava/lang/StringBuilder;"
        }
        else -> null
    }

    private fun emitConcatHelpers() {
        for (plan in concatPlans) {
            val mv = super.visitMethod(
                ACC_PRIVATE or ACC_STATIC or ACC_SYNTHETIC,
                plan.helperName,
                plan.descriptor,
                null,
                null,
            ) ?: continue
            mv.visitCode()
            mv.visitTypeInsn(NEW, "java/lang/StringBuilder")
            mv.visitInsn(DUP)
            mv.visitMethodInsn(INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false)
            val argTypes = Type.getArgumentTypes(plan.descriptor)
            val locals = IntArray(argTypes.size)
            var slot = 0
            for (i in argTypes.indices) {
                locals[i] = slot
                slot += argTypes[i].size
            }
            for (part in plan.parts) {
                when (part) {
                    is ConcatPart.Arg -> {
                        val type = argTypes[part.index]
                        mv.visitVarInsn(type.getOpcode(ILOAD), locals[part.index])
                        mv.visitMethodInsn(
                            INVOKEVIRTUAL,
                            "java/lang/StringBuilder",
                            "append",
                            appendDescriptor(type) ?: error("unsupported concat argument"),
                            false,
                        )
                    }
                    is ConcatPart.Literal -> {
                        if (part.cipher != null && part.keyHex != null && part.entry != null) {
                            mv.visitLdcInsn(part.cipher)
                            mv.visitLdcInsn(part.keyHex)
                            mv.visitMethodInsn(
                                INVOKESTATIC,
                                fogOwner,
                                part.entry,
                                "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                                false,
                            )
                        } else {
                            mv.visitLdcInsn(part.value)
                        }
                        mv.visitMethodInsn(
                            INVOKEVIRTUAL,
                            "java/lang/StringBuilder",
                            "append",
                            "(Ljava/lang/String;)Ljava/lang/StringBuilder;",
                            false,
                        )
                    }
                }
            }
            mv.visitMethodInsn(
                INVOKEVIRTUAL,
                "java/lang/StringBuilder",
                "toString",
                "()Ljava/lang/String;",
                false,
            )
            mv.visitInsn(ARETURN)
            mv.visitMaxs(0, 0)
            mv.visitEnd()
        }
    }

    /**
     * 为下一个加密站点选 key：默认类 key；命中 per-site 正则时用 KDF(类 key, 站点序号)。
     * 每个加密站点都会消耗一个序号，保证同一构建下确定。
     */
    private fun nextKey(value: String): Pair<IntArray, String> {
        val index = siteIndex++
        if (perSiteRegexes.isEmpty() || perSiteRegexes.none { it.containsMatchIn(value) }) {
            return classKey to classKeyHex
        }
        val siteKey = StringEncryptor.siteKey(classKey, index)
        perSiteEncryptions++
        return siteKey to StringEncryptor.chachaKeyHex(siteKey)
    }

    /** 在 `<clinit>` 里补上 `字段 = d("<密文>")`。直接写底层 mv，避免被上面的 LDC 钩子二次加密。 */
    private fun emitConstantRestores(mv: MethodVisitor) {
        if (constantTargets.isEmpty()) return
        val owner = ownerInternalName ?: return
        for ((fieldName, target) in constantTargets) {
            mv.visitLdcInsn(target.cipher)
            mv.visitLdcInsn(target.keyHex)
            val cipher = target.cipher
            val entry = StringEncryptor.decryptMethodName(cipher, decryptVariants)
            decryptCallsByEntry.merge(entry, 1, Int::plus)
            plaintextsByEntry.getOrPut(entry) { linkedSetOf() } += cipher
            mv.visitMethodInsn(
                INVOKESTATIC,
                fogOwner,
                entry,
                "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                false,
            )
            mv.visitFieldInsn(PUTSTATIC, owner, fieldName, "Ljava/lang/String;")
        }
    }
}

/** class 文件层的 assets 调用点改写：`AssetManager.open(...)` -> `FogAssets.open(...)`。 */
internal data class AarAssetsCallSiteConfig(val fogAssetsDescriptor: String)

internal class AssetsCallSiteVisitor(
    delegate: ClassVisitor,
    private val config: AarAssetsCallSiteConfig,
    private val currentClass: String,
) : ClassVisitor(ASM9, delegate) {

    private val fogOwner = config.fogAssetsDescriptor.removePrefix("L").removeSuffix(";")

    override fun visitMethod(
        access: Int,
        name: String?,
        descriptor: String?,
        signature: String?,
        exceptions: Array<out String?>?,
    ): MethodVisitor? {
        val mv = super.visitMethod(access, name, descriptor, signature, exceptions) ?: return null
        // FogAssets 自身的 getAssets().open() 是解密实现，不能自递归。
        // 注意：整包合并后可能有**多个** namespace 的副本（入口模块 + 各依赖模块各生成一份），
        // 只比对 fogOwner 会漏掉依赖模块那份——那时它会被改写成对入口类的调用，
        // 产出的 AAR 一启动就 VerifyError（Pixel 4 / Android 13 实测）。
        if (isFogAssetsClass(currentClass) || currentClass == fogOwner) return mv
        return object : MethodVisitor(ASM9, mv) {
            override fun visitMethodInsn(
                opcode: Int,
                owner: String?,
                name: String?,
                descriptor: String?,
                isInterface: Boolean,
            ) {
                val rewriteable = opcode == INVOKEVIRTUAL &&
                    owner == "android/content/res/AssetManager" &&
                    name == "open" &&
                    descriptor in OPEN_DESCRIPTORS
                if (!rewriteable) {
                    super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
                    return
                }
                // invokevirtual 栈：[AssetManager, path, (mode)]，invokestatic 只要 [path, (mode)]。
                // 直接 POP 弹掉的是 **path**（参数已在栈上），会留下 [AssetManager] 传给
                // open(String) → VerifyError。1 参用 SWAP;POP；2 参用 DUP2_X1;POP2;POP。
                when (descriptor) {
                    "(Ljava/lang/String;)Ljava/io/InputStream;" -> {
                        super.visitInsn(SWAP)
                        super.visitInsn(POP)
                    }
                    "(Ljava/lang/String;I)Ljava/io/InputStream;" -> {
                        super.visitInsn(DUP2_X1)
                        super.visitInsn(POP2)
                        super.visitInsn(POP)
                    }
                }
                super.visitMethodInsn(INVOKESTATIC, fogOwner, "open", descriptor, false)
            }
        }
    }

    private companion object {

        /** 任何 `<pkg>.shell.fogassets.<Class>` 都算——依赖模块也会各自生成一份。 */
        fun isFogAssetsClass(internalName: String): Boolean {
            val name = internalName.removePrefix("L").removeSuffix(";")
            return name.contains("/shell/fogassets/")
        }

        val OPEN_DESCRIPTORS = setOf(
            "(Ljava/lang/String;)Ljava/io/InputStream;",
            "(Ljava/lang/String;I)Ljava/io/InputStream;",
        )
    }
}
