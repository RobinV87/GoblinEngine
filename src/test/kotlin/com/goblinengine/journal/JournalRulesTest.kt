package com.goblinengine.journal

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class JournalRulesTest {
    private val first = "550e8400-e29b-41d4-a716-446655440001"
    private val second = "550e8400-e29b-41d4-a716-446655440002"
    private val noteId = "550e8400-e29b-41d4-a716-446655440003"
    private val linkId = "550e8400-e29b-41d4-a716-446655440004"
    // A tabletop campaign has a session number, not an EPUB locator.
    private val rules = JournalRules<Int>(
        validateBoundary = { require(it >= 0) },
        validateSource = { source, excerpt -> require(source == "session:1" && excerpt == "quoted") },
        encodeConflict = { rows -> rows.single().text },
    )
    private fun entity(id: String, name: String) = JournalRecord(
        id, id, name, JournalRules.ENTITY, name, 1, false,
        created = 1, modified = 1, label = "NPC")
    private fun note() = JournalRecord(noteId, first, "A", JournalRules.NOTE, "My notes", 1,
        false, created = 1, modified = 1)
    private fun link() = JournalRecord(linkId, first, "A", JournalRules.RELATIONSHIP, "", 2,
        false, created = 2, modified = 2, label = "knows", targetId = second)

    @Test fun consumerOwnsBoundaryAndSourceSemantics() {
        rules.validate(note())
        rules.validate(note().copy(sourceLocator = "session:1", excerpt = "quoted"))
        assertThrows(IllegalArgumentException::class.java) { rules.validate(note().copy(boundary = -1)) }
        assertThrows(IllegalArgumentException::class.java) { rules.validate(note().copy(boundary = null)) }
        rules.validate(note().copy(boundary = null, wholeBookOnly = true))
        assertThrows(IllegalArgumentException::class.java) { rules.validate(note().copy(sourceLocator = "bad", excerpt = "quoted")) }
        assertThrows(IllegalArgumentException::class.java) { rules.validate(note().copy(kind = JournalRules.ATTRIBUTE)) }
        assertThrows(IllegalArgumentException::class.java) { rules.validate(link().copy(targetId = first)) }
    }

    @Test fun graphAuditPreservesMissingEndpointsButRejectsWrongKind() {
        val a = entity(first, "A")
        val b = entity(second, "B")
        val l = link()
        listOf(a, b, l, note()).forEach(rules::validate)
        assertEquals(JournalAudit(2, 1, 1, 0, 0), rules.auditBackup(listOf(a, b, l, note())))
        assertEquals(1, rules.auditBackup(listOf(a, l)).danglingLinks)
        assertThrows(IllegalArgumentException::class.java) {
            rules.auditBackup(listOf(a, l, note().copy(id = second)))
        }
    }

    @Test fun legacyConflictIdsAndDeletionRemainStable() {
        val local = note()
        val remote = local.copy(text = "Different")
        val merged = rules.merge(listOf(local), listOf(remote))
        assertEquals(local, merged.first())
        assertEquals(UUID.nameUUIDFromBytes("Different".toByteArray()).toString(), merged.last().id)
        assertEquals(merged, rules.merge(merged, listOf(remote)))
        val tombstone = local.copy(deleted = true, text = "")
        assertEquals(listOf(tombstone), rules.merge(listOf(local), listOf(tombstone)))
        assertEquals(listOf(tombstone), rules.merge(listOf(tombstone), listOf(local)))
        assertThrows(IllegalArgumentException::class.java) {
            rules.merge(listOf(link()), listOf(link().copy(targetId = noteId)))
        }
    }
}
