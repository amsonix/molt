package io.github.amsonix.molt.internal.transform

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type

class ClassStringConstantsTest {

    @Test
    fun readsStringConstantsButNotNames() {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "p/Probe", null, "java/lang/Object", null)
        val annotation = writer.visitAnnotation("Lp/Marker;", true)
        annotation.visit("value", "annotation-only-secret")
        annotation.visitEnd()
        val fieldSecret = writer.visitField(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL,
            "secretName",
            "Ljava/lang/String;",
            null,
            "constant-value-secret",
        )
        fieldSecret.visitEnd()
        val constructor = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null)
        constructor.visitCode()
        constructor.visitVarInsn(Opcodes.ALOAD, 0)
        constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
        constructor.visitInsn(Opcodes.RETURN)
        constructor.visitMaxs(1, 1)
        constructor.visitEnd()
        val method = writer.visitMethod(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "secretName",
            "()Ljava/lang/String;",
            null,
            null,
        )
        method.visitCode()
        method.visitLdcInsn("ldc-secret")
        method.visitInsn(Opcodes.ARETURN)
        method.visitMaxs(1, 0)
        method.visitEnd()
        val methodWithConcat = writer.visitMethod(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "concat",
            "(Ljava/lang/String;)Ljava/lang/String;",
            null,
            null,
        )
        methodWithConcat.visitCode()
        methodWithConcat.visitVarInsn(Opcodes.ALOAD, 0)
        val bsm = org.objectweb.asm.Handle(
            Opcodes.H_INVOKESTATIC,
            "java/lang/invoke/StringConcatFactory",
            "makeConcatWithConstants",
            "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;",
            false,
        )
        methodWithConcat.visitInvokeDynamicInsn(
            "makeConcatWithConstants",
            "(Ljava/lang/String;)Ljava/lang/String;",
            bsm,
            "prefix \u0001 suffix",
        )
        methodWithConcat.visitInsn(Opcodes.ARETURN)
        methodWithConcat.visitMaxs(2, 1)
        methodWithConcat.visitEnd()
        writer.visitEnd()

        val strings = ClassStringConstants.read(writer.toByteArray())

        assertTrue("annotation value must be included", "annotation-only-secret" in strings)
        assertTrue("field ConstantValue must be included", "constant-value-secret" in strings)
        assertTrue("LDC must be included", "ldc-secret" in strings)
        assertTrue("invokedynamic string arguments must be included", "prefix \u0001 suffix" in strings)
        assertFalse("class/field/method names must not be included", "p/Probe" in strings)
        assertFalse("method names must not be included", "<init>" in strings)
        assertFalse("field names must not be included", "secretName" in strings)
    }
}
