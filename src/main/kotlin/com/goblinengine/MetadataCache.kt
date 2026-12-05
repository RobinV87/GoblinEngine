package com.goblinengine

import java.io.*
import java.nio.file.*
import java.time.Clock

data class CachedMetadata(val body: ByteArray, val contentType: String?, val stale: Boolean)

/** Disposable cache, not user data. One owner per private directory. */
class MetadataCache(
    directory: Path,
    private val maxEntries: Int = 512,
    private val maxBytes: Long = 32L * 1024 * 1024,
    private val maxEntryBytes: Int = 2 * 1024 * 1024,
    private val clock: Clock = Clock.systemUTC()
) {
    private val root = directory.toAbsolutePath().normalize()
    init {
        require(maxEntries in 1..10000 && maxEntryBytes in 1..32 * 1024 * 1024 && maxBytes >= maxEntryBytes)
        Files.createDirectories(root)
        require(root.toRealPath() == root && !Files.isSymbolicLink(root))
    }
    private fun path(provider: String, key: String): Path {
        require(provider.length in 1..128 && key.length in 1..8192)
        return root.resolve(Storage.sha256((provider.length.toString() + ":" + provider + key).toByteArray(Charsets.UTF_8)) + ".meta")
    }

    @Synchronized fun get(provider: String, key: String, allowStale: Boolean = false): CachedMetadata? {
        val file = path(provider, key)
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
        return try {
            val bytes = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { Storage.readBounded(it, maxEntryBytes + 4096) }
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                require(input.readInt() == 1)
                val expires = input.readLong()
                val stale = clock.millis() >= expires
                val type = input.readUTF().ifEmpty { null }
                val size = input.readInt()
                require(size in 0..maxEntryBytes && input.available() == size + 64)
                val hash = ByteArray(64).also { input.readFully(it) }.toString(Charsets.US_ASCII)
                val body = ByteArray(size).also { input.readFully(it) }
                require(Storage.sha256(body) == hash)
                if (stale && !allowStale) null else CachedMetadata(body, type, stale)
            }
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
    }

    @Synchronized fun put(provider: String, key: String, response: HttpResult.Success, ttlMillis: Long): Boolean {
        require(ttlMillis in 1..30L * 86400000)
        val file = path(provider, key)
        if (response.body.size > maxEntryBytes || (response.contentType?.length ?: 0) > 512) return false
        val body = response.body.copyOf()
        val bytes = ByteArrayOutputStream().also { out ->
            DataOutputStream(out).use {
                it.writeInt(1)
                it.writeLong(Math.addExact(clock.millis(), ttlMillis))
                it.writeUTF(response.contentType.orEmpty())
                it.writeInt(body.size)
                it.write(Storage.sha256(body).toByteArray(Charsets.US_ASCII))
                it.write(body)
            }
        }.toByteArray()
        if (bytes.size > maxBytes) return false
        return try {
            Storage.writeAtomic(file, bytes)
            trim()
            Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
        } catch (_: IOException) { false }
    }

    private fun entries(): List<Path> = Files.newDirectoryStream(root, "*.meta").use { stream ->
        stream.filter { it.fileName.toString().matches(Regex("[0-9a-f]{64}\\.meta")) && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }.toList()
    }
    private fun trim() {
        val files = entries().sortedBy { Files.getLastModifiedTime(it, LinkOption.NOFOLLOW_LINKS).toMillis() }
        var total = files.sumOf { Files.size(it) }
        var count = files.size
        for (file in files) {
            if (count <= maxEntries && total <= maxBytes) break
            val size = Files.size(file)
            if (Files.deleteIfExists(file)) { total -= size; count-- }
        }
    }
    @Synchronized fun clear() { entries().forEach { Files.deleteIfExists(it) } }
}
