package io.github.amsonix.molt

import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class MoltObfuscateCffTaskTest {

    private fun classWithOneMethod(internalName: String): ByteArray {
        val node = ClassNode()
        node.version = Opcodes.V17
        node.access = Opcodes.ACC_PUBLIC
        node.name = internalName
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
        method.maxLocals = 1
        method.maxStack = 1
        node.methods.add(method)
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        node.accept(writer)
        return writer.toByteArray()
    }

    private fun classWithLoopMethod(internalName: String): ByteArray {
        val node = ClassNode()
        node.version = Opcodes.V17
        node.access = Opcodes.ACC_PUBLIC
        node.name = internalName
        node.superName = "java/lang/Object"
        val method = MethodNode(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            "run",
            "(I)I",
            null,
            null,
        )
        val head = LabelNode()
        val end = LabelNode()
        method.instructions.add(InsnNode(Opcodes.ICONST_0))
        method.instructions.add(VarInsnNode(Opcodes.ISTORE, 1))
        method.instructions.add(InsnNode(Opcodes.ICONST_0))
        method.instructions.add(VarInsnNode(Opcodes.ISTORE, 2))
        method.instructions.add(head)
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 2))
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
        method.instructions.add(JumpInsnNode(Opcodes.IF_ICMPGE, end))
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 2))
        method.instructions.add(InsnNode(Opcodes.IADD))
        method.instructions.add(VarInsnNode(Opcodes.ISTORE, 1))
        method.instructions.add(org.objectweb.asm.tree.IincInsnNode(2, 1))
        method.instructions.add(JumpInsnNode(Opcodes.GOTO, head))
        method.instructions.add(end)
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
        method.instructions.add(InsnNode(Opcodes.IRETURN))
        method.maxLocals = 3
        method.maxStack = 2
        node.methods.add(method)
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        node.accept(writer)
        return writer.toByteArray()
    }

    private fun runTask(
        root: File,
        inputClasses: List<String>,
        maxFlattenedMethods: Int,
        priorityClasses: List<String> = emptyList(),
        priorityPackages: List<String> = emptyList(),
        loopingClass: String? = null,
    ): MoltObfuscateCffTask {
        val inputJar = File(root, "project.jar")
        ZipOutputStream(inputJar.outputStream()).use { zip ->
            inputClasses.forEach { internalName ->
                zip.putNextEntry(ZipEntry("$internalName.class"))
                zip.write(
                    if (internalName == loopingClass) {
                        classWithLoopMethod(internalName)
                    } else {
                        classWithOneMethod(internalName)
                    },
                )
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("META-INF/test.txt"))
            zip.write("kept".toByteArray())
            zip.closeEntry()
        }

        val project = ProjectBuilder.builder().withProjectDir(root).build()
        val task = project.tasks.register("cffTest", MoltObfuscateCffTask::class.java).get()
        task.cffEnabled.set(true)
        task.includeClasses.set(emptyList())
        task.includePackages.set(listOf("fixture/"))
        task.excludePackages.set(emptyList())
        task.flattenedClassesFile.set(
            project.layout.file(project.provider { File(root, "flattened-classes.txt") }).get(),
        )
        task.excludeMethods.set(emptyList())
        task.maxInstructions.set(1000)
        task.maxBlocks.set(100)
        task.skipLoops.set(false)
        task.maxFlattenedMethods.set(maxFlattenedMethods)
        task.priorityClasses.set(priorityClasses)
        task.priorityPackages.set(priorityPackages)
        task.inputJars.set(
            listOf(project.layout.file(project.provider { inputJar }).get()),
        )
        task.inputDirs.set(emptyList())
        task.outputJar.set(
            project.layout.file(project.provider { File(root, "classes.jar") }).get(),
        )
        task.run()
        return task
    }

    @Test
    fun priorityClassWinsWhenTheBudgetIsOneMethod() {
        val root = Files.createTempDirectory("molt-cff-priority").toFile()
        try {
            val task = runTask(
                root,
                inputClasses = listOf("fixture/Business", "fixture/Priority"),
                maxFlattenedMethods = 1,
                priorityClasses = listOf("fixture.Priority"),
            )

            assertEquals(
                listOf("fixture/Priority"),
                task.flattenedClassesFile.get().asFile.readLines().filter { it.isNotEmpty() },
            )
            ZipFile(File(root, "classes.jar")).use { zip ->
                assertNotNull(zip.getEntry("META-INF/test.txt"))
                assertNotNull(zip.getEntry("fixture/Business.class"))
                assertNotNull(zip.getEntry("fixture/Priority.class"))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun loopingBusinessClassIsChosenBeforeAnAlphabeticallyEarlierSimpleClass() {
        val root = Files.createTempDirectory("molt-cff-loops").toFile()
        try {
            val task = runTask(
                root,
                inputClasses = listOf("fixture/Simple", "fixture/Looped"),
                maxFlattenedMethods = 1,
                loopingClass = "fixture/Looped",
            )

            assertEquals(
                listOf("fixture/Looped"),
                task.flattenedClassesFile.get().asFile.readLines().filter { it.isNotEmpty() },
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun generatedClassIsDeprioritizedWithoutBeingExcluded() {
        val root = Files.createTempDirectory("molt-cff-generated").toFile()
        try {
            val task = runTask(
                root,
                inputClasses = listOf("fixture/R\$id", "fixture/Business"),
                maxFlattenedMethods = 1,
            )

            assertEquals(
                listOf("fixture/Business"),
                task.flattenedClassesFile.get().asFile.readLines().filter { it.isNotEmpty() },
            )
            ZipFile(File(root, "classes.jar")).use { zip ->
                assertNotNull("generated class must still be copied", zip.getEntry("fixture/R\$id.class"))
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
