package com.trainalarm.app.provider

import com.trainalarm.app.model.Service
import com.trainalarm.app.model.Station
import com.trainalarm.app.model.StopDisplay
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests RttMapper against a fixture built from RTT's real, verified schema
 * (docs/spec.md §3) - not a live call. If this fixture ever stops matching
 * the real API, that's a signal to re-check the schema, not to loosen
 * these assertions.
 */
class RttMapperTest {

    private fun loadFixture(name: String): JSONObject {
        val stream = javaClass.getResourceAsStream("/fixtures/$name")
            ?: error("Fixture $name not found on test classpath")
        return JSONObject(stream.bufferedReader().readText())
    }

    @Test
    fun fullService_parsesCompleteCallingPattern() {
        val fixture = loadFixture("gb-nr-service.json")
        val service = RttMapper.fullService(fixture.getJSONObject("service"))

        assertEquals("gb-nr:L01525:2026-09-13", service.id)
        assertEquals("South Western Railway", service.operatorName)
        assertEquals("WAT", service.journey.origin.id)
        assertEquals("BSK", service.journey.destination.id)
        assertEquals(3, service.journey.stops.size)
    }

    @Test
    fun fullService_prefersLiveEstimateOverSchedule() {
        val fixture = loadFixture("gb-nr-service.json")
        val service = RttMapper.fullService(fixture.getJSONObject("service"))

        val woking = service.journey.stops[1]
        assertEquals(Instant.parse("2026-09-13T08:23:00Z"), woking.scheduledArrival)
        assertEquals(Instant.parse("2026-09-13T08:27:00Z"), woking.estimatedArrival)
    }

    @Test
    fun fullService_destinationStopResolvesFromCallingPattern() {
        val fixture = loadFixture("gb-nr-service.json")
        val service = RttMapper.fullService(fixture.getJSONObject("service"))

        val destinationStop = service.journey.destinationStop
        assertEquals("BSK", destinationStop?.station?.id)
        // realtimeEstimate is the only live field present for this stop -
        // bestRealtime must fall through to it, not just realtimeActual/Forecast.
        assertEquals(Instant.parse("2026-09-13T08:52:00Z"), destinationStop?.estimatedArrival)
    }

    @Test
    fun fullService_noStopsAreCancelledInHappyPathFixture() {
        val fixture = loadFixture("gb-nr-service.json")
        val service = RttMapper.fullService(fixture.getJSONObject("service"))
        assertFalse(service.journey.stops.any { it.isCancelled })
    }

    @Test
    fun fullService_allStopsCancelledWhenServiceIsCancelled() {
        val fixture = loadFixture("gb-nr-service-cancelled.json")
        val service = RttMapper.fullService(fixture.getJSONObject("service"))

        assertEquals(3, service.journey.stops.size)
        assertTrue(service.journey.stops.all { it.isCancelled })
        // Cancelled stops still carry their scheduled times - a cancelled
        // service is not the same as "no data", the alarm/tracking layer
        // needs the schedule to know what was supposed to happen.
        assertEquals(
            Instant.parse("2026-09-13T09:47:00Z"),
            service.journey.destinationStop?.scheduledArrival
        )
        // No realtime fields are present on a cancelled stop in this fixture.
        assertEquals(null, service.journey.destinationStop?.estimatedArrival)
    }

    @Test(expected = ProviderError.Malformed::class)
    fun fullService_throwsOnMissingLocationsField() {
        // A malformed/incomplete response (missing "locations" entirely)
        // must fail loudly, not silently produce an empty or wrong journey.
        val fixture = loadFixture("gb-nr-service-malformed.json")
        RttMapper.fullService(fixture.getJSONObject("service"))
    }

    @Test
    fun fullService_destinationStopIsNullWhenServiceTerminatesEarly() {
        // The service's "destination" field still says Basingstoke, but the
        // calling pattern only reaches Woking (TERMINATES) - models a real
        // early-termination/diversion case from docs/spec.md §4.
        val fixture = loadFixture("gb-nr-service-destination-dropped.json")
        val service = RttMapper.fullService(fixture.getJSONObject("service"))

        assertEquals("BSK", service.journey.destination.id)
        assertEquals(2, service.journey.stops.size)
        assertEquals(null, service.journey.destinationStop)
    }

