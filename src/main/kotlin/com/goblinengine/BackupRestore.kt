package com.goblinengine

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile

enum class RestoreCheckpoint { ORIGINAL_MOVED, ACTIVATED }

data class RestoreResult(val manifest: BackupManifest, val recovery: Path?)

/** Offline directory replacement. Caller must close databases and hold exclusive access. */
object BackupRestore {
    fun restore(archive: Path, destination: Path, appId: String, schemas: IntRange,
                limits: BackupLimits = BackupLimits(),
                approve: (BackupManifest) -> Boolean): RestoreResult =
        restoreInternal(archive, destination, appId, schemas, limits, approve) { }

    internal fun restoreInternal(archive: Path, destination: Path, appId: String, schemas: IntRange,
                limits: BackupLimits, approve: (BackupManifest) -> Boolean,
                checkpoint: (RestoreCheckpoint) -> Unit): RestoreResult {
        val target = destination.toAbsolutePath().normalize()
        val parent = requireNotNull(target.parent).toRealPath()
        require(target.parent == parent) { "Destination parent must be canonical" }
        require(!Files.isSymbolicLink(target))
        require(!Files.exists(target) || Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS))
        require(!archive.toRealPath().startsWith(target)) { "Archive must be outside live data" }
        val journal = RestoreJournal(target)
        require(!journal.pending()) { "Recover pending restore first" }
        val work = Files.createTempDirectory(parent, ".goblin-restore-")
        val staged = Files.createDirectory(work.resolve("payload"))
        val copy = work.resolve("backup.zip")
        var recovery: Path? = null
        try {
            // Bound compressed input separately from inflated payload. Allow ZIP overhead.
            val cap = Math.addExact(Math.addExact(limits.maxTotalBytes, limits.maxManifestBytes.toLong()), 128L * 1024 * 1024)
            Files.newInputStream(archive).use { input ->
                Files.newOutputStream(copy).use { output ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        require(n.toLong() <= cap - total) { "Archive exceeds staging limit" }
                        output.write(buffer, 0, n)
                        total += n
                    }
                }
            }
            val manifest = when (val result = BackupValidator.validate(copy, appId, schemas, limits)) {
                is BackupValidation.Valid -> result.manifest
                is BackupValidation.Invalid -> throw IllegalArgumentException(result.reason)
            }
            ZipFile(copy.toFile()).use { zip ->
                val buffer = ByteArray(65536)
                for (entry in manifest.entries) {
                    val path = Storage.assetPath(staged, entry.path.removePrefix("data/"))
                    Files.createDirectories(path.parent)
                    val digest = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    val item = requireNotNull(zip.getEntry(entry.path))
                    zip.getInputStream(item).use { input ->
                        java.io.FileOutputStream(path.toFile()).use { output ->
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                require(n.toLong() <= entry.size - size)
                                output.write(buffer, 0, n)
                                digest.update(buffer, 0, n)
                                size += n
                            }
                            output.fd.sync()
                        }
                    }
                    require(size == entry.size && digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == entry.sha256)
                }
            }
            require(approve(manifest)) { "Restore declined" }
            val hadOriginal = Files.exists(target, LinkOption.NOFOLLOW_LINKS)
            val old = if (hadOriginal) parent.resolve(".goblin-recovery-" + UUID.randomUUID()) else null
            journal.begin(old)
            try {
                if (old != null) {
                    Files.move(target, old, StandardCopyOption.ATOMIC_MOVE)
                    recovery = old
                    checkpoint(RestoreCheckpoint.ORIGINAL_MOVED)
                }
                Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE)
                checkpoint(RestoreCheckpoint.ACTIVATED)
                journal.finish()
            } catch (failure: Exception) {
                try { journal.recover() }
                catch (rollback: Exception) {
                    failure.addSuppressed(rollback)
                    throw IllegalStateException("Recovery pending at " + journal.path, failure)
                }
                throw failure
            }
            return RestoreResult(manifest, recovery)
        } finally {
            // Never delete recovery data; cleanup is best effort and must not mask outcome.
            try {
                Files.walk(work).use { paths ->
                    paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                }
            } catch (_: java.io.IOException) { }
        }
    }
}
