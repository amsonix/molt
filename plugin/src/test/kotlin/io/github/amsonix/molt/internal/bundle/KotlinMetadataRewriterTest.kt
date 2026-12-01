package io.github.amsonix.molt.internal.bundle

import io.github.amsonix.molt.internal.rename.RenameMapping
import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.AnnotationVisibility
import org.jf.dexlib2.immutable.ImmutableAnnotation
import org.jf.dexlib2.immutable.ImmutableAnnotationElement
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.value.ImmutableArrayEncodedValue
import org.jf.dexlib2.immutable.value.ImmutableIntEncodedValue
import org.jf.dexlib2.immutable.value.ImmutableStringEncodedValue
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.value.ArrayEncodedValue
import org.jf.dexlib2.iface.value.StringEncodedValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `kotlin.Metadata` 同步改名。
 *
 * 问题来自真机产物实测：组件改名成 `La9/uz9/u6;` 后，它的 `kotlin.Metadata.d2`
 * 里仍然保留 `com.example.app.accountdelete`，旧类名从注解泄漏。
 * 实测泄漏只出现在 `d2` / `pn`，**不在 `d1`**；而 `d1` 用**下标**引用 `d2`，
 * 所以替换 `d2` 字符串不会破坏 `d1` 结构。
 */
class KotlinMetadataRewriterTest {

    private val originalFqn = "com.example.lib.LibraryActivity"
    private val originalPackage = "com.example.lib"
    private val newFqn = "zz.aa.LibraryActivity"
    private val newPackage = "zz.aa"

    private fun mapping(vararg pairs: Pair<String, String>) =
        RenameMapping.fromForward(pairs.toMap())

    /** 造一个带 kotlin.Metadata 的类；d1 只是占位字节串，重点在 d2。 */
    private fun classWithMetadata(
        descriptor: String,
        d2: List<String>,
        pn: String? = null,
    ): ClassDef {
        val elements = mutableListOf(
            ImmutableAnnotationElement("k", ImmutableIntEncodedValue(1)),
            ImmutableAnnotationElement("mv", ImmutableArrayEncodedValue(listOf(ImmutableIntEncodedValue(1)))),
            ImmutableAnnotationElement(
                "d1",
                ImmutableArrayEncodedValue(listOf(ImmutableStringEncodedValue("\u0001\u0002binary-blob"))),
            ),
            ImmutableAnnotationElement(
                "d2",
                ImmutableArrayEncodedValue(d2.map { ImmutableStringEncodedValue(it) }),
            ),
        )
        if (pn != null) {
            elements += ImmutableAnnotationElement("pn", ImmutableStringEncodedValue(pn))
        }
        val annotation = ImmutableAnnotation(AnnotationVisibility.RUNTIME, "Lkotlin/Metadata;", elements)
        return ImmutableClassDef(
            descriptor,
            AccessFlags.PUBLIC.value,
            "Ljava/lang/Object;",
            null,
            null,
            listOf(annotation),
            emptyList(),
            emptyList(),
            emptyList(),
            emptyList(),
        )
    }

    private fun d2Of(classDef: ClassDef): List<String> {
        val annotation = classDef.annotations.first { it.type == "Lkotlin/Metadata;" }
        val element = annotation.elements.first { it.name == "d2" }
        val array = element.value as ArrayEncodedValue
        return array.value.map { (it as StringEncodedValue).value }
    }

    private fun d1Of(classDef: ClassDef): List<String> {
        val annotation = classDef.annotations.first { it.type == "Lkotlin/Metadata;" }
        val element = annotation.elements.first { it.name == "d1" }
        val array = element.value as ArrayEncodedValue
        return array.value.map { (it as StringEncodedValue).value }
    }

    @Test
    fun rewritesExactClassFqnInD2() {
        val input = classWithMetadata(
            "Lzz/aa/LibraryActivity;",
            listOf(originalPackage, originalFqn, "kotlin.Metadata"),
        )
        val outcome = KotlinMetadataRewriter.rewrite(
            input,
            mapping(originalFqn to newFqn),
        )

        val d2 = d2Of(outcome.classDef)
        assertFalse("d2 里不得再有原始全限定名: $d2", d2.any { it == originalFqn })
        assertTrue("d2 里应出现新全限定名: $d2", d2.any { it == newFqn })
        assertTrue("改写计数应 > 0", outcome.rewritten > 0)
    }

    @Test
    fun rewritesUnambiguousPackageInD2() {
        val input = classWithMetadata(
            "Lzz/aa/LibraryActivity;",
            listOf(originalPackage, "Other", "kotlin.Metadata"),
        )
        val outcome = KotlinMetadataRewriter.rewrite(
            input,
            mapping(
                originalFqn to newFqn,
                "$originalPackage.LibraryView" to "$newPackage.LibraryView",
            ),
        )

        val d2 = d2Of(outcome.classDef)
        assertFalse("包名条目应被替换: $d2", d2.any { it == originalPackage })
        assertTrue("包名应映射到新包: $d2", d2.any { it == newPackage })
        assertTrue("与包名无关的条目不能被改: $d2", d2.contains("Other"))
    }

