package com.goblinengine.sync

import java.nio.charset.StandardCharsets
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Archive providers are not transactional SyncTransports. They create unique
 * objects and expose an explicit recovery list. No last-writer-wins pointer. */
data class VaultArchiveEntry(
    val app: String,
    val archiveId: String,
    val providerId: String,
    val createdMillis: Long,
    val encryptedBytes: Long,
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
    fun read(entry: VaultArchiveEntry): ByteArray
}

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
                require(it.app == app && it.archiveId == id && it.encryptedBytes == encrypted.size.toLong())
            }
        } finally { derived.fill(0) }
    }

    /** Restore only an explicitly selected object. Provider metadata is not
     * trusted to establish ordering or integrity; authentication precedes merge. */
    fun recover(app: String, key: ByteArray, entry: VaultArchiveEntry, adapter: SyncAdapter, store: ArchiveStore) {
        require(entry.app == app)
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
