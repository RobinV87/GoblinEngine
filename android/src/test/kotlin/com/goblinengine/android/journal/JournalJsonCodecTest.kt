package com.goblinengine.android.journal

import com.goblinengine.journal.JournalRecord
import com.goblinengine.journal.JournalRules
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JournalJsonCodecTest {
    private val codec = JournalJsonCodec<Int>(
        encodeBoundary = { JSONObject().put("session", it) },
        decodeBoundary = { it.getInt("session") },
        validateBoundary = { require(it >= 0) },
        validateSource = { source, excerpt -> require(source == "session:1" && excerpt == "quote") },
    )
    private val note = JournalRecord("550e8400-e29b-41d4-a716-446655440001", "legacy-npc", "NPC",
        JournalRules.NOTE, "My notes", 1, false, "session:1", "quote", 1, 1)

    @Test fun rawArrayAndVersionedEnvelopeKeepScopeAndIdentity() {
        val rows = listOf(note, note.copy(id = "550e8400-e29b-41d4-a716-446655440002",
            kind = JournalRules.ATTRIBUTE, label = "Class", text = "Wizard"))
        val raw = codec.encode(rows)
        assertEquals(rows, codec.decode(raw))
        assertEquals(rows, codec.decodeVersioned("campaign-a", codec.encodeVersioned("campaign-a", rows)))
        assertEquals(rows, codec.decode(codec.mergeBackup("[]", raw)))
    }

    @Test fun envelopeRejectsWrongJournalFormatAndVersion() {
        val raw = codec.encodeVersioned("campaign-a", listOf(note))
        assertThrows(IllegalArgumentException::class.java) { codec.decodeVersioned("campaign-b", raw) }
        assertThrows(IllegalArgumentException::class.java) {
            codec.decodeVersioned("campaign-a", JSONObject(raw).put("version", 1.5).toString())
        }
        assertThrows(IllegalArgumentException::class.java) {
            codec.decodeVersioned("campaign-a", JSONObject(raw).put("format", "other").toString())
        }
    }

    @Test fun boundsAndDuplicateIdentityStillApply() {
        assertThrows(IllegalArgumentException::class.java) { codec.encode(listOf(note, note)) }
        assertThrows(IllegalArgumentException::class.java) { codec.encode(listOf(note.copy(text = "x".repeat(12001)))) }
        assertThrows(IllegalArgumentException::class.java) { codec.encode(listOf(note.copy(excerpt = "wrong"))) }
    }
}
