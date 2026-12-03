package com.goblinengine

import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class BackupSource(val path: String, val file: Path)
data class BackupLimits(
    val maxEntries: Int = 10_000,
    val maxFileBytes: Long = 256L * 1024 * 1024,
    val maxTotalBytes: Long = 2L * 1024 * 1024 * 1024,
    val maxManifestBytes: Int = 4 * 1024 * 1024
) {
    init { require(maxEntries > 0 && maxFileBytes >= 0 && maxTotalBytes >= 0 && maxManifestBytes > 0) }
}
data class BackupEntry(val path: String, val size: Long, val sha256: String)
data class BackupManifest(val appId: String, val schemaVersion: Int, val createdAt: Instant, val entries: List<BackupEntry>) {
    val formatVersion: Int get() = 1
    // All interpolated strings are constrained to JSON-safe ASCII or ISO-8601.
    internal fun json(): String = buildString {
        append("{\"formatVersion\":1,\"appId\":\"").append(appId)
        append("\",\"schemaVersion\":").append(schemaVersion)
        append(",\"createdAt\":\"").append(createdAt).append("\",\"entries\":[")
        entries.forEachIndexed { index, entry ->
            if (index > 0) append(',')
            append("{\"path\":\"").append(entry.path).append("\",\"size\":").append(entry.size)
            append(",\"sha256\":\"").append(entry.sha256).append("\"}")
        }
        append("]}")
    }
}

object BackupExporter {
    private val segment = Regex("[A-Za-z0-9._-]+")
    private val appPattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,199}")

    /** Caller owns consistent source snapshots and exclusive access to the destination directory. */
    fun export(appId: String, schemaVersion: Int, sources: List<BackupSource>, destination: Path,
               limits: BackupLimits = BackupLimits(), replace: Boolean = false): BackupManifest {
        require(appPattern.matches(appId) && schemaVersion > 0)
        require(sources.isNotEmpty() && sources.size <= limits.maxEntries)
        val names = HashSet<String>()
        val parents = HashSet<String>()
        for (source in sources) {
            val parts = source.path.split('/')
            require(parts.size >= 2 && parts.first() == "data" && source.path.length <= 1024)
            require(parts.all { segment.matches(it) && it != "." && it != ".." })
            val name = source.path.lowercase(Locale.ROOT)
            require(names.add(name) && name !in parents) { "Conflicting archive path" }
            for (i in 1 until parts.size) {
                val parent = parts.take(i).joinToString("/").lowercase(Locale.ROOT)
                require(parent !in names) { "Conflicting archive path" }
                parents.add(parent)
            }
            require(Files.isRegularFile(source.file, LinkOption.NOFOLLOW_LINKS))
        }
        val target = destination.toAbsolutePath().normalize()
        require(!Files.isSymbolicLink(target))
        require(replace || !Files.exists(target, LinkOption.NOFOLLOW_LINKS)) { "Destination exists" }
        require(sources.none { Files.exists(target) && Files.isSameFile(it.file, target) })
        val temp = Files.createTempFile(target.parent, ".goblin-backup-", ".tmp")
        try {
            val entries = mutableListOf<BackupEntry>()
            var total = 0L
            val created = Instant.now()
            lateinit var manifest: BackupManifest
            FileOutputStream(temp.toFile()).use { output ->
                ZipOutputStream(output).use { zip ->
                    val buffer = ByteArray(64 * 1024)
                    for (source in sources) {
                        val digest = MessageDigest.getInstance("SHA-256")
                        var size = 0L
                        zip.putNextEntry(ZipEntry(source.path))
                        Files.newInputStream(source.file, LinkOption.NOFOLLOW_LINKS).use { input ->
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                if (n == 0) continue
                                require(n.toLong() <= limits.maxFileBytes - size && n.toLong() <= limits.maxTotalBytes - total) { "Backup size limit exceeded" }
                                zip.write(buffer, 0, n)
                                digest.update(buffer, 0, n)
                                size += n
                                total += n
                            }
                        }
                        zip.closeEntry()
                        entries.add(BackupEntry(source.path, size, digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }))
                    }
                    manifest = BackupManifest(appId, schemaVersion, created, entries.toList())
                    val bytes = manifest.json().toByteArray(Charsets.UTF_8)
                    require(bytes.size <= limits.maxManifestBytes)
                    zip.putNextEntry(ZipEntry("manifest.json"))
                    zip.write(bytes)
                    zip.closeEntry()
                    zip.finish()
                    zip.flush()
                    output.fd.sync()
                }
            }
            require(replace || !Files.exists(target, LinkOption.NOFOLLOW_LINKS)) { "Destination exists" }
            if (replace) Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            else Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE)
            return manifest
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
