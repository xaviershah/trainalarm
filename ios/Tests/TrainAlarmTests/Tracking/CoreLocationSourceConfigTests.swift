import CoreLocation
import XCTest
@testable import TrainAlarm

/// Unit tests of the configuration seam only. They prove which calls we make, not how iOS behaves.
final class CoreLocationSourceConfigTests: XCTestCase {
    final class FakeSession: BackgroundActivitySession {
        private(set) var invalidated = 0
        func invalidate() { invalidated += 1 }
    }

    final class FakeManager: LocationManaging {
        weak var delegate: CLLocationManagerDelegate?
        var desiredAccuracy: CLLocationAccuracy = 0
        var allowsBackgroundLocationUpdates = false
        var pausesLocationUpdatesAutomatically = true
        var showsBackgroundLocationIndicator = false
        var authorizationStatus: CLAuthorizationStatus = .authorizedWhenInUse
        private(set) var updatesStarted = 0, updatesStopped = 0
        private(set) var significantStarted = 0, significantStopped = 0
        private(set) var sessions: [FakeSession] = []
        func startUpdatingLocation() { updatesStarted += 1 }
        func stopUpdatingLocation() { updatesStopped += 1 }
        func startMonitoringSignificantLocationChanges() { significantStarted += 1 }
        func stopMonitoringSignificantLocationChanges() { significantStopped += 1 }
        func makeBackgroundActivitySession() -> BackgroundActivitySession {
            let s = FakeSession(); sessions.append(s); return s
        }
    }

    func testJourneyTrackingSetsTheThreePropertiesAndHoldsOneSession() {
        let m = FakeManager()
        let source = CoreLocationSource(manager: m)
        source.startJourneyTracking()
        XCTAssertTrue(m.allowsBackgroundLocationUpdates)
        XCTAssertFalse(m.pausesLocationUpdatesAutomatically)
        XCTAssertTrue(m.showsBackgroundLocationIndicator)
        XCTAssertEqual(m.sessions.count, 1)
        XCTAssertEqual(m.updatesStarted, 1)
    }

    func testSignificantChangeStartsOnlyWithAlways() {
        let whenInUse = FakeManager()
        CoreLocationSource(manager: whenInUse).startJourneyTracking()
        XCTAssertEqual(whenInUse.significantStarted, 0)
        let always = FakeManager()
        always.authorizationStatus = .authorizedAlways
        CoreLocationSource(manager: always).startJourneyTracking()
        XCTAssertEqual(always.significantStarted, 1)
    }

    func testStartingTwiceKeepsOneLiveSession() {
        let m = FakeManager()
        let source = CoreLocationSource(manager: m)
        source.startJourneyTracking()
        source.startJourneyTracking()
        XCTAssertEqual(m.sessions.filter { $0.invalidated == 0 }.count, 1)
    }

    func testStopStopsEverythingAndInvalidatesTheSession() {
        let m = FakeManager()
        m.authorizationStatus = .authorizedAlways
        let source = CoreLocationSource(manager: m)
        source.startJourneyTracking()
        source.stop()
        XCTAssertEqual(m.updatesStopped, 1)
        XCTAssertEqual(m.significantStopped, 1)
        XCTAssertEqual(m.sessions[0].invalidated, 1)
        XCTAssertFalse(m.allowsBackgroundLocationUpdates)
        XCTAssertFalse(m.showsBackgroundLocationIndicator)
    }

    func testStopIsSafeTwiceAndWithoutAStart() {
        let m = FakeManager()
        let source = CoreLocationSource(manager: m)
        source.stop()
        source.startJourneyTracking()
        source.stop()
        source.stop()
        XCTAssertEqual(m.sessions[0].invalidated, 1, "invalidated once only")
    }

    func testPlainStartSetsNoBackgroundProperties() {
        let m = FakeManager()
        m.authorizationStatus = .authorizedAlways
        CoreLocationSource(manager: m).start()
        XCTAssertEqual(m.updatesStarted, 1)
        XCTAssertFalse(m.allowsBackgroundLocationUpdates)
        XCTAssertTrue(m.pausesLocationUpdatesAutomatically)
        XCTAssertFalse(m.showsBackgroundLocationIndicator)
        XCTAssertEqual(m.sessions.count, 0)
        XCTAssertEqual(m.significantStarted, 0)
    }
}
