package com.trainalarm.app.demo

import com.trainalarm.app.AppTab
import com.trainalarm.app.EndReason
import com.trainalarm.app.NavigationModel
import com.trainalarm.app.PlanState
import com.trainalarm.app.BoardState
import com.trainalarm.app.SessionModel
import com.trainalarm.app.SessionPhase
import com.trainalarm.app.SettingsStore
import com.trainalarm.app.KeyValues
import com.trainalarm.app.model.Station
import com.trainalarm.app.provider.StationDirectory
import com.trainalarm.app.tracking.FakeClock
import com.trainalarm.app.tracking.FakeLocationSource
import java.time.Instant
import java.time.LocalDate
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScenarioTest {
    private class MemoryKeyValues : KeyValues {
        val map = mutableMapOf<String, Any>()
        override fun getString(key: String) = map[key] as? String
        override fun putString(key: String, value: String) { map[key] = value }
        override fun getInt(key: String) = map[key] as? Int
        override fun putInt(key: String, value: Int) { map[key] = value }
    }

    private var lastSettings: SettingsStore? = null

    private val json = """[{"crs":"KGX","name":"London Kings Cross","lat":51.5309,"lon":-0.1233},{"crs":"PBO","name":"Peterborough","lat":52.5748,"lon":-0.2504},{"crs":"EDB","name":"Edinburgh","lat":55.9521,"lon":-3.1894}]"""
    private val start = Instant.parse("2026-07-01T12:00:00Z")

    private suspend fun run(scope: CoroutineScope, scenario: Scenario): SessionModel {
        val directory = StationDirectory.parse(json)
        val clock = FakeClock(start)
        val settings = SettingsStore(MemoryKeyValues()).also { lastSettings = it }
        val model = SessionModel(
            DemoProvider(clock, scenario.trainIsUnderway, scenario.trainIsAtStop, scenario.usesLongRoute), NoopAlarmScheduler(), directory, FakeLocationSource(), clock,
            DemoPermissions(), settings, scope
        )
        scenario.apply(model, settings, directory, clock.now())
        return model
    }

    private fun scenario(name: Scenario, block: suspend (SessionModel) -> Unit) = runBlocking<Unit> {
        val model = run(this, name)
        block(model)
        if (model.phase == SessionPhase.Tracking || model.phase == SessionPhase.Ringing) model.imOff()
    }

    @Test fun theIntentExtraNamesAScenario() {
        assertEquals(Scenario.TRACKING_LATE, Scenario.from("tracking-late"))
        assertEquals(Scenario.FEED_LOST, Scenario.from("feed-lost"))
        assertNull(Scenario.from("nonsense"))
        assertNull(Scenario.from(null))
    }

    @Test fun everyScenarioNameRoundTrips() {
        for (s in Scenario.values()) assertEquals(s, Scenario.from(s.argument))
        assertEquals(20, Scenario.values().size)   // 14 original + 6 plan scenarios
    }

    @Test fun demoBoardHasThreeTrainsOneCancelledAndOnlyFromKingsCross() = runBlocking<Unit> {
        val provider = DemoProvider(FakeClock(start))
        val kgx = Station("KGX", "London Kings Cross", 0.0, 0.0)
        val edb = Station("EDB", "Edinburgh", 0.0, 0.0)
        val board = provider.departureBoard(kgx, start, edb)
        assertEquals(3, board.size)
        assertTrue(board[2].journey.stops[0].isCancelled)
        assertEquals(emptyList<Any>(), provider.departureBoard(edb, start, kgx))
        assertEquals(5, provider.serviceDetails("demo-1", LocalDate.of(2026, 7, 1)).journey.stops.size)
    }

    @Test fun homeAndSettingsLeaveTheModelAlone() {
        for (s in listOf(Scenario.HOME, Scenario.SETTINGS)) scenario(s) { model ->
            assertEquals(SessionPhase.Selecting, model.phase)
            assertNull(model.from)
        }
        assertTrue(Scenario.SETTINGS.opensSettings)
        assertFalse(Scenario.HOME.opensSettings)
    }

    @Test fun boardAndConfirmScenarios() {
        scenario(Scenario.BOARD) { model -> assertEquals(3, (model.board as BoardState.Loaded).services.size) }
        scenario(Scenario.CONFIRM) { model ->
            assertEquals(SessionPhase.Confirming, model.phase)
            assertEquals(7, model.confirm?.leadMinutes)
            assertNotNull(model.alarmAt)
        }
    }

    @Test fun theConfirmScenarioUsesAnOddLeadTimeAndTheTrackingScenariosKeepFifteen() {
        scenario(Scenario.CONFIRM) { model -> assertEquals(7, model.confirm?.leadMinutes) }
        scenario(Scenario.TRACKING) { model -> assertEquals(15, model.confirm?.leadMinutes) }
    }

    @Test fun theSettingsScenarioSetsTheDefaultLeadTimeToSeven() {
        scenario(Scenario.SETTINGS) { _ -> assertEquals(7, lastSettings!!.defaultLeadMinutes.value) }
    }

    @Test fun trackingScenariosShowTheirStates() {
        scenario(Scenario.TRACKING) { assertEquals(SessionPhase.Tracking, it.phase); assertEquals(0, it.display.delayMinutes) }
        scenario(Scenario.TRACKING_LATE) { assertEquals(4, it.display.delayMinutes) }
        scenario(Scenario.CANCELLED) { assertTrue(it.display.cancelled) }
        scenario(Scenario.DROPPED) { assertTrue(it.display.destinationDropped) }
        scenario(Scenario.FEED_LOST) { assertTrue(it.display.feedLost); assertNotNull(it.display.lastGoodAt) }
        scenario(Scenario.ALARM_NOT_SET) { assertTrue(it.display.alarmNotSet) }
    }

    @Test fun ringingAndEndedScenarios() {
        scenario(Scenario.RINGING) { assertEquals(SessionPhase.Ringing, it.phase) }
        scenario(Scenario.ENDED) { assertEquals(SessionPhase.Ended(EndReason.ARRIVED), it.phase) }
    }

    @Test fun demoClockRunsFasterThanTheWallClock() = runBlocking<Unit> {
        val clock = DemoClock(60.0)
        val before = clock.now()
        delay(100)
        assertTrue(Duration.between(before, clock.now()).seconds >= 3)   // 0.1 s of wall time is 6 s of demo time
    }

    @Test fun demoClockSleepIsShortenedBySpeed() = runBlocking<Unit> {
        val start = System.nanoTime()
        DemoClock(60.0).sleep(6.0)   // 0.1 s of wall time
        assertTrue(System.nanoTime() - start < 1_000_000_000L)
    }

    @Test fun demoAlarmRingsWhenTheClockReachesTheFireTime() = runBlocking<Unit> {
        val clock = FakeClock(Instant.parse("2026-11-12T08:00:00Z"))
        var rang = 0
        val scheduler = DemoAlarmScheduler(clock, this) { rang += 1 }
        scheduler.schedule(clock.now().plusSeconds(30))
        clock.awaitSleepCount(1)
        assertEquals(0, rang)
        clock.tick(30.0)
        withTimeout(2_000) { while (rang == 0) yield() }
        assertEquals(1, rang)
    }

    @Test fun cancellingTheDemoAlarmStopsItRinging() = runBlocking<Unit> {
        val clock = FakeClock(Instant.parse("2026-11-12T08:00:00Z"))
        var rang = 0
        val scheduler = DemoAlarmScheduler(clock, this) { rang += 1 }
        scheduler.schedule(clock.now().plusSeconds(30))
        clock.awaitSleepCount(1)
        scheduler.cancel()
        clock.tick(30.0)
        repeat(20) { yield() }
        assertEquals(0, rang)
    }

    @Test fun demoTimesDoNotMoveWhenTheClockDoes() = runBlocking<Unit> {
        val clock = FakeClock(Instant.parse("2026-11-12T08:00:00Z"))
        val provider = DemoProvider(clock)
        val first = provider.serviceDetails("demo-1", LocalDate.of(2026, 11, 12))
        clock.tick(120.0)
        val second = provider.serviceDetails("demo-1", LocalDate.of(2026, 11, 12))
        assertEquals(first.journey.stops.map { it.scheduledDeparture }, second.journey.stops.map { it.scheduledDeparture })
    }

    @Test fun anUnderwayDemoTrainShowsTheRouteTimelinePartWayAlong() = runBlocking<Unit> {
        val clock = FakeClock(Instant.parse("2026-11-12T08:00:00Z"))
        val details = DemoProvider(clock, underway = true).serviceDetails("demo-1", LocalDate.of(2026, 11, 12))
        val timeline = com.trainalarm.app.RouteTimeline.make(details.journey.stops, "KGX", "EDB", clock.now())!!
        assertEquals(com.trainalarm.app.RouteTimeline.RowState.PASSED, timeline.rows.first().state)
        assertEquals(com.trainalarm.app.RouteTimeline.RowState.UPCOMING, timeline.rows.last().state)
        val next = timeline.rows.first {
            it.state == com.trainalarm.app.RouteTimeline.RowState.NEXT || it.state == com.trainalarm.app.RouteTimeline.RowState.AT_STOP
        }
        assertTrue(next.index > 0)
        assertTrue(timeline.rows.take(next.index).all { it.state == com.trainalarm.app.RouteTimeline.RowState.PASSED })
        assertTrue(Scenario.TRACKING.trainIsUnderway)
        assertFalse(Scenario.CONFIRM.trainIsUnderway)
    }

    @Test fun theLongVariantHasAtLeastNineStopsAndKeepsKingsCrossAndEdinburgh() = runBlocking<Unit> {
        val clock = FakeClock(Instant.parse("2026-11-12T08:00:00Z"))
        val ids = DemoProvider(clock, long = true).serviceDetails("demo-1", LocalDate.of(2026, 11, 12)).journey.stops.map { it.station.id }
        assertTrue(ids.size >= 9)
        assertEquals("KGX", ids.first())
        assertEquals("EDB", ids.last())
        assertTrue(Scenario.TRACKING_LONG.trainIsUnderway)
        assertTrue(Scenario.TRACKING_LONG.usesLongRoute)
        assertFalse(Scenario.TRACKING.usesLongRoute)
        scenario(Scenario.TRACKING_LONG) { assertEquals(SessionPhase.Tracking, it.phase) }
    }

    @Test fun intermediateStopsDwellAndTheDefaultRouteIsStillFiveStops() = runBlocking<Unit> {
        val clock = FakeClock(Instant.parse("2026-11-12T08:00:00Z"))
        val stops = DemoProvider(clock).serviceDetails("demo-1", LocalDate.of(2026, 11, 12)).journey.stops
        assertEquals(5, stops.size)
        for (stop in stops.drop(1).dropLast(1)) {
            val dwell = Duration.between(stop.scheduledArrival, stop.scheduledDeparture).seconds
            assertTrue("dwell $dwell", dwell in 120..180)
        }
    }

    @Test fun theAtStopScenarioSitsAtAnIntermediateStop() = runBlocking<Unit> {
        val clock = FakeClock(Instant.parse("2026-11-12T08:00:00Z"))
        val details = DemoProvider(clock, atStop = true).serviceDetails("demo-1", LocalDate.of(2026, 11, 12))
        val timeline = com.trainalarm.app.RouteTimeline.make(details.journey.stops, "KGX", "EDB", clock.now())!!
        val position = timeline.position as com.trainalarm.app.RouteTimeline.Position.AtStop
        assertEquals(com.trainalarm.app.RouteTimeline.RowState.AT_STOP, position.row.state)
        assertEquals("PBO", position.row.stop.station.id)
        assertTrue(position.row.stop.hasArrived)
        assertTrue(Scenario.TRACKING_AT_STOP.trainIsUnderway)
        assertTrue(Scenario.TRACKING_AT_STOP.trainIsAtStop)
        scenario(Scenario.TRACKING_AT_STOP) { assertEquals(SessionPhase.Tracking, it.phase) }
    }

    @Test fun theUnderwayScenarioMarksPassedStopsArrivedAndStillHasANextStop() = runBlocking<Unit> {
        val clock = FakeClock(Instant.parse("2026-11-12T08:00:00Z"))
        val stops = DemoProvider(clock, underway = true).serviceDetails("demo-1", LocalDate.of(2026, 11, 12)).journey.stops
        assertFalse(stops[0].hasArrived)
        assertTrue(stops[1].hasArrived)
        assertFalse(stops[2].hasArrived)
        val timeline = com.trainalarm.app.RouteTimeline.make(stops, "KGX", "EDB", clock.now())!!
        assertEquals(com.trainalarm.app.RouteTimeline.RowState.NEXT, timeline.rows.first { it.state != com.trainalarm.app.RouteTimeline.RowState.PASSED }.state)
    }

    @Test
    fun demoBoardPlatforms() = runBlocking<Unit> {
        val clock = FakeClock(start)
        val board = DemoProvider(clock).departureBoard(Station("KGX", "London Kings Cross", 0.0, 0.0), clock.now(), null)
        assertEquals(listOf("4", "0", null), board.map { it.journey.stops[0].platform })
    }

    @Test fun everyScenarioLandsOnItsTab() = runBlocking<Unit> {
        val expected = mapOf(
            Scenario.HOME to AppTab.PLAN, Scenario.BOARD to AppTab.PLAN, Scenario.CONFIRM to AppTab.PLAN,
            Scenario.TRACKING to AppTab.JOURNEY, Scenario.TRACKING_LATE to AppTab.JOURNEY, Scenario.TRACKING_AT_STOP to AppTab.JOURNEY,
            Scenario.TRACKING_LONG to AppTab.JOURNEY, Scenario.CANCELLED to AppTab.JOURNEY, Scenario.DROPPED to AppTab.JOURNEY,
            Scenario.FEED_LOST to AppTab.JOURNEY, Scenario.ALARM_NOT_SET to AppTab.JOURNEY,
            Scenario.RINGING to AppTab.JOURNEY, Scenario.ENDED to AppTab.JOURNEY, Scenario.SETTINGS to AppTab.SETTINGS,
            Scenario.PLAN to AppTab.PLAN, Scenario.PLAN_RESULTS to AppTab.PLAN, Scenario.PLAN_DETAIL to AppTab.PLAN,
            Scenario.PLAN_EMPTY to AppTab.PLAN, Scenario.PLAN_ERROR to AppTab.PLAN, Scenario.PLAN_NEXT to AppTab.PLAN,
        )
        assertEquals("give every scenario a tab", Scenario.values().toSet(), expected.keys)
        for (scenario in Scenario.values()) {
            val model = run(this, scenario)
            val navigation = NavigationModel()
            navigation.launched(model.phase, scenario.opensSettings)
            assertEquals("scenario ${scenario.argument}", expected[scenario], navigation.tabs.selected)
            if (model.phase == SessionPhase.Tracking || model.phase == SessionPhase.Ringing) model.imOff()
        }
    }

    private val planScenarios = setOf(Scenario.PLAN, Scenario.PLAN_RESULTS, Scenario.PLAN_DETAIL, Scenario.PLAN_EMPTY, Scenario.PLAN_ERROR, Scenario.PLAN_NEXT)

    private suspend fun runPlan(scope: CoroutineScope, scenario: Scenario): SessionModel {
        val directory = StationDirectory.parse(json)
        val clock = FakeClock(start)
        val settings = SettingsStore(MemoryKeyValues())
        val planning = DemoPlanning.make(directory, { clock.now() }, scenario)
        val model = SessionModel(DemoProvider(clock), NoopAlarmScheduler(), directory, FakeLocationSource(), clock, DemoPermissions(), settings, scope, planning = planning)
        scenario.apply(model, settings, directory, clock.now(), planning)
        return model
    }

    @Test fun onlyThePlanScenariosUseAPlanner() {
        for (s in Scenario.values()) assertEquals(s.argument, s in planScenarios, s.usesPlanner)
        assertEquals(Scenario.PLAN_RESULTS, Scenario.from("plan-results"))
        assertEquals(14, Scenario.values().count { !it.usesPlanner })
    }

    @Test fun planScenarioSeedsTheStores() = runBlocking<Unit> {
        val model = runPlan(this, Scenario.PLAN)
        assertEquals(1, model.saved.size)
        assertEquals(2, model.recents.size)
    }

    @Test fun planResultsLeavesFiveJourneysAndNoActiveJourney() = runBlocking<Unit> {
        val model = runPlan(this, Scenario.PLAN_RESULTS)
        assertEquals(5, (model.planState as PlanState.Loaded).journeys.size)
        assertEquals(SessionPhase.Selecting, model.phase)
    }

    @Test fun planDetailSelectsAChangeJourney() = runBlocking<Unit> {
        assertEquals(1, runPlan(this, Scenario.PLAN_DETAIL).selectedJourney?.changes)
    }

    @Test fun planNextShowsTheOffer() = runBlocking<Unit> {
        assertNotNull(runPlan(this, Scenario.PLAN_NEXT).nextOffer)
    }

    @Test fun planEmptyAndPlanError() = runBlocking<Unit> {
        assertEquals(PlanState.Empty, runPlan(this, Scenario.PLAN_EMPTY).planState)
        assertTrue(runPlan(this, Scenario.PLAN_ERROR).planState is PlanState.Failed)
    }
}
