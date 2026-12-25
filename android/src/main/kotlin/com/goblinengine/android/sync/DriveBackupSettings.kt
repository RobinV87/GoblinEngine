package com.goblinengine.android.sync

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** Device-local opt-in; deliberately excluded from Android backup and snapshots.
 * No access token, recovery key, email or raw Drive identifier is stored. */
internal data class DriveBackupState(
    val accountHash: String = "",
    val enabled: Boolean = false,
    val intervalHours: Int = 24,
    val archiveLimit: Int = 90,
    val wifiOnly: Boolean = true,
    val lastVerifiedMillis: Long = 0,
    val message: String = "",
) {
    init {
        require(accountHash.isEmpty() || accountHash.matches(Regex("[a-f0-9]{64}")))
        require(!enabled || accountHash.isNotEmpty())
        require(intervalHours in setOf(24, 72, 168))
        require(archiveLimit in setOf(30, 90, 180))
        require(lastVerifiedMillis >= 0 && message.length <= 500)
    }

    fun due(now: Long): Boolean = enabled && (lastVerifiedMillis == 0L || lastVerifiedMillis > now ||
        now - lastVerifiedMillis >= java.util.concurrent.TimeUnit.HOURS.toMillis(intervalHours.toLong()))

    fun matchesAccount(fingerprint: String): Boolean = enabled && fingerprint.isNotBlank() && accountHash == fingerprint
    fun belowCap(count: Int): Boolean = count in 0 until archiveLimit
}

internal class DriveBackupSettings(context: Context, app: String) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "goblinsync-drive-$app.json"))

    fun load(): DriveBackupState {
        val raw = try { file.openRead().use { input ->
            val bytes = ByteArray(4097)
            var offset = 0
            while (offset < bytes.size) {
                val n = input.read(bytes, offset, bytes.size - offset)
                if (n < 0) break
                offset += n
            }
            require(offset in 1..4096)
            String(bytes, 0, offset, Charsets.UTF_8)
        } } catch (e: java.io.FileNotFoundException) {
            if (file.baseFile.exists()) throw e
            return DriveBackupState()
        }
        val j = JSONObject(raw)
        require(j.getInt("version") == 1)
        return DriveBackupState(j.getString("accountHash"), j.getBoolean("enabled"),
            j.getInt("intervalHours"), j.getInt("archiveLimit"), j.getBoolean("wifiOnly"),
            j.getLong("lastVerifiedMillis"), j.getString("message"))
    }

    fun save(state: DriveBackupState) {
        val data = JSONObject().put("version", 1).put("accountHash", state.accountHash)
            .put("enabled", state.enabled).put("intervalHours", state.intervalHours)
            .put("archiveLimit", state.archiveLimit).put("wifiOnly", state.wifiOnly)
            .put("lastVerifiedMillis", state.lastVerifiedMillis).put("message", state.message)
            .toString().toByteArray(Charsets.UTF_8)
        require(data.size <= 4096)
        val out = file.startWrite()
        try { out.write(data); out.fd.sync(); file.finishWrite(out) }
        catch (e: Exception) { file.failWrite(out); throw e }
        check(load() == state) { "Drive backup settings were not persisted" }
    }
}
