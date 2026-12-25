package com.goblinengine.android.sync

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.goblinengine.sync.ArchiveProtection
import com.goblinengine.sync.ArchiveStore
import com.goblinengine.sync.SnapshotEnvelope
import com.goblinengine.sync.VaultArchiveEntry
import java.io.ByteArrayOutputStream
import java.util.UUID

/** Standard snapshots in a user-selected Storage Access Framework tree.
 * No cloud API, broad storage permission, overwrites or automatic deletion.
 * The selected document provider may itself be local, removable or remote. */
internal class LocalArchiveStore(context: Context, private val tree: Uri) : ArchiveStore {
    private val resolver: ContentResolver = context.contentResolver
    private val maxBytes = SnapshotEnvelope.MAX_PLAINTEXT + 32
    init {
        require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree))
        require(resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission }) {
            "Backup folder access was lost. Select the folder again."
        }
    }

    private val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    private val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)

    private fun name(app: String, id: String): String {
        SnapshotEnvelope.validateApp(app)
        require(UUID.fromString(id).toString() == id)
        return "GoblinSync-$app-$id.gsvplain"
    }

    private data class Row(val id: String, val name: String, val mime: String, val bytes: Long, val modified: Long)
    private fun children(): List<Row> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return requireNotNull(resolver.query(uri, columns, null, null, null)) { "Backup folder is unavailable" }.use { cursor ->
            val rows = mutableListOf<Row>()
            while (cursor.moveToNext()) {
                require(rows.size < 10000) { "Too many files in backup folder; choose a dedicated folder" }
                rows.add(Row(cursor.getString(0), cursor.getString(1).orEmpty(), cursor.getString(2).orEmpty(),
                    if (cursor.isNull(3)) -1 else cursor.getLong(3),
                    if (cursor.isNull(4)) 0 else cursor.getLong(4).coerceAtLeast(0)))
            }
            rows
        }
    }

    private fun archiveId(app: String, row: Row): String? {
        SnapshotEnvelope.validateApp(app)
        if (row.mime == Document.MIME_TYPE_DIR) return null
        val prefix = "GoblinSync-$app-"
        if (!row.name.startsWith(prefix) || !row.name.endsWith(".gsvplain")) return null
        val id = row.name.removePrefix(prefix).removeSuffix(".gsvplain")
        return id.takeIf { runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }
    }

    private fun toEntry(app: String, row: Row): VaultArchiveEntry? {
        val id = archiveId(app, row) ?: return null
        // Interrupted creations with absent/invalid sizes are not recoverable
        // candidates, but still count toward the automatic safety cap.
        if (row.bytes !in 33L..maxBytes.toLong()) return null
        return VaultArchiveEntry(app, id, row.id, row.modified, row.bytes, ArchiveProtection.STANDARD)
    }

    fun candidateCount(app: String): Int = children().count { archiveId(app, it) != null }
    override fun list(app: String): List<VaultArchiveEntry> = children().mapNotNull { toEntry(app, it) }

    override fun create(app: String, archiveId: String, encrypted: ByteArray): VaultArchiveEntry =
        throw UnsupportedOperationException("Local folder supports standard archives only")

    override fun createStandard(app: String, archiveId: String, bytes: ByteArray): VaultArchiveEntry {
        require(bytes.size in 33..maxBytes)
        val filename = name(app, archiveId)
        val prior = children()
        require(prior.none { it.name == filename }) { "Archive already exists" }
        val uri = requireNotNull(DocumentsContract.createDocument(resolver, root, "application/octet-stream", filename)) {
            "Could not create backup file"
        }
        val id = DocumentsContract.getDocumentId(uri)
        // Do not write to a provider-returned object unless it is a new,
        // uniquely named direct child of the selected folder.
        val before = children().singleOrNull { it.id == id && it.name == filename }
        require(before != null && before.bytes <= 0 && prior.none { it.id == id }) { "Provider did not create an empty unique archive" }
        val target = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        requireNotNull(resolver.openOutputStream(target, "wt")) { "Cannot open backup file" }.use { it.write(bytes) }
        return requireNotNull(children().mapNotNull { toEntry(app, it) }.singleOrNull { it.providerId == id && it.archiveId == archiveId }) {
            "Written archive is not visible in folder"
        }.also { require(it.encryptedBytes == bytes.size.toLong()) }
    }

    override fun read(entry: VaultArchiveEntry): ByteArray {
        require(entry.protection == ArchiveProtection.STANDARD)
        val current = children().mapNotNull { toEntry(entry.app, it) }.singleOrNull { it.providerId == entry.providerId }
        require(current == entry) { "Selected backup changed; refresh the list" }
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, entry.providerId)
        return requireNotNull(resolver.openInputStream(uri)) { "Cannot read backup file" }.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(out.size().toLong() + n <= entry.encryptedBytes)
                out.write(buffer, 0, n)
            }
            out.toByteArray().also { require(it.size.toLong() == entry.encryptedBytes) }
        }
    }
}