    @Test
    fun liveBoard_mapsToRealDates() {
        val json = loadFixture("gb-nr-live-board.json")
        val kgx = Station("KGX", "London Kings Cross", 0.0, 0.0)
        val arr = json.getJSONArray("services")
        val services = (0 until arr.length()).map { RttMapper.serviceSummary(arr.getJSONObject(it), kgx) }
        assertEquals(8, services.size)
        for (service in services) {
            val stop = service.journey.stops[0]
            assertTrue("no scheduled time for ${service.id}", stop.scheduledArrival != null || stop.scheduledDeparture != null)
        }
    }

    private fun meta(vararg pairs: Pair<String, String?>): JSONObject =
        JSONObject().put("platform", JSONObject().also { o -> pairs.forEach { (k, v) -> o.put(k, v ?: JSONObject.NULL) } })

    @Test
    fun platform_prefersActualThenForecastThenPlanned() {
        assertEquals("0", RttMapper.platform(meta("planned" to "0R", "actual" to "0")))
        assertEquals("10", RttMapper.platform(meta("planned" to "9", "forecast" to "10")))
        assertEquals("4", RttMapper.platform(meta("planned" to "4")))
        assertEquals("4B", RttMapper.platform(meta("planned" to " 4B ")))
    }

    @Test
    fun platform_isNullWhenAbsentEmptyOrBlank() {
        assertNull(RttMapper.platform(null))
        assertNull(RttMapper.platform(JSONObject()))
        assertNull(RttMapper.platform(JSONObject().put("platform", JSONObject())))
        assertNull(RttMapper.platform(JSONObject().put("platform", JSONObject.NULL)))
        assertNull(RttMapper.platform(meta("planned" to "")))
        assertNull(RttMapper.platform(meta("planned" to "   ", "forecast" to "")))
        assertNull(RttMapper.platform(meta("planned" to null)))
        // an empty actual falls through to the next value
        assertEquals("7", RttMapper.platform(meta("actual" to "", "planned" to "7")))
    }

    @Test
    fun platform_zeroIsAValidPlatform() {
        assertEquals("0", RttMapper.platform(meta("planned" to "0")))
    }

    @Test
    fun liveBoardRowsCarryTheirPlatforms() {
        val json = loadFixture("gb-nr-live-board.json")
        val kgx = Station("KGX", "London Kings Cross", 0.0, 0.0)
        val arr = json.getJSONArray("services")
        val platforms = (0 until arr.length()).map { RttMapper.serviceSummary(arr.getJSONObject(it), kgx).journey.stops[0].platform }
        assertEquals(listOf("9", "0", "9", "9", "0", "8", "9", "9"), platforms)
    }

    @Test
    fun boardEntryWithoutLocationMetadataHasNoPlatform() {
        val first = loadFixture("gb-nr-live-board.json").getJSONArray("services").getJSONObject(0)
        first.remove("locationMetadata")
        val kgx = Station("KGX", "London Kings Cross", 0.0, 0.0)
        assertNull(RttMapper.serviceSummary(first, kgx).journey.stops[0].platform)
    }

    @Test
    fun liveBoardOriginAndDestinationHaveNoCrs_soIdIsTheDescription() {
        val json = loadFixture("gb-nr-live-board.json")
        val first = json.getJSONArray("services").getJSONObject(0)
        val kgx = Station("KGX", "London Kings Cross", 0.0, 0.0)
        val service = RttMapper.serviceSummary(first, kgx)
        assertEquals(service.journey.destination.name, service.journey.destination.id)   // V7: no shortCodes on live board rows
        assertTrue(service.id.startsWith("gb-nr:"))
    }

    @Test
    fun liveService_mapsStopsWithCrsCodesAndRealDates() {
        val json = loadFixture("gb-nr-live-service.json")
        val service = RttMapper.fullService(json.getJSONObject("service"))
        assertEquals(3, service.journey.stops.size)
        assertEquals("KGX", service.journey.stops.last().station.id)
        assertNotNull(service.journey.stops.first().scheduledDeparture)
        assertNotNull(service.journey.stops.last().scheduledArrival)
    }

    private fun fullService(name: String): Service =
        RttMapper.fullService(loadFixture("$name.json").getJSONObject("service"))

    @Test
    fun departureCancelledOnIntermediateStop_isNotArrivalCancelled() {
        val woking = fullService("gb-nr-service-departure-cancelled").journey.stops[1]
        assertFalse(woking.isArrivalCancelled)
        assertTrue(woking.isDepartureCancelled)
        assertTrue(woking.isCancelled)
    }

