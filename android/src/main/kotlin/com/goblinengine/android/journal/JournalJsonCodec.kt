package com.goblinengine.android.journal

import com.goblinengine.journal.JournalRecord
import com.goblinengine.journal.JournalRules
import com.goblinengine.journal.JournalAudit
import org.json.JSONArray
import org.json.JSONObject

/** Reusable Android JSON codec. The consumer owns scope and locator schema.
 * Raw array methods preserve GoblinReader's v1 storage and conflict-ID encoding
 * on the same JSON implementation. New consumers may use a versioned envelope. */
class JournalJsonCodec<B>(
    private val encodeBoundary: (B) -> JSONObject,
    private val decodeBoundary: (JSONObject) -> B,
    validateBoundary: (B) -> Unit,
    validateSource: (String, String) -> Unit,
) {
    private val rules = JournalRules(validateBoundary, validateSource, ::encode)

    fun merge(local: List<JournalRecord<B>>, incoming: List<JournalRecord<B>>): List<JournalRecord<B>> =
        rules.merge(local, incoming)

    fun audit(rows: List<JournalRecord<B>>): JournalAudit = rules.auditBackup(rows)

    fun encode(rows: List<JournalRecord<B>>): String {
        require(rows.size <= JournalRules.MAX_ROWS && rows.distinctBy { it.id }.size == rows.size) { "Codex note limit reached" }
        val array = JSONArray()
        rows.forEach { row ->
            rules.validate(row)
            val b = row.boundary
            array.put(JSONObject().put("id", row.id).put("entityId", row.entityId).put("entityName", row.entityName)
                .put("kind", row.kind).put("text", row.text).put("wholeBookOnly", row.wholeBookOnly)
                .put("boundary", if (b == null) JSONObject.NULL else encodeBoundary(b))
                .put("sourceLocator", row.sourceLocator).put("excerpt", row.excerpt)
                .put("created", row.created).put("modified", row.modified).put("deleted", row.deleted)
                .apply { if (row.label.isNotBlank()) put("label", row.label); if (row.originId.isNotBlank()) put("originId", row.originId); if (row.targetId.isNotBlank()) put("targetId", row.targetId) })
        }
        return array.toString().also { require(it.toByteArray(Charsets.UTF_8).size <= JournalRules.MAX_BYTES) { "Codex note storage limit reached" } }
    }

    fun decode(raw: String): List<JournalRecord<B>> {
        require(raw.toByteArray(Charsets.UTF_8).size <= JournalRules.MAX_BYTES)
        val json = JSONArray(raw)
        require(json.length() <= JournalRules.MAX_ROWS)
        val rows = (0 until json.length()).map { i ->
            val j = json.getJSONObject(i)
            val b = j.optJSONObject("boundary")?.let(decodeBoundary)
            JournalRecord<B>(j.getString("id"), j.getString("entityId"), j.getString("entityName"),
                j.getString("kind"), j.getString("text"), b, j.getBoolean("wholeBookOnly"),
                j.optString("sourceLocator"), j.optString("excerpt"), j.getLong("created"), j.getLong("modified"),
                j.optBoolean("deleted"), j.optString("label"), j.optString("originId"), j.optString("targetId")).also { rules.validate(it) }
        }
        require(rows.distinctBy { it.id }.size == rows.size)
        return rows
    }


    fun mergeBackup(local: String, incoming: String): String {
        val old = decode(local)
        val next = decode(incoming)
        audit(old)
        audit(next)
        val merged = merge(old, next)
        audit(merged)
        return encode(merged)
    }

    /** Versioned portable envelope for new consumers. The caller still owns
     * journal identity and schema, and must validate those before merging. */
    fun encodeVersioned(journalId: String, rows: List<JournalRecord<B>>): String {
        require(journalId.isNotBlank() && journalId.length <= 256)
        return JSONObject().put("format", "goblin-journal").put("version", 1)
            .put("journalId", journalId).put("records", JSONArray(encode(rows))).toString()
            .also { require(it.toByteArray(Charsets.UTF_8).size <= JournalRules.MAX_BYTES + 4096) }
    }

    fun decodeVersioned(expectedJournalId: String, raw: String): List<JournalRecord<B>> {
        require(expectedJournalId.isNotBlank() && expectedJournalId.length <= 256)
        require(raw.toByteArray(Charsets.UTF_8).size <= JournalRules.MAX_BYTES + 4096)
        val root = JSONObject(raw)
        val version = root.get("version")
        require(root.getString("format") == "goblin-journal" && version is Number && version.toDouble() == 1.0)
        require(root.getString("journalId") == expectedJournalId) { "Different journal" }
        return decode(root.getJSONArray("records").toString())
    }
}
