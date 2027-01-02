package com.goblinengine.comic

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ComicCoreTest {
    private fun id() = UUID.randomUUID().toString()
    private val issue = ComicIssue(id(), ComicMetadata(series = "Doctor Doom", issueNumber = "1.A"))
    private val edition = ComicEdition(id(), issue.id, 24)
    private fun session(pages: List<Int>, key: String = id(), on: ComicEdition = edition) =
        ComicReadingSession(key, on, 100, 200, 80, pages)

    @Test fun explicitLocalAndRemoteSourcesCanShareAnEdition() {
        val local = ComicSource.Local("a".repeat(64))
        val remote = ComicSource.Kavita(id(), 7)
        val link = ComicLink(edition, listOf(local, remote))
        ComicCatalogueRules.validate(listOf(issue), listOf(link))
        assertTrue(runCatching {
            ComicCatalogueRules.validate(listOf(issue), listOf(link,
                ComicLink(ComicEdition(id(), issue.id, 24), listOf(local))))
        }.isFailure)
        assertTrue(runCatching { ComicCatalogueRules.validate(emptyList(), listOf(link)) }.isFailure)
        assertNotEquals(remote, ComicSource.Kavita(id(), 7))
        assertTrue(runCatching { ComicSource.Local("../book") }.isFailure)
        assertTrue(runCatching { ComicSource.Kavita("http://server", 7) }.isFailure)
    }

    @Test fun positionsAndViewedPagesAreDifferent() {
        val progress = ComicProgress(edition, 23, false, 200)
        assertFalse(progress.completed)
        val first = session(listOf(0, 23))
        assertEquals(setOf(0, 23), ComicSessionRules.coverage(edition, listOf(first)))
        assertTrue(runCatching { ComicProgress(edition, 24, false, 200) }.isFailure)
        assertTrue(runCatching { session(listOf(-1)) }.isFailure)
        assertTrue(runCatching { session(listOf(2, 2)) }.isFailure)
        assertTrue(runCatching { session(listOf(2)).copy(completed = true) }.isFailure)
        assertTrue(runCatching { first.copy(activeMillis = 101) }.isFailure)
    }

    @Test fun replayIsIdempotentAndOverlappingCoverageIsNotDoubleCounted() {
        val a = session(listOf(2, 0, 1))
        val b = session(listOf(2, 3))
        val merged = ComicSessionRules.merge(listOf(a), listOf(a.copy(viewedPages = listOf(0, 1, 2)), b))
        assertEquals(2, merged.size)
        assertEquals(setOf(0, 1, 2, 3), ComicSessionRules.coverage(edition, merged))
        assertEquals(merged, ComicSessionRules.merge(merged, merged))
        assertTrue(runCatching {
            ComicSessionRules.merge(listOf(a), listOf(a.copy(viewedPages = listOf(4))))
        }.isFailure)
    }

    @Test fun differentEditionsDoNotSharePageIndexes() {
        val other = ComicEdition(id(), issue.id, 30)
        val a = session(listOf(0))
        val b = session(listOf(10), on = other)
        assertEquals(setOf(0), ComicSessionRules.coverage(edition, listOf(a, b)))
        assertTrue(runCatching {
            ComicSessionRules.merge(listOf(a), listOf(session(listOf(1), on = edition.copy(pageCount = 25))))
        }.isFailure)
    }
}
