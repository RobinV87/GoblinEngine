package com.goblinengine.android.sync

import com.goblinengine.sync.ArchiveProtection
import com.goblinengine.sync.ArchiveStore
import com.goblinengine.sync.SnapshotEnvelope
import com.goblinengine.sync.VaultArchiveEntry
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Credentials
import java.io.InputStream
import java.util.EnumSet
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

internal enum class NasProtocol { SMB, WEBDAV }

/** Explicit user-selected existing directory. Credentials never travel in URLs. */
internal data class NasDestination(
    val protocol: NasProtocol,
    val endpoint: String,
    val directory: String,
    val username: String,
    val password: String,
    val domain: String = "",
) {
    init {
        require(endpoint.length in 1..2048 && directory.length <= 2048)
        require(username.isNotBlank() && username.length <= 256 && password.length <= 1024 && domain.length <= 256)
        require(listOf(username, password, domain).none { s -> s.any { it.isISOControl() } })
        if (protocol == NasProtocol.SMB) {
            require(endpoint.matches(Regex("[A-Za-z0-9.-]+")) && endpoint.length <= 253)
            require(directory.split('/').all { part ->
                part.isNotBlank() && part == part.trim() && part != "." && part != ".." &&
                    part.none { it in "\\:*?\"<>|" || it.isISOControl() } && !part.endsWith('.')
            }) { "Enter share/folder using forward slashes" }
        } else {
            require(domain.isEmpty() && directory.isEmpty() && ':' !in username)
            webDavRoot(endpoint)
        }
    }

    override fun toString() = "NasDestination(redacted)"

    companion object {
        fun webDavRoot(value: String): HttpUrl {
            val url = value.toHttpUrl()
            require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
                url.query == null && url.fragment == null && url.encodedPath.endsWith('/')) {
                "Use an HTTPS directory URL ending with /, without credentials or query"
            }
            require(url.pathSegments.none { it.contains('/') || it.contains('\\') || it.any(Char::isISOControl) })
            return url
        }
    }
}

internal data class NasFile(val name: String, val size: Long, val modified: Long)
internal interface NasTransport {
    fun list(): List<NasFile>
    fun create(name: String, bytes: ByteArray)
    fun read(name: String, expected: Long): ByteArray
}

internal object NasNames {
    const val suffix = ".gsvplain"
    fun id(app: String, name: String): String? {
        SnapshotEnvelope.validateApp(app)
        val prefix = "GoblinSync-$app-"
        if (!name.startsWith(prefix) || !name.endsWith(suffix)) return null
        val id = name.removePrefix(prefix).removeSuffix(suffix)
        return id.takeIf { runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }
    }
    fun name(app: String, id: String): String {
        SnapshotEnvelope.validateApp(app)
        require(UUID.fromString(id).toString() == id)
        return "GoblinSync-$app-$id$suffix"
    }
}

internal fun readNasBytes(input: InputStream, expected: Long): ByteArray {
    require(expected in 33L..(SnapshotEnvelope.MAX_PLAINTEXT + 32).toLong())
    val bytes = ByteArray(expected.toInt())
    var offset = 0
    while (offset < bytes.size) {
        val n = input.read(bytes, offset, bytes.size - offset)
        require(n > 0) { "Incomplete backup file" }
        offset += n
    }
    require(input.read() == -1) { "Backup length changed" }
    return bytes
}

/** SMB2/3 only, signed session, DFS disabled. FILE_CREATE fails if a file
 * already exists. SMB signing is not confidentiality: use a trusted LAN/VPN. */
internal class SmbNasTransport(private val dest: NasDestination) : NasTransport {
    private fun <T> access(block: (DiskShare, String) -> T): T {
        val parts = dest.directory.split('/')
        val config = SmbConfig.builder().withSigningRequired(true).withDfsEnabled(false)
            .withTimeout(20, TimeUnit.SECONDS).withSoTimeout(20, TimeUnit.SECONDS).build()
        SMBClient(config).use { client ->
            client.connect(dest.endpoint).use { conn ->
                val secret = dest.password.toCharArray()
                try {
                    val session = conn.authenticate(AuthenticationContext(dest.username, secret, dest.domain))
                    (session.connectShare(parts.first()) as DiskShare).use { share ->
                        return block(share, parts.drop(1).joinToString("\\"))
                    }
                } finally { secret.fill('\u0000') }
            }
        }
    }

