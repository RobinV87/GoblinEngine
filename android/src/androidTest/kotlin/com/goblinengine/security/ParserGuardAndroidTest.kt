package com.goblinengine.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ParserGuardAndroidTest {
    @Test fun platformParsersAcceptOrdinaryDocumentsAndRejectUnsafeInput() {
        val root = XmlGuard.parseMetadata("""<root xmlns="urn:book"><title>Hoard</title></root>""".toByteArray())
        assertEquals("Hoard", root.getElementsByTagNameNS("urn:book", "title").item(0).textContent)
        assertTrue(runCatching {
            XmlGuard.parseMetadata("<!DOCTYPE x [<!ENTITY e 'bad'>]><x>&e;</x>".toByteArray(Charsets.UTF_16))
        }.isFailure)
        assertTrue(runCatching {
            XmlGuard.parseMetadata("<a><b><c/></b></a>".toByteArray(), XmlLimits(maxDepth = 2))
        }.isFailure)
        JsonGuard.inspect("""{"book":"Hoard"}""")
        assertTrue(runCatching { JsonGuard.inspect("""{"book":1,"book":2}""") }.isFailure)
    }
}
