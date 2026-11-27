package io.github.amsonix.molt.internal.aar

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.io.File
import java.util.jar.JarInputStream

/**
 * 合并结果的**硬门禁**：不通过就不允许进入保护阶段。
 *
 * 这一层存在的理由：上一版"逐模块改名"的产物在构建期完全正常，
 * 直到消费方 `aapt2 link` 才炸。所以把"引用是否闭合"前移成构建期检查。
 */
internal object AarPackageSelfCheck {

    private val R_OWNER = Regex("""^(.+)/R(\$.*)?$""")
    private val RES_REF = Regex("""[@?](?:\+)?([a-z][a-z-]*)/([A-Za-z0-9_.$]+)""")
    private val R_TXT_LINE = Regex("""^(?:public\s+|int(?:\[\])?\s+)([a-z-]+)\s+(\S+)""")

    /** 内部标记：区分"确定断裂"（命中未合并依赖）与"无法归因"的包外引用。 */
    private const val BROKEN_MARK = "!#broken#!\u0000"

    /**
     * **无法归因**的包外引用的处理策略。
     *
     * 注意这里只管"既不在包里、也不在未合并依赖里"的那种引用——它可能是外部 Maven 依赖的资源，
     * 也可能是拼写错误，构建期分不出来。
     *
     * 能归因的（命中未合并的工程依赖）一律 fail，不受这个策略影响。
     */
    enum class ExternalRefPolicy { FAIL, WARN }

    fun verify(
        stageDir: File,
        namespace: String,
        resourceNames: Set<String>,
        mergedNamespaces: Set<String> = emptySet(),
        externalResourcePolicy: ExternalRefPolicy = ExternalRefPolicy.FAIL,
        /** 单模块模式下未合并进包的工程依赖：命中这些名字的引用属于**确定断裂**。 */
        unmergedResourceNames: Set<String> = emptySet(),
        unmergedClassNames: Set<String> = emptySet(),
    ): String {
        val problems = mutableListOf<String>()
        val stats = mutableListOf<String>()

        val rCheck = verifyRReferences(stageDir, namespace, mergedNamespaces)
        stats += "class R 引用：${rCheck.references} 条，违规 ${rCheck.violations.size}"
        problems += rCheck.violations

        val resCheck = verifyResourceReferences(stageDir, resourceNames, unmergedResourceNames)
        val brokenRefs = resCheck.violations.filter { it.contains(BROKEN_MARK) }
        val externalRefs = resCheck.violations - brokenRefs.toSet()
        if (brokenRefs.isNotEmpty()) {
            stats += "资源引用：${resCheck.references} 条，其中 ${brokenRefs.size} 条指向未合并的工程依赖"
            problems += brokenRefs.map { it.removePrefix(BROKEN_MARK) }
        }
        if (externalRefs.isNotEmpty()) {
            if (externalResourcePolicy == ExternalRefPolicy.FAIL) {
                stats += "资源引用：${resCheck.references} 条，无法归因 ${externalRefs.size}"
                problems += externalRefs
            } else {
                stats += "资源引用：${resCheck.references} 条，无法归因 ${externalRefs.size}（仅提示：可能来自外部依赖）"
            }
        } else {
            stats += "资源引用：${resCheck.references} 条"
        }

        val classRefs = verifyClassReferences(stageDir, unmergedClassNames)
        if (classRefs.isNotEmpty()) {
            stats += "类引用：${classRefs.size} 条指向未合并的工程依赖"
            problems += classRefs
        }

        val rTxtCheck = verifyRTxtCoverage(stageDir, resourceNames)
        stats += "R.txt 覆盖：${rTxtCheck.covered} 条资源已声明，缺失 ${rTxtCheck.missing.size}"
        problems += rTxtCheck.missing

        if (File(stageDir, "META-INF/molt").exists()) {
            problems += "产物内出现 META-INF/molt/（mapping 不允许进入 AAR）"
        }

        if (problems.isNotEmpty()) {
            val preview = problems.take(40).joinToString("\n") { "  - $it" }
            val more = if (problems.size > 40) "\n  …还有 ${problems.size - 40} 条" else ""
            throw AarPackageBuildException(
                "AAR 整包自检失败（${problems.size} 项）：\n$preview$more\n" +
                    "合并后的 AAR 必须自包含：已被合并掉的 namespace 不能再被引用，" +
                    "所有 @type/name 都要能在合并后的资源表中找到。",
            )
        }
        return buildString {
            appendLine("# molt aar package self-check")
            stats.forEach { appendLine(it) }
            if (externalRefs.isNotEmpty() && externalResourcePolicy == ExternalRefPolicy.WARN) {
                appendLine()
                appendLine("## 包外资源引用（未内联的依赖 / 或拼写错误）")
                externalRefs.take(200).forEach { appendLine("  - $it") }
                if (externalRefs.size > 200) appendLine("  …还有 ${externalRefs.size - 200} 条")
                appendLine("这些引用不在本包的资源表里；若来自未内联的依赖则属正常，若是拼写错误请在消费方 link 前修正。")
            }
            appendLine("ok")
        }
    }

