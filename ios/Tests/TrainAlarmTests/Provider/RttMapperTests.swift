import XCTest
@testable import TrainAlarm

/// Tests RttMapper against a fixture built from RTT's real, verified schema
/// (docs/spec.md §3) - not a live call. If this fixture ever stops matching
/// the real API, that's a signal to re-check the schema, not to loosen
/// these assertions.
final class RttMapperTests: XCTestCase {

    private func loadFixture(_ name: String) throws -> [String: Any] {
        guard let url = Bundle(for: Self.self).url(forResource: name, withExtension: "json", subdirectory: "Fixtures") else {
            throw ProviderError.malformed("fixture \(name).json not found in test bundle")
        }
        let data = try Data(contentsOf: url)
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw ProviderError.malformed("fixture was not a JSON object")
        }
        return json
    }

    func testFullServiceParsesCompleteCallingPattern() throws {
        let fixture = try loadFixture("gb-nr-service")
        let serviceJSON = fixture["service"] as! [String: Any]
        let service = try RttMapper.fullService(serviceJSON)

        XCTAssertEqual(service.id, "gb-nr:L01525:2026-09-13")
        XCTAssertEqual(service.operatorName, "South Western Railway")
        XCTAssertEqual(service.journey.origin.id, "WAT")
        XCTAssertEqual(service.journey.destination.id, "BSK")
        XCTAssertEqual(service.journey.stops.count, 3)
    }

    func testFullServicePrefersLiveEstimateOverSchedule() throws {
        let fixture = try loadFixture("gb-nr-service")
        let serviceJSON = fixture["service"] as! [String: Any]
        let service = try RttMapper.fullService(serviceJSON)

        let woking = service.journey.stops[1]
        let formatter = ISO8601DateFormatter()
        XCTAssertEqual(woking.scheduledArrival, formatter.date(from: "2026-09-13T08:23:00Z"))
        XCTAssertEqual(woking.estimatedArrival, formatter.date(from: "2026-09-13T08:27:00Z"))
    }

    func testFullServiceDestinationStopResolvesFromCallingPattern() throws {
        let fixture = try loadFixture("gb-nr-service")
        let serviceJSON = fixture["service"] as! [String: Any]
        let service = try RttMapper.fullService(serviceJSON)

        let destinationStop = service.journey.destinationStop
        XCTAssertEqual(destinationStop?.station.id, "BSK")
        // realtimeEstimate is the only live field present for this stop -
        // bestRealtime must fall through to it, not just realtimeActual/Forecast.
        let formatter = ISO8601DateFormatter()
        XCTAssertEqual(destinationStop?.estimatedArrival, formatter.date(from: "2026-09-13T08:52:00Z"))
    }

    func testFullServiceNoStopsAreCancelledInHappyPathFixture() throws {
        let fixture = try loadFixture("gb-nr-service")
        let serviceJSON = fixture["service"] as! [String: Any]
        let service = try RttMapper.fullService(serviceJSON)
        XCTAssertFalse(service.journey.stops.contains { $0.isCancelled })
    }

    func testFullServiceAllStopsCancelledWhenServiceIsCancelled() throws {
        let fixture = try loadFixture("gb-nr-service-cancelled")
        let serviceJSON = fixture["service"] as! [String: Any]
        let service = try RttMapper.fullService(serviceJSON)

        XCTAssertEqual(service.journey.stops.count, 3)
        XCTAssertTrue(service.journey.stops.allSatisfy { $0.isCancelled })
        // Cancelled stops still carry their scheduled times - a cancelled
        // service is not the same as "no data", the alarm/tracking layer
        // needs the schedule to know what was supposed to happen.
        let formatter = ISO8601DateFormatter()
        XCTAssertEqual(service.journey.destinationStop?.scheduledArrival, formatter.date(from: "2026-09-13T09:47:00Z"))
        // No realtime fields are present on a cancelled stop in this fixture.
        XCTAssertNil(service.journey.destinationStop?.estimatedArrival)
    }

    func testFullServiceThrowsOnMissingLocationsField() throws {
        // A malformed/incomplete response (missing "locations" entirely)
        // must fail loudly, not silently produce an empty or wrong journey.
        let fixture = try loadFixture("gb-nr-service-malformed")
        let serviceJSON = fixture["service"] as! [String: Any]
        XCTAssertThrowsError(try RttMapper.fullService(serviceJSON)) { error in
            guard case ProviderError.malformed = error else {
                XCTFail("expected ProviderError.malformed, got \(error)")
                return
            }
        }
    }

    func testFullServiceDestinationStopIsNilWhenServiceTerminatesEarly() throws {
        // The service's "destination" field still says Basingstoke, but the
        // calling pattern only reaches Woking (TERMINATES) - models a real
        // early-termination/diversion case from docs/spec.md §4.
        let fixture = try loadFixture("gb-nr-service-destination-dropped")
        let serviceJSON = fixture["service"] as! [String: Any]
        let service = try RttMapper.fullService(serviceJSON)

        XCTAssertEqual(service.journey.destination.id, "BSK")
        XCTAssertEqual(service.journey.stops.count, 2)
        XCTAssertNil(service.journey.destinationStop)
    }

    func testLiveBoardMapsToRealDates() throws {
        let json = try loadFixture("gb-nr-live-board")
        let kgx = Station(id: "KGX", name: "London Kings Cross", latitude: 0, longitude: 0)
        let services = (json["services"] as! [[String: Any]]).map { try! RttMapper.serviceSummary($0, atStation: kgx) }
        XCTAssertEqual(services.count, 8)
        for service in services {
            let stop = service.journey.stops[0]
            XCTAssertTrue(stop.scheduledArrival != nil || stop.scheduledDeparture != nil, "no scheduled time for \(service.id)")
        }
    }

    func testPlatformPrefersActualThenForecastThenPlanned() {
        XCTAssertEqual(RttMapper.platform(["platform": ["planned": "0R", "actual": "0"]]), "0")
        XCTAssertEqual(RttMapper.platform(["platform": ["planned": "9", "forecast": "10"]]), "10")
        XCTAssertEqual(RttMapper.platform(["platform": ["planned": "4"]]), "4")
        XCTAssertEqual(RttMapper.platform(["platform": ["planned": " 4B "]]), "4B")
    }

    func testPlatformIsNilWhenAbsentEmptyOrBlank() {
        XCTAssertNil(RttMapper.platform(nil))
        XCTAssertNil(RttMapper.platform([:]))
        XCTAssertNil(RttMapper.platform(["platform": [:]]))
        XCTAssertNil(RttMapper.platform(["platform": ["planned": ""]]))
        XCTAssertNil(RttMapper.platform(["platform": ["planned": "   ", "forecast": ""]]))
        // an empty actual falls through to the next value
        XCTAssertEqual(RttMapper.platform(["platform": ["actual": "", "planned": "7"]]), "7")
    }

    func testPlatformZeroIsAValidPlatform() {
        XCTAssertEqual(RttMapper.platform(["platform": ["planned": "0"]]), "0")
    }

    func testLiveBoardRowsCarryTheirPlatforms() throws {
        let json = try loadFixture("gb-nr-live-board")
        let kgx = Station(id: "KGX", name: "London Kings Cross", latitude: 0, longitude: 0)
        let services = try (json["services"] as! [[String: Any]]).map { try RttMapper.serviceSummary($0, atStation: kgx) }
        XCTAssertEqual(services.map { $0.journey.stops[0].platform }, ["9", "0", "9", "9", "0", "8", "9", "9"])
    }

    func testBoardEntryWithoutLocationMetadataHasNoPlatform() throws {
        let json = try loadFixture("gb-nr-live-board")
        var first = (json["services"] as! [[String: Any]])[0]
        first.removeValue(forKey: "locationMetadata")
        let kgx = Station(id: "KGX", name: "London Kings Cross", latitude: 0, longitude: 0)
        XCTAssertNil(try RttMapper.serviceSummary(first, atStation: kgx).journey.stops[0].platform)
    }

    func testLiveBoardOriginAndDestinationHaveNoCrsSoIdIsTheDescription() throws {
        let json = try loadFixture("gb-nr-live-board")
        let first = (json["services"] as! [[String: Any]])[0]
        let kgx = Station(id: "KGX", name: "London Kings Cross", latitude: 0, longitude: 0)
        let service = try RttMapper.serviceSummary(first, atStation: kgx)
        XCTAssertEqual(service.journey.destination.id, service.journey.destination.name)   // V7: no shortCodes on live board rows
        XCTAssertTrue(service.id.hasPrefix("gb-nr:"))
    }

    func testLiveServiceMapsStopsWithCrsCodesAndRealDates() throws {
        let json = try loadFixture("gb-nr-live-service")
        let service = try RttMapper.fullService(json["service"] as! [String: Any])
        XCTAssertEqual(service.journey.stops.count, 3)
        XCTAssertEqual(service.journey.stops.last?.station.id, "KGX")
        XCTAssertNotNil(service.journey.stops.first?.scheduledDeparture)
        XCTAssertNotNil(service.journey.stops.last?.scheduledArrival)
    }

    private func fullService(_ name: String) throws -> Service {
        let fixture = try loadFixture(name)
        return try RttMapper.fullService(fixture["service"] as! [String: Any])
    }

    func testDepartureCancelledOnIntermediateStopIsNotArrivalCancelled() throws {
        let woking = try fullService("gb-nr-service-departure-cancelled").journey.stops[1]
        XCTAssertFalse(woking.isArrivalCancelled)
        XCTAssertTrue(woking.isDepartureCancelled)
        XCTAssertTrue(woking.isCancelled)
    }

    func testDisplayAsIsMappedPerStop() throws {
        let stops = try fullService("gb-nr-service-display-as").journey.stops
        let expected: [StopDisplay?] = [.call, .pass, .diverted, .cancelled, .unknown, .terminates]
        XCTAssertEqual(stops.map(\.displayAs), expected)
    }

    func testPassStopHasNoArrivalOrDepartureBecausePassActivityIsNotMapped() throws {
        let pass = try fullService("gb-nr-service-display-as").journey.stops[1]
        XCTAssertNil(pass.scheduledArrival)
        XCTAssertNil(pass.scheduledDeparture)
        XCTAssertNil(pass.bestArrival)
    }

    func testHasArrivedOnlyWhenArrivalHasRealtimeActual() throws {
        let stops = try fullService("gb-nr-service-display-as").journey.stops
        XCTAssertEqual(stops.map(\.hasArrived), [false, false, false, false, false, true])
    }

    func testExplicitJsonNullsMapToNil() throws {
        let stops = try fullService("gb-nr-service-nulls").journey.stops
        XCTAssertNil(stops[0].displayAs)
        XCTAssertNil(stops[0].estimatedDeparture)
        XCTAssertNil(stops[1].displayAs)
        XCTAssertNil(stops[1].estimatedArrival)
        XCTAssertFalse(stops[1].hasArrived)
    }

    func testWrongCaseDisplayAsIsUnknownAndUnparseableActualIsNotArrived() throws {
        let location: [String: Any] = [
            "location": ["description": "Reading", "shortCodes": ["RDG"]],
            "temporalData": [
                "arrival": ["scheduleAdvertised": "2026-09-13T08:00:00Z", "realtimeActual": "garbage"],
                "displayAs": "call",
            ],
        ]
        let stop = try RttMapper.stop(from: location)
        XCTAssertEqual(stop.displayAs, .unknown)
        XCTAssertFalse(stop.hasArrived)
        XCTAssertNil(stop.estimatedArrival)
    }

    func testNullOperatorNameFallsBackToUnknown() throws {
        let lineUp: [String: Any] = [
            "scheduleMetadata": ["uniqueIdentity": "gb-nr:X:2026-09-13", "operator": ["name": NSNull()]],
            "temporalData": [String: Any](),
        ]
        let atStation = Station(id: "WAT", name: "London Waterloo", latitude: 51.5031, longitude: -0.1132)
        XCTAssertEqual(try RttMapper.serviceSummary(lineUp, atStation: atStation).operatorName, "Unknown")
    }

    func testFullServiceThrowsMalformedForEmptyLocations() {
        let service: [String: Any] = [
            "scheduleMetadata": ["uniqueIdentity": "gb-nr:X:2026-09-13"],
            "locations": [[String: Any]](),
        ]
        XCTAssertThrowsError(try RttMapper.fullService(service)) { error in
            XCTAssertEqual(error as? ProviderError, .malformed("service had no locations"))
        }
    }

    func testStopThrowsMalformedWhenTemporalDataIsMissing() {
        let location: [String: Any] = ["location": ["description": "Reading"]]
        XCTAssertThrowsError(try RttMapper.stop(from: location)) { error in
            guard case ProviderError.malformed = error else {
                return XCTFail("expected malformed, got \(error)")
            }
        }
    }

    private let waterloo = Station(id: "WAT", name: "London Waterloo", latitude: 51.5031, longitude: -0.1132)

    private func lineUps() throws -> [[String: Any]] {
        try loadFixture("gb-nr-location")["services"] as! [[String: Any]]
    }

    func testServiceSummaryMapsALineUpEntry() throws {
        let service = try RttMapper.serviceSummary(try lineUps()[0], atStation: waterloo)

        XCTAssertEqual(service.id, "gb-nr:L02001:2026-09-13")
        XCTAssertEqual(service.operatorName, "South Western Railway")
        XCTAssertEqual(service.journey.origin.id, "WAT")
        XCTAssertEqual(service.journey.destination.id, "BSK")
        XCTAssertEqual(service.journey.stops.count, 1)
        let stop = service.journey.stops[0]
        let formatter = ISO8601DateFormatter()
        XCTAssertEqual(stop.scheduledDeparture, formatter.date(from: "2026-09-13T14:00:00Z"))
        XCTAssertEqual(stop.estimatedDeparture, formatter.date(from: "2026-09-13T14:02:00Z"))
        XCTAssertEqual(stop.displayAs, .call)
        XCTAssertFalse(stop.isCancelled)
    }

    func testServiceSummaryMapsACancelledLineUp() throws {
        let service = try RttMapper.serviceSummary(try lineUps()[1], atStation: waterloo)

        XCTAssertEqual(service.journey.destination.id, "SOU")
        let stop = service.journey.stops[0]
        XCTAssertFalse(stop.isArrivalCancelled)
        XCTAssertTrue(stop.isDepartureCancelled)
        XCTAssertEqual(stop.displayAs, .cancelled)
    }

    func testServiceSummaryFallsBackToTheBoardStationWithoutOriginOrDestination() throws {
        let lineUp: [String: Any] = [
            "scheduleMetadata": ["uniqueIdentity": "gb-nr:X:2026-09-13"],
            "temporalData": ["departure": ["scheduleAdvertised": "2026-09-13T14:00:00Z"]],
        ]
        let service = try RttMapper.serviceSummary(lineUp, atStation: waterloo)
        XCTAssertEqual(service.journey.origin.id, "WAT")
        XCTAssertEqual(service.journey.destination.id, "WAT")
    }

    func testServiceSummaryThrowsMalformedWithoutScheduleMetadata() {
        let lineUp: [String: Any] = ["temporalData": [String: Any]()]
        XCTAssertThrowsError(try RttMapper.serviceSummary(lineUp, atStation: waterloo)) { error in
            guard case ProviderError.malformed = error else {
                return XCTFail("expected malformed, got \(error)")
            }
        }
    }

    func testSharedLocalTimeTableGivesTheSameInstantsOnBothPlatforms() throws {
        let table = try loadFixture("rtt-local-times")["cases"] as! [[String: Any]]
        let iso = ISO8601DateFormatter()
        for row in table {
            let input = row["input"] as! String
            let parsed = RttMapper.parseTime(input)
            if let expected = row["utc"] as? String {
                XCTAssertEqual(parsed, iso.date(from: expected), "input \(input)")
            } else {
                XCTAssertNil(parsed, "input \(input) should not parse")
            }
        }
    }

    func testOffsetLessVariantReadsSeptemberTimesAsBritishSummerTime() throws {
        let z = try RttMapper.fullService(try loadFixture("gb-nr-service-cancelled")["service"] as! [String: Any])
        let local = try RttMapper.fullService(try loadFixture("gb-nr-service-cancelled-local")["service"] as! [String: Any])
        XCTAssertEqual(z.journey.stops.count, local.journey.stops.count)
        for (a, b) in zip(z.journey.stops, local.journey.stops) {
            if let arrival = a.scheduledArrival { XCTAssertEqual(b.scheduledArrival, arrival.addingTimeInterval(-3600)) }
            if let departure = a.scheduledDeparture { XCTAssertEqual(b.scheduledDeparture, departure.addingTimeInterval(-3600)) }
        }
    }

    func testTimesLookShiftedWhenFewerThanHalfFallInsideTheWindow() {
        let from = ISO8601DateFormatter().date(from: "2026-12-07T14:36:41Z")!
        let to = from.addingTimeInterval(3600)
        let inside = [10, 20, 40].map { from.addingTimeInterval(Double($0) * 60) }
        let early = [-70, -80, -90, 30].map { from.addingTimeInterval(Double($0) * 60) }
        XCTAssertFalse(RttMapper.timesLookShifted(inside, from: from, to: to))
        XCTAssertTrue(RttMapper.timesLookShifted(early, from: from, to: to))      // only 1 of 4 inside: suspect
        XCTAssertFalse(RttMapper.timesLookShifted(Array(early.prefix(2)), from: from, to: to))   // fewer than 3 times: never suspect
        XCTAssertFalse(RttMapper.timesLookShifted([from.addingTimeInterval(-20 * 60)] + inside, from: from, to: to))   // a delayed train only
    }

    func testTheLiveBoardIsFlaggedWhenEveryTimeIsShiftedByAnHourEitherWay() throws {
        let json = try loadFixture("gb-nr-live-board")
        let window = try XCTUnwrap(json["query"] as? [String: Any])
        let from = try XCTUnwrap(RttMapper.parseTime(window["timeFrom"] as? String))
        let to = try XCTUnwrap(RttMapper.parseTime(window["timeTo"] as? String))
        let kgx = Station(id: "KGX", name: "London Kings Cross", latitude: 0, longitude: 0)
        let times = try (json["services"] as! [[String: Any]]).compactMap { row -> Date? in
            let stop = try RttMapper.serviceSummary(row, atStation: kgx).journey.stops.first
            return stop?.scheduledArrival ?? stop?.scheduledDeparture
        }
        XCTAssertEqual(times.count, 8)
        XCTAssertFalse(RttMapper.timesLookShifted(times, from: from, to: to))
        XCTAssertTrue(RttMapper.timesLookShifted(times.map { $0.addingTimeInterval(-3600) }, from: from, to: to))
        XCTAssertTrue(RttMapper.timesLookShifted(times.map { $0.addingTimeInterval(3600) }, from: from, to: to))
    }
}
