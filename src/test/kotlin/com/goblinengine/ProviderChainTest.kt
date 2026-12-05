package com.goblinengine

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class ProviderChainTest {
    @get:Rule val folder = TemporaryFolder()
    private val providers = listOf(ProviderRequest("first", "a"), ProviderRequest("second", "b"))
    private fun decode(p: ProviderRequest, bytes: ByteArray, type: String?): Decoded<String> =
        if (bytes.isEmpty()) Decoded.Empty else Decoded.Found(bytes.toString(Charsets.UTF_8))
    @Test fun fallbackAndReuse() {
        val cache = MetadataCache(folder.newFolder().toPath())
        val calls = mutableListOf<String>()
        val chain = ProviderChain(cache) {
            calls.add(it.provider)
            ScheduledResult.Completed(if (it.provider == "first") HttpResult.Status(429, "60") else HttpResult.Success("book".toByteArray(), null))
        }
        val first = chain.lookup(providers, 1000, decode = ::decode) as LookupResult.Found
        assertEquals("second", first.provider)
        assertEquals(MetadataOrigin.NETWORK, first.origin)
        assertEquals(listOf("first", "second"), calls)
        val second = chain.lookup(providers, 1000, decode = ::decode) as LookupResult.Found
        assertEquals(MetadataOrigin.CACHE, second.origin)
        assertEquals(2, calls.size)
    }
    @Test fun staleFallbackAndInterrupt() {
        val root = folder.newFolder().toPath()
        fun clock(ms: Long) = Clock.fixed(Instant.ofEpochMilli(ms), ZoneOffset.UTC)
        MetadataCache(root, clock = clock(0)).put("first", "a", HttpResult.Success("old".toByteArray(), null), 1)
        val cache = MetadataCache(root, clock = clock(2))
        val chain = ProviderChain(cache) { ScheduledResult.Completed(HttpResult.Failure(HttpResult.Kind.OFFLINE)) }
        assertEquals(MetadataOrigin.STALE_CACHE, (chain.lookup(providers, 1000, decode = ::decode) as LookupResult.Found).origin)
        assertTrue(chain.lookup(providers, 1000, false, ::decode) is LookupResult.Unavailable)
        assertEquals(LookupResult.Interrupted, ProviderChain(cache) { ScheduledResult.Interrupted }.lookup(providers, 1000, decode = ::decode))
    }
}
