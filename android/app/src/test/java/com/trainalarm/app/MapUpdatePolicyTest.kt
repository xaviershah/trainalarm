package com.trainalarm.app

import com.trainalarm.app.tracking.Coordinate
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapUpdatePolicyTest {
    private val a = Coordinate(51.5, -0.1)
    private val b = Coordinate(52.0, -0.2)
    private val c = Coordinate(52.5, -0.3)
    private val t0 = Instant.ofEpochSecond(1_000_000)

    private fun map(state: RouteTimeline.RowState = RouteTimeline.RowState.NEXT, bounds: CoordinateBounds? = null) =
        RouteMap(listOf(a, b), listOf(MapStop(0, a, state, false)), null, bounds)

    @Test fun routeReplacedFirstTimeButNotWhenIdentical() {
        val p = MapUpdatePolicy()
        assertTrue(p.shouldReplaceRoute(map()))
        assertFalse(p.shouldReplaceRoute(map()))
    }

    @Test fun routeReplacedWhenAStopStateChanges() {
        val p = MapUpdatePolicy()
        p.shouldReplaceRoute(map(RouteTimeline.RowState.NEXT))
        assertTrue(p.shouldReplaceRoute(map(RouteTimeline.RowState.PASSED)))
    }

    @Test fun routeReplacedAgainAfterReset() {
        val p = MapUpdatePolicy()
        p.shouldReplaceRoute(map())
        p.reset()
        assertTrue(p.shouldReplaceRoute(map()))
    }

    @Test fun trainMovesFirstThenThrottlesToFiveSeconds() {
        val p = MapUpdatePolicy()
        assertTrue(p.shouldMoveTrain(a, t0))
        assertFalse(p.shouldMoveTrain(b, t0.plusSeconds(3)))
        assertTrue(p.shouldMoveTrain(b, t0.plusSeconds(5)))
    }

    @Test fun trainDoesNotMoveOnAnUnchangedCoordinate() {
        val p = MapUpdatePolicy()
        p.shouldMoveTrain(a, t0)
        assertFalse(p.shouldMoveTrain(a, t0.plusSeconds(60)))
    }

    @Test fun trainRemovalAndReturnAreNotThrottled() {
        val p = MapUpdatePolicy()
        p.shouldMoveTrain(a, t0)
        assertTrue(p.shouldMoveTrain(null, t0.plusSeconds(1)))
        assertFalse(p.shouldMoveTrain(null, t0.plusSeconds(2)))
        assertTrue(p.shouldMoveTrain(c, t0.plusSeconds(3)))
    }

    @Test fun refitOnlyForNewBounds() {
        val p = MapUpdatePolicy()
        val one = CoordinateBounds(a, b)
        val two = CoordinateBounds(a, c)
        assertTrue(p.shouldRefit(one))
        assertFalse(p.shouldRefit(one))
        assertTrue(p.shouldRefit(two))
    }

    @Test fun nilBoundsNeverRefit() {
        assertFalse(MapUpdatePolicy().shouldRefit(null))
    }

    @Test fun resetReenablesTrainAndRefitToo() {
        val p = MapUpdatePolicy()
        val bounds = CoordinateBounds(a, b)
        p.shouldReplaceRoute(map()); p.shouldMoveTrain(a, t0); p.shouldRefit(bounds)
        p.reset()
        assertTrue(p.shouldReplaceRoute(map()))
        assertTrue(p.shouldMoveTrain(a, t0.plusSeconds(1)))
        assertTrue(p.shouldRefit(bounds))
    }

    @Test fun resetSourcesRedrawsButKeepsTheCamera() {
        val p = MapUpdatePolicy()
        val bounds = CoordinateBounds(a, b)
        p.shouldReplaceRoute(map()); p.shouldMoveTrain(a, t0); p.shouldRefit(bounds)
        p.resetSources()   // a theme change reloads the style
        assertTrue(p.shouldReplaceRoute(map()))
        assertTrue(p.shouldMoveTrain(a, t0.plusSeconds(1)))
        assertFalse("a theme change must not discard the user's pan or zoom", p.shouldRefit(bounds))
        assertTrue("a changed route still refits", p.shouldRefit(CoordinateBounds(a, c)))
    }
}

class MapGraceTest {
    private val a = Coordinate(51.5, -0.1)
    private val b = Coordinate(52.0, -0.2)
    private val t0 = Instant.ofEpochSecond(1_000_000)
    private val good = RouteMap(listOf(a, b), emptyList(), null, CoordinateBounds(a, b))
    private val unmappable = RouteMap(listOf(a), emptyList(), null, null)

    @Test fun currentRouteWinsWhenItCanBeDrawn() {
        assertEquals(good, MapGrace.shown(good, null, null, t0))
    }

    @Test fun lastGoodRouteIsKeptForThreeSecondsOfGap() {
        assertEquals(good, MapGrace.shown(null, good, t0, t0.plusSeconds(3)))
        assertEquals(good, MapGrace.shown(unmappable, good, t0, t0.plusSeconds(1)))
    }

    @Test fun mapHidesAfterTheGraceOrWhenThereWasNeverARoute() {
        assertNull(MapGrace.shown(null, good, t0, t0.plusMillis(3500)))
        assertNull(MapGrace.shown(null, null, null, t0))
    }
}
