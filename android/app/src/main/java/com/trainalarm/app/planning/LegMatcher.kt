package com.trainalarm.app.planning

import com.trainalarm.app.model.Service
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import com.trainalarm.app.provider.TrainDataProvider
import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlinx.coroutines.CancellationException

sealed class LegMatch {
    data class Matched(val service: Service) : LegMatch()
    data object NotToday : LegMatch()
    data object NotFound : LegMatch()
}

/** Finds the real RTT service for a planned train. Mirrors `LegMatcher.swift`; one instance per session. */
class LegMatcher(
    private val provider: TrainDataProvider,
    private val directory: StationDirectory,
    private val now: () -> Instant = { Instant.now() }
) {
    /** Set once the UID route has answered 404: the planner's ids are not RTT's, so stop spending a call on it. */
    var uidRouteDisabled: Boolean = false
        private set

    suspend fun match(leg: PlannedLeg.Train, maxCandidates: Int = CANDIDATE_CAP): LegMatch {
        val current = now()
        if (!LondonTime.sameDay(leg.departure, current)) return LegMatch.NotToday
        if (current.isAfter(leg.departure.plusSeconds(TOLERANCE_SECONDS))) return LegMatch.NotFound      // already left
        val from = directory.station(leg.from) ?: return LegMatch.NotFound
        val to = directory.station(leg.to) ?: return LegMatch.NotFound

        if (!uidRouteDisabled) {
            serviceId(leg.tripId)?.let { id -> verified(id, leg, isUidRoute = true)?.let { return LegMatch.Matched(it) } }
        }

        val timeFrom = maxOf(current, leg.departure.minusSeconds(LOOK_BACK_SECONDS))
        val rows = try {
            provider.departureBoard(from, timeFrom, to)
        } catch (e: Exception) {
            if (mustPropagate(e)) throw e
            return LegMatch.NotFound
        }
        val candidates = rows.mapNotNull { row ->
            val departure = row.journey.stops.firstOrNull { it.station.id == leg.from }?.scheduledDeparture ?: return@mapNotNull null
            val delta = abs(Duration.between(leg.departure, departure).seconds)
            if (delta <= TOLERANCE_SECONDS) row to delta else null
        }.sortedBy { it.second }.take(maxCandidates)
        for ((row, _) in candidates) verified(row.id, leg, isUidRoute = false)?.let { return LegMatch.Matched(it) }
        return LegMatch.NotFound
    }

    /** One `serviceDetails` call; the service only counts when it leaves `from` and reaches `to` on the plan's times. */
    private suspend fun verified(id: String, leg: PlannedLeg.Train, isUidRoute: Boolean): Service? {
        val service = try {
            provider.serviceDetails(id, LondonTime.dayOf(leg.departure))
        } catch (e: Exception) {
            if (mustPropagate(e)) throw e
            if (isUidRoute && e is ProviderError.Http && e.code == 404) uidRouteDisabled = true
            return null
        }
        val stops = service.journey.stops
        val fromIndex = stops.indexOfFirst { it.station.id == leg.from }
        val toIndex = stops.indexOfFirst { it.station.id == leg.to }
        if (fromIndex < 0 || toIndex <= fromIndex) return null
        val dep = stops[fromIndex].scheduledDeparture ?: return null
        val arr = stops[toIndex].scheduledArrival ?: return null
        return service.takeIf {
            abs(Duration.between(leg.departure, dep).seconds) <= TOLERANCE_SECONDS &&
                abs(Duration.between(leg.arrival, arr).seconds) <= TOLERANCE_SECONDS
        }
    }

    companion object {
        const val TOLERANCE_SECONDS = 60L
        const val LOOK_BACK_SECONDS = 120L
        const val CANDIDATE_CAP = 3

        /** `20261223_07:25_gb-national-rail_W76844_1` becomes `W76844:2026-12-23`. */
        fun serviceId(tripId: String): String? {
            val parts = tripId.split("_")
            if (parts.size < 4 || parts[0].length != 8 || !parts[0].all { it.isDigit() } || parts[3].isEmpty()) return null
            val d = parts[0]
            return "${parts[3]}:${d.substring(0, 4)}-${d.substring(4, 6)}-${d.substring(6, 8)}"
        }

        /** Rate limiting and cancellation must reach the caller; every other failure just means "not this route". */
        fun mustPropagate(e: Throwable): Boolean =
            e is CancellationException || e is ProviderError.RateLimited || (e is ProviderError.Http && e.code == 429)
    }
}
