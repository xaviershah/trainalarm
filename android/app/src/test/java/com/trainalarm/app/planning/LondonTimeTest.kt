package com.trainalarm.app.planning

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LondonTimeTest {
    @Test fun winterIsTheSameWallClock() = assertEquals(Instant.parse("2026-12-23T08:30:00Z"), LondonTime.instant(2026, 12, 23, 8, 30))
    @Test fun summerSubtractsTheBstHour() = assertEquals(Instant.parse("2026-07-01T07:30:00Z"), LondonTime.instant(2026, 7, 1, 8, 30))
    @Test fun theSpringForwardGapMovesForward() = assertEquals(Instant.parse("2027-03-28T01:30:00Z"), LondonTime.instant(2027, 3, 28, 1, 30))
    @Test fun theAutumnOverlapTakesTheFirstOccurrence() = assertEquals(Instant.parse("2026-10-25T00:30:00Z"), LondonTime.instant(2026, 10, 25, 1, 30))
    @Test fun sameDayUsesTheLondonCalendar() {
        assertTrue(LondonTime.sameDay(Instant.parse("2026-06-23T23:30:00Z"), Instant.parse("2026-06-24T10:00:00Z")))
        assertFalse(LondonTime.sameDay(Instant.parse("2026-06-23T22:30:00Z"), Instant.parse("2026-06-24T10:00:00Z")))
    }
}
