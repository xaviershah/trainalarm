package com.trainalarm.app.ui

import com.trainalarm.app.planning.PlanText
import com.trainalarm.app.planning.PlannedLeg
import com.trainalarm.app.tracking.ServiceBuilder
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackAvailabilityTest {
    private fun leg(time: String): PlannedLeg.Train {
        val dep = ServiceBuilder.time(time)
        return PlannedLeg.Train("WAT", "WOK", dep, dep.plusSeconds(1_200), "SWR", "Woking", "t")
    }
    private val now: Instant = ServiceBuilder.time("07:30:00")

    @Test fun readyOnTheDayOfTravel() {
        val a = TrackAvailability.of(leg("08:00:00"), now, null, true)
        assertEquals(TrackAvailability.Ready, a); assertTrue(a.isEnabled); assertNull(a.caption)
    }

    @Test fun anotherDayIsDisabledAndShowsTheDay() {
        val a = TrackAvailability.of(leg("08:00:00"), now.minusSeconds(3 * 86_400), null, true)
        assertTrue(a is TrackAvailability.NotToday)
        assertFalse((a as TrackAvailability.NotToday).dayLabel.isEmpty()); assertFalse(a.isEnabled)
        assertTrue(a.caption!!.contains(PlanText.LEG_NOT_TODAY))
    }

    @Test fun coolingDownShowsTheRemainingSeconds() {
        val a = TrackAvailability.of(leg("08:00:00"), now, now.plusMillis(12_200), false)
        assertEquals(TrackAvailability.CoolingDown(13), a); assertEquals("Try again in 13 s.", a.caption); assertFalse(a.isEnabled)
    }

    @Test fun aPastCooldownOrABusyMatcher() {
        assertEquals(TrackAvailability.Ready, TrackAvailability.of(leg("08:00:00"), now, now.minusSeconds(1), true))
        val busy = TrackAvailability.of(leg("08:00:00"), now, null, false)
        assertEquals(TrackAvailability.Busy, busy); assertFalse(busy.isEnabled); assertEquals(PlanText.FINDING_TRAIN, busy.caption)
    }

    @Test fun blockedUntilExactlyNowIsReady() =
        assertEquals(TrackAvailability.Ready, TrackAvailability.of(leg("08:00:00"), now, now, true))

    @Test fun notTodayWinsOverACooldown() {
        val a = TrackAvailability.of(leg("08:00:00"), now.minusSeconds(3 * 86_400), now.minusSeconds(3 * 86_400).plusSeconds(30), false)
        assertTrue(a is TrackAvailability.NotToday)
    }
}
