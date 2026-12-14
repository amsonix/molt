package io.github.amsonix.molt.internal.transform

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.builder.instruction.BuilderInstruction11x
import org.jf.dexlib2.builder.instruction.BuilderInstruction21c
import org.jf.dexlib2.builder.instruction.BuilderInstruction22c
import org.jf.dexlib2.builder.instruction.BuilderInstruction35c
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.value.StringEncodedValue
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableField
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.reference.ImmutableFieldReference
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.immutable.value.ImmutableStringEncodedValue

/**
 * 加密 `static final String` 的 ConstantValue（D4 的 A 方案）。
 *
 * 问题：这类字段的初值存在 dex 的 `static_values` 里，**不在指令流中**，
 * 所以 [StringEncryption] 的 `const-string` 改写扫不到它——明文就这么留在 dex 里。
 *
 * 做法（与 DexGuard 的 `-encryptstrings` 对字段的处理一致）：
 * 1. 把字段初值换成密文（`static_values` 里不再有明文）；
 * 2. 在 `<clinit>` 末尾插入 `字段 = d("<密文>")`，运行时还原；
 * 3. 类没有 `<clinit>` 就新建一个。
 *
 * 为什么不能只做第 1 步：那样字段的值会变成密文，语义直接错。解密必须在同类里发生。
 *
 * 局限：只处理**字段初值**这一条通道。被 R8 内联到调用点的副本属于 `const-string`，
 * 由 [StringEncryption] 负责——两条通道合起来才没有明文。
 */
internal object StaticStringValueEncryptor {

    /** 返回改写后的类；没有可加密字段时返回 null（调用方透传原类）。 */
    fun rewrite(classDef: ClassDef, config: StringEncryptionConfig): ClassDef? {
        val targets = classDef.staticFields.mapNotNull { field ->
            val initial = field.initialValue
            if (initial !is StringEncodedValue) return@mapNotNull null
            val plain = initial.value
            if (!StringEncryptor.shouldEncrypt(plain, config)) return@mapNotNull null
            field to plain
        }
        if (targets.isEmpty()) return null

        // 1) 字段初值改成密文
        val encryptedByName = targets.associate { (field, plain) ->
            field.name to StringEncryptor.encrypt(plain, config.key)
        }
        val newStaticFields = classDef.staticFields.map { field ->
            val cipher = encryptedByName[field.name] ?: return@map field
            ImmutableField(
                field.definingClass,
                field.name,
                field.type,
                field.accessFlags,
                ImmutableStringEncodedValue(cipher),
                field.annotations,
                field.hiddenApiRestrictions,
            )
        }

        // 2) 在 <clinit> 里还原
        val clinit = classDef.directMethods.firstOrNull { it.name == "<clinit>" }
        val restored = insertRestore(classDef, clinit, encryptedByName, config) ?: return null

        return ImmutableClassDef(
            classDef.type,
            classDef.accessFlags,
            classDef.superclass,
            classDef.interfaces,
            classDef.sourceFile,
            classDef.annotations,
            newStaticFields,
            classDef.instanceFields,
            // 新建的 <clinit> 必须**追加**；只做 map 替换会把它丢掉（第一版就栽在这）。
            if (clinit == null) classDef.directMethods + restored
            else classDef.directMethods.map { if (it === clinit) restored else it },
            classDef.virtualMethods,
        )
    }

    /** 在 `<clinit>` 末尾插入 `字段 = d(密文)`；没有 `<clinit>` 就新建。 */
    private fun insertRestore(
        classDef: ClassDef,
        clinit: Method?,
        encryptedByName: Map<String, String>,
        config: StringEncryptionConfig,
    ): Method? {
        val decrypt = ImmutableMethodReference(
            config.fogDescriptor,
            "d",
            listOf("Ljava/lang/String;"),
            "Ljava/lang/String;",
        )

        if (clinit == null) {
            // 新建 <clinit>：用 v0 中转，最后 return-void。
            val mmi = MutableMethodImplementation(1)
            for ((name, cipher) in encryptedByName) {
                mmi.addInstruction(BuilderInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference(cipher)))
                mmi.addInstruction(BuilderInstruction35c(Opcode.INVOKE_STATIC, 1, 0, 0, 0, 0, 0, decrypt))
                mmi.addInstruction(BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, 0))
                mmi.addInstruction(sput(0, classDef.type, name))
            }
            mmi.addInstruction(org.jf.dexlib2.builder.instruction.BuilderInstruction10x(Opcode.RETURN_VOID))
            return ImmutableMethod(
                classDef.type,
                "<clinit>",
                emptyList(),
                "V",
                AccessFlags.STATIC.value or AccessFlags.CONSTRUCTOR.value,
                null,
                null,
                mmi,
            )
        }

        val implementation = clinit.implementation ?: return null
        // 扩一个寄存器并整体平移——平移会动所有既有索引，所以必须用重映射器，
        // 而不是简单改 registers_size。
        val widened = io.github.amsonix.molt.internal.bundle.DexRegisterRemapper.widen(implementation, 1) ?: return null
        val temp = 0
        val out = MutableMethodImplementation(widened.registerCount)
        widened.instructions.forEach { out.addInstruction(it) }
        // 在 return-void 之前插入还原序列。
        val returnIndex = out.instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID }
        if (returnIndex < 0) return null
        var at = returnIndex
        for ((name, cipher) in encryptedByName) {
            out.addInstruction(at++, BuilderInstruction21c(Opcode.CONST_STRING, temp, ImmutableStringReference(cipher)))
            out.addInstruction(at++, BuilderInstruction35c(Opcode.INVOKE_STATIC, 1, temp, 0, 0, 0, 0, decrypt))
            out.addInstruction(at++, BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, temp))
            out.addInstruction(at++, sput(temp, classDef.type, name))
        }
        return ImmutableMethod(
            clinit.definingClass,
            clinit.name,
            clinit.parameters,
            clinit.returnType,
            clinit.accessFlags,
            clinit.annotations,
            clinit.hiddenApiRestrictions,
            out,
        )
    }

    private fun sput(register: Int, classType: String, fieldName: String) =
        // sput-object 是 21c（vAA, field@BBBB）——只有源寄存器，没有对象寄存器。
        BuilderInstruction21c(
            Opcode.SPUT_OBJECT,
            register,
            ImmutableFieldReference(classType, fieldName, "Ljava/lang/String;"),
        )
}
