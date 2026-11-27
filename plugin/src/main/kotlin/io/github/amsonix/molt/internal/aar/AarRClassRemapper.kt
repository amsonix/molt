package io.github.amsonix.molt.internal.aar

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.Remapper

/**
 * 把依赖模块对**自身 R** 的引用改写到入口 namespace。
 *
 * AAR 的 `classes.jar` 里没有 `R.class`（AGP 会剥离，由消费方按 `R.txt` 生成），
 * 所以这里改的是**引用**，不需要搬运定义。合并后消费方只按入口 namespace 生成一份 R，
 * 若不改写，`<depNs>/R$color` 在运行时会 NoClassDefFoundError。
 */
internal object AarRClassRemapper {

    /**
     * 只改 `<ns>/R` 与 `<ns>/R$*`，依赖的其它类仍留在自己的包名下。
     * 入参的 namespace 是点分形式（`com.example.res`），这里统一转成内部名（`com/example/res`）。
     */
    private class NamespaceRemapper(renames: Map<String, String>) : Remapper() {
        private val normalized: Map<String, String> =
            renames.entries.associate { it.key.replace('.', '/') to it.value.replace('.', '/') }

        override fun map(internalName: String): String {
            for ((from, to) in normalized) {
                if (internalName == "$from/R") return "$to/R"
                if (internalName.startsWith("${from}/R\$")) {
                    return to + internalName.substring(from.length)
                }
            }
            return internalName
        }
    }

    fun remap(bytes: ByteArray, renames: Map<String, String>): ByteArray {
        if (renames.isEmpty()) return bytes
        val reader = ClassReader(bytes)
        val writer = ClassWriter(0)
        reader.accept(ClassRemapper(writer, NamespaceRemapper(renames)), 0)
        return writer.toByteArray()
    }

    /** 意外出现在 AAR 里的 R 类是 pre-link 的陈旧产物，合并时应丢弃。 */
    fun isStaleRClass(entryName: String, namespaces: Collection<String>): Boolean =
        namespaces.any { ns ->
            entryName == "$ns/R.class" || entryName.startsWith("${ns}/R\$")
        }
}
