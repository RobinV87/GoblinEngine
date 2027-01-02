package com.goblinengine.comic

import com.goblinengine.security.XmlGuard
import org.w3c.dom.Element

/** Descriptive fields do not establish identity. Unknown values stay unknown. */
data class ComicMetadata(
    val title: String = "",
    val series: String = "",
    val issueNumber: String = "",
    val volume: Int? = null,
    val year: Int? = null,
    val publisher: String = "",
    val imprint: String = "",
    val writer: String = "",
    val characters: List<String> = emptyList(),
    val declaredPages: Int? = null,
) {
    init {
        require(ComicCore.field(title, 500) && ComicCore.field(series, 200))
        require(ComicCore.field(issueNumber, 64))
        require(volume == null || volume in 0..9999)
        require(year == null || year in 1800..9999)
        require(ComicCore.field(publisher, 200) && ComicCore.field(imprint, 200) && ComicCore.field(writer, 500))
        require(characters.size <= 64 && characters.all { it.isNotBlank() && ComicCore.field(it, 120) })
        require(declaredPages == null || declaredPages in 1..ComicCore.MAX_PAGES)
    }
}

/** ComicInfo.xml parser for metadata only. Call after ArchiveGuard validates
 * the archive; actual page count comes from the reader, never this metadata. */
object ComicInfoMetadata {
    fun parse(bytes: ByteArray): ComicMetadata {
        val root = XmlGuard.parseMetadata(bytes)
        require((root.localName ?: root.nodeName) == "ComicInfo") { "Expected ComicInfo metadata" }
        val fields = mutableMapOf<String, String>()
        val allowed = setOf("Title", "Series", "Number", "Volume", "Year", "Publisher",
            "Imprint", "Writer", "Characters", "PageCount")
        val children = root.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            val name = child.localName ?: child.nodeName
            if (name !in allowed) continue
            require(!fields.containsKey(name)) { "Duplicate ComicInfo field" }
            fields[name] = child.textContent.orEmpty()
        }
        fun clean(value: String, limit: Int): String =
            value.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim().take(limit).trim()
        fun field(name: String, limit: Int) = clean(fields[name].orEmpty(), limit)
        fun number(name: String, range: IntRange): Int? =
            field(name, 32).toIntOrNull()?.takeIf { it in range }
        return ComicMetadata(
            title = field("Title", 500),
            series = field("Series", 200),
            issueNumber = field("Number", 64),
            volume = number("Volume", 0..9999),
            year = number("Year", 1800..9999),
            publisher = field("Publisher", 200),
            imprint = field("Imprint", 200),
            writer = field("Writer", 500),
            characters = fields["Characters"].orEmpty().splitToSequence(',')
                .map { clean(it, 120) }.filter { it.isNotBlank() }.distinct().take(64).toList(),
            declaredPages = number("PageCount", 1..ComicCore.MAX_PAGES),
        )
    }
}
