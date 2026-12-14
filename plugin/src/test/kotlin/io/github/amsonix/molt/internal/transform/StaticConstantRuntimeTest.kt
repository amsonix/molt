package io.github.amsonix.molt.internal.transform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Opcodes.ACC_FINAL
import org.objectweb.asm.Opcodes.ACC_PUBLIC
import org.objectweb.asm.Opcodes.ACC_STATIC
import org.objectweb.asm.Opcodes.ACC_SUPER
import org.objectweb.asm.Opcodes.ASM9
import org.objectweb.asm.Opcodes.BIPUSH
import org.objectweb.asm.Opcodes.PUTSTATIC
import org.objectweb.asm.Opcodes.RETURN
import org.objectweb.asm.Opcodes.V1_8
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import javax.tools.ToolProvider

/**
 * `static final String` 的 ConstantValue 通道：**端到端运行时验证**。
 *
 * 为什么不用"检查字节码里没有明文"了事：上一次 D4 就是这么验的，单元测试全绿、
 * 明文也确实消失了，但加密根本没生效——它所在的层在五天前就被换掉了。
 * 所以这里必须把改写后的类**真正加载起来跑一遍**，从字段读回明文才算数。
 *
 * 解密类 `fog.F` 用的是 `StringEncryptor.fogDecryptMethodSource` 生成的**同一份源码**，
 * 不是测试里另写的一份解密逻辑——否则测的是测试自己。
 */
class StaticConstantRuntimeTest {

    private val key = intArrayOf(0x1111, 0x2222, 0x3333, 0x4444)
    private val seed = 7
    private val plain = "a static final secret 12345"

    private val config = StringEncryptionConfig(
        fogDescriptor = "Lfog/F;",
        key = key,
        encryptableR8Types = emptySet(),
        projectPackagePrefixes = listOf("p."),
        excludeClassPatterns = emptyList(),
        keepStrings = emptyList(),
    )

    /** 没有 `<clinit>` 的类：改写后必须新建一个，否则字段永远停在密文上。 */
    @Test
    fun encryptsConstantValueAndRestoresAtRuntime() {
        val visitor = transform(classWithConstant(withClinit = false))

        val constant = constantOf(visitor.bytes)
        assertNotNull("ConstantValue 属性应保留（值换成密文）", constant)
        assertNotEquals("初值不能还是明文", plain, constant)
        assertFalse("密文里不应残留明文片段", constant!!.contains("secret"))
        assertTrue("明文要进摘要清单，门禁才比对得到", visitor.encryptedPlaintexts.contains(plain))

        val cls = load(mapOf("p/Cfg" to visitor.bytes, "fog/F" to fogBytes()), "p.Cfg")
        assertEquals("运行时必须解回明文", plain, cls.getField("SECRET").get(null))
    }

    /** 已有 `<clinit>`：原有逻辑必须保留，且只能有一个 `<clinit>`。 */
    @Test
    fun keepsExistingClinitBehaviour() {
        val visitor = transform(classWithConstant(withClinit = true))
        assertEquals("不能出现第二个 <clinit>", 1, clinitCount(visitor.bytes))

        val cls = load(mapOf("p/Cfg" to visitor.bytes, "fog/F" to fogBytes()), "p.Cfg")
        assertEquals("原有 <clinit> 逻辑必须保留", 42, cls.getField("INIT").get(null))
        assertEquals("运行时必须解回明文", plain, cls.getField("SECRET").get(null))
    }

    /** 不走这条通道的类（enabled=false）原样透传，避免误伤依赖库。 */
    @Test
    fun disabledClassIsUntouched() {
        val input = classWithConstant(withClinit = false)
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        ClassReader(input).accept(StringEncryptVisitor(writer, config, config.fogDescriptor, false), 0)
        assertEquals(plain, constantOf(writer.toByteArray()))
    }

    private class Outcome(val bytes: ByteArray, val encryptedPlaintexts: Set<String>)

    private fun transform(input: ByteArray): Outcome {
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        val visitor = StringEncryptVisitor(writer, config, config.fogDescriptor, true)
        ClassReader(input).accept(visitor, 0)
        return Outcome(writer.toByteArray(), visitor.encryptedPlaintexts)
    }

    private fun classWithConstant(withClinit: Boolean): ByteArray {
        val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
        cw.visit(V1_8, ACC_PUBLIC or ACC_FINAL or ACC_SUPER, "p/Cfg", null, "java/lang/Object", null)
        cw.visitField(
            ACC_PUBLIC or ACC_STATIC or ACC_FINAL,
            "SECRET",
            "Ljava/lang/String;",
            null,
            plain,
        ).visitEnd()
        if (withClinit) {
            cw.visitField(ACC_PUBLIC or ACC_STATIC, "INIT", "I", null, null).visitEnd()
            val mv = cw.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null)
            mv.visitCode()
            mv.visitIntInsn(BIPUSH, 42)
            mv.visitFieldInsn(PUTSTATIC, "p/Cfg", "INIT", "I")
            mv.visitInsn(RETURN)
            mv.visitMaxs(0, 0)
            mv.visitEnd()
        }
        cw.visitEnd()
        return cw.toByteArray()
    }

    private fun constantOf(bytes: ByteArray): String? {
        var value: String? = null
        ClassReader(bytes).accept(object : ClassVisitor(ASM9) {
            override fun visitField(
                access: Int,
                name: String?,
                descriptor: String?,
                signature: String?,
                value0: Any?,
            ): FieldVisitor? {
                if (name == "SECRET") value = value0 as? String
                return null
            }
        }, 0)
        return value
    }

    private fun clinitCount(bytes: ByteArray): Int {
        var count = 0
        ClassReader(bytes).accept(object : ClassVisitor(ASM9) {
            override fun visitMethod(
                access: Int,
                name: String?,
                descriptor: String?,
                signature: String?,
                exceptions: Array<out String?>?,
            ): org.objectweb.asm.MethodVisitor? {
                if (name == "<clinit>") count++
                return null
            }
        }, 0)
        return count
    }

    /** 用生产端同一份源码生成解密类（不是测试里另写一套加解密）。 */
    private fun fogBytes(): ByteArray {
        val source = buildString {
            appendLine("package fog;")
            appendLine("public final class F {")
            appendLine(StringEncryptor.fogDecryptMethodSource(key, seed, 1))
            appendLine("}")
        }
        val dir = Files.createTempDirectory("molt-fog-").toFile()
        val src = File(dir, "fog/F.java")
        src.parentFile.mkdirs()
        src.writeText(source)

        val compiler = ToolProvider.getSystemJavaCompiler()
            ?: error("需要 JDK 才能编译 fog 夹具（当前运行在 JRE 上）")
        val errors = ByteArrayOutputStream()
        val rc = compiler.run(null, null, PrintStream(errors), "-d", dir.absolutePath, src.absolutePath)
        check(rc == 0) { "fog 源码编译失败：\n$errors" }
        return File(dir, "fog/F.class").readBytes()
    }

    private fun load(classes: Map<String, ByteArray>, className: String): Class<*> {
        val loader = object : ClassLoader(StaticConstantRuntimeTest::class.java.classLoader) {
            override fun findClass(name: String): Class<*> {
                // classes 的 key 是内部名（p/Cfg），JVM 传进来的是点号名（p.Cfg）。
                val bytes = classes[name.replace('.', '/')] ?: throw ClassNotFoundException(name)
                return defineClass(name, bytes, 0, bytes.size)
            }
        }
        return Class.forName(className, true, loader)
    }
}
