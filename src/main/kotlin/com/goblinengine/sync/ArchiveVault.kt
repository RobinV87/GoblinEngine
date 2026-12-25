package com.goblinengine.sync

import java.nio.charset.StandardCharsets
import java.util.UUID
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class ArchiveProtection(val format: String) {
    ENCRYPTED("archive-v1"), STANDARD("archive-standard-v1");

    companion object {
        fun fromFormat(format: String): ArchiveProtection = entries.singleOrNull { it.format == format }
            ?: throw IllegalArgumentException("Unsupported archive format")
    }
}

/** Archive providers are not transactional SyncTransports. They create unique
 * objects and expose an explicit recovery list. No last-writer-wins pointer. */
data class VaultArchiveEntry(
    val app: String,
    val archiveId: String,
    val providerId: String,
    val createdMillis: Long,
    // Historical field name: stored length for either archive protection mode.
    val encryptedBytes: Long,
    val protection: ArchiveProtection = ArchiveProtection.ENCRYPTED,
) {
    init {
        SnapshotEnvelope.validateApp(app)
        require(UUID.fromString(archiveId).toString() == archiveId)
        require(providerId.isNotBlank() && providerId.length <= 1024)
        require(createdMillis >= 0)
        require(encryptedBytes in (SnapshotEnvelope.OVERHEAD + 1L)..(SnapshotEnvelope.MAX_PLAINTEXT + SnapshotEnvelope.OVERHEAD).toLong())
    }
}

interface ArchiveStore {
    fun list(app: String): List<VaultArchiveEntry>
    /** Create only, no update or replacement of an existing object. */
    fun create(app: String, archiveId: String, encrypted: ByteArray): VaultArchiveEntry
    /** Explicit opt-in; providers must never fall back to an unencrypted write. */
    fun createStandard(app: String, archiveId: String, bytes: ByteArray): VaultArchiveEntry =
        throw UnsupportedOperationException("Standard archives are not supported by this provider")
    fun read(entry: VaultArchiveEntry): ByteArray
}

/** Optional consumer-owned, read-only validation and human-readable counts.
 * Preview implementations must never write local data. */
interface ArchiveSnapshotInspector {
    fun inspectSnapshot(snapshot: ByteArray): ArchiveSnapshotInspection
}

data class ArchiveSnapshotInspection(val description: String, val canRestore: Boolean = true)
data class StandardArchivePreview(val sha256: String, val description: String, val canRestore: Boolean = true)

