package com.goblinengine.android.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.goblinengine.sync.SnapshotClient
import com.goblinengine.sync.SnapshotEnvelope
import com.goblinengine.sync.SyncCheckpoint
import com.goblinengine.sync.SyncPhase
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SyncOptions(
    val automatic: Boolean = false,
    val unmeteredOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    val onLaunch: Boolean = false,
    val intervalHours: Int = 6,
) { init { require(intervalHours in 1..24) } }

data class AndroidSyncStatus(
    val configured: Boolean = false,
    val options: SyncOptions = SyncOptions(),
    val phase: SyncPhase = SyncPhase.NEVER,
    val revision: Long = 0,
    val remoteRevision: Long = 0,
    val lastSuccessMillis: Long = 0,
    val message: String = "",
)

internal class VaultSettings(
    val endpoint: String,
    val token: String,
    val recoveryKey: String,
    val options: SyncOptions = SyncOptions(),
    val checkpoint: SyncCheckpoint = SyncCheckpoint(),
    val phase: SyncPhase = SyncPhase.NEVER,
    val remoteRevision: Long = 0,
    val lastSuccessMillis: Long = 0,
    val message: String = "",
) {
    fun withOptions(value: SyncOptions) = VaultSettings(endpoint, token, recoveryKey, value,
        checkpoint, phase, remoteRevision, lastSuccessMillis, message)
    fun withState(checkpoint: SyncCheckpoint, phase: SyncPhase, remoteRevision: Long,
                  lastSuccessMillis: Long, message: String = "") = VaultSettings(endpoint, token,
        recoveryKey, options, checkpoint, phase, remoteRevision, lastSuccessMillis, message)
    fun status() = AndroidSyncStatus(true, options, phase, checkpoint.revision, remoteRevision, lastSuccessMillis, message)
    override fun toString() = "VaultSettings(redacted)"
}

/** One app-private file, excluded from Android backup. Recovery key stays
 * encrypted at rest; losing the phone still requires an offline key copy. */
internal class SyncSettingsStore(context: Context, app: String) {
    init { SnapshotEnvelope.validateApp(app) }
    private val file = AtomicFile(File(context.noBackupFilesDir, "goblinsync-$app.bin"))
    private val alias = "goblinsync.v1.$app"
    private val aad = ("goblinsync.android.v1:" + context.packageName + ":" + app).toByteArray(StandardCharsets.UTF_8)

    private fun key(allowCreate: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(alias, null)
        if (existing != null) return existing as SecretKey
        check(allowCreate) { "Sync credentials cannot be unlocked. Reconnect using your offline recovery key." }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build())
            generateKey()
        }
    }

    fun load(): VaultSettings? {
        val blob = try { file.openRead().use { input ->
            val bytes = ByteArray(16385)
            var offset = 0
            while (offset < bytes.size) {
                val n = input.read(bytes, offset, bytes.size - offset)
                if (n < 0) break
                offset += n
            }
            require(offset in 29..16384)
            bytes.copyOf(offset)
        } } catch (e: java.io.FileNotFoundException) {
            if (file.baseFile.exists()) throw e
            return null
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, blob.copyOfRange(0, 12)))
        cipher.updateAAD(aad)
        val plain = cipher.doFinal(blob, 12, blob.size - 12)
        try {
            val j = JSONObject(String(plain, Charsets.UTF_8))
            require(j.getInt("version") == 1)
            val opts = j.getJSONObject("options")
            return VaultSettings(j.getString("endpoint"), j.getString("token"), j.getString("key"),
                SyncOptions(opts.getBoolean("automatic"), opts.getBoolean("unmetered"), opts.getBoolean("charging"),
                    opts.getBoolean("onLaunch"), opts.getInt("intervalHours")),
                SyncCheckpoint(j.getLong("revision"), j.getString("sha256")),
                SyncPhase.valueOf(j.getString("phase")), j.getLong("remoteRevision"),
                j.getLong("lastSuccess"), j.getString("message"))
        } finally { plain.fill(0) }
    }

    fun save(value: VaultSettings) {
        SnapshotClient(value.endpoint, value.token)
        SnapshotEnvelope.decodeRecoveryKey(value.recoveryKey).fill(0)
        val opts = value.options
        val plain = JSONObject().put("version", 1).put("endpoint", value.endpoint)
            .put("token", value.token).put("key", value.recoveryKey)
            .put("options", JSONObject().put("automatic", opts.automatic).put("unmetered", opts.unmeteredOnly)
                .put("charging", opts.chargingOnly).put("onLaunch", opts.onLaunch).put("intervalHours", opts.intervalHours))
            .put("revision", value.checkpoint.revision).put("sha256", value.checkpoint.sha256)
            .put("phase", value.phase.name).put("remoteRevision", value.remoteRevision)
            .put("lastSuccess", value.lastSuccessMillis).put("message", value.message)
            .toString().toByteArray(Charsets.UTF_8)
        try {
            require(plain.size <= 16000)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(!file.baseFile.exists()))
            cipher.updateAAD(aad)
            require(cipher.iv.size == 12)
            val blob = cipher.iv + cipher.doFinal(plain)
            val out = file.startWrite()
            try { out.write(blob); out.fd.sync(); file.finishWrite(out) }
            catch (e: Exception) { file.failWrite(out); throw e }
            // AtomicFile can log a failed rename rather than throw. Verify the
            // committed record so an upload is never reported as checkpointed
            // when the write actually failed.
            val written = load() ?: error("Sync settings were not persisted")
            check(written.endpoint == value.endpoint && written.token == value.token &&
                written.recoveryKey == value.recoveryKey && written.options == value.options &&
                written.checkpoint == value.checkpoint && written.phase == value.phase &&
                written.remoteRevision == value.remoteRevision && written.lastSuccessMillis == value.lastSuccessMillis &&
                written.message == value.message) { "Sync settings were not persisted" }
        } finally { plain.fill(0) }
    }

    fun delete() {
        file.delete()
        check(!file.baseFile.exists())
        KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
    }
}
