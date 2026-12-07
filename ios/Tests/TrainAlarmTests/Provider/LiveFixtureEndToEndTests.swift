import XCTest
@testable import TrainAlarm

/// Live fixture (captured 2026-12-07, spec §2) through the real mapper and the real monitor.
final class LiveFixtureEndToEndTests: XCTestCase {
    private let iso = ISO8601DateFormatter()

    private func liveService() throws -> Service {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "gb-nr-live-service", withExtension: "json", subdirectory: "Fixtures"))
        let json = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
        return try RttMapper.fullService(try XCTUnwrap(json["service"] as? [String: Any]))
    }

    func testTheLiveServiceGivesTheForecastEtaAndAnAlarmTenMinutesBefore() throws {
        let service = try liveService()
        let kgx = try XCTUnwrap(service.journey.stops.last)
        XCTAssertEqual(kgx.station.id, "KGX")
        XCTAssertEqual(kgx.scheduledArrival, iso.date(from: "2026-12-07T14:32:00Z"))
        XCTAssertEqual(kgx.estimatedArrival, iso.date(from: "2026-12-07T14:39:00Z"))
        XCTAssertFalse(kgx.hasArrived)
        XCTAssertNil(service.journey.stops.first?.scheduledArrival)       // the origin only has a departure

        let plan = TrackerPlan(boardingId: "KLN", destinationId: "KGX", destinationCoordinate: nil, config: TrackerConfig(leadTime: 600))
        let step = JourneyMonitor(plan: plan).start(snapshot: service, now: iso.date(from: "2026-12-07T12:00:00Z")!)
        guard case let .schedule(fireAt) = step.action else { return XCTFail("expected a schedule, got \(step.action)") }
        XCTAssertEqual(fireAt, iso.date(from: "2026-12-07T14:29:00Z"))    // the 14:39 forecast, not the 14:32 timetable, minus 10 minutes
    }
}
