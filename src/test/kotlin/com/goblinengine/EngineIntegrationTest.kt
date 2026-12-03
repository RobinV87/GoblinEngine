package com.goblinengine

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EngineIntegrationTest {
    @get:Rule val folder = TemporaryFolder()
    data class Record(val id: String, val value: String)
    private val adapter = object : MergeAdapter<Record> {
        override fun identity(record: Record) = record.id
        override fun equivalent(local: Record, incoming: Record) = local == incoming
    }

    @Test fun fullRoundTripAndRepeatMerge() {
        val root = folder.root.toPath()
        val source = folder.newFile().toPath()
        val incoming = (5001..15000).map { Record(it.toString(), "book") }
        Files.write(source, incoming.map { it.id + "," + it.value })
        val cover = folder.newFile().toPath()
        val bytes = ByteArray(2 * 1024 * 1024) { (it % 251).toByte() }
        Files.write(cover, bytes)
        val archive = root.resolve("backup.zip")
        val manifest = BackupExporter.export("books", 1, listOf(
            BackupSource("data/records.csv", source), BackupSource("data/covers/a.bin", cover)), archive)
        assertEquals(BackupValidation.Valid(manifest), BackupValidator.validate(archive,"books",1..1))
        val live = folder.newFolder("live").toPath()
        Files.write(live.resolve("original"), byteArrayOf(42))
        val restored = BackupRestore.restore(archive,live,"books",1..1) { it == manifest }
        assertArrayEquals(bytes,Files.readAllBytes(live.resolve("covers/a.bin")))
        assertArrayEquals(byteArrayOf(42),Files.readAllBytes(requireNotNull(restored.recovery).resolve("original")))
        val decoded = Files.readAllLines(live.resolve("records.csv")).map {
            val parts = it.split(","); Record(parts[0],parts[1])
        }
        assertEquals(incoming,decoded)
        val local = (1..10000).map { Record(it.toString(),"book") }
        val plan = MergeEngine.plan(local,decoded,adapter)
        assertEquals(MergeSummary(10000,10000,5000,5000,0),plan.summary)
        val merged = plan.resolve(emptyMap())
        assertEquals(15000,merged.size)
        assertEquals(merged,MergeEngine.plan(merged,decoded,adapter).resolve(emptyMap()))
    }

    @Test fun maliciousArchiveNeverReachesApprovalOrLiveData() {
        val root = folder.root.toPath()
        val archive = root.resolve("bad.zip")
        ZipOutputStream(Files.newOutputStream(archive)).use {
            it.putNextEntry(ZipEntry("data/../../escaped"))
            it.write(byteArrayOf(1)); it.closeEntry()
        }
        val live = folder.newFolder("live").toPath()
        Files.write(live.resolve("original"),byteArrayOf(42))
        var approved = false
        assertThrows(IllegalArgumentException::class.java) {
            BackupRestore.restore(archive,live,"books",1..1) { approved = true; true }
        }
        assertFalse(approved)
        assertFalse(Files.exists(root.resolve("escaped")))
        assertArrayEquals(byteArrayOf(42),Files.readAllBytes(live.resolve("original")))
    }

    @Test fun inflatedLimitProtectsLiveData() {
        val root = folder.root.toPath()
        val source = folder.newFile().toPath()
        Files.write(source,ByteArray(1024 * 1024))
        val archive = root.resolve("backup.zip")
        BackupExporter.export("books",1,listOf(BackupSource("data/file",source)),archive)
        val live = folder.newFolder("live").toPath()
        Files.write(live.resolve("original"),byteArrayOf(42))
        assertThrows(IllegalArgumentException::class.java) {
            BackupRestore.restore(archive,live,"books",1..1,BackupLimits(maxFileBytes=1024)) { true }
        }
        assertArrayEquals(byteArrayOf(42),Files.readAllBytes(live.resolve("original")))
    }
}
