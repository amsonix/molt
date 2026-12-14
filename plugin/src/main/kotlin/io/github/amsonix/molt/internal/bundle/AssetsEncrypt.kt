package io.github.amsonix.molt.internal.bundle

import io.github.amsonix.molt.internal.util.SeedRandom
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.builder.instruction.BuilderInstruction35c
import org.jf.dexlib2.builder.instruction.BuilderInstruction3rc
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import java.io.File

/**
 * assets 文本加密配置。
 *
 * [filePatterns]：声明清单（文件名 glob）；命中的 assets 文件在 transform 阶段加密，
 * DEX 中 `AssetManager.open(String)` 调用点改写为 `FogAssets.open(String)`（运行时解密）。
 * WebView / SDK 自读文件、openFd 调用不适用——不要加入清单。
 *
 * STORED 条目（AAPT no-compress 媒体）天然不加密——openFd 依赖 STORED 才能返回 fd，
 * 加密会破坏 fd 场景；DEFLATED 条目经常量 `open()` 调用点改写后解密。
 */
internal data class AssetsEncryptConfig(
    val seed: Int,
    val filePatterns: List<String>,
    val fogAssetsDescriptor: String,
    /** 非 null 时把 `Resources.openRawResource(I)` 改写到该 helper（res/raw 加密）。 */
    val rawAssetsHelper: String? = null,
)

/** FogAssets 解密 + ContentProvider 初始化源码生成（与 Fog 同密钥体系）。 */
internal object FogAssetsSource {

    /** 生成类里的固定文案（不加密，见 GeneratedLiterals）。 */
    const val NOT_INITIALIZED = "FogAssets not initialized"

    fun fogAssetsPackagePrefix(applicationId: String): String = "$applicationId.shell.fogassets"

    /** 解密类名由 seed 派生（每次构建不同）——防"grep 固定类名"的自动化提取。 */
    fun fogAssetsClassName(seed: Int): String {
        val random = SeedRandom.create(seed, "fogassets-class")
        val letters = "abcdefghijklmnopqrstuvwxyz"
        return buildString {
            append('F')
            repeat(3 + random.nextInt(3)) { append(letters[random.nextInt(letters.length)]) }
            append(random.nextInt(10))
        }
    }

    fun fogAssetsInitializerClassName(seed: Int): String {
        val random = SeedRandom.create(seed, "fogassets-init")
        val letters = "abcdefghijklmnopqrstuvwxyz"
        return buildString {
            append('I')
            repeat(3 + random.nextInt(3)) { append(letters[random.nextInt(letters.length)]) }
            append(random.nextInt(10))
        }
    }

    fun fogAssetsDescriptor(applicationId: String, seed: Int): String =
        "L${fogAssetsPackagePrefix(applicationId).replace('.', '/')}/${fogAssetsClassName(seed)};"

