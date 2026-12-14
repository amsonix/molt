package io.github.amsonix.molt.internal.transform

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.builder.instruction.BuilderInstruction10x
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.iface.value.StringEncodedValue
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableField
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.value.ImmutableStringEncodedValue
import org.jf.dexlib2.writer.io.MemoryDataStore
import org.jf.dexlib2.writer.pool.DexPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * `static final String` 的 ConstantValue 加密（D4 的 A 方案）。
 *
 * 这条通道和 `const-string` 是分开的：字段初值存在 `static_values` 里，不在指令流中，
 * 所以字符串加密扫不到。实测竞品（DexGuard 的 `-encryptstrings` 字段模式、Codename One）
 * 都覆盖了它。
 */
class StaticStringValueEncryptorTest {

    private val plain = "a secret value 12345"
    private val config = StringEncryptionConfig(
        fogDescriptor = "Lfog/F;",
        key = intArrayOf(1, 2, 3, 4),
        encryptableR8Types = emptySet(),
        projectPackagePrefixes = emptyList(),
        excludeClassPatterns = emptyList(),
        keepStrings = emptyList(),
        minLength = 3,
    )

    private fun classWithSecret(): ImmutableClassDef = ImmutableClassDef(
        "Lp/Cfg;",
        AccessFlags.PUBLIC.value,
        "Ljava/lang/Object;",
        emptyList(),
        null,
        emptySet(),
        listOf(
            ImmutableField(
                "Lp/Cfg;", "SECRET", "Ljava/lang/String;",
                AccessFlags.PUBLIC.value or AccessFlags.STATIC.value or AccessFlags.FINAL.value,
                ImmutableStringEncodedValue(plain), emptySet(), emptySet(),
            ),
        ),
        emptyList(),
        emptyList(),
        emptyList(),
    )

    /** 初值必须换成密文——否则 static_values 里的明文还在。 */
    @Test
    fun encryptsConstantValue() {
        val rewritten = StaticStringValueEncryptor.rewrite(classWithSecret(), config)

        assertNotNull("有可加密字段时应改写", rewritten)
        val field = rewritten!!.staticFields.first { it.name == "SECRET" }
        val value = (field.initialValue as StringEncodedValue).value
        assertNotEquals("初值不能还是明文", plain, value)
        assertTrue("密文不应包含原文明文", !value.contains("secret"))
    }

    /** 没有 `<clinit>` 时要新建，否则字段永远解不回来（值就是密文，语义错）。 */
    @Test
    fun createsClinitWhenAbsent() {
        val rewritten = StaticStringValueEncryptor.rewrite(classWithSecret(), config)!!

        val clinit = rewritten.directMethods.firstOrNull { it.name == "<clinit>" }
        assertNotNull("应新建 <clinit>", clinit)
        val opcodes = clinit!!.implementation!!.instructions.map { it.opcode }
        assertTrue("应调用解密方法", Opcode.INVOKE_STATIC in opcodes)
        assertTrue("应写回字段", Opcode.SPUT_OBJECT in opcodes)
        assertEquals("应以 return-void 结尾", Opcode.RETURN_VOID, opcodes.last())
    }

    /** 已有 `<clinit>` 时在 return 前插入，不能新建第二个（dex 不允许重复）。 */
    @Test
    fun insertsIntoExistingClinit() {
        val existing = ImmutableMethod(
            "Lp/Cfg;", "<clinit>", emptyList(), "V",
            AccessFlags.STATIC.value or AccessFlags.CONSTRUCTOR.value,
            null, null,
            MutableMethodImplementation(1).apply {
                addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
            },
        )
        val withClinit = ImmutableClassDef(
            "Lp/Cfg;", AccessFlags.PUBLIC.value, "Ljava/lang/Object;",
            emptyList(), null, emptySet(),
            classWithSecret().staticFields, emptyList(),
            listOf(existing), emptyList(),
        )

        val rewritten = StaticStringValueEncryptor.rewrite(withClinit, config)!!

        val clinits = rewritten.directMethods.filter { it.name == "<clinit>" }
        assertEquals("不能有第二个 <clinit>", 1, clinits.size)
        val opcodes = clinits.first().implementation!!.instructions.map { it.opcode }
        assertTrue("应插入解密调用", Opcode.INVOKE_STATIC in opcodes)
        assertEquals("return-void 仍应在最后", Opcode.RETURN_VOID, opcodes.last())
    }

    /** 改写结果必须能写成合法 dex。 */
    @Test
    fun resultSerializes() {
        val rewritten = StaticStringValueEncryptor.rewrite(classWithSecret(), config)!!

        val pool = DexPool(Opcodes.getDefault())
        pool.internClass(rewritten)
        val store = MemoryDataStore()
        pool.writeTo(store)

        val dex = DexBackedDexFile.fromInputStream(null, ByteArrayInputStream(store.data))
        assertEquals(1, dex.classes.size)
    }

    /** 没有可加密字段时返回 null，调用方透传原类。 */
    @Test
    fun returnsNullWhenNothingToDo() {
        assertEquals(null, StaticStringValueEncryptor.rewrite(classWithSecret().let {
            ImmutableClassDef(
                it.type, it.accessFlags, it.superclass, it.interfaces, it.sourceFile,
                it.annotations, emptyList(), it.instanceFields,
                it.directMethods, it.virtualMethods,
            )
        }, config))
    }
}
