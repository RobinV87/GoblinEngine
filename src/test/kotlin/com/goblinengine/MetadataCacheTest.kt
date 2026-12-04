package com.goblinengine

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class MetadataCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private fun clock(ms: Long) = Clock.fixed(Instant.ofEpochMilli(ms), ZoneOffset.UTC)
    @Test fun persistsAndSupportsStaleReads() {
        val root = folder.newFolder().toPath()
        val response = HttpResult.Success("books".toByteArray(), "application/json")
        assertTrue(MetadataCache(root, clock = clock(1000)).put("books", "query", response, 1000))
        assertArrayEquals(response.body, MetadataCache(root, clock = clock(1500)).get("books", "query")!!.body)
        val expired = MetadataCache(root, clock = clock(2000))
        assertNull(expired.get("books", "query"))
        assertTrue(expired.get("books", "query", true)!!.stale)
        assertNull(expired.get("other", "query", true))
    }
    @Test fun boundsAndClear() {
        val root = folder.newFolder().toPath()
        val cache = MetadataCache(root, maxEntries = 1, maxEntryBytes = 16)
        assertFalse(cache.put("p", "large", HttpResult.Success(ByteArray(17), null), 1000))
        repeat(2) { cache.put("p", it.toString(), HttpResult.Success(byteArrayOf(1), null), 1000) }
        assertEquals(1, root.toFile().listFiles()!!.size)
        cache.clear()
        assertEquals(0, root.toFile().listFiles()!!.size)
    }
}
