import Foundation
@testable import TrainAlarm

/// Lets a test hold a call open and release it later.
actor AsyncGate {
    private var isOpen = false
    private var waiters: [CheckedContinuation<Void, Never>] = []
    func wait() async { if isOpen { return }; await withCheckedContinuation { waiters.append($0) } }
    func open() { isOpen = true; waiters.forEach { $0.resume() }; waiters = [] }
}

/// A provider whose answers are scripted per call. Counts every call so tests can assert "no request".
final class PlanProvider: TrainDataProvider {
    var boardResult: Result<[Service], Error> = .success([])
    var details: [String: Result<Service, Error>] = [:]
    /// When set, `serviceDetails` waits on it first (a held-open match).
    var detailGate: AsyncGate?
    /// Results consumed one per call (before `details`), per service id, so one test can script a different answer for each caller.
    var detailSequence: [String: [Result<Service, Error>]] = [:]
    private(set) var boardCalls: [(station: String, from: Date, callingAt: String?)] = []
    private(set) var detailCalls: [String] = []

    func searchStations(query: String) async throws -> [Station] { [] }
    func departureBoard(station: Station, from: Date, callingAt: Station?) async throws -> [Service] {
        boardCalls.append((station.id, from, callingAt?.id))
        return try boardResult.get()
    }
    func serviceDetails(serviceId: String, date: Date) async throws -> Service {
        detailCalls.append(serviceId)
        let scripted = detailSequence[serviceId]?.isEmpty == false ? detailSequence[serviceId]!.removeFirst() : nil
        if let detailGate { await detailGate.wait() }
        if let scripted { return try scripted.get() }
        guard let result = details[serviceId] else { throw ProviderError.http(404) }
        return try result.get()
    }
    var totalCalls: Int { boardCalls.count + detailCalls.count }
}

/// A planner that answers from a closure; records every call.
final class FakePlanner: JourneyPlanner {
    var handler: (PlanQuery, PageToken?) async throws -> PlanPage = { _, _ in PlanPage(journeys: [], earlierToken: nil, laterToken: nil, skipped: 0) }
    private(set) var calls: [(PlanQuery, PageToken?)] = []
    func plan(_ query: PlanQuery, page: PageToken?) async throws -> PlanPage {
        calls.append((query, page))
        return try await handler(query, page)
    }
}

enum PlanServices {
    /// A service with the given stops: (CRS, arrival, departure). Stations come from the directory so they carry coordinates.
    static func service(id: String, directory: StationDirectory, _ stops: [(String, Date?, Date?)]) -> Service {
        ServiceBuilder.service(id: id, stops: stops.map { crs, arr, dep in
            Stop(station: directory.station(crs: crs)!, scheduledArrival: arr, scheduledDeparture: dep, estimatedArrival: arr, estimatedDeparture: dep)
        })
    }
    /// The stand-in for one planned train leg, optionally shifted.
    static func service(for leg: TrainLeg, id: String, directory: StationDirectory, shift: TimeInterval = 0, arrivalShift: TimeInterval = 0) -> Service {
        service(id: id, directory: directory, [(leg.from, nil, leg.departure.addingTimeInterval(shift)), (leg.to, leg.arrival.addingTimeInterval(arrivalShift), nil)])
    }
}
