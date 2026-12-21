#if DEBUG
import Foundation

/// Canned journeys for demo mode and screenshots. Debug builds only; a Release build does not contain this type.
/// Departures are every 30 minutes from the query time; every second journey changes at Peterborough.
struct DemoPlanner: JourneyPlanner {
    enum Mode { case normal, empty, failing }

    let directory: StationDirectory
    var mode: Mode = .normal
    var now: () -> Date = Date.init
    static let changeStation = "PBO"

    func plan(_ query: PlanQuery, page: PageToken?) async throws -> PlanPage {
        switch mode {
        case .failing: throw ProviderError.network("demo planner failure")
        case .empty: return PlanPage(journeys: [], earlierToken: nil, laterToken: nil, skipped: 0)
        case .normal: break
        }
        let effective = page?.query ?? MotisPlanner.resolved(query, now: now())
        let base: Date
        switch effective.when {
        case .now: base = now()
        case .departAt(let d): base = d
        case .arriveBy(let d): base = d.addingTimeInterval(-4 * 3600)
        }
        let offset = page.flatMap { Int($0.cursor.split(separator: ":").last ?? "") } ?? 0
        let journeys = (offset..<(offset + PlanConfig.pageSize)).map { i in
            journey(effective, depart: base.addingTimeInterval(Double(i + 1) * 30 * 60), index: i)
        }
        return PlanPage(journeys: journeys, earlierToken: nil, laterToken: PageToken(cursor: "LATER:\(offset + PlanConfig.pageSize)", query: effective), skipped: 0)
    }

    /// A direct journey, or one with a change at `changeStation` when both ends differ from it.
    func journey(_ q: PlanQuery, depart: Date, index: Int) -> PlannedJourney {
        let id = "demo\(index)"
        if index % 2 == 0 || q.from.id == Self.changeStation || q.to.id == Self.changeStation {
            let leg = TrainLeg(from: q.from.id, to: q.to.id, departure: depart, arrival: depart.addingTimeInterval(263 * 60), operatorName: "LNER", headsign: q.to.name, tripId: id)
            return PlannedJourney(legs: [.train(leg)])!
        }
        let a = TrainLeg(from: q.from.id, to: Self.changeStation, departure: depart, arrival: depart.addingTimeInterval(55 * 60), operatorName: "LNER", headsign: "Peterborough", tripId: id + "a")
        let b = TrainLeg(from: Self.changeStation, to: q.to.id, departure: depart.addingTimeInterval(67 * 60), arrival: depart.addingTimeInterval(290 * 60), operatorName: "LNER", headsign: q.to.name, tripId: id + "b")
        return PlannedJourney(legs: [.train(a), .change(ChangeLeg(from: Self.changeStation, to: Self.changeStation, minutes: 12, kind: .sameStation)), .train(b)])!
    }
}

/// The in-memory stores a demo run starts with, so the Plan screens have something to show.
enum DemoPlanning {
    @MainActor
    static func make(directory: StationDirectory, now: @escaping () -> Date, scenario: Scenario?) -> PlanningDependencies {
        let mode: DemoPlanner.Mode = scenario == .planEmpty ? .empty : scenario == .planError ? .failing : .normal
        let planner = DemoPlanner(directory: directory, mode: mode, now: now)
        let recents = InMemoryRecentSearchStore([StationPair(from: "KGX", to: "PBO"), StationPair(from: "KGX", to: "EDB")])
        let day: TimeInterval = 86_400
        let leg = TrainLeg(from: "KGX", to: "EDB", departure: now().addingTimeInterval(day + 1800), arrival: now().addingTimeInterval(day + 1800 + 263 * 60),
                           operatorName: "LNER", headsign: "Edinburgh", tripId: "demo-saved")
        let saved = InMemorySavedJourneyStore([PlannedJourney(legs: [.train(leg)])!], now: now)
        let past = [
            HistoryEntry(from: "KGX", to: "EDB", departure: now().addingTimeInterval(-3 * day), arrival: now().addingTimeInterval(-3 * day + 263 * 60), changes: 0, completedAt: now().addingTimeInterval(-3 * day + 270 * 60)),
            HistoryEntry(from: "KGX", to: "PBO", departure: now().addingTimeInterval(-9 * day), arrival: now().addingTimeInterval(-9 * day + 55 * 60), changes: 0, completedAt: now().addingTimeInterval(-9 * day + 60 * 60)),
        ]
        return PlanningDependencies(planner: planner, saved: saved, recents: recents, history: InMemoryJourneyHistoryStore(past),
                                    progress: InMemoryPlanProgressStore(now: now))
    }
}
#endif
