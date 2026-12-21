import Foundation

enum LegMatch: Equatable {
    case matched(Service)
    case notToday
    case notFound
}

/// Finds the real RTT service for a planned train. Spec section 3; one instance per session, so `uidRouteDisabled` lives that long.
@MainActor
final class LegMatcher {
    static let tolerance: TimeInterval = 60
    static let lookBack: TimeInterval = 120
    static let candidateCap = 3

    private let provider: TrainDataProvider
    private let directory: StationDirectory
    private let now: () -> Date
    /// Set once the UID route has answered 404: the planner's ids are not RTT's, so stop spending a call on it.
    private(set) var uidRouteDisabled = false

    init(provider: TrainDataProvider, directory: StationDirectory, now: @escaping () -> Date = Date.init) {
        self.provider = provider
        self.directory = directory
        self.now = now
    }

    /// `20261223_07:25_gb-national-rail_W76844_1` becomes `W76844:2026-12-23`.
    nonisolated static func serviceId(fromTripId tripId: String) -> String? {
        let parts = tripId.split(separator: "_", omittingEmptySubsequences: false)
        guard parts.count >= 4, parts[0].count == 8, parts[0].allSatisfy(\.isNumber), !parts[3].isEmpty else { return nil }
        let d = String(parts[0])
        return "\(parts[3]):\(d.prefix(4))-\(d.dropFirst(4).prefix(2))-\(d.suffix(2))"
    }

    func match(_ leg: TrainLeg, maxCandidates: Int = LegMatcher.candidateCap) async throws -> LegMatch {
        let current = now()
        guard LondonTime.sameDay(leg.departure, current) else { return .notToday }
        guard current <= leg.departure.addingTimeInterval(Self.tolerance) else { return .notFound }      // already left
        guard let from = directory.station(crs: leg.from), let to = directory.station(crs: leg.to) else { return .notFound }

        if !uidRouteDisabled, let id = Self.serviceId(fromTripId: leg.tripId) {
            if let service = try await verified(id, leg: leg, isUidRoute: true) { return .matched(service) }
        }

        let timeFrom = max(current, leg.departure.addingTimeInterval(-Self.lookBack))
        let rows: [Service]
        do { rows = try await provider.departureBoard(station: from, from: timeFrom, callingAt: to) }
        catch let error where Self.mustPropagate(error) { throw error }
        catch { return .notFound }

        let candidates = rows
            .compactMap { row -> (Service, TimeInterval)? in
                guard let stop = row.journey.stops.first(where: { $0.station.id == leg.from }), let d = stop.scheduledDeparture else { return nil }
                let delta = abs(d.timeIntervalSince(leg.departure))
                return delta <= Self.tolerance ? (row, delta) : nil
            }
            .sorted { $0.1 < $1.1 }
            .prefix(maxCandidates)
        for (row, _) in candidates {
            if let service = try await verified(row.id, leg: leg, isUidRoute: false) { return .matched(service) }
        }
        return .notFound
    }

    /// One `serviceDetails` call; the service only counts when it leaves `from` and reaches `to` on the plan's times.
    private func verified(_ id: String, leg: TrainLeg, isUidRoute: Bool) async throws -> Service? {
        let service: Service
        do { service = try await provider.serviceDetails(serviceId: id, date: leg.departure) }
        catch let error where Self.mustPropagate(error) { throw error }
        catch {
            if isUidRoute, case ProviderError.http(404) = error { uidRouteDisabled = true }
            return nil
        }
        let stops = service.journey.stops
        guard let fromIndex = stops.firstIndex(where: { $0.station.id == leg.from }),
              let toIndex = stops.firstIndex(where: { $0.station.id == leg.to }), fromIndex < toIndex,
              let dep = stops[fromIndex].scheduledDeparture, let arr = stops[toIndex].scheduledArrival,
              abs(dep.timeIntervalSince(leg.departure)) <= Self.tolerance,
              abs(arr.timeIntervalSince(leg.arrival)) <= Self.tolerance else { return nil }
        return service
    }

    /// Rate limiting and cancellation must reach the caller; every other failure just means "not this route".
    nonisolated static func mustPropagate(_ error: Error) -> Bool {
        if error is CancellationError { return true }
        if case ProviderError.rateLimited = error { return true }
        if case ProviderError.http(429) = error { return true }
        return false
    }
}
