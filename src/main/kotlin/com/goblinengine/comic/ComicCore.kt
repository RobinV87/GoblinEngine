package com.goblinengine.comic

import java.util.UUID

/** Separate versioned contract; existing BookBridge v1 remains unchanged. */
object ComicCore {
    const val VERSION = 1
    const val MAX_PAGES = 10000
    const val MAX_SESSIONS = 50000
    const val MAX_SOURCES = 32
    internal fun uuid(value: String): Boolean =
        runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
    internal fun digest(value: String): Boolean = value.matches(Regex("[a-f0-9]{64}"))
    internal fun field(value: String, max: Int): Boolean =
        value.length <= max && value.none { it.isISOControl() }
}

/** User-assigned identity of one issue, independent of file, provider and reading order.
 * Number is a label, not a floating-point value (e.g. 0, 1.A, Annual 1). */
data class ComicIssue(
    val id: String,
    val metadata: ComicMetadata,
) {
    init { require(ComicCore.uuid(id)) }
}

/** An edition is a particular page sequence. Alternate editions of the same
 * issue may have different page counts; never transfer page indexes blindly. */
data class ComicEdition(val id: String, val issueId: String, val pageCount: Int) {
    init {
        require(ComicCore.uuid(id) && ComicCore.uuid(issueId))
        require(pageCount in 1..ComicCore.MAX_PAGES)
    }
}

sealed interface ComicSource {
    /** Hash of the exact validated local bytes, not a filename. */
    data class Local(val fileId: String) : ComicSource {
        init { require(ComicCore.digest(fileId)) }
    }

    /** Opaque, consumer-generated account/server scope, never a URL, key or
     * username. Chapter IDs are only unique inside their source scope. */
    data class Kavita(val scopeId: String, val chapterId: Int) : ComicSource {
        init {
            require(ComicCore.uuid(scopeId))
            require(chapterId > 0)
        }
    }
}

/** Explicit links only. Consumers verify equivalent page order before adding
 * another source to an edition, or create a separate edition instead. */
data class ComicLink(val edition: ComicEdition, val sources: List<ComicSource>) {
    init {
        require(sources.size in 1..ComicCore.MAX_SOURCES)
        require(sources.distinct().size == sources.size)
    }
}

object ComicCatalogueRules {
    /** Fail closed on ambiguous associations instead of merging by title. */
    fun validate(issues: List<ComicIssue>, links: List<ComicLink>) {
        require(issues.size <= ComicCore.MAX_SESSIONS && links.size <= ComicCore.MAX_SESSIONS)
        val issueIds = issues.map { it.id }.toSet()
        require(issueIds.size == issues.size)
        val editionIds = HashSet<String>()
        val sources = HashSet<ComicSource>()
        for (link in links) {
            require(link.edition.issueId in issueIds)
            require(editionIds.add(link.edition.id))
            require(link.sources.size in 1..ComicCore.MAX_SOURCES)
            require(link.sources.all { sources.add(it) }) { "Comic source linked to multiple editions" }
        }
    }
}

/** Current position is not pages read. Completion is an explicit observation
 * by the consumer, not inferred from a jump to the last page. */
data class ComicProgress(
    val edition: ComicEdition,
    val pageIndex: Int,
    val completed: Boolean,
    val updatedAtMillis: Long,
    val version: Int = ComicCore.VERSION,
) {
    init {
        require(version == ComicCore.VERSION)
        require(pageIndex in 0 until edition.pageCount)
        require(updatedAtMillis >= 0)
    }
}

/** A session records actual displayed pages, not prefetched pages or distance
 * jumped. Stable UUID is assigned once and retained across replay and sync.
 * One session belongs to one edition, regardless of its storage source. */
data class ComicReadingSession(
    val id: String,
    val edition: ComicEdition,
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val activeMillis: Long,
    val viewedPages: List<Int>,
    val completed: Boolean = false,
    val version: Int = ComicCore.VERSION,
) {
    init {
        require(ComicCore.uuid(id) && version == ComicCore.VERSION)
        require(startedAtMillis >= 0 && endedAtMillis >= startedAtMillis)
        require(activeMillis in 0..(endedAtMillis - startedAtMillis))
        require(viewedPages.size in 1..edition.pageCount)
        require(viewedPages.all { it in 0 until edition.pageCount })
        require(viewedPages.distinct().size == viewedPages.size)
        require(!completed || edition.pageCount - 1 in viewedPages)
    }
}

object ComicSessionRules {
    /** Idempotent merge. Conflicting reuse of a session ID is an error, never a
     * second event or a silent last-writer-wins replacement. Consumers persist
     * atomically and retain IDs when exporting or importing snapshots. */
    fun merge(local: List<ComicReadingSession>, incoming: List<ComicReadingSession>): List<ComicReadingSession> {
        require(local.size <= ComicCore.MAX_SESSIONS && incoming.size <= ComicCore.MAX_SESSIONS)
        val byId = LinkedHashMap<String, ComicReadingSession>()
        val editions = HashMap<String, ComicEdition>()
        var pages = 0L
        for (row in sequenceOf(local, incoming).flatten()) {
            val edition = editions.putIfAbsent(row.edition.id, row.edition)
            require(edition == null || edition == row.edition) { "Conflicting comic edition" }
            // Canonical page order makes a differently ordered replay equivalent.
            val canonical = row.copy(viewedPages = row.viewedPages.sorted())
            val old = byId.putIfAbsent(row.id, canonical)
            require(old == null || old == canonical) { "Conflicting comic session ID" }
            if (old == null) pages += canonical.viewedPages.size
            require(byId.size <= ComicCore.MAX_SESSIONS && pages <= 2_000_000L) { "Comic session budget exceeded" }
        }
        return byId.values.sortedWith(compareBy<ComicReadingSession> { it.startedAtMillis }.thenBy { it.id })
    }

    /** Distinct displayed pages per edition; rereads and overlapping sessions
     * cannot inflate coverage. Never combine indexes from different editions. */
    fun coverage(edition: ComicEdition, sessions: List<ComicReadingSession>): Set<Int> {
        val pages = sortedSetOf<Int>()
        for (session in merge(emptyList(), sessions)) {
            if (session.edition.id != edition.id) continue
            require(session.edition == edition) { "Conflicting comic edition" }
            pages.addAll(session.viewedPages)
        }
        return pages
    }
}
