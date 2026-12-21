import Foundation
@testable import TrainAlarm

/// Builds journeys for store, matcher and session tests. All instants are UTC on 2026-12-23 unless given.
enum PlanFixtures {
    static func date(_ iso: String) -> Date { ISO8601DateFormatter().date(from: iso)! }
    static let t0 = date("2026-12-23T08:00:00Z")

    static func train(_ from: String, _ to: String, dep: Date, arr: Date, op: String = "GWR", head: String = "Somewhere", id: String) -> PlannedLeg {
        .train(TrainLeg(from: from, to: to, departure: dep, arrival: arr, operatorName: op, headsign: head, tripId: id))
    }
    static func change(_ from: String, _ minutes: Int, to: String? = nil, kind: ChangeKind = .sameStation) -> PlannedLeg {
        .change(ChangeLeg(from: from, to: to ?? from, minutes: minutes, kind: kind))
    }
    static func journey(_ legs: PlannedLeg...) -> PlannedJourney { PlannedJourney(legs: legs)! }

    /// One train, `minutes` long, leaving at `dep`.
    static func direct(_ from: String = "RDG", _ to: String = "PAD", dep: Date = t0, minutes: Int = 30, id: String = "T1") -> PlannedJourney {
        journey(train(from, to, dep: dep, arr: dep.addingTimeInterval(Double(minutes) * 60), id: id))
    }
    /// Two trains with a change between them.
    static func withChange(dep: Date = t0, id: String = "A") -> PlannedJourney {
        journey(train("BRI", "PAD", dep: dep, arr: dep.addingTimeInterval(97 * 60), id: id + "1"),
                change("PAD", 5),
                train("PAD", "LST", dep: dep.addingTimeInterval(102 * 60), arr: dep.addingTimeInterval(113 * 60), op: "Elizabeth line", id: id + "2"))
    }
}
