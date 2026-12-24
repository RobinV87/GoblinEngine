package com.goblinengine.sync

import java.security.MessageDigest

/** Each app owns its schema. Export a consistent, bounded portable snapshot.
 * Restore must validate, stage, preserve a recovery copy and commit a safe merge
 * (or reject). It must never silently discard unsynced local data. */
interface SyncAdapter {
    fun exportSnapshot(): ByteArray
    fun mergeSnapshot(snapshot: ByteArray)
}

interface SyncTransport {
    fun latestRevision(app: String): Long
    fun push(app: String, expectedParent: Long, recoveryKey: ByteArray, snapshot: ByteArray): Long
    fun pull(app: String, recoveryKey: ByteArray, requestedRevision: Long? = null,
             minimumLatestRevision: Long = 0): RemoteSnapshot
}

enum class SyncPhase { NEVER, UP_TO_DATE, BACKED_UP, REMOTE_CHANGED, RECOVERED, RETRY, ERROR }

data class SyncCheckpoint(val revision: Long = 0, val sha256: String = "") {
    init {
        require(revision >= 0)
        require(if (revision == 0L) sha256.isEmpty() else sha256.matches(Regex("[a-f0-9]{64}")))
    }
}

data class SyncOutcome(val phase: SyncPhase, val checkpoint: SyncCheckpoint, val remoteRevision: Long)

object SyncCoordinator {
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    /** Caller serializes operations and durably persists the returned checkpoint.
     * Background work never calls mergeSnapshot. A remote advance stops uploads,
     * even if local data has not changed. Exact authenticated content equality
     * can recover from a lost upload acknowledgement without duplicate revisions. */
    fun backup(app: String, key: ByteArray, prior: SyncCheckpoint, adapter: SyncAdapter,
               transport: SyncTransport): SyncOutcome {
        SnapshotEnvelope.validateApp(app)
        require(key.size == 32)
        val remote = transport.latestRevision(app)
        require(remote >= prior.revision) { "Server history is older than the local checkpoint" }
        val snapshot = adapter.exportSnapshot()
        require(snapshot.size in 1..SnapshotEnvelope.MAX_PLAINTEXT) { "Snapshot exceeds sync size limit" }
        val hash = digest(snapshot)
        if (remote != prior.revision) {
            val existing = transport.pull(app, key, remote, prior.revision)
            require(existing.revision == remote)
            return if (digest(existing.plaintext) == hash)
                SyncOutcome(SyncPhase.UP_TO_DATE, SyncCheckpoint(remote, hash), remote)
            else SyncOutcome(SyncPhase.REMOTE_CHANGED, prior, remote)
        }
        if (prior.revision > 0 && hash == prior.sha256)
            return SyncOutcome(SyncPhase.UP_TO_DATE, prior, remote)
        return try {
            val next = transport.push(app, prior.revision, key, snapshot)
            require(next == prior.revision + 1)
            SyncOutcome(SyncPhase.BACKED_UP, SyncCheckpoint(next, hash), next)
        } catch (conflict: SyncConflict) {
            require(conflict.serverRevision >= prior.revision) { "Server history regressed" }
            SyncOutcome(SyncPhase.REMOTE_CHANGED, prior, conflict.serverRevision)
        }
    }

    /** Only explicit user recovery may call this. Fetch the exact revision the
     * user approved, never a silently changed latest snapshot. Keep the prior
     * checkpoint on any failure. A historical revision is not a new sync base. */
    fun recover(app: String, key: ByteArray, prior: SyncCheckpoint, approvedRevision: Long,
                adapter: SyncAdapter, transport: SyncTransport): SyncOutcome {
        require(approvedRevision > 0 && approvedRevision >= prior.revision)
        val latest = transport.latestRevision(app)
        if (latest != approvedRevision) return SyncOutcome(SyncPhase.REMOTE_CHANGED, prior, latest)
        val remote = transport.pull(app, key, approvedRevision, prior.revision)
        require(remote.revision == approvedRevision)
        require(remote.plaintext.size in 1..SnapshotEnvelope.MAX_PLAINTEXT)
        adapter.mergeSnapshot(remote.plaintext)
        return SyncOutcome(SyncPhase.RECOVERED, SyncCheckpoint(remote.revision, digest(remote.plaintext)), remote.revision)
    }
}
