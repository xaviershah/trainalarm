package com.trainalarm.app

import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlin.math.floor

/**
 * The words on the tracking screen's route timeline: header, row labels, position and notices. Pure, so the
 * wording is unit-tested; the view only lays them out. Times go through [TimeText], so they are London time.
 * The wording is identical to the iOS `RouteTimelineText`.
 */
object RouteTimelineText {
    const val ROUTE_CHANGED = "Route changed"

    data class Shown(val time: Instant?, val delayMinutes: Int?)

    /** The time and delay a row shows. The destination row shows the tracker's live [eta] when it differs from the polled time. */
    fun display(row: RouteTimeline.Row, eta: Instant?): Shown {
        if (!row.isDestination || eta == null || eta == row.time) return Shown(row.time, row.delayMinutes)
        val delay = row.scheduledTime?.let {
            val minutes = Duration.between(it, eta).toMillis() / 60_000.0
            // Half away from zero, like Swift's rounded().
            (if (minutes < 0) -floor(abs(minutes) + 0.5) else floor(minutes + 0.5)).toInt()
        }
        return Shown(eta, delay)
    }

    fun timeText(row: RouteTimeline.Row, eta: Instant?): String? = display(row, eta).time?.let { TimeText.clock(it).plain }

    /** "N stops left. Next: X": rows not passed, and the first next or at-stop row (which may have no time). */
    fun header(timeline: RouteTimeline): String {
        val left = timeline.rows.filter { it.state != RouteTimeline.RowState.PASSED }
        val next = left.firstOrNull() ?: return "No stops left"
        return "${left.size} ${if (left.size == 1) "stop" else "stops"} left. Next: ${next.stop.station.name}"
    }

    /** "Peterborough, expected 14:05, 3 minutes late, next stop". */
    fun rowLabel(row: RouteTimeline.Row, eta: Instant?): String {
        val name = row.stop.station.name
        if (row.isCancelled) return "$name, cancelled"
        val shown = display(row, eta)
        val parts = mutableListOf(name)
        shown.time?.let {
            val clock = TimeText.clock(it).plain
            parts += if (row.state == RouteTimeline.RowState.PASSED || row.state == RouteTimeline.RowState.AT_STOP) clock else "expected $clock"
        }
        val delay = shown.delayMinutes
        if (row.state != RouteTimeline.RowState.PASSED && delay != null && delay != 0) {
            val n = abs(delay)
            parts += "$n ${if (n == 1) "minute" else "minutes"} ${if (delay > 0) "late" else "early"}"
        }
        when (row.state) {
            RouteTimeline.RowState.PASSED -> parts += "passed"
            RouteTimeline.RowState.AT_STOP -> parts += "train is here"
            RouteTimeline.RowState.NEXT -> parts += "next stop"
            RouteTimeline.RowState.UPCOMING -> {}
        }
        if (row.isDestination) parts += "destination"
        return parts.joinToString(", ")
    }

    /** The estimated position, labelled as an estimate. null once arrived. */
    fun positionLabel(timeline: RouteTimeline): String? = when (val p = timeline.position) {
        is RouteTimeline.Position.BeforeBoarding ->
            if (p.onItsWay) "Train is on its way to ${timeline.rows[0].stop.station.name}" else "Not left yet"
        is RouteTimeline.Position.AtStop -> "At ${p.row.stop.station.name} (estimated)"
        is RouteTimeline.Position.Between -> "Train is between ${p.from.stop.station.name} and ${p.to.stop.station.name} (estimated)"
        RouteTimeline.Position.Arrived -> null
    }

    /** Shown instead of the position marker when the times cannot be trusted as live; null when they can. */
    fun notice(display: TrackingDisplay): String? {
        if (display.cancelled) return "Train cancelled"
        if (!(display.feedLost || display.destinationDropped)) return null
        return "Times as of " + (display.lastGoodAt?.let { TimeText.clock(it).plain } ?: "the last update")
    }

    fun collapseLabel(item: RouteTimeline.Item): String = when (item) {
        is RouteTimeline.Item.Passed -> "${item.count} ${if (item.count == 1) "stop" else "stops"} passed"
        is RouteTimeline.Item.More -> "${item.count} more ${if (item.count == 1) "stop" else "stops"}"
        is RouteTimeline.Item.Row -> ""
    }
}
