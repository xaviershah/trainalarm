package com.trainalarm.app.fieldlog

import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.RttResponseInfo
import com.trainalarm.app.tracking.EtaSource
import com.trainalarm.app.tracking.FailureKind
import com.trainalarm.app.tracking.LocationFix
import com.trainalarm.app.tracking.TrackerEvent
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Pure builders for field-log lines. No token, no URL query and no position ever goes into a line (spec §4.5). */
object FieldLogFormat {
    fun iso(instant: Instant?): String = instant?.truncatedTo(ChronoUnit.SECONDS)?.toString() ?: "-"

    /** Whole minutes late (negative means early): "7m", or "-" when either time is unknown. */
    fun delay(eta: Instant?, scheduled: Instant?): String =
        if (eta == null || scheduled == null) "-" else "${Math.round(Duration.between(scheduled, eta).seconds / 60.0)}m"

    fun http(info: RttResponseInfo): String {
        fun header(name: String) = info.headers[name] ?: "-"
        return "http path=${info.path} status=${info.status} rl-min=${header("x-ratelimit-remaining-minute")}" +
            " rl-hour=${header("x-ratelimit-remaining-hour")} rl-day=${header("x-ratelimit-remaining-day")}" +
            " rl-week=${header("x-ratelimit-remaining-week")} retry-after=${header("retry-after")}"
    }

    fun failure(kind: FailureKind): String = when (kind) {
        FailureKind.Network -> "network"
        is FailureKind.Http -> "http(${kind.code})"
        FailureKind.Malformed -> "malformed"
        FailureKind.Other -> "other"
    }

    fun providerError(error: Throwable): String = when (error) {
        is ProviderError.Network -> "network"
        is ProviderError.Http -> "http(${error.code})"
        is ProviderError.RateLimited -> "http(429)"
        is ProviderError.Malformed -> "malformed"
        is ProviderError.NotImplemented -> "notImplemented"
        else -> "other"
    }

    fun event(event: TrackerEvent): String = when (event) {
        is TrackerEvent.EtaChanged -> "event etaChanged old=${iso(event.oldEta)} new=${iso(event.newEta)} fireAt=${iso(event.fireAt)}"
        is TrackerEvent.DestinationLost -> "event destinationLost at=${iso(event.at)}"
        is TrackerEvent.ServiceCancelled -> "event serviceCancelled at=${iso(event.at)}"
        is TrackerEvent.DestinationRestored -> "event destinationRestored newEta=${iso(event.newEta)}"
        is TrackerEvent.FeedLost -> "event feedLost lastGood=${iso(event.lastGoodAt)} kind=${failure(event.kind)}"
        is TrackerEvent.EtaEstimated -> {
            val name = if (event.source == EtaSource.GPS_PACE) "gpsPace" else "lastKnownTrajectory"
            "event etaEstimated eta=${iso(event.eta)} source=$name staleness=${event.staleness.toInt()}s rescheduled=${event.rescheduled}"
        }
        is TrackerEvent.FeedRecovered ->
            "event feedRecovered outage=${event.outage.toInt()}s freshEta=${iso(event.freshEta)} delta=${event.deltaFromFallback?.let { "${it.toInt()}s" } ?: "-"}"
        is TrackerEvent.AlarmSchedulingFailed -> "event alarmSchedulingFailed fireAt=${iso(event.fireAt)} message=${event.message}"
        is TrackerEvent.Arrived -> "event arrived at=${iso(event.at)}"
    }

    /** Accuracy and age only: the position itself is never logged. */
    fun fix(fix: LocationFix?, now: Instant, maxAccuracy: Double, maxAgeSeconds: Double): String {
        if (fix == null) return "fix none"
        val age = Duration.between(fix.timestamp, now).seconds
        // A platform invalid fix can carry infinity or NaN: say so rather than print a misleading number.
        if (!fix.accuracy.isFinite()) return "fix accuracy=invalid age=${age}s usable=false"
        val usable = fix.accuracy <= maxAccuracy && age <= maxAgeSeconds
        return "fix accuracy=${fix.accuracy.toInt()}m age=${age}s usable=$usable"
    }

    private val redactions = listOf(
        Regex("""Bearer\s+\S+""", RegexOption.IGNORE_CASE) to "Bearer [token]",
        Regex("""eyJ[A-Za-z0-9_-]{5,}(\.[A-Za-z0-9_-]+){0,2}""") to "[token]",
        Regex("""\?\S*""") to "[query]"
    )

    /** Defence in depth: removes anything that looks like a token, a bearer header or a URL query, and any line break. */
    fun sanitize(text: String): String =
        redactions.fold(text.replace("\r", " ").replace("\n", " ")) { acc, (regex, replacement) -> regex.replace(acc, replacement) }
}
