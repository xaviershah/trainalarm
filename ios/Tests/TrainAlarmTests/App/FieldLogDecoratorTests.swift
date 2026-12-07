import XCTest
@testable import TrainAlarm

final class RecordingSink: FieldLogSink, @unchecked Sendable {
    private let lock = NSLock()
    private var stored: [String] = []
    func log(_ line: String) { lock.lock(); stored.append(line); lock.unlock() }
    var lines: [String] { lock.lock(); defer { lock.unlock() }; return stored }
}

private struct StubProvider: TrainDataProvider {
    var board: Result<[Service], Error> = .success([])
    var details: Result<Service, Error> = .failure(ProviderError.http(400))
    func searchStations(query: String) async throws -> [Station] { [] }
    func departureBoard(station: Station, from: Date, callingAt: Station?) async throws -> [Service] { try board.get() }
    func serviceDetails(serviceId: String, date: Date) async throws -> Service { try details.get() }
}

private struct StubScheduler: AlarmScheduler {
    var error: Error?
    func schedule(fireAt: Date) async throws { if let error { throw error } }
    func cancel() async {}
}

private struct StubLocation: LocationSource {
    var fix: LocationFix?
    func latestFix() -> LocationFix? { fix }
}

final class FieldLogDecoratorTests: XCTestCase {
    private let station = Station(id: "KGX", name: "London Kings Cross", latitude: 51.53, longitude: -0.12)
    private let t0 = ISO8601DateFormatter().date(from: "2026-12-07T14:33:27Z")!

    func testProviderLogsPollSuccessAndFailureByKindOnly() async throws {
        let sink = RecordingSink()
        let service = ServiceBuilder.happyPath()
        let ok = LoggingProvider(base: StubProvider(details: .success(service)), log: sink)
        _ = try await ok.serviceDetails(serviceId: service.id, date: t0)
        let bad = LoggingProvider(base: StubProvider(details: .failure(ProviderError.http(400))), log: sink)
        _ = try? await bad.serviceDetails(serviceId: "gb-nr:G1:2026-12-07", date: t0)
        XCTAssertEqual(sink.lines, ["poll ok id=\(service.id) stops=\(service.journey.stops.count)",
                                    "poll failed id=gb-nr:G1:2026-12-07 kind=http(400)"])
    }

    func testProviderLogsBoardResultsAndNeverLogsACancellation() async throws {
        let sink = RecordingSink()
        let ok = LoggingProvider(base: StubProvider(board: .success([ServiceBuilder.happyPath()])), log: sink)
        _ = try await ok.departureBoard(station: station, from: t0, callingAt: nil)
        let failing = LoggingProvider(base: StubProvider(board: .failure(ProviderError.network("down"))), log: sink)
        _ = try? await failing.departureBoard(station: station, from: t0, callingAt: nil)
        let cancelled = LoggingProvider(base: StubProvider(board: .failure(CancellationError())), log: sink)
        do { _ = try await cancelled.departureBoard(station: station, from: t0, callingAt: nil); XCTFail("must rethrow") }
        catch is CancellationError {}
        XCTAssertEqual(sink.lines, ["board ok station=KGX services=1", "board failed station=KGX kind=network"])
    }

    func testPollLineCarriesTheDestinationEtaAndDelayOnceABoardNamedIt() async throws {
        let sink = RecordingSink()
        let service = ServiceBuilder.happyPath()
        let destination = try XCTUnwrap(service.journey.stops.last)
        let provider = LoggingProvider(base: StubProvider(board: .success([service]), details: .success(service)), log: sink)
        _ = try await provider.serviceDetails(serviceId: service.id, date: t0)               // no board yet: no destination part
        _ = try await provider.departureBoard(station: station, from: t0, callingAt: destination.station)
        _ = try await provider.serviceDetails(serviceId: service.id, date: t0)
        XCTAssertEqual(sink.lines[0], "poll ok id=\(service.id) stops=\(service.journey.stops.count)")
        let line = sink.lines[2]
        XCTAssertTrue(line.hasPrefix("poll ok id=\(service.id) stops=\(service.journey.stops.count) dest=\(destination.station.id) eta="), line)
        XCTAssertTrue(line.contains(" sched=\(FieldLogFormat.iso(destination.scheduledArrival)) delay="), line)
    }

    func testSchedulerLogsScheduleCancelAndFailure() async {
        let sink = RecordingSink()
        let good = LoggingScheduler(base: StubScheduler(), log: sink)
        try? await good.schedule(fireAt: t0)
        await good.cancel()
        let refusing = LoggingScheduler(base: StubScheduler(error: ProviderError.http(1)), log: sink)
        do { try await refusing.schedule(fireAt: t0); XCTFail("must rethrow") } catch {}
        XCTAssertEqual(sink.lines, ["alarm schedule fireAt=2026-12-07T14:33:27Z", "alarm cancel",
                                    "alarm schedule-failed fireAt=2026-12-07T14:33:27Z error=ProviderError"])
    }

    func testLocationLogsAccuracyAndAgeNeverThePosition() {
        let sink = RecordingSink()
        let fix = LocationFix(latitude: 51.5, longitude: -0.1, timestamp: t0.addingTimeInterval(-3), accuracy: 12)
        let source = LoggingLocationSource(base: StubLocation(fix: fix), log: sink, now: { self.t0 })
        XCTAssertEqual(source.latestFix(), fix)
        XCTAssertEqual(sink.lines, ["fix accuracy=12m age=3s usable=true"])
        XCTAssertFalse(sink.lines[0].contains("51.5"))
    }
}
