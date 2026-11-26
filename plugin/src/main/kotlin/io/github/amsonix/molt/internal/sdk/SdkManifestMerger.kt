package io.github.amsonix.molt.internal.sdk

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * AAR manifest 合并。
 *
 * 规则：
 * - `package` 统一为入口 namespace（整包只有一个 namespace）
 * - `uses-sdk` 的 minSdk / targetSdk 取 **max**
 * - 组件按 `android:name` 去重，入口优先
 * - `android:authorities` 是进程级唯一标识，冲突直接失败（静默覆盖会在运行时崩）
 */
internal object SdkManifestMerger {

    private const val ATTR_NAME = "android:name"
    private const val ATTR_AUTHORITIES = "android:authorities"
    private const val ATTR_MIN_SDK = "android:minSdkVersion"
    private const val ATTR_TARGET_SDK = "android:targetSdkVersion"

    private val COMPONENT_TAGS = setOf("activity", "activity-alias", "service", "receiver", "provider")

    fun merge(
        entryNamespace: String,
        entryLabel: String,
        entryManifest: ByteArray,
        dependencies: List<Pair<String, ByteArray>>,
        report: SdkMergeReport,
    ): ByteArray {
        val document = SdkXml.parse(entryManifest)
        val root = document.documentElement
            ?: throw SdkPackageBuildException("$entryLabel: AndroidManifest.xml 没有根元素")

        root.setAttribute("package", entryNamespace)

        val parsedDeps = dependencies.map { (label, bytes) -> label to SdkXml.parse(bytes) }

        val application = findChild(root, "application") ?: run {
            val created = document.createElement("application")
            root.appendChild(created)
            created
        }

        for ((label, depDocument) in parsedDeps) {
            val depRoot = depDocument.documentElement ?: continue
            mergeManifestAttributes(root, depRoot)
            for (child in SdkXml.childElements(depRoot)) {
                when (child.tagName) {
                    "application" -> mergeApplication(document, application, label, child, report)
                    "uses-sdk" -> Unit // 单独按 max 合并
                    else -> mergeTopLevelChild(document, root, label, child, report)
                }
            }
        }

        mergeUsesSdk(document, root, entryLabel, entryManifest, parsedDeps)
        verifyAuthorities(application, report)
        return SdkXml.toBytes(document)
    }

    private fun mergeUsesSdk(
        document: Document,
        root: Element,
        entryLabel: String,
        entryManifest: ByteArray,
        dependencies: List<Pair<String, Document>>,
    ) {
        val sources = buildList {
            add(entryLabel to SdkXml.parse(entryManifest))
            addAll(dependencies)
        }
        val minSdk = mutableListOf<Int>()
        val targetSdk = mutableListOf<Int>()
        for ((label, document) in sources) {
            val usesSdk = document.documentElement?.let { findChild(it, "uses-sdk") } ?: continue
            usesSdk.getAttribute(ATTR_MIN_SDK).toIntOrNull()?.let { minSdk += it }
            usesSdk.getAttribute(ATTR_TARGET_SDK).toIntOrNull()?.let { targetSdk += it }
            @Suppress("UNUSED_EXPRESSION")
            label
        }
        if (minSdk.isEmpty() && targetSdk.isEmpty()) return

        val target = findChild(root, "uses-sdk") ?: run {
            val created = document.createElement("uses-sdk")
            root.insertBefore(created, root.firstChild)
            created
        }
        minSdk.maxOrNull()?.let { target.setAttribute(ATTR_MIN_SDK, it.toString()) }
        targetSdk.maxOrNull()?.let { target.setAttribute(ATTR_TARGET_SDK, it.toString()) }

        // 依赖里多余的 uses-sdk 已被统一到 root 的那一个上
        val stale = SdkXml.childElements(root).filter { it.tagName == "uses-sdk" && it !== target }
        stale.forEach { root.removeChild(it) }
    }

    private fun mergeManifestAttributes(target: Element, source: Element) {
        val attributes = source.attributes
        for (i in 0 until attributes.length) {
            val attr = attributes.item(i)
            if (attr.nodeName == "package") continue
            if (!target.hasAttribute(attr.nodeName)) {
                target.setAttribute(attr.nodeName, attr.nodeValue)
            }
        }
    }

    private fun mergeTopLevelChild(
        document: Document,
        root: Element,
        depLabel: String,
        child: Element,
        report: SdkMergeReport,
    ) {
        val key = elementKey(child)
        val existing = SdkXml.childElements(root).firstOrNull { elementKey(it) == key }
        if (existing == null) {
            root.appendChild(document.importNode(child, true))
            return
        }
        if (SdkXml.signature(existing) != SdkXml.signature(child)) {
            report.overridden("<${child.tagName} ${key}> from $depLabel 被入口定义覆盖")
        }
    }

    private fun mergeApplication(
        document: Document,
        target: Element,
        depLabel: String,
        source: Element,
        report: SdkMergeReport,
    ) {
        val attributes = source.attributes
        for (i in 0 until attributes.length) {
            val attr = attributes.item(i)
            if (!target.hasAttribute(attr.nodeName)) {
                target.setAttribute(attr.nodeName, attr.nodeValue)
            }
        }
        val existingKeys = SdkXml.childElements(target).mapTo(hashSetOf()) { elementKey(it) }
        for (child in SdkXml.childElements(source)) {
            val key = elementKey(child)
            if (!existingKeys.add(key)) {
                report.overridden("<${child.tagName} $key> from $depLabel 被入口定义覆盖")
                continue
            }
            target.appendChild(document.importNode(child, true))
        }
    }

    private fun verifyAuthorities(application: Element, report: SdkMergeReport) {
        val owners = HashMap<String, String>()
        for (child in SdkXml.childElements(application)) {
            if (child.tagName != "provider") continue
            val authorities = child.getAttribute(ATTR_AUTHORITIES)
            if (authorities.isBlank()) continue
            val providerName = child.getAttribute(ATTR_NAME)
            for (authority in authorities.split(';')) {
                val key = authority.trim()
                if (key.isEmpty()) continue
                val previous = owners.putIfAbsent(key, providerName)
                if (previous != null) {
                    throw SdkPackageBuildException(
                        "authorities 冲突：$key 同时被 $previous 与 $providerName 声明。" +
                            "authorities 是进程级唯一标识，静默覆盖会导致运行时崩溃；" +
                            "请在合并前改成各自独有的值。",
                    )
                }
            }
        }
        if (owners.isNotEmpty()) report.note("providers: ${owners.size}")
    }

    private fun elementKey(element: Element): String {
        if (element.tagName in COMPONENT_TAGS) {
            return "${element.tagName}|${element.getAttribute(ATTR_NAME)}"
        }
        val name = element.getAttribute(ATTR_NAME)
        if (name.isNotBlank()) return "${element.tagName}|$name"
        return "${element.tagName}|${SdkXml.signature(element)}"
    }

    private fun findChild(parent: Element, tag: String): Element? =
        SdkXml.childElements(parent).firstOrNull { it.tagName == tag }

    @Suppress("unused")
    private fun Node.isElement(): Boolean = nodeType == Node.ELEMENT_NODE
}
