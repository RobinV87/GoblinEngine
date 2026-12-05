package com.goblinengine

data class ProviderRequest(val provider: String, val url: String, val cacheKey: String = url) {
    init { require(provider.length in 1..128 && url.length in 1..8192 && cacheKey.length in 1..8192) }
}
enum class MetadataOrigin { CACHE, NETWORK, STALE_CACHE }
sealed interface Decoded<out T> {
    data class Found<T>(val value: T) : Decoded<T>
    data object Empty : Decoded<Nothing>
    data object Invalid : Decoded<Nothing>
}
enum class ProviderIssue { EMPTY, INVALID, HTTP, TRANSPORT, BUSY }
data class ProviderAttempt(val provider: String, val issue: ProviderIssue, val status: Int? = null)
sealed interface LookupResult<out T> {
    data class Found<T>(val value: T, val provider: String, val origin: MetadataOrigin, val attempts: List<ProviderAttempt>) : LookupResult<T>
    data class Unavailable(val attempts: List<ProviderAttempt>) : LookupResult<Nothing>
    data object Interrupted : LookupResult<Nothing>
}

/** Public metadata only. Decoder owns domain semantics and must not throw for malformed input. */
class ProviderChain internal constructor(
    private val cache: MetadataCache,
    private val request: (ProviderRequest) -> ScheduledResult
) {
    constructor(cache: MetadataCache, scheduler: RequestScheduler, transports: Map<String, NetworkManager>) :
        this(cache, transportRequest(scheduler, transports.toMap()))

    fun <T> lookup(
        providers: List<ProviderRequest>,
        ttlMillis: Long,
        allowStale: Boolean = true,
        decode: (ProviderRequest, ByteArray, String?) -> Decoded<T>
    ): LookupResult<T> {
        require(providers.size in 1..16 && providers.map { it.provider }.distinct().size == providers.size)
        require(ttlMillis in 1..30L * 86400000)
        val attempts = mutableListOf<ProviderAttempt>()
        for (p in providers) {
            if (Thread.currentThread().isInterrupted) return LookupResult.Interrupted
            val hit = cache.get(p.provider, p.cacheKey) ?: continue
            val parsed = decode(p, hit.body, hit.contentType)
            if (parsed is Decoded.Found) return LookupResult.Found(parsed.value, p.provider, MetadataOrigin.CACHE, attempts.toList())
        }
        for (p in providers) {
            if (Thread.currentThread().isInterrupted) return LookupResult.Interrupted
            when (val scheduled = request(p)) {
                ScheduledResult.Interrupted -> return LookupResult.Interrupted
                ScheduledResult.Busy -> attempts.add(ProviderAttempt(p.provider, ProviderIssue.BUSY))
                is ScheduledResult.Completed -> when (val response = scheduled.result) {
                    is HttpResult.Success -> when (val parsed = decode(p, response.body.copyOf(), response.contentType)) {
                        is Decoded.Found -> {
                            cache.put(p.provider, p.cacheKey, response, ttlMillis)
                            return LookupResult.Found(parsed.value, p.provider, MetadataOrigin.NETWORK, attempts.toList())
                        }
                        Decoded.Empty -> attempts.add(ProviderAttempt(p.provider, ProviderIssue.EMPTY))
                        Decoded.Invalid -> attempts.add(ProviderAttempt(p.provider, ProviderIssue.INVALID))
                    }
                    is HttpResult.Status -> attempts.add(ProviderAttempt(p.provider, ProviderIssue.HTTP, response.code))
                    is HttpResult.Failure -> attempts.add(ProviderAttempt(p.provider, ProviderIssue.TRANSPORT))
                }
            }
        }
        if (allowStale) for (p in providers) {
            if (Thread.currentThread().isInterrupted) return LookupResult.Interrupted
            val hit = cache.get(p.provider, p.cacheKey, allowStale = true) ?: continue
            val parsed = decode(p, hit.body, hit.contentType)
            if (parsed is Decoded.Found) return LookupResult.Found(parsed.value, p.provider, if (hit.stale) MetadataOrigin.STALE_CACHE else MetadataOrigin.CACHE, attempts.toList())
        }
        return LookupResult.Unavailable(attempts.toList())
    }

    companion object {
        private fun transportRequest(scheduler: RequestScheduler, transports: Map<String, NetworkManager>): (ProviderRequest) -> ScheduledResult =
            { p -> scheduler.get(p.provider, p.url, requireNotNull(transports[p.provider]) { "Unknown transport" }) }
    }
}
