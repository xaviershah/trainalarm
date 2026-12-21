import XCTest
@testable import TrainAlarm

final class LondonTimeTests: XCTestCase {
    private func utc(_ iso: String) -> Date { PlanFixtures.date(iso) }

    func testWinterIsTheSameWallClock() {
        XCTAssertEqual(LondonTime.date(year: 2026, month: 12, day: 23, hour: 8, minute: 30), utc("2026-12-23T08:30:00Z"))
    }
    func testSummerSubtractsTheBstHour() {
        XCTAssertEqual(LondonTime.date(year: 2026, month: 7, day: 1, hour: 8, minute: 30), utc("2026-07-01T07:30:00Z"))
    }
    func testTheSpringForwardGapMovesForward() {
        // 01:30 on 28 March 2027 does not exist; London skips from 01:00 GMT to 02:00 BST, so it becomes 02:30 BST = 01:30Z.
        XCTAssertEqual(LondonTime.date(year: 2027, month: 3, day: 28, hour: 1, minute: 30), utc("2027-03-28T01:30:00Z"))
    }
    func testTheAutumnOverlapTakesTheFirstOccurrence() {
        // 01:30 on 25 October 2026 happens twice; the first is BST = 00:30Z.
        XCTAssertEqual(LondonTime.date(year: 2026, month: 10, day: 25, hour: 1, minute: 30), utc("2026-10-25T00:30:00Z"))
    }
    func testSameDayUsesTheLondonCalendar() {
        XCTAssertTrue(LondonTime.sameDay(utc("2026-06-23T23:30:00Z"), utc("2026-06-24T10:00:00Z")))     // both the 24th in London
        XCTAssertFalse(LondonTime.sameDay(utc("2026-06-23T22:30:00Z"), utc("2026-06-24T10:00:00Z")))
    }
}
