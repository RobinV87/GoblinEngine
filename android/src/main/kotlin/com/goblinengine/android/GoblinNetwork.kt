package com.goblinengine.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.goblinengine.*
import java.io.File

enum class ConnectivityState { OFFLINE, UNVALIDATED, VALIDATED, UNKNOWN }

data class AndroidProvider(
    val http: HttpPolicy,
    val schedule: ProviderSchedule = ProviderSchedule()
)

/** Keep one instance per application process. Lookup and cache clearing are blocking IO operations. */
class GoblinNetwork(
    context: Context,
    providers: Map<String, AndroidProvider>,
    userAgent: String,
    parallelism: Int = 2,
    retryPolicy: RetryPolicy = RetryPolicy()
) {
    private val app = context.applicationContext
    private val configs = providers.toMap()
    private val cache = MetadataCache(File(app.cacheDir.canonicalFile, "goblin-metadata").toPath())
    private val scheduler = RequestScheduler(configs.mapValues { it.value.schedule }, parallelism, retryPolicy = retryPolicy)
    private val chain = ProviderChain(cache, scheduler, configs.mapValues {
        NetworkManager(it.value.http, userAgent) { connectivity() != ConnectivityState.OFFLINE }
    })

    fun connectivity(): ConnectivityState = try {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        if (manager == null) ConnectivityState.UNKNOWN else {
            val network = manager.activeNetwork
            val caps = network?.let { manager.getNetworkCapabilities(it) }
            when {
                network == null -> ConnectivityState.OFFLINE
                caps == null -> ConnectivityState.UNKNOWN
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> ConnectivityState.OFFLINE
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> ConnectivityState.VALIDATED
                else -> ConnectivityState.UNVALIDATED
            }
        }
    } catch (_: SecurityException) { ConnectivityState.UNKNOWN }

    fun <T> lookup(
        requests: List<ProviderRequest>,
        ttlMillis: Long = 86400000L,
        allowStale: Boolean = true,
        decode: (ProviderRequest, ByteArray, String?) -> Decoded<T>
    ): LookupResult<T> {
        require(requests.all { it.provider in configs })
        return chain.lookup(requests, ttlMillis, allowStale, decode)
    }

    fun clearMetadataCache() = cache.clear()
}
