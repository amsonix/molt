package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.BuilderInstruction
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.builder.instruction.BuilderInstruction35c
import org.jf.dexlib2.builder.instruction.BuilderInstruction3rc
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference

/**
 * `res/raw` 的加密调用点改写（1/3 步：DEX 侧）。
 *
 * ## 为什么这样做
 *
 * `assets/` 目录 走 `AssetManager.open(String)`，molt 已经能把调用点改写成 `FogAssets.open(String)`。
 * 但 `res/raw/` 目录 走的是 **`Resources.openRawResource(int id)`** —— 参数是**资源 id**而不是路径，
 * 而且这条路在 framework 内部，改不到。
 *
 * ## 为什么改写成"静态 helper"而不是"常量路径"
 *
 * 直接把调用点换成 `FogAssets.open("res/raw/foo.json")` 需要额外寄存器存路径字符串
 * （要 `const-string` + 寄存器分配），而 R8 之后可用寄存器很紧。
 *
 * 换成**同形参的静态方法**则不需要任何寄存器腾挪：
 *
 * ```
 * invoke-virtual {vRes, vId}, Landroid/content/res/Resources;->openRawResource(I)Ljava/io/InputStream;
 *   ↓
 * invoke-static  {vRes, vId}, L<pkg>.shell.fogassets.RawAssets;->open(Landroid/content/res/Resources;I)Ljava/io/InputStream;
 * ```
 *
 * 运行时由生成的 `RawAssets` 用 build 期产出的 `id → 文件路径` 表决定：
 * 命中就解密，未命中就原样转发给 `Resources.openRawResource(id)`。
 * 这样**动态 id 也能工作**，不必要求调用点是常量。
 *
 * ## 两参形态
 *
 * `openRawResource(int, TypedValue)` 也改写到同名 helper 的三参 overload。该 overload 先用
 * framework 自己的两参方法填好 `TypedValue`，再丢弃原始流、走上面的单参解密路径；
 * 这样 `TypedValue` 的填充契约由系统保证，文件内容仍由 `RawAssets` 解密。
 */
internal object RawResourceOpenRewriter {

    private const val RESOURCES = "Landroid/content/res/Resources;"
    private const val RETURN_TYPE = "Ljava/io/InputStream;"
    private const val METHOD_NAME = "openRawResource"
    private const val ONE_ARG = "(I)Ljava/io/InputStream;"
    private const val TYPED_VALUE = "Landroid/util/TypedValue;"

    data class Outcome(
        val classDef: ClassDef,
        val rewritten: Int,
        /** 其中两参（TypedValue）调用点的数量；是 [rewritten] 的子集。 */
        val twoArgRewritten: Int,
    )

    fun rewrite(classDef: ClassDef, helperDescriptor: String): Outcome {
        // helper 内部的 `res.openRawResource(id)` 是解密实现本身，绝不能改写：
        // 改了就变成 RawAssets.open → RawAssets.open → … 真机实测 StackOverflowError。
        // 与 DexAssetEncryptor 跳过 FogAssets 自身是同一个理由（自递归防护）。
        if (classDef.type == helperDescriptor) return Outcome(classDef, 0, 0)

        var rewrittenCount = 0
        var twoArgCount = 0

        val direct = classDef.directMethods.map {
            rewriteMethod(it, helperDescriptor) { twoArg ->
                rewrittenCount++
                if (twoArg) twoArgCount++
            }
        }
        val virtual = classDef.virtualMethods.map {
            rewriteMethod(it, helperDescriptor) { twoArg ->
                rewrittenCount++
                if (twoArg) twoArgCount++
            }
        }
        if (rewrittenCount == 0) return Outcome(classDef, 0, 0)

        return Outcome(
            ImmutableClassDef(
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
            ),
            rewrittenCount,
            twoArgCount,
        )
    }

    private inline fun rewriteMethod(
        method: Method,
        helperDescriptor: String,
        onRewritten: (Boolean) -> Unit,
    ): Method {
        val implementation = method.implementation ?: return method
        val mmi = MutableMethodImplementation(implementation)
        val instructions = mmi.instructions
        var changed = false
        for (index in instructions.indices) {
            val instruction = instructions[index]
            val kind = openRawResourceKind(instruction) ?: continue
            val argumentCount = if (kind == 2) 3 else 2
            val types = if (kind == 2) listOf(RESOURCES, "I", TYPED_VALUE) else listOf(RESOURCES, "I")
            val target = ImmutableMethodReference(helperDescriptor, "open", types, RETURN_TYPE)
            // 参数寄存器未必相邻：真机产物里实测 `invoke-virtual {v0, v2}`（id 在 v2），
            // 按 `first + 1` 拼会改成 {v0, v1}，把 id 换成无关寄存器 —— 运行期直接
            // Resources.NotFoundException。35c 必须照抄原始实参寄存器。
            val replacement: BuilderInstruction = when (instruction) {
                is FiveRegisterInstruction -> BuilderInstruction35c(
                    Opcode.INVOKE_STATIC,
                    argumentCount,
                    instruction.registerC,
                    instruction.registerD,
                    if (kind == 2) instruction.registerE else 0,
                    0,
                    0,
                    target,
                )
                else -> BuilderInstruction3rc(
                    Opcode.INVOKE_STATIC_RANGE,
                    (instruction as RegisterRangeInstruction).startRegister,
                    argumentCount,
                    target,
                )
            }
            mmi.replaceInstruction(index, replacement)
            changed = true
            onRewritten(kind == 2)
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

    /** 命中 `Resources.openRawResource` 时返回参数个数（1 或 2）；否则 null。 */
    private fun openRawResourceKind(instruction: Instruction): Int? {
        if (instruction !is org.jf.dexlib2.iface.instruction.ReferenceInstruction) return null
        val reference = instruction.reference as? MethodReference ?: return null
        if (reference.definingClass != RESOURCES ||
            reference.name != METHOD_NAME ||
            reference.returnType != RETURN_TYPE
        ) {
            return null
        }
        return when (reference.parameterTypes) {
            listOf("I") -> 1
            listOf("I", "Landroid/util/TypedValue;") -> 2
            else -> null
        }
    }
}
