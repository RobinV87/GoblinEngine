package com.goblinengine.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goblinengine.BackupValidator
import com.goblinengine.BackupValidation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DatabaseSafetyTest {
    @Test fun failedUpgradePreservesOriginalAndSafetyBackup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "safety-" + UUID.randomUUID() + ".db"
        val backup = File(context.filesDir, name + ".zip")
        val original = object : DatabaseSchema {
            override fun create(db: SQLiteDatabase) { db.execSQL("CREATE TABLE items(id INTEGER PRIMARY KEY)") }
            override fun upgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unexpected")
        }
        try {
            GoblinDatabase(context, DatabaseOptions(name,1),original).use {
                it.transaction { db -> db.execSQL("INSERT INTO items VALUES (42)") }
            }
            MigrationSafety.backupExisting(context,name,"test",backup.toPath())
            assertTrue(BackupValidator.validate(backup.toPath(),"test",1..1) is BackupValidation.Valid)
            val broken = object : DatabaseSchema {
                override fun create(db: SQLiteDatabase) = error("Unexpected")
                override fun upgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
                    db.execSQL("DELETE FROM items")
                    error("Injected upgrade failure")
                }
            }
            GoblinDatabase(context,DatabaseOptions(name,2),broken).use {
                assertThrows(IllegalStateException::class.java) { it.schemaVersion() }
            }
            GoblinDatabase(context,DatabaseOptions(name,1),original).use {
                assertEquals(1,it.schemaVersion())
                it.read { db -> db.rawQuery("SELECT id FROM items",null).use { c ->
                    assertTrue(c.moveToFirst()); assertEquals(42,c.getInt(0))
                } }
            }
        } finally { context.deleteDatabase(name); backup.delete() }
    }

    @Test fun foreignKeysAndTransactionsAreEnforced() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "fk-" + UUID.randomUUID() + ".db"
        try {
            GoblinDatabase(context,DatabaseOptions(name,1),object : DatabaseSchema {
                override fun create(db: SQLiteDatabase) {
                    db.execSQL("CREATE TABLE parent(id INTEGER PRIMARY KEY)")
                    db.execSQL("CREATE TABLE child(parent_id INTEGER REFERENCES parent(id))")
                }
                override fun upgrade(db: SQLiteDatabase,oldVersion: Int,newVersion: Int) = error("Unexpected")
            }).use { owner ->
                assertThrows(android.database.sqlite.SQLiteConstraintException::class.java) {
                    owner.transaction { db ->
                        db.execSQL("INSERT INTO parent VALUES (1)")
                        db.execSQL("INSERT INTO child VALUES (2)")
                    }
                }
                owner.read { db -> db.rawQuery("SELECT count(*) FROM parent",null).use {
                    assertTrue(it.moveToFirst()); assertEquals(0,it.getInt(0))
                } }
            }
        } finally { context.deleteDatabase(name) }
    }
}
