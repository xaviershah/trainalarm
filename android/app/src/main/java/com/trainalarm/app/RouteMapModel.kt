package com.trainalarm.app

import com.trainalarm.app.model.Station
import com.trainalarm.app.model.Stop
import com.trainalarm.app.tracking.Coordinate
import java.time.Instant
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class CoordinateBounds(val southWest: Coordinate, val northEast: Coordinate)

data class MapStop(
    /** The timeline row index (stable on a loop where station ids repeat). */
    val index: Int,
    val coordinate: Coordinate,
    val state: RouteTimeline.RowState,
    val isDestination: Boolean
)

data class RouteMap(
    /** Every positioned stop from boarding to destination, PASS stops included. */
    val line: List<Coordinate>,
    /** The timeline's rows that have a coordinate. */
    val stops: List<MapStop>,
    /** An estimate; null when it cannot be placed or the times cannot be trusted. */
    val train: Coordinate?,
    val bounds: CoordinateBounds?
)

/** What the route map draws, derived from the same timeline as the vertical list. Pure: no map SDK types. */
object RouteMapModel {
    private const val MINIMUM_SPAN = 0.005

    private class Vertex(val stopIndex: Int, val coordinate: Coordinate)

    fun make(stops: List<Stop>, fromId: String, toId: String, now: Instant, display: TrackingDisplay): RouteMap? {
        val timeline = RouteTimeline.make(stops, fromId, toId, now) ?: return null
        val firstIndex = timeline.stopIndices.first()
        val lastIndex = timeline.stopIndices.last()

        val vertices = (firstIndex..lastIndex).filter { positioned(stops[it].station) }
            .map { Vertex(it, coordinate(stops[it].station)) }
        val line = vertices.map { it.coordinate }

        val mapStops = timeline.rows.filter { positioned(it.stop.station) }
            .map { MapStop(it.index, coordinate(it.stop.station), it.state, it.isDestination) }

        fun at(row: RouteTimeline.Row): Coordinate? = if (positioned(row.stop.station)) coordinate(row.stop.station) else null

        var train: Coordinate? = null
        if (RouteTimelineText.notice(display) == null) {
            train = when (val position = timeline.position) {
                is RouteTimeline.Position.Arrived -> at(timeline.rows.last())
                is RouteTimeline.Position.AtStop -> at(position.row)
                is RouteTimeline.Position.BeforeBoarding -> if (position.onItsWay) at(timeline.rows.first()) else null
                is RouteTimeline.Position.Between -> {
                    if (at(position.from) != null && at(position.to) != null) {
                        val range = timeline.stopIndices[position.from.index]..timeline.stopIndices[position.to.index]
                        pointAlong(vertices.filter { it.stopIndex in range }.map { it.coordinate }, position.fraction ?: 0.5)
                    } else null
                }
            }
        }
        return RouteMap(line, mapStops, train, bounds(line))
    }

    private fun positioned(station: Station) = station.latitude != 0.0 || station.longitude != 0.0
    private fun coordinate(station: Station) = Coordinate(station.latitude, station.longitude)

    /** Equirectangular length: fine at the scale of a rail route, and cheap. */
    private fun length(a: Coordinate, b: Coordinate): Double {
        val meanLat = Math.toRadians((a.latitude + b.latitude) / 2)
        return hypot((b.longitude - a.longitude) * cos(meanLat), b.latitude - a.latitude)
    }

    internal fun pointAlong(path: List<Coordinate>, fraction: Double): Coordinate? {
        val first = path.firstOrNull() ?: return null
        val lengths = path.zipWithNext { a, b -> length(a, b) }
        val total = lengths.sum()
        if (total <= 0.0) return first
        var remaining = min(1.0, max(0.0, fraction)) * total
        for ((i, segment) in lengths.withIndex()) {
            if (remaining <= segment || i == lengths.lastIndex) {
                val t = if (segment > 0) min(1.0, remaining / segment) else 0.0
                val a = path[i]
                val b = path[i + 1]
                return Coordinate(a.latitude + (b.latitude - a.latitude) * t, a.longitude + (b.longitude - a.longitude) * t)
            }
            remaining -= segment
        }
        return first
    }

    private fun bounds(line: List<Coordinate>): CoordinateBounds? {
        if (line.size < 2) return null
        fun padded(values: List<Double>): Pair<Double, Double> {
            var low = values.min()
            var high = values.max()
            if (high - low < MINIMUM_SPAN) {
                val centre = (low + high) / 2
                low = centre - MINIMUM_SPAN / 2
                high = centre + MINIMUM_SPAN / 2
            }
            val pad = (high - low) * 0.1
            return Pair(low - pad, high + pad)
        }
        val lat = padded(line.map { it.latitude })
        val lon = padded(line.map { it.longitude })
        return CoordinateBounds(Coordinate(lat.first, lon.first), Coordinate(lat.second, lon.second))
    }
}
