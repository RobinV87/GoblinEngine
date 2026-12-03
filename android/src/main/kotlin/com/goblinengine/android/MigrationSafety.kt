package com.goblinengine.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.goblinengine.BackupExporter
import com.goblinengine.BackupManifest
import java.io.File
import java.nio.file.Path

/** Run before opening the newer helper, with exclusive ownership and all old handles closed. */
object MigrationSafety {
    fun backupExisting(context: Context, databaseName: String, appId: String,
                       destination: Path, maxBytes: Long = 256L * 1024 * 1024): BackupManifest {
        DatabaseOptions(databaseName, 1)
        require(maxBytes > 0)
        val source = context.applicationContext.getDatabasePath(databaseName).canonicalFile
        require(source.isFile) { "Existing database required" }
        val target = destination.toAbsolutePath().normalize()
        require(target != source.toPath() && target != File(source.path + "-wal").toPath() &&
            target != File(source.path + "-shm").toPath() && target != File(source.path + "-journal").toPath())
        val version = SQLiteDatabase.openDatabase(source.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            val old = db.version
            require(old > 0)
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use {
                check(it.moveToFirst() && it.getInt(0) == 0 && it.getInt(1) == it.getInt(2)) { "WAL checkpoint incomplete" }
            }
            old
        }
        val stage = GoblinDirectories(context).staging.canonicalFile
        return DatabaseSnapshots.copyClosed(source, stage, version, maxBytes).use { snapshot ->
            BackupExporter.export(appId, version, listOf(snapshot.backupSource()), target,
                com.goblinengine.BackupLimits(maxFileBytes = maxBytes, maxTotalBytes = maxBytes))
        }
    }
}
