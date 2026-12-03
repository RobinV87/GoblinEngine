package com.goblinengine

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.util.zip.ZipFile

class BackupExporterTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun exportsPayloadAndManifest() {
        val source = folder.newFile("note.md").toPath()
        val bytes = "hello goblin".toByteArray()
        Files.write(source, bytes)
        val target = folder.root.toPath().resolve("backup.zip")
        val manifest = BackupExporter.export("books", 1, listOf(BackupSource("data/notes/note.md", source)), target)
        assertEquals(Storage.sha256(bytes), manifest.entries.single().sha256)
        assertEquals(bytes.size.toLong(), manifest.entries.single().size)
        ZipFile(target.toFile()).use { zip ->
            assertEquals(2, zip.size())
            assertArrayEquals(bytes, zip.getInputStream(zip.getEntry("data/notes/note.md")).use { it.readBytes() })
            assertEquals(manifest.json(), zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use { it.readText() })
        }
    }

    @Test fun rejectsUnsafeAndConflictingPaths() {
        val source = folder.newFile().toPath()
        val target = folder.root.toPath().resolve("backup.zip")
        for (paths in listOf(listOf("data/../bad"), listOf("data/A", "data/a"), listOf("data/a/b", "data/a"), listOf("data/a", "data/a/b"))) {
            assertThrows(IllegalArgumentException::class.java) {
                BackupExporter.export("books", 1, paths.map { BackupSource(it, source) }, target)
            }
            assertFalse(Files.exists(target))
        }
    }

    @Test fun failedExportPreservesExistingBackup() {
        val source = folder.newFile().toPath()
        Files.write(source, byteArrayOf(1, 2, 3))
        val target = folder.newFile("backup.zip").toPath()
        Files.write(target, byteArrayOf(9))
        val inputs = listOf(BackupSource("data/file", source))
        assertThrows(IllegalArgumentException::class.java) { BackupExporter.export("books", 1, inputs, target) }
        assertThrows(IllegalArgumentException::class.java) {
            BackupExporter.export("books", 1, inputs, target, BackupLimits(maxFileBytes = 2), replace = true)
        }
        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(target))
        assertFalse(folder.root.listFiles()!!.any { it.name.startsWith(".goblin-backup-") })
    }
}