    private fun path(folder: String, name: String) = if (folder.isEmpty()) name else "$folder\\$name"
    override fun list(): List<NasFile> = access { share, folder ->
        val rows = share.list(folder)
        require(rows.size <= 10000) { "Use a dedicated backup folder" }
        rows.mapNotNull {
            if (it.fileName == "." || it.fileName == ".." ||
                it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L) null
            else NasFile(it.fileName, it.endOfFile, it.lastWriteTime.toEpochMillis().coerceAtLeast(0))
        }
    }
    override fun create(name: String, bytes: ByteArray) = access { share, folder ->
        share.openFile(path(folder, name), EnumSet.of(AccessMask.GENERIC_WRITE), null,
            EnumSet.noneOf(SMB2ShareAccess::class.java), SMB2CreateDisposition.FILE_CREATE,
            EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)).use { file ->
            file.outputStream.use { it.write(bytes) }
        }
    }
    override fun read(name: String, expected: Long): ByteArray = access { share, folder ->
        share.openFile(path(folder, name), EnumSet.of(AccessMask.GENERIC_READ), null,
            EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ), SMB2CreateDisposition.FILE_OPEN,
            EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)).use { file ->
            file.inputStream.use { readNasBytes(it, expected) }
        }
    }
}

/** No redirect, no cleartext fallback, system TLS trust only. Conditional
 * PUT requires a WebDAV server that honors If-None-Match: *. */
internal class WebDavNasTransport(private val dest: NasDestination) : NasTransport {
    private val root = NasDestination.webDavRoot(dest.endpoint)
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS).build()
    private fun request(url: HttpUrl) = Request.Builder().url(url)
        .header("Authorization", Credentials.basic(dest.username, dest.password, Charsets.UTF_8))
    private fun child(name: String): HttpUrl {
        require(name.isNotEmpty() && name.none { it == '/' || it == '\\' || it.isISOControl() } && name !in listOf(".", ".."))
        return root.newBuilder().addPathSegment(name).build()
    }

    override fun list(): List<NasFile> {
        val xml = """<?xml version="1.0" encoding="UTF-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/></d:prop></d:propfind>"""
        val req = request(root).header("Depth", "1")
            .method("PROPFIND", xml.toRequestBody("application/xml; charset=utf-8".toMediaType())).build()
        client.newCall(req).execute().use { response ->
            require(response.code == 207) { "WebDAV directory listing failed" }
            val source = requireNotNull(response.body).source()
            require(!source.request(2L * 1024 * 1024 + 1)) { "WebDAV listing too large" }
            return DavListing.parse(root, source.readByteArray())
        }
    }

    override fun create(name: String, bytes: ByteArray) {
        // Check before PUT as an additional safeguard; the server must enforce
        // the HTTP precondition atomically against concurrent writers.
        require(list().none { it.name == name }) { "Archive already exists" }
        val req = request(child(name)).header("If-None-Match", "*")
            .put(bytes.toRequestBody("application/octet-stream".toMediaType())).build()
        client.newCall(req).execute().use {
            require(it.code == 201) { "WebDAV server did not confirm a new file" }
        }
    }
    override fun read(name: String, expected: Long): ByteArray {
        client.newCall(request(child(name)).get().build()).execute().use {
            require(it.code == 200) { "WebDAV download failed" }
            return requireNotNull(it.body).byteStream().use { input -> readNasBytes(input, expected) }
        }
    }
}

/** Only direct children of the configured HTTPS directory are considered.
 * DTD/entity declarations are rejected before parsing; no external resolver. */
