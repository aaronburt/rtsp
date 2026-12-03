package uk.co.aaronburt.rtsp.discovery.onvif

import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

/** Small DOM helpers. ONVIF devices disagree on namespace prefixes, so elements are matched by local name. */
internal object OnvifXml {
    fun parse(text: String): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            // Camera responses never need a DOCTYPE, and refusing one rules out entity expansion.
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        }
        return factory.newDocumentBuilder().parse(InputSource(StringReader(text))).documentElement
    }

    fun escape(value: String): String = buildString(value.length) {
        for (c in value) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(c)
            }
        }
    }
}

internal val Element.name: String get() = localName ?: nodeName.substringAfter(':')

internal fun Element.children(localName: String? = null): List<Element> {
    val result = mutableListOf<Element>()
    val nodes = childNodes
    for (i in 0 until nodes.length) {
        val node = nodes.item(i)
        if (node.nodeType == Node.ELEMENT_NODE) {
            val element = node as Element
            if (localName == null || element.name == localName) result += element
        }
    }
    return result
}

internal fun Element.child(localName: String): Element? = children(localName).firstOrNull()

internal fun Element.descendants(localName: String): List<Element> {
    val result = mutableListOf<Element>()
    fun walk(element: Element) {
        for (child in element.children()) {
            if (child.name == localName) result += child
            walk(child)
        }
    }
    walk(this)
    return result
}

internal fun Element.descendant(localName: String): Element? = descendants(localName).firstOrNull()

internal fun Element.path(vararg localNames: String): Element? =
    localNames.fold(this as Element?) { element, next -> element?.child(next) }

internal val Element.text: String get() = textContent.orEmpty().trim()
