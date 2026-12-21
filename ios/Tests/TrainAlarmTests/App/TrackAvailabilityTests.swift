import XCTest
@testable import TrainAlarm

final class TrackAvailabilityTests: XCTestCase {
    private func leg(_ time: String) -> TrainLeg {
        TrainLeg(from: "WAT", to: "WOK", departure: ServiceBuilder.time(time), arrival: ServiceBuilder.time(time).addingTimeInterval(1_200),
                 operatorName: "SWR", headsign: "Woking", tripId: "t")
    }
    private let now = ServiceBuilder.time("07:30:00")

    func testReadyOnTheDayOfTravel() {
        let a = TrackAvailability.of(leg("08:00:00"), now: now, blockedUntil: nil, canTrack: true)
        XCTAssertEqual(a, .ready); XCTAssertTrue(a.isEnabled); XCTAssertNil(a.caption)
    }

    func testAnotherDayIsDisabledAndShowsTheDay() {
        let a = TrackAvailability.of(leg("08:00:00"), now: now.addingTimeInterval(-3 * 86_400), blockedUntil: nil, canTrack: true)
        guard case .notToday(let day) = a else { return XCTFail("expected notToday, got \(a)") }
        XCTAssertFalse(day.isEmpty); XCTAssertFalse(a.isEnabled)
        XCTAssertTrue(a.caption?.contains(PlanText.legNotToday) ?? false)
    }

    func testCoolingDownShowsTheRemainingSeconds() {
        let a = TrackAvailability.of(leg("08:00:00"), now: now, blockedUntil: now.addingTimeInterval(12.2), canTrack: false)
        XCTAssertEqual(a, .coolingDown(seconds: 13)); XCTAssertEqual(a.caption, "Try again in 13 s."); XCTAssertFalse(a.isEnabled)
    }

    func testAPastCooldownOrABusyMatcher() {
        XCTAssertEqual(TrackAvailability.of(leg("08:00:00"), now: now, blockedUntil: now.addingTimeInterval(-1), canTrack: true), .ready)
        let busy = TrackAvailability.of(leg("08:00:00"), now: now, blockedUntil: nil, canTrack: false)
        XCTAssertEqual(busy, .busy); XCTAssertFalse(busy.isEnabled); XCTAssertEqual(busy.caption, PlanText.findingTrain)
    }
}