    /** 从合并后的目录里重新收集资源名（混淆之后再自检时用它重建期望集合）。 */
    fun collectResourceNames(stageDir: File): Set<String> {
        val names = linkedSetOf<String>()
        val resDir = File(stageDir, "res")
        if (!resDir.isDirectory) return names
        resDir.walkTopDown().filter { it.isFile }.forEach { file ->
            val relative = file.relativeTo(stageDir).invariantSeparatorsPath
            val parent = file.parentFile?.name.orEmpty()
            if (parent.startsWith("values") && file.name.endsWith(".xml")) {
                val document = runCatching { AarXml.parse(file.readBytes()) }.getOrNull() ?: return@forEach
                val root = document.documentElement ?: return@forEach
                if (root.tagName != "resources") return@forEach
                AarXml.childElements(root).forEach { element ->
                    AarXml.valuesResourceKey(element)?.let { names += it }
                }
            } else {
                AarXml.fileResourceKey(relative)?.let { names += it }
            }
        }
        return names
    }

    // ------------------------------------------------------------ R 引用

    private data class RCheck(val references: Int, val violations: List<String>)

    private fun verifyRReferences(
        stageDir: File,
        namespace: String,
        mergedNamespaces: Set<String>,
    ): RCheck {
        val classesJar = File(stageDir, "classes.jar")
        if (!classesJar.isFile) return RCheck(0, emptyList())
        var references = 0
        val violations = mutableListOf<String>()
        JarInputStream(classesJar.inputStream()).use { jar ->
            while (true) {
                val entry = jar.nextJarEntry ?: break
                if (entry.isDirectory || !entry.name.endsWith(".class")) continue
                val bytes = jar.readBytes()
                val owners = collectTypeOwners(bytes)
                for (owner in owners) {
                    val match = R_OWNER.matchEntire(owner) ?: continue
                    references += 1
                    val ownerNamespace = match.groupValues[1].replace('/', '.')
                    // 只有"已被合并掉、却仍按原 namespace 引用"才是真问题：
                    // 合并后那些 R 类已经不存在，字节码必须重映射到入口 namespace。
                    // 未内联依赖的 namespace 仍然合法（它由 POM 提供）。
                    if (ownerNamespace in mergedNamespaces) {
                        violations +=
                            "${entry.name} 引用 $owner：该 namespace 已被合并进 $namespace，引用必须重映射"
                    }
                }
            }
        }
        return RCheck(references, violations)
    }

