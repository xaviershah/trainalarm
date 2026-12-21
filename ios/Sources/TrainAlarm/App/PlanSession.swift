import Foundation

enum PlanState: Equatable {
    case idle
    case loading
    case loaded(journeys: [PlannedJourney], earlier: PageToken?, later: PageToken?)
    case empty
    case failed(String)
    case rateLimited
}

/// What the "next train" card shows between two legs.
struct PlanOffer: Equatable {
    let journey: PlannedJourney
    let legIndex: Int
    let from: String
    let to: String
    let departure: Date
    var platform: String?
}

/// Everything the plan flow needs besides the provider; a nil `planner` means no plan flow at all.
struct PlanningDependencies {
    var planner: JourneyPlanner?
    var saved: SavedJourneyStoring = InMemorySavedJourneyStore()
    var recents: RecentSearchStoring = InMemoryRecentSearchStore()
    var history: JourneyHistoryStoring = InMemoryJourneyHistoryStore()
    var progress: PlanProgressStoring = InMemoryPlanProgressStore()
}
