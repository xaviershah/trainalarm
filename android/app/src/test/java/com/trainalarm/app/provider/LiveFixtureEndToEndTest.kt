package com.trainalarm.app.provider

import com.trainalarm.app.tracking.AlarmAction
import com.trainalarm.app.tracking.JourneyMonitor
import com.trainalarm.app.tracking.TrackerConfig
import com.trainalarm.app.tracking.TrackerPlan
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Live fixture (captured 2026-12-07, spec §2) through the real mapper and the real monitor. */
class LiveFixtureEndToEndTest {
    private fun liveService() = RttMapper.fullService(
        JSONObject(javaClass.getResourceAsStream("/fixtures/gb-nr-live-service.json")!!.bufferedReader().readText()).getJSONObject("service")
    )

    @Test
    fun theLiveService_givesTheForecastEtaAndAnAlarmTenMinutesBefore() {
        val service = liveService()
        val kgx = service.journey.stops.last()
        assertEquals("KGX", kgx.station.id)
        assertEquals(Instant.parse("2026-12-07T14:32:00Z"), kgx.scheduledArrival)
        assertEquals(Instant.parse("2026-12-07T14:39:00Z"), kgx.estimatedArrival)
        assertFalse(kgx.hasArrived)
        assertNull(service.journey.stops.first().scheduledArrival)       // the origin only has a departure

        val plan = TrackerPlan("KLN", "KGX", null, TrackerConfig(leadTime = 600.0))
        val step = JourneyMonitor(plan).start(service, Instant.parse("2026-12-07T12:00:00Z"))
        val action = step.action
        assertTrue("expected a schedule, got $action", action is AlarmAction.Schedule)
        // the 14:39 forecast, not the 14:32 timetable, minus 10 minutes
        assertEquals(Instant.parse("2026-12-07T14:29:00Z"), (action as AlarmAction.Schedule).fireAt)
    }
}
