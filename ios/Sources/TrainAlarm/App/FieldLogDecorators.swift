import Foundation

/// The destination named by the latest board request, so a poll can report the arrival at it.
final class DestinationMemory: @unchecked Sendable {
    private let lock = NSLock()
    private var stored: String?
    var destination: String? { lock.lock(); defer { lock.unlock() }; return stored }
    func set(_ id: String) { lock.lock(); stored = id; lock.unlock() }
}

/// Logs each provider call's outcome: kind only, never a message or a URL (spec §4.5). A cancellation is not logged.
struct LoggingProvider: TrainDataProvider {
    let base: TrainDataProvider
    let log: FieldLogSink
    private let memory = DestinationMemory()

    init(base: TrainDataProvider, log: FieldLogSink) {
        self.base = base
        self.log = log
    }

    func searchStations(query: String) async throws -> [Station] { try await base.searchStations(query: query) }

    func departureBoard(station: Station, from: Date, callingAt: Station?) async throws -> [Service] {
        if let callingAt { memory.set(callingAt.id) }
        do {
            let services = try await base.departureBoard(station: station, from: from, callingAt: callingAt)
            log.log("board ok station=\(station.id) services=\(services.count)")
            return services
        } catch {
            if !(error is CancellationError) { log.log("board failed station=\(station.id) kind=\(FieldLogFormat.providerError(error))") }
            throw error
        }
    }

    func serviceDetails(serviceId: String, date: Date) async throws -> Service {
        do {
            let service = try await base.serviceDetails(serviceId: serviceId, date: date)
            log.log(pollLine(serviceId, service))
            return service
        } catch {
            if !(error is CancellationError) { log.log("poll failed id=\(serviceId) kind=\(FieldLogFormat.providerError(error))") }
            throw error
        }
    }
}

extension LoggingProvider {
    /// `poll ok …`, plus the live and timetable arrival at the destination once a board has named one.
    fileprivate func pollLine(_ id: String, _ service: Service) -> String {
        var line = "poll ok id=\(id) stops=\(service.journey.stops.count)"
        if let destination = memory.destination, let stop = service.journey.stops.last(where: { $0.station.id == destination }) {
            line += " dest=\(destination) eta=\(FieldLogFormat.iso(stop.estimatedArrival)) sched=\(FieldLogFormat.iso(stop.scheduledArrival))"
            line += " delay=\(FieldLogFormat.delay(eta: stop.estimatedArrival, scheduled: stop.scheduledArrival))"
        }
        return line
    }
}

/// Logs every fix the tracker reads: accuracy, age and whether it is usable. Never the position.
struct LoggingLocationSource: LocationSource {
    let base: LocationSource
    let log: FieldLogSink
    var maxAccuracy: Double = TrackerConfig(leadTime: 0).maxFixAccuracy
    var maxAge: TimeInterval = TrackerConfig(leadTime: 0).maxFixAge
    var now: () -> Date = { Date() }

    func latestFix() -> LocationFix? {
        let fix = base.latestFix()
        log.log(FieldLogFormat.fix(fix, now: now(), maxAccuracy: maxAccuracy, maxAge: maxAge))
        return fix
    }
}

/// Logs each alarm call, including the OS refusing one.
struct LoggingScheduler: AlarmScheduler {
    let base: AlarmScheduler
    let log: FieldLogSink

    func schedule(fireAt: Date) async throws {
        do {
            try await base.schedule(fireAt: fireAt)
            log.log("alarm schedule fireAt=\(FieldLogFormat.iso(fireAt))")
        } catch {
            if !(error is CancellationError) {
                log.log("alarm schedule-failed fireAt=\(FieldLogFormat.iso(fireAt)) error=\(type(of: error))")
            }
            throw error
        }
    }

    func cancel() async {
        await base.cancel()
        log.log("alarm cancel")
    }
}
