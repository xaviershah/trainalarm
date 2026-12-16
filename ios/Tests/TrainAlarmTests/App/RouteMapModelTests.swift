import XCTest
@testable import TrainAlarm

final class RouteMapModelTests: XCTestCase {
    private func stop(_ id: String, _ lat: Double, _ lon: Double, arr: String? = nil, dep: String? = nil,
                      arrived: Bool = false, display: StopDisplay? = .call) -> Stop {
        Stop(station: Station(id: id, name: id, latitude: lat, longitude: lon),
             scheduledArrival: arr.map(ServiceBuilder.time), scheduledDeparture: dep.map(ServiceBuilder.time),
             estimatedArrival: nil, estimatedDeparture: nil, displayAs: display, hasArrived: arrived)
    }

    private func make(_ stops: [Stop], now: String, from: String? = nil, to: String? = nil,
                      display: TrackingDisplay = TrackingDisplay()) -> RouteMap? {
        RouteMapModel.make(stops: stops, from: from ?? stops.first!.station.id, to: to ?? stops.last!.station.id,
                           now: ServiceBuilder.time(now), display: display)
    }

    /// A(51,-1) -> B(51,0) -> C PASS (52,0) -> D(52,1). B departs 08:11, D arrives 08:30. B has been reached.
    private var passRoute: [Stop] {
        [stop("A", 51, -1, dep: "08:00:00"), stop("B", 51, 0, arr: "08:10:00", dep: "08:11:00", arrived: true),
         stop("C", 52, 0, display: .pass), stop("D", 52, 1, arr: "08:30:00")]
    }

    private func c(_ lat: Double, _ lon: Double) -> Coordinate { Coordinate(latitude: lat, longitude: lon) }

    func testLineIncludesPassStopsButStopsListSkipsThem() throws {
        let map = try XCTUnwrap(make(passRoute, now: "08:15:45"))
        XCTAssertEqual(map.line, [c(51, -1), c(51, 0), c(52, 0), c(52, 1)])
        XCTAssertEqual(map.stops.map(\.index), [0, 1, 2])
        XCTAssertEqual(map.stops.map(\.coordinate), [c(51, -1), c(51, 0), c(52, 1)])
        XCTAssertEqual(map.stops.map(\.isDestination), [false, false, true])
        XCTAssertEqual(map.stops.map(\.state), [.passed, .passed, .next])
    }

    func testAStopWithoutCoordinatesIsSkippedAndTheLineContinues() throws {
        var stops = passRoute
        stops[1] = stop("B", 0, 0, arr: "08:10:00", dep: "08:11:00", arrived: true)
        let map = try XCTUnwrap(make(stops, now: "08:15:45"))
        XCTAssertEqual(map.line, [c(51, -1), c(52, 0), c(52, 1)])
        XCTAssertEqual(map.stops.map(\.index), [0, 2])
        XCTAssertNil(map.train)   // the train is between B and D and B has no coordinate
    }

    func testTrainBetweenStopsIsPlacedAlongThePolylineNotTheChord() throws {
        // fraction 0.25 of B->D; the path B->C->D is 1.0 + 0.6157 long (cos 52 deg), so 0.25 is 0.4039 along B->C.
        let train = try XCTUnwrap(make(passRoute, now: "08:15:45")?.train)
        XCTAssertEqual(train.latitude, 51.4039, accuracy: 0.001)
        XCTAssertEqual(train.longitude, 0, accuracy: 0.001)   // a chord point would be (51.25, 0.25)
    }

    func testNilFractionPlacesTheTrainAtTheMiddleOfTheStretch() throws {
        var stops = passRoute
        stops[3] = stop("D", 52, 1)   // no times at D: the fraction is nil
        let train = try XCTUnwrap(make(stops, now: "08:12:00")?.train)
        XCTAssertEqual(train.latitude, 51.8079, accuracy: 0.001)   // half of 1.6157 is 0.8079 along B->C
        XCTAssertEqual(train.longitude, 0, accuracy: 0.001)
    }

