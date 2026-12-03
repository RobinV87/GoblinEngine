package com.goblinengine

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class AssetStoreTest {
    @get:Rule val folder = TemporaryFolder()
    @Test fun deduplicatesAndReportsReferences() {
        val store = AssetStore(folder.root.toPath())
        val first = store.put("cover".byteInputStream())
        assertEquals(first, store.put("cover".byteInputStream()))
        val second = store.put("photo".byteInputStream())
        assertEquals(2, store.inventory().assets.size)
        assertEquals(10L, store.inventory().totalBytes)
        assertEquals(listOf(second), store.orphanCandidates(setOf(first.sha256)))
        assertTrue(store.verify(first.sha256))
        assertEquals(1, store.backupSources(setOf(first.sha256)).size)
    }
    @Test fun detectsCorruptionAndRepairsWithOriginalBytes() {
        val store = AssetStore(folder.root.toPath())
        val asset = store.put("original".byteInputStream())
        Files.write(store.find(asset.sha256)!!, "bad".toByteArray())
        assertFalse(store.verify(asset.sha256))
        assertThrows(IllegalStateException::class.java) { store.backupSources(setOf(asset.sha256)) }
        assertEquals(asset, store.put("original".byteInputStream()))
        assertTrue(store.verify(asset.sha256))
    }
    @Test fun rejectsOversizeAndUnsafeIds() {
        val store = AssetStore(folder.root.toPath(), 3)
        assertThrows(IllegalArgumentException::class.java) { store.put("abcd".byteInputStream()) }
        assertThrows(IllegalArgumentException::class.java) { store.find("../bad") }
        assertTrue(store.inventory().assets.isEmpty())
        assertNull(store.find("0".repeat(64)))
    }
}
