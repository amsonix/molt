package io.github.amsonix.molt.internal.bundle

import io.github.amsonix.molt.internal.rename.RenameMapping
import org.jf.dexlib2.iface.Annotation
import org.jf.dexlib2.iface.AnnotationElement
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.value.ArrayEncodedValue
import org.jf.dexlib2.iface.value.EncodedValue
import org.jf.dexlib2.iface.value.StringEncodedValue
import org.jf.dexlib2.immutable.ImmutableAnnotation
import org.jf.dexlib2.immutable.ImmutableAnnotationElement
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.value.ImmutableArrayEncodedValue
import org.jf.dexlib2.immutable.value.ImmutableStringEncodedValue

/**
 * 同步 `kotlin.Metadata` 里的旧类名。
 *
 * 为什么需要：组件/View 被改名后，它的 `kotlin.Metadata` 注解里仍保留**原始全限定名**
 * （实测 `La9/uz9/u6;` 的 `d2` 里有 `com.example.app.accountdelete`）。
 * 后果两条：
 * 1. 旧类名从注解里原样泄漏，等于改名白做；
 * 2. 依赖 Kotlin 元数据的反射 / 序列化框架会读到查不到的旧名。
 *
 * 为什么可以安全改写：实测泄漏只出现在 **`d2`**（明文字符串数组）与 `pn`（包名），
 * **不在 `d1`**（protobuf 字节串）。而 `d1` 通过**下标**引用 `d2`，
 * 所以替换 `d2` 里的字符串不会破坏 `d1` 的结构。
 *
 * 保守策略：
 * - 只替换「精确等于某个改名类 FQN」的字符串；
 * - 包名只在**所有**映射到该包的目标包一致时才替换；
 * - 其余一律不动，交给调用方统计并告警 —— 宁可漏改也不猜。
 */
internal object KotlinMetadataRewriter {

    const val METADATA_DESCRIPTOR = "Lkotlin/Metadata;"

    /** 一个类的改写结果。 */
    data class Outcome(
        val classDef: ClassDef,
        val rewritten: Int,
        /** 改写后仍包含某个已改名类原始包名的 `d2` 条目，用于构建期告警。 */
        val residual: List<String>,
    )

    fun rewrite(classDef: ClassDef, mapping: RenameMapping): Outcome {
        if (mapping.entries().isEmpty()) return Outcome(classDef, 0, emptyList())
        val annotations = classDef.annotations
        if (annotations.isEmpty()) return Outcome(classDef, 0, emptyList())
        if (annotations.none { it.type == METADATA_DESCRIPTOR }) return Outcome(classDef, 0, emptyList())

        var rewrittenCount = 0
        val residuals = mutableListOf<String>()
        val newAnnotations = annotations.map { annotation ->
            if (annotation.type != METADATA_DESCRIPTOR) {
                return@map annotation
            }
            var changed = false
            val elements = annotation.elements.map { element ->
                val newValue = rewriteValue(element, mapping) {
                    rewrittenCount++
                    changed = true
                } ?: return@map element
                ImmutableAnnotationElement(element.name, newValue)
            }
            if (changed) {
                ImmutableAnnotation(annotation.visibility, annotation.type, elements)
            } else {
                annotation
            }
        }

        // 改写不动的残留：说明 d2 里还有某个已改名类的原始包名，需要调用方告警。
        newAnnotations.forEach { annotation ->
            if (annotation.type != METADATA_DESCRIPTOR) return@forEach
            annotation.elements.forEach { element ->
                if (element.name != "d2") return@forEach
                val array = element.value as? ArrayEncodedValue ?: return@forEach
                array.value.forEach { value ->
                    val text = (value as? StringEncodedValue)?.value ?: return@forEach
                    if (containsOriginalPackage(text, mapping)) residuals += text
                }
            }
        }

        if (rewrittenCount == 0) return Outcome(classDef, 0, residuals)

        val replaced = ImmutableClassDef(
            classDef.type,
            classDef.accessFlags,
            classDef.superclass,
            classDef.interfaces,
            classDef.sourceFile,
            newAnnotations,
            classDef.staticFields,
            classDef.instanceFields,
            classDef.directMethods,
            classDef.virtualMethods,
        )
        return Outcome(replaced, rewrittenCount, residuals)
    }