    func testNoTrainWhenCancelledFeedLostOrDestinationDropped() throws {
        for tweak in [{ (d: inout TrackingDisplay) in d.cancelled = true },
                      { (d: inout TrackingDisplay) in d.feedLost = true },
                      { (d: inout TrackingDisplay) in d.destinationDropped = true }] {
            var display = TrackingDisplay(); tweak(&display)
            let map = try XCTUnwrap(make(passRoute, now: "08:15:45", display: display))
            XCTAssertNil(map.train)
            XCTAssertEqual(map.line.count, 4)
        }
    }

    func testBeforeBoardingPlacesTheTrainAtBoardingOnlyWhenItIsOnItsWay() throws {
        let route = [stop("X", 50, -2, dep: "07:50:00", arrived: true), stop("A", 51, -1, arr: "08:00:00", dep: "08:01:00"),
                     stop("B", 51, 0, arr: "08:10:00", dep: "08:11:00"), stop("D", 52, 1, arr: "08:30:00")]
        let onItsWay = try XCTUnwrap(make(route, now: "07:55:00", from: "A", to: "D"))
        XCTAssertEqual(onItsWay.train, c(51, -1))
        var notYet = route; notYet[0] = stop("X", 50, -2, dep: "07:50:00")
        XCTAssertNil(try XCTUnwrap(make(notYet, now: "07:55:00", from: "A", to: "D")).train)
    }

    func testArrivedPlacesTheTrainAtTheDestination() throws {
        var stops = passRoute; stops[3] = stop("D", 52, 1, arr: "08:30:00", arrived: true)
        XCTAssertEqual(try XCTUnwrap(make(stops, now: "08:31:00")).train, c(52, 1))
    }

    func testAtStopPlacesTheTrainAtThatStop() throws {
        XCTAssertEqual(try XCTUnwrap(make(passRoute, now: "08:10:30")).train, c(51, 0))
    }

    func testRepeatedStationIdOnALoopKeepsBothStopsByRowIndex() throws {
        let loop = [stop("A", 51, -1, dep: "08:00:00"), stop("B", 51, 0, arr: "08:10:00", dep: "08:11:00"),
                    stop("C", 52, 0, arr: "08:20:00", dep: "08:21:00"), stop("B", 51, 0, arr: "08:30:00", dep: "08:31:00"),
                    stop("D", 52, 1, arr: "08:40:00")]
        let map = try XCTUnwrap(make(loop, now: "07:00:00"))
        XCTAssertEqual(map.stops.map(\.index), [0, 1, 2, 3, 4])
        XCTAssertEqual(map.stops.filter { $0.coordinate == c(51, 0) }.count, 2)
    }

    func testBoundsArePaddedTenPercent() throws {
        let b = try XCTUnwrap(make(passRoute, now: "08:15:45")?.bounds)
        XCTAssertEqual(b.southWest.latitude, 50.9, accuracy: 1e-9); XCTAssertEqual(b.northEast.latitude, 52.1, accuracy: 1e-9)
        XCTAssertEqual(b.southWest.longitude, -1.2, accuracy: 1e-9); XCTAssertEqual(b.northEast.longitude, 1.2, accuracy: 1e-9)
    }

    func testBoundsHaveAMinimumSpanForTwoNearlyIdenticalPoints() throws {
        let stops = [stop("A", 51.0, 0.0, dep: "08:00:00"), stop("D", 51.0001, 0.0001, arr: "08:10:00")]
        let b = try XCTUnwrap(make(stops, now: "07:59:00")?.bounds)
        XCTAssertGreaterThanOrEqual(b.northEast.latitude - b.southWest.latitude, 0.005)
        XCTAssertGreaterThanOrEqual(b.northEast.longitude - b.southWest.longitude, 0.005)
    }

