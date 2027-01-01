package com.goblinengine.security

import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class GoblinGuardTest {
    private val cert = byteArrayOf(1, 2, 3, 4)
    private val pin = MessageDigest.getInstance("SHA-256").digest(cert)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    @Test fun onlyExactSingleCurrentSignerIsTrusted() {
        assertTrue(PeerSignerPolicy.matches(pin, listOf(cert)))
        assertTrue(PeerSignerPolicy.matches(pin.uppercase(), listOf(cert)))
        assertFalse(PeerSignerPolicy.matches(pin, listOf(byteArrayOf(9))))
        assertFalse(PeerSignerPolicy.matches(pin, emptyList()))
        assertFalse(PeerSignerPolicy.matches(pin, listOf(cert, cert)))
        assertFalse(PeerSignerPolicy.matches("unconfigured", listOf(cert)))
        assertFalse(PeerSignerPolicy.matches("0".repeat(64), listOf(cert)))
        assertFalse(PeerSignerPolicy.matches(pin, listOf(byteArrayOf())))
    }

    @Test fun httpsDefaultAndMalformedUrlsRejected() {
        assertTrue(EndpointPolicy.allows("https://example.org/api"))
        listOf("http://example.org", "file:///tmp/x", "https://user@example.org",
            "https://example.org:65536", "https://example.org:", "https://example.org/#fragment",
            "https:///missing", "https://example.org\\evil", "https://example.org:-1",
            "https://example.org:0", "//example.org", "").forEach {
            assertFalse(it, EndpointPolicy.allows(it))
        }
    }

    @Test fun cleartextApprovalIsExactOriginAndExplicit() {
        val approval = EndpointPolicy.approvedCleartextOrigin("http://nas.home:8080")
        assertNotNull(approval)
        assertTrue(EndpointPolicy.allows("http://NAS.home:8080/books", approval))
        assertFalse(EndpointPolicy.allows("http://nas.home:8081", approval))
        assertFalse(EndpointPolicy.allows("http://nas.home.evil.test:8080", approval))
        assertFalse(EndpointPolicy.allows("http://nas.home:8080"))
        assertNull(EndpointPolicy.approvedCleartextOrigin("https://nas.home"))
        assertTrue(EndpointPolicy.allows("http://192.168.1.9:80/books",
            EndpointPolicy.approvedCleartextOrigin("http://192.168.1.9")))
    }

    @Test fun authenticatedRedirectsStayOnOriginalOrigin() {
        val approval = EndpointPolicy.approvedCleartextOrigin("http://nas.home")
        assertTrue(EndpointPolicy.allowsRedirect("https://nas.home/api", "https://NAS.home:443/books"))
        assertFalse(EndpointPolicy.allowsRedirect("https://nas.home", "http://nas.home", approval))
        assertFalse(EndpointPolicy.allowsRedirect("https://nas.home", "https://evil.test"))
        assertFalse(EndpointPolicy.allowsRedirect("https://nas.home", "https://nas.home:444"))
        assertTrue(EndpointPolicy.allowsRedirect("http://nas.home", "http://nas.home/books", approval))
        assertFalse(EndpointPolicy.allowsRedirect("http://nas.home", "http://nas.home/books"))
    }
}
