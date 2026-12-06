package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.Opcode
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.NarrowLiteralInstruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction
import org.jf.dexlib2.iface.instruction.WideLiteralInstruction
import org.jf.dexlib2.iface.reference.MethodReference
import java.io.BufferedInputStream
import java.io.File
import java.util.zip.ZipFile

/**
 * 构建期检测「加密条目又被 `openRawResourceFd` 读取」的调用点。
 *
 * ## 为什么必须检测
 *
 * 加密条目在 zip 里被强制 `DEFLATED`，而 `Resources.openRawResourceFd(int)` 依赖
 * **未压缩条目 + 文件偏移**才能返回 fd。两者叠加的结果是运行期必抛 `IOException`，
 * 构建期却一切正常——这是典型的"加密完才发现崩溃"。
 *
 * 改写在 DEX 侧只处理 `openRawResource(int)`，不会也不能改写 fd 调用（语义不同），
 * 所以这里退一步：**把冲突找出来，构建期告警**，让用户把该条目移出清单或改用
 * `openRawResource`。
 *
 * ## 只认常量 id
 *
 * `R.raw.x` 是编译期常量，javac 会把 `R` 字段内联成字面量，因此
 * `const vX, 0x7f070004` 后紧跟 `invoke ... openRawResourceFd(I)` 是最常见的形态。
 * 拿不到常量（寄存器由别处传入、反射调用）时**静默跳过**：这是告警不是证明，
 * 宁可漏报也不误报。窗口取 4 条指令，遇到写入同一寄存器的非字面量指令即放弃。
 */
internal object RawResourceFdScan {

    private const val RESOURCES = "Landroid/content/res/Resources;"
    private const val METHOD_NAME = "openRawResourceFd"
    private const val RETURN_TYPE = "Landroid/content/res/AssetFileDescriptor;"
    private const val LOOKBACK = 12

    /** zip 内所有 dex 的常量 id → 调用点数量。 */
    fun scanZip(zipFile: File, dexFilter: (String) -> Boolean): Map<Int, Int> {
        val ids = linkedMapOf<Int, Int>()
        ZipFile(zipFile).use { zip ->
            zip.entries().asSequence().filter { dexFilter(it.name) }.forEach { entry ->
                val dexFile = DexBackedDexFile.fromInputStream(
                    null,
                    BufferedInputStream(zip.getInputStream(entry)),
                )
                scan(dexFile.classes, ids)
            }
        }
        return ids
    }

    /** 直接扫一组 ClassDef（单测入口）。 */
    fun scan(classes: Iterable<ClassDef>, into: MutableMap<Int, Int> = linkedMapOf()): Map<Int, Int> {
        for (classDef in classes) {
            for (method in classDef.directMethods + classDef.virtualMethods) {
                val instructions = method.implementation?.instructions?.toList() ?: continue
                for (index in instructions.indices) {
                    if (!isFdCall(instructions[index])) continue
                    val register = argumentRegister(instructions[index]) ?: continue
                    val id = literalBefore(instructions, index, register) ?: continue
                    into[id] = (into[id] ?: 0) + 1
                }
            }
        }
        return into
    }

    /**
     * 返回命中的条目（可能为空）：这些条目的资源 id 在 dex 里被 `openRawResourceFd` 用常量读取。
     */
    fun fdConflicts(
        entries: List<RawResourcePaths.Entry>,
        zipFile: File,
        dexFilter: (String) -> Boolean,
    ): List<RawResourcePaths.Entry> {
        val byId = entries.mapNotNull { entry -> parseId(entry.resourceId)?.let { it to entry } }
        if (byId.isEmpty()) return emptyList()
        val hits = scanZip(zipFile, dexFilter)
        return byId.filter { (id, _) -> hits.containsKey(id) }.map { it.second }
    }

    /** 告警里展示的文件名 + 资源 id。 */
    fun describe(conflicts: List<RawResourcePaths.Entry>): String =
        conflicts.joinToString(", ") { "${it.fileName}(${it.resourceId})" }

    private fun parseId(raw: String?): Int? {
        val hex = raw?.removePrefix("0x") ?: return null
        return hex.toLongOrNull(16)?.toInt()
    }

    private fun isFdCall(instruction: Instruction): Boolean {
        val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference
            ?: return false
        return reference.definingClass == RESOURCES &&
            reference.name == METHOD_NAME &&
            reference.returnType == RETURN_TYPE &&
            reference.parameterTypes == listOf("I")
    }

    /** `invoke-virtual {vRes, vId}` → vId；`invoke-virtual/range {vRes .. vId}` → start + 1。 */
    private fun argumentRegister(instruction: Instruction): Int? = when (instruction) {
        is FiveRegisterInstruction -> instruction.registerD
        is RegisterRangeInstruction -> instruction.startRegister + 1
        else -> null
    }

    private fun literalBefore(instructions: List<Instruction>, index: Int, register: Int): Int? {
        val from = maxOf(0, index - LOOKBACK)
        for (i in index - 1 downTo from) {
            val instruction = instructions[i]
            // dexPerturb / R8 可能在 const 与 invoke 之间插 nop；跳过它们，否则窗口全被吃掉。
            if (instruction.opcode == Opcode.NOP) continue
            if (instruction !is OneRegisterInstruction || instruction.registerA != register) continue
            return when (instruction) {
                is NarrowLiteralInstruction -> instruction.narrowLiteral
                is WideLiteralInstruction -> instruction.wideLiteral.toInt()
                else -> null
            }
        }
        return null
    }
}
