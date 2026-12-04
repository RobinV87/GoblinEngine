package com.goblinengine

import org.junit.Test
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class ArtworkManagerTest {
    @get:Rule val folder = TemporaryFolder()
    @Test fun persistentHitNeverFetchesOrChecksNetwork() {
        val dir = folder.newFolder()
        val manager = ArtworkManager(dir)
        assertNotNull(manager.resolve("cover", { true }) { it.writeBytes(byteArrayOf(1)); true })
        val restarted = ArtworkManager(dir)
        assertNotNull(restarted.resolve("cover", { error("network check") }) { error("fetch") })
    }
    @Test fun offlineMissAndCooldown() {
        val manager = ArtworkManager(folder.newFolder())
        assertNull(manager.resolve("cover", { false }) { error("fetch") })
        assertNull(manager.resolve("cover", { true }) { false })
        assertNull(manager.resolve("cover", { true }) { error("retry") })
    }
    @Test fun concurrentRequestsFetchOnce() {
        val manager = ArtworkManager(folder.newFolder())
        val count = AtomicInteger()
        val pool = Executors.newFixedThreadPool(8)
        try {
            val jobs = (1..16).map { pool.submit<java.io.File?> {
                manager.resolve("cover", { true }) { count.incrementAndGet(); it.writeBytes(byteArrayOf(1)); true }
            } }
            jobs.forEach { assertNotNull(it.get(10, java.util.concurrent.TimeUnit.SECONDS)) }
            assertEquals(1, count.get())
        } finally { pool.shutdownNow() }
    }
}