    /**
     * 同一原始包下的类被拆到**不同**目标包时，包名条目无法安全推断 —— 必须保持原样，
     * 并在 residual 里报告，由调用方告警。宁可漏改也不猜。
     */
    @Test
    fun keepsAmbiguousPackageAndReportsResidual() {
        val input = classWithMetadata(
            "Lzz/aa/LibraryActivity;",
            listOf(originalPackage, "Other"),
        )
        val outcome = KotlinMetadataRewriter.rewrite(
            input,
            mapping(
                originalFqn to newFqn,
                "$originalPackage.LibraryView" to "yy.bb.LibraryView",
            ),
        )

        val d2 = d2Of(outcome.classDef)
        assertTrue("歧义包名必须原样保留: $d2", d2.contains(originalPackage))
        assertTrue("必须报告残留: ${outcome.residual}", outcome.residual.contains(originalPackage))
    }

    /** 反向断言：不做改写（映射为空）时原始名必须还在 —— 证明前面的断言真的在检查 d2。 */
    @Test
    fun leavesNamesUntouchedWithoutMapping() {
        val input = classWithMetadata(
            "Lzz/aa/LibraryActivity;",
            listOf(originalPackage, originalFqn),
        )
        val outcome = KotlinMetadataRewriter.rewrite(input, mapping())

        assertEquals(0, outcome.rewritten)
        assertEquals(listOf(originalPackage, originalFqn), d2Of(outcome.classDef))
    }

    /** `d1` 是 protobuf 字节串，绝不能动 —— 它靠下标引用 d2。 */
    @Test
    fun neverTouchesD1() {
        val input = classWithMetadata(
            "Lzz/aa/LibraryActivity;",
            listOf(originalFqn),
        )
        val before = d1Of(input)
        val outcome = KotlinMetadataRewriter.rewrite(input, mapping(originalFqn to newFqn))
        assertEquals("d1 必须逐字节不变", before, d1Of(outcome.classDef))
    }

    // ---- 真机实测的形态：d2 里存的是 **JVM 描述符**，不是点号类名 ----

    @Test
    fun rewritesDescriptorFormInD2() {
        val originalDescriptor = "Lcom/example/lib/LibraryActivity;"
        val input = classWithMetadata(
            "Lzz/aa/LibraryActivity;",
            listOf(originalDescriptor, "kotlin.Metadata"),
        )
        val outcome = KotlinMetadataRewriter.rewrite(input, mapping(originalFqn to newFqn))

        val d2 = d2Of(outcome.classDef)
        assertFalse("描述符形态必须被改写: $d2", d2.any { it == originalDescriptor })
        assertTrue("应出现新描述符: $d2", d2.any { it == "Lzz/aa/LibraryActivity;" })
    }

    /** 方法签名里夹着描述符也要改，且不能破坏签名结构。 */
    @Test
    fun rewritesDescriptorInsideSignature() {
        val originalSignature = "()Lcom/example/lib/LibraryActivity;"
        val input = classWithMetadata("Lzz/aa/LibraryActivity;", listOf(originalSignature))
        val outcome = KotlinMetadataRewriter.rewrite(input, mapping(originalFqn to newFqn))

        assertEquals(listOf("()Lzz/aa/LibraryActivity;"), d2Of(outcome.classDef))
    }

    /** 未被改名的描述符必须原样保留（不能顺手改掉别的类）。 */
    @Test
    fun leavesUnmappedDescriptorsAlone() {
        val other = "Lcom/example/lib/LibraryViewModel;"
        val input = classWithMetadata("Lzz/aa/LibraryActivity;", listOf(other))
        val outcome = KotlinMetadataRewriter.rewrite(input, mapping(originalFqn to newFqn))

        assertEquals(listOf(other), d2Of(outcome.classDef))
        assertEquals(0, outcome.rewritten)
    }

    /** 内部类描述符走 `$` 回退：Outer 被改名，Outer$Inner 跟着改。 */
    @Test
    fun rewritesInnerClassDescriptor() {
        val input = classWithMetadata(
            "Lzz/aa/LibraryActivity;",
            listOf("Lcom/example/lib/LibraryActivity${'$'}Companion;"),
        )
        val outcome = KotlinMetadataRewriter.rewrite(input, mapping(originalFqn to newFqn))

        assertEquals(listOf("Lzz/aa/LibraryActivity${'$'}Companion;"), d2Of(outcome.classDef))
    }

    /** 没有 kotlin.Metadata 的类原样返回（避免无谓重建）。 */
    @Test
    fun returnsSameInstanceWhenNoMetadata() {
        val plain = ImmutableClassDef(
            "Lfoo/Bar;",
            AccessFlags.PUBLIC.value,
            "Ljava/lang/Object;",
            null,
            null,
            null,
            emptyList(),
            emptyList(),
            emptyList(),
            emptyList(),
        )
        val outcome = KotlinMetadataRewriter.rewrite(plain, mapping("foo.Bar" to "a.b"))
        assertTrue("应返回同一个实例", outcome.classDef === plain)
        assertEquals(0, outcome.rewritten)
    }
}