    /** 返回 (FogAssets.java, FogAssetsInitializer.java) 两个 public 类源码。 */
    fun buildSource(
        applicationId: String,
        seed: Int,
        filePatterns: List<String>,
        mediaExtensions: Set<String>,
    ): Pair<String, String> {
        val pkg = fogAssetsPackagePrefix(applicationId)
        val className = fogAssetsClassName(seed)
        val initializerName = fogAssetsInitializerClassName(seed)
        // filePatterns 编译为 Java 正则（匹配相对 assets 的路径），与构建期加密决策同一判定。
        val globRegex = filePatterns.joinToString("|") {
            globToJavaRegex(it).replace("\\", "\\\\")
        }
        val mediaList = mediaExtensions.sorted().joinToString(", ") { "\"$it\"" }
        val fogAssets = """
            package $pkg;

            public final class $className {
                private static final int SEED = $seed;
                private static final String[] NO_COMPRESS_EXTENSIONS = {$mediaList};
                private static final java.util.regex.Pattern ENCRYPT_PATTERN =
                    java.util.regex.Pattern.compile("$globRegex");
                private static android.content.Context context;

                public static void init(android.content.Context c) {
                    context = c.getApplicationContext();
                }

                private static boolean isEncrypted(String path) {
                    if (path == null) return false;
                    for (String ext : NO_COMPRESS_EXTENSIONS) {
                        if (path.endsWith(ext)) return false;
                    }
                    return ENCRYPT_PATTERN.matcher(path).matches();
                }

                public static java.io.InputStream open(String path) throws java.io.IOException {
                    if (context == null) {
                        throw new IllegalStateException("$NOT_INITIALIZED");
                    }
                    if (!isEncrypted(path)) {
                        return context.getAssets().open(path);
                    }
                    java.io.InputStream raw = context.getAssets().open(path);
                    java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
                    byte[] tmp = new byte[4096];
                    int n;
                    while ((n = raw.read(tmp)) > 0) {
                        buffer.write(tmp, 0, n);
                    }
                    raw.close();
                    byte[] data = buffer.toByteArray();
                    int key = SEED ^ path.hashCode();
                    for (int i = 0; i < data.length; i++) {
                        data[i] ^= (byte) (${RawAssetCodec.JAVA_KEYSTREAM});
                    }
                    return new java.io.ByteArrayInputStream(data);
                }

                public static java.io.InputStream open(String path, int mode) throws java.io.IOException {
                    return open(path);
                }
            }
        """.trimIndent()
        val initializer = """
            package $pkg;

            public final class $initializerName extends android.content.ContentProvider {
                @Override
                public boolean onCreate() {
                    $className.init(getContext());
                    return true;
                }

                @Override
                public android.database.Cursor query(android.net.Uri uri, String[] projection,
                        String selection, String[] selectionArgs, String sortOrder) {
                    return null;
                }

                @Override
                public String getType(android.net.Uri uri) {
                    return null;
                }

                @Override
                public android.net.Uri insert(android.net.Uri uri, android.content.ContentValues values) {
                    return null;
                }

                @Override
                public int delete(android.net.Uri uri, String selection, String[] selectionArgs) {
                    return 0;
                }

                @Override
                public int update(android.net.Uri uri, android.content.ContentValues values,
                        String selection, String[] selectionArgs) {
                    return 0;
                }
            }
        """.trimIndent()
        return fogAssets to initializer
    }

    /** ContentProvider manifest 声明 snippet（authority 需全局唯一）。 */
    fun manifestSnippet(applicationId: String, seed: Int): String = """
        <provider xmlns:android="http://schemas.android.com/apk/res/android"
            android:name="${fogAssetsPackagePrefix(applicationId)}.${fogAssetsInitializerClassName(seed)}"
            android:authorities="$applicationId.fogassets"
            android:exported="false"
            android:multiprocess="false" />
    """.trimIndent()
}

/**
 * post-R8 DEX：把 `AssetManager.open(String)` 调用点改写为 `FogAssets.open(String)`。
 * 目标寄存器（AssetManager 实例）被丢弃，参数从 2 变 1——无需寄存器分配。
 */
internal object DexAssetEncryptor {

    private val ASSET_MANAGER = "Landroid/content/res/AssetManager;"
    private val OPEN_1ARG_SIGNATURE = listOf("Ljava/lang/String;")
    private val OPEN_2ARG_SIGNATURE = listOf("Ljava/lang/String;", "I")
    private val RETURN_TYPE = "Ljava/io/InputStream;"
    private val FD_RETURN_TYPE = "Landroid/content/res/AssetFileDescriptor;"
    private val FD_METHODS = setOf("openFd", "openNonAssetFd")

    /** 扫描 DEX 中 `openFd(String)`/`openNonAssetFd(String)` 的常量文件名参数。 */
    fun scanFdReferencedPaths(dexFile: DexBackedDexFile): Set<String> =
        scanReferencedPaths(dexFile) { reference ->
            reference.definingClass == ASSET_MANAGER &&
                reference.name in FD_METHODS &&
                reference.parameterTypes == OPEN_1ARG_SIGNATURE &&
                reference.returnType == FD_RETURN_TYPE
        }

    /**
     * 扫描 DEX 中 `open(String)`/`open(String, int)` 或已改写的 `FogAssets.open(...)`
     * 的常量文件名参数。扫描发生在 dex 改写之后——调用点已是 FogAssets.open。
     */
    fun scanOpenReferencedPaths(dexFile: DexBackedDexFile, fogAssetsDescriptor: String): Set<String> =
        scanReferencedPaths(dexFile) { reference ->
            val paramsMatch = reference.parameterTypes == OPEN_1ARG_SIGNATURE ||
                reference.parameterTypes == OPEN_2ARG_SIGNATURE
            if (reference.name != "open" || reference.returnType != RETURN_TYPE || !paramsMatch) return@scanReferencedPaths false
            reference.definingClass == ASSET_MANAGER || reference.definingClass == fogAssetsDescriptor
        }

