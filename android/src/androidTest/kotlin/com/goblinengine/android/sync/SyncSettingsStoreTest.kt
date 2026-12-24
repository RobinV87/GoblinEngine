package com.goblinengine.android.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goblinengine.sync.SnapshotEnvelope
import com.goblinengine.sync.SyncCheckpoint
import com.goblinengine.sync.SyncPhase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SyncSettingsStoreTest {
    @Test fun credentialsAndCheckpointAreEncryptedAndReloadable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = "test-" + UUID.randomUUID().toString()
        val store = SyncSettingsStore(context, app)
        val key = SnapshotEnvelope.generateRecoveryKey()
        val token = "a".repeat(43)
        val settings = VaultSettings("https://example.test", token, key,
            SyncOptions(true, true, true, true, 3), SyncCheckpoint(7, "b".repeat(64)),
            SyncPhase.BACKED_UP, 7, 1000)
        try {
            assertNull(store.load())
            store.save(settings)
            val disk = File(context.noBackupFilesDir, "goblinsync-$app.bin").readBytes()
            assertFalse(String(disk, Charsets.ISO_8859_1).contains(key))
            assertFalse(String(disk, Charsets.ISO_8859_1).contains(token))
            assertFalse(String(disk, Charsets.ISO_8859_1).contains(settings.endpoint))
            val restored = SyncSettingsStore(context, app).load()!!
            assertEquals(key, restored.recoveryKey)
            assertEquals(token, restored.token)
            assertEquals(settings.checkpoint, restored.checkpoint)
            assertEquals(settings.options, restored.options)
            store.save(restored.withOptions(SyncOptions()))
            assertEquals(7L, store.load()!!.checkpoint.revision)
            assertFalse(store.load()!!.options.automatic)
            store.delete()
            assertNull(store.load())
        } finally { store.delete() }
    }

    @Test fun tamperedCiphertextFailsClosed() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = "test-" + UUID.randomUUID().toString()
        val store = SyncSettingsStore(context, app)
        try {
            store.save(VaultSettings("https://example.test", "a".repeat(43), SnapshotEnvelope.generateRecoveryKey()))
            val file = File(context.noBackupFilesDir, "goblinsync-$app.bin")
            val bytes = file.readBytes()
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            file.writeBytes(bytes)
            assertThrows(Exception::class.java) { store.load() }
        } finally { store.delete() }
    }
}
