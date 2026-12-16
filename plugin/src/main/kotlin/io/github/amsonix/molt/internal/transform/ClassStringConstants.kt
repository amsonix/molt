package io.github.amsonix.molt.internal.transform

import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type

/**
 * Collects the **string-constant** entries a class exposes: LDC / invokedynamic / ConstantValue
 * and annotation values, recursively.
 *
 * Deliberately excludes class, field and method names, descriptors, signatures and local
 * variable names. An all-UTF8 constant-pool walk reports `<init>`, `<this>` and local variable
 * names as "residual plaintext" because those are also CONSTANT_Utf8 entries; they are not
 * strings the encryptor can or should encrypt.
 */
internal object ClassStringConstants {

    fun read(bytes: ByteArray): Set<String> {
        val result = LinkedHashSet<String>()
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visitAnnotation(descriptor: String?, visible: Boolean): AnnotationVisitor? =
                    annotationVisitor(result)

                override fun visitTypeAnnotation(
                    typeRef: Int,
                    typePath: org.objectweb.asm.TypePath?,
                    descriptor: String?,
                    visible: Boolean,
                ): AnnotationVisitor? = annotationVisitor(result)

                override fun visitField(
                    access: Int,
                    name: String?,
                    descriptor: String?,
                    signature: String?,
                    value: Any?,
                ): FieldVisitor? {
                    collect(value, result)
                    return object : FieldVisitor(Opcodes.ASM9) {
                        override fun visitAnnotation(descriptor: String?, visible: Boolean): AnnotationVisitor? =
                            annotationVisitor(result)

                        override fun visitTypeAnnotation(
                            typeRef: Int,
                            typePath: org.objectweb.asm.TypePath?,
                            descriptor: String?,
                            visible: Boolean,
                        ): AnnotationVisitor? = annotationVisitor(result)
                    }
                }

                override fun visitMethod(
                    access: Int,
                    name: String?,
                    descriptor: String?,
                    signature: String?,
                    exceptions: Array<out String?>?,
                ): MethodVisitor = object : MethodVisitor(Opcodes.ASM9) {
                    override fun visitAnnotation(descriptor: String?, visible: Boolean): AnnotationVisitor? =
                        annotationVisitor(result)

                    override fun visitTypeAnnotation(
                        typeRef: Int,
                        typePath: org.objectweb.asm.TypePath?,
                        descriptor: String?,
                        visible: Boolean,
                    ): AnnotationVisitor? = annotationVisitor(result)

                    override fun visitParameterAnnotation(
                        parameter: Int,
                        descriptor: String?,
                        visible: Boolean,
                    ): AnnotationVisitor? = annotationVisitor(result)

                    override fun visitAnnotationDefault(): AnnotationVisitor? = annotationVisitor(result)

                    override fun visitLdcInsn(value: Any?) {
                        collect(value, result)
                    }

                    override fun visitInvokeDynamicInsn(
                        name: String?,
                        descriptor: String?,
                        bootstrapMethodHandle: org.objectweb.asm.Handle?,
                        vararg bootstrapMethodArguments: Any?,
                    ) {
                        bootstrapMethodArguments.forEach { collect(it, result) }
                    }
                }
            },
            ClassReader.SKIP_DEBUG,
        )
        return result
    }

    private fun annotationVisitor(result: MutableSet<String>): AnnotationVisitor =
        object : AnnotationVisitor(Opcodes.ASM9) {
            override fun visit(name: String?, value: Any?) {
                collect(value, result)
            }

            override fun visitAnnotation(name: String?, descriptor: String?): AnnotationVisitor =
                annotationVisitor(result)

            override fun visitArray(name: String?): AnnotationVisitor = annotationVisitor(result)
        }

    private fun collect(value: Any?, result: MutableSet<String>) {
        when (value) {
            is String -> result += value
            is Array<*> -> value.forEach { collect(it, result) }
            is ConstantDynamic -> {
                for (i in 0 until value.bootstrapMethodArgumentCount) {
                    collect(value.getBootstrapMethodArgument(i), result)
                }
            }
            is Type -> Unit
        }
    }
}
