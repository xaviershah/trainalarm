package com.trainalarm.app

import com.trainalarm.app.RouteTimeline.Item
import com.trainalarm.app.RouteTimeline.Position
import com.trainalarm.app.RouteTimeline.RowState
import com.trainalarm.app.model.Stop
import com.trainalarm.app.model.StopDisplay
import com.trainalarm.app.tracking.ServiceBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class RouteTimelineTest {
    private fun t(hhmmss: String) = ServiceBuilder.time(hhmmss)

    private fun s(
        id: String, arr: String? = null, dep: String? = null, estArr: String? = null, estDep: String? = null,
        arrived: Boolean = false, arrCancelled: Boolean = false, depCancelled: Boolean = false, display: StopDisplay? = null
    ) = ServiceBuilder.stop(
        id, scheduledArrival = arr, estimatedArrival = estArr, isArrivalCancelled = arrCancelled,
        isDepartureCancelled = depCancelled, displayAs = display, hasArrived = arrived,
        scheduledDeparture = dep, estimatedDeparture = estDep
    )

    private fun make(stops: List<Stop>, from: String? = null, to: String? = null, now: String) =
        RouteTimeline.make(stops, from ?: stops.first().station.id, to ?: stops.last().station.id, t(now))

    private fun timeline(stops: List<Stop>, from: String? = null, to: String? = null, now: String): RouteTimeline {
        val tl = make(stops, from, to, now)
        assertNotNull(tl)
        return tl!!
    }

    private fun states(tl: RouteTimeline) = tl.rows.map { it.state }
    private fun ids(tl: RouteTimeline) = tl.rows.map { it.stop.station.id }
    private fun between(tl: RouteTimeline) = tl.position as? Position.Between
    private fun atStopId(tl: RouteTimeline) = (tl.position as? Position.AtStop)?.row?.stop?.station?.id
    private fun fromId(b: Position.Between?) = b?.from?.stop?.station?.id
    private fun toId(b: Position.Between?) = b?.to?.stop?.station?.id

    /** AAA -> BBB -> CCC -> DDD, on time, nobody has arrived anywhere. */
    private val plain: List<Stop>
        get() = listOf(
            s("AAA", dep = "08:00:00"), s("BBB", arr = "08:10:00", dep = "08:11:00"),
            s("CCC", arr = "08:20:00", dep = "08:21:00"), s("DDD", arr = "08:30:00")
        )

    // normal, delays, times

    @Test fun normalJourneyUnderway() {
        val tl = timeline(plain, now = "08:05:00")
        assertEquals(listOf("AAA", "BBB", "CCC", "DDD"), ids(tl))
        assertEquals(listOf(RowState.PASSED, RowState.NEXT, RowState.UPCOMING, RowState.UPCOMING), states(tl))
        assertEquals(listOf(false, false, false, true), tl.rows.map { it.isDestination })
        assertEquals(listOf(false, false, false, false), tl.rows.map { it.isCancelled })
        assertEquals(t("08:00:00"), tl.rows[0].time)
        assertEquals(t("08:10:00"), tl.rows[1].time)
        assertEquals(listOf<Int?>(0, 0, 0, 0), tl.rows.map { it.delayMinutes })
        val b = between(tl)
        assertEquals("AAA", fromId(b))
        assertEquals("BBB", toId(b))
        assertEquals(0.5, b!!.fraction!!, 0.0001)
    }

    @Test fun delayedAndEarlyStopsReportRoundedMinutes() {
        val stops = listOf(
            s("AAA", dep = "08:00:00", estDep = "08:00:00"),
            s("BBB", arr = "08:10:00", dep = "08:11:00", estArr = "08:14:00", estDep = "08:15:00"),
            s("CCC", arr = "08:20:00", estArr = "08:18:00"), s("DDD", arr = "08:30:00", estArr = "08:30:20")
        )
        val tl = timeline(stops, now = "08:01:00")
        assertEquals(t("08:14:00"), tl.rows[1].time)
        assertEquals(t("08:10:00"), tl.rows[1].scheduledTime)
        assertEquals(listOf<Int?>(0, 4, -2, 0), tl.rows.map { it.delayMinutes })
    }

    @Test fun delayIsNullWithoutBothTimes() {
        val tl = timeline(listOf(s("AAA", estDep = "08:00:00"), s("BBB")), now = "07:00:00")
        assertNull(tl.rows[0].delayMinutes)
        assertNull(tl.rows[1].time)
        assertNull(tl.rows[1].scheduledTime)
        assertNull(tl.rows[1].delayMinutes)
    }

    @Test fun rowTimeFallsBackToTheOtherActivity() {
        val stops = listOf(s("AAA", arr = "08:00:00"), s("BBB", dep = "08:10:00"), s("CCC", arr = "08:20:00"))
        val tl = timeline(stops, from = "AAA", to = "CCC", now = "07:00:00")
        assertEquals(t("08:00:00"), tl.rows[0].time)
        assertEquals(t("08:10:00"), tl.rows[1].time)
        assertEquals(t("08:10:00"), tl.rows[1].scheduledTime)
    }

    // cancelled, pass

    @Test fun cancelledIntermediateStopStaysAndIsSkippedAsAnchor() {
        val stops = plain.toMutableList()
        stops[1] = s("BBB", arr = "08:10:00", dep = "08:11:00", arrCancelled = true, depCancelled = true, display = StopDisplay.CANCELLED)
        val tl = timeline(stops, now = "08:15:00")
        assertEquals(listOf("AAA", "BBB", "CCC", "DDD"), ids(tl))
        assertEquals(listOf(false, true, false, false), tl.rows.map { it.isCancelled })
        assertEquals(listOf(RowState.PASSED, RowState.PASSED, RowState.NEXT, RowState.UPCOMING), states(tl))
        val b = between(tl)
        assertEquals("AAA", fromId(b))
        assertEquals("CCC", toId(b))
        assertEquals(15 * 60.0 / (20 * 60.0), b!!.fraction!!, 0.0001)
    }

    @Test fun passStopsAreExcluded() {
        val stops = listOf(
            s("AAA", dep = "08:00:00"), s("PPP", display = StopDisplay.PASS),
            s("BBB", arr = "08:10:00", dep = "08:11:00"), s("CCC", arr = "08:20:00")
        )
        assertEquals(listOf("AAA", "BBB", "CCC"), ids(timeline(stops, now = "08:05:00")))
    }

    @Test fun fixtureWithAPassStopExcludesIt() {
        val stops = ServiceBuilder.loadFixture("gb-nr-service-display-as").journey.stops
        assertTrue(stops.any { it.displayAs == StopDisplay.PASS })
        val tl = RouteTimeline.make(stops, "WAT", "BSK", t("12:10:00"))!!
        assertEquals(listOf("WAT", "SUR", "WOK", "WIN", "BSK"), ids(tl))
        assertFalse(ids(tl).contains("CLJ"))
        assertTrue(tl.rows[2].isCancelled)
        assertEquals(t("12:48:00"), tl.rows[4].time)
        assertEquals(1, tl.rows[4].delayMinutes)
    }

    @Test fun fixtureOriginWithoutArrivalIsNeverAtStop() {
        val stops = ServiceBuilder.loadFixture("gb-nr-service").journey.stops
        val tl = RouteTimeline.make(stops, "WAT", "BSK", t("08:10:00"))!!
        assertNull(stops[0].scheduledArrival)
        assertEquals(t("08:00:00"), tl.rows[0].time)
        assertEquals(listOf(RowState.PASSED, RowState.NEXT, RowState.UPCOMING), states(tl))
        assertEquals(listOf<Int?>(0, 4, 5), tl.rows.map { it.delayMinutes })
        assertNull(stops[2].scheduledDeparture)
        assertEquals(t("08:52:00"), tl.rows[2].time)
        assertTrue(tl.rows[2].isDestination)
    }

    @Test fun fixtureDepartureCancelledStopIsFlagged() {
        val stops = ServiceBuilder.loadFixture("gb-nr-service-departure-cancelled").journey.stops
        val tl = RouteTimeline.make(stops, "WAT", "BSK", t("11:10:00"))!!
        assertEquals(listOf(false, true, false), tl.rows.map { it.isCancelled })
        assertEquals(t("11:25:00"), tl.rows[1].time)
        assertEquals(2, tl.rows[1].delayMinutes)
    }

    // not started, origin, atStop, between

    @Test fun notStarted() {
        val tl = timeline(plain, now = "07:50:00")
        assertEquals(listOf(RowState.NEXT, RowState.UPCOMING, RowState.UPCOMING, RowState.UPCOMING), states(tl))
        assertEquals(Position.BeforeBoarding(false), tl.position)
    }

    @Test fun originRowIsNeverAtStopEvenIfFlaggedArrived() {
        val stops = plain.toMutableList()
        stops[0] = s("AAA", dep = "08:00:00", arrived = true)
        val tl = timeline(stops, now = "07:59:00")
        assertEquals(RowState.NEXT, tl.rows[0].state)
        assertEquals(Position.BeforeBoarding(false), tl.position)
    }

    @Test fun atStop() {
        val stops = plain.toMutableList()
        stops[1] = s("BBB", arr = "08:10:00", estArr = "08:10:00", dep = "08:11:00", arrived = true)
        val tl = timeline(stops, now = "08:10:30")
        assertEquals(listOf(RowState.PASSED, RowState.AT_STOP, RowState.UPCOMING, RowState.UPCOMING), states(tl))
        assertEquals("BBB", atStopId(tl))
    }

    @Test fun atStopEndsWhenItsDepartureTimePasses() {
        val stops = plain.toMutableList()
        stops[1] = s("BBB", arr = "08:10:00", dep = "08:11:00", arrived = true)
        val tl = timeline(stops, now = "08:11:00")
        assertEquals(listOf(RowState.PASSED, RowState.PASSED, RowState.NEXT, RowState.UPCOMING), states(tl))
        assertEquals("BBB", fromId(between(tl)))
    }

    @Test fun betweenFractionZeroMidAndOne() {
        assertEquals(0.0, between(timeline(plain, now = "08:00:00"))!!.fraction!!, 0.0001)
        assertEquals(0.5, between(timeline(plain, now = "08:05:00"))!!.fraction!!, 0.0001)
        val one = between(timeline(plain, now = "08:10:00"))
        assertEquals("BBB", toId(one))
        assertEquals(1.0, one!!.fraction!!, 0.0001)
    }

    @Test fun fractionIsClampedWhenNowIsPastTheNextArrivalButTheStopIsNotPassed() {
        val stops = listOf(s("AAA", dep = "08:00:00"), s("BBB", arr = "08:10:00", dep = "08:30:00"), s("CCC", arr = "08:40:00"))
        assertEquals(1.0, between(timeline(stops, now = "08:20:00"))!!.fraction!!, 0.0001)
    }

    @Test fun identicalTimesGiveNoFractionAndNoCrash() {
        val stops = listOf(s("AAA", dep = "08:00:00"), s("BBB", arr = "08:00:00", dep = "08:05:00"), s("CCC", arr = "08:20:00"))
        val b = between(timeline(stops, now = "08:00:00"))
        assertEquals("AAA", fromId(b))
        assertEquals("BBB", toId(b))
        assertNull(b!!.fraction)
    }

    @Test fun missingTimeOnAnAnchorGivesNoFraction() {
        val stops = listOf(s("AAA", dep = "08:00:00"), s("BBB"), s("CCC", arr = "08:20:00"))
        val b = between(timeline(stops, now = "08:05:00"))
        assertEquals("BBB", toId(b))
        assertNull(b!!.fraction)
    }

    @Test fun nonMonotonicTimesNeverGoBackwards() {
        val stops = listOf(
            s("AAA", dep = "08:00:00"), s("BBB", arr = "08:20:00", dep = "08:21:00"),
            s("CCC", arr = "08:10:00"), s("DDD", arr = "08:40:00")
        )
        assertEquals(
            listOf(RowState.PASSED, RowState.NEXT, RowState.UPCOMING, RowState.UPCOMING), states(timeline(stops, now = "08:15:00"))
        )
        val later = timeline(stops, now = "08:22:00")
        assertEquals(listOf(RowState.PASSED, RowState.PASSED, RowState.PASSED, RowState.NEXT), states(later))
        assertEquals("CCC", fromId(between(later)))
        assertEquals("DDD", toId(between(later)))
    }

    @Test fun aRowWithNoTimesBetweenTwoPassedRowsIsPassed() {
        val stops = listOf(s("AAA", dep = "08:00:00"), s("BBB"), s("CCC", arr = "08:20:00"), s("DDD", arr = "08:40:00"))
        assertEquals(
            listOf(RowState.PASSED, RowState.PASSED, RowState.PASSED, RowState.NEXT), states(timeline(stops, now = "08:25:00"))
        )
    }

    @Test fun aRowWithNoTimesAndNoLaterRowPassedIsNotPassed() {
        val stops = listOf(s("AAA", dep = "08:00:00"), s("BBB"), s("CCC", arr = "08:20:00"), s("DDD", arr = "08:40:00"))
        assertEquals(
            listOf(RowState.PASSED, RowState.NEXT, RowState.UPCOMING, RowState.UPCOMING), states(timeline(stops, now = "08:10:00"))
        )
    }

    @Test fun rowsAfterTheFirstUnpassedRowAreUpcomingWhateverTheirTimes() {
        val stops = listOf(s("AAA", dep = "08:00:00"), s("BBB", arr = "08:30:00"), s("CCC", arr = "08:10:00"), s("DDD", arr = "08:40:00"))
        assertEquals(
            listOf(RowState.PASSED, RowState.NEXT, RowState.UPCOMING, RowState.UPCOMING), states(timeline(stops, now = "08:15:00"))
        )
    }

    // end of line, destination, flags

    @Test fun arrivedAtIntermediateStopWithDepartureCancelledIsTheEndOfTheLine() {
        val stops = plain.toMutableList()
        stops[1] = s("BBB", arr = "08:10:00", dep = "08:11:00", arrived = true, depCancelled = true)
        val tl = timeline(stops, now = "08:40:00")
        assertEquals(listOf(RowState.PASSED, RowState.AT_STOP, RowState.UPCOMING, RowState.UPCOMING), states(tl))
        assertEquals(listOf(false, true, true, true), tl.rows.map { it.isCancelled })
        assertEquals("BBB", atStopId(tl))
    }

    @Test fun destinationArrivedWithNoDeparture() {
        val stops = plain.toMutableList()
        stops[2] = s("CCC", arr = "08:20:00", dep = "08:21:00", arrived = true)
        stops[3] = s("DDD", arr = "08:30:00", estArr = "08:35:00", arrived = true)
        val at = timeline(stops, now = "08:32:00")
        assertEquals(listOf(RowState.PASSED, RowState.PASSED, RowState.PASSED, RowState.AT_STOP), states(at))
        assertEquals("DDD", atStopId(at))
        val done = timeline(stops, now = "08:36:00")
        assertEquals(listOf(RowState.PASSED, RowState.PASSED, RowState.PASSED, RowState.PASSED), states(done))
        assertEquals(Position.Arrived, done.position)
    }

    @Test fun wholeServiceCancelledAndCancelledDestinationCombineFlags() {
        val all = plain.map { it.copy(isArrivalCancelled = true, isDepartureCancelled = true) }
        val tl = timeline(all, now = "07:00:00")
        assertEquals(listOf(true, true, true, true), tl.rows.map { it.isCancelled })
        assertTrue(tl.rows.last().isDestination)

        val stops = plain.toMutableList()
        stops[3] = s("DDD", arr = "08:30:00", arrCancelled = true)
        val dest = timeline(stops, now = "08:05:00")
        assertEquals(listOf(false, false, false, true), dest.rows.map { it.isCancelled })
        assertTrue(dest.rows[3].isDestination)
    }

    // boarding

    @Test fun boardingMidRouteWithAnEarlierStopArrivedIsOnItsWay() {
        val stops = listOf(
            s("XXX", dep = "07:50:00"), s("AAA", arr = "08:00:00", estArr = "08:00:00", dep = "08:01:00", arrived = true),
            s("BBB", arr = "08:10:00", dep = "08:11:00"), s("CCC", arr = "08:20:00")
        )
        val onWay = timeline(stops, from = "BBB", to = "CCC", now = "08:05:00")
        assertEquals(listOf("BBB", "CCC"), ids(onWay))
        assertEquals(Position.BeforeBoarding(true), onWay.position)
        val notYet = timeline(listOf(s("XXX", dep = "08:03:00"), stops[2], stops[3]), from = "BBB", to = "CCC", now = "08:00:00")
        assertEquals(Position.BeforeBoarding(false), notYet.position)
    }

    @Test fun fromIdAppearingTwiceBoardsAtTheFirst() {
        val stops = listOf(
            s("AAA", dep = "08:00:00"), s("BBB", arr = "08:10:00", dep = "08:11:00"), s("CCC", arr = "08:20:00", dep = "08:21:00"),
            s("BBB", arr = "08:30:00", dep = "08:31:00"), s("DDD", arr = "08:40:00")
        )
        val tl = timeline(stops, from = "BBB", to = "DDD", now = "08:05:00")
        assertEquals(listOf("BBB", "CCC", "BBB", "DDD"), ids(tl))
        assertEquals(t("08:11:00"), tl.rows[0].time)
    }

    @Test fun toIdBeforeBoardingGivesNull() {
        assertNull(make(plain, from = "CCC", to = "AAA", now = "08:05:00"))
        assertNull(make(plain, from = "ZZZ", to = "DDD", now = "08:05:00"))
        assertNull(make(plain, from = "AAA", to = "ZZZ", now = "08:05:00"))
        assertNull(make(plain, from = "AAA", to = "AAA", now = "08:05:00"))
    }

    @Test fun destinationDirectlyAfterBoarding() {
        val tl = timeline(plain, from = "CCC", to = "DDD", now = "08:25:00")
        assertEquals(listOf("CCC", "DDD"), ids(tl))
        assertEquals(listOf(RowState.PASSED, RowState.NEXT), states(tl))
    }

    @Test fun everythingPassedIsArrived() {
        val tl = timeline(plain, now = "09:00:00")
        assertEquals(listOf(RowState.PASSED, RowState.PASSED, RowState.PASSED, RowState.PASSED), states(tl))
        assertEquals(Position.Arrived, tl.position)
    }

    // instants, midnight

    @Test fun stopsAcrossMidnightCompareAsInstants() {
        fun at(iso: String) = Instant.parse(iso)
        fun stop(id: String, arr: String? = null, dep: String? = null) =
            Stop(ServiceBuilder.station(id), arr?.let(::at), dep?.let(::at), null, null)
        val stops = listOf(
            stop("AAA", dep = "2026-09-13T23:50:00Z"), stop("BBB", arr = "2026-09-13T23:58:00Z", dep = "2026-09-13T23:59:00Z"),
            stop("CCC", arr = "2026-09-14T00:10:00Z")
        )
        val tl = RouteTimeline.make(stops, "AAA", "CCC", at("2026-09-14T00:00:00Z"))!!
        assertEquals(listOf(RowState.PASSED, RowState.PASSED, RowState.NEXT), states(tl))
        assertEquals(1.0 / 11.0, between(tl)!!.fraction!!, 0.0001)
    }

    // items

    private fun longStops(n: Int): List<Stop> = (0 until n).map { k ->
        val arr = "%02d:%02d:00".format(8 + (k * 10) / 60, (k * 10) % 60)
        val dep = "%02d:%02d:00".format(8 + (k * 10 + 1) / 60, (k * 10 + 1) % 60)
        when (k) {
            0 -> s("S0", dep = dep)
            n - 1 -> s("S$k", arr = arr)
            else -> s("S$k", arr = arr, dep = dep)
        }
    }

    private fun describe(items: List<Item>) = items.map {
        when (it) {
            is Item.Row -> it.row.stop.station.id
            is Item.Passed -> "passed ${it.count}"
            is Item.More -> "more ${it.count}"
        }
    }

    @Test fun sevenRowsShowEverything() {
        val tl = timeline(longStops(7), now = "08:35:00")
        assertEquals(listOf("S0", "S1", "S2", "S3", "S4", "S5", "S6"), describe(tl.items()))
        assertEquals(describe(tl.items()), describe(tl.items(maxVisible = 7)))
    }

    @Test fun eightRowsCollapseAroundTheNextStop() {
        val tl = timeline(longStops(8), now = "08:35:00")
        assertEquals(listOf("passed 2", "S3", "S4", "S5", "more 1", "S7"), describe(tl.items()))
    }

    @Test fun collapseAtAStopUsesThatStopAsTheAnchor() {
        val stops = longStops(9).toMutableList()
        stops[4] = s("S4", arr = "08:40:00", dep = "08:41:00", arrived = true)
        val tl = timeline(stops, now = "08:40:30")
        assertEquals(RowState.AT_STOP, tl.rows[4].state)
        assertEquals(listOf("passed 3", "S4", "S5", "S6", "more 1", "S8"), describe(tl.items()))
    }

    @Test fun collapseBeforeBoardingKeepsTheBoardingRowAndHidesTheMiddle() {
        val tl = timeline(longStops(12), now = "07:00:00")
        assertEquals(listOf("S0", "S1", "S2", "more 8", "S11"), describe(tl.items()))
    }

    @Test fun collapseDropsAPassedBoardingRow() {
        val tl = timeline(longStops(10), now = "08:05:00")
        assertEquals(RowState.PASSED, tl.rows[0].state)
        assertEquals(listOf("S1", "S2", "more 6", "S9"), describe(tl.items()))
    }

    @Test fun collapseWhenEverythingIsPassedShowsTheDestination() {
        val tl = timeline(longStops(10), now = "12:00:00")
        assertEquals(listOf("passed 8", "S9"), describe(tl.items()))
    }

    @Test fun collapseNearTheEndDoesNotRepeatTheDestination() {
        val tl = timeline(longStops(10), now = "09:15:00")
        assertEquals(RowState.NEXT, tl.rows[8].state)
        assertEquals(listOf("passed 6", "S7", "S8", "S9"), describe(tl.items()))
    }

    @Test fun stopIndicesPointBackIntoTheInputSkippingPassStops() {
        val stops = listOf(s("AAA", dep = "08:00:00"), s("PPP", display = StopDisplay.PASS), s("BBB", arr = "08:10:00", dep = "08:11:00"), s("CCC", arr = "08:20:00"))
        val tl = make(stops, now = "07:00:00")!!
        assertEquals(listOf(0, 2, 3), tl.stopIndices)
        assertEquals(tl.rows.size, tl.stopIndices.size)
    }
}
