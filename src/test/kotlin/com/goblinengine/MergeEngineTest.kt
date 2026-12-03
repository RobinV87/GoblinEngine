package com.goblinengine

import org.junit.Assert.*
import org.junit.Test

class MergeEngineTest {
    data class Record(val id: String, val value: String)
    private val adapter = object : MergeAdapter<Record> {
        override fun identity(record: Record) = record.id
        override fun equivalent(local: Record, incoming: Record) = local == incoming
    }

    @Test fun plansOverlapWithoutDeletingLocalRecords() {
        val a = Record("a", "local only")
        val b = Record("b", "same")
        val c = Record("c", "old")
        val updated = Record("c", "new")
        val d = Record("d", "incoming only")
        val plan = MergeEngine.plan(listOf(a,b,c), listOf(b,updated,d), adapter)
        assertEquals(MergeSummary(3,3,1,1,1), plan.summary)
        assertEquals(listOf(MergeConflict("c",c,updated)), plan.conflicts)
        assertEquals(listOf(a,b,c,d), plan.resolve(mapOf("c" to MergeChoice.KEEP_LOCAL)))
        assertEquals(listOf(a,b,updated,d), plan.resolveAll(MergeChoice.USE_INCOMING))
    }

    @Test fun requiresExactDecisions() {
        val plan = MergeEngine.plan(listOf(Record("a","old")), listOf(Record("a","new")), adapter)
        assertThrows(IllegalArgumentException::class.java) { plan.resolve(emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) {
            plan.resolve(mapOf("a" to MergeChoice.KEEP_LOCAL, "extra" to MergeChoice.USE_INCOMING))
        }
    }

    @Test fun rejectsDuplicateAndInvalidIdentitiesAndLimits() {
        val a = Record("a","one")
        val b = Record("b","two")
        assertThrows(IllegalArgumentException::class.java) { MergeEngine.plan(listOf(a,a), emptyList(), adapter) }
        assertThrows(IllegalArgumentException::class.java) { MergeEngine.plan(emptyList(), listOf(a,a), adapter) }
        assertThrows(IllegalArgumentException::class.java) { MergeEngine.plan(listOf(Record(" ","x")), emptyList(), adapter) }
        assertThrows(IllegalArgumentException::class.java) { MergeEngine.plan(listOf(a,b), emptyList(), adapter, 1) }
    }

    @Test fun handlesLargeOverlapAndRepeatImport() {
        val local = (1..600).map { Record(it.toString(),"same") }
        val incoming = (101..900).map { Record(it.toString(),"same") }
        val plan = MergeEngine.plan(local,incoming,adapter)
        assertEquals(MergeSummary(600,800,300,500,0), plan.summary)
        val merged = plan.resolve(emptyMap())
        assertEquals(900, merged.size)
        val repeated = MergeEngine.plan(merged,incoming,adapter)
        assertEquals(MergeSummary(900,800,0,800,0), repeated.summary)
        assertEquals(merged,repeated.resolve(emptyMap()))
    }

    @Test fun emptyImportPreservesAllRecords() {
        val local = listOf(Record("a","one"))
        assertEquals(local, MergeEngine.plan(local,emptyList(),adapter).resolve(emptyMap()))
    }
}
