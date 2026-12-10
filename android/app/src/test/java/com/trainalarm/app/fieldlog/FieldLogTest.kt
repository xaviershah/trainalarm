package com.trainalarm.app.fieldlog

import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.RttResponseInfo
import com.trainalarm.app.tracking.EtaSource
import com.trainalarm.app.tracking.FailureKind
import com.trainalarm.app.tracking.LocationFix
import com.trainalarm.app.tracking.TrackerEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.Instant

class FieldLogTest {
    @get:Rule val folder = TemporaryFolder()
    private val t0 = Instant.parse("2026-12-07T14:33:27Z")
    private fun file() = File(folder.root, "field-log.txt")
    private fun makeLog(max: Int = 500) = FieldLog(file(), max) { t0 }
    private fun fileLines() = file().readText().split("\n").filter { it.isNotEmpty() }

    @Test fun appendsStampedLinesToTheFileImmediately() {
        makeLog().log("poll ok id=x stops=3")
        assertEquals(listOf("2026-12-07T14:33:27Z poll ok id=x stops=3"), fileLines())
    }

    @Test fun rotation_keepsTheNewestLines() {
        val log = makeLog(500)
        for (i in 1..505) log.log("line $i")
        val lines = fileLines()
        assertEquals(500, lines.size)
        assertTrue(lines.first().endsWith("line 6"))
        assertTrue(lines.last().endsWith("line 505"))
    }

    @Test fun lines_surviveARestart() {
        val first = makeLog(3)
        for (i in 1..4) first.log("line $i")
        val second = makeLog(3)
        second.log("line 5")
        assertEquals(listOf("line 3", "line 4", "line 5"), fileLines().map { it.drop(21) })
        assertEquals(3, second.contents().split("\n").size)
    }

    @Test fun neverWritesATokenABearerOrAQueryString() {
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4In0.c2lnbmF0dXJl"
        makeLog().log("failed https://data.rtt.io/gb-nr/location?code=KGX&timeFrom=2026 with Bearer $jwt and $jwt")
        val text = file().readText()
        assertFalse(text.contains("eyJ")); assertFalse(text.contains("code=KGX")); assertFalse(text.contains("timeFrom"))
        assertEquals(1, fileLines().size)
        assertTrue(text.contains("[token]")); assertTrue(text.contains("[query]"))
    }

    @Test fun bearerRedaction_isCaseInsensitive() {
        assertEquals("auth Bearer [token] and Bearer [token]", FieldLogFormat.sanitize("auth bearer abc and BEARER def"))
    }

    @Test fun loggingToAMissingDirectory_doesNotThrowAndKeepsTheLineInMemory() {
        val log = FieldLog(File(folder.root, "nope/deeper/field-log.txt"), 500) { t0 }
        log.log("still here")
        assertTrue(log.contents().contains("still here"))
    }

    @Test fun loggingToAnUnwritableTarget_doesNotThrow() {
        val asDirectory = File(folder.root, "is-a-dir").also { it.mkdirs() }
        val log = FieldLog(asDirectory, 2) { t0 }
        for (i in 1..4) log.log("line $i")
        log.clear()
        log.log("after")
        assertTrue(log.contents().contains("after"))
    }

    @Test fun loggingStillWorks_afterClear() {
        val log = makeLog()
        log.log("one"); log.clear(); log.log("two")
        assertEquals(listOf("2026-12-07T14:33:27Z two"), fileLines())
    }

    @Test fun rotation_leavesExactlyTheNewestLinesAndNoTempFile() {
        val log = makeLog(3)
        for (i in 1..7) log.log("line $i")
        assertEquals(listOf("line 5", "line 6", "line 7"), fileLines().map { it.drop(21) })
        assertEquals(listOf("field-log.txt"), folder.root.list()!!.toList())
    }

    @Test fun nonFiniteNumbers_doNotCrashTheFormat() {
        assertEquals("event etaEstimated eta=2026-12-07T14:33:27Z source=gpsPace staleness=0s rescheduled=true",
            FieldLogFormat.event(TrackerEvent.EtaEstimated(t0, EtaSource.GPS_PACE, Double.NaN, true)))
    }

    @Test fun aNewlineInsideALine_doesNotSplitIt() {
        makeLog().log("a\nb\r\nc")
        assertEquals(1, fileLines().size)
    }

    @Test fun clear_emptiesTheFile() {
        val log = makeLog(); log.log("x"); log.clear()
        assertEquals("", log.contents()); assertEquals("", file().readText())
    }