    private inline fun rewriteValue(
        element: AnnotationElement,
        mapping: RenameMapping,
        onRewritten: () -> Unit,
    ): EncodedValue? {
        return when (val value = element.value) {
            is ArrayEncodedValue -> {
                var any = false
                val items = value.value.map { item ->
                    val text = (item as? StringEncodedValue)?.value
                    if (text == null) return@map item
                    val mapped = mapMetadataString(text, mapping)
                    if (mapped != null) {
                        any = true
                        onRewritten()
                        ImmutableStringEncodedValue(mapped) as EncodedValue
                    } else {
                        item
                    }
                }
                if (any) ImmutableArrayEncodedValue(items) else null
            }

            is StringEncodedValue -> {
                // `pn`（包名）走这里
                if (element.name != "pn") return null
                val mapped = mapMetadataString(value.value, mapping) ?: return null
                onRewritten()
                ImmutableStringEncodedValue(mapped)
            }

            else -> null
        }
    }

    /**
     * 把一个元数据字符串映射成新名字；无法安全映射时返回 null。
     *
     * 两种可映射形态：
     * 1. **精确类名**：`a.b.C` → 映射表里就有它；
     * 2. **包名**：只有当所有「以它开头」的映射目标收敛到同一个包时才换。
     */
    internal fun mapMetadataString(text: String, mapping: RenameMapping): String? {
        if (text.isEmpty()) return null

        // 0. 真机产物里 d2 存的是 **JVM 描述符**（`Lcom/x/Foo;`），也可能夹在签名里
        //    （`()Lcom/x/Bar;`）。先把其中每个描述符映射掉。
        val descriptorRewritten = rewriteDescriptors(text, mapping)
        if (descriptorRewritten != text) return descriptorRewritten

        // 1. 精确类名（含内部类，resolve 自带 `$` 回退）
        mapping.resolve(text)?.let { return it }

        // 2. 包名：收集所有以 "<text>." 开头的映射，看目标包是否唯一
        val prefix = "$text."
        var targetPackage: String? = null
        var ambiguous = false
        for (entry in mapping.entries()) {
            if (!entry.original.startsWith(prefix)) continue
            val mappedPackage = entry.obfuscated.substringBeforeLast('.', "")
            if (mappedPackage.isEmpty()) continue
            if (targetPackage == null) {
                targetPackage = mappedPackage
            } else if (targetPackage != mappedPackage) {
                ambiguous = true
                break
            }
        }
        return if (!ambiguous) targetPackage else null
    }

    private val DESCRIPTOR = Regex("""L([A-Za-z0-9_$/]+);""")

    /** 把字符串里出现的每个 `Lcom/x/Foo;` 描述符按映射表改写；没有命中则原样返回。 */
    private fun rewriteDescriptors(text: String, mapping: RenameMapping): String =
        DESCRIPTOR.replace(text) { match ->
            val dotName = match.groupValues[1].replace('/', '.')
            val mapped = mapping.resolve(dotName) ?: return@replace match.value
            "L" + mapped.replace('.', '/') + ";"
        }

    private fun containsOriginalPackage(text: String, mapping: RenameMapping): Boolean {
        for (entry in mapping.entries()) {
            val originalPackage = entry.original.substringBeforeLast('.', "")
            if (originalPackage.isEmpty()) continue
            // 条目本身就是包名，或它的前缀是包名 —— 两者都算残留
            if (text == originalPackage || text.startsWith("$originalPackage.")) return true
        }
        return false
    }
}
