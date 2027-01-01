package com.goblinengine.security

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class ArchiveGuardTest {
    private fun archive(vararg entries: Pair<String, ByteArray>, test: (Path) -> Unit) {
        val file = Files.createTempFile("goblinguard", ".zip")
        try {
            ZipOutputStream(Files.newOutputStream(file)).use { zip ->
                for ((name, bytes) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            test(file)
        } finally { Files.deleteIfExists(file) }
    }

    private fun rejected(path: Path, limits: ArchiveLimits = ArchiveLimits()) {
        val error = runCatching { ArchiveGuard.inspect(path, limits) }.exceptionOrNull()
        assertTrue("Expected invalid archive, got $error",
            error is IllegalArgumentException || error is java.io.IOException)
    }

    @Test fun ordinaryZipWithUnicodeAndDirectoriesPasses() {
        archive("OPS/" to byteArrayOf(), "OPS/épisode.xhtml" to byteArrayOf(1, 2),
            "mimetype" to byteArrayOf(3)) { path ->
            assertEquals(ArchiveInspection(3, 3), ArchiveGuard.inspect(path))
        }
    }

    @Test fun traversalAndAmbiguousNamesFail() {
        for (name in listOf("../escape", "OPS/../../escape", "/absolute", "C:/escape",
            "OPS\\escape", "OPS//chapter", "OPS/./chapter", "OPS/chapter.", "OPS/a\u0001")) {
            archive(name to byteArrayOf(1)) { rejected(it) }
        }
    }

    @Test fun caseUnicodeAndFileDirectoryCollisionsFail() {
        archive("OPS/A" to byteArrayOf(1), "ops/a" to byteArrayOf(2)) { rejected(it) }
        archive("é" to byteArrayOf(1), "e\u0301" to byteArrayOf(2)) { rejected(it) }
        archive("a" to byteArrayOf(1), "a/b" to byteArrayOf(2)) { rejected(it) }
        archive("a/b" to byteArrayOf(1), "a" to byteArrayOf(2)) { rejected(it) }
    }

    @Test fun compressedInflatedCountAndDepthLimitsFail() {
        archive("a" to ByteArray(4096), "b" to ByteArray(4096)) { path ->
            rejected(path, ArchiveLimits(maxCompressedBytes = 10))
            rejected(path, ArchiveLimits(maxEntryBytes = 4095))
            rejected(path, ArchiveLimits(maxInflatedBytes = 8191))
            rejected(path, ArchiveLimits(maxEntries = 1))
            assertEquals(8192L, ArchiveGuard.inspect(path).inflatedBytes)
        }
        archive("a/b/c" to byteArrayOf(1)) { rejected(it, ArchiveLimits(maxPathDepth = 2)) }
        archive("abcdef" to byteArrayOf(1)) { rejected(it, ArchiveLimits(maxPathChars = 5)) }
    }

    @Test fun directoryDataAndTruncatedArchiveFail() {
        archive("a/" to byteArrayOf(1)) { rejected(it) }
        archive("a" to byteArrayOf(1)) { path ->
            val bytes = Files.readAllBytes(path)
            Files.write(path, bytes.copyOf(bytes.size - 22))
            rejected(path)
        }
    }
}