object ArchiveVault {
    // Domain separation from revision-based server snapshots and other apps.
    // Authenticating the unique archive ID prevents swapping two archives.
    private fun archiveKey(app: String, archiveId: String, recoveryKey: ByteArray): ByteArray {
        SnapshotEnvelope.validateApp(app)
        require(UUID.fromString(archiveId).toString() == archiveId)
        require(recoveryKey.size == 32)
        return Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(recoveryKey, "HmacSHA256"))
            doFinal("goblinsync:archive:v1\n$app\n$archiveId".toByteArray(StandardCharsets.UTF_8))
        }
    }

    fun list(app: String, store: ArchiveStore): List<VaultArchiveEntry> {
        SnapshotEnvelope.validateApp(app)
        return store.list(app).also { entries ->
            require(entries.size <= 500 && entries.all { it.app == app })
            require(entries.map { it.archiveId }.distinct().size == entries.size) { "Duplicate archive identity" }
        }.sortedWith(compareByDescending<VaultArchiveEntry> { it.createdMillis }.thenBy { it.archiveId })
    }

    fun backup(app: String, key: ByteArray, adapter: SyncAdapter, store: ArchiveStore): VaultArchiveEntry {
        val id = UUID.randomUUID().toString()
        val derived = archiveKey(app, id, key)
        try {
            // The adapter owns its exported bytes; do not zero a buffer it
            // might retain. Encryption creates a separate ciphertext array.
            val plain = adapter.exportSnapshot()
            val encrypted = SnapshotEnvelope.encrypt(app, 0, derived, plain)
            return store.create(app, id, encrypted).also {
                require(it.app == app && it.archiveId == id && it.encryptedBytes == encrypted.size.toLong() &&
                    it.protection == ArchiveProtection.ENCRYPTED)
            }
        } finally { derived.fill(0) }
    }

    // Standard archives are plaintext with a domain-separated SHA-256 checksum.
    // This detects accidental damage and identity mixups, NOT hostile edits
    // by a party who can rewrite the file and recompute the checksum.
    private fun standardDigest(app: String, archiveId: String, plain: ByteArray): ByteArray {
        SnapshotEnvelope.validateApp(app)
        require(UUID.fromString(archiveId).toString() == archiveId)
        require(plain.size in 1..SnapshotEnvelope.MAX_PLAINTEXT)
        return MessageDigest.getInstance("SHA-256").run {
            update("goblinsync:archive-standard:v1\n$app\n$archiveId\n".toByteArray(StandardCharsets.UTF_8))
            digest(plain)
        }
    }

    /** Explicitly chosen standard mode. The cloud account controls access;
     * content is readable to the provider and anyone granted file access. */
    fun backupStandard(app: String, adapter: SyncAdapter, store: ArchiveStore): VaultArchiveEntry {
        val id = UUID.randomUUID().toString()
        val plain = adapter.exportSnapshot()
        val bytes = standardDigest(app, id, plain) + plain
        return store.createStandard(app, id, bytes).also {
            require(it.app == app && it.archiveId == id && it.encryptedBytes == bytes.size.toLong() &&
                it.protection == ArchiveProtection.STANDARD)
        }
    }

    /** Read back a newly uploaded object and compare its complete bytes to
     * the original upload before reporting a verified backup. */
    fun backupStandardVerified(app: String, adapter: SyncAdapter, store: ArchiveStore): VaultArchiveEntry {
        val id = UUID.randomUUID().toString()
        val plain = adapter.exportSnapshot()
        val bytes = standardDigest(app, id, plain) + plain
        val entry = store.createStandard(app, id, bytes)
        require(entry.app == app && entry.archiveId == id && entry.encryptedBytes == bytes.size.toLong() &&
            entry.protection == ArchiveProtection.STANDARD)
        require(MessageDigest.isEqual(bytes, store.read(entry))) { "Uploaded archive could not be verified" }
        return entry
    }

    private fun readStandard(app: String, entry: VaultArchiveEntry, store: ArchiveStore): ByteArray {
        require(entry.app == app && entry.protection == ArchiveProtection.STANDARD)
        val bytes = store.read(entry)
        require(bytes.size.toLong() == entry.encryptedBytes &&
            bytes.size in 33..(SnapshotEnvelope.MAX_PLAINTEXT + 32))
        val plain = bytes.copyOfRange(32, bytes.size)
        require(MessageDigest.isEqual(bytes.copyOfRange(0, 32), standardDigest(app, entry.archiveId, plain))) {
            "Standard archive checksum mismatch"
        }
        return plain
    }

    private fun fingerprint(plain: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(plain)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    fun previewStandard(app: String, entry: VaultArchiveEntry, adapter: SyncAdapter, store: ArchiveStore): StandardArchivePreview {
        val plain = readStandard(app, entry, store)
        val hash = fingerprint(plain)
        val inspection = (adapter as? ArchiveSnapshotInspector)?.inspectSnapshot(plain)
            ?: ArchiveSnapshotInspection("Archive checksum verified. This app will validate its contents during recovery.")
        return StandardArchivePreview(hash, inspection.description, inspection.canRestore)
    }

    fun recoverStandard(app: String, entry: VaultArchiveEntry, adapter: SyncAdapter, store: ArchiveStore) {
        adapter.mergeSnapshot(readStandard(app, entry, store))
    }

    /** Re-read and bind recovery to the bytes the user explicitly previewed.
     * The app adapter must still revalidate against current local state. */
    fun recoverPreviewedStandard(app: String, entry: VaultArchiveEntry, preview: StandardArchivePreview,
                                 adapter: SyncAdapter, store: ArchiveStore) {
        require(preview.canRestore) { "Recovery preview rejected" }
        val plain = readStandard(app, entry, store)
        require(fingerprint(plain) == preview.sha256) { "Archive changed after preview" }
        adapter.mergeSnapshot(plain)
    }

    /** Restore only an explicitly selected object. Provider metadata is not
     * trusted to establish ordering or integrity; authentication precedes merge. */
    fun recover(app: String, key: ByteArray, entry: VaultArchiveEntry, adapter: SyncAdapter, store: ArchiveStore) {
        require(entry.app == app && entry.protection == ArchiveProtection.ENCRYPTED)
        val derived = archiveKey(app, entry.archiveId, key)
        try {
            val bytes = store.read(entry)
            require(bytes.size.toLong() == entry.encryptedBytes)
            val plain = SnapshotEnvelope.decrypt(app, 0, derived, bytes)
            // The app may retain the supplied buffer as part of its merge.
            adapter.mergeSnapshot(plain)
        } finally { derived.fill(0) }
    }
}
