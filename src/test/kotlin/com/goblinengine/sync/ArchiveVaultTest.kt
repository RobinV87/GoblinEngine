package com.goblinengine.sync

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ArchiveVaultTest {
    private val key = ByteArray(32) { it.toByte() }
    private val app = "bookgoblin"
    private class Adapter(var data: ByteArray = "book notes".toByteArray()) : SyncAdapter {
        var restores = 0
        override fun exportSnapshot() = data.copyOf()
        override fun mergeSnapshot(snapshot: ByteArray) {
            restores++
            data = snapshot.copyOf()
        }
    }
    private class Store : ArchiveStore {
        val records = mutableListOf<VaultArchiveEntry>()
        val contents = mutableMapOf<String, ByteArray>()
        override fun list(app: String) = records.filter { it.app == app }
        override fun create(app: String, archiveId: String, encrypted: ByteArray): VaultArchiveEntry {
            require(!contents.containsKey(archiveId))
            contents[archiveId] = encrypted.copyOf()
            return VaultArchiveEntry(app, archiveId, "file-$archiveId", records.size.toLong(), encrypted.size.toLong())
                .also { records.add(it) }
        }
        override fun createStandard(app: String, archiveId: String, bytes: ByteArray): VaultArchiveEntry {
            require(!contents.containsKey(archiveId))
            contents[archiveId] = bytes.copyOf()
            return VaultArchiveEntry(app, archiveId, "file-$archiveId", records.size.toLong(),
                bytes.size.toLong(), ArchiveProtection.STANDARD).also { records.add(it) }
        }
        override fun read(entry: VaultArchiveEntry) = contents.getValue(entry.archiveId).copyOf()
    }

    @Test fun backupsAreSeparateEncryptedObjectsAndRecoveryIsExplicit() {
        val store = Store()
        val adapter = Adapter()
        val first = ArchiveVault.backup(app, key, adapter, store)
        adapter.data = "more notes".toByteArray()
        val second = ArchiveVault.backup(app, key, adapter, store)
        assertNotEquals(first.archiveId, second.archiveId)
        assertEquals(2, store.contents.size)
        assertEquals(listOf(second, first), ArchiveVault.list(app, store))
        assertFalse(store.contents.getValue(first.archiveId).contentEquals("book notes".toByteArray()))
        assertEquals(0, adapter.restores)
        ArchiveVault.recover(app, key, first, adapter, store)
        assertArrayEquals("book notes".toByteArray(), adapter.data)
        assertEquals(1, adapter.restores)
    }

    @Test fun wrongKeyAndTamperNeverReachAdapter() {
        val store = Store()
        val adapter = Adapter()
        val entry = ArchiveVault.backup(app, key, adapter, store)
        assertThrows(javax.crypto.AEADBadTagException::class.java) {
            ArchiveVault.recover(app, ByteArray(32), entry, adapter, store)
        }
        val bytes = store.contents.getValue(entry.archiveId)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        assertThrows(javax.crypto.AEADBadTagException::class.java) {
            ArchiveVault.recover(app, key, entry, adapter, store)
        }
        assertEquals(0, adapter.restores)
    }

    @Test fun swappedArchiveIdentityAndCrossAppRecoveryAreRejected() {
        val store = Store()
        val adapter = Adapter()
        val a = ArchiveVault.backup(app, key, adapter, store)
        val b = ArchiveVault.backup(app, key, adapter, store)
        store.contents[b.archiveId] = store.contents.getValue(a.archiveId)
        assertThrows(javax.crypto.AEADBadTagException::class.java) {
            ArchiveVault.recover(app, key, b, adapter, store)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ArchiveVault.recover("goblinreader", key, a, adapter, store)
        }
        assertEquals(0, adapter.restores)
    }

    @Test fun standardBackupsRecoverWithoutKeyAndCoexistWithEncryptedArchives() {
        val store = Store()
        val adapter = Adapter()
        val old = ArchiveVault.backup(app, key, adapter, store)
        adapter.data = "new notes".toByteArray()
        val standard = ArchiveVault.backupStandard(app, adapter, store)
        assertEquals(ArchiveProtection.STANDARD, standard.protection)
        assertArrayEquals("new notes".toByteArray(), store.contents.getValue(standard.archiveId).copyOfRange(32, standard.encryptedBytes.toInt()))
        assertEquals(listOf(standard, old), ArchiveVault.list(app, store))
        ArchiveVault.recoverStandard(app, standard, adapter, store)
        assertArrayEquals("new notes".toByteArray(), adapter.data)
        ArchiveVault.recover(app, key, old, adapter, store)
        assertArrayEquals("book notes".toByteArray(), adapter.data)
        assertThrows(IllegalArgumentException::class.java) {
            ArchiveVault.recoverStandard(app, old, adapter, store)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ArchiveVault.recover(app, key, standard, adapter, store)
        }
        assertEquals(2, adapter.restores)
    }

    @Test fun standardChecksumRejectsCorruptOrSwappedPayloadBeforeMerge() {
        val store = Store()
        val adapter = Adapter()
        val a = ArchiveVault.backupStandard(app, adapter, store)
        val b = ArchiveVault.backupStandard(app, adapter, store)
        store.contents[b.archiveId] = store.contents.getValue(a.archiveId).copyOf()
        assertThrows(IllegalArgumentException::class.java) {
            ArchiveVault.recoverStandard(app, b, adapter, store)
        }
        val bytes = store.contents.getValue(a.archiveId)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) {
            ArchiveVault.recoverStandard(app, a, adapter, store)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ArchiveVault.recoverStandard("goblinreader", a, adapter, store)
        }
        assertEquals(0, adapter.restores)
    }

    @Test fun verifiedStandardBackupRequiresExactReadBack() {
        val store = Store()
        val adapter = Adapter()
        val entry = ArchiveVault.backupStandardVerified(app, adapter, store)
        assertEquals(ArchiveProtection.STANDARD, entry.protection)
        val corrupt = object : ArchiveStore by store {
            override fun read(entry: VaultArchiveEntry): ByteArray = store.read(entry).also {
                it[it.lastIndex] = (it.last().toInt() xor 1).toByte()
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ArchiveVault.backupStandardVerified(app, adapter, corrupt)
        }
        assertEquals(0, adapter.restores)
        assertEquals(2, store.records.size) // failed verification never deletes an uploaded file
    }

    @Test fun previewIsReadOnlyAndExactApprovedBytesAreRequired() {
        val store = Store()
        val adapter = Adapter()
        val entry = ArchiveVault.backupStandardVerified(app, adapter, store)
        val inspecting = object : SyncAdapter by adapter, ArchiveSnapshotInspector {
            override fun inspectSnapshot(snapshot: ByteArray): ArchiveSnapshotInspection {
                assertArrayEquals("book notes".toByteArray(), snapshot)
                return ArchiveSnapshotInspection("2 notes")
            }
        }
        val preview = ArchiveVault.previewStandard(app, entry, inspecting, store)
        assertEquals("2 notes", preview.description)
        assertTrue(preview.canRestore)
        assertEquals(0, adapter.restores)
        // Rewrite with a valid checksum and the same length/identity.
        val changed = "fake notes".toByteArray()
        val digest = java.security.MessageDigest.getInstance("SHA-256").run {
            update("goblinsync:archive-standard:v1\n$app\n${entry.archiveId}\n".toByteArray(Charsets.UTF_8))
            digest(changed)
        }
        store.contents[entry.archiveId] = digest + changed
        assertThrows(IllegalArgumentException::class.java) {
            ArchiveVault.recoverPreviewedStandard(app, entry, preview, inspecting, store)
        }
        assertEquals(0, adapter.restores)
    }

    @Test fun blockedPreviewDoesNotPermitRecoveryAndSuccessfulPreviewMergesOnce() {
        val store = Store()
        val adapter = Adapter()
        val entry = ArchiveVault.backupStandardVerified(app, adapter, store)
        val blocked = object : SyncAdapter by adapter, ArchiveSnapshotInspector {
            override fun inspectSnapshot(snapshot: ByteArray) = ArchiveSnapshotInspection("Conflict", false)
        }
        val preview = ArchiveVault.previewStandard(app, entry, blocked, store)
        assertFalse(preview.canRestore)
        assertThrows(IllegalArgumentException::class.java) {
            ArchiveVault.recoverPreviewedStandard(app, entry, preview, blocked, store)
        }
        assertEquals(0, adapter.restores)
        val accepted = ArchiveVault.previewStandard(app, entry, adapter, store)
        ArchiveVault.recoverPreviewedStandard(app, entry, accepted, adapter, store)
        assertEquals(1, adapter.restores)
    }

    @Test fun duplicateIdentitiesAndInvalidSizesAreRejected() {
        val store = Store()
        val entry = ArchiveVault.backup(app, key, Adapter(), store)
        store.records.add(entry.copy(providerId = "another-file"))
        assertThrows(IllegalArgumentException::class.java) { ArchiveVault.list(app, store) }
        assertThrows(IllegalArgumentException::class.java) {
            VaultArchiveEntry(app, UUID.randomUUID().toString(), "file", 0, 0)
        }
    }
}
