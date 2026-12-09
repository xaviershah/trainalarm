import XCTest
@testable import TrainAlarm

final class PollCadenceTests: XCTestCase {
    private let now = Date(timeIntervalSince1970: 1_000_000)
    private func interval(minutesToFire m: Double?) -> TimeInterval {
        PollCadence.interval(base: 60, fireAt: m.map { now.addingTimeInterval($0 * 60) }, now: now)
    }

    func testMoreThanAnHourGivesTheSlowestCadence() {
        XCTAssertEqual(interval(minutesToFire: 60.01), 180)
        XCTAssertEqual(interval(minutesToFire: 300), 180)
    }

    func testTwentyToSixtyMinutesInclusiveGivesNinetySeconds() {
        XCTAssertEqual(interval(minutesToFire: 60), 90)
        XCTAssertEqual(interval(minutesToFire: 40), 90)
        XCTAssertEqual(interval(minutesToFire: 20), 90)
    }

    func testUnderTwentyMinutesGivesTheBase() {
        XCTAssertEqual(interval(minutesToFire: 19.99), 60)
        XCTAssertEqual(interval(minutesToFire: 1), 60)
    }

    func testNilOrPastGivesTheBase() {
        XCTAssertEqual(interval(minutesToFire: nil), 60)
        XCTAssertEqual(interval(minutesToFire: 0), 60)
        XCTAssertEqual(interval(minutesToFire: -30), 60)
    }

    func testBackoffStartsAtTheIntervalDoublesAndCapsAtSixHundred() {
        let waits = (1...6).map { PollCadence.rateLimitedWait(interval: 90, consecutive: $0, retryAfter: nil) }
        XCTAssertEqual(waits, [90, 180, 360, 600, 600, 600])
    }

    func testRetryAfterWinsWhenLongerAndIsHonouredUpTo900() {
        XCTAssertEqual(PollCadence.rateLimitedWait(interval: 60, consecutive: 1, retryAfter: 120), 120)
        XCTAssertEqual(PollCadence.rateLimitedWait(interval: 60, consecutive: 1, retryAfter: 900), 900)
        XCTAssertEqual(PollCadence.rateLimitedWait(interval: 60, consecutive: 3, retryAfter: 30), 240)
    }
}
