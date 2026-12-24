package com.goblinengine.sync

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * GoblinSync v1: encrypted whole-app portable snapshots. The server sees
 * app identifiers, revisions, sizes and ciphertext, never the recovery key.
 * No record-level merge or automatic restore is implied by this codec.
 */
object SnapshotEnvelope {
    const val MAX_PLAINTEXT = 32 * 1024 * 1024
    const val OVERHEAD = 32 // 4 magic, 12 nonce, 16 tag
    private val magic = byteArrayOf(71, 83, 48, 49) // GS01
    private val random = SecureRandom()
    private val appPattern = Regex("[a-z][a-z0-9._-]{0,79}")

    fun validateApp(app: String) { require(appPattern.matches(app)) { "Invalid sync app ID" } }

    fun generateRecoveryKey(): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(32).also(random::nextBytes))

    fun decodeRecoveryKey(value: String): ByteArray {
        require(value.matches(Regex("[A-Za-z0-9_-]{43}"))) { "Invalid recovery key" }
        val decoded = Base64.getUrlDecoder().decode(value)
        require(decoded.size == 32 && Base64.getUrlEncoder().withoutPadding().encodeToString(decoded) == value)
        return decoded
    }

    private fun aad(app: String, parent: Long): ByteArray {
        validateApp(app)
        require(parent in 0 until Long.MAX_VALUE)
        return "goblinsync:v1\n$app\n$parent".toByteArray(StandardCharsets.UTF_8)
    }

    fun encrypt(app: String, parent: Long, key: ByteArray, plaintext: ByteArray): ByteArray {
        require(key.size == 32 && plaintext.size in 1..MAX_PLAINTEXT)
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad(app, parent))
        val encrypted = cipher.doFinal(plaintext)
        return ByteBuffer.allocate(OVERHEAD + plaintext.size).put(magic).put(nonce).put(encrypted).array()
    }

    fun decrypt(app: String, parent: Long, key: ByteArray, envelope: ByteArray): ByteArray {
        require(key.size == 32 && envelope.size in OVERHEAD + 1..MAX_PLAINTEXT + OVERHEAD)
        require(envelope.copyOfRange(0, 4).contentEquals(magic)) { "Unknown sync envelope" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, envelope.copyOfRange(4, 16)))
        cipher.updateAAD(aad(app, parent))
        // Authentication must finish before the caller can see any plaintext.
        return cipher.doFinal(envelope, 16, envelope.size - 16)
    }
}
