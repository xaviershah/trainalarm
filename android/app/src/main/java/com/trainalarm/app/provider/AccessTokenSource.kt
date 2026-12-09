package com.trainalarm.app.provider

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/** Supplies the bearer token for RTT data calls (spec §4.1). */
interface AccessTokenSource {
    suspend fun token(): String
    /** Drops the cached token if it is [rejected]. Returns true when asking again could give a different token. */
    suspend fun invalidate(rejected: String): Boolean
}

/** A fixed token: used by tests and by anything that already holds a long-life access token. */
class StaticAccessToken(private val value: String) : AccessTokenSource {
    override suspend fun token(): String = value
    override suspend fun invalidate(rejected: String): Boolean = false
}

/**
 * Exchanges the long-life refresh token for a ~20 minute access token (V1). Debug builds on the developer's
 * own devices only: RTT forbids a token in a distributed app.
 */
class RttAccessTokenSource(
    private val refreshToken: String,
    private val transport: HttpTransport = HttpUrlConnectionTransport(),
    private val now: () -> Instant = { Instant.now() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onEvent: ((String) -> Unit)? = null
): AccessTokenSource {
    private val lock = Mutex()
    private var cached: Pair<String, Instant>? = null
    private var inFlight: Deferred<String>? = null

    override suspend fun token(): String {
        val pending = lock.withLock {
            cached?.let { (value, expires) -> if (Duration.between(now(), expires) > REFRESH_MARGIN) return value }
            // Independent of the caller's job: cancelling one caller must not cancel the exchange for the others.
            inFlight ?: scope.async { exchange() }.also { inFlight = it }
        }
        return pending.await()   // throws CancellationException for a cancelled caller, without cancelling `pending`
    }

    override suspend fun invalidate(rejected: String): Boolean {
        lock.withLock { if (cached?.first == rejected) cached = null }
        return true
    }

    private suspend fun exchange(): String {
        try {
            val result = try {
                transport.get(
                    "https://data.rtt.io/api/get_access_token",
                    mapOf("Authorization" to "Bearer $refreshToken", "Accept" to "application/json")
                )
            } catch (e: IOException) {
                throw ProviderError.Network(e.message ?: "I/O failure", e)
            }
            if (result.status == 429) throw ProviderError.RateLimited(RetryAfter.parse(result.headers))
            if (result.status !in 200..299) throw ProviderError.Http(result.status)
            val json = try { JSONObject(result.body) } catch (e: JSONException) {
                throw ProviderError.Malformed("access-token response was not JSON", e)
            }
            val value = json.optStringOrNull("token")?.takeIf { it.isNotEmpty() }
                ?: throw ProviderError.Malformed("access-token response had no token")
            val current = now()
            val validUntil = json.optStringOrNull("validUntil")?.let { parseOffsetTime(it) }
            val expires = minOf(validUntil ?: current.plus(FALLBACK_AGE), current.plus(MAX_AGE))
            lock.withLock { cached = value to expires }
            onEvent?.invoke("token exchange ok")
            return value
        } catch (e: ProviderError) {
            onEvent?.invoke("token exchange failed kind=${failureKind(e)}")
            throw e   // a CancellationException is not a ProviderError: it passes through and is not reported
        } finally {
            // Must run even if the scope is cancelled, or a stale in-flight entry would fail every later caller.
            withContext(NonCancellable) { lock.withLock { inFlight = null } }
        }
    }

    private fun failureKind(e: ProviderError): String = when (e) {
        is ProviderError.Network -> "network"
        is ProviderError.Http -> "http(${e.code})"
        is ProviderError.RateLimited -> "http(429)"
        is ProviderError.Malformed -> "malformed"
        is ProviderError.NotImplemented -> "notImplemented"
    }

    /** `validUntil` carries an offset (V1). */
    private fun parseOffsetTime(text: String): Instant? =
        try { OffsetDateTime.parse(text).toInstant() } catch (e: DateTimeParseException) { null }

    private companion object {
        val MAX_AGE: Duration = Duration.ofMinutes(19)
        val FALLBACK_AGE: Duration = Duration.ofMinutes(15)
        val REFRESH_MARGIN: Duration = Duration.ofSeconds(60)
    }
}
