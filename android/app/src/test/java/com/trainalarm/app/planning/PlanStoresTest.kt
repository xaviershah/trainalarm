package com.trainalarm.app.planning

import com.trainalarm.app.planning.PlanFixtures.minutes
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanStoresTest {
    private val kv = PlanFixtures.MemoryKeyValues()
    private var clockNow: Instant = PlanFixtures.t0
    private fun saved() = KeyValuesSavedJourneyStore(kv) { clockNow }
    private fun ids(list: List<PlannedJourney>) = list.map { it.trainLegs[0].tripId }

    @Test fun savedKeepsSoonestFirstAndDedupesOnFirstDepartureAndTripIds() {
        val store = saved()
        store.add(PlanFixtures.direct(dep = minutes(120.0), id = "late"))
        store.add(PlanFixtures.direct(dep = minutes(60.0), id = "early"))
        store.add(PlanFixtures.direct(dep = minutes(60.0), id = "early"))
        assertEquals(listOf("early", "late"), ids(store.load()))
        store.add(PlanFixtures.direct(dep = minutes(60.0), id = "other"))
        assertEquals(3, store.load().size)
    }

    @Test fun savedCapIsTwentyAndEvictsTheLatestDeparting() {
        val store = saved()
        for (i in 0 until 20) store.add(PlanFixtures.direct(dep = minutes(60.0 + i), id = "j$i"))
        store.add(PlanFixtures.direct(dep = minutes(30.0), id = "sooner"))
        val loaded = ids(store.load())
        assertEquals(20, loaded.size)
        assertEquals("sooner", loaded.first())
        assertFalse(loaded.contains("j19"))
        store.add(PlanFixtures.direct(dep = minutes(900.0), id = "too-late"))
        assertFalse(ids(store.load()).contains("too-late"))
    }

    @Test fun savedDropsAJourneyFifteenMinutesAfterItsFirstDeparture() {
        val store = saved()
        store.add(PlanFixtures.direct(dep = minutes(60.0), id = "x"))
        clockNow = minutes(60 + 14.9)
        assertEquals(1, store.load().size)
        clockNow = minutes(60 + 15.0)
        assertTrue(store.load().isEmpty())
    }

    @Test fun savedSurvivesARelaunchAndRemovesById() {
        val journey = PlanFixtures.withChange(dep = minutes(60.0))
        saved().add(journey)
        val relaunched = saved()
        assertEquals(listOf(journey), relaunched.load())
        relaunched.remove(journey.id)
        assertTrue(saved().load().isEmpty())
    }

    @Test fun corruptAndUnknownVersionDataLoadAsEmpty() {
        kv.putString(KeyValuesSavedJourneyStore.KEY, "not json")
        assertTrue(saved().load().isEmpty())
        kv.putString(KeyValuesSavedJourneyStore.KEY, """{"v":2,"items":[]}""")
        assertTrue(saved().load().isEmpty())
        kv.putString(KeyValuesSavedJourneyStore.KEY, """{"v":1,"items":[{"legs":"nope"}]}""")
        assertTrue(saved().load().isEmpty())
        saved().add(PlanFixtures.direct(dep = minutes(60.0)))
        assertEquals(1, saved().load().size)
    }

    @Test fun aJourneyRoundTripsThroughTheCoding() {
        val journey = PlanFixtures.withChange(dep = minutes(5.0))
        assertEquals(journey, PlanCoding.journey(PlanCoding.json(journey)))
        assertNull(PlanCoding.journey(org.json.JSONObject("""{"legs":[]}""")))
    }

    @Test fun recentSearchesDedupeByPairLatestFirstAndCapAtEight() {
        val store = KeyValuesRecentSearchStore(kv)
        for (i in 0 until 10) store.record(StationPair("A$i", "B$i"))
        assertEquals(8, store.load().size)
        assertEquals(StationPair("A9", "B9"), store.load().first())
        store.record(StationPair("A5", "B5"))
        assertEquals(StationPair("A5", "B5"), store.load().first())
        assertEquals(1, store.load().count { it == StationPair("A5", "B5") })
        assertEquals(store.load(), KeyValuesRecentSearchStore(kv).load())
    }

    @Test fun recentSearchesIgnoreCorruptData() {
        kv.putString(KeyValuesRecentSearchStore.KEY, "{")
        assertTrue(KeyValuesRecentSearchStore(kv).load().isEmpty())
    }

    @Test fun historyIsNewestFirstCappedAtFiftyAndSurvivesARelaunch() {
        val store = KeyValuesJourneyHistoryStore(kv)
        for (i in 0 until 55) store.add(HistoryEntry("RDG", "PAD", minutes(i.toDouble()), minutes(i + 25.0), 0, minutes(i + 30.0)))
        val loaded = KeyValuesJourneyHistoryStore(kv).load()
        assertEquals(50, loaded.size)
        assertEquals(minutes(84.0), loaded.first().completedAt)
        assertEquals(minutes(35.0), loaded.last().completedAt)
    }

    @Test fun historyIgnoresUnknownVersions() {
        kv.putString(KeyValuesJourneyHistoryStore.KEY, """{"v":9,"items":[{"f":"A","to":"B","d":1,"a":2,"c":0,"at":3}]}""")
        assertTrue(KeyValuesJourneyHistoryStore(kv).load().isEmpty())
    }

    private fun progress() = KeyValuesPlanProgressStore(kv) { clockNow }

    @Test fun progressRoundTripsAndClears() {
        val journey = PlanFixtures.withChange(dep = minutes(10.0))
        progress().save(PlanProgress(journey, 2))
        assertEquals(PlanProgress(journey, 2), progress().load())
        progress().clear()
        assertNull(progress().load())
    }

    @Test fun progressExpiresAnHourAfterTheNextLegDeparts() {
        progress().save(PlanProgress(PlanFixtures.withChange(dep = minutes(0.0)), 2))   // the next train leaves at +102 minutes
        clockNow = minutes(102 + 59.9)
        assertNotNull(progress().load())
        clockNow = minutes(102 + 60.1)
        assertNull(progress().load())
    }

    @Test fun progressForTheLastLegExpiresAnHourAfterArrival() {
        progress().save(PlanProgress(PlanFixtures.withChange(dep = minutes(0.0)), null))   // arrives at +113 minutes
        clockNow = minutes(113 + 59.0)
        assertNotNull(progress().load())
        clockNow = minutes(113 + 61.0)
        assertNull(progress().load())
    }

    @Test fun progressWithAnIndexThatIsNotATrainLegLoadsAsNothing() {
        progress().save(PlanProgress(PlanFixtures.withChange(dep = minutes(0.0)), 1))   // leg 1 is the change row
        assertNull(progress().load())
    }
}
