package com.goblinengine

import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Retry only idempotent GET operations. Attempts include the initial request. */
data class RetryPolicy(
    val maxAttempts: Int = 2,
    val initialDelayMillis: Long = 1000,
    val maxDelayMillis: Long = 8000,
    val defaultCooldownMillis: Long = 60000
) {
    init {
        require(maxAttempts in 1..4)
        require(initialDelayMillis in 1..60000 && maxDelayMillis in initialDelayMillis..60000)
        require(defaultCooldownMillis in 1000..86400000)
    }

    fun delayMillis(result: HttpResult, attempt: Int): Long? {
        require(attempt in 1..maxAttempts)
        if (attempt == maxAttempts) return null
        val transient = when (result) {
            is HttpResult.Status -> result.code in setOf(500, 502, 504)
            is HttpResult.Failure -> result.kind in setOf(HttpResult.Kind.TIMEOUT, HttpResult.Kind.IO)
            else -> false
        }
        return if (transient) (initialDelayMillis * (1L shl (attempt - 1))).coerceAtMost(maxDelayMillis) else null
    }

    fun cooldownMillis(status: HttpResult.Status, now: Instant = Instant.now()): Long {
        val raw = status.retryAfter?.trim() ?: return defaultCooldownMillis
        if (raw.matches(Regex("[0-9]+"))) {
            val seconds = raw.toLongOrNull() ?: return 86400000
            return seconds.coerceAtMost(86400) * 1000
        }
        return try {
            val target = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
            java.time.Duration.between(now, target).toMillis().coerceIn(0, 86400000)
        } catch (_: RuntimeException) { defaultCooldownMillis }
    }
}
