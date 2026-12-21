package com.trainalarm.app.ui

import com.trainalarm.app.planning.PlanWhen
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChosenWhenTest {
    private val day = Instant.parse("2026-07-01T00:00:00Z").toEpochMilli()   // what a DatePicker returns: UTC midnight

    private val now = Instant.parse("2026-06-01T10:00:00Z")

    @Test fun nowIgnoresThePickers() = assertEquals(PlanWhen.Now, chosenWhen(0, null, 8, 30, now))
    @Test fun leaveAtReadsTheChosenDayAndTimeInLondon() =
        assertEquals(PlanWhen.DepartAt(Instant.parse("2026-07-01T07:30:00Z")), chosenWhen(1, day, 8, 30, now))
    @Test fun arriveByUsesTheSameConversion() =
        assertEquals(PlanWhen.ArriveBy(Instant.parse("2026-07-01T07:30:00Z")), chosenWhen(2, day, 8, 30, now))
    @Test fun noDateMeansNoChoice() = assertNull(chosenWhen(1, null, 8, 30, now))

    @Test fun anEarlierTimeTodayIsClampedToNowToTheMinute() {
        val today = Instant.parse("2026-07-01T00:00:00Z").toEpochMilli()
        val at = Instant.parse("2026-07-01T09:20:45Z")   // 10:20 London; picked 08:00 London = 07:00Z is past
        assertEquals(PlanWhen.DepartAt(Instant.parse("2026-07-01T09:20:00Z")), chosenWhen(1, today, 8, 0, at))
        assertEquals(PlanWhen.ArriveBy(Instant.parse("2026-07-01T09:20:00Z")), chosenWhen(2, today, 8, 0, at))
    }
    @Test fun aLaterTimeTodayIsKept() {
        val today = Instant.parse("2026-07-01T00:00:00Z").toEpochMilli()
        val at = Instant.parse("2026-07-01T09:20:45Z")
        assertEquals(PlanWhen.DepartAt(Instant.parse("2026-07-01T10:00:00Z")), chosenWhen(1, today, 11, 0, at))
    }
}
