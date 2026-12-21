import XCTest
@testable import TrainAlarm

final class PlanTextTests: XCTestCase {
    func testLabels() {
        XCTAssertEqual([0, 1, 2].map(PlanText.changesLabel), ["Direct", "1 change", "2 changes"])
        XCTAssertEqual([25, 60, 231, 0].map(PlanText.durationLabel), ["25 min", "1 h", "3 h 51 min", "0 min"])
        XCTAssertEqual(PlanText.operatorsLabel([]), "")
        XCTAssertEqual(PlanText.operatorsLabel(["GWR", "Elizabeth line"]), "GWR, Elizabeth line")
        XCTAssertEqual(PlanText.operatorsLabel(["GWR", "GWR", "LNER"]), "GWR, LNER")          // repeats are shown once
        XCTAssertEqual(PlanText.trackButtonLabel(from: "Reading", to: "Paddington"), "Track Reading to Paddington")
    }
    func testChangeRows() {
        XCTAssertEqual(PlanText.changeRowLabel(ChangeLeg(from: "PAD", to: "PAD", minutes: 5, kind: .sameStation), fromName: "Paddington", toName: "Paddington"), "5 min to change at Paddington")
        XCTAssertEqual(PlanText.changeRowLabel(ChangeLeg(from: "PAD", to: "KGX", minutes: 33, kind: .tube), fromName: "Paddington", toName: "King's Cross"), "33 min change: Underground to King's Cross")
        XCTAssertEqual(PlanText.changeRowLabel(ChangeLeg(from: "A", to: "B", minutes: 10, kind: .walk), fromName: "A", toName: "B"), "10 min change: walk to B")
    }
    func testWhenLabelsAreInLondonTimeWithUsMonthNames() {
        XCTAssertEqual(PlanText.whenLabel(.now), "Leave now")
        XCTAssertEqual(PlanText.whenLabel(.departAt(PlanFixtures.date("2026-07-01T07:00:00Z"))), "Leave Wed 1 Jul 08:00")       // 08:00 BST
        XCTAssertEqual(PlanText.whenLabel(.arriveBy(PlanFixtures.date("2026-12-23T08:00:00Z"))), "Arrive by Wed 23 Dec 08:00")
        XCTAssertEqual(PlanText.whenLabel(.departAt(PlanFixtures.date("2026-09-02T07:00:00Z"))), "Leave Wed 2 Sep 08:00")        // not "Sept"
    }
    func testMessages() {
        XCTAssertEqual(PlanText.emptyMessage(horizonExceeded: false), "No trains found for this search. Try another time or station.")
        XCTAssertEqual(PlanText.emptyMessage(horizonExceeded: true), "Timetables usually reach about five months ahead. Try an earlier date.")
        XCTAssertEqual(PlanText.legNotToday, "Only trains running today can be tracked.")
        XCTAssertEqual(PlanText.legNotFound, "Could not find this train in live data. Try the live departures.")
        XCTAssertEqual(PlanText.legRateLimited, "Too many requests. Try again in a minute.")
        XCTAssertEqual(PlanText.liveInstead, "Show live departures instead")
        let dep = PlanFixtures.date("2026-12-23T08:34:00Z")
        XCTAssertEqual(PlanText.nextTrain(to: "Paddington", at: dep, platform: "3"), "Next train to Paddington at 08:34, platform 3")
        XCTAssertEqual(PlanText.nextTrain(to: "Paddington", at: dep, platform: nil), "Next train to Paddington at 08:34")
    }
    func testHorizonIsDetectedFromTheQueryDate() {
        let now = PlanFixtures.date("2026-12-21T12:00:00Z")
        XCTAssertFalse(PlanText.exceedsHorizon(.departAt(now.addingTimeInterval(139 * 86_400)), now: now))
        XCTAssertTrue(PlanText.exceedsHorizon(.departAt(now.addingTimeInterval(141 * 86_400)), now: now))
        XCTAssertFalse(PlanText.exceedsHorizon(.now, now: now))
    }
    func testJourneySummaryIsSpokenInLondonTime() {
        let dep = PlanFixtures.date("2026-07-01T07:02:00Z")      // 08:02 BST
        XCTAssertEqual(PlanText.journeySummary(PlanFixtures.direct("RDG", "PAD", dep: dep, minutes: 25, id: "x")), "Departs 08:02, arrives 08:27, 25 minutes, direct, GWR")
        XCTAssertEqual(PlanText.journeySummary(PlanFixtures.withChange(dep: dep, id: "y")), "Departs 08:02, arrives 09:55, 113 minutes, 1 change, GWR, Elizabeth line")
    }

