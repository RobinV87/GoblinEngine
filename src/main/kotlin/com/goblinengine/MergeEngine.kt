package com.goblinengine

/** Stable app-defined identity; equality must compare all meaningful record fields. */
interface MergeAdapter<T : Any> {
    fun identity(record: T): String
    fun equivalent(local: T, incoming: T): Boolean
}

enum class MergeChoice { KEEP_LOCAL, USE_INCOMING }
data class MergeConflict<T : Any>(val identity: String, val local: T, val incoming: T)
data class MergeSummary(val localCount: Int, val incomingCount: Int, val additions: Int,
                        val identical: Int, val conflicts: Int)

/** Pure in-memory plan. Records must be immutable snapshots supplied by the app. */
class MergePlan<T : Any> internal constructor(
    private val local: Map<String, T>,
    private val additions: Map<String, T>,
    conflicts: List<MergeConflict<T>>,
    val summary: MergeSummary
) {
    val conflicts: List<MergeConflict<T>> = java.util.Collections.unmodifiableList(ArrayList(conflicts))

    /** Require an explicit decision for every conflict; never delete local-only records. */
    fun resolve(decisions: Map<String, MergeChoice>): List<T> {
        require(decisions.keys == conflicts.map { it.identity }.toSet()) {
            "Exactly one decision per conflict is required"
        }
        val result = LinkedHashMap(local)
        for (conflict in conflicts) {
            if (decisions.getValue(conflict.identity) == MergeChoice.USE_INCOMING) {
                result[conflict.identity] = conflict.incoming
            }
        }
        result.putAll(additions)
        return java.util.Collections.unmodifiableList(ArrayList(result.values))
    }

    /** Explicit bulk policy, not an implicit default. */
    fun resolveAll(choice: MergeChoice): List<T> =
        resolve(conflicts.associate { it.identity to choice })
}

object MergeEngine {
    fun <T : Any> plan(local: Iterable<T>, incoming: Iterable<T>, adapter: MergeAdapter<T>,
                       maxRecordsPerSide: Int = 100_000): MergePlan<T> {
        require(maxRecordsPerSide > 0)
        fun index(records: Iterable<T>): LinkedHashMap<String, T> {
            val result = linkedMapOf<String, T>()
            for (record in records) {
                require(result.size < maxRecordsPerSide) { "Record limit exceeded" }
                val id = adapter.identity(record)
                require(id.isNotBlank() && id.length <= 1024) { "Invalid record identity" }
                require(!result.containsKey(id)) { "Duplicate record identity" }
                result[id] = record
            }
            return result
        }
        val existing = index(local)
        val imported = index(incoming)
        val additions = linkedMapOf<String, T>()
        val conflicts = mutableListOf<MergeConflict<T>>()
        var identical = 0
        for ((id, record) in imported) {
            val previous = existing[id]
            when {
                previous == null -> additions[id] = record
                adapter.equivalent(previous, record) -> identical++
                else -> conflicts.add(MergeConflict(id, previous, record))
            }
        }
        return MergePlan(existing, additions, conflicts,
            MergeSummary(existing.size, imported.size, additions.size, identical, conflicts.size))
    }
}