    private fun scanReferencedPaths(
        dexFile: DexBackedDexFile,
        isTarget: (MethodReference) -> Boolean,
    ): Set<String> {
        val paths = mutableSetOf<String>()
        for (classDef in dexFile.classes) {
            for (method in classDef.directMethods + classDef.virtualMethods) {
                val instructions = method.implementation?.instructions?.toList() ?: continue
                for (index in instructions.indices) {
                    val instruction = instructions[index]
                    val pathRegister = callPathRegister(instruction, isTarget) ?: continue
                    findConstStringBefore(instructions, index, pathRegister)?.let { paths.add(it) }
                }
            }
        }
        return paths
    }

    /**
     * 向前查找写入 [register] 的 const-string。
     * 两参调用（open(String, int)）中 const-string 与 invoke 之间可能隔 mode 常量指令
     * （如 const/4 0）——允许跳过 const 系指令，其余指令停止。
     */
    private fun findConstStringBefore(
        instructions: List<org.jf.dexlib2.iface.instruction.Instruction>,
        index: Int,
        register: Int,
    ): String? {
        var i = index - 1
        var steps = 0
        while (i >= 0 && steps < 3) {
            val ins = instructions[i]
            if (ins is org.jf.dexlib2.iface.instruction.OneRegisterInstruction &&
                ins is org.jf.dexlib2.iface.instruction.ReferenceInstruction
            ) {
                val ref = ins.reference as? org.jf.dexlib2.iface.reference.StringReference
                if (ref != null && ins.registerA == register) return ref.string
            }
            val op = ins.opcode
            if (op != Opcode.CONST_4 && op != Opcode.CONST &&
                op != Opcode.CONST_16 && op != Opcode.CONST_HIGH16
            ) {
                break
            }
            i--
            steps++
        }
        return null
    }

    private fun callPathRegister(
        instruction: Instruction,
        isTarget: (MethodReference) -> Boolean,
    ): Int? {
        if (instruction !is ReferenceInstruction) return null
        val reference = instruction.reference as? MethodReference ?: return null
        if (!isTarget(reference)) return null
        // invoke-static 首个参数在 registerC（无 receiver）；invoke-virtual 的 path 是第二个参数（registerD）。
        val isStatic = instruction.opcode == Opcode.INVOKE_STATIC ||
            instruction.opcode == Opcode.INVOKE_STATIC_RANGE
        return when (instruction) {
            is org.jf.dexlib2.iface.instruction.FiveRegisterInstruction ->
                if (isStatic) instruction.registerC else instruction.registerD
            is org.jf.dexlib2.iface.instruction.RegisterRangeInstruction ->
                if (isStatic) instruction.startRegister else instruction.startRegister + 1
            else -> null
        }
    }

    fun containsAssetsEncryptableClass(dexFile: DexBackedDexFile, config: AssetsEncryptConfig): Boolean {
        for (classDef in dexFile.classes) {
            if (classDef.type == config.fogAssetsDescriptor) continue
            for (method in classDef.directMethods + classDef.virtualMethods) {
                val implementation = method.implementation ?: continue
                for (instruction in implementation.instructions) {
                    if (assetManagerOpenCall(instruction) != null) return true
                }
            }
        }
        return false
    }

