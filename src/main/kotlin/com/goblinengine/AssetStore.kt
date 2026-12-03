package com.goblinengine

import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.LinkOption

data class AssetMetadata(val sha256: String, val size: Long)
data class AssetInventory(val assets: List<AssetMetadata>, val totalBytes: Long)

/** Content-addressed permanent storage. One owner per trusted private directory. */
class AssetStore(private val root: Path, private val maxBytes: Int = 16 * 1024 * 1024) {
    private val hashPattern = Regex("[0-9a-f]{64}")
    init {
        require(maxBytes > 0)
        require(Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
    }
    private fun path(id: String): Path {
        require(hashPattern.matches(id)) { "Invalid asset identifier" }
        return Storage.assetPath(root, id + ".blob")
    }
    @Synchronized fun put(input: InputStream): AssetMetadata {
        val bytes = Storage.readBounded(input, maxBytes)
        require(bytes.isNotEmpty()) { "Empty asset" }
        val id = Storage.sha256(bytes)
        val target = path(id)
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            check(Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))
            if (!verify(id)) Storage.writeAtomic(target, bytes)
        } else Storage.writeAtomic(target, bytes)
        return AssetMetadata(id, bytes.size.toLong())
    }
    @Synchronized fun find(id: String): Path? {
        val target = path(id)
        return target.takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && Files.size(it) in 1L..maxBytes.toLong() }
    }
    @Synchronized fun verify(id: String): Boolean {
        val target = find(id) ?: return false
        return Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS).use {
            Storage.sha256(Storage.readBounded(it, maxBytes)) == id
        }
    }
    @Synchronized fun inventory(): AssetInventory {
        val assets = mutableListOf<AssetMetadata>()
        Files.newDirectoryStream(root, "*.blob").use { entries ->
            for (entry in entries) {
                val id = entry.fileName.toString().removeSuffix(".blob")
                if (hashPattern.matches(id) && Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    assets.add(AssetMetadata(id, Files.size(entry)))
                }
            }
        }
        return AssetInventory(assets.sortedBy { it.sha256 }, assets.sumOf { it.size })
    }
    /** Report only. App must supply complete references, including pending records. */
    @Synchronized fun orphanCandidates(referenced: Set<String>): List<AssetMetadata> {
        require(referenced.all { hashPattern.matches(it) })
        return inventory().assets.filter { it.sha256 !in referenced }
    }
    /** Caller holds exclusive access until backup export completes. */
    @Synchronized fun backupSources(ids: Set<String>): List<BackupSource> =
        ids.sorted().map { id ->
            check(verify(id)) { "Missing or corrupt asset: " + id }
            BackupSource("data/assets/" + id + ".blob", path(id))
        }
}
