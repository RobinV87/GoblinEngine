package com.goblinengine.android

import org.junit.Assert.*
import org.junit.Test

class DatabaseOptionsTest {
    @Test fun validOptions() {
        val options = DatabaseOptions("bookgoblin.db", 1)
        assertTrue(options.wal)
        assertEquals(1, options.version)
    }
    @Test fun rejectsUnsafeNamesAndVersions() {
        for (name in listOf("", "../books.db", "/books.db", "a/b", "a\\b", ".", "..", "a".repeat(129))) {
            assertThrows(IllegalArgumentException::class.java) { DatabaseOptions(name, 1) }
        }
        assertThrows(IllegalArgumentException::class.java) { DatabaseOptions("books.db", 0) }
    }
}
