package io.github.amsonix.molt.internal.cff

import org.junit.Assert.assertEquals
import org.junit.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode

class CffClassTransformerTest {

    private fun classBytesOf(node: ClassNode): ByteArray {
        val w = org.objectweb.asm.ClassWriter(0)
        node.accept(w)
        return w.toByteArray()
    }

    private fun fixture(): ByteArray {
        val node = ClassNode()
        node.version = Opcodes.V17
        node.access = Opcodes.ACC_PUBLIC
        node.name = "fixture/CffFixture"
        node.superName = "java/lang/Object"
        val method = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "run",
            "(I)I",
            null,
            null,
        )
        val elseLabel = LabelNode()
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
        method.instructions.add(JumpInsnNode(Opcodes.IFGE, elseLabel))
        method.instructions.add(InsnNode(Opcodes.ICONST_0))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        method.instructions.add(elseLabel)
        method.instructions.add(InsnNode(Opcodes.ICONST_1))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        node.methods.add(method)

        val local = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "local",
            "(I)I",
            null,
            null,
        )
        val skip = LabelNode()
        local.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
        local.instructions.add(InsnNode(Opcodes.ICONST_1))
        local.instructions.add(InsnNode(Opcodes.IADD))
        local.instructions.add(VarInsnNode(Opcodes.ISTORE, 1))
        local.instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
        local.instructions.add(JumpInsnNode(Opcodes.IFLE, skip))
        local.instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
        local.instructions.add(InsnNode(Opcodes.IRETURN))
        local.instructions.add(skip)
        local.instructions.add(InsnNode(Opcodes.ICONST_0))
        local.instructions.add(InsnNode(Opcodes.IRETURN))
        node.methods.add(local)

        val loop = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "loop",
            "(I)I",
            null,
            null,
        )
        val head = LabelNode()
        val end = LabelNode()
        loop.instructions.add(InsnNode(Opcodes.ICONST_0))
        loop.instructions.add(VarInsnNode(Opcodes.ISTORE, 1))
        loop.instructions.add(InsnNode(Opcodes.ICONST_0))
        loop.instructions.add(VarInsnNode(Opcodes.ISTORE, 2))
        loop.instructions.add(head)
        loop.instructions.add(VarInsnNode(Opcodes.ILOAD, 2))
        loop.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
        loop.instructions.add(JumpInsnNode(Opcodes.IF_ICMPGE, end))
        loop.instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
        loop.instructions.add(VarInsnNode(Opcodes.ILOAD, 2))
        loop.instructions.add(InsnNode(Opcodes.IADD))
        loop.instructions.add(VarInsnNode(Opcodes.ISTORE, 1))
        loop.instructions.add(org.objectweb.asm.tree.IincInsnNode(2, 1))
        loop.instructions.add(JumpInsnNode(Opcodes.GOTO, head))
        loop.instructions.add(end)
        loop.instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
        loop.instructions.add(InsnNode(Opcodes.IRETURN))
        node.methods.add(loop)

        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        node.accept(writer)
        return writer.toByteArray()
    }

    private fun invoke(bytes: ByteArray, arg: Int): Int {
        val loader = object : ClassLoader() {
            fun define(): Class<*> = defineClass("fixture.CffFixture", bytes, 0, bytes.size)
        }
        val method = loader.define().getMethod("run", Int::class.javaPrimitiveType)
        return method.invoke(null, arg) as Int
    }

    @Test
    fun flattensAndPreservesSemantics() {
        val result = CffClassTransformer.transform(fixture(), setOf("fixture/CffFixture"))

        assertEquals(3, result.methods)
        assertEquals(0, invoke(result.bytes, -1))
        assertEquals(1, invoke(result.bytes, 1))
    }

    private fun invokeLocal(bytes: ByteArray, arg: Int): Int {
        val loader = object : ClassLoader() {
            fun define(): Class<*> = defineClass("fixture.CffFixture", bytes, 0, bytes.size)
        }
        val method = loader.define().getMethod("local", Int::class.javaPrimitiveType)
        return method.invoke(null, arg) as Int
    }

    @Test
    fun flattensMethodWithLocals() {
        val result = CffClassTransformer.transform(fixture(), setOf("fixture/CffFixture"))

        assertEquals(3, result.methods)
        assertEquals(6, invokeLocal(result.bytes, 5))
        assertEquals(0, invokeLocal(result.bytes, -5))
    }

    @Test
    fun respectsInstructionBudget() {
        val result = CffClassTransformer.transform(
            fixture(),
            setOf("fixture/CffFixture"),
            emptyList(),
            maxInstructions = 3,
        )

        assertEquals(0, result.methods)
    }

    @Test
    fun excludeMethodsSkipsMatchingMethod() {
        val input = fixture()
        val result = CffClassTransformer.transform(
            input,
            setOf("fixture/CffFixture"),
            listOf(Regex("CffFixture#run")),
        )

        assertEquals(2, result.methods)
    }

    @Test
    fun leavesClassesOutsideIncludeListUntouched() {
        val input = fixture()
        val result = CffClassTransformer.transform(input, setOf("other/Class"))

        assertEquals(0, result.methods)
        assertEquals(input, result.bytes)
    }
}