    @Test fun httpLine_hasStatusAndRemainingCountsAndNothingElse() {
        val info = RttResponseInfo("/gb-nr/service", 200, mapOf(
            "x-ratelimit-remaining-minute" to "7", "x-ratelimit-remaining-hour" to "97", "x-ratelimit-remaining-day" to "997",
            "x-ratelimit-remaining-week" to "9997", "set-cookie" to "secret", "authorization" to "Bearer nope"))
        assertEquals("http path=/gb-nr/service status=200 rl-min=7 rl-hour=97 rl-day=997 rl-week=9997 retry-after=-", FieldLogFormat.http(info))
    }

    @Test fun eventLines_coverEveryTrackerEvent() {
        val a = t0; val b = t0.plusSeconds(60)
        assertEquals("event etaChanged old=- new=2026-12-07T14:33:27Z fireAt=2026-12-07T14:34:27Z",
            FieldLogFormat.event(TrackerEvent.EtaChanged(null, a, b)))
        assertEquals("event feedLost lastGood=2026-12-07T14:33:27Z kind=http(429)",
            FieldLogFormat.event(TrackerEvent.FeedLost(a, FailureKind.Http(429))))
        assertEquals("event etaEstimated eta=2026-12-07T14:33:27Z source=gpsPace staleness=90s rescheduled=true",
            FieldLogFormat.event(TrackerEvent.EtaEstimated(a, EtaSource.GPS_PACE, 90.0, true)))
        assertEquals("event feedRecovered outage=120s freshEta=2026-12-07T14:33:27Z delta=-30s",
            FieldLogFormat.event(TrackerEvent.FeedRecovered(120.0, a, -30.0)))
        assertEquals("event arrived at=2026-12-07T14:33:27Z", FieldLogFormat.event(TrackerEvent.Arrived(a)))
        assertEquals("event destinationLost at=2026-12-07T14:33:27Z", FieldLogFormat.event(TrackerEvent.DestinationLost(a)))
        assertEquals("event serviceCancelled at=2026-12-07T14:33:27Z", FieldLogFormat.event(TrackerEvent.ServiceCancelled(a)))
        assertEquals("event destinationRestored newEta=-", FieldLogFormat.event(TrackerEvent.DestinationRestored(null)))
        assertEquals("event alarmSchedulingFailed fireAt=2026-12-07T14:34:27Z message=denied",
            FieldLogFormat.event(TrackerEvent.AlarmSchedulingFailed(b, "denied")))
    }

    @Test fun fixLine_showsAccuracyAgeAndUsability() {
        assertEquals("fix accuracy=12m age=3s usable=true",
            FieldLogFormat.fix(LocationFix(51.5, -0.1, t0.minusSeconds(3), 12.0), t0, 200.0, 135.0))
        assertEquals("fix accuracy=500m age=300s usable=false",
            FieldLogFormat.fix(LocationFix(51.5, -0.1, t0.minusSeconds(300), 500.0), t0, 200.0, 135.0))
        assertEquals("fix none", FieldLogFormat.fix(null, t0, 200.0, 135.0))
        assertEquals("fix accuracy=invalid age=3s usable=false",
            FieldLogFormat.fix(LocationFix(51.5, -0.1, t0.minusSeconds(3), Double.POSITIVE_INFINITY), t0, 200.0, 135.0))
        assertEquals("fix accuracy=invalid age=3s usable=false",
            FieldLogFormat.fix(LocationFix(51.5, -0.1, t0.minusSeconds(3), Double.NaN), t0, 200.0, 135.0))
    }

    @Test fun delay_isWholeMinutesOrDashWhenUnknown() {
        assertEquals("7m", FieldLogFormat.delay(t0.plusSeconds(420), t0))
        assertEquals("-1m", FieldLogFormat.delay(t0.minusSeconds(60), t0))
        assertEquals("-", FieldLogFormat.delay(null, t0))
        assertEquals("-", FieldLogFormat.delay(t0, null))
    }

    @Test fun providerErrorNames() {
        assertEquals("http(400)", FieldLogFormat.providerError(ProviderError.Http(400)))
        assertEquals("network", FieldLogFormat.providerError(ProviderError.Network("x")))
        assertEquals("http(429)", FieldLogFormat.providerError(ProviderError.RateLimited(30)))
        assertEquals("malformed", FieldLogFormat.providerError(ProviderError.Malformed("x")))
        assertEquals("other", FieldLogFormat.providerError(IOException("x")))
    }
}
