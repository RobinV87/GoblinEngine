package com.goblinengine

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

class BackupRestoreTest {
    @get:Rule val folder = TemporaryFolder()
    private fun archive(): Path {
        val source = folder.newFile().toPath()
        Files.write(source, byteArrayOf(1, 2, 3))
        val target = folder.root.toPath().resolve("backup.zip")
        BackupExporter.export("books", 1, listOf(BackupSource("data/notes/a.md", source)), target)
        return target
    }
    @Test fun replacesAndRetainsOriginal() {
        val backup = archive()
        val live = folder.newFolder("live").toPath()
        Files.write(live.resolve("old"), byteArrayOf(9))
        val result = BackupRestore.restore(backup, live, "books", 1..1) { true }
        assertArrayEquals(byteArrayOf(1, 2, 3), Files.readAllBytes(live.resolve("notes/a.md")))
        assertFalse(Files.exists(live.resolve("old")))
        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(requireNotNull(result.recovery).resolve("old")))
    }
    @Test fun declinedOrInvalidLeavesLiveUntouched() {
        val backup = archive()
        val live = folder.newFolder("live").toPath()
        Files.write(live.resolve("old"), byteArrayOf(9))
        assertThrows(IllegalArgumentException::class.java) {
            BackupRestore.restore(backup, live, "books", 1..1) { false }
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackupRestore.restore(backup, live, "fit", 1..1) { true }
        }
        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(live.resolve("old")))
        assertFalse(folder.root.listFiles()!!.any { it.name.startsWith(".goblin-") })
    }
    @Test fun restoresIntoAbsentDirectory() {
        val backup = archive()
        val live = folder.root.toPath().resolve("new")
        val result = BackupRestore.restore(backup, live, "books", 1..1) { true }
        assertNull(result.recovery)
        assertTrue(Files.isRegularFile(live.resolve("notes/a.md")))
    }
}
