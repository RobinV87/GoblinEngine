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
