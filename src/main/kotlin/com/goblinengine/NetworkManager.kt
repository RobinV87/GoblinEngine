package com.goblinengine

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.SocketTimeoutException
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

data class HttpPolicy(
    val allowedHosts: Set<String>,
    val connectTimeoutMillis: Int = 8000,
    val readTimeoutMillis: Int = 12000,
    val maxResponseBytes: Int = 2 * 1024 * 1024,
    val maxRedirects: Int = 3
) {
    init {
        require(allowedHosts.isNotEmpty() && allowedHosts.all { it.matches(Regex("[a-z0-9][a-z0-9.-]*")) })
        require(connectTimeoutMillis in 1..60000 && readTimeoutMillis in 1..60000)
        require(maxResponseBytes in 1..32 * 1024 * 1024 && maxRedirects in 0..5)
    }
}

sealed interface HttpResult {
    data class Success(val body: ByteArray, val contentType: String?) : HttpResult
    data class Status(val code: Int, val retryAfter: String?) : HttpResult
    data class Failure(val kind: Kind) : HttpResult
    enum class Kind { OFFLINE, TIMEOUT, IO, UNTRUSTED_URL, REDIRECT_LIMIT, RESPONSE_TOO_LARGE }
}

internal fun trustedHttps(uri: URI, hosts: Set<String>): Boolean =
    uri.scheme.equals("https", true) && uri.host?.lowercase(Locale.ROOT) in hosts &&
        uri.userInfo == null && (uri.port == -1 || uri.port == 443) && uri.fragment == null

class NetworkManager(
    private val policy: HttpPolicy,
    private val userAgent: String,
    private val online: () -> Boolean = { true }
) {
    private val hosts = policy.allowedHosts.toSet()
    init { require(userAgent.isNotBlank() && userAgent.length <= 256 && userAgent.none { it.isISOControl() }) }

    /** Blocking GET; call from an IO worker. No credentials, cookies or automatic retries are added by this class. */
    fun get(url: String): HttpResult {
        var uri = try { URI(url) } catch (_: Exception) { return HttpResult.Failure(HttpResult.Kind.UNTRUSTED_URL) }
        if (!trustedHttps(uri, hosts)) return HttpResult.Failure(HttpResult.Kind.UNTRUSTED_URL)
        if (!online()) return HttpResult.Failure(HttpResult.Kind.OFFLINE)
        for (hop in 0..policy.maxRedirects) {
            if (!trustedHttps(uri, hosts)) return HttpResult.Failure(HttpResult.Kind.UNTRUSTED_URL)
            val connection = try { uri.toURL().openConnection() as HttpsURLConnection }
                catch (_: IOException) { return HttpResult.Failure(HttpResult.Kind.IO) }
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = policy.connectTimeoutMillis
                connection.readTimeout = policy.readTimeoutMillis
                connection.requestMethod = "GET"
                connection.useCaches = false
                connection.setRequestProperty("User-Agent", userAgent)
                val status = connection.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    if (hop == policy.maxRedirects) return HttpResult.Failure(HttpResult.Kind.REDIRECT_LIMIT)
                    val location = connection.getHeaderField("Location") ?: return HttpResult.Status(status, null)
                    uri = try { uri.resolve(location) } catch (_: IllegalArgumentException) {
                        return HttpResult.Failure(HttpResult.Kind.UNTRUSTED_URL)
                    }
                    continue
                }
                if (status !in 200..299) return HttpResult.Status(status, connection.getHeaderField("Retry-After")?.take(256))
                if (connection.contentLengthLong > policy.maxResponseBytes) return HttpResult.Failure(HttpResult.Kind.RESPONSE_TOO_LARGE)
                val body = connection.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n > policy.maxResponseBytes - out.size()) return HttpResult.Failure(HttpResult.Kind.RESPONSE_TOO_LARGE)
                        out.write(buffer, 0, n)
                    }
                    out.toByteArray()
                }
                return HttpResult.Success(body, connection.contentType)
            } catch (_: SocketTimeoutException) {
                return HttpResult.Failure(HttpResult.Kind.TIMEOUT)
            } catch (_: IOException) {
                return HttpResult.Failure(HttpResult.Kind.IO)
            } finally { connection.disconnect() }
        }
        return HttpResult.Failure(HttpResult.Kind.REDIRECT_LIMIT)
    }
}
