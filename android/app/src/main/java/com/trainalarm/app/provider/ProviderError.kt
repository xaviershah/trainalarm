package com.trainalarm.app.provider

/**
 * How a [TrainDataProvider] call can fail. Identical on every provider and on
 * both platforms. Cancellation is NOT an error: CancellationException propagates unchanged.
 */
sealed class ProviderError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Transport failure: no connection, timeout, DNS, TLS, interrupted read. */
    class Network(message: String, cause: Throwable? = null) : ProviderError(message, cause)

    /** Non-2xx HTTP status. */
    class Http(val code: Int) : ProviderError("HTTP $code")

    /** HTTP 429. [retryAfterSeconds] is the whole-second `Retry-After` value, capped at 900; null when absent or unusable. */
    class RateLimited(val retryAfterSeconds: Long?) : ProviderError("HTTP 429")

    /** Body was not valid JSON, was empty on a 200, or a required field was missing. */
    class Malformed(val reason: String, cause: Throwable? = null) : ProviderError(reason, cause)

    /** A capability the provider deliberately lacks (e.g. free-text station search). */
    class NotImplemented(message: String) : ProviderError(message)
}

/** Reads a `Retry-After` header. Only the whole-seconds form counts; an HTTP-date or junk gives null. */
object RetryAfter {
    const val CAP_SECONDS = 900L

    /** [headers] has lowercase keys (see `HttpResult.headers`). */
    fun parse(headers: Map<String, String>): Long? = parse(headers["retry-after"])

    fun parse(value: String?): Long? {
        val text = value?.trim()
        if (text.isNullOrEmpty() || !text.all { it in '0'..'9' }) return null
        return text.toLongOrNull()?.coerceAtMost(CAP_SECONDS) ?: CAP_SECONDS   // too long for a Long: certainly over the cap
    }
}
