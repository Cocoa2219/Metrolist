package com.metrolist.music.betterlyrics

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ObjCSignatureOverride
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSXMLParser
import platform.Foundation.NSXMLParserDelegateProtocol
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.darwin.NSObject

@OptIn(BetaInteropApi::class)
internal actual fun parseXml(xml: String): XmlElement {
    @Suppress("CAST_NEVER_SUCCEEDS")
    val data = (xml as NSString).dataUsingEncoding(NSUTF8StringEncoding) ?: NSData()
    val builder = XmlTreeBuilder()
    val parser = NSXMLParser(data)
    parser.shouldProcessNamespaces = true
    parser.shouldReportNamespacePrefixes = true
    parser.shouldResolveExternalEntities = false
    parser.delegate = builder
    val root = builder.root
    if (!parser.parse() || root == null) {
        throw IllegalArgumentException(parser.parserError?.localizedDescription ?: "Malformed XML")
    }
    return root
}

private class XmlTreeBuilder : NSObject(), NSXMLParserDelegateProtocol {
    private class Open(val localName: String, val attributes: List<XmlAttribute>) {
        val children = mutableListOf<XmlNode>()
    }

    var root: XmlElement? = null
    private val open = ArrayDeque<Open>()
    private val namespaces = mutableMapOf<String, ArrayDeque<String>>()

    override fun parser(parser: NSXMLParser, didStartMappingPrefix: String, toURI: String) {
        namespaces.getOrPut(didStartMappingPrefix) { ArrayDeque() }.addLast(toURI)
    }

    @ObjCSignatureOverride
    override fun parser(parser: NSXMLParser, didEndMappingPrefix: String) {
        namespaces[didEndMappingPrefix]?.removeLastOrNull()
    }

    override fun parser(
        parser: NSXMLParser,
        didStartElement: String,
        namespaceURI: String?,
        qualifiedName: String?,
        attributes: Map<Any?, *>,
    ) {
        val parsed = attributes.map { (name, value) ->
            val qualified = name as String
            // Unprefixed attributes are in no namespace, as in DOM.
            val namespace = qualified.substringBefore(':', "").ifEmpty { null }?.let { namespaces[it]?.lastOrNull() }
            XmlAttribute(qualified, namespace, value as String)
        }
        open.addLast(Open(didStartElement, parsed))
    }

    override fun parser(parser: NSXMLParser, didEndElement: String, namespaceURI: String?, qualifiedName: String?) {
        val closed = open.removeLast()
        val element = XmlElement(closed.localName, closed.attributes, closed.children)
        open.lastOrNull()?.children?.add(element) ?: run { root = element }
    }

    @ObjCSignatureOverride
    override fun parser(parser: NSXMLParser, foundCharacters: String) {
        val children = open.lastOrNull()?.children ?: return
        // NSXMLParser delivers one text run in pieces; DOM has a single text node.
        val previous = children.lastOrNull()
        if (previous is XmlText && !previous.isCData) {
            children[children.lastIndex] = XmlText(previous.textContent + foundCharacters)
        } else {
            children.add(XmlText(foundCharacters))
        }
    }

    override fun parser(parser: NSXMLParser, foundCDATA: NSData) {
        val text = NSString.create(foundCDATA, NSUTF8StringEncoding)?.toString().orEmpty()
        open.lastOrNull()?.children?.add(XmlText(text, isCData = true))
    }
}
