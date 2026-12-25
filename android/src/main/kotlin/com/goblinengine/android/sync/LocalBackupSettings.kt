package com.goblinengine.android.sync

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Local device consent and status are not part of portable snapshots. */
internal data class LocalBackupState(
    val folder: String = "",
    val enabled: Boolean = false,
    val intervalHours: Int = 24,
    val archiveLimit: Int = 90,
    val lastVerifiedMillis: Long = 0,
    val message: String = "",
) {
    init {
        require(folder.length <= 8192 && (folder.isEmpty() || folder.startsWith("content://")))
        require(!enabled || folder.isNotEmpty())
        require(intervalHours in setOf(24, 72, 168))
        require(archiveLimit in setOf(30, 90, 180))
        require(lastVerifiedMillis >= 0 && message.length <= 500)
    }
    fun due(now: Long) = enabled && (lastVerifiedMillis == 0L || lastVerifiedMillis > now ||
        now - lastVerifiedMillis >= TimeUnit.HOURS.toMillis(intervalHours.toLong()))
    fun belowCap(count: Int) = count in 0 until archiveLimit
}

internal class LocalBackupSettings(context: Context, app: String) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "goblinsync-local-$app.json"))
    private val max = 32768
    fun load(): LocalBackupState {
        val raw = try {
            file.openRead().use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(out.size() + n <= max)
                    out.write(buffer, 0, n)
                }
                out.toString("UTF-8")
            }
        } catch (e: java.io.FileNotFoundException) {
            if (file.baseFile.exists()) throw e
            return LocalBackupState()
        }
        val j = JSONObject(raw)
        require(j.getInt("version") == 1)
        return LocalBackupState(j.getString("folder"), j.getBoolean("enabled"), j.getInt("intervalHours"),
            j.getInt("archiveLimit"), j.getLong("lastVerifiedMillis"), j.getString("message"))
    }
    fun save(state: LocalBackupState) {
        val data = JSONObject().put("version", 1).put("folder", state.folder).put("enabled", state.enabled)
            .put("intervalHours", state.intervalHours).put("archiveLimit", state.archiveLimit)
            .put("lastVerifiedMillis", state.lastVerifiedMillis).put("message", state.message)
            .toString().toByteArray(Charsets.UTF_8)
        require(data.size <= max)
        val out = file.startWrite()
        try { out.write(data); out.fd.sync(); file.finishWrite(out) }
        catch (e: Exception) { file.failWrite(out); throw e }
        check(load() == state) { "Local backup settings were not persisted" }
    }
}
