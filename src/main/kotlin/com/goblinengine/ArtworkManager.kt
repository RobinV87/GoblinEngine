package com.goblinengine

import java.io.File
import java.util.concurrent.Semaphore
import java.util.concurrent.ConcurrentHashMap

/** One owner per private artwork directory. Call resolve on a background thread. */
class ArtworkManager(directory: File, private val retryMillis: Long = 300_000L, parallelism: Int = 2) {
    private val cache = ArtworkCache(directory)
    private val permits = Semaphore(parallelism.also { require(it in 1..8) }, true)
    private val locks = Array(64) { Any() }
    private val failures = ConcurrentHashMap<String, Long>()
    init { require(retryMillis >= 0); require(directory.isDirectory || directory.mkdirs()) }

    fun cached(source: String): File? = cache.cached(source)

    /** Fetch must return a complete, validated image written atomically to target. */
    fun resolve(source: String, online: () -> Boolean, fetch: (File) -> Boolean): File? {
        cached(source)?.let { return it }
        synchronized(locks[(source.hashCode() and Int.MAX_VALUE) % locks.size]) {
            cached(source)?.let { return it }
            if (!online()) return null
            val now = System.nanoTime() / 1_000_000L
            failures[source]?.let { if (now - it < retryMillis) return null }
            permits.acquire()
            try {
                cached(source)?.let { return it }
                if (!online()) return null
                val result = try {
                    if (fetch(cache.target(source))) cached(source) else null
                } catch (_: java.io.IOException) { null }
                if (result != null) failures.remove(source)
                else {
                    if (failures.size >= 4096) failures.clear()
                    failures[source] = System.nanoTime() / 1_000_000L
                }
                return result
            } finally { permits.release() }
        }
    }
}
