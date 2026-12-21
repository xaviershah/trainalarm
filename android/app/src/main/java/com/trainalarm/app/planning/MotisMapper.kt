package com.trainalarm.app.planning

import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import java.time.Instant
import java.time.format.DateTimeParseException
import org.json.JSONObject

/** Pure JSON to model mapping for a MOTIS 2 `/plan` response. Mirrors `MotisMapper.swift`. */
object MotisMapper {
    /** A SUBWAY leg has no `stopCode`, so these are classified before the stopCode rule. */
    private val connectorModes = setOf("WALK", "BIKE", "CAR", "SUBWAY", "TRAM", "BUS", "FERRY")
    /** Seen in the fixtures: LONG_DISTANCE, REGIONAL_RAIL. Any mode in neither set skips the itinerary. */
    private val railModes = setOf("RAIL", "HIGHSPEED_RAIL", "LONG_DISTANCE", "NIGHT_RAIL", "REGIONAL_FAST_RAIL", "REGIONAL_RAIL", "SUBURBAN")

    fun page(json: JSONObject, query: PlanQuery, directory: StationDirectory): PlanPage {
        val itineraries = json.optJSONArray("itineraries") ?: throw ProviderError.Malformed("plan response had no itineraries array")
        val journeys = ArrayList<PlannedJourney>()
        var skipped = 0
        for (i in 0 until itineraries.length()) {
            val journey = itineraries.optJSONObject(i)?.let { journey(it, query, directory) }
            if (journey == null) skipped += 1 else journeys += journey
        }
        fun token(key: String): PageToken? = text(json, key)?.let { PageToken(it, query) }
        return PlanPage(journeys, token("previousPageCursor"), token("nextPageCursor"), skipped)
    }

    /** null means "skip and count": unknown mode, a train leg without stopCode, CRS, times or trip id, wrong ends,
     *  or a connection that leaves before the previous train arrived. */
    fun journey(itinerary: JSONObject, query: PlanQuery, directory: StationDirectory): PlannedJourney? {
        val legs = itinerary.optJSONArray("legs") ?: return null
        val trains = ArrayList<PlannedLeg.Train>()
        val connectors = ArrayList<MutableList<String>>().apply { add(mutableListOf()) }   // connectors[i] = before trains[i]
        for (i in 0 until legs.length()) {
            val leg = legs.optJSONObject(i) ?: return null
            val mode = text(leg, "mode") ?: return null
            if (mode in connectorModes) { connectors.last().add(mode); continue }
            if (mode !in railModes) return null
            val from = stopCode(leg, "from") ?: return null
            val to = stopCode(leg, "to") ?: return null
            if (directory.station(from) == null || directory.station(to) == null) return null
            val start = instant(text(leg, "scheduledStartTime") ?: text(leg, "startTime")) ?: return null
            val end = instant(text(leg, "scheduledEndTime") ?: text(leg, "endTime")) ?: return null
            val tripId = text(leg, "tripId") ?: return null
            trains += PlannedLeg.Train(from, to, start, end, text(leg, "agencyName") ?: "", text(leg, "headsign") ?: "", tripId)
            connectors.add(mutableListOf())
        }
        val first = trains.firstOrNull() ?: return null
        if (first.from != query.from.id || trains.last().to != query.to.id) return null
        val out = ArrayList<PlannedLeg>()
        for ((i, train) in trains.withIndex()) {
            if (i > 0) {
                val previous = trains[i - 1]
                val minutes = ((train.departure.epochSecond - previous.arrival.epochSecond) / 60).toInt()
                if (minutes < 0) return null
                val kind = when {
                    "SUBWAY" in connectors[i] -> ChangeKind.TUBE
                    previous.to != train.from -> ChangeKind.WALK
                    else -> ChangeKind.SAME_STATION
                }
                out += PlannedLeg.Change(previous.to, train.from, minutes, kind)
            }
            out += train
        }
        return PlannedJourney(out)
    }

    private fun text(o: JSONObject, key: String): String? = if (o.isNull(key)) null else o.optString(key, "").takeIf { it.isNotEmpty() }

    private fun stopCode(leg: JSONObject, end: String): String? = leg.optJSONObject(end)?.let { text(it, "stopCode") }

    /** MOTIS times are ISO-8601 UTC (`...Z`). */
    fun instant(text: String?): Instant? = try { text?.let { Instant.parse(it) } } catch (e: DateTimeParseException) { null }
}
