package com.goblinengine.bridge

/** Version 1 of the read-only, on-device collection exchange. Android apps
 * must independently verify the peer's signing certificate and obtain consent. */
object LibraryCatalogueBridge {
    const val VERSION = 1
    const val URI = "content://com.bookgoblin.catalogue/v1/books"
    const val ACTION_OPEN = "com.goblinengine.bridge.OPEN_CATALOGUE_BOOK"
    const val EXTRA_ID = "com.goblinengine.bridge.CATALOGUE_ID"
    const val MAX_ROWS = 50000
    const val MAX_FIELD = 1024
    val columns = listOf("id", "title", "author", "genre", "series", "isbn", "file_id",
        "status", "formats", "wanted", "favorite")
    fun validId(id: String) = id.isNotBlank() && id.length <= 256 && id.none { it.isISOControl() }
    fun validFileId(id: String) = id.matches(Regex("[a-f0-9]{64}"))
}
