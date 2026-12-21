package com.trainalarm.app.demo

import com.trainalarm.app.planning.PlanQuery
import com.trainalarm.app.planning.PlanWhen
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import java.io.File
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DemoPlannerTest {
    private val directory = StationDirectory.parse(File("src/main/assets/stations.json").readText(Charsets.UTF_8))
    private val nowInstant = Instant.parse("2026-12-23T08:00:00Z")
    private val query get() = PlanQuery(directory.station("KGX")!!, directory.station("EDB")!!, PlanWhen.Now)

    @Test fun itReturnsFiveJourneysFromTheQueryTimeAndPages() = runBlocking<Unit> {
        val planner = DemoPlanner(directory, now = { nowInstant })
        val page = planner.plan(query, null)
        assertEquals(5, page.journeys.size)
        assertTrue(page.journeys.all { it.from == "KGX" && it.to == "EDB" && it.departure > nowInstant })
        assertEquals(page.journeys.map { it.departure }, page.journeys.map { it.departure }.sorted())
        assertTrue(page.journeys.any { it.changes == 1 })
        assertTrue(page.journeys.any { it.changes == 0 })
        val later = planner.plan(query, page.laterToken)
        assertTrue(later.journeys.first().departure > page.journeys.last().departure)
    }

    @Test fun theEmptyAndFailingModes() = runBlocking<Unit> {
        assertTrue(DemoPlanner(directory, DemoPlanner.Mode.EMPTY).plan(query, null).journeys.isEmpty())
        try {
            DemoPlanner(directory, DemoPlanner.Mode.FAILING).plan(query, null)
            fail("expected a failure")
        } catch (e: ProviderError.Network) {
            assertEquals("demo planner failure", e.message)
        }
    }

    @Test fun theDemoPlanningSeedsEveryStore() {
        val planning = DemoPlanning.make(directory, { nowInstant }, Scenario.PLAN)
        assertEquals(1, planning.saved.load().size)
        assertEquals(2, planning.recents.load().size)
        assertEquals(2, planning.history.load().size)
        assertFalse(planning.planner == null)
    }
}
