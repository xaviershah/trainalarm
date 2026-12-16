package com.trainalarm.app

import com.trainalarm.app.RouteTimeline.RowState
import com.trainalarm.app.model.Station
import com.trainalarm.app.model.Stop
import com.trainalarm.app.model.StopDisplay
import com.trainalarm.app.tracking.Coordinate
import com.trainalarm.app.tracking.ServiceBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class RouteMapModelTest {
    private fun stop(
        id: String, lat: Double, lon: Double, arr: String? = null, dep: String? = null,
        arrived: Boolean = false, display: StopDisplay? = StopDisplay.CALL
    ) = Stop(Station(id, id, lat, lon), arr?.let(ServiceBuilder::time), dep?.let(ServiceBuilder::time), null, null, displayAs = display, hasArrived = arrived)

    private fun make(
        stops: List<Stop>, now: String, from: String? = null, to: String? = null, display: TrackingDisplay = TrackingDisplay()
    ): RouteMap? = RouteMapModel.make(stops, from ?: stops.first().station.id, to ?: stops.last().station.id, ServiceBuilder.time(now), display)

    /** A(51,-1) -> B(51,0) -> C PASS (52,0) -> D(52,1). B departs 08:11, D arrives 08:30. B has been reached. */
    private val passRoute: List<Stop>
        get() = listOf(
            stop("A", 51.0, -1.0, dep = "08:00:00"), stop("B", 51.0, 0.0, arr = "08:10:00", dep = "08:11:00", arrived = true),
            stop("C", 52.0, 0.0, display = StopDisplay.PASS), stop("D", 52.0, 1.0, arr = "08:30:00")
        )

    private fun c(lat: Double, lon: Double) = Coordinate(lat, lon)

    @Test fun lineIncludesPassStopsButStopsListSkipsThem() {
        val map = make(passRoute, now = "08:15:45")!!
        assertEquals(listOf(c(51.0, -1.0), c(51.0, 0.0), c(52.0, 0.0), c(52.0, 1.0)), map.line)
        assertEquals(listOf(0, 1, 2), map.stops.map { it.index })
        assertEquals(listOf(c(51.0, -1.0), c(51.0, 0.0), c(52.0, 1.0)), map.stops.map { it.coordinate })
        assertEquals(listOf(false, false, true), map.stops.map { it.isDestination })
        assertEquals(listOf(RowState.PASSED, RowState.PASSED, RowState.NEXT), map.stops.map { it.state })
    }

    @Test fun aStopWithoutCoordinatesIsSkippedAndTheLineContinues() {
        val stops = passRoute.toMutableList()
        stops[1] = stop("B", 0.0, 0.0, arr = "08:10:00", dep = "08:11:00", arrived = true)
        val map = make(stops, now = "08:15:45")!!
        assertEquals(listOf(c(51.0, -1.0), c(52.0, 0.0), c(52.0, 1.0)), map.line)
        assertEquals(listOf(0, 2), map.stops.map { it.index })
        assertNull(map.train) // the train is between B and D and B has no coordinate
    }

    @Test fun trainBetweenStopsIsPlacedAlongThePolylineNotTheChord() {
        // fraction 0.25 of B->D; the path B->C->D is 1.0 + 0.6157 long (cos 52 deg), so 0.25 is 0.4039 along B->C.
        val train = make(passRoute, now = "08:15:45")?.train
        assertNotNull(train)
        assertEquals(51.4039, train!!.latitude, 0.001)
        assertEquals(0.0, train.longitude, 0.001) // a chord point would be (51.25, 0.25)
    }

    @Test fun nilFractionPlacesTheTrainAtTheMiddleOfTheStretch() {
        val stops = passRoute.toMutableList()
        stops[3] = stop("D", 52.0, 1.0) // no times at D: the fraction is null
        val train = make(stops, now = "08:12:00")?.train
        assertNotNull(train)
        assertEquals(51.8079, train!!.latitude, 0.001) // half of 1.6157 is 0.8079 along B->C
        assertEquals(0.0, train.longitude, 0.001)
    }

    @Test fun noTrainWhenCancelledFeedLostOrDestinationDropped() {
        for (display in listOf(TrackingDisplay(cancelled = true), TrackingDisplay(feedLost = true), TrackingDisplay(destinationDropped = true))) {
            val map = make(passRoute, now = "08:15:45", display = display)!!
            assertNull(map.train)
            assertEquals(4, map.line.size)
        }
    }

    @Test fun beforeBoardingPlacesTheTrainAtBoardingOnlyWhenItIsOnItsWay() {
        val route = listOf(
            stop("X", 50.0, -2.0, dep = "07:50:00", arrived = true), stop("A", 51.0, -1.0, arr = "08:00:00", dep = "08:01:00"),
            stop("B", 51.0, 0.0, arr = "08:10:00", dep = "08:11:00"), stop("D", 52.0, 1.0, arr = "08:30:00")
        )
        assertEquals(c(51.0, -1.0), make(route, now = "07:55:00", from = "A", to = "D")!!.train)
        val notYet = route.toMutableList()
        notYet[0] = stop("X", 50.0, -2.0, dep = "07:50:00")
        assertNull(make(notYet, now = "07:55:00", from = "A", to = "D")!!.train)
    }

    @Test fun arrivedPlacesTheTrainAtTheDestination() {
        val stops = passRoute.toMutableList()
        stops[3] = stop("D", 52.0, 1.0, arr = "08:30:00", arrived = true)
        assertEquals(c(52.0, 1.0), make(stops, now = "08:31:00")!!.train)
    }

    @Test fun atStopPlacesTheTrainAtThatStop() {
        assertEquals(c(51.0, 0.0), make(passRoute, now = "08:10:30")!!.train)
    }

    @Test fun repeatedStationIdOnALoopKeepsBothStopsByRowIndex() {
        val loop = listOf(
            stop("A", 51.0, -1.0, dep = "08:00:00"), stop("B", 51.0, 0.0, arr = "08:10:00", dep = "08:11:00"),
            stop("C", 52.0, 0.0, arr = "08:20:00", dep = "08:21:00"), stop("B", 51.0, 0.0, arr = "08:30:00", dep = "08:31:00"),
            stop("D", 52.0, 1.0, arr = "08:40:00")
        )
        val map = make(loop, now = "07:00:00")!!
        assertEquals(listOf(0, 1, 2, 3, 4), map.stops.map { it.index })
        assertEquals(2, map.stops.count { it.coordinate == c(51.0, 0.0) })
    }

    @Test fun boundsArePaddedTenPercent() {
        val b = make(passRoute, now = "08:15:45")!!.bounds!!
        assertEquals(50.9, b.southWest.latitude, 1e-9); assertEquals(52.1, b.northEast.latitude, 1e-9)
        assertEquals(-1.2, b.southWest.longitude, 1e-9); assertEquals(1.2, b.northEast.longitude, 1e-9)
    }

    @Test fun boundsHaveAMinimumSpanForTwoNearlyIdenticalPoints() {
        val stops = listOf(stop("A", 51.0, 0.0, dep = "08:00:00"), stop("D", 51.0001, 0.0001, arr = "08:10:00"))
        val b = make(stops, now = "07:59:00")!!.bounds!!
        assertTrue(b.northEast.latitude - b.southWest.latitude >= 0.005)
        assertTrue(b.northEast.longitude - b.southWest.longitude >= 0.005)
    }

    @Test fun boundsAreNilWithFewerThanTwoCoordinates() {
        val stops = listOf(stop("A", 51.0, -1.0, dep = "08:00:00"), stop("B", 0.0, 0.0, arr = "08:10:00", dep = "08:11:00"), stop("D", 0.0, 0.0, arr = "08:30:00"))
        val map = make(stops, now = "07:59:00")!!
        assertEquals(listOf(c(51.0, -1.0)), map.line)
        assertNull(map.bounds)
    }

    @Test fun atStopOrArrivedOnAStationWithoutACoordinateGivesNoTrain() {
        var stops = passRoute.toMutableList()
        stops[1] = stop("B", 0.0, 0.0, arr = "08:10:00", dep = "08:11:00", arrived = true)
        assertNull(make(stops, now = "08:10:30")!!.train) // atStop B
        stops = passRoute.toMutableList()
        stops[3] = stop("D", 0.0, 0.0, arr = "08:30:00", arrived = true)
        assertNull(make(stops, now = "08:31:00")!!.train) // arrived at D
    }

    private fun at(iso: String): Instant = Instant.parse(iso)
    private fun dated(id: String, lat: Double, lon: Double, arr: String? = null, dep: String? = null, arrived: Boolean = false) =
        Stop(Station(id, id, lat, lon), arr?.let(::at), dep?.let(::at), null, null, displayAs = StopDisplay.CALL, hasArrived = arrived)

    @Test fun aRouteAcrossMidnightPlacesTheTrainByElapsedTime() {
        // B leaves 23:55, D arrives 00:20 next day; at 00:07:30 the train is exactly halfway: longitude 0.5.
        val stops = listOf(
            dated("A", 51.0, -1.0, dep = "2026-09-13T23:50:00Z"),
            dated("B", 51.0, 0.0, arr = "2026-09-13T23:54:00Z", dep = "2026-09-13T23:55:00Z", arrived = true),
            dated("D", 51.0, 1.0, arr = "2026-09-14T00:20:00Z")
        )
        val train = RouteMapModel.make(stops, "A", "D", at("2026-09-14T00:07:30Z"), TrackingDisplay())?.train
        assertNotNull(train)
        assertEquals(51.0, train!!.latitude, 0.001); assertEquals(0.5, train.longitude, 0.001)
    }

    @Test fun aRouteAcrossTheAutumnClockChangeUsesRealInstants() {
        // UK clocks go back at 01:00 UTC on 2026-10-25. B leaves 00:50Z, D arrives 01:30Z; at 01:10Z the train is halfway.
        val stops = listOf(
            dated("A", 51.0, -1.0, dep = "2026-10-25T00:40:00Z"),
            dated("B", 51.0, 0.0, arr = "2026-10-25T00:49:00Z", dep = "2026-10-25T00:50:00Z", arrived = true),
            dated("D", 51.0, 1.0, arr = "2026-10-25T01:30:00Z")
        )
        val train = RouteMapModel.make(stops, "A", "D", at("2026-10-25T01:10:00Z"), TrackingDisplay())?.train
        assertNotNull(train)
        assertEquals(0.5, train!!.longitude, 0.001)
    }

    @Test fun twoStationsAtTheSameCoordinateGiveTheMinimumSpan() {
        val stops = listOf(stop("A", 51.0, 0.0, dep = "08:00:00"), stop("D", 51.0, 0.0, arr = "08:10:00"))
        val b = make(stops, now = "07:59:00")!!.bounds!!
        assertTrue(b.northEast.latitude - b.southWest.latitude >= 0.005)
        assertTrue(b.northEast.longitude - b.southWest.longitude >= 0.005)
    }

    @Test fun nilWhenTheTimelineCannotBeMade() {
        assertNull(make(passRoute, now = "08:15:45", from = "D", to = "A"))
    }
}
