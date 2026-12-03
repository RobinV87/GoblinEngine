package com.goblinengine.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.Closeable

data class DatabaseOptions(val name: String, val version: Int, val wal: Boolean = true) {
    init {
        require(name.length in 1..128 && name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*"))) { "Invalid database name" }
        require(version > 0) { "Schema version must be positive" }
    }
}

/** App owns schema and migrations. Callbacks run inside SQLiteOpenHelper's transaction. */
interface DatabaseSchema {
    fun create(db: SQLiteDatabase)
    fun upgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int)
}

/** One owner per database. Close only after all users have stopped accessing it. */
class GoblinDatabase(context: Context, options: DatabaseOptions, schema: DatabaseSchema) : Closeable {
    private val helper = object : SQLiteOpenHelper(context.applicationContext, options.name, null, options.version) {
        override fun onConfigure(db: SQLiteDatabase) {
            super.onConfigure(db)
            db.setForeignKeyConstraintsEnabled(true)
        }
        override fun onCreate(db: SQLiteDatabase) = schema.create(db)
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
            schema.upgrade(db, oldVersion, newVersion)
        // SQLiteOpenHelper's default onDowngrade rejects downgrades.
    }
    init { helper.setWriteAheadLoggingEnabled(options.wal) }

    private val lock = Any()
    private var closed = false
    private var active = 0

    /** Callbacks must be synchronous and must not retain the database or open cursors. */
    fun <T> read(block: (SQLiteDatabase) -> T): T = synchronized(lock) {
        check(!closed) { "Database owner is closed" }
        active++
        try { block(helper.readableDatabase) } finally { active-- }
    }

    /** Exclusive owner transaction; exceptions propagate and roll back. Nested writes rejected. */
    fun <T> transaction(block: (SQLiteDatabase) -> T): T = synchronized(lock) {
        check(!closed) { "Database owner is closed" }
        check(active == 0) { "Nested database operation" }
        active++
        try {
            val db = helper.writableDatabase
            db.beginTransactionNonExclusive()
            try {
                val result = block(db)
                db.setTransactionSuccessful()
                result
            } finally { db.endTransaction() }
        } finally { active-- }
    }

    /** Exclusive snapshot; all database access must go through this owner. */
    fun snapshot(directory: java.io.File, maxBytes: Long = 256L * 1024 * 1024): DatabaseSnapshot = synchronized(lock) {
        check(!closed && active == 0) { "Database unavailable for snapshot" }
        require(maxBytes > 0)
        active++
        try {
            val db = helper.writableDatabase
            val version = db.version
            val source = java.io.File(db.path).canonicalFile
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
                check(cursor.moveToFirst() && cursor.getInt(0) == 0 &&
                    cursor.getInt(1) == cursor.getInt(2)) { "WAL checkpoint incomplete" }
            }
            helper.close()
            DatabaseSnapshots.copyClosed(source, directory, version, maxBytes)
        } finally { active-- }
    }

    fun schemaVersion(): Int = read { it.version }

    /** Returns SQLite's diagnostics; an empty list is not a successful check. */
    fun integrityCheck(): List<String> = read { db ->
        db.rawQuery("PRAGMA integrity_check", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }

    fun isIntegrityOk(): Boolean = integrityCheck() == listOf("ok")

    override fun close() = synchronized(lock) {
        check(active == 0) { "Cannot close during database operation" }
        if (!closed) {
            helper.close()
            closed = true
        }
    }
}
