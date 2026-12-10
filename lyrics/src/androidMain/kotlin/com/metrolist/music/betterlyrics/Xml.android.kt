package com.metrolist.music.betterlyrics

import org.w3c.dom.Element
import org.w3c.dom.Node
import javax.xml.parsers.DocumentBuilderFactory

internal actual fun parseXml(xml: String): XmlElement {
    val factory = DocumentBuilderFactory.newInstance()
    factory.isNamespaceAware = true

    // On Android, some features might not be supported and throw ParserConfigurationException
    try { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) } catch (e: Exception) {}
    try { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) } catch (e: Exception) {}
    try { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) } catch (e: Exception) {}
    try { factory.setXIncludeAware(false) } catch (e: Exception) {}
    try { factory.isExpandEntityReferences = false } catch (e: Exception) {}

    return factory.newDocumentBuilder().parse(xml.byteInputStream()).documentElement.toXmlElement()
}

private fun Element.toXmlElement(): XmlElement {
    val attributes = List(attributes.length) { index ->
        val attribute = attributes.item(index)
        XmlAttribute(attribute.nodeName, attribute.namespaceURI, attribute.nodeValue)
    }
    val children = buildList {
        var child = firstChild
        while (child != null) {
            when (child.nodeType) {
                Node.ELEMENT_NODE -> add((child as Element).toXmlElement())
                Node.TEXT_NODE -> add(XmlText(child.textContent.orEmpty()))
                Node.CDATA_SECTION_NODE -> add(XmlText(child.textContent.orEmpty(), isCData = true))
                // Entity references and the like only matter for the text below them.
                Node.COMMENT_NODE, Node.PROCESSING_INSTRUCTION_NODE -> {}
                else -> add(XmlText(child.textContent.orEmpty(), isCData = true))
            }
            child = child.nextSibling
        }
    }
    return XmlElement(localName ?: nodeName.substringAfterLast(':'), attributes, children)
}
