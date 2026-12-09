import XCTest
@testable import TrainAlarm

final class RouteTimelineTextTests: XCTestCase {
    private func t(_ hhmmss: String) -> Date { ServiceBuilder.time(hhmmss) }

    private func s(_ id: String, arr: String? = nil, dep: String? = nil, estArr: String? = nil, estDep: String? = nil,
                   arrived: Bool = false, arrCancelled: Bool = false, depCancelled: Bool = false) -> Stop {
        ServiceBuilder.stop(id, scheduledArrival: arr, estimatedArrival: estArr, isArrivalCancelled: arrCancelled,
                            isDepartureCancelled: depCancelled, hasArrived: arrived, scheduledDeparture: dep, estimatedDeparture: estDep)
    }

    /// A -> B -> C -> D, 10 minutes apart from 10:00Z (11:00 London).
    private func stops(arrived: [String] = [], estC: String? = nil) -> [Stop] {
        [s("A", dep: "10:00:00", arrived: arrived.contains("A")),
         s("B", arr: "10:10:00", dep: "10:11:00", arrived: arrived.contains("B")),
         s("C", arr: "10:20:00", dep: "10:21:00", estArr: estC, arrived: arrived.contains("C")),
         s("D", arr: "10:30:00", arrived: arrived.contains("D"))]
    }

    private func timeline(_ stops: [Stop], now: String) throws -> RouteTimeline {
        try XCTUnwrap(RouteTimeline.make(stops: stops, from: "A", to: "D", now: t(now)))
    }

    func testHeaderCountsRowsNotPassedAndNamesTheNext() throws {
        let tl = try timeline(stops(arrived: ["A", "B"]), now: "10:15:00")
        XCTAssertEqual(RouteTimelineText.header(tl), "2 stops left. Next: C")
    }

    func testHeaderSingularAndNoStopsLeft() throws {
        XCTAssertEqual(RouteTimelineText.header(try timeline(stops(arrived: ["A", "B", "C"]), now: "10:25:00")), "1 stop left. Next: D")
        XCTAssertEqual(RouteTimelineText.header(try timeline(stops(arrived: ["A", "B", "C", "D"]), now: "10:40:00")), "No stops left")
    }

    func testHeaderNamesTheStopTheTrainIsAt() throws {
        let tl = try timeline(stops(arrived: ["A", "B"]), now: "10:10:30")
        XCTAssertEqual(RouteTimelineText.header(tl), "3 stops left. Next: B")
    }

    func testHeaderCopesWithANextRowWithNoTimes() throws {
        let list = [s("A", dep: "10:00:00"), s("B"), s("C", arr: "10:20:00")]
        let tl = try XCTUnwrap(RouteTimeline.make(stops: list, from: "A", to: "C", now: t("10:05:00")))
        XCTAssertEqual(tl.rows[1].state, .next)
        XCTAssertNil(tl.rows[1].time)
        XCTAssertEqual(RouteTimelineText.header(tl), "2 stops left. Next: B")
        XCTAssertEqual(RouteTimelineText.rowLabel(tl.rows[1], eta: nil), "B, next stop")
    }

    func testRowLabelsCoverTheStates() throws {
        let tl = try timeline(stops(arrived: ["A", "B"], estC: "10:23:00"), now: "10:15:00")
        XCTAssertEqual(RouteTimelineText.rowLabel(tl.rows[0], eta: nil), "A, 11:00, passed")
        XCTAssertEqual(RouteTimelineText.rowLabel(tl.rows[2], eta: nil), "C, expected 11:23, 3 minutes late, next stop")
        XCTAssertEqual(RouteTimelineText.rowLabel(tl.rows[3], eta: nil), "D, expected 11:30, destination")
    }

    func testRowLabelSaysEarlyAndOneMinute() throws {
        let early = [s("A", dep: "10:00:00"), s("B", arr: "10:10:00", estArr: "10:09:00"), s("C", arr: "10:20:00", estArr: "10:21:00")]
        let tl = try XCTUnwrap(RouteTimeline.make(stops: early, from: "A", to: "C", now: t("10:01:00")))
        XCTAssertEqual(RouteTimelineText.rowLabel(tl.rows[1], eta: nil), "B, expected 11:09, 1 minute early, next stop")
        XCTAssertEqual(RouteTimelineText.rowLabel(tl.rows[2], eta: nil), "C, expected 11:21, 1 minute late, destination")
    }

