package com.goblinengine

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

data class ProviderSchedule(val minimumIntervalMillis: Long = 1000) {
    init { require(minimumIntervalMillis in 0..60000) }
}

sealed interface ScheduledResult {
    data class Completed(val result: HttpResult) : ScheduledResult
    data object Busy : ScheduledResult
    data object Interrupted : ScheduledResult
}

/** One instance per app process. Call from IO workers, not the UI thread. */
class RequestScheduler(
    providers: Map<String, ProviderSchedule>,
    parallelism: Int = 2,
    private val maxPending: Int = 32
) {
    private class Lane(val policy: ProviderSchedule) {
        val permit = Semaphore(1, true)
        var lastFinished: Long? = null
    }
    private data class Key(val provider: String, val url: String)
    private val lanes = providers.mapValues { Lane(it.value) }
    private val global = Semaphore(parallelism.also { require(it in 1..8) }, true)
    private val lock = Any()
    private val pending = mutableMapOf<Key, CompletableFuture<HttpResult>>()
    init {
        require(lanes.isNotEmpty() && lanes.size <= 64 && lanes.keys.all { it.isNotBlank() })
        require(maxPending in 1..256)
    }

    /** Provider identifies one fixed transport policy. Same provider and exact URL share an in-flight result. */
    fun get(provider: String, url: String, transport: NetworkManager): ScheduledResult =
        execute(provider, url) { transport.get(url) }

    internal fun execute(provider: String, url: String, request: () -> HttpResult): ScheduledResult {
        val lane = requireNotNull(lanes[provider]) { "Unknown provider" }
        require(url.length in 1..8192)
        val key = Key(provider, url)
        var owner = false
        val future = synchronized(lock) {
            pending[key] ?: run {
                if (pending.size >= maxPending) return ScheduledResult.Busy
                owner = true
                CompletableFuture<HttpResult>().also { pending[key] = it }
            }
        }
        try {
            if (owner) {
                try {
                    lane.permit.acquire()
                    try {
                        lane.lastFinished?.let {
                            val remaining = TimeUnit.MILLISECONDS.toNanos(lane.policy.minimumIntervalMillis) - (System.nanoTime() - it)
                            if (remaining > 0) TimeUnit.NANOSECONDS.sleep(remaining)
                        }
                        global.acquire()
                        try {
                            future.complete(request())
                        } finally {
                            lane.lastFinished = System.nanoTime()
                            global.release()
                        }
                    } finally { lane.permit.release() }
                } catch (e: Throwable) {
                    future.completeExceptionally(e)
                    throw e
                } finally {
                    synchronized(lock) { pending.remove(key) }
                }
            }
            val result = future.get()
            return ScheduledResult.Completed(if (result is HttpResult.Success) result.copy(body = result.body.copyOf()) else result)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return ScheduledResult.Interrupted
        } catch (e: java.util.concurrent.ExecutionException) {
            if (e.cause is InterruptedException) return ScheduledResult.Interrupted
            throw IllegalStateException("Shared request failed", e.cause)
        }
    }
}
