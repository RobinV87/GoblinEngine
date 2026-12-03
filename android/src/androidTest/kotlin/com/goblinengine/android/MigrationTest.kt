package com.goblinengine.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goblinengine.MigrationPlan
import com.goblinengine.MigrationStep
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MigrationTest {
    @Test fun failedImportRollsBackAndSuccessfulImportIsIdempotent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-" + UUID.randomUUID() + ".db"
        try {
            GoblinDatabase(context, DatabaseOptions(name,1), object : DatabaseSchema {
                override fun create(db: SQLiteDatabase) { db.execSQL("CREATE TABLE items(value TEXT NOT NULL)") }
                override fun upgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unexpected")
            }).use { owner ->
                val importer = LegacyImporter(owner)
                fun count() = owner.read { db -> db.rawQuery("SELECT count(*) FROM items",null).use { it.moveToFirst(); it.getInt(0) } }
                fun run(valid: Boolean) = importer.importOnce("legacy-v1","record".byteInputStream(),
                    parse = { it.toString(Charsets.UTF_8) },
                    apply = { db, value -> db.execSQL("INSERT INTO items VALUES (?)",arrayOf(value)) },
                    verify = { _, _ -> valid })
                assertThrows(IllegalStateException::class.java) { run(false) }
                assertEquals(0,count())
                assertEquals(ImportOutcome.IMPORTED,run(true))
                assertEquals(ImportOutcome.ALREADY_IMPORTED,run(true))
                assertEquals(1,count())
            }
            GoblinDatabase(context, DatabaseOptions(name,2), object : DatabaseSchema {
                override fun create(db: SQLiteDatabase) = error("Unexpected")
                override fun upgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
                    SchemaMigrations(MigrationPlan(listOf(MigrationStep<SQLiteDatabase>(1,2) {
                        it.execSQL("ALTER TABLE items ADD COLUMN note TEXT")
                    }))).upgrade(db,oldVersion,newVersion)
                }
            }).use { assertEquals(2,it.schemaVersion()); assertTrue(it.isIntegrityOk()) }
        } finally { context.deleteDatabase(name) }
    }
}
