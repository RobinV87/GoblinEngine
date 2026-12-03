package com.goblinengine.android

import android.database.sqlite.SQLiteDatabase
import com.goblinengine.MigrationPlan
import com.goblinengine.Storage
import java.io.InputStream

enum class ImportOutcome { IMPORTED, ALREADY_IMPORTED }

/** Use inside SQLiteOpenHelper.onUpgrade; the helper owns the transaction and user_version. */
class SchemaMigrations(private val plan: MigrationPlan<SQLiteDatabase>) {
    fun upgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(db.inTransaction()) { "Migration requires a transaction" }
        val route = plan.route(oldVersion, newVersion)
        for (step in route) {
            step.apply(db)
            MigrationChecks.verify(db)
        }
    }
}

object MigrationChecks {
    fun verify(db: SQLiteDatabase) {
        db.rawQuery("PRAGMA integrity_check", null).use {
            check(it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext()) { "Database integrity check failed" }
        }
        db.rawQuery("PRAGMA foreign_key_check", null).use {
            check(!it.moveToFirst()) { "Foreign key check failed" }
        }
    }
}

/** App supplies parser, import and exact domain verification. Source is never deleted. */
class LegacyImporter(private val owner: GoblinDatabase) {
    fun <T> importOnce(id: String, input: InputStream, maxBytes: Int = 16 * 1024 * 1024,
                       parse: (ByteArray) -> T, apply: (SQLiteDatabase, T) -> Unit,
                       verify: (SQLiteDatabase, T) -> Boolean): ImportOutcome {
        require(id.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")))
        val bytes = Storage.readBounded(input, maxBytes)
        val hash = Storage.sha256(bytes)
        return owner.transaction { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS goblin_import_history (id TEXT PRIMARY KEY NOT NULL, sha256 TEXT NOT NULL, completed_at INTEGER NOT NULL)")
            val previous = db.rawQuery("SELECT sha256 FROM goblin_import_history WHERE id = ?", arrayOf(id)).use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            if (previous != null) {
                check(previous == hash) { "Import identifier already used for different content" }
                ImportOutcome.ALREADY_IMPORTED
            } else {
                val data = parse(bytes)
                apply(db, data)
                check(verify(db, data)) { "Imported content verification failed" }
                MigrationChecks.verify(db)
                db.execSQL("INSERT INTO goblin_import_history(id, sha256, completed_at) VALUES (?, ?, ?)",
                    arrayOf<Any>(id, hash, System.currentTimeMillis()))
                ImportOutcome.IMPORTED
            }
        }
    }
}