    fun rewriteClass(classDef: ClassDef, config: AssetsEncryptConfig): ClassDef {
        // FogAssets 内部的 getAssets().open() 是解密实现，不得改写（否则自递归）。
        if (classDef.type == config.fogAssetsDescriptor) return classDef
        val direct = classDef.directMethods.map { rewriteMethod(it, config) }
        val virtual = classDef.virtualMethods.map { rewriteMethod(it, config) }
        return ImmutableClassDef(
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
    }

    private fun rewriteMethod(method: Method, config: AssetsEncryptConfig): Method {
        val implementation = method.implementation ?: return method
        val mmi = MutableMethodImplementation(implementation)
        val instructions = mmi.instructions
        var changed = false
        for (index in instructions.indices) {
            val instruction = instructions[index]
            val argCount = assetManagerOpenCall(instruction) ?: continue
            // 仅当清单非空时改写（清单为空 = 功能关闭但类仍注入）。
            if (config.filePatterns.isEmpty()) continue
            // 所有 AssetManager.open 调用点统一改写（含动态参数调用点）——FogAssets 运行时
            // 判定"path 在加密清单则解密，否则透传"，清单外文件（.svga 等）行为不变。
            // 参数寄存器：invoke-virtual {AssetManager, p0, p1...}——p0 是第二个寄存器。
            val firstArgRegister = when (instruction) {
                is org.jf.dexlib2.iface.instruction.FiveRegisterInstruction -> instruction.registerD
                is org.jf.dexlib2.iface.instruction.RegisterRangeInstruction -> instruction.startRegister + 1
                else -> continue
            }
            val target = fogAssetsOpenMethod(config, argCount)
            val rewritten = when {
                firstArgRegister < 16 && argCount == 1 ->
                    BuilderInstruction35c(
                        Opcode.INVOKE_STATIC,
                        1,
                        firstArgRegister,
                        0,
                        0,
                        0,
                        0,
                        target,
                    )
                firstArgRegister < 16 ->
                    // 35c 保证所有寄存器 < 16：mode 寄存器 = registerE。
                    BuilderInstruction35c(
                        Opcode.INVOKE_STATIC,
                        2,
                        firstArgRegister,
                        (instruction as org.jf.dexlib2.iface.instruction.FiveRegisterInstruction).registerE,
                        0,
                        0,
                        0,
                        target,
                    )
                else ->
                    BuilderInstruction3rc(
                        Opcode.INVOKE_STATIC_RANGE,
                        firstArgRegister,
                        argCount,
                        target,
                    )
            }
            mmi.replaceInstruction(index, rewritten)
            changed = true
        }
        return if (changed) {
            ImmutableMethod(
                method.definingClass,
                method.name,
                method.parameters,
                method.returnType,
                method.accessFlags,
                method.annotations,
                method.hiddenApiRestrictions,
                mmi,
            )
        } else {
            method
        }
    }

    /** 命中 AssetManager.open 调用点，返回参数个数（1 或 2）。 */
    private fun assetManagerOpenCall(instruction: Instruction): Int? {
        if (instruction !is ReferenceInstruction) return null
        val reference = instruction.reference as? MethodReference ?: return null
        if (reference.definingClass != ASSET_MANAGER ||
            reference.name != "open" ||
            reference.returnType != RETURN_TYPE
        ) {
            return null
        }
        return when (reference.parameterTypes) {
            OPEN_1ARG_SIGNATURE -> 1
            OPEN_2ARG_SIGNATURE -> 2
            else -> null
        }
    }

    private fun fogAssetsOpenMethod(config: AssetsEncryptConfig, argCount: Int): MethodReference =
        ImmutableMethodReference(
            config.fogAssetsDescriptor,
            "open",
            if (argCount == 2) OPEN_2ARG_SIGNATURE else OPEN_1ARG_SIGNATURE,
            RETURN_TYPE,
        )
}

/** 构建期对声明清单 assets 文件加密（与 FogAssets 解密同算法）。 */
internal object ZipAssetEncryptor {

    private val WEBVIEW_ASSET_REFERENCE = Regex("""file:///android_asset/[^"'\s)]+""")

    /**
     * AAPT2 默认 no-compress 扩展名。媒体不压缩 = openFd/mmap 友好——加密它们必然破坏播放/映射场景，
     * 作为"意图层"硬排除：清单命中的媒体文件不加密，即使存在 open() 调用点。
     *
     * 基线 = AAPT2 cmd/Link.cpp 硬编码列表（android-9.0.0_r1 起）。
     * 实证（本地 aapt2 二进制 strings 提取）：AGP 8.0 起含 .webp；
     * AGP 8.13（aapt2 2.20）起新增 .ttf/.otf/.ttc（字体 no-compress，openFd/mmap 加载字体的常用路径）。
     */
    val AAPT_NO_COMPRESS_EXTENSIONS = setOf(
        ".jpg", ".jpeg", ".png", ".gif", ".webp", ".wav", ".mp2", ".mp3", ".ogg",
        ".aac", ".mpg", ".mpeg", ".mid", ".midi", ".smf", ".jet", ".rtttl",
        ".imy", ".xmf", ".mp4", ".m4a", ".m4v", ".3gp", ".3gpp", ".3g2",
        ".3gpp2", ".amr", ".awb", ".wma", ".wmv", ".webm", ".mkv",
        ".ttf", ".otf", ".ttc",
    )

