package io.github.amsonix.molt.internal.bundle

import com.android.aapt.Resources
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.instruction.formats.Instruction35c
import org.jf.dexlib2.iface.instruction.formats.Instruction3rc
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.iface.reference.StringReference
import java.io.File
import java.util.zip.ZipFile

/**
 * 找出**运行时按名字查找**的资源名，避免被资源名混淆改坏。
 *
 * 为什么需要：资源名混淆重写 `resources.arsc` 的条目名之后，任何
 * `Resources.getIdentifier("dk_category_platform", ...)` 都会返回 0，
 * 接着 `getString(0)` 抛 `Resources$NotFoundException`。1.5.0 的真实工程
 * 就是这样让调试面板崩掉的（详见 docs/releases/1.6.0.md）。
 *
 * 做法：扫描 dex 里 `getIdentifier` 调用的**常量参数**，再与 arsc 里的资源名求交，
 * 命中即生成 ResChiper 白名单规则（不改名）。
 *
 * 边界（诚实说明）：
 *  - 只认得出参数是**编译期常量**的调用点；运行时拼出来的名字无法静态推断；
 *  - 名字与类型都要能从 arsc 里反查到；查不到的只在日志里报告，不改名策略不变。
 */
internal object RuntimeLookupResourceScanner {

    private const val RESOURCES = "Landroid/content/res/Resources;"
    private const val GET_IDENTIFIER = "getIdentifier"

    data class Result(
        /** dex 里出现的常量资源名。 */
        val names: Set<String> = emptySet(),
        /** 能在 arsc 里反查到类型的 (type -> names)。 */
        val resolved: Map<String, Set<String>> = emptyMap(),
        /** 反查不到的名字（可能是自定义 type 或动态字符串）。 */
        val unresolved: Set<String> = emptySet(),
        val dexCount: Int = 0,
    ) {
        /** ResChiper 白名单规则：`*.R.{type}.{name}`。 */
        fun whiteListRules(): Set<String> =
            resolved.flatMap { (type, names) -> names.map { "*.$type.$it" } }.toSet()

        val isEmpty: Boolean get() = names.isEmpty()
    }

    /** 从 APK 里读出所有 dex，扫描 `getIdentifier` 的常量参数。 */
    fun scanApk(apk: File): Pair<Set<String>, Int> {
        val names = linkedSetOf<String>()
        var dexCount = 0
        ZipFile(apk).use { zip ->
            zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.matches(Regex("""classes\d*\.dex""")) }
                .forEach { entry ->
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    dexCount++
                    names += scanDex(DexBackedDexFile.fromInputStream(null, bytes.inputStream()))
                }
        }
        return names to dexCount
    }

    /**
     * 从 AAB 里读出 dex 并扫描。AAB 的 dex 在 `base/dex/classes*.dex`，不是 APK 的根目录。
     */
    fun scanAab(aab: File): Pair<Set<String>, Int> {
        val names = linkedSetOf<String>()
        var dexCount = 0
        ZipFile(aab).use { zip ->
            zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.matches(Regex("""base/dex/classes\d*\.dex""")) }
                .forEach { entry ->
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    dexCount++
                    names += scanDex(DexBackedDexFile.fromInputStream(null, bytes.inputStream()))
                }
        }
        return names to dexCount
    }

    fun scanDex(dexFile: DexBackedDexFile): Set<String> {
        val names = linkedSetOf<String>()
        for (classDef in dexFile.classes) {
            for (method in classDef.directMethods + classDef.virtualMethods) {
                val instructions = method.implementation?.instructions?.toList() ?: continue
                for (index in instructions.indices) {
                    val registers = callRegisters(instructions[index]) ?: continue
                    // getIdentifier 是 Resources 的**实例方法**：registerC 是 receiver(this)，
                    // 资源名从第二个实参开始。取第一个会把 this 当成名字（写测试时踩到过）。
                    val nameRegister = registers.getOrNull(1) ?: continue
                    findConstStringBefore(instructions, index, nameRegister)?.let { names.add(it) }
                }
            }
        }
        return names
    }

    /** 命中 `Resources.getIdentifier` 时返回实参寄存器表；否则 null。 */
    private fun callRegisters(instruction: Instruction): IntArray? {
        val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference ?: return null
        if (reference.definingClass != RESOURCES || reference.name != GET_IDENTIFIER) return null
        return when (instruction) {
            is Instruction35c -> intArrayOf(
                instruction.registerC, instruction.registerD, instruction.registerE,
                instruction.registerF, instruction.registerG,
            ).take(instruction.registerCount).toIntArray()
            is Instruction3rc -> IntArray(instruction.registerCount) { instruction.startRegister + it }
            else -> null
        }
    }

    /**
     * 向前找写入 [register] 的 const-string。
     * 允许跳过 const 系与 move 系指令（参数准备），遇到其他写入该寄存器的指令即停止。
     */
    private fun findConstStringBefore(
        instructions: List<Instruction>,
        callIndex: Int,
        register: Int,
    ): String? {
        var index = callIndex - 1
        while (index >= 0) {
            val instruction = instructions[index]
            if (instruction is ReferenceInstruction) {
                val stringRef = instruction.reference as? StringReference
                if (stringRef != null && writesRegister(instruction, register)) {
                    return stringRef.string
                }
            }
            // 数据流上越过无关指令不安全；只允许名字准备阶段常见的安全跳转。
            if (!isSafeToSkip(instruction)) return null
            index--
        }
        return null
    }

    private fun writesRegister(instruction: Instruction, register: Int): Boolean =
        when (instruction) {
            is org.jf.dexlib2.iface.instruction.OneRegisterInstruction ->
                instruction.registerA == register
            else -> false
        }

    private fun isSafeToSkip(instruction: Instruction): Boolean {
        val opcode = instruction.opcode
        return opcode.name.startsWith("const") ||
            opcode.name.startsWith("move") ||
            opcode.name.startsWith("nop")
    }

    /**
     * 把 dex 里的候选名与 arsc 求交。
     *
     * 资源表来自 `aapt2 convert --output-format proto`（已有 [ApkResourceKeepVerifier] 在用），
     * 因此这里只需要按 name 归集 type。
     */
    fun resolveTypes(table: Resources.ResourceTable, names: Set<String>): Pair<Map<String, Set<String>>, Set<String>> {
        if (names.isEmpty()) return emptyMap<String, Set<String>>() to emptySet()

        // name -> types
        val byName = HashMap<String, MutableSet<String>>()
        table.packageList.forEach { pkg ->
            pkg.typeList.forEach { type ->
                val typeName = type.name
                type.entryList.forEach { entry ->
                    val entryName = entry.name
                    if (entryName.isNotEmpty()) {
                        byName.getOrPut(entryName) { linkedSetOf() }.add(typeName)
                    }
                }
            }
        }

        val resolved = linkedMapOf<String, MutableSet<String>>()
        val unresolved = linkedSetOf<String>()
        names.forEach { name ->
            val types = byName[name]
            if (types.isNullOrEmpty()) {
                unresolved += name
            } else {
                types.forEach { type ->
                    resolved.getOrPut(type) { linkedSetOf() }.add(name)
                }
            }
        }
        return resolved.mapValues { it.value.toSet() } to unresolved.toSet()
    }
}
