package com.trainalarm.app.planning

import com.trainalarm.app.model.Station
import java.time.Instant

/** When the rider wants to travel. [Now] is resolved by the planner's clock. */
sealed interface PlanWhen {
    data object Now : PlanWhen
    data class DepartAt(val at: Instant) : PlanWhen
    data class ArriveBy(val at: Instant) : PlanWhen
}

/** The question. [from] and [to] are directory stations (they carry the coordinates the planner needs). */
data class PlanQuery(val from: Station, val to: Station, val timing: PlanWhen)

enum class ChangeKind(val code: String) { WALK("walk"), TUBE("tube"), SAME_STATION("sameStation") }

sealed interface PlannedLeg {
    /** One train. Stations are CRS codes (names come from the directory); times are the scheduled times. */
    data class Train(
        val from: String, val to: String, val departure: Instant, val arrival: Instant,
        val operatorName: String, val headsign: String, val tripId: String
    ) : PlannedLeg

    /** All connector legs between two trains, collapsed into one row. */
    data class Change(val from: String, val to: String, val minutes: Int, val kind: ChangeKind) : PlannedLeg
}

/** One journey option: trains separated by change rows. Value type, no map or UI types. */
data class PlannedJourney(val legs: List<PlannedLeg>) {
    init { require(legs.any { it is PlannedLeg.Train }) { "a journey needs at least one train leg" } }

    val trainLegs: List<PlannedLeg.Train> get() = legs.filterIsInstance<PlannedLeg.Train>()
    val departure: Instant get() = trainLegs.first().departure
    val arrival: Instant get() = trainLegs.last().arrival
    val from: String get() = trainLegs.first().from
    val to: String get() = trainLegs.last().to
    val changes: Int get() = trainLegs.size - 1
    val durationMinutes: Int get() = ((arrival.epochSecond - departure.epochSecond) / 60).toInt()

    /** Distinct operator names in travel order. */
    val operators: List<String> get() = trainLegs.map { it.operatorName }.filter { it.isNotEmpty() }.distinct()

    /** First departure plus every trip id: the dedupe key for saving and the link from a tracked leg back to its plan. */
    val id: String get() = "${departure.epochSecond}-" + trainLegs.joinToString("+") { it.tripId }

    /** Index into [legs] of the next train leg after [index], or null. */
    fun nextTrainLegIndex(after: Int): Int? = legs.indices.firstOrNull { it > after && legs[it] is PlannedLeg.Train }

    /** The change row that sits immediately before the train at [legIndex], if any. */
    fun changeBefore(legIndex: Int): PlannedLeg.Change? = if (legIndex > 0) legs[legIndex - 1] as? PlannedLeg.Change else null
}

/** An opaque paging token: the server cursor with the query it belongs to. */
data class PageToken(val cursor: String, val query: PlanQuery)

data class PlanPage(val journeys: List<PlannedJourney>, val earlierToken: PageToken?, val laterToken: PageToken?, val skipped: Int)

/** The only thing UI and session code know about planning. When [page] is given the planner uses `page.query`. */
interface JourneyPlanner {
    suspend fun plan(query: PlanQuery, page: PageToken? = null): PlanPage
}

/** Planner constants (not literals in the UI). */
object PlanConfig {
    const val PAGE_SIZE = 5
    /** The date picker's upper limit, in days from today. The timetable ends about five months ahead. */
    const val MAX_DAYS_AHEAD = 140
    /** Walk caps sent as maxPreTransitTime and maxPostTransitTime (60 s is the floor the live probe found). */
    const val WALK_CAP_SECONDS = 60
}
