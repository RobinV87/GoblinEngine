package com.goblinengine.android.sync

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class DriveBackupPolicyTest {
    private val hash = "a".repeat(64)
    private val state = DriveBackupState(hash, true, 24, 90, true, 1000)

    @Test fun onlyExplicitlyEnabledAccountIsEligible() {
        assertFalse(DriveBackupState().due(1000))
        assertFalse(state.copy(enabled = false).matchesAccount(hash))
        assertFalse(state.matchesAccount(""))
        assertFalse(state.matchesAccount("b".repeat(64)))
        assertTrue(state.matchesAccount(hash))
        assertThrows(IllegalArgumentException::class.java) { DriveBackupState(enabled = true) }
    }

    @Test fun verifiedUploadDeterminesNextDueTimeAndClockRegressionDoesNotStall() {
        assertFalse(state.due(1000 + TimeUnit.HOURS.toMillis(24) - 1))
        assertTrue(state.due(1000 + TimeUnit.HOURS.toMillis(24)))
        assertTrue(state.copy(lastVerifiedMillis = 0).due(1000))
        assertTrue(state.due(999))
    }

    @Test fun safetyCapStopsRatherThanPrunes() {
        assertTrue(state.belowCap(89))
        assertFalse(state.belowCap(90))
        assertFalse(state.belowCap(91))
        assertFalse(state.belowCap(-1))
        assertThrows(IllegalArgumentException::class.java) { state.copy(archiveLimit = 0) }
    }
}
