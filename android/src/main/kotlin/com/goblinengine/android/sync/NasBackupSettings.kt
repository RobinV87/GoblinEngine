package com.goblinengine.android.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class NasBackupState(
    val destination: NasDestination,
    val enabled: Boolean = false,
    val intervalHours: Int = 24,
    val archiveLimit: Int = 90,
    val unmeteredOnly: Boolean = true,
    val lastVerifiedMillis: Long = 0,
    val message: String = "",
) {
    init {
        require(intervalHours in setOf(24, 72, 168))
        require(archiveLimit in setOf(30, 90, 180))
        require(lastVerifiedMillis >= 0 && message.length <= 500)
    }
    fun due(now: Long) = enabled && (lastVerifiedMillis == 0L || lastVerifiedMillis > now ||
        now - lastVerifiedMillis >= TimeUnit.HOURS.toMillis(intervalHours.toLong()))
    fun belowCap(count: Int) = count in 0 until archiveLimit
    override fun toString() = "NasBackupState(redacted)"
}

/** Separate key and device-private file; nothing enters application exports. */
internal class NasBackupSettings(context: Context, app: String) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "goblinsync-nas-$app.bin"))
    private val alias = "goblinsync.nas.v1.$app"
    private val aad = ("goblinsync.nas.v1:" + context.packageName + ":" + app).toByteArray(Charsets.UTF_8)
    private fun key(create: Boolean): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(alias, null)
        if (existing != null) return existing as SecretKey
        check(create) { "NAS settings cannot be unlocked; disconnect and reconnect." }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
    }
    fun load(): NasBackupState? {
        val blob = try { file.openRead().use { input ->
            val bytes = ByteArray(32769)
            var offset = 0
            while (offset < bytes.size) {
                val n = input.read(bytes, offset, bytes.size - offset)
                if (n < 0) break
                offset += n
            }
            require(offset in 29..32768)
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
            val dest = NasDestination(NasProtocol.valueOf(j.getString("protocol")), j.getString("endpoint"),
                j.getString("directory"), j.getString("username"), j.getString("password"), j.getString("domain"))
            return NasBackupState(dest, j.getBoolean("enabled"), j.getInt("intervalHours"), j.getInt("archiveLimit"),
                j.getBoolean("unmeteredOnly"), j.getLong("lastVerifiedMillis"), j.getString("message"))
        } finally { plain.fill(0) }
    }
    fun save(state: NasBackupState) {
        val d = state.destination
        val plain = JSONObject().put("version", 1).put("protocol", d.protocol.name).put("endpoint", d.endpoint)
            .put("directory", d.directory).put("username", d.username).put("password", d.password).put("domain", d.domain)
            .put("enabled", state.enabled).put("intervalHours", state.intervalHours).put("archiveLimit", state.archiveLimit)
            .put("unmeteredOnly", state.unmeteredOnly).put("lastVerifiedMillis", state.lastVerifiedMillis)
            .put("message", state.message).toString().toByteArray(Charsets.UTF_8)
        try {
            require(plain.size <= 32740)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(!file.baseFile.exists()))
            cipher.updateAAD(aad)
            require(cipher.iv.size == 12)
            val blob = cipher.iv + cipher.doFinal(plain)
            val out = file.startWrite()
            try { out.write(blob); out.fd.sync(); file.finishWrite(out) }
            catch (e: Exception) { file.failWrite(out); throw e }
            check(load() == state) { "NAS settings were not persisted" }
        } finally { plain.fill(0) }
    }
    fun delete() {
        file.delete()
        check(!file.baseFile.exists())
        KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
    }
}
