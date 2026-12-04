package com.goblinengine

import org.junit.Assert.*
import org.junit.Test
import java.net.URI

class NetworkManagerTest {
    private val hosts = setOf("openlibrary.org", "covers.openlibrary.org")
    @Test fun exactHttpsAllowlist() {
        assertTrue(trustedHttps(URI("https://openlibrary.org/search.json?q=test"), hosts))
        for (url in listOf("http://openlibrary.org", "https://openlibrary.org.evil.example", "https://user@openlibrary.org", "https://openlibrary.org:8443", "https://openlibrary.org/#fragment", "https://evil.example")) {
            assertFalse(url, trustedHttps(URI(url), hosts))
        }
    }
    @Test fun offlineAndInvalidUrlDoNotConnect() {
        val manager = NetworkManager(HttpPolicy(hosts), "GoblinTest/1") { false }
        assertEquals(HttpResult.Failure(HttpResult.Kind.OFFLINE), manager.get("https://openlibrary.org"))
        assertEquals(HttpResult.Failure(HttpResult.Kind.UNTRUSTED_URL), manager.get("https://evil.example"))
        assertEquals(HttpResult.Failure(HttpResult.Kind.UNTRUSTED_URL), manager.get("not a url"))
    }
    @Test(expected = IllegalArgumentException::class)
    fun invalidResponseLimitRejected() { HttpPolicy(hosts, maxResponseBytes = 0) }
}