    private fun isAaptNoCompressAsset(path: String): Boolean =
        AAPT_NO_COMPRESS_EXTENSIONS.any { path.endsWith(it, ignoreCase = true) }


    /** patch 结果统计：加密数、openFd 引用排除数、媒体扩展名排除数、清单内无常量 open 调用点跳过数。 */
    data class Result(
        val encrypted: Int,
        val mediaSkipped: Int,
        private val extraWarnings: List<String> = emptyList(),
    ) {
        /** 构建期告警（调用方经 Gradle logger 输出——java.util.logging 在 Gradle 不可见）。 */
        val warnings: List<String> = buildList {
            if (mediaSkipped > 0) {
                add(
                    "molt: ${mediaSkipped} manifest asset(s) are AAPT no-compress media extensions " +
                        "(jpg/png/mp4/mp3/ttf/...) and were kept plaintext — media must stay decodable",
                )
            }
            addAll(extraWarnings)
        }
    }

    /**
     * @param rawCodec true = 用 `res/raw` 的格式（MAGIC + KEY + XOR），而不是 assets 的纯 XOR。
     *   两者密钥都按路径派生，但 raw 需要文件头 —— 运行时只有资源 id，拿不到路径。
     */
    fun patchZipInPlace(
        zipFile: File,
        config: AssetsEncryptConfig,
        assetsPrefix: String,
        rawCodec: Boolean = false,
        /**
         * 指定要加密的**完整 zip 条目名**。为 null 时按 [assetsPrefix] + [AssetsEncryptConfig.filePatterns] 匹配。
         *
         * res/raw 必须走这条路：molt 自己的资源名混淆会把 `res/raw/x.txt` 改名搬家
         * （实测变成 `res/xm.json`），按目录前缀匹配一个都命中不了。
         */
        explicitEntries: Set<String>? = null,
    ): Result {
        if (config.filePatterns.isEmpty()) return Result(0, 0)
        val temp = File.createTempFile("molt-assets-encrypt", ".zip", zipFile.parentFile)
        var encrypted = 0
        var mediaSkipped = 0
        val webViewWarnings = mutableListOf<String>()
        try {
            java.util.zip.ZipFile(zipFile).use { zipIn ->
                // 加密决策 = 清单命中 ∩ 非媒体扩展名（与 FogAssets 运行时判定同一条件）：
                // 动态/常量 open 调用点统一走 FogAssets.open——运行时"在清单则解密，否则透传"。
                // 加密条目强制 DEFLATED：native openFileDescriptor 检查 zip method 字段，
                // DEFLATED 一律抛 IOException——加密文件绝无"密文 fd"状态（免疫兜底）。
                java.util.zip.ZipOutputStream(temp.outputStream().buffered()).use { zipOut ->
                    zipIn.entries().asSequence().forEach { entry ->
                        if (entry.isDirectory) {
                            io.github.amsonix.molt.internal.bundle.ZipEntryWriter.copy(
                                zipOut, zipIn, entry, entry.name,
                            )
                            return@forEach
                        }
                        val inAssets = explicitEntries?.contains(entry.name)
                            ?: entry.name.startsWith(assetsPrefix)
                        val relativePath = if (entry.name.startsWith(assetsPrefix)) {
                            entry.name.removePrefix(assetsPrefix)
                        } else {
                            entry.name
                        }
                        // 显式集合已经精确指定文件，不再走 glob（目录被改名后 glob 无意义）。
                        val patternHit = if (explicitEntries != null) inAssets else matches(entry.name, config.filePatterns)
                        when {
                            inAssets && patternHit && isAaptNoCompressAsset(relativePath) -> {
                                // 意图层：AAPT 媒体扩展名 = openFd/mmap 友好文件，加密必破坏场景。
                                mediaSkipped++
                                io.github.amsonix.molt.internal.bundle.ZipEntryWriter.copy(
                                    zipOut, zipIn, entry, entry.name,
                                )
                            }
                            inAssets && patternHit -> {
                                val bytes = zipIn.getInputStream(entry).use { it.readBytes() }
                                warnOnWebViewReferences(entry.name, bytes, webViewWarnings)
                                // 密钥按相对路径派生：assets 走 FogAssets.open(path)，
                                // res/raw 走 RawAssets.open(res,id)（密钥随文件头带走）。
                                val encryptedBytes = if (rawCodec) {
                                    RawAssetCodec.encrypt(
                                        bytes,
                                        RawAssetCodec.keyFor(config.seed, relativePath),
                                    )
                                } else {
                                    encryptBytes(relativePath, bytes, config.seed)
                                }
                                io.github.amsonix.molt.internal.bundle.ZipEntryWriter.writeBytes(
                                    zipOut = zipOut,
                                    source = entry,
                                    outputName = entry.name,
                                    bytes = encryptedBytes,
                                    contentsChanged = true,
                                    forceDeflate = true,
                                )
                                encrypted++
                            }
                            else -> {
                                io.github.amsonix.molt.internal.bundle.ZipEntryWriter.copy(
                                    zipOut, zipIn, entry, entry.name,
                                )
                            }
                        }
                    }
                }
            }
            if (encrypted > 0 || mediaSkipped > 0) {
                temp.copyTo(zipFile, overwrite = true)
            }
        } finally {
            temp.delete()
        }
        return Result(encrypted, mediaSkipped, webViewWarnings)
    }