    @Test
    fun displayAs_isMappedPerStop() {
        val stops = fullService("gb-nr-service-display-as").journey.stops
        assertEquals(
            listOf(
                StopDisplay.CALL, StopDisplay.PASS, StopDisplay.DIVERTED,
                StopDisplay.CANCELLED, StopDisplay.UNKNOWN, StopDisplay.TERMINATES
            ),
            stops.map { it.displayAs }
        )
    }

    @Test
    fun passStop_hasNoArrivalOrDepartureBecausePassActivityIsNotMapped() {
        val pass = fullService("gb-nr-service-display-as").journey.stops[1]
        assertNull(pass.scheduledArrival)
        assertNull(pass.scheduledDeparture)
        assertNull(pass.bestArrival)
    }

    @Test
    fun hasArrived_onlyWhenArrivalHasRealtimeActual() {
        val stops = fullService("gb-nr-service-display-as").journey.stops
        assertEquals(listOf(false, false, false, false, false, true), stops.map { it.hasArrived })
    }

    @Test
    fun explicitJsonNulls_mapToNull() {
        val stops = fullService("gb-nr-service-nulls").journey.stops
        assertNull(stops[0].displayAs)
        assertNull(stops[0].estimatedDeparture)
        assertNull(stops[1].displayAs)
        assertNull(stops[1].estimatedArrival)
        assertFalse(stops[1].hasArrived)
    }

    @Test
    fun wrongCaseDisplayAs_isUnknown_andUnparseableActualIsNotArrived() {
        val location = JSONObject(
            """{"location": {"description": "Reading", "shortCodes": ["RDG"]},
                "temporalData": {
                  "arrival": {"scheduleAdvertised": "2026-09-13T08:00:00Z", "realtimeActual": "garbage"},
                  "displayAs": "call"}}"""
        )
        val stop = RttMapper.stop(location)
        assertEquals(StopDisplay.UNKNOWN, stop.displayAs)
        assertFalse(stop.hasArrived)
        assertNull(stop.estimatedArrival)
    }

    @Test
    fun nullOperatorName_fallsBackToUnknown() {
        // The JVM library's optString(key) returns "" for a JSON null, so this fails
        // without optStringOrNull (on a device it would be the string "null").
        val lineUp = JSONObject(
            """{"scheduleMetadata": {"uniqueIdentity": "gb-nr:X:2026-09-13", "operator": {"name": null}},
                "temporalData": {}}"""
        )
        val atStation = Station("WAT", "London Waterloo", 51.5031, -0.1132)
        assertEquals("Unknown", RttMapper.serviceSummary(lineUp, atStation).operatorName)
    }

    @Test
    fun fullService_throwsMalformedForEmptyLocations() {
        val service = JSONObject(
            """{"scheduleMetadata": {"uniqueIdentity": "gb-nr:X:2026-09-13"}, "locations": []}"""
        )
        val error = assertThrows(ProviderError.Malformed::class.java) { RttMapper.fullService(service) }
        assertEquals("service had no locations", error.reason)
    }

    @Test(expected = ProviderError.Malformed::class)
    fun stop_throwsMalformedWhenTemporalDataIsMissing() {
        RttMapper.stop(JSONObject("""{"location": {"description": "Reading"}}"""))
    }

    private val waterloo = Station("WAT", "London Waterloo", 51.5031, -0.1132)

    private fun lineUp(index: Int): JSONObject =
        loadFixture("gb-nr-location.json").getJSONArray("services").getJSONObject(index)

    @Test
    fun serviceSummary_mapsALineUpEntry() {
        val service = RttMapper.serviceSummary(lineUp(0), waterloo)

        assertEquals("gb-nr:L02001:2026-09-13", service.id)
        assertEquals("South Western Railway", service.operatorName)
        assertEquals("WAT", service.journey.origin.id)
        assertEquals("BSK", service.journey.destination.id)
        assertEquals(1, service.journey.stops.size)
        val stop = service.journey.stops[0]
        assertEquals(Instant.parse("2026-09-13T14:00:00Z"), stop.scheduledDeparture)
        assertEquals(Instant.parse("2026-09-13T14:02:00Z"), stop.estimatedDeparture)
        assertEquals(StopDisplay.CALL, stop.displayAs)
        assertFalse(stop.isCancelled)
    }

