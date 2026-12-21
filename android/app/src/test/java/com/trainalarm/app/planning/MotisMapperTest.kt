package com.trainalarm.app.planning

import com.trainalarm.app.TimeText
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import java.io.File
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Same expectation table as MotisMapperTests.swift; rows are written from the recorded files. */
class MotisMapperTest {
    private class Expected(val later: String?, val earlier: String?, val rows: List<String>)

    private val expected = mapOf(
        "motis-plan-direct.json" to Expected("LATER|1798013880", "EARLIER|1798012800", listOf(
            "08:02-08:27|25|0|GWR|", "08:10-08:36|26|0|GWR|", "08:14-08:40|26|0|GWR|", "08:18-08:45|27|0|GWR|")),
        "motis-plan-direct-next.json" to Expected("LATER|1798021140", "EARLIER|1798013880", listOf(
            "08:25-08:51|26|0|GWR|", "08:30-08:56|26|0|GWR|", "08:36-09:00|24|0|GWR|", "08:42-09:06|24|0|GWR|", "08:58-09:22|24|0|GWR|")),
        "motis-plan-arrive-by.json" to Expected("LATER|1798020060", "EARLIER|1798019040", listOf(
            "09:17-09:43|26|0|GWR|", "09:20-09:45|25|0|GWR|", "09:28-09:53|25|0|GWR|", "09:31-09:56|25|0|GWR|", "09:35-09:58|23|0|GWR|")),
        "motis-plan-bst.json" to Expected("LATER|1806300900", "EARLIER|1806300000", listOf(
            "07:02-07:27|25|0|GWR|", "07:07-07:37|30|0|GWR|", "07:15-07:40|25|0|GWR|")),
        "motis-plan-changes.json" to Expected("LATER|1798018200", "EARLIER|1798012800", listOf(
            "08:30-12:21|231|2|GWR/Elizabeth line/Greater Anglia|PAD>PAD 5 sameStation;LST>LST 7 sameStation",
            "08:33-15:12|399|1|CrossCountry/EMR|SHF>SHF 22 sameStation",
            "09:00-12:47|227|3|CrossCountry/GWR/Elizabeth line/Greater Anglia|BPW>BPW 7 sameStation;PAD>PAD 5 sameStation;LST>LST 7 sameStation",
            "09:30-13:18|228|2|GWR/Elizabeth line/Greater Anglia|PAD>PAD 4 sameStation;LST>LST 7 sameStation")),
        "motis-plan-long.json" to Expected("LATER|1798024500", "EARLIER|1798012800", listOf(
            "08:15-23:19|904|2|GWR/LNER/ScotRail|PAD>KGX 33 tube;EDB>EDB 66 sameStation",
            "08:15-22:42|867|3|GWR/LNER/ScotRail|PAD>KGX 33 tube;EDB>EDB 13 sameStation;PTH>PTH 15 sameStation",
            "09:10-23:19|849|4|GWR/CrossCountry/Avanti West Coast/ScotRail|PLY>PLY 18 sameStation;BHM>BHM 12 sameStation;GLC>GLQ 12 walk;PTH>PTH 25 sameStation",
            "11:15-12:07|1492|1|CrossCountry/ScotRail|EDB>EDB 624 sameStation",
            "11:15-08:26|1271|3|CrossCountry/Avanti West Coast/ScotRail|BHM>BHM 12 sameStation;GLC>GLQ 27 walk;ABD>ABD 342 sameStation")),
        "motis-plan-beyond-horizon.json" to Expected("LATER|1815120000", "EARLIER|1815120000", emptyList())
    )

    private val directory = StationDirectory.parse(File("src/main/assets/stations.json").readText(Charsets.UTF_8))
    private fun text(name: String) = javaClass.getResourceAsStream("/fixtures/$name")!!.bufferedReader().readText()
    private fun load(name: String) = JSONObject(text(name))
    private fun query(fixture: String): PlanQuery {
        val entry = load("motis-plan-manifest.json").getJSONObject("files").getJSONObject(fixture)
        return PlanQuery(directory.station(entry.getString("from"))!!, directory.station(entry.getString("to"))!!, PlanWhen.DepartAt(Instant.EPOCH))
    }
    private fun map(json: JSONObject, q: PlanQuery) = MotisMapper.page(json, q, directory)

    private fun row(j: PlannedJourney): String {
        val changes = j.legs.filterIsInstance<PlannedLeg.Change>().map { "${it.from}>${it.to} ${it.minutes} ${it.kind.code}" }
        return "${TimeText.clock(j.departure).plain}-${TimeText.clock(j.arrival).plain}|${j.durationMinutes}|${j.changes}|" +
            "${j.operators.joinToString("/")}|${changes.joinToString(";")}"
    }

    private fun leg(json: JSONObject, itinerary: Int, leg: Int): JSONObject =
        json.getJSONArray("itineraries").getJSONObject(itinerary).getJSONArray("legs").getJSONObject(leg)

