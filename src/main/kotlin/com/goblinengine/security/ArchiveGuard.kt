package com.goblinengine.security

import java.nio.file.Files
import java.nio.file.Path
import java.text.Normalizer
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/** Application-selected resource ceilings. Never derive limits from the archive itself. */
data class ArchiveLimits(
    val maxCompressedBytes: Long = 512L * 1024 * 1024,
    val maxEntryBytes: Long = 64L * 1024 * 1024,
    val maxInflatedBytes: Long = 1024L * 1024 * 1024,
    val maxEntries: Int = 10000,
    val maxPathChars: Int = 1024,
    val maxPathDepth: Int = 32
) {
    init {
        require(maxCompressedBytes > 0 && maxEntryBytes > 0 && maxInflatedBytes > 0)
        require(maxEntries in 1..100000 && maxPathChars in 1..4096 && maxPathDepth in 1..128)
    }
}

data class ArchiveInspection(val entries: Int, val inflatedBytes: Long)

/**
 * Read-only structural ZIP preflight for app-private, immutable staged inputs.
 * No extraction, recursive unpacking, publication parsing or trust in file contents.
 * Consumers must use the same staged bytes and enforce budgets during actual parsing.
 */
object ArchiveGuard {
    private class Paths(private val limits: ArchiveLimits) {
        private val explicit = HashSet<String>()
        private val files = HashSet<String>()
        private val dirs = HashSet<String>()

        fun add(entry: ZipEntry) {
            val name = entry.name
            require(name.length in 1..limits.maxPathChars &&
                name.none { it.isISOControl() || it == '\\' || it == ':' }) { "Unsafe ZIP path" }
            val parts = name.removeSuffix(if (entry.isDirectory) "/" else "").split('/')
            require(parts.size <= limits.maxPathDepth && parts.all {
                it.isNotBlank() && it != "." && it != ".." && !it.endsWith('.') && !it.endsWith(' ')
            }) { "Unsafe ZIP path" }
            val keys = parts.map { Normalizer.normalize(it, Normalizer.Form.NFC).lowercase(Locale.ROOT) }
            val key = keys.joinToString("/")
            require(explicit.add(key)) { "Duplicate ZIP path" }
            for (i in 1 until keys.size) {
                val parent = keys.take(i).joinToString("/")
                require(parent !in files) { "ZIP file/directory conflict" }
                dirs.add(parent)
            }
            if (entry.isDirectory) {
                require(key !in files) { "ZIP file/directory conflict" }
                dirs.add(key)
            } else {
                require(key !in dirs) { "ZIP file/directory conflict" }
                files.add(key)
            }
        }
    }

    /** Throws on invalid structure, inconsistent metadata or exceeded limits. */
    fun inspect(stagedZip: Path, limits: ArchiveLimits = ArchiveLimits()): ArchiveInspection {
        require(Files.isRegularFile(stagedZip, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        require(Files.size(stagedZip) in 1..limits.maxCompressedBytes) { "Compressed ZIP exceeds limit" }
        var inflated = 0L
        ZipFile(stagedZip.toFile()).use { central ->
            require(central.size() in 1..limits.maxEntries) { "ZIP entry count exceeds limit or empty archive" }
            val entries = linkedMapOf<String, ZipEntry>()
            val paths = Paths(limits)
            var declared = 0L
            val iterator = central.entries()
            while (iterator.hasMoreElements()) {
                val entry = iterator.nextElement()
                paths.add(entry)
                require(entries.put(entry.name, entry) == null) { "Duplicate ZIP entry" }
                require(entry.method == ZipEntry.STORED || entry.method == ZipEntry.DEFLATED)
                require(entry.size in 0..limits.maxEntryBytes && entry.size <= limits.maxInflatedBytes - declared)
                require(entry.compressedSize in 0..limits.maxCompressedBytes && entry.crc >= 0)
                require(!entry.isDirectory || entry.size == 0L) { "ZIP directory contains data" }
                declared += entry.size
            }

            val seen = HashSet<String>()
            ZipInputStream(Files.newInputStream(stagedZip)).use { zip ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(seen.size < limits.maxEntries && seen.add(entry.name)) { "Duplicate local ZIP entry" }
                    val index = requireNotNull(entries[entry.name]) { "ZIP local/central entry mismatch" }
                    require(index.method == entry.method && index.isDirectory == entry.isDirectory)
                    val crc = CRC32()
                    var size = 0L
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        require(count.toLong() <= limits.maxEntryBytes - size &&
                            count.toLong() <= limits.maxInflatedBytes - inflated &&
                            count.toLong() <= index.size - size) { "Inflated ZIP exceeds limit" }
                        crc.update(buffer, 0, count)
                        size += count
                        inflated += count
                    }
                    require(index.size == size && index.crc == crc.value &&
                        index.compressedSize == entry.compressedSize) { "ZIP metadata mismatch" }
                    zip.closeEntry()
                }
            }
            require(seen == entries.keys && inflated == declared) { "ZIP entry mismatch" }
            return ArchiveInspection(seen.size, inflated)
        }
    }
}
