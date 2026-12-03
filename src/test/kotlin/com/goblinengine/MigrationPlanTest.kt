package com.goblinengine

import org.junit.Assert.*
import org.junit.Test

class MigrationPlanTest {
    @Test fun resolvesCompleteRoute() {
        val plan = MigrationPlan(listOf(MigrationStep<MutableList<Int>>(2,3) { it.add(3) },
            MigrationStep<MutableList<Int>>(1,2) { it.add(2) }))
        val result = mutableListOf<Int>()
        plan.route(1,3).forEach { it.apply(result) }
        assertEquals(listOf(2,3),result)
        assertTrue(plan.route(2,2).isEmpty())
    }
    @Test fun rejectsGapsDuplicatesAndDowngrades() {
        val step = MigrationStep<Unit>(1,2) {}
        val plan = MigrationPlan(listOf(step))
        assertThrows(IllegalArgumentException::class.java) { plan.route(1,3) }
        assertThrows(IllegalArgumentException::class.java) { plan.route(2,1) }
        assertThrows(IllegalArgumentException::class.java) { MigrationPlan(listOf(step,step)) }
        assertThrows(IllegalArgumentException::class.java) { MigrationStep<Unit>(1,3) {} }
    }
}
