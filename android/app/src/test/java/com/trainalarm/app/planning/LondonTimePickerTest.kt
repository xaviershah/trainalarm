package com.trainalarm.app.planning

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LondonTimePickerTest {
    private fun millis(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun winterIsTheSameWallClock() =
        assertEquals(Instant.parse("2026-12-23T08:30:00Z"), LondonTime.pickerInstant(millis("2026-12-23T00:00:00Z"), 8, 30))
    @Test fun summerSubtractsTheBstHour() =
        assertEquals(Instant.parse("2026-07-01T07:30:00Z"), LondonTime.pickerInstant(millis("2026-07-01T00:00:00Z"), 8, 30))
    @Test fun theSpringForwardGapMovesForward() =
        assertEquals(Instant.parse("2027-03-28T01:30:00Z"), LondonTime.pickerInstant(millis("2027-03-28T00:00:00Z"), 1, 30))
    @Test fun theAutumnOverlapTakesTheFirstOccurrence() =
        assertEquals(Instant.parse("2026-10-25T00:30:00Z"), LondonTime.pickerInstant(millis("2026-10-25T00:00:00Z"), 1, 30))
    @Test fun lateEveningStaysOnTheChosenDay() =
        assertEquals(Instant.parse("2026-07-01T22:45:00Z"), LondonTime.pickerInstant(millis("2026-07-01T00:00:00Z"), 23, 45))

    @Test fun onlyDaysFromTodayToTheHorizonAreSelectable() {
        val today = LocalDate.of(2026, 12, 21)
        fun selectable(day: LocalDate) = LondonTime.isSelectablePickerDay(day.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(), today)
        assertFalse(selectable(today.minusDays(1)))
        assertTrue(selectable(today))
        assertTrue(selectable(today.plusDays(PlanConfig.MAX_DAYS_AHEAD.toLong())))
        assertFalse(selectable(today.plusDays(PlanConfig.MAX_DAYS_AHEAD + 1L)))
    }
}
