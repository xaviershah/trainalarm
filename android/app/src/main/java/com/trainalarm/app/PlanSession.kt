package com.trainalarm.app

import com.trainalarm.app.planning.InMemoryJourneyHistoryStore
import com.trainalarm.app.planning.InMemoryPlanProgressStore
import com.trainalarm.app.planning.InMemoryRecentSearchStore
import com.trainalarm.app.planning.InMemorySavedJourneyStore
import com.trainalarm.app.planning.JourneyHistoryStoring
import com.trainalarm.app.planning.JourneyPlanner
import com.trainalarm.app.planning.PageToken
import com.trainalarm.app.planning.PlanProgressStoring
import com.trainalarm.app.planning.PlannedJourney
import com.trainalarm.app.planning.RecentSearchStoring
import com.trainalarm.app.planning.SavedJourneyStoring
import java.time.Instant

sealed class PlanState {
    data object Idle : PlanState()
    data object Loading : PlanState()
    data class Loaded(val journeys: List<PlannedJourney>, val earlier: PageToken?, val later: PageToken?) : PlanState()
    data object Empty : PlanState()
    data class Failed(val message: String) : PlanState()
    data object RateLimited : PlanState()
}

/** What the "next train" card shows between two legs. */
data class PlanOffer(
    val journey: PlannedJourney, val legIndex: Int, val from: String, val to: String, val departure: Instant, val platform: String? = null
)

/** Everything the plan flow needs besides the provider; a null [planner] means no plan flow at all. */
class PlanningDependencies(
    val planner: JourneyPlanner? = null,
    val saved: SavedJourneyStoring = InMemorySavedJourneyStore(),
    val recents: RecentSearchStoring = InMemoryRecentSearchStore(),
    val history: JourneyHistoryStoring = InMemoryJourneyHistoryStore(),
    val progress: PlanProgressStoring = InMemoryPlanProgressStore()
)
