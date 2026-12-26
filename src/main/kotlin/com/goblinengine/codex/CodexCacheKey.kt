package com.goblinengine.codex

import java.security.MessageDigest

/**
 * Exact-edition, exact fully-revealed-prefix identity.
 * A full-book graph must never be reused as a prefix graph: classification
 * and alias inference can depend on later text even if evidence is filtered.
 */
data class CodexCacheKey(
    val fileHash: String,
    val indexVersion: Int,
    val lastCompleteOrdinal: Int,
    val journalOnly: Boolean,
) {
    init {
        require(fileHash.matches(Regex("[a-f0-9]{64}")))
        require(indexVersion > 0)
        require(lastCompleteOrdinal >= 0)
    }
    val fingerprint: String get() = MessageDigest.getInstance("SHA-256")
        .digest("goblin-codex-prefix-v1:$fileHash:$indexVersion:$lastCompleteOrdinal:$journalOnly".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    companion object {
        const val RETAIN_PER_BOOK = 3
        // Only fully visible text elements participate in prefix analysis.
        fun completeElement(ordinal: Int, length: Int, cutoffOrdinal: Int, charLimit: Int): Boolean =
            ordinal < cutoffOrdinal || (ordinal == cutoffOrdinal && charLimit >= length)
    }
}

/** Shared wire vocabulary; transport must authenticate callers and enforce scope before returning data. */
object CodexBridge {
    const val VERSION = 1
    const val ACTION_PREVIEW = "com.goblinengine.bridge.PREVIEW_CODEX"
    const val ACTION_OPEN = "com.goblinengine.bridge.OPEN_CODEX"
    const val FILE_ID = "com.goblinengine.bridge.FILE_ID"
    const val EXTRA_VERSION = "com.goblinengine.bridge.VERSION"
    const val NONCE = "com.goblinengine.bridge.NONCE"
    const val PAYLOAD = "com.goblinengine.bridge.CODEX_PREVIEW"
    const val MAX_BYTES = 192 * 1024
    const val MAX_ROWS = 1500
    fun validFileId(id: String): Boolean = id.matches(Regex("[a-f0-9]{64}"))
    fun validNonce(nonce: String): Boolean = runCatching { java.util.UUID.fromString(nonce).toString() == nonce }.getOrDefault(false)
}
