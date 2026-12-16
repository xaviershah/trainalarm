import XCTest
@testable import TrainAlarm

final class MapUpdatePolicyTests: XCTestCase {
    private let a = Coordinate(latitude: 51.5, longitude: -0.1)
    private let b = Coordinate(latitude: 52.0, longitude: -0.2)
    private let c = Coordinate(latitude: 52.5, longitude: -0.3)
    private let t0 = Date(timeIntervalSince1970: 1_000_000)

    private func map(stopState: RouteTimeline.RowState = .next, bounds: CoordinateBounds? = nil) -> RouteMap {
        RouteMap(line: [a, b], stops: [MapStop(index: 0, coordinate: a, state: stopState, isDestination: false)], train: nil, bounds: bounds)
    }

    func testRouteReplacedFirstTimeButNotWhenIdentical() {
        var p = MapUpdatePolicy()
        XCTAssertTrue(p.shouldReplaceRoute(map()))
        XCTAssertFalse(p.shouldReplaceRoute(map()))
    }

    func testRouteReplacedWhenAStopStateChanges() {
        var p = MapUpdatePolicy()
        _ = p.shouldReplaceRoute(map(stopState: .next))
        XCTAssertTrue(p.shouldReplaceRoute(map(stopState: .passed)))
    }

    func testRouteReplacedAgainAfterReset() {
        var p = MapUpdatePolicy()
        _ = p.shouldReplaceRoute(map())
        p.reset()
        XCTAssertTrue(p.shouldReplaceRoute(map()))
    }

    func testTrainMovesFirstThenThrottlesToFiveSeconds() {
        var p = MapUpdatePolicy()
        XCTAssertTrue(p.shouldMoveTrain(a, at: t0))
        XCTAssertFalse(p.shouldMoveTrain(b, at: t0.addingTimeInterval(3)))
        XCTAssertTrue(p.shouldMoveTrain(b, at: t0.addingTimeInterval(5)))
    }

    func testTrainDoesNotMoveOnAnUnchangedCoordinate() {
        var p = MapUpdatePolicy()
        _ = p.shouldMoveTrain(a, at: t0)
        XCTAssertFalse(p.shouldMoveTrain(a, at: t0.addingTimeInterval(60)))
    }

    func testTrainRemovalAndReturnAreNotThrottled() {
        var p = MapUpdatePolicy()
        _ = p.shouldMoveTrain(a, at: t0)
        XCTAssertTrue(p.shouldMoveTrain(nil, at: t0.addingTimeInterval(1)))
        XCTAssertFalse(p.shouldMoveTrain(nil, at: t0.addingTimeInterval(2)))
        XCTAssertTrue(p.shouldMoveTrain(c, at: t0.addingTimeInterval(3)))
    }

    func testRefitOnlyForNewBounds() {
        var p = MapUpdatePolicy()
        let one = CoordinateBounds(southWest: a, northEast: b)
        let two = CoordinateBounds(southWest: a, northEast: c)
        XCTAssertTrue(p.shouldRefit(one))
        XCTAssertFalse(p.shouldRefit(one))
        XCTAssertTrue(p.shouldRefit(two))
    }

    func testNilBoundsNeverRefit() {
        var p = MapUpdatePolicy()
        XCTAssertFalse(p.shouldRefit(nil))
    }

    func testResetReenablesTrainAndRefitToo() {
        var p = MapUpdatePolicy()
        let bounds = CoordinateBounds(southWest: a, northEast: b)
        _ = p.shouldReplaceRoute(map()); _ = p.shouldMoveTrain(a, at: t0); _ = p.shouldRefit(bounds)
        p.reset()
        XCTAssertTrue(p.shouldReplaceRoute(map()))
        XCTAssertTrue(p.shouldMoveTrain(a, at: t0.addingTimeInterval(1)))
        XCTAssertTrue(p.shouldRefit(bounds))
    }

    func testResetSourcesRedrawsButKeepsTheCamera() {
        var p = MapUpdatePolicy()
        let bounds = CoordinateBounds(southWest: a, northEast: b)
        _ = p.shouldReplaceRoute(map()); _ = p.shouldMoveTrain(a, at: t0); _ = p.shouldRefit(bounds)
        p.resetSources()   // a theme change reloads the style
        XCTAssertTrue(p.shouldReplaceRoute(map()))
        XCTAssertTrue(p.shouldMoveTrain(a, at: t0.addingTimeInterval(1)))
        XCTAssertFalse(p.shouldRefit(bounds), "a theme change must not discard the user's pan or zoom")
        XCTAssertTrue(p.shouldRefit(CoordinateBounds(southWest: a, northEast: c)), "a changed route still refits")
    }
}

final class MapGraceTests: XCTestCase {
    private let a = Coordinate(latitude: 51.5, longitude: -0.1)
    private let b = Coordinate(latitude: 52.0, longitude: -0.2)
    private let t0 = Date(timeIntervalSince1970: 1_000_000)
    private var good: RouteMap { RouteMap(line: [a, b], stops: [], train: nil, bounds: CoordinateBounds(southWest: a, northEast: b)) }
    private var unmappable: RouteMap { RouteMap(line: [a], stops: [], train: nil, bounds: nil) }

    func testCurrentRouteWinsWhenItCanBeDrawn() {
        XCTAssertEqual(MapGrace.shown(current: good, lastGood: nil, lastGoodAt: nil, now: t0), good)
    }

    func testLastGoodRouteIsKeptForThreeSecondsOfGap() {
        XCTAssertEqual(MapGrace.shown(current: nil, lastGood: good, lastGoodAt: t0, now: t0.addingTimeInterval(3)), good)
        XCTAssertEqual(MapGrace.shown(current: unmappable, lastGood: good, lastGoodAt: t0, now: t0.addingTimeInterval(1)), good)
    }

    func testMapHidesAfterTheGraceOrWhenThereWasNeverARoute() {
        XCTAssertNil(MapGrace.shown(current: nil, lastGood: good, lastGoodAt: t0, now: t0.addingTimeInterval(3.5)))
        XCTAssertNil(MapGrace.shown(current: nil, lastGood: nil, lastGoodAt: nil, now: t0))
    }
}
