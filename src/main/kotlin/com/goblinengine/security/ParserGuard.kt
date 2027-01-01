package com.goblinengine.security

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.core.StreamReadConstraints
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.SAXParserFactory
import org.w3c.dom.Element
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

data class JsonLimits(
    val maxChars: Int = 16 * 1024 * 1024,
    val maxDepth: Int = 64,
    val maxTokens: Int = 1_000_000,
    val maxStringChars: Int = 256 * 1024,
    val maxNameChars: Int = 1024,
    val maxNumberChars: Int = 128
) {
    init {
        require(maxChars > 0 && maxDepth in 1..256 && maxTokens > 0)
        require(maxStringChars > 0 && maxNameChars > 0 && maxNumberChars > 0)
    }
}

/** Strict, bounded preflight before an application constructs a JSON object model. */
object JsonGuard {
    fun inspect(text: String, limits: JsonLimits = JsonLimits()) {
        require(text.length in 1..limits.maxChars) { "JSON exceeds size limit" }
        val factory = JsonFactory.builder().streamReadConstraints(
            StreamReadConstraints.builder().maxNestingDepth(limits.maxDepth)
                .maxStringLength(limits.maxStringChars).maxNameLength(limits.maxNameChars)
                .maxNumberLength(limits.maxNumberChars).build()
        ).build().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        factory.createParser(text).use { parser ->
            val first = parser.nextToken()
            require(first == JsonToken.START_OBJECT || first == JsonToken.START_ARRAY) { "Expected JSON object or array" }
            var tokens = 1
            var depth = 1
            while (depth > 0) {
                val token = requireNotNull(parser.nextToken()) { "Incomplete JSON document" }
                require(tokens < limits.maxTokens) { "JSON token limit exceeded" }
                tokens++
                when (token) {
                    JsonToken.START_OBJECT, JsonToken.START_ARRAY -> {
                        depth++
                        require(depth <= limits.maxDepth) { "JSON nesting limit exceeded" }
                    }
                    JsonToken.END_OBJECT, JsonToken.END_ARRAY -> depth--
                    JsonToken.FIELD_NAME -> require(parser.currentName().length <= limits.maxNameChars)
                    // Jackson strings may be lazy: materialize each bounded token to enforce limits.
                    JsonToken.VALUE_STRING -> require(parser.text.length <= limits.maxStringChars)
                    JsonToken.VALUE_NUMBER_INT, JsonToken.VALUE_NUMBER_FLOAT ->
                        require(parser.text.length <= limits.maxNumberChars)
                    else -> Unit
                }
            }
            require(parser.nextToken() == null) { "Trailing JSON content" }
        }
    }
}

data class XmlLimits(
    val maxBytes: Int = 2 * 1024 * 1024,
    val maxDepth: Int = 64,
    val maxElements: Int = 50_000,
    val maxAttributesPerElement: Int = 64,
    val maxTextChars: Int = 2 * 1024 * 1024
) {
    init {
        require(maxBytes > 0 && maxDepth in 1..256 && maxElements > 0)
        require(maxAttributesPerElement > 0 && maxTextChars > 0)
    }
}

/**
 * Metadata XML only, not a sanitizer for arbitrary EPUB HTML. Decode strictly
 * before checking DTDs so the actual parser sees exactly the validated text.
 */
object XmlGuard {
    private val encoding = Regex("""\bencoding\s*=\s*(['"])([A-Za-z0-9._-]+)\1""")
    private fun decoded(bytes: ByteArray, limits: XmlLimits): String {
        require(bytes.size in 1..limits.maxBytes) { "XML exceeds size limit" }
        val b0 = bytes[0].toInt() and 255
        val b1 = bytes.getOrNull(1)?.toInt()?.and(255)
        val charset = when {
            b0 == 0xfe && b1 == 0xff -> Charsets.UTF_16BE
            b0 == 0xff && b1 == 0xfe -> Charsets.UTF_16LE
            b0 == 0 && b1 == 0x3c -> Charsets.UTF_16BE
            b0 == 0x3c && b1 == 0 -> Charsets.UTF_16LE
            else -> Charsets.UTF_8
        }
        val text = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        require('\u0000' !in text) { "Unsupported XML encoding" }
        if (text.startsWith("<?xml") && text.getOrNull(5)?.isWhitespace() == true) {
            val end = text.indexOf("?>")
            require(end in 6..1024) { "Invalid XML declaration" }
            val declared = encoding.find(text.substring(0, end))?.groupValues?.get(2)
                ?.uppercase(java.util.Locale.ROOT)
            val allowed = when (charset) {
                Charsets.UTF_16BE -> setOf("UTF-16", "UTF-16BE")
                Charsets.UTF_16LE -> setOf("UTF-16", "UTF-16LE")
                else -> setOf("UTF-8", "UTF8", "US-ASCII")
            }
            require(declared == null || declared in allowed) { "Unsupported XML encoding" }
            if (declared == "US-ASCII") require(text.all { it.code <= 127 })
        }
        // Metadata does not need a DTD. Conservative rejection includes comments.
        require(!text.contains("<!DOCTYPE", ignoreCase = true) &&
            !text.contains("<!ENTITY", ignoreCase = true)) { "DTD and entity declarations are not allowed" }
        return text
    }

    /** SAX preflight bounds structure before a second, DOM-building parse. */
    fun parseMetadata(bytes: ByteArray, limits: XmlLimits = XmlLimits()): Element {
        val text = decoded(bytes, limits)
        val sax = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
        }.newSAXParser().xmlReader
        sax.entityResolver = org.xml.sax.EntityResolver { _, _ ->
            throw SAXException("External XML entities are not allowed")
        }
        val handler = object : DefaultHandler() {
            private var depth = 0
            private var elements = 0
            private var chars = 0
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
                require(++depth <= limits.maxDepth) { "XML nesting limit exceeded" }
                require(++elements <= limits.maxElements) { "XML element limit exceeded" }
                require(attributes.length <= limits.maxAttributesPerElement) { "XML attribute limit exceeded" }
            }
            override fun endElement(uri: String?, localName: String?, qName: String?) { depth-- }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                require(length <= limits.maxTextChars - chars) { "XML text limit exceeded" }
                chars += length
            }
            override fun error(e: org.xml.sax.SAXParseException) { throw e }
            override fun fatalError(e: org.xml.sax.SAXParseException) { throw e }
        }
        sax.contentHandler = handler
        sax.errorHandler = handler
        sax.parse(InputSource(StringReader(text)))

        val builder = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
        }.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> throw SAXException("External XML entities are not allowed") }
        builder.setErrorHandler(handler)
        return builder.parse(InputSource(StringReader(text))).documentElement
    }
}