    @Test fun everyFixtureMapsToTheExpectedJourneys() {
        assertEquals(7, expected.size)
        for ((name, want) in expected) {
            val q = query(name)
            val page = map(load(name), q)
            assertEquals(name, want.rows, page.journeys.map(::row))
            assertEquals(name, want.later, page.laterToken?.cursor)
            assertEquals(name, want.earlier, page.earlierToken?.cursor)
            assertEquals(name, q, page.laterToken?.query)
            assertEquals(name, 0, page.skipped)
        }
    }

    @Test fun directFixtureUsesTheTrainLegTimesNotTheItineraryTimes() {
        val first = map(load("motis-plan-direct.json"), query("motis-plan-direct.json")).journeys.first()
        assertEquals("08:02", TimeText.clock(first.departure).plain)    // the itinerary says 08:01
        assertEquals("08:27", TimeText.clock(first.arrival).plain)      // the itinerary says 08:28
        assertEquals("20261223_07:25_gb-national-rail_W76844_20261214_20270514", first.trainLegs[0].tripId)
        assertEquals("London Paddington", first.trainLegs[0].headsign)
    }

    @Test fun longFixtureCountsTheTubeAsAChangeRowNotATransfer() {
        val first = map(load("motis-plan-long.json"), query("motis-plan-long.json")).journeys.first()
        assertEquals(2, first.changes)                                   // the itinerary says transfers: 3
        val tube = first.legs[1] as PlannedLeg.Change
        assertEquals(listOf("PAD", "KGX", 33, ChangeKind.TUBE), listOf(tube.from, tube.to, tube.minutes, tube.kind))
    }

    @Test fun britishSummerTimeFixtureShowsLondonTimes() {
        val first = map(load("motis-plan-bst.json"), query("motis-plan-bst.json")).journeys.first()
        assertEquals(Instant.parse("2027-03-29T06:02:00Z"), first.departure)
        assertEquals("07:02", TimeText.clock(first.departure).plain)
    }

    @Test fun aLegOnTheNextDayCarriesADateLabel() {
        val j = map(load("motis-plan-long.json"), query("motis-plan-long.json")).journeys[3]
        assertNull(TimeText.dateLabel(j.trainLegs[0].departure, j.departure))
        assertEquals("Thu 24 Dec", TimeText.dateLabel(j.trainLegs[1].arrival, j.departure))
    }

    @Test fun anEmptyPageStillCarriesItsCursors() {
        val page = map(load("motis-plan-beyond-horizon.json"), query("motis-plan-beyond-horizon.json"))
        assertTrue(page.journeys.isEmpty())
        assertNotNull(page.laterToken)
    }

    @Test fun anItineraryThatDoesNotStartAtFromIsRejectedAndCounted() {
        val q = query("motis-plan-direct.json")
        val page = map(load("motis-plan-direct.json"), PlanQuery(q.to, q.from, q.timing))
        assertEquals(0, page.journeys.size)
        assertEquals(4, page.skipped)
    }

    @Test fun anUnknownModeSkipsTheItineraryAndCountsIt() {
        val json = load("motis-plan-direct.json")
        leg(json, 1, 1).put("mode", "FUNICULAR")
        val page = map(json, query("motis-plan-direct.json"))
        assertEquals(3, page.journeys.size)
        assertEquals(1, page.skipped)
    }

    @Test fun aRailLegWithNoStopCodeSkipsTheItinerary() {
        val json = load("motis-plan-changes.json")
        leg(json, 0, 3).getJSONObject("from").remove("stopCode")
        val page = map(json, query("motis-plan-changes.json"))
        assertEquals(3, page.journeys.size)
        assertEquals(1, page.skipped)
    }

    @Test fun aCrsNotInTheDirectorySkipsTheItinerary() {
        val json = load("motis-plan-changes.json")
        leg(json, 1, 1).getJSONObject("to").put("stopCode", "QQQ")
        assertEquals(1, map(json, query("motis-plan-changes.json")).skipped)
    }

    @Test fun aConnectionThatLeavesBeforeTheArrivalSkipsTheItinerary() {
        val json = load("motis-plan-changes.json")
        leg(json, 1, 3).put("scheduledStartTime", "2026-12-23T10:00:00Z")
        assertEquals(1, map(json, query("motis-plan-changes.json")).skipped)
    }

    @Test fun aResponseWithNoItinerariesArrayIsMalformed() {
        try {
            map(JSONObject().put("direct", JSONArray()), query("motis-plan-direct.json"))
            fail("expected Malformed")
        } catch (e: ProviderError.Malformed) {
            assertEquals("plan response had no itineraries array", e.reason)
        }
    }

    @Test fun fixtureCopiesMatchTheRecordedFiles() {
        val recorded = File("../../tools/fixtures/planner")
        for (name in expected.keys) assertEquals(name, File(recorded, name).readText(), text(name))
        assertEquals(File(recorded, "manifest.json").readText(), text("motis-plan-manifest.json"))
    }
}