    func testBoundsAreNilWithFewerThanTwoCoordinates() throws {
        let stops = [stop("A", 51, -1, dep: "08:00:00"), stop("B", 0, 0, arr: "08:10:00", dep: "08:11:00"), stop("D", 0, 0, arr: "08:30:00")]
        let map = try XCTUnwrap(make(stops, now: "07:59:00"))
        XCTAssertEqual(map.line, [c(51, -1)])
        XCTAssertNil(map.bounds)
    }

    func testAtStopOrArrivedOnAStationWithoutACoordinateGivesNoTrain() throws {
        var stops = passRoute
        stops[1] = stop("B", 0, 0, arr: "08:10:00", dep: "08:11:00", arrived: true)
        XCTAssertNil(try XCTUnwrap(make(stops, now: "08:10:30")).train)             // atStop B
        stops = passRoute; stops[3] = stop("D", 0, 0, arr: "08:30:00", arrived: true)
        XCTAssertNil(try XCTUnwrap(make(stops, now: "08:31:00")).train)             // arrived at D
    }

    private func at(_ iso: String) -> Date { ISO8601DateFormatter().date(from: iso)! }
    private func dated(_ id: String, _ lat: Double, _ lon: Double, arr: String? = nil, dep: String? = nil, arrived: Bool = false) -> Stop {
        Stop(station: Station(id: id, name: id, latitude: lat, longitude: lon), scheduledArrival: arr.map(at), scheduledDeparture: dep.map(at),
             estimatedArrival: nil, estimatedDeparture: nil, displayAs: .call, hasArrived: arrived)
    }

    func testARouteAcrossMidnightPlacesTheTrainByElapsedTime() throws {
        // B leaves 23:55, D arrives 00:20 next day; at 00:07:30 the train is exactly halfway: longitude 0.5.
        let stops = [dated("A", 51, -1, dep: "2026-09-13T23:50:00Z"),
                     dated("B", 51, 0, arr: "2026-09-13T23:54:00Z", dep: "2026-09-13T23:55:00Z", arrived: true),
                     dated("D", 51, 1, arr: "2026-09-14T00:20:00Z")]
        let train = try XCTUnwrap(RouteMapModel.make(stops: stops, from: "A", to: "D", now: at("2026-09-14T00:07:30Z"), display: TrackingDisplay())?.train)
        XCTAssertEqual(train.latitude, 51, accuracy: 0.001); XCTAssertEqual(train.longitude, 0.5, accuracy: 0.001)
    }

    func testARouteAcrossTheAutumnClockChangeUsesRealInstants() throws {
        // UK clocks go back at 01:00 UTC on 2026-10-25. B leaves 00:50Z, D arrives 01:30Z; at 01:10Z the train is halfway.
        let stops = [dated("A", 51, -1, dep: "2026-10-25T00:40:00Z"),
                     dated("B", 51, 0, arr: "2026-10-25T00:49:00Z", dep: "2026-10-25T00:50:00Z", arrived: true),
                     dated("D", 51, 1, arr: "2026-10-25T01:30:00Z")]
        let train = try XCTUnwrap(RouteMapModel.make(stops: stops, from: "A", to: "D", now: at("2026-10-25T01:10:00Z"), display: TrackingDisplay())?.train)
        XCTAssertEqual(train.longitude, 0.5, accuracy: 0.001)
    }

    func testTwoStationsAtTheSameCoordinateGiveTheMinimumSpan() throws {
        let stops = [stop("A", 51, 0, dep: "08:00:00"), stop("D", 51, 0, arr: "08:10:00")]
        let b = try XCTUnwrap(make(stops, now: "07:59:00")?.bounds)
        XCTAssertGreaterThanOrEqual(b.northEast.latitude - b.southWest.latitude, 0.005)
        XCTAssertGreaterThanOrEqual(b.northEast.longitude - b.southWest.longitude, 0.005)
    }

    func testNilWhenTheTimelineCannotBeMade() {
        XCTAssertNil(make(passRoute, now: "08:15:45", from: "D", to: "A"))
    }
}
