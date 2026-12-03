package com.goblinengine.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goblinengine.BackupExporter
import com.goblinengine.BackupValidator
import com.goblinengine.BackupValidation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DatabaseSnapshotTest {
    @Test fun committedWalDataSurvivesAndOwnerReopens() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "snapshot-" + UUID.randomUUID() + ".db"
        val stage = java.nio.file.Files.createTempDirectory(context.cacheDir.canonicalFile.toPath(), "snapshot-test-").toFile()
        try {
            GoblinDatabase(context, DatabaseOptions(name, 1), object : DatabaseSchema {
                override fun create(db: SQLiteDatabase) { db.execSQL("CREATE TABLE books(id INTEGER PRIMARY KEY)") }
                override fun upgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unexpected upgrade")
            }).use { owner ->
                owner.transaction { it.execSQL("INSERT INTO books VALUES (1)") }
                owner.snapshot(stage).use { snapshot ->
                    owner.transaction { it.execSQL("INSERT INTO books VALUES (2)") }
                    SQLiteDatabase.openDatabase(snapshot.file.path,null,SQLiteDatabase.OPEN_READONLY).use { db ->
                        db.rawQuery("SELECT count(*) FROM books",null).use { c ->
                            assertTrue(c.moveToFirst()); assertEquals(1,c.getInt(0))
                        }
                    }
                    val archive = File(stage,"backup.zip").toPath()
                    BackupExporter.export("books",snapshot.schemaVersion,listOf(snapshot.backupSource()),archive)
                    assertTrue(BackupValidator.validate(archive,"books",1..1) is BackupValidation.Valid)
                }
                assertThrows(IllegalArgumentException::class.java) { owner.snapshot(stage,1) }
                assertTrue(owner.isIntegrityOk())
            }
        } finally { context.deleteDatabase(name); stage.deleteRecursively() }
    }
}