    func testScreenWording() {
        let leg = TrainLeg(from: "RDG", to: "PAD", departure: PlanFixtures.date("2026-12-23T08:00:00Z"), arrival: PlanFixtures.date("2026-12-23T08:25:00Z"),
                           operatorName: "GWR", headsign: "Paddington", tripId: "t")
        let journey = PlanFixtures.journey(.train(leg))
        XCTAssertEqual(PlanText.scheduledTimes, "Scheduled times")
        XCTAssertEqual(PlanText.scheduledTimesSummary(journey), "Scheduled times. Departs 08:00, arrives 08:25, 25 minutes, direct, GWR")
        XCTAssertEqual(PlanText.retryIn(seconds: 13), "Try again in 13 s.")
        XCTAssertEqual(PlanText.notTodayCaption(day: "Wed 23 Dec"), "Wed 23 Dec. Only trains running today can be tracked.")
        XCTAssertEqual(PlanText.legOperatorLine(operatorName: "GWR", headsign: "Paddington"), "GWR. Towards Paddington")
        XCTAssertEqual(PlanText.legOperatorLine(operatorName: "GWR", headsign: ""), "GWR")
        XCTAssertEqual(PlanText.findingTrain, "Finding the train...")
        XCTAssertEqual([PlanText.whereTo, PlanText.nextTrainTitle, PlanText.noJourneysTitle, PlanText.couldNotPlanTitle, PlanText.couldNotTrackTitle],
                       ["Where to?", "Next train", "No journeys", "Could not plan", "Could not track"])
        XCTAssertEqual(PlanText.plannerBusyTitle, "The planner is busy")
        XCTAssertEqual(PlanText.plannerBusyDetail, "Wait a moment, then try again.")
        XCTAssertEqual(PlanText.nearestDenied, "Location is off. Search for your station instead.")
        XCTAssertEqual(PlanText.nearestNoFix, "Could not find you yet. Search for your station instead.")
    }

    func testRowsAndAccessibilityLabels() {
        let leg = TrainLeg(from: "RDG", to: "PAD", departure: PlanFixtures.date("2026-12-23T08:00:00Z"), arrival: PlanFixtures.date("2026-12-23T08:25:00Z"),
                           operatorName: "GWR", headsign: "Paddington", tripId: "t")
        let journey = PlanFixtures.journey(.train(leg))
        let sameDay = PlanFixtures.date("2026-12-23T06:00:00Z"), otherDay = PlanFixtures.date("2026-12-21T06:00:00Z")
        XCTAssertEqual(PlanText.dayAndClock(leg.departure, now: sameDay), "08:00")
        XCTAssertEqual(PlanText.dayAndClock(leg.departure, now: otherDay), "Wed 23 Dec 08:00")
        XCTAssertEqual(PlanText.savedRowDetail(journey, now: otherDay), "Wed 23 Dec 08:00 to 08:25, Direct")
        XCTAssertEqual(PlanText.pairTitle(from: "Reading", to: "Paddington"), "Reading to Paddington")
        XCTAssertEqual(PlanText.pastDayLabel(leg.departure, now: sameDay), "Today")
        XCTAssertEqual(PlanText.pastDayLabel(leg.departure, now: otherDay), "Wed 23 Dec")
        XCTAssertEqual(PlanText.a11yStation("From", nil), "From: not chosen")
        XCTAssertEqual(PlanText.a11yWhen(.now), "When: Leave now")
        XCTAssertEqual(PlanText.a11yTrackNext(to: "Paddington"), "Track next train to Paddington")
        XCTAssertEqual(PlanText.a11ySavedRow(from: "A", to: "B", departs: "08:00"), "Saved: A to B, departs 08:00")
        XCTAssertEqual(PlanText.a11yRemoveSaved(to: "B"), "Remove saved journey to B")
        XCTAssertEqual(PlanText.a11ySearchPair(from: "A", to: "B"), "Search A to B")
        XCTAssertEqual(PlanText.a11yAgain(from: "A", to: "B"), "Plan A to B again")
    }
}
