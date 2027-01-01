package com.goblinengine.security

import org.junit.Assert.*
import org.junit.Test

class ParserGuardTest {
    private fun rejected(block: () -> Unit) {
        assertTrue("Expected parser rejection", runCatching(block).isFailure)
    }

    @Test fun ordinaryJsonAndUnicodePass() {
        JsonGuard.inspect("""{"title":"Café","books":[{"id":1}],"valid":true}""")
        JsonGuard.inspect("""[1,null,"a"]""")
    }

    @Test fun malformedDuplicateAndTrailingJsonFail() {
        for (text in listOf("""{"id":1,"id":2}""", """{"x":{"a":1,"a":2}}""",
            """{} []""", """{"a":1,}""", """{"a":NaN}""", "null", """{"a":""")) {
            rejected { JsonGuard.inspect(text) }
        }
    }

    @Test fun jsonResourceCeilingsFailClosed() {
        rejected { JsonGuard.inspect("""{"x":[[]]}""", JsonLimits(maxDepth = 2)) }
        rejected { JsonGuard.inspect("""{"x":"abcdef"}""", JsonLimits(maxStringChars = 5)) }
        rejected { JsonGuard.inspect("""{"abcdef":1}""", JsonLimits(maxNameChars = 5)) }
        rejected { JsonGuard.inspect("""[123456]""", JsonLimits(maxNumberChars = 5)) }
        rejected { JsonGuard.inspect("[1,2,3]", JsonLimits(maxTokens = 4)) }
        rejected { JsonGuard.inspect("[1]", JsonLimits(maxChars = 2)) }
    }

    @Test fun validMetadataSupportsUtf8AndUtf16() {
        val utf8 = """<?xml version="1.0" encoding="UTF-8"?><p xmlns="urn:book"><title>Café &amp; tea</title></p>"""
        val root = XmlGuard.parseMetadata(utf8.toByteArray())
        assertEquals("Café & tea", root.getElementsByTagNameNS("urn:book", "title").item(0).textContent)
        val utf16 = utf8.replace("UTF-8", "UTF-16")
        assertEquals("p", XmlGuard.parseMetadata(utf16.toByteArray(Charsets.UTF_16)).localName)
    }

    @Test fun xmlEntitiesAndMalformedEncodingsFail() {
        val hostile = """<?xml version="1.0"?><!DOCTYPE a [<!ENTITY x SYSTEM "file:///nonexistent">]><a>&x;</a>"""
        rejected { XmlGuard.parseMetadata(hostile.toByteArray()) }
        rejected { XmlGuard.parseMetadata(hostile.toByteArray(Charsets.UTF_16)) }
        rejected { XmlGuard.parseMetadata(byteArrayOf(0xc3.toByte(), 0x28)) }
        rejected { XmlGuard.parseMetadata("""<?xml version="1.0" encoding="ISO-8859-1"?><a/>""".toByteArray()) }
        rejected { XmlGuard.parseMetadata("<a><b></a>".toByteArray()) }
    }

    @Test fun xmlResourceCeilingsFailClosed() {
        rejected { XmlGuard.parseMetadata("<a><b><c/></b></a>".toByteArray(), XmlLimits(maxDepth = 2)) }
        rejected { XmlGuard.parseMetadata("<a><b/><b/></a>".toByteArray(), XmlLimits(maxElements = 2)) }
        rejected { XmlGuard.parseMetadata("""<a x="1" y="2"/>""".toByteArray(), XmlLimits(maxAttributesPerElement = 1)) }
        rejected { XmlGuard.parseMetadata("<a>12345</a>".toByteArray(), XmlLimits(maxTextChars = 4)) }
        rejected { XmlGuard.parseMetadata("<a/>".toByteArray(), XmlLimits(maxBytes = 3)) }
    }
}
