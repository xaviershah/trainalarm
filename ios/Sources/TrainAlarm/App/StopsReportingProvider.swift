import Foundation

/// Wraps the provider handed to the tracker: every successful `serviceDetails` for the tracked service is also
/// reported to the model, so the stop times stay live without another request. Board, search and failed calls pass through.
/// The tracker is an actor, so `onRefreshed` hops to the main actor.
struct StopsReportingProvider: TrainDataProvider {
    let base: TrainDataProvider
    let serviceId: String
    let onRefreshed: @MainActor (Service) -> Void

    func searchStations(query: String) async throws -> [Station] { try await base.searchStations(query: query) }

    func departureBoard(station: Station, from: Date, callingAt: Station?) async throws -> [Service] {
        try await base.departureBoard(station: station, from: from, callingAt: callingAt)
    }

    func serviceDetails(serviceId: String, date: Date) async throws -> Service {
        let service = try await base.serviceDetails(serviceId: serviceId, date: date)
        if service.id == self.serviceId { await onRefreshed(service) }
        return service
    }
}
