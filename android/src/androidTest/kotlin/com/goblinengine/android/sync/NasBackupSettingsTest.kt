package com.goblinengine.android.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class NasBackupSettingsTest {
    @Test fun credentialsRoundTripWithoutPlaintextAndDisconnectRemovesLocalSecret() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = "goblinnastest"
        val store = NasBackupSettings(context, app)
        val file = File(context.noBackupFilesDir, "goblinsync-nas-$app.bin")
        val password = "only-for-instrumentation-secret"
        val state = NasBackupState(NasDestination(NasProtocol.SMB, "nas.local", "backup/reader", "reader", password),
            enabled = true, lastVerifiedMillis = 1000)
        store.delete()
        try {
            store.save(state)
            assertEquals(state, store.load())
            assertFalse(String(file.readBytes(), Charsets.UTF_8).contains(password))
            assertFalse(String(file.readBytes(), Charsets.UTF_8).contains("nas.local"))
            val bytes = file.readBytes()
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            file.writeBytes(bytes)
            assertTrue(runCatching { store.load() }.isFailure)
        } finally { store.delete() }
        assertFalse(file.exists())
        assertNull(store.load())
    }
}
