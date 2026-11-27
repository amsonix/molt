package io.github.amsonix.molt.internal.aar

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 单模块模式下的"未合并依赖类引用"检测。
 *
 * 关键在于"引用"不止方法调用：字段/方法的**描述符**、注解、`Foo.class` 字面量
 * 都构成引用，消费方一样会缺类。
 */
class AarPackageSelfCheckTest {

    private val unmerged = setOf("com.dep.UnmergedApi", "com.dep.AlsoUnmerged")

    @Test
    fun flagsReferenceThroughMethodCall() {
        val message = runCheck { cw ->
            cw.visitMethod(ACC_PUBLIC_STATIC, "call", "()V", null, null).apply {
                visitCode()
                visitMethodInsn(INVOKESTATIC, "com/dep/UnmergedApi", "run", "()V", false)
                visitInsn(RETURN)
                visitMaxs(0, 0)
                visitEnd()
            }
        }
        assertTrue("方法调用应被抓到：$message", message.contains("com.dep.UnmergedApi"))
    }

    @Test
    fun flagsReferenceThroughFieldDescriptor() {
        val message = runCheck { cw ->
            cw.visitField(ACC_PRIVATE, "dep", "Lcom/dep/UnmergedApi;", null, null).visitEnd()
        }
        assertTrue("字段类型应被抓到：$message", message.contains("com.dep.UnmergedApi"))
    }

    @Test
    fun flagsReferenceThroughMethodDescriptor() {
        val message = runCheck { cw ->
            cw.visitMethod(ACC_PUBLIC_STATIC, "take", "(Lcom/dep/UnmergedApi;)V", null, null).apply {
                visitCode()
                visitInsn(RETURN)
                visitMaxs(0, 0)
                visitEnd()
            }
        }
        assertTrue("方法参数类型应被抓到：$message", message.contains("com.dep.UnmergedApi"))
    }

    @Test
    fun flagsReferenceThroughClassLiteral() {
        val message = runCheck { cw ->
            cw.visitMethod(ACC_PUBLIC_STATIC, "literal", "()Ljava/lang/Class;", null, null).apply {
                visitCode()
                visitLdcInsn(Type.getObjectType("com/dep/UnmergedApi"))
                visitInsn(ARETURN)
                visitMaxs(0, 0)
                visitEnd()
            }
        }
        assertTrue("class 字面量应被抓到：$message", message.contains("com.dep.UnmergedApi"))
    }

    @Test
    fun flagsReferenceThroughAnnotation() {
        val message = runCheck { cw ->
            cw.visitAnnotation("Lcom/dep/UnmergedApi;", true).visitEnd()
            cw.visitMethod(ACC_PUBLIC_STATIC, "plain", "()V", null, null).apply {
                visitCode()
                visitInsn(RETURN)
                visitMaxs(0, 0)
                visitEnd()
            }
        }
        assertTrue("注解类型应被抓到：$message", message.contains("com.dep.UnmergedApi"))
    }

    @Test
    fun flagsReferenceThroughSuperClass() {
        val message = runCheck(assumeSuper = "com/dep/AlsoUnmerged") { cw ->
            cw.visitMethod(ACC_PUBLIC_STATIC, "plain", "()V", null, null).apply {
                visitCode()
                visitInsn(RETURN)
                visitMaxs(0, 0)
                visitEnd()
            }
        }
        assertTrue("父类应被抓到：$message", message.contains("com.dep.AlsoUnmerged"))
    }

    @Test
    fun doesNotFlagOwnReferences() {
        val message = runCheck { cw ->
            cw.visitField(ACC_PRIVATE, "own", "Lcom/shared/leaf/Own;", null, null).visitEnd()
            cw.visitMethod(ACC_PUBLIC_STATIC, "plain", "()V", null, null).apply {
                visitCode()
                visitInsn(RETURN)
                visitMaxs(0, 0)
                visitEnd()
            }
        }
        assertFalse("包内引用不应误报：$message", message.contains("com.dep"))
    }

    // ------------------------------------------------------------- helpers

    private fun runCheck(
        assumeSuper: String = "java/lang/Object",
        build: (ClassWriter) -> Unit,
    ): String {
        val dir = Files.createTempDirectory("molt-selfcheck-refs").toFile()
        val cw = ClassWriter(0)
        cw.visit(Opcodes.V1_8, ACC_PUBLIC, "com/shared/leaf/Own", null, assumeSuper, null)
        build(cw)
        cw.visitEnd()

        ZipOutputStream(File(dir, "classes.jar").outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("com/shared/leaf/Own.class"))
            zip.write(cw.toByteArray())
            zip.closeEntry()
        }
        File(dir, "R.txt").writeText("")

        return runCatching {
            AarPackageSelfCheck.verify(
                stageDir = dir,
                namespace = "com.shared.leaf",
                resourceNames = emptySet(),
                unmergedClassNames = unmerged,
            )
        }.exceptionOrNull()?.message.orEmpty()
    }

    private companion object {
        const val ACC_PUBLIC = Opcodes.ACC_PUBLIC
        const val ACC_PUBLIC_STATIC = Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC
        const val ACC_PRIVATE = Opcodes.ACC_PRIVATE
        const val INVOKESTATIC = Opcodes.INVOKESTATIC
        const val RETURN = Opcodes.RETURN
        const val ARETURN = Opcodes.ARETURN
    }
}