internal object DavListing {
    private fun time(value: String): Long = runCatching {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            isLenient = false; timeZone = TimeZone.getTimeZone("GMT")
        }.parse(value)?.time?.coerceAtLeast(0) ?: 0L
    }.getOrDefault(0)

    fun parse(root: HttpUrl, bytes: ByteArray): List<NasFile> {
        require(bytes.size in 1..(2 * 1024 * 1024))
        val xml = String(bytes, Charsets.UTF_8)
        require(xml.toByteArray(Charsets.UTF_8).contentEquals(bytes))
        require(!xml.contains("<!DOCTYPE", true) && !xml.contains("<!ENTITY", true))
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
        }
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> throw org.xml.sax.SAXException("External entity prohibited") }
        val doc = builder.parse(org.xml.sax.InputSource(java.io.StringReader(xml)))
        require(doc.documentElement.namespaceURI == "DAV:" && doc.documentElement.localName == "multistatus")
        fun org.w3c.dom.Element.children(local: String): List<org.w3c.dom.Element> =
            (0 until childNodes.length).mapNotNull { childNodes.item(it) as? org.w3c.dom.Element }
                .filter { it.namespaceURI == "DAV:" && it.localName == local }
        val responses = doc.documentElement.children("response")
        require(responses.size <= 10000)
        val prefix = root.pathSegments.dropLast(1)
        var folderConfirmed = false
        val files = mutableListOf<NasFile>()
        for (r in responses) {
            val href = r.children("href").singleOrNull()?.textContent?.trim() ?: continue
            val url = root.resolve(href) ?: continue
            if (url.scheme != root.scheme || url.host != root.host || url.port != root.port ||
                url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) continue
            val path = url.pathSegments
            val props = r.children("propstat").filter { p ->
                p.children("status").singleOrNull()?.textContent?.trim()?.split(Regex("\\s+"))?.getOrNull(1) == "200"
            }.flatMap { it.children("prop") }
            if (props.isEmpty()) continue
            val collection = props.any { p -> p.children("resourcetype").any { it.children("collection").isNotEmpty() } }
            if (path == root.pathSegments || path == prefix) {
                if (collection) folderConfirmed = true
                continue
            }
            if (collection || path.size != prefix.size + 1 || path.dropLast(1) != prefix) continue
            val name = path.last()
            if (name.isBlank() || name.any { it == '/' || it == '\\' || it.isISOControl() } || name in listOf(".", "..")) continue
            val size = props.flatMap { it.children("getcontentlength") }.singleOrNull()?.textContent?.trim()?.toLongOrNull() ?: -1
            val modified = props.flatMap { it.children("getlastmodified") }.singleOrNull()?.textContent?.trim().orEmpty()
            files.add(NasFile(name, size, time(modified)))
        }
        require(folderConfirmed) { "WebDAV directory not confirmed" }
        require(files.map { it.name }.distinct().size == files.size) { "Duplicate WebDAV filename" }
        return files
    }
}

internal class NasArchiveStore(private val transport: NasTransport) : ArchiveStore {
    private fun entry(app: String, file: NasFile): VaultArchiveEntry? {
        val id = NasNames.id(app, file.name) ?: return null
        if (file.size !in (SnapshotEnvelope.OVERHEAD + 1L)..(SnapshotEnvelope.MAX_PLAINTEXT + 32).toLong()) return null
        return VaultArchiveEntry(app, id, file.name, file.modified, file.size, ArchiveProtection.STANDARD)
    }
    fun candidateCount(app: String): Int = transport.list().count { NasNames.id(app, it.name) != null }
    override fun list(app: String) = transport.list().mapNotNull { entry(app, it) }
    override fun create(app: String, archiveId: String, encrypted: ByteArray): VaultArchiveEntry =
        throw UnsupportedOperationException("NAS supports standard archives only")
    override fun createStandard(app: String, archiveId: String, bytes: ByteArray): VaultArchiveEntry {
        val name = NasNames.name(app, archiveId)
        require(bytes.size.toLong() in (SnapshotEnvelope.OVERHEAD + 1L)..(SnapshotEnvelope.MAX_PLAINTEXT + 32).toLong())
        require(transport.list().none { it.name == name }) { "Archive already exists" }
        transport.create(name, bytes)
        return requireNotNull(list(app).singleOrNull { it.archiveId == archiveId && it.providerId == name })
            .also { require(it.encryptedBytes == bytes.size.toLong()) }
    }
    override fun read(entry: VaultArchiveEntry): ByteArray {
        require(entry.protection == ArchiveProtection.STANDARD)
        require(entry.providerId == NasNames.name(entry.app, entry.archiveId))
        require(list(entry.app).singleOrNull { it.archiveId == entry.archiveId } == entry) { "Archive changed; refresh the list" }
        return transport.read(entry.providerId, entry.encryptedBytes)
    }
}
