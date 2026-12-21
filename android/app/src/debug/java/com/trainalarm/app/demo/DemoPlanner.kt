package com.trainalarm.app.demo

import com.trainalarm.app.PlanningDependencies
import com.trainalarm.app.planning.*
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import java.time.Instant

/** Canned journeys for demo mode and screenshots. Departures every 30 minutes; every second journey changes at Peterborough. */
class DemoPlanner(
    private val directory: StationDirectory,
    private val mode: Mode = Mode.NORMAL,
    private val now: () -> Instant = { Instant.now() }
) : JourneyPlanner {
    enum class Mode { NORMAL, EMPTY, FAILING }

    override suspend fun plan(query: PlanQuery, page: PageToken?): PlanPage {
        when (mode) {
            Mode.FAILING -> throw ProviderError.Network("demo planner failure")
            Mode.EMPTY -> return PlanPage(emptyList(), null, null, 0)
            Mode.NORMAL -> Unit
        }
        val effective = page?.query ?: MotisPlanner.resolved(query, now())
        val base = when (val t = effective.timing) {
            PlanWhen.Now -> now()
            is PlanWhen.DepartAt -> t.at
            is PlanWhen.ArriveBy -> t.at.minusSeconds(4 * 3600L)
        }
        val offset = page?.cursor?.substringAfterLast(':')?.toIntOrNull() ?: 0
        val journeys = (offset until offset + PlanConfig.PAGE_SIZE).map { i -> journey(effective, base.plusSeconds((i + 1) * 30 * 60L), i) }
        return PlanPage(journeys, null, PageToken("LATER:${offset + PlanConfig.PAGE_SIZE}", effective), 0)
    }

    private fun journey(q: PlanQuery, depart: Instant, index: Int): PlannedJourney {
        val id = "demo$index"
        if (index % 2 == 0 || q.from.id == CHANGE || q.to.id == CHANGE) {
            return PlannedJourney(listOf(PlannedLeg.Train(q.from.id, q.to.id, depart, depart.plusSeconds(263 * 60L), "LNER", q.to.name, id)))
        }
        val a = PlannedLeg.Train(q.from.id, CHANGE, depart, depart.plusSeconds(55 * 60L), "LNER", "Peterborough", id + "a")
        val b = PlannedLeg.Train(CHANGE, q.to.id, depart.plusSeconds(67 * 60L), depart.plusSeconds(290 * 60L), "LNER", q.to.name, id + "b")
        return PlannedJourney(listOf(a, PlannedLeg.Change(CHANGE, CHANGE, 12, ChangeKind.SAME_STATION), b))
    }

    companion object { const val CHANGE = "PBO" }
}

/** The in-memory stores a demo run starts with, so the Plan screens have something to show. */
object DemoPlanning {
    fun make(directory: StationDirectory, now: () -> Instant, scenario: Scenario?): PlanningDependencies {
        val mode = when (scenario) { Scenario.PLAN_EMPTY -> DemoPlanner.Mode.EMPTY; Scenario.PLAN_ERROR -> DemoPlanner.Mode.FAILING; else -> DemoPlanner.Mode.NORMAL }
        val day = 86_400L
        val leg = PlannedLeg.Train("KGX", "EDB", now().plusSeconds(day + 1800), now().plusSeconds(day + 1800 + 263 * 60), "LNER", "Edinburgh", "demo-saved")
        return PlanningDependencies(
            planner = DemoPlanner(directory, mode, now),
            saved = InMemorySavedJourneyStore(listOf(PlannedJourney(listOf(leg))), now),
            recents = InMemoryRecentSearchStore(listOf(StationPair("KGX", "PBO"), StationPair("KGX", "EDB"))),
            history = InMemoryJourneyHistoryStore(listOf(
                HistoryEntry("KGX", "EDB", now().minusSeconds(3 * day), now().minusSeconds(3 * day - 263 * 60), 0, now().minusSeconds(3 * day - 270 * 60)),
                HistoryEntry("KGX", "PBO", now().minusSeconds(9 * day), now().minusSeconds(9 * day - 55 * 60), 0, now().minusSeconds(9 * day - 60 * 60))
            )),
            progress = InMemoryPlanProgressStore(null, now)
        )
    }
}
