package io.github.amsonix.molt.internal.aar

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/** 合并阶段用的最小 XML 工具：非命名空间感知，保留 `android:` / `tools:` 这类字面属性名。 */
internal object AarXml {

    private val factory: DocumentBuilderFactory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = false
        isExpandEntityReferences = false
        isXIncludeAware = false
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
    }

    fun newDocument(): Document = synchronized(factory) { factory.newDocumentBuilder().newDocument() }

    fun parse(bytes: ByteArray): Document = synchronized(factory) {
        factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }

    fun toBytes(document: Document): ByteArray {
        val transformer = TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "utf-8")
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no")
            setOutputProperty(OutputKeys.INDENT, "no")
        }
        val writer = StringWriter()
        transformer.transform(DOMSource(document), StreamResult(writer))
        return writer.toString().toByteArray(Charsets.UTF_8)
    }

    fun childElements(parent: Element): List<Element> {
        val out = mutableListOf<Element>()
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node is Element) out += node
        }
        return out
    }

    private val FILE_RESOURCE_TYPES = setOf(
        "anim", "animator", "color", "drawable", "font", "interpolator", "layout",
        "menu", "mipmap", "navigation", "raw", "transition", "xml",
    )

    /** values.xml 里一个顶层元素对应的资源名（`type/name`）；无法识别时返回 null。 */
    fun valuesResourceKey(element: Element): String? {
        val type = when (element.tagName) {
            "string", "color", "dimen", "bool", "integer", "fraction", "drawable", "id",
            "plurals", "attr", "style", "array",
            -> element.tagName
            "string-array", "integer-array" -> "array"
            "declare-styleable" -> "styleable"
            "item" -> element.getAttribute("type").takeIf { it.isNotBlank() && !it.contains(':') } ?: return null
            else -> return null
        }
        val name = element.getAttribute("name")
        if (name.isBlank()) return null
        return "$type/$name"
    }

    /** 该资源类型是否以"文件"形式存在（drawable / layout …），而不是 values 里的一条声明。 */
    fun isFileResourceType(type: String): Boolean = type in FILE_RESOURCE_TYPES

    /** `res/<type>[-qual]/<name>.<ext>` 对应的资源名。 */
    fun fileResourceKey(path: String): String? {
        val segments = path.split('/')
        if (segments.size < 3 || segments[0] != "res") return null
        val type = segments[1].substringBefore('-')
        if (type.startsWith("values") || type !in FILE_RESOURCE_TYPES) return null
        val fileName = segments.last()
        // nine-patch 的扩展名是 .9.png，资源名仍然是 foo（R.txt 里也是 foo）
        val name = if (fileName.endsWith(".9.png")) {
            fileName.removeSuffix(".9.png")
        } else {
            fileName.substringBeforeLast('.', fileName)
        }
        if (name.isBlank()) return null
        return "$type/$name"
    }

    /** 元素的内容签名：标签名 + 排序后的属性 + 文本。用于判断两个声明是否等价。 */
    fun signature(element: Element): String = buildString {
        append('<').append(element.tagName)
        val attributes = element.attributes
        val parts = ArrayList<String>(attributes.length)
        for (i in 0 until attributes.length) {
            val attr = attributes.item(i)
            parts += "${attr.nodeName}=${attr.nodeValue}"
        }
        parts.sort()
        if (parts.isNotEmpty()) append(' ').append(parts.joinToString(" "))
        append('>')
        append(element.textContent.trim())
    }
}
