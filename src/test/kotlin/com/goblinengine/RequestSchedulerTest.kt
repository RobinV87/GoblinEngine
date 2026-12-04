package com.goblinengine

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RequestSchedulerTest {
    @Test fun sequentialRequestsAreSpaced() {
        val scheduler = RequestScheduler(mapOf("books" to ProviderSchedule(30)))
        val result = HttpResult.Status(200, null)
        scheduler.execute("books", "a") { result }
        val start = System.nanoTime()
        assertEquals(ScheduledResult.Completed(result), scheduler.execute("books", "b") { result })
        assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(20))
    }
    @Test fun pendingCapacityAndCleanup() {
        val scheduler = RequestScheduler(mapOf("books" to ProviderSchedule(0)), maxPending = 1)
        val pool = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val first = pool.submit<ScheduledResult> {
                scheduler.execute("books", "a") {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    HttpResult.Status(200, null)
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertEquals(ScheduledResult.Busy, scheduler.execute("books", "b") { error("must not execute") })
            release.countDown()
            assertEquals(ScheduledResult.Completed(HttpResult.Status(200, null)), first.get(5, TimeUnit.SECONDS))
            assertEquals(ScheduledResult.Completed(HttpResult.Status(404, null)), scheduler.execute("books", "b") { HttpResult.Status(404, null) })
        } finally { release.countDown(); pool.shutdownNow() }
    }
    @Test fun completedRequestsAreNotCached() {
        val scheduler = RequestScheduler(mapOf("books" to ProviderSchedule(0)))
        val count = AtomicInteger()
        repeat(2) { scheduler.execute("books", "a") { count.incrementAndGet(); HttpResult.Status(200, null) } }
        assertEquals(2, count.get())
    }
}