    @Test
    fun serviceSummary_mapsACancelledLineUp() {
        val service = RttMapper.serviceSummary(lineUp(1), waterloo)

        assertEquals("SOU", service.journey.destination.id)
        val stop = service.journey.stops[0]
        assertFalse(stop.isArrivalCancelled)
        assertTrue(stop.isDepartureCancelled)
        assertEquals(StopDisplay.CANCELLED, stop.displayAs)
    }

    @Test
    fun serviceSummary_fallsBackToTheBoardStationWithoutOriginOrDestination() {
        val bare = JSONObject(
            """{"scheduleMetadata": {"uniqueIdentity": "gb-nr:X:2026-09-13"},
                "temporalData": {"departure": {"scheduleAdvertised": "2026-09-13T14:00:00Z"}}}"""
        )
        val service = RttMapper.serviceSummary(bare, waterloo)
        assertEquals("WAT", service.journey.origin.id)
        assertEquals("WAT", service.journey.destination.id)
    }

    @Test(expected = ProviderError.Malformed::class)
    fun serviceSummary_throwsMalformedWithoutScheduleMetadata() {
        RttMapper.serviceSummary(JSONObject("""{"temporalData": {}}"""), waterloo)
    }

    @Test
    fun sharedLocalTimeTable_givesTheSameInstantsOnBothPlatforms() {
        val table = loadFixture("rtt-local-times.json").getJSONArray("cases")
        for (i in 0 until table.length()) {
            val row = table.getJSONObject(i)
            val input = row.getString("input")
            val parsed = RttMapper.parseTime(input)
            if (row.isNull("utc")) assertNull("input $input should not parse", parsed)
            else assertEquals("input $input", Instant.parse(row.getString("utc")), parsed)
        }
    }

    @Test
    fun offsetLessVariant_readsSeptemberTimesAsBritishSummerTime() {
        val z = RttMapper.fullService(loadFixture("gb-nr-service-cancelled.json").getJSONObject("service"))
        val local = RttMapper.fullService(loadFixture("gb-nr-service-cancelled-local.json").getJSONObject("service"))
        assertEquals(z.journey.stops.size, local.journey.stops.size)
        z.journey.stops.zip(local.journey.stops).forEach { (a, b) ->
            a.scheduledArrival?.let { assertEquals(it.minusSeconds(3600), b.scheduledArrival) }
            a.scheduledDeparture?.let { assertEquals(it.minusSeconds(3600), b.scheduledDeparture) }
        }
    }

    @Test
    fun timesLookShifted_whenFewerThanHalfFallInsideTheWindow() {
        val from = Instant.parse("2026-12-07T14:36:41Z"); val to = from.plusSeconds(3600)
        fun at(vararg minutes: Long) = minutes.map { from.plusSeconds(it * 60) }
        assertFalse(RttMapper.timesLookShifted(at(10, 20, 40), from, to))
        assertTrue(RttMapper.timesLookShifted(at(-70, -80, -90, 30), from, to))     // only 1 of 4 inside: suspect
        assertFalse(RttMapper.timesLookShifted(at(-70, -80), from, to))
        assertFalse(RttMapper.timesLookShifted(at(-20, 10, 20, 40), from, to))
    }

    @Test
    fun theLiveBoard_isFlaggedWhenEveryTimeIsShiftedByAnHourEitherWay() {
        val json = loadFixture("gb-nr-live-board.json")
        val window = json.getJSONObject("query")
        val from = RttMapper.parseTime(window.getString("timeFrom"))!!
        val to = RttMapper.parseTime(window.getString("timeTo"))!!
        val kgx = Station("KGX", "London Kings Cross", 0.0, 0.0)
        val rows = json.getJSONArray("services")
        val times = (0 until rows.length()).mapNotNull { i ->
            RttMapper.serviceSummary(rows.getJSONObject(i), kgx).journey.stops.firstOrNull()?.let { it.scheduledArrival ?: it.scheduledDeparture }
        }
        assertEquals(8, times.size)
        assertFalse(RttMapper.timesLookShifted(times, from, to))
        assertTrue(RttMapper.timesLookShifted(times.map { it.minusSeconds(3600) }, from, to))
        assertTrue(RttMapper.timesLookShifted(times.map { it.plusSeconds(3600) }, from, to))
    }
}
