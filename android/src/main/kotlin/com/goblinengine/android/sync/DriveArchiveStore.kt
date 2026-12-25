package com.goblinengine.android.sync

import com.goblinengine.sync.ArchiveStore
import com.goblinengine.sync.ArchiveProtection
import com.goblinengine.sync.SnapshotEnvelope
import com.goblinengine.sync.VaultArchiveEntry
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.util.UUID

internal class DriveHttpError(val status: Int) : IllegalStateException("Drive HTTP $status")

/** Drive tokens are short-lived and memory-only. No arbitrary URLs, redirects,
 * public links, full-Drive scope, updates, or deletes. */
internal class DriveArchiveStore(private val token: String) : ArchiveStore {
    init { require(token.isNotBlank() && token.length <= 8192 && token.none { it.isWhitespace() || it.isISOControl() }) }
    private val api = "https://www.googleapis.com/drive/v3"
    private val fields = "id,name,size,createdTime,mimeType,appProperties,trashed"
    private val mime = "application/octet-stream"
    private val maxBytes = SnapshotEnvelope.MAX_PLAINTEXT + SnapshotEnvelope.OVERHEAD

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    private fun validId(id: String): String = id.also { require(it.matches(Regex("[A-Za-z0-9_-]{1,256}"))) }

    private fun connection(url: String, method: String): HttpURLConnection {
        val uri = URI(url)
        require(uri.scheme == "https" && uri.host in setOf("www.googleapis.com", "upload.googleapis.com") &&
            uri.userInfo == null && uri.fragment == null && uri.port in listOf(-1, 443))
        return (uri.toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = 15000
            readTimeout = 60000
            useCaches = false
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept-Encoding", "identity")
        }
    }

