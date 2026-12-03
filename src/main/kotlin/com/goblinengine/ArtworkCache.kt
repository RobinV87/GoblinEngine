package com.goblinengine

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Local-first artwork index. The caller owns decoding, network policy and persistent writes. */
class ArtworkCache(private val directory: File, private val retryMillis: Long = 300_000L) {
    private val failures = ConcurrentHashMap<String, Long>()
    private val locks = Array(32) { Any() }
    fun target(source: String): File {
        val key = MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return File(directory, "remote-$key.jpg")
    }
    fun cached(source: String): File? = target(source).takeIf { it.isFile && it.length() > 0 }
    fun resolve(source: String, fetch: () -> String?): String? {
        synchronized(locks[(source.hashCode() and Int.MAX_VALUE) % locks.size]) {
            cached(source)?.let { return it.absolutePath }
            val now = System.nanoTime() / 1_000_000L
            failures[source]?.let { if (now - it < retryMillis) return null }
            val result = fetch()
            if (result == null) {
                if (failures.size >= 4096) failures.clear()
                failures[source] = now
            } else failures.remove(source)
            return result
        }
    }
}
