package com.goblinengine

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupValidatorTest {
    @get:Rule val folder = TemporaryFolder()
    private fun backup(): Pair<Path, BackupManifest> {
        val source = folder.newFile().toPath()
        Files.write(source, byteArrayOf(1, 2, 3))
        val target = folder.root.toPath().resolve("good.zip")
        return target to BackupExporter.export("books", 1, listOf(BackupSource("data/file", source)), target)
    }
    private fun zip(vararg entries: Pair<String, ByteArray>): Path {
        val target = folder.newFile().toPath()
        ZipOutputStream(Files.newOutputStream(target)).use { out ->
            for ((name, bytes) in entries) {
                out.putNextEntry(ZipEntry(name)); out.write(bytes); out.closeEntry()
            }
        }
        return target
    }
    private fun invalid(path: Path, limits: BackupLimits = BackupLimits()) {
        assertTrue(BackupValidator.validate(path, "books", 1..1, limits) is BackupValidation.Invalid)
    }
    @Test fun roundTripAndCompatibility() {
        val (path, manifest) = backup()
        assertEquals(BackupValidation.Valid(manifest), BackupValidator.validate(path, "books", 1..1))
        assertTrue(BackupValidator.validate(path, "fit", 1..1) is BackupValidation.Invalid)
        assertTrue(BackupValidator.validate(path, "books", 2..2) is BackupValidation.Invalid)
        invalid(path, BackupLimits(maxTotalBytes = 2))
    }
    @Test fun rejectsTamperingAndMissingPayload() {
        val (_, manifest) = backup()
        val json = manifest.json().toByteArray()
        invalid(zip("manifest.json" to json, "data/file" to byteArrayOf(1, 2, 4)))
        invalid(zip("manifest.json" to json))
        invalid(zip("manifest.json" to json, "data/file" to byteArrayOf(1, 2, 3), "data/extra" to byteArrayOf()))
        invalid(zip("manifest.json" to json, "data/../file" to byteArrayOf(1, 2, 3)))
    }
    @Test fun rejectsMalformedManifestAndTruncation() {
        val (path, manifest) = backup()
        val bytes = Files.readAllBytes(path)
        Files.write(path, bytes.copyOf(bytes.size - 22))
        invalid(path)
        val json = manifest.json().replace("\"formatVersion\":1", "\"formatVersion\":1,\"formatVersion\":1")
        invalid(zip("manifest.json" to json.toByteArray(), "data/file" to byteArrayOf(1, 2, 3)))
        invalid(zip("manifest.json" to "{".toByteArray()))
    }
}
