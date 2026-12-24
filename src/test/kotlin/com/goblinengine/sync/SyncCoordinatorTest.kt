package com.goblinengine.sync

import org.junit.Assert.*
import org.junit.Test

class SyncCoordinatorTest {
    private val key = ByteArray(32)
    private val app = "bookgoblin"
    private class Adapter(var data: ByteArray = "local".toByteArray()) : SyncAdapter {
        var restores = 0
        var reject = false
        override fun exportSnapshot() = data.copyOf()
        override fun mergeSnapshot(snapshot: ByteArray) {
            if (reject) error("App rejected incoming schema")
            restores++
            data = snapshot.copyOf()
        }
    }
    private class Transport : SyncTransport {
        var revision = 0L
        var data = byteArrayOf()
        var uploads = 0
        var loseAck = false
        var conflictOnPush = false
        override fun latestRevision(app: String) = revision
        override fun push(app: String, expectedParent: Long, recoveryKey: ByteArray, snapshot: ByteArray): Long {
            if (conflictOnPush) {
                revision++
                data = "other device".toByteArray()
                throw SyncConflict(revision)
            }
            if (expectedParent != revision) throw SyncConflict(revision)
            revision++
            uploads++
            data = snapshot.copyOf()
            if (loseAck) throw java.io.IOException("Response lost")
            return revision
        }
        override fun pull(app: String, recoveryKey: ByteArray, requestedRevision: Long?, minimumLatestRevision: Long): RemoteSnapshot {
            require(requestedRevision == revision && revision >= minimumLatestRevision)
            return RemoteSnapshot(revision, data.copyOf())
        }
    }

    @Test fun initialBackupAndUnchangedSnapshotDoNotDuplicate() {
        val adapter = Adapter()
        val remote = Transport()
        val first = SyncCoordinator.backup(app, key, SyncCheckpoint(), adapter, remote)
        assertEquals(SyncPhase.BACKED_UP, first.phase)
        assertEquals(1L, first.checkpoint.revision)
        val again = SyncCoordinator.backup(app, key, first.checkpoint, adapter, remote)
        assertEquals(SyncPhase.UP_TO_DATE, again.phase)
        assertEquals(first.checkpoint, again.checkpoint)
        assertEquals(1, remote.uploads)
        assertEquals(0, adapter.restores)
    }

    @Test fun freshDeviceCannotOverwriteExistingVault() {
        val adapter = Adapter()
        val remote = Transport().apply { revision = 3; data = "remote".toByteArray() }
        val result = SyncCoordinator.backup(app, key, SyncCheckpoint(), adapter, remote)
        assertEquals(SyncPhase.REMOTE_CHANGED, result.phase)
        assertEquals(3L, result.remoteRevision)
        assertEquals(0L, result.checkpoint.revision)
        assertEquals(0, remote.uploads)
        assertEquals(0, adapter.restores)
        assertArrayEquals("local".toByteArray(), adapter.data)
    }

    @Test fun lostUploadAcknowledgementCanBeReconciledWithoutAnotherWrite() {
        val adapter = Adapter()
        val remote = Transport().apply { loseAck = true }
        assertThrows(java.io.IOException::class.java) {
            SyncCoordinator.backup(app, key, SyncCheckpoint(), adapter, remote)
        }
        remote.loseAck = false
        val result = SyncCoordinator.backup(app, key, SyncCheckpoint(), adapter, remote)
        assertEquals(SyncPhase.UP_TO_DATE, result.phase)
        assertEquals(1L, result.checkpoint.revision)
        assertEquals(1, remote.uploads)
    }

    @Test fun remoteRaceNeverTriggersAutomaticMerge() {
        val adapter = Adapter()
        val remote = Transport().apply { conflictOnPush = true }
        val result = SyncCoordinator.backup(app, key, SyncCheckpoint(), adapter, remote)
        assertEquals(SyncPhase.REMOTE_CHANGED, result.phase)
        assertEquals(SyncCheckpoint(), result.checkpoint)
        assertEquals(0, adapter.restores)
    }

    @Test fun onlyApprovedLatestRevisionIsRestored() {
        val adapter = Adapter()
        val remote = Transport().apply { revision = 2; data = "remote".toByteArray() }
        val stale = SyncCoordinator.recover(app, key, SyncCheckpoint(), 1, adapter, remote)
        assertEquals(SyncPhase.REMOTE_CHANGED, stale.phase)
        assertEquals(0, adapter.restores)
        adapter.reject = true
        assertThrows(IllegalStateException::class.java) {
            SyncCoordinator.recover(app, key, SyncCheckpoint(), 2, adapter, remote)
        }
        assertArrayEquals("local".toByteArray(), adapter.data)
        adapter.reject = false
        val recovered = SyncCoordinator.recover(app, key, SyncCheckpoint(), 2, adapter, remote)
        assertEquals(SyncPhase.RECOVERED, recovered.phase)
        assertEquals(2L, recovered.checkpoint.revision)
        assertEquals(1, adapter.restores)
        assertArrayEquals("remote".toByteArray(), adapter.data)
    }

    @Test fun rollbackStopsBackup() {
        val remote = Transport()
        val adapter = Adapter()
        val first = SyncCoordinator.backup(app, key, SyncCheckpoint(), adapter, remote)
        remote.revision = 0
        assertThrows(IllegalArgumentException::class.java) {
            SyncCoordinator.backup(app, key, first.checkpoint, adapter, remote)
        }
        assertEquals(1, remote.uploads)
    }
}
