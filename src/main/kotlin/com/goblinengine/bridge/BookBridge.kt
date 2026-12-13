package com.goblinengine.bridge

import java.util.UUID

/** Versioned, app-independent reading exchange contract. */
object BookBridge {
    const val VERSION = 1
    const val ACTION_OPEN_BOOK = "com.goblinengine.bridge.OPEN_BOOK"
    const val EXTRA_FILE_ID = "com.goblinengine.bridge.FILE_ID"
    const val EXTRA_VERSION = "com.goblinengine.bridge.VERSION"
    fun validFileId(value: String) = value.matches(Regex("[a-f0-9]{64}"))
}

data class BookLink(val workId: String, val editionId: String?, val fileId: String) {
    init {
        require(workId.isNotBlank() && workId.length <= 256)
        require(editionId == null || (editionId.isNotBlank() && editionId.length <= 256))
        require(BookBridge.validFileId(fileId))
    }
}

/** Progress is a fraction, not a physical page number. Locators are edition-specific. */
data class ReadingProgress(
    val link: BookLink,
    val fraction: Double,
    val locator: String?,
    val updatedAtMillis: Long,
    val eventId: String = UUID.randomUUID().toString(),
    val version: Int = BookBridge.VERSION
) {
    init {
        require(version == BookBridge.VERSION)
        require(fraction.isFinite() && fraction in 0.0..1.0)
        require(locator == null || locator.length <= 65536)
        require(updatedAtMillis >= 0)
        require(runCatching { UUID.fromString(eventId) }.isSuccess)
    }
}
