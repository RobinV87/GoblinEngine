package com.goblinengine.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.goblinengine.BackupLimits
import com.goblinengine.BackupManifest
import com.goblinengine.BackupValidation
import com.goblinengine.BackupValidator
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

object BackupPicker {
    fun open(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    fun create(name: String): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "application/zip"
        putExtra(Intent.EXTRA_TITLE, name)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }
    fun folder(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }
}

internal data class TransferDigest(val bytes: Long, val sha256: String)
internal object BoundedTransfer {
    fun copy(input: InputStream, output: OutputStream, maxBytes: Long): TransferDigest {
        require(maxBytes > 0)
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n == 0) continue
            if (n.toLong() > maxBytes - total) throw IOException("Transfer size limit exceeded")
            output.write(buffer, 0, n)
            digest.update(buffer, 0, n)
            total += n
        }
        return TransferDigest(total, digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
    }
}

class StagedBackup internal constructor(private val directory: File, val file: File, val manifest: BackupManifest) : Closeable {
    override fun close() { check(directory.deleteRecursively()) { "Import cleanup failed" } }
}

/** Blocking I/O. Call off the main thread. Only content URIs are accepted. */
class DocumentStorage(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private fun content(uri: Uri): Uri {
        require(uri.scheme == "content") { "Expected content URI" }
        return uri
    }
    fun persistFolder(result: Intent): Uri {
        val uri = content(requireNotNull(result.data))
        require(DocumentsContract.isTreeUri(uri))
        val flags = result.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        require(flags == (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        return uri
    }
    fun hasFolderAccess(uri: Uri): Boolean = resolver.persistedUriPermissions.any {
        it.uri == uri && it.isReadPermission && it.isWritePermission
    }
    fun releaseFolder(uri: Uri) {
        content(uri)
        val permission = resolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return
        when {
            permission.isReadPermission && permission.isWritePermission ->
                resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            permission.isReadPermission ->
                resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            permission.isWritePermission ->
                resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    fun stageImport(uri: Uri, appId: String, schemas: IntRange, limits: BackupLimits = BackupLimits(),
                    maxArchiveBytes: Long = 2300L * 1024 * 1024): StagedBackup {
        content(uri)
        require(maxArchiveBytes > 0)
        val work = Files.createTempDirectory(GoblinDirectories(app).staging.canonicalFile.toPath(), "saf-import-").toFile()
        val file = File(work, "backup.zip")
        try {
            val input = resolver.openInputStream(uri) ?: throw IOException("Document unavailable")
            input.use {
                FileOutputStream(file).use { output ->
                    BoundedTransfer.copy(it, output, maxArchiveBytes)
                    output.fd.sync()
                }
            }
            val manifest = when (val result = BackupValidator.validate(file.toPath(), appId, schemas, limits)) {
                is BackupValidation.Valid -> result.manifest
                is BackupValidation.Invalid -> throw IOException(result.reason)
            }
            return StagedBackup(work, file, manifest)
        } catch (failure: Throwable) {
            if (!work.deleteRecursively()) failure.addSuppressed(IOException("Import cleanup failed"))
            throw failure
        }
    }

    /** Destination must be a newly created document. Never pass an existing backup. */
    fun exportNew(source: File, destination: Uri, maxBytes: Long = 2300L * 1024 * 1024) {
        content(destination)
        require(maxBytes > 0)
        require(Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS) && source.length() <= maxBytes)
        val expected = source.inputStream().use { input ->
            val output = object : OutputStream() { override fun write(b: Int) {} ; override fun write(b: ByteArray, off: Int, len: Int) {} }
            BoundedTransfer.copy(input, output, maxBytes)
        }
        val actual = source.inputStream().use { input ->
            (resolver.openOutputStream(destination, "wt") ?: throw IOException("Document not writable")).use { output ->
                BoundedTransfer.copy(input, output, maxBytes)
            }
        }
        check(expected == actual) { "Source changed during export" }
        val verified = (resolver.openInputStream(destination) ?: throw IOException("Cannot verify exported document")).use { input ->
            val sink = object : OutputStream() { override fun write(b: Int) {} ; override fun write(b: ByteArray, off: Int, len: Int) {} }
            BoundedTransfer.copy(input, sink, maxBytes)
        }
        if (verified != expected) throw IOException("Export verification failed")
    }

    /** Creates a fresh uniquely named backup; attempts cleanup only for its own new document. */
    fun exportToFolder(source: File, tree: Uri, maxBytes: Long = 2300L * 1024 * 1024): Uri {
        content(tree)
        require(DocumentsContract.isTreeUri(tree) && hasFolderAccess(tree)) { "Folder permission missing" }
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val name = "goblin-backup-" + java.util.UUID.randomUUID() + ".zip"
        val target = DocumentsContract.createDocument(resolver, parent, "application/zip", name)
            ?: throw IOException("Cannot create backup document")
        try {
            exportNew(source, target, maxBytes)
            return target
        } catch (failure: Throwable) {
            try {
                if (!DocumentsContract.deleteDocument(resolver, target)) failure.addSuppressed(IOException("Partial document may remain"))
            } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }
}
