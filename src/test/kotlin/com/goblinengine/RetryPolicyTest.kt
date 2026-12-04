package com.goblinengine

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class RetryPolicyTest {
    @Test fun retryClassification() {
        val p = RetryPolicy()
        assertEquals(1000L, p.delayMillis(HttpResult.Status(502, null), 1))
        assertNull(p.delayMillis(HttpResult.Status(502, null), 2))
        assertNull(p.delayMillis(HttpResult.Status(404, null), 1))
        assertNull(p.delayMillis(HttpResult.Status(429, "120"), 1))
        assertNull(p.delayMillis(HttpResult.Failure(HttpResult.Kind.OFFLINE), 1))
    }
    @Test fun retryAfterFormats() {
        val p = RetryPolicy()
        assertEquals(120000L, p.cooldownMillis(HttpResult.Status(429, "120")))
        assertEquals(60000L, p.cooldownMillis(HttpResult.Status(429, "bad")))
        assertEquals(86400000L, p.cooldownMillis(HttpResult.Status(429, "999999999999999999999")))
        assertEquals(60000L, p.cooldownMillis(HttpResult.Status(503, "Wed, 21 Oct 2015 07:28:00 GMT"), Instant.parse("2015-10-21T07:27:00Z")))
    }
    @Test fun cooldownAppliesToDifferentUrls() {
        val scheduler = RequestScheduler(mapOf("books" to ProviderSchedule(0)))
        val count = AtomicInteger()
        scheduler.execute("books", "a") { count.incrementAndGet(); HttpResult.Status(429, "120") }
        val next = scheduler.execute("books", "b") { count.incrementAndGet(); HttpResult.Status(200, null) }
        assertEquals(1, count.get())
        assertEquals(429, ((next as ScheduledResult.Completed).result as HttpResult.Status).code)
    }
    @Test fun temporaryFailureRetriesOnce() {
        val scheduler = RequestScheduler(mapOf("books" to ProviderSchedule(0)), retryPolicy = RetryPolicy(initialDelayMillis = 1))
        val count = AtomicInteger()
        val result = scheduler.execute("books", "a") {
            if (count.incrementAndGet() == 1) HttpResult.Status(502, null) else HttpResult.Status(200, null)
        }
        assertEquals(2, count.get())
        assertEquals(ScheduledResult.Completed(HttpResult.Status(200, null)), result)
    }
}
