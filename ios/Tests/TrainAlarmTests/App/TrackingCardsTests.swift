import XCTest
@testable import TrainAlarm

final class TrackingCardsTests: XCTestCase {
    private func titles(_ d: TrackingDisplay) -> [String] { TrackingCards.make(display: d, destination: "Edinburgh").map(\.title) }

    func testNothingFlaggedShowsNoCards() {
        XCTAssertEqual(titles(TrackingDisplay()), [])
    }

    func testCardsAreOrderedMostUrgentFirst() {
        var d = TrackingDisplay()
        d.isEstimated = true
        d.feedLost = true
        d.destinationDropped = true
        d.cancelled = true
        d.alarmNotSet = true
        XCTAssertEqual(titles(d), ["Your alarm is NOT set", "Train cancelled", "Edinburgh is no longer on this route",
                                   "No live data", "Estimated arrival"])
    }

    func testRateLimitedReplacesTheNoLiveDataCard() {
        var d = TrackingDisplay()
        d.feedLost = true
        d.rateLimited = true
        XCTAssertEqual(titles(d), ["Train data is busy"])
    }

    func testNoLiveDataSaysWhenTheLastGoodUpdateWas() {
        var d = TrackingDisplay()
        d.feedLost = true
        d.lastGoodAt = ISO8601DateFormatter().date(from: "2026-09-13T08:00:00Z")
        let card = TrackingCards.make(display: d, destination: "Edinburgh")[0]
        XCTAssertEqual(card.detail, "Using the timetable and your GPS. Last good update 09:00.")
        XCTAssertEqual(card.tone, .plain)
    }

    func testEstimatedArrivalExplainsItsSource() {
        var d = TrackingDisplay()
        d.isEstimated = true
        d.estimateSource = .gpsPace
        XCTAssertEqual(TrackingCards.make(display: d, destination: "X")[0].detail, "Worked out from your speed and position.")
        d.estimateSource = .lastKnownTrajectory
        XCTAssertEqual(TrackingCards.make(display: d, destination: "X")[0].detail, "Worked out from the last live update.")
    }

    func testTonesMatchTheMockup() {
        var d = TrackingDisplay()
        d.cancelled = true
        XCTAssertEqual(TrackingCards.make(display: d, destination: "X")[0].tone, .warn)
        d = TrackingDisplay()
        d.alarmNotSet = true
        XCTAssertEqual(TrackingCards.make(display: d, destination: "X")[0].tone, .error)
        d = TrackingDisplay()
        d.isEstimated = true
        XCTAssertEqual(TrackingCards.make(display: d, destination: "X")[0].tone, .info)
    }

    func testLocationOffShowsAWarningThatThereIsNoGpsBackup() {
        var d = TrackingDisplay()
        d.locationOff = true
        let cards = TrackingCards.make(display: d, destination: "Edinburgh")
        XCTAssertEqual(cards.map(\.title), ["Location is off"])
        XCTAssertEqual(cards[0].detail, "There is no GPS backup if live data drops. Turn it on in Settings.")
        XCTAssertEqual(cards[0].tone, .warn)
    }

    func testLocationOffCardSitsBetweenTheRouteCardsAndTheLiveDataCards() {
        var d = TrackingDisplay()
        d.isEstimated = true
        d.feedLost = true
        d.locationOff = true
        d.destinationDropped = true
        d.cancelled = true
        d.alarmNotSet = true
        XCTAssertEqual(titles(d), ["Your alarm is NOT set", "Train cancelled", "Edinburgh is no longer on this route",
                                   "Location is off", "No live data", "Estimated arrival"])
    }

    func testNoLiveDataDoesNotPromiseGpsWhenLocationIsOff() {
        var d = TrackingDisplay()
        d.feedLost = true
        d.locationOff = true
        d.lastGoodAt = ISO8601DateFormatter().date(from: "2026-09-13T08:00:00Z")
        let card = TrackingCards.make(display: d, destination: "Edinburgh")[1]   // [0] is the Location is off card
        XCTAssertEqual(card.detail, "Using the timetable only. Last good update 09:00.")
    }

    func testFooterWithLocationAllowedDoesNotOverclaim() {
        XCTAssertEqual(TrackingCards.footer(locationOff: false),
                       "Your alarm is set either way. Live updates should continue if you leave the app.")
    }

    func testFooterWithLocationOffSaysUpdatesPause() {
        XCTAssertEqual(TrackingCards.footer(locationOff: true),
                       "Location is off, so live updates pause when you leave the app. Your alarm is still set.")
    }
}
