package com.trainalarm.app.tracking

import java.time.Duration
import java.time.Instant
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Pure rules for how long the tracker waits between polls. Durations are seconds. */
object PollCadence {
    const val MAX_BACKOFF = 600.0

    /**
     * Wait before the next poll, from the time left until the alarm fires: more than 60 min gives
     * 180 s, 20 to 60 min (both ends inclusive) gives 90 s, under 20 min (or no/past fire time)
     * gives [base].
     */
    fun interval(base: Double, fireAt: Instant?, now: Instant): Double {
        if (fireAt == null) return base
        val remaining = Duration.between(now, fireAt).toMillis() / 1000.0
        return when {
            remaining > 3600.0 -> 180.0
            remaining >= 1200.0 -> 90.0
            else -> base
        }
    }

    /**
     * Wait after the [consecutive]-th rate-limited poll in a row (1 for the first): the larger of
     * the server's `Retry-After` and a backoff that starts at [interval], doubles per 429 and caps at 600 s.
     */
    fun rateLimitedWait(interval: Double, consecutive: Int, retryAfter: Double?): Double {
        val backoff = min(MAX_BACKOFF, interval * 2.0.pow(max(0, consecutive - 1)))
        return max(retryAfter ?: 0.0, backoff)
    }
}
