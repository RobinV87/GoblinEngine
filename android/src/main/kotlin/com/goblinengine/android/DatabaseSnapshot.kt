package com.goblinengine.android

import android.database.sqlite.SQLiteDatabase
import com.goblinengine.BackupSource
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption

/** Owns a private temporary directory; close after export finishes. */
class DatabaseSnapshot internal constructor(
    private val directory: File, val file: File, val schemaVersion: Int
) : Closeable {
    fun backupSource(path: String = "data/database/" + file.name): BackupSource =
        BackupSource(path, file.toPath())
    override fun close() {
        check(directory.deleteRecursively()) { "Snapshot cleanup failed" }
    }
}

internal object DatabaseSnapshots {
    fun copyClosed(source: File, directory: File, version: Int, maxBytes: Long): DatabaseSnapshot {
        require(directory.isDirectory && directory.canonicalFile == directory.absoluteFile)
        require(Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS))
        for (suffix in listOf("-wal", "-journal")) {
            val sidecar = File(source.path + suffix)
            check(!sidecar.exists() || sidecar.length() == 0L) { "Unflushed database sidecar" }
        }
        val work = Files.createTempDirectory(directory.toPath(), "db-snapshot-").toFile()
        val target = File(work, source.name)
        try {
            source.inputStream().use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(count.toLong() <= maxBytes - total) { "Snapshot size limit exceeded" }
                        output.write(buffer, 0, count)
                        total += count
                    }
                    output.fd.sync()
                }
            }
            // Normalize only the copy to rollback-journal mode, so it is standalone.
            SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.rawQuery("PRAGMA journal_mode=DELETE", null).use {
                    check(it.moveToFirst() && it.getString(0).equals("delete", ignoreCase = true))
                }
                check(db.version == version) { "Snapshot schema mismatch" }
                db.rawQuery("PRAGMA integrity_check", null).use {
                    check(it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext()) { "Snapshot integrity failure" }
                }
            }
            check(target.length() <= maxBytes)
            for (suffix in listOf("-wal", "-shm", "-journal")) {
                check(!File(target.path + suffix).exists()) { "Snapshot is not standalone" }
            }
            FileOutputStream(target, true).use { it.fd.sync() }
            return DatabaseSnapshot(work, target, version)
        } catch (failure: Throwable) {
            if (!work.deleteRecursively()) failure.addSuppressed(java.io.IOException("Snapshot cleanup failed"))
            throw failure
        }
    }
}
