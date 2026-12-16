package com.trainalarm.app

import com.trainalarm.app.model.Stop
import com.trainalarm.app.model.StopDisplay
import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The stops from boarding to destination with a derived state per row and an estimated train position, for the
 * tracking screen's vertical timeline. Pure: everything is a function of the stops, the two station ids and `now`.
 * Rules: rows from boarding to destination (PASS stops left out), state from one frontier in stop order, position an estimate.
 */
data class RouteTimeline(
    val rows: List<Row>,
    val position: Position,
    /** Index into the input `stops` for each row, same order as [rows] (PASS stops have none). */
    val stopIndices: List<Int>
) {
    enum class RowState { PASSED, AT_STOP, NEXT, UPCOMING }

    data class Row(
        /** Position within [rows] (stable across ticks; station ids can repeat on a loop). */
        val index: Int,
        val stop: Stop,
        val state: RowState,
        /** Boarding row: best departure, else best arrival. Every other row: best arrival, else best departure. */
        val time: Instant?,
        val scheduledTime: Instant?,
        /** Rounded minutes late (negative = early); null without both times. */
        val delayMinutes: Int?,
        /** Either activity cancelled, or the train ends at an earlier stop (arrived, departure cancelled). */
        val isCancelled: Boolean,
        val isDestination: Boolean
    )

    /** An estimate, never a measurement. */
    sealed interface Position {
        data class BeforeBoarding(val onItsWay: Boolean) : Position
        data class AtStop(val row: Row) : Position
        data class Between(val from: Row, val to: Row, val fraction: Double?) : Position
        data object Arrived : Position
    }

    sealed interface Item {
        data class Row(val row: RouteTimeline.Row) : Item
        data class Passed(val count: Int) : Item
        data class More(val count: Int) : Item
    }

    /**
     * What to draw: every row up to [maxVisible]; longer routes collapse to a "passed" line, the current or previous
     * row, the next two rows, a "more" line and the destination. A passed boarding row is dropped, not counted.
     */
    fun items(maxVisible: Int = 7): List<Item> {
        if (rows.size <= maxVisible) return rows.map { Item.Row(it) }
        val last = rows.size - 1
        val firstUnpassed = rows.indexOfFirst { it.state != RowState.PASSED }.let { if (it < 0) rows.size else it }
        val anchor = when {
            firstUnpassed >= rows.size -> last
            rows[firstUnpassed].state == RowState.AT_STOP -> firstUnpassed
            else -> max(firstUnpassed - 1, 0)
        }
        val items = mutableListOf<Item>()
        if (anchor > 1) items.add(Item.Passed(anchor - 1))
        if (!(anchor == 0 && rows[0].state == RowState.PASSED)) items.add(Item.Row(rows[anchor]))
        val tail = min(anchor + 2, last)
        if (anchor < last) for (i in (anchor + 1)..tail) items.add(Item.Row(rows[i]))
        if (tail < last) {
            if (last - tail - 1 > 0) items.add(Item.More(last - tail - 1))
            items.add(Item.Row(rows[last]))
        }
        return items
    }

    companion object {
        fun make(stops: List<Stop>, fromId: String, toId: String, now: Instant): RouteTimeline? {
            val boardIndex = stops.indexOfFirst { it.station.id == fromId }
            if (boardIndex < 0) return null
            val destIndex = stops.indices.firstOrNull { it > boardIndex && stops[it].station.id == toId } ?: return null
            val kept = (boardIndex..destIndex).filter { it == boardIndex || it == destIndex || stops[it].displayAs != StopDisplay.PASS }
            val rs = kept.map { stops[it] }
            val n = rs.size
            val last = n - 1

            // The origin of the whole list can never be "at" a stop: nothing arrives there.
            val arrived = rs.indices.map { rs[it].hasArrived && kept[it] != 0 }
            // Arrived at a non-final stop with the departure cancelled: the end of the line.
            val endOfLine = rs.indices.map { arrived[it] && rs[it].isDepartureCancelled && it != last }
            fun departure(i: Int): Instant? = if (endOfLine[i]) null else rs[i].bestDeparture

            val eff = ArrayList<Instant?>()
            for (i in rs.indices) {
                val own = departure(i) ?: rs[i].bestArrival
                val previous = eff.lastOrNull()
                eff.add(if (own != null) (if (previous != null && previous > own) previous else own) else previous)
            }

            val a = arrived.lastIndexOf(true)
            val passed = BooleanArray(n)
            var chain = true
            for (i in rs.indices) {
                val timed = rs[i].bestDeparture != null || rs[i].bestArrival != null
                if (i < a) {
                    passed[i] = true
                } else if (i == a) {
                    val dep = departure(i) ?: (if (i == last) rs[i].bestArrival else null)
                    passed[i] = dep != null && dep <= now
                    chain = passed[i]
                } else if (timed) {
                    passed[i] = chain && eff[i].let { it != null && it <= now }
                    chain = passed[i]
                } // else: resolved below, passed only if a later row is
            }
            for (i in rs.indices) {
                if (i > a && rs[i].bestDeparture == null && rs[i].bestArrival == null) {
                    passed[i] = ((i + 1)..last).any { passed[it] }
                }
            }
            // The passed rows are a prefix of the route.
            val first = passed.indexOfFirst { !it }.let { if (it < 0) n else it }

            fun delay(time: Instant?, scheduled: Instant?): Int? {
                if (time == null || scheduled == null) return null
                val minutes = Duration.between(scheduled, time).toMillis() / 60_000.0
                // Half away from zero, like Swift's rounded().
                return (if (minutes < 0) -floor(abs(minutes) + 0.5) else floor(minutes + 0.5)).toInt()
            }
            var ended = false
            val rows = rs.indices.map { i ->
                val stop = rs[i]
                val state = when {
                    i < first -> RowState.PASSED
                    i == first -> if (arrived[i]) RowState.AT_STOP else RowState.NEXT
                    else -> RowState.UPCOMING
                }
                val time = if (i == 0) stop.bestDeparture ?: stop.bestArrival else stop.bestArrival ?: stop.bestDeparture
                val scheduled = if (i == 0) stop.scheduledDeparture ?: stop.scheduledArrival else stop.scheduledArrival ?: stop.scheduledDeparture
                val cancelled = stop.isCancelled || ended
                if (endOfLine[i]) ended = true
                Row(i, stop, state, time, scheduled, delay(time, scheduled), cancelled, i == last)
            }

            val position = when {
                first >= n -> Position.Arrived
                rows[first].state == RowState.AT_STOP -> Position.AtStop(rows[first])
                first == 0 -> Position.BeforeBoarding(boardIndex > 0 && stops.subList(0, boardIndex).any { it.hasArrived })
                else -> {
                    val from = rows.subList(0, first).lastOrNull { !it.isCancelled } ?: rows[first - 1]
                    val to = rows.subList(first, n).firstOrNull { !it.isCancelled } ?: rows[last]
                    val t0 = departure(from.index) ?: from.stop.bestArrival
                    val t1 = to.stop.bestArrival ?: to.stop.bestDeparture
                    var fraction: Double? = null
                    if (t0 != null && t1 != null && t1 > t0) {
                        val f = Duration.between(t0, now).toMillis().toDouble() / Duration.between(t0, t1).toMillis()
                        fraction = min(1.0, max(0.0, f))
                    }
                    Position.Between(from, to, fraction)
                }
            }
            return RouteTimeline(rows, position, kept)
        }
    }
}
