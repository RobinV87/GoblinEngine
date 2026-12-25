package com.goblinengine.android.sync

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class LocalBackupPolicyTest {
    private val folder = "content://test.documents/tree/local"
    private val state = LocalBackupState(folder, true, 24, 90, 1000)

    @Test fun explicitFolderAndConsentRequired() {
        assertFalse(LocalBackupState().due(1000))
        assertFalse(state.copy(enabled = false).due(Long.MAX_VALUE))
        assertThrows(IllegalArgumentException::class.java) { LocalBackupState(enabled = true) }
        assertThrows(IllegalArgumentException::class.java) { LocalBackupState(folder = "file:///private") }
    }

    @Test fun intervalIsMeasuredFromLastVerifiedWrite() {
        assertFalse(state.due(1000 + TimeUnit.HOURS.toMillis(24) - 1))
        assertTrue(state.due(1000 + TimeUnit.HOURS.toMillis(24)))
        assertTrue(state.copy(lastVerifiedMillis = 0).due(1000))
        assertTrue(state.due(999))
    }

    @Test fun capIsNonDestructiveAndBounded() {
        assertTrue(state.belowCap(89))
        assertFalse(state.belowCap(90))
        assertFalse(state.belowCap(91))
        assertFalse(state.belowCap(-1))
        assertThrows(IllegalArgumentException::class.java) { state.copy(archiveLimit = 0) }
    }
}