    private fun read(c: HttpURLConnection, max: Int): ByteArray {
        val declared = c.contentLengthLong
        require(declared == -1L || declared in 0..max.toLong())
        return c.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(out.size() + n <= max) { "Drive response exceeds limit" }
                out.write(buffer, 0, n)
            }
            if (declared >= 0) require(out.size().toLong() == declared)
            out.toByteArray()
        }
    }

    private fun json(c: HttpURLConnection): JSONObject {
        val status = c.responseCode
        if (status !in 200..299) throw DriveHttpError(status)
        return JSONObject(String(read(c, 1024 * 1024), Charsets.UTF_8))
    }
    private fun get(url: String): JSONObject = connection(url, "GET").let { c ->
        try { json(c) } finally { c.disconnect() }
    }

    data class Account(val label: String, val fingerprint: String)

    fun accountIdentity(): Account {
        val user = get("$api/about?fields=" + encode("user(displayName,emailAddress,permissionId)")).getJSONObject("user")
        val label = user.optString("emailAddress").ifBlank { user.optString("displayName").ifBlank { "Google account (address unavailable)" } }
        // No email, tokens or raw account IDs are persisted by the scheduler.
        val id = user.optString("permissionId").takeIf { !user.isNull("permissionId") && it.isNotBlank() && it.length <= 1024 }
        val fingerprint = id?.let { java.security.MessageDigest.getInstance("SHA-256")
            .digest(("goblinsync-drive-account:" + it).toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 255) } }.orEmpty()
        return Account(label, fingerprint)
    }

    fun accountLabel(): String = accountIdentity().label

    private fun parse(app: String, obj: JSONObject): VaultArchiveEntry {
        val props = obj.getJSONObject("appProperties")
        val protection = ArchiveProtection.fromFormat(props.getString("goblinFormat"))
        require(props.getString("goblinApp") == app)
        val id = props.getString("goblinArchive")
        require(UUID.fromString(id).toString() == id)
        require(!obj.optBoolean("trashed") && obj.getString("mimeType") == mime)
        // The user may rename or move their file; archive identity lives in
        // appProperties and is checked by ArchiveVault for the chosen mode.
        return VaultArchiveEntry(app, id, validId(obj.getString("id")),
            Instant.parse(obj.getString("createdTime")).toEpochMilli(), obj.getString("size").toLong(), protection)
    }

    override fun list(app: String): List<VaultArchiveEntry> {
        SnapshotEnvelope.validateApp(app)
        val query = "trashed = false and (appProperties has { key='goblinFormat' and value='archive-v1' } or appProperties has { key='goblinFormat' and value='archive-standard-v1' }) and appProperties has { key='goblinApp' and value='$app' }"
        val result = mutableListOf<VaultArchiveEntry>()
        val seen = mutableSetOf<String>()
        var page: String? = null
        do {
            val url = "$api/files?spaces=drive&corpora=user&pageSize=100&q=" + encode(query) +
                "&fields=" + encode("nextPageToken,incompleteSearch,files($fields)") +
                (page?.let { "&pageToken=" + encode(it) } ?: "")
            val response = get(url)
            require(!response.optBoolean("incompleteSearch")) { "Incomplete Drive listing" }
            val files = response.getJSONArray("files")
            for (i in 0 until files.length()) {
                result.add(parse(app, files.getJSONObject(i)))
                require(result.size <= 500) { "Too many archives to list safely" }
            }
            page = response.optString("nextPageToken").takeIf { it.isNotBlank() }
            if (page != null) require(page.length <= 8192 && seen.add(page) && seen.size <= 20)
        } while (page != null)
        return result
    }

    override fun create(app: String, archiveId: String, encrypted: ByteArray): VaultArchiveEntry =
        upload(app, archiveId, encrypted, ArchiveProtection.ENCRYPTED)

    override fun createStandard(app: String, archiveId: String, bytes: ByteArray): VaultArchiveEntry =
        upload(app, archiveId, bytes, ArchiveProtection.STANDARD)

    private fun upload(app: String, archiveId: String, bytes: ByteArray, protection: ArchiveProtection): VaultArchiveEntry {
        SnapshotEnvelope.validateApp(app)
        require(UUID.fromString(archiveId).toString() == archiveId)
        require(bytes.size in SnapshotEnvelope.OVERHEAD + 1..maxBytes)
        val suffix = if (protection == ArchiveProtection.ENCRYPTED) "gsv" else "gsvplain"
        val metadata = JSONObject().put("name", "GoblinSync-$app-$archiveId.$suffix")
            .put("mimeType", mime).put("appProperties", JSONObject()
                .put("goblinFormat", protection.format).put("goblinApp", app).put("goblinArchive", archiveId))
            .toString().toByteArray(Charsets.UTF_8)
        val init = connection("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=" + encode(fields), "POST")
        val session = try {
            init.doOutput = true
            init.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            init.setRequestProperty("X-Upload-Content-Type", mime)
            init.setRequestProperty("X-Upload-Content-Length", bytes.size.toString())
            init.setFixedLengthStreamingMode(metadata.size)
            init.outputStream.use { it.write(metadata) }
            val status = init.responseCode
            if (status !in 200..299) throw DriveHttpError(status)
            init.getHeaderField("Location") ?: error("No Drive upload session")
        } finally { init.disconnect() }
        val upload = connection(session, "PUT")
        try {
            upload.doOutput = true
            upload.setRequestProperty("Content-Type", mime)
            upload.setFixedLengthStreamingMode(bytes.size)
            upload.outputStream.use { it.write(bytes) }
            // Foreground pilot: one media PUT. On interruption the user can
            // refresh the archive list before retrying; no blind overwrite.
            return parse(app, json(upload)).also { require(it.archiveId == archiveId && it.encryptedBytes == bytes.size.toLong() && it.protection == protection) }
        } finally { upload.disconnect() }
    }

    override fun read(entry: VaultArchiveEntry): ByteArray {
        val id = validId(entry.providerId)
        val current = parse(entry.app, get("$api/files/$id?fields=" + encode(fields)))
        require(current == entry) { "Selected Drive archive changed; refresh the list" }
        val c = connection("$api/files/$id?alt=media", "GET")
        try {
            val status = c.responseCode
            if (status != 200) throw DriveHttpError(status)
            return read(c, maxBytes).also { require(it.size.toLong() == entry.encryptedBytes) }
        } finally { c.disconnect() }
    }
}
