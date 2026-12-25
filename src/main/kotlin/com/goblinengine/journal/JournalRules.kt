package com.goblinengine.journal

import java.util.UUID

/** Consumer-owned scope B is opaque. The historical field names are retained
 * for compatibility with the first consumer, GoblinReader. No book, Android,
 * storage, network, or visibility semantics are implemented in this module.
 * wholeBookOnly means explicit reveal is required; the consumer enforces it. */
data class JournalRecord<B>(
    val id: String,
    val entityId: String,
    val entityName: String,
    val kind: String,
    val text: String,
    val boundary: B?,
    val wholeBookOnly: Boolean,
    val sourceLocator: String = "",
    val excerpt: String = "",
    val created: Long,
    val modified: Long,
    val deleted: Boolean = false,
    val label: String = "",
    val originId: String = "",
    val targetId: String = "",
)


data class JournalAudit(val entities: Int, val notes: Int, val links: Int,
                        val danglingLinks: Int, val duplicateOrigins: Int)

/** Reusable structural validation and v1 merge policy. The consumer supplies
 * its scope/source validators and canonical conflict encoding. The latter is
 * intentionally injectable to preserve IDs produced by legacy serializers.
 * One list is one consumer-defined journal; never merge different books or
 * campaigns. Missing endpoints survive for later recovery. */
class JournalRules<B>(
    private val validateBoundary: (B) -> Unit,
    private val validateSource: (String, String) -> Unit,
    private val encodeConflict: (List<JournalRecord<B>>) -> String,
) {
    companion object {
        const val NOTE = "note"
        const val OBSERVATION = "observation"
        const val THEORY = "theory"
        const val DESCRIPTION = "description"
        const val ATTRIBUTE = "attribute"
        const val ENTITY = "entity"
        const val RELATIONSHIP = "relationship"
        const val MAX_ENTITY_NAME = 200
        const val MAX_LABEL = 100
        const val MAX_TEXT = 12000
        const val MAX_EXCERPT = 4000
        const val MAX_SOURCE = 64000
        const val MAX_ROWS = 1500
        const val MAX_BYTES = 2 * 1024 * 1024
        val kinds: Map<String, String> = mapOf(DESCRIPTION to "Description", ATTRIBUTE to "Attribute",
            NOTE to "Note", OBSERVATION to "Observation", THEORY to "Theory")
    }

    /** Legacy winner policy: newer modification wins; deletion wins a tie;
     * equal-time live edits retain the incoming conflict copy. Not a CRDT. */
    fun merge(local: List<JournalRecord<B>>, incoming: List<JournalRecord<B>>): List<JournalRecord<B>> {
        val rows = local.associateBy { it.id }.toMutableMap()
        for (row in incoming) {
            val old = rows[row.id]
            if (old == null) { rows[row.id] = row; continue }
            if (old == row) continue
            require((old.kind == ENTITY) == (row.kind == ENTITY) && (old.kind == RELATIONSHIP) == (row.kind == RELATIONSHIP)) { "Conflicting Codex record identity" }
            if (row.kind == RELATIONSHIP) require(old.entityId == row.entityId && old.targetId == row.targetId) { "Conflicting connection endpoints" }
            val winner = if (old.modified > row.modified || (old.modified == row.modified && (old.deleted || !row.deleted))) old else row
            val loser = if (winner == old) row else old
            rows[row.id] = winner
            // Retain a same-timestamp concurrent edit, but don't duplicate older backup revisions.
            if (winner.modified == loser.modified && !winner.deleted && !loser.deleted) {
                val copyId = UUID.nameUUIDFromBytes(encodeConflict(listOf(loser)).toByteArray(Charsets.UTF_8)).toString()
                rows.putIfAbsent(copyId, if (loser.kind == ENTITY) loser.copy(id = copyId, entityId = copyId, originId = "") else loser.copy(id = copyId))
            }
        }
        return rows.values.toList()
    }


    fun validate(row: JournalRecord<B>) {
        require(UUID.fromString(row.id).toString() == row.id)
        require(row.entityId.isNotBlank() && row.entityId.length <= 500 && row.entityName.length in 1..500)
        require((row.kind in kinds || row.kind == ENTITY || row.kind == RELATIONSHIP) && row.text.length <= MAX_TEXT && row.excerpt.length <= MAX_EXCERPT)
        require(row.deleted || row.kind == RELATIONSHIP || row.text.isNotBlank() || row.excerpt.isNotBlank())
        require(row.label.length <= MAX_LABEL && (row.label.isBlank() || row.kind == ATTRIBUTE || row.kind == ENTITY || row.kind == RELATIONSHIP))
        require(row.originId.length <= 500 && (row.originId.isBlank() || row.kind == ENTITY))
        require(row.targetId.isBlank() || row.kind == RELATIONSHIP)
        if (row.kind == RELATIONSHIP) {
            require(UUID.fromString(row.entityId).toString() == row.entityId && UUID.fromString(row.targetId).toString() == row.targetId)
            require(row.id != row.entityId && row.id != row.targetId && row.entityId != row.targetId)
            require(row.sourceLocator.isBlank() && row.excerpt.isBlank() && (row.deleted || row.label.isNotBlank()))
        }
        if (row.kind == ENTITY) {
            require(row.id == row.entityId && row.sourceLocator.isBlank() && row.excerpt.isBlank())
            require(row.deleted || (row.entityName.isNotBlank() && row.entityName.length <= MAX_ENTITY_NAME &&
                row.text == row.entityName && row.label.isNotBlank()))
        }
        require(row.deleted || row.kind != ATTRIBUTE || (row.label.isNotBlank() && row.text.isNotBlank()))
        require(row.deleted || row.kind != DESCRIPTION || row.text.isNotBlank())
        require(row.created >= 0 && row.modified >= row.created && row.modified < Long.MAX_VALUE)
        require(row.wholeBookOnly || row.boundary != null) { "Missing journal boundary" }
        row.boundary?.let(validateBoundary)
        require(row.sourceLocator.length <= MAX_SOURCE)
        if (row.sourceLocator.isNotBlank()) {
            require(row.excerpt.isNotBlank())
            validateSource(row.sourceLocator, row.excerpt)
        } else require(row.excerpt.isBlank())
    }


    /** Existing UUIDs cannot refer to a different record kind. Missing endpoints
     * may be recovered by a later snapshot; preserve but never render those links. */
    fun auditBackup(rows: List<JournalRecord<B>>): JournalAudit {
        val byId = rows.associateBy { it.id }
        require(byId.size == rows.size)
        val live = rows.filterNot { it.deleted }
        val entities = live.filter { it.kind == ENTITY }
        val links = live.filter { it.kind == RELATIONSHIP }
        var dangling = 0
        for (link in links) {
            val source = byId[link.entityId]
            val target = byId[link.targetId]
            require(source == null || source.kind == ENTITY) { "Invalid Codex relationship source" }
            require(target == null || target.kind == ENTITY) { "Invalid Codex relationship target" }
            if (source == null || target == null || source.deleted || target.deleted) dangling++
        }
        val duplicateOrigins = entities.filter { it.originId.isNotBlank() }.groupingBy { it.originId }
            .eachCount().values.count { it > 1 }
        return JournalAudit(entities.size, live.count { it.kind in kinds }, links.size, dangling, duplicateOrigins)
    }


}
