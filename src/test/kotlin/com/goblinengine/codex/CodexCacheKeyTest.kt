package com.goblinengine.codex

import org.junit.Assert.*
import org.junit.Test

class CodexCacheKeyTest {
    private val key = CodexCacheKey("a".repeat(64), 7, 42, true)
    @Test fun exactIdentity() {
        assertEquals(key.fingerprint, key.copy().fingerprint)
        listOf(key.copy(fileHash = "b".repeat(64)), key.copy(indexVersion = 8),
            key.copy(lastCompleteOrdinal = 41), key.copy(journalOnly = false)).forEach {
            assertNotEquals(key.fingerprint, it.fingerprint)
        }
    }
    @Test fun partialElementIsNotPromoted() {
        assertTrue(CodexCacheKey.completeElement(2, 100, 3, 0))
        assertFalse(CodexCacheKey.completeElement(3, 100, 3, 99))
        assertTrue(CodexCacheKey.completeElement(3, 100, 3, 100))
        assertFalse(CodexCacheKey.completeElement(4, 1, 3, 100))
    }
    @Test fun wireIdentityValidation() {
        assertTrue(CodexBridge.validFileId("a".repeat(64)))
        assertFalse(CodexBridge.validFileId("../book"))
        assertTrue(CodexBridge.validNonce(java.util.UUID.randomUUID().toString()))
        assertFalse(CodexBridge.validNonce("invalid"))
    }
}
