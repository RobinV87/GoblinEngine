package com.goblinengine

import org.junit.Test
import org.junit.Assert.*
import java.nio.file.Files

class StorageTest {
    @Test fun boundedRead() {
        assertArrayEquals(byteArrayOf(1, 2), Storage.readBounded(byteArrayOf(1, 2).inputStream(), 2))
        assertThrows(IllegalArgumentException::class.java) {
            Storage.readBounded(byteArrayOf(1, 2).inputStream(), 1)
        }
    }
    @Test fun knownHash() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Storage.sha256("abc".toByteArray()))
    }
    @Test fun pathsAndReplacement() {
        val root = Files.createTempDirectory("goblin-test")
        try {
            val file = Storage.assetPath(root, "note.md")
            for (bad in listOf("../escape", "/absolute", "a/../b", "C:/bad", "a\\b")) {
                assertThrows(IllegalArgumentException::class.java) { Storage.assetPath(root, bad) }
            }
            Storage.writeAtomic(file, "first".toByteArray())
            Storage.writeAtomic(file, "second".toByteArray())
            assertEquals("second", Files.readString(file))
        } finally { root.toFile().deleteRecursively() }
    }
}
