package io.github.amsonix.molt.internal.aar

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File

/**
 * `res/values*` 的**按 name 粒度**合并。
 *
 * 不能按文件路径合并：两个模块各自的 `res/values/values.xml` 里放的是不同资源，
 * 直接按路径覆盖会丢资源。所以按 `(qualifier, type/name)` 归并。
 */
internal class AarResValuesMerger(
    private val policy: AarResourceConflictPolicy,
    private val report: AarMergeReport,
) {
    private data class Key(val qualifier: String, val resourceKey: String)

    private data class Slot(val element: Element, val signature: String, val source: String)

    private val slots = LinkedHashMap<Key, Slot>()
    private val documents = mutableListOf<Document>()

    /** 记录所有出现过的资源名（含被保留的那一条），供 R.txt / 自检使用。 */
    val resourceNames: Set<String> get() = slots.keys.mapTo(linkedSetOf()) { it.resourceKey }

    fun add(sourceLabel: String, path: String, bytes: ByteArray) {
        val qualifier = qualifierOf(path)
        val document = AarXml.parse(bytes)
        val root = document.documentElement ?: run {
            report.note("$sourceLabel: $path has no root element, skipped")
            return
        }
        if (root.tagName != "resources") {
            report.note("$sourceLabel: $path root is <${root.tagName}>, skipped")
            return
        }
        documents += document
        for (element in AarXml.childElements(root)) {
            val resourceKey = AarXml.valuesResourceKey(element)
            if (resourceKey == null) {
                report.note("$sourceLabel: skipped unknown values element <${element.tagName}> in $path")
                continue
            }
            val key = Key(qualifier, resourceKey)
            val signature = AarXml.signature(element)
            val existing = slots[key]
            if (existing == null) {
                slots[key] = Slot(element, signature, sourceLabel)
                continue
            }
            if (existing.signature == signature) continue
            if (policy == AarResourceConflictPolicy.FIRST_WINS) {
                report.overridden("${key.resourceKey} (${qualifierLabel(key.qualifier)}): ${sourceLabel} < ${existing.source}")
                continue
            }
            throw AarPackageBuildException(
                "资源冲突：${key.resourceKey}（${qualifierLabel(key.qualifier)}）在" +
                    " ${existing.source} 与 $sourceLabel 中定义不同。\n" +
                    "可在 molt { aarPackage { resourceConflictPolicy.set(\"hostWins\") } } 下改为" +
                    "按优先级取其一，或先消除重复定义。",
            )
        }
    }

    fun writeTo(resDir: File) {
        if (slots.isEmpty()) return
        val grouped = slots.entries.groupBy { it.key.qualifier }
        for ((qualifier, entries) in grouped.toSortedMap()) {
            val dir = File(resDir, if (qualifier.isEmpty()) "values" else "values-$qualifier")
            dir.mkdirs()
            val document = AarXml.newDocument()
            val root = document.createElement("resources")
            document.appendChild(root)
            entries
                .sortedWith(compareBy({ it.key.resourceKey.substringBefore('/') }, { it.key.resourceKey.substringAfter('/') }))
                .forEach { entry -> root.appendChild(document.importNode(entry.value.element, true)) }
            File(dir, "values.xml").writeBytes(AarXml.toBytes(document))
        }
    }

    private fun qualifierLabel(qualifier: String): String = qualifier.ifEmpty { "default" }

    private fun qualifierOf(path: String): String {
        val dirName = path.substringBeforeLast('/').substringAfterLast('/')
        return dirName.removePrefix("values").removePrefix("-")
    }
}
