import Foundation

/// When the rider wants to travel. `now` is resolved by the planner's clock.
enum PlanWhen: Equatable {
    case now
    case departAt(Date)
    case arriveBy(Date)
}

/// The question. From and To are directory stations (they carry the coordinates the planner needs).
struct PlanQuery: Equatable {
    let from: Station
    let to: Station
    let when: PlanWhen
}

enum ChangeKind: String, Equatable { case walk, tube, sameStation }

/// One train. Stations are CRS codes (names come from the directory); times are the scheduled times.
struct TrainLeg: Equatable {
    let from: String
    let to: String
    let departure: Date
    let arrival: Date
    let operatorName: String
    let headsign: String
    let tripId: String
}

/// All connector legs between two trains, collapsed into one row.
struct ChangeLeg: Equatable {
    let from: String
    let to: String
    let minutes: Int
    let kind: ChangeKind
}

enum PlannedLeg: Equatable {
    case train(TrainLeg)
    case change(ChangeLeg)

    var isTrain: Bool { if case .train = self { return true } else { return false } }
}

/// One journey option: trains separated by change rows. Value type, no map or UI types.
struct PlannedJourney: Equatable {
    let legs: [PlannedLeg]

    /// nil unless at least one train leg exists.
    init?(legs: [PlannedLeg]) {
        guard legs.contains(where: \.isTrain) else { return nil }
        self.legs = legs
    }

    var trainLegs: [TrainLeg] { legs.compactMap { if case .train(let t) = $0 { return t } else { return nil } } }
    var departure: Date { trainLegs[0].departure }
    var arrival: Date { trainLegs[trainLegs.count - 1].arrival }
    var from: String { trainLegs[0].from }
    var to: String { trainLegs[trainLegs.count - 1].to }
    var changes: Int { trainLegs.count - 1 }
    var durationMinutes: Int { Int(arrival.timeIntervalSince(departure) / 60) }

    /// Distinct operator names in travel order.
    var operators: [String] {
        var seen: [String] = []
        for leg in trainLegs where !leg.operatorName.isEmpty && !seen.contains(leg.operatorName) { seen.append(leg.operatorName) }
        return seen
    }

    /// First departure plus every trip id: the dedupe key for saving and the link from a tracked leg back to its plan.
    var id: String { "\(Int(departure.timeIntervalSince1970))-" + trainLegs.map(\.tripId).joined(separator: "+") }

    /// Index into `legs` of the next train leg after `index`, or nil.
    func nextTrainLegIndex(after index: Int) -> Int? { legs.indices.first { $0 > index && legs[$0].isTrain } }

    /// The change row that sits immediately before the train at `legIndex`, if any.
    func change(before legIndex: Int) -> ChangeLeg? {
        guard legIndex > 0, case .change(let change) = legs[legIndex - 1] else { return nil }
        return change
    }
}

/// An opaque paging token: the server cursor with the query it belongs to, so a cursor is never sent with another query.
struct PageToken: Equatable {
    let cursor: String
    let query: PlanQuery
}

struct PlanPage: Equatable {
    let journeys: [PlannedJourney]
    let earlierToken: PageToken?
    let laterToken: PageToken?
    /// Itineraries dropped (unknown mode, no stopCode, unknown CRS, wrong ends, inconsistent times).
    let skipped: Int
}

/// The only thing UI and session code know about planning, as `TrainDataProvider` is for live data.
/// When `page` is given the planner uses `page.query`, so a cursor can never be sent with a different query.
protocol JourneyPlanner {
    func plan(_ query: PlanQuery, page: PageToken?) async throws -> PlanPage
}

/// Planner constants (not literals in the UI).
enum PlanConfig {
    /// Journeys asked for per request.
    static let pageSize = 5
    /// The date picker's upper limit, in days from today. The timetable ends about five months ahead.
    static let maxDaysAhead = 140
    /// Walk caps sent as maxPreTransitTime and maxPostTransitTime (60 s is the floor the live probe found).
    static let walkCapSeconds = 60
}
