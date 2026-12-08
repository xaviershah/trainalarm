package com.trainalarm.app.tracking

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class PollCadenceTest {
    private val now = Instant.ofEpochSecond(1_000_000)
    private fun interval(minutesToFire: Double?): Double =
        PollCadence.interval(60.0, minutesToFire?.let { now.plusMillis((it * 60_000).toLong()) }, now)

    @Test
    fun moreThanAnHourGivesTheSlowestCadence() {
        assertEquals(180.0, interval(60.01), 0.0)
        assertEquals(180.0, interval(300.0), 0.0)
    }

    @Test
    fun twentyToSixtyMinutesInclusiveGivesNinetySeconds() {
        assertEquals(90.0, interval(60.0), 0.0)
        assertEquals(90.0, interval(40.0), 0.0)
        assertEquals(90.0, interval(20.0), 0.0)
    }

    @Test
    fun underTwentyMinutesGivesTheBase() {
        assertEquals(60.0, interval(19.99), 0.0)
        assertEquals(60.0, interval(1.0), 0.0)
    }

    @Test
    fun nilOrPastGivesTheBase() {
        assertEquals(60.0, interval(null), 0.0)
        assertEquals(60.0, interval(0.0), 0.0)
        assertEquals(60.0, interval(-30.0), 0.0)
    }

    @Test
    fun backoffStartsAtTheIntervalDoublesAndCapsAtSixHundred() {
        val waits = (1..6).map { PollCadence.rateLimitedWait(90.0, it, null) }
        assertEquals(listOf(90.0, 180.0, 360.0, 600.0, 600.0, 600.0), waits)
    }

    @Test
    fun retryAfterWinsWhenLongerAndIsHonouredUpTo900() {
        assertEquals(120.0, PollCadence.rateLimitedWait(60.0, 1, 120.0), 0.0)
        assertEquals(900.0, PollCadence.rateLimitedWait(60.0, 1, 900.0), 0.0)
        assertEquals(240.0, PollCadence.rateLimitedWait(60.0, 3, 30.0), 0.0)
    }
}