    private fun scanReferencedAssets(
        zipIn: java.util.zip.ZipFile,
        scanner: (org.jf.dexlib2.dexbacked.DexBackedDexFile) -> Set<String>,
    ): Set<String> {
        val referenced = mutableSetOf<String>()
        // APK 为 classes*.dex；AAB 为 base/dex/classes*.dex（assets 内嵌 SDK dex 排除）。
        zipIn.entries().asSequence()
            .filter { it.name.endsWith(".dex") && !it.name.startsWith("assets/") }
            .forEach { entry ->
                val dexFile = org.jf.dexlib2.dexbacked.DexBackedDexFile.fromInputStream(
                    null,
                    java.io.BufferedInputStream(zipIn.getInputStream(entry)),
                )
                referenced.addAll(scanner(dexFile))
            }
        return referenced
    }

    fun encryptBytes(path: String, bytes: ByteArray, seed: Int): ByteArray {
        val key = seed xor path.hashCode()
        val out = bytes.copyOf()
        for (i in out.indices) {
            out[i] = (out[i].toInt() xor RawAssetCodec.keystream(i, key)).toByte()
        }
        return out
    }

    /**
     * WebView 盲区告警：加密清单中的 html/js 若引用 `file:///android_asset/`，
     * WebView 内部读取不走 FogAssets（DEX 无调用点），加密后必然打不开——构建期直接告警。
     */
    private fun warnOnWebViewReferences(entryName: String, bytes: ByteArray, warnings: MutableList<String>) {
        val ext = entryName.substringAfterLast('.', "")
        if (ext !in setOf("html", "htm", "js")) return
        val text = runCatching { String(bytes, Charsets.UTF_8) }.getOrNull() ?: return
        if (!text.contains("file:///android_asset/")) return
        val referenced = WEBVIEW_ASSET_REFERENCE.findAll(text).map { it.value }.toList().take(5)
        warnings.add(
            "molt: $entryName references android_asset via WebView ($referenced); " +
                "these files are NOT decryptable by FogAssets — exclude them from " +
                "assetsEncrypt.filePatterns or switch to getAssets().open()",
        )
    }

    fun matches(path: String, patterns: List<String>): Boolean {
        val fileName = path.substringAfterLast('/')
        return patterns.any { pattern ->
            val target = if (pattern.contains('/')) path else fileName
            Regex(globToJavaRegex(pattern)).matches(target)
        }
    }

}

/** glob → Java 正则（点转义、* → .*、? → .）。 */
internal fun globToJavaRegex(pattern: String): String = pattern
    .replace(".", "\\.")
    .replace("*", ".*")
    .replace("?", ".")