    private fun collectTypeOwners(bytes: ByteArray): Set<String> {
        val owners = linkedSetOf<String>()
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(
                    access: Int,
                    name: String?,
                    descriptor: String?,
                    signature: String?,
                    exceptions: Array<out String?>?,
                ): org.objectweb.asm.MethodVisitor = object : org.objectweb.asm.MethodVisitor(Opcodes.ASM9) {
                    override fun visitFieldInsn(
                        opcode: Int,
                        owner: String?,
                        name: String?,
                        descriptor: String?,
                    ) {
                        owner?.let { owners += it }
                    }

                    override fun visitMethodInsn(
                        opcode: Int,
                        owner: String?,
                        name: String?,
                        descriptor: String?,
                        isInterface: Boolean,
                    ) {
                        owner?.let { owners += it }
                    }

                    override fun visitTypeInsn(opcode: Int, type: String?) {
                        type?.let { owners += it }
                    }

                    override fun visitLdcInsn(value: Any?) {
                        if (value is Type) owners += value.internalName
                    }

                    override fun visitTryCatchBlock(
                        start: org.objectweb.asm.Label?,
                        end: org.objectweb.asm.Label?,
                        handler: org.objectweb.asm.Label?,
                        type: String?,
                    ) {
                        type?.let { owners += it }
                    }

                    override fun visitInvokeDynamicInsn(
                        name: String?,
                        descriptor: String?,
                        bootstrapMethodHandle: Handle?,
                        vararg bootstrapMethodArguments: Any?,
                    ) {
                        bootstrapMethodArguments.forEach { if (it is Type) owners += it.internalName }
                    }
                }
            },
            0,
        )
        return owners
    }

    // --------------------------------------------------------- 资源引用

    private data class ResCheck(val references: Int, val violations: List<String>)

    /** 类引用检查：单模块模式下，指向未合并工程依赖的类引用同样确定断。 */
    private fun verifyClassReferences(stageDir: File, unmergedClasses: Set<String>): List<String> {
        if (unmergedClasses.isEmpty()) return emptyList()
        val jar = File(stageDir, "classes.jar")
        if (!jar.isFile) return emptyList()
        val violations = linkedSetOf<String>()
        JarInputStream(jar.inputStream().buffered()).use { input ->
            while (true) {
                val entry = input.nextJarEntry ?: break
                if (!entry.name.endsWith(".class")) continue
                val source = entry.name
                val collect = { internalName: String? ->
                    val dotted = internalName?.replace('/', '.')
                    if (dotted != null && dotted in unmergedClasses) {
                        violations += "$source 引用了未合并的工程依赖类 $dotted" +
                            "（mode=single 不会打包它，请改成 merge 或把该模块单独发布）"
                    }
                }
                // 描述符 / 签名 / 注解里的类型同样构成引用：
                // 方法参数类型来自未合并模块时，消费方一样会缺类。
                val collectDescriptor = { descriptor: String? ->
                    if (!descriptor.isNullOrEmpty()) {
                        runCatching {
                            val type = Type.getType(descriptor)
                            listOf(type) + if (type.sort == Type.METHOD) type.argumentTypes.toList() else emptyList()
                        }.getOrNull()?.forEach { type ->
                            when (type.sort) {
                                Type.OBJECT -> collect(type.internalName)
                                Type.ARRAY -> {
                                    var element = type.elementType
                                    while (element.sort == Type.ARRAY) element = element.elementType
                                    if (element.sort == Type.OBJECT) collect(element.internalName)
                                }
                            }
                        }
                    }
                }
                val collectAnnotation = { descriptor: String? ->
                    if (!descriptor.isNullOrEmpty()) collect(descriptor.removePrefix("L").removeSuffix(";"))
                }
                ClassReader(input.readBytes()).accept(
                    object : ClassVisitor(Opcodes.ASM9) {
                        override fun visit(
                            version: Int,
                            access: Int,
                            name: String?,
                            signature: String?,
                            superName: String?,
                            interfaces: Array<out String?>?,
                        ) {
                            collect(superName)
                            interfaces?.forEach { collect(it) }
                            super.visit(version, access, name, signature, superName, interfaces)
                        }

                        override fun visitAnnotation(
                            descriptor: String?,
                            visible: Boolean,
                        ): org.objectweb.asm.AnnotationVisitor? {
                            collectAnnotation(descriptor)
                            return super.visitAnnotation(descriptor, visible)
                        }

                        override fun visitField(
                            access: Int,
                            name: String?,
                            descriptor: String?,
                            signature: String?,
                            value: Any?,
                        ): org.objectweb.asm.FieldVisitor? {
                            collectDescriptor(descriptor)
                            return super.visitField(access, name, descriptor, signature, value)
                        }

                        override fun visitMethod(
                            access: Int,
                            name: String?,
                            descriptor: String?,
                            signature: String?,
                            exceptions: Array<out String?>?,
                        ): org.objectweb.asm.MethodVisitor {
                            collectDescriptor(descriptor)
                            exceptions?.forEach { collect(it) }
                            return object : org.objectweb.asm.MethodVisitor(Opcodes.ASM9) {
                                override fun visitAnnotation(
                                    descriptor: String?,
                                    visible: Boolean,
                                ): org.objectweb.asm.AnnotationVisitor? {
                                    collectAnnotation(descriptor)
                                    return super.visitAnnotation(descriptor, visible)
                                }

                                override fun visitParameterAnnotation(
                                    parameter: Int,
                                    descriptor: String?,
                                    visible: Boolean,
                                ): org.objectweb.asm.AnnotationVisitor? {
                                    collectAnnotation(descriptor)
                                    return super.visitParameterAnnotation(parameter, descriptor, visible)
                                }

                                override fun visitLdcInsn(value: Any?) {
                                    if (value is Type && value.sort == Type.OBJECT) collect(value.internalName)
                                }

                                override fun visitInvokeDynamicInsn(
                                    name: String?,
                                    descriptor: String?,
                                    handle: Handle?,
                                    vararg arguments: Any?,
                                ) {
                                    collectDescriptor(descriptor)
                                    collect(handle?.owner)
                                }

                                override fun visitMethodInsn(
                                    opcode: Int,
                                    owner: String?,
                                    name: String?,
                                    descriptor: String?,
                                    isInterface: Boolean,
                                ) {
                                    collect(owner)
                                    collectDescriptor(descriptor)
                                }

                                override fun visitFieldInsn(
                                    opcode: Int,
                                    owner: String?,
                                    name: String?,
                                    descriptor: String?,
                                ) {
                                    collect(owner)
                                    collectDescriptor(descriptor)
                                }

                                override fun visitTypeInsn(opcode: Int, type: String?) = collect(type)

                                override fun visitMultiANewArrayInsn(descriptor: String?, numDimensions: Int) =
                                    collectDescriptor(descriptor)
                            }
                        }
                    },
                    ClassReader.SKIP_DEBUG,
                )
            }
        }
        return violations.toList()
    }

    private fun verifyResourceReferences(
        stageDir: File,
        resourceNames: Set<String>,
        unmerged: Set<String> = emptySet(),
    ): ResCheck {
        val resDir = File(stageDir, "res")
        if (!resDir.isDirectory) return ResCheck(0, emptyList())
        var references = 0
        val violations = mutableListOf<String>()
        resDir.walkTopDown().filter { it.isFile && it.name.endsWith(".xml") }.forEach { file ->
            val relative = file.relativeTo(stageDir).invariantSeparatorsPath
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return@forEach
            for (match in RES_REF.findAll(text)) {
                val type = match.groupValues[1]
                val name = match.groupValues[2]
                val key = "$type/$name"
                // @+id/xxx 是声明不是引用
                if (type == "id" && match.value.startsWith("@+")) continue
                references += 1
                if (key !in resourceNames) {
                    violations += if (key in unmerged) {
                        // 命中未合并的工程依赖：这条**确定**在消费方断，直接 fail
                        BROKEN_MARK + "$relative 引用了未合并的工程依赖资源 $key" +
                            "（mode=single 不会打包它，请改成 merge 或把该模块单独发布）"
                    } else {
                        "$relative 引用了不存在的资源 $key"
                    }
                }
            }
        }
        return ResCheck(references, violations.distinct())
    }

    // ------------------------------------------------------- R.txt 覆盖

    private data class RTxtCheck(val covered: Int, val missing: List<String>)

    private fun verifyRTxtCoverage(stageDir: File, resourceNames: Set<String>): RTxtCheck {
        val rTxt = File(stageDir, "R.txt")
        if (!rTxt.isFile) return RTxtCheck(0, listOf("缺少 R.txt"))
        val declared = mutableSetOf<String>()
        rTxt.readLines(Charsets.UTF_8).forEach { line ->
            val match = R_TXT_LINE.find(line.trim()) ?: return@forEach
            declared += "${match.groupValues[1]}/${match.groupValues[2]}"
        }
        val missing = resourceNames.filterNot { it in declared }.sorted()
            .map { "$it 在 res/ 中存在，但 R.txt 没有对应声明" }
        // 反向：R.txt 声明了文件型资源但包里没有对应文件。
        // 只查文件型（drawable / layout …）——values 型与 styleable / attr / id 本来就没有独立文件，
        // 查它们会大量误报。
        val stale = declared
            .filter { key -> AarXml.isFileResourceType(key.substringBefore('/')) }
            .filterNot { it in resourceNames }
            .sorted()
            .map { "$it 在 R.txt 中声明，但 res/ 里没有对应文件（消费方 link 会失败）" }
        return RTxtCheck(resourceNames.size, missing + stale)
    }
}
