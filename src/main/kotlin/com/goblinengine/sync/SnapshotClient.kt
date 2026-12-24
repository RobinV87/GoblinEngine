package com.goblinengine.sync

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI

class SyncConflict(val serverRevision: Long) : IllegalStateException("Server revision changed; reconcile before uploading")
class SyncHttpError(val status: Int) : IllegalStateException("GoblinSync HTTP $status")
data class RemoteSnapshot(val revision: Long, val plaintext: ByteArray)

/** Blocking transport; Android callers must invoke on a worker thread.
 * HTTPS is mandatory except for local loopback development/SSH tunnels.
 * Never send the recovery key or auto-accept a conflicting remote snapshot. */
class SnapshotClient(endpoint: String, private val token: String) : SyncTransport {
    private val base = URI(endpoint)
    init {
        require(base.isAbsolute && base.host != null && base.userInfo == null &&
            base.query == null && base.fragment == null && base.path in listOf("", "/"))
        val local = base.host in setOf("localhost", "127.0.0.1", "[::1]", "::1")
        require(base.scheme == "https" || base.scheme == "http" && local) { "Use HTTPS outside loopback" }
        require(token.matches(Regex("[A-Za-z0-9_-]{43,128}")))
    }

    private fun connection(app: String, suffix: String = ""): HttpURLConnection {
        SnapshotEnvelope.validateApp(app)
        return (base.resolve("/v1/apps/$app/snapshots$suffix").toURL().openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 30_000
            useCaches = false
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept-Encoding", "identity")
        }
    }

    private fun revision(connection: HttpURLConnection): Long =
        connection.getHeaderField("X-Goblin-Revision")?.toLongOrNull()?.takeIf { it >= 0 }
            ?: error("Missing or invalid server revision")

    override fun latestRevision(app: String): Long {
        val c = connection(app, "/latest")
        try {
            c.requestMethod = "HEAD"
            return when (val status = c.responseCode) {
                200 -> revision(c).also { require(it > 0) }
                404 -> revision(c).also { require(it == 0L) }
                else -> throw SyncHttpError(status)
            }
        } finally { c.disconnect() }
    }

    override fun push(app: String, expectedParent: Long, recoveryKey: ByteArray, snapshot: ByteArray): Long {
        val encrypted = SnapshotEnvelope.encrypt(app, expectedParent, recoveryKey, snapshot)
        val c = connection(app)
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/octet-stream")
            c.setRequestProperty("X-Goblin-Parent", expectedParent.toString())
            c.setFixedLengthStreamingMode(encrypted.size)
            c.outputStream.use { it.write(encrypted) }
            when (val status = c.responseCode) {
                201 -> return revision(c).also { require(it == expectedParent + 1) }
                409 -> throw SyncConflict(revision(c))
                else -> throw SyncHttpError(status)
            }
        } finally { c.disconnect() }
    }

    /** Return authenticated bytes only. App adapters must validate their backup
     * schema and merge/restore explicitly. A remembered minimum revision detects
     * obvious rollback to older snapshots when requesting latest. */
    override fun pull(app: String, recoveryKey: ByteArray, requestedRevision: Long?,
             minimumLatestRevision: Long): RemoteSnapshot {
        require(requestedRevision == null || requestedRevision > 0)
        require(minimumLatestRevision >= 0)
        val c = connection(app, "/" + (requestedRevision?.toString() ?: "latest"))
        try {
            val status = c.responseCode
            if (status != 200) throw SyncHttpError(status)
            val actual = revision(c)
            require(actual > 0 && (requestedRevision?.let { it == actual } ?: (actual >= minimumLatestRevision)))
            val limit = SnapshotEnvelope.MAX_PLAINTEXT + SnapshotEnvelope.OVERHEAD
            val declared = c.contentLengthLong
            require(declared in 33L..limit.toLong())
            val bytes = ByteArrayOutputStream(declared.toInt())
            c.inputStream.use { input ->
                val buffer = ByteArray(65536)
                var total = 0
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    require(total <= declared && total <= limit)
                    bytes.write(buffer, 0, n)
                }
                require(total.toLong() == declared)
            }
            return RemoteSnapshot(actual, SnapshotEnvelope.decrypt(app, actual - 1, recoveryKey, bytes.toByteArray()))
        } finally { c.disconnect() }
    }
}
