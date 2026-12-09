package com.trainalarm.app

import com.trainalarm.app.RouteTimeline.Item
import com.trainalarm.app.RouteTimeline.RowState
import com.trainalarm.app.model.Stop
import com.trainalarm.app.tracking.ServiceBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RouteTimelineTextTest {
    private fun t(hhmmss: String) = ServiceBuilder.time(hhmmss)

    private fun s(
        id: String, arr: String? = null, dep: String? = null, estArr: String? = null, estDep: String? = null,
        arrived: Boolean = false, arrCancelled: Boolean = false, depCancelled: Boolean = false
    ) = ServiceBuilder.stop(
        id, scheduledArrival = arr, estimatedArrival = estArr, isArrivalCancelled = arrCancelled,
        isDepartureCancelled = depCancelled, hasArrived = arrived, scheduledDeparture = dep, estimatedDeparture = estDep
    )

    /** A -> B -> C -> D, 10 minutes apart from 10:00Z (11:00 London). */
    private fun stops(arrived: List<String> = emptyList(), estC: String? = null) = listOf(
        s("A", dep = "10:00:00", arrived = "A" in arrived),
        s("B", arr = "10:10:00", dep = "10:11:00", arrived = "B" in arrived),
        s("C", arr = "10:20:00", dep = "10:21:00", estArr = estC, arrived = "C" in arrived),
        s("D", arr = "10:30:00", arrived = "D" in arrived)
    )

    private fun timeline(stops: List<Stop>, now: String, from: String = "A", to: String = "D"): RouteTimeline {
        val tl = RouteTimeline.make(stops, from, to, t(now))
        assertNotNull(tl)
        return tl!!
    }

    @Test fun headerCountsRowsNotPassedAndNamesTheNext() {
        assertEquals("2 stops left. Next: C", RouteTimelineText.header(timeline(stops(listOf("A", "B")), "10:15:00")))
    }

    @Test fun headerSingularAndNoStopsLeft() {
        assertEquals("1 stop left. Next: D", RouteTimelineText.header(timeline(stops(listOf("A", "B", "C")), "10:25:00")))
        assertEquals("No stops left", RouteTimelineText.header(timeline(stops(listOf("A", "B", "C", "D")), "10:40:00")))
    }

    @Test fun headerNamesTheStopTheTrainIsAt() {
        assertEquals("3 stops left. Next: B", RouteTimelineText.header(timeline(stops(listOf("A", "B")), "10:10:30")))
    }

    @Test fun headerCopesWithANextRowWithNoTimes() {
        val list = listOf(s("A", dep = "10:00:00"), s("B"), s("C", arr = "10:20:00"))
        val tl = timeline(list, "10:05:00", to = "C")
        assertEquals(RowState.NEXT, tl.rows[1].state)
        assertNull(tl.rows[1].time)
        assertEquals("2 stops left. Next: B", RouteTimelineText.header(tl))
        assertEquals("B, next stop", RouteTimelineText.rowLabel(tl.rows[1], null))
    }

    @Test fun rowLabelsCoverTheStates() {
        val tl = timeline(stops(listOf("A", "B"), estC = "10:23:00"), "10:15:00")
        assertEquals("A, 11:00, passed", RouteTimelineText.rowLabel(tl.rows[0], null))
        assertEquals("C, expected 11:23, 3 minutes late, next stop", RouteTimelineText.rowLabel(tl.rows[2], null))
        assertEquals("D, expected 11:30, destination", RouteTimelineText.rowLabel(tl.rows[3], null))
    }

    @Test fun rowLabelSaysEarlyAndOneMinute() {
        val early = listOf(s("A", dep = "10:00:00"), s("B", arr = "10:10:00", estArr = "10:09:00"), s("C", arr = "10:20:00", estArr = "10:21:00"))
        val tl = timeline(early, "10:01:00", to = "C")
        assertEquals("B, expected 11:09, 1 minute early, next stop", RouteTimelineText.rowLabel(tl.rows[1], null))
        assertEquals("C, expected 11:21, 1 minute late, destination", RouteTimelineText.rowLabel(tl.rows[2], null))
    }

    @Test fun cancelledRowLabel() {
        val list = stops().toMutableList()
        list[2] = s("C", arr = "10:20:00", dep = "10:21:00", arrCancelled = true, depCancelled = true)
        val tl = timeline(list, "10:01:00")
        assertEquals("C, cancelled", RouteTimelineText.rowLabel(tl.rows[2], null))
    }

    @Test fun atStopRowLabel() {
        val tl = timeline(stops(listOf("A", "B")), "10:10:30")
        assertEquals("B, 11:10, train is here", RouteTimelineText.rowLabel(tl.rows[1], null))
    }

    @Test fun timesAreShownInLondonTime() {
        val tl = timeline(stops(), "09:00:00")
        assertEquals("11:10", RouteTimelineText.timeText(tl.rows[1], null)) // 10:10Z is 11:10 BST
        assertEquals(TimeText.clock(t("10:10:00")).plain, RouteTimelineText.timeText(tl.rows[1], null))
    }

    @Test fun destinationShowsTheEtaWhenItDiffersFromThePolledTime() {
        val tl = timeline(stops(), "10:01:00")
        val eta = t("10:34:00")
        val shown = RouteTimelineText.display(tl.rows[3], eta)
        assertEquals(eta, shown.time)
        assertEquals(4, shown.delayMinutes)
        assertEquals("D, expected 11:34, 4 minutes late, destination", RouteTimelineText.rowLabel(tl.rows[3], eta))
        // Same time as polled, or a non-destination row: unchanged.
        assertEquals(t("10:30:00"), RouteTimelineText.display(tl.rows[3], t("10:30:00")).time)
        assertEquals(t("10:20:00"), RouteTimelineText.display(tl.rows[2], eta).time)
        assertEquals(t("10:30:00"), RouteTimelineText.display(tl.rows[3], null).time)
    }

    @Test fun positionLabels() {
        assertEquals("Not left yet", RouteTimelineText.positionLabel(timeline(stops(), "09:50:00")))
        assertEquals("Train is between B and C (estimated)", RouteTimelineText.positionLabel(timeline(stops(listOf("A", "B")), "10:15:00")))
        assertEquals("At B (estimated)", RouteTimelineText.positionLabel(timeline(stops(listOf("A", "B")), "10:10:30")))
        assertNull(RouteTimelineText.positionLabel(timeline(stops(listOf("A", "B", "C", "D")), "10:40:00")))
    }

    @Test fun onItsWayToTheBoardingStation() {
        val list = listOf(s("X", dep = "09:40:00", arrived = true), s("A", arr = "10:00:00", dep = "10:01:00"), s("D", arr = "10:30:00"))
        val tl = timeline(list, "09:50:00")
        assertEquals("Train is on its way to A", RouteTimelineText.positionLabel(tl))
    }

    @Test fun noticeAndTimesAsOf() {
        var d = TrackingDisplay()
        assertNull(RouteTimelineText.notice(d))
        d = d.copy(feedLost = true, lastGoodAt = t("10:12:00"))
        assertEquals("Times as of 11:12", RouteTimelineText.notice(d))
        d = d.copy(lastGoodAt = null)
        assertEquals("Times as of the last update", RouteTimelineText.notice(d))
        d = d.copy(feedLost = false, destinationDropped = true)
        assertEquals("Times as of the last update", RouteTimelineText.notice(d))
        d = d.copy(cancelled = true)
        assertEquals("Train cancelled", RouteTimelineText.notice(d))
    }

    @Test fun routeChangedText() {
        assertEquals("Route changed", RouteTimelineText.ROUTE_CHANGED)
    }

    @Test fun collapseLineLabels() {
        assertEquals("1 stop passed", RouteTimelineText.collapseLabel(Item.Passed(1)))
        assertEquals("3 stops passed", RouteTimelineText.collapseLabel(Item.Passed(3)))
        assertEquals("1 more stop", RouteTimelineText.collapseLabel(Item.More(1)))
        assertEquals("4 more stops", RouteTimelineText.collapseLabel(Item.More(4)))
    }
}