    func testCancelledRowLabel() throws {
        var list = stops()
        list[2] = s("C", arr: "10:20:00", dep: "10:21:00", arrCancelled: true, depCancelled: true)
        let tl = try timeline(list, now: "10:01:00")
        XCTAssertEqual(RouteTimelineText.rowLabel(tl.rows[2], eta: nil), "C, cancelled")
    }

    func testAtStopRowLabel() throws {
        let tl = try timeline(stops(arrived: ["A", "B"]), now: "10:10:30")
        XCTAssertEqual(RouteTimelineText.rowLabel(tl.rows[1], eta: nil), "B, 11:10, train is here")
    }

    func testTimesAreShownInLondonTime() throws {
        let tl = try timeline(stops(), now: "09:00:00")
        XCTAssertEqual(RouteTimelineText.timeText(tl.rows[1], eta: nil), "11:10") // 10:10Z is 11:10 BST
        XCTAssertEqual(RouteTimelineText.timeText(tl.rows[1], eta: nil), TimeText.clock(t("10:10:00")).plain)
    }

    func testDestinationShowsTheEtaWhenItDiffersFromThePolledTime() throws {
        let tl = try timeline(stops(), now: "10:01:00")
        let eta = t("10:34:00")
        let shown = RouteTimelineText.display(tl.rows[3], eta: eta)
        XCTAssertEqual(shown.time, eta)
        XCTAssertEqual(shown.delayMinutes, 4)
        XCTAssertEqual(RouteTimelineText.rowLabel(tl.rows[3], eta: eta), "D, expected 11:34, 4 minutes late, destination")
        // Same time as polled, or a non-destination row: unchanged.
        XCTAssertEqual(RouteTimelineText.display(tl.rows[3], eta: t("10:30:00")).time, t("10:30:00"))
        XCTAssertEqual(RouteTimelineText.display(tl.rows[2], eta: eta).time, t("10:20:00"))
        XCTAssertEqual(RouteTimelineText.display(tl.rows[3], eta: nil).time, t("10:30:00"))
    }

    func testPositionLabels() throws {
        XCTAssertEqual(RouteTimelineText.positionLabel(try timeline(stops(), now: "09:50:00")), "Not left yet")
        XCTAssertEqual(RouteTimelineText.positionLabel(try timeline(stops(arrived: ["A", "B"]), now: "10:15:00")),
                       "Train is between B and C (estimated)")
        XCTAssertEqual(RouteTimelineText.positionLabel(try timeline(stops(arrived: ["A", "B"]), now: "10:10:30")), "At B (estimated)")
        XCTAssertNil(RouteTimelineText.positionLabel(try timeline(stops(arrived: ["A", "B", "C", "D"]), now: "10:40:00")))
    }

    func testOnItsWayToTheBoardingStation() throws {
        let list = [s("X", dep: "09:40:00", arrived: true), s("A", arr: "10:00:00", dep: "10:01:00"), s("D", arr: "10:30:00")]
        let tl = try XCTUnwrap(RouteTimeline.make(stops: list, from: "A", to: "D", now: t("09:50:00")))
        XCTAssertEqual(RouteTimelineText.positionLabel(tl), "Train is on its way to A")
    }

    func testNoticeAndTimesAsOf() {
        var d = TrackingDisplay()
        XCTAssertNil(RouteTimelineText.notice(d))
        d.feedLost = true
        d.lastGoodAt = t("10:12:00")
        XCTAssertEqual(RouteTimelineText.notice(d), "Times as of 11:12")
        d.lastGoodAt = nil
        XCTAssertEqual(RouteTimelineText.notice(d), "Times as of the last update")
        d.feedLost = false
        d.destinationDropped = true
        XCTAssertEqual(RouteTimelineText.notice(d), "Times as of the last update")
        d.cancelled = true
        XCTAssertEqual(RouteTimelineText.notice(d), "Train cancelled")
    }

    func testRouteChangedText() {
        XCTAssertEqual(RouteTimelineText.routeChanged, "Route changed")
    }

    func testCollapseLineLabels() {
        XCTAssertEqual(RouteTimelineText.collapseLabel(.passed(count: 1)), "1 stop passed")
        XCTAssertEqual(RouteTimelineText.collapseLabel(.passed(count: 3)), "3 stops passed")
        XCTAssertEqual(RouteTimelineText.collapseLabel(.more(count: 1)), "1 more stop")
        XCTAssertEqual(RouteTimelineText.collapseLabel(.more(count: 4)), "4 more stops")
    }
}
