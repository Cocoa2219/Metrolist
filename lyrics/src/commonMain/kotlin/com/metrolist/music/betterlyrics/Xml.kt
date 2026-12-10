package com.metrolist.music.betterlyrics

/** The little of a DOM that [TTMLParser] reads, so each platform can use its own XML parser. */
internal sealed interface XmlNode {
    val textContent: String
}

internal class XmlText(override val textContent: String, val isCData: Boolean = false) : XmlNode

internal class XmlAttribute(val qualifiedName: String, val namespace: String?, val value: String) {
    val localName: String get() = qualifiedName.substringAfterLast(':')
}

internal class XmlElement(
    val localName: String,
    val attributes: List<XmlAttribute>,
    val children: List<XmlNode>,
) : XmlNode {
    override val textContent: String get() = children.joinToString("") { it.textContent }

    /** The attribute's value by its name as written, or "" like DOM's `getAttribute`. */
    fun getAttribute(qualifiedName: String): String =
        attributes.firstOrNull { it.qualifiedName == qualifiedName }?.value.orEmpty()

    fun getAttributeNS(namespace: String, localName: String): String =
        attributes.firstOrNull { it.namespace == namespace && it.localName == localName }?.value.orEmpty()
}

/** Parses a namespace-aware document without resolving external entities; throws when it is malformed. */
internal expect fun parseXml(xml: String): XmlElement
