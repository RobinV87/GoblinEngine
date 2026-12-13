package com.goblinengine.bridge

import org.junit.Test
import org.junit.Assert.*

class BookBridgeTest {
    private val link = BookLink("work-1", null, "a".repeat(64))
    @Test fun acceptsValidProgress() {
        assertEquals(0.5, ReadingProgress(link, 0.5, null, 1).fraction, 0.0)
    }
    @Test fun rejectsInvalidProgress() {
        for (value in listOf(-0.1, 1.1, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertTrue(runCatching { ReadingProgress(link, value, null, 1) }.isFailure)
        }
    }
    @Test fun rejectsInvalidIdentityAndVersion() {
        assertTrue(runCatching { BookLink("work", null, "../book") }.isFailure)
        assertTrue(runCatching { ReadingProgress(link, 0.0, null, 1, version = 2) }.isFailure)
    }
}
