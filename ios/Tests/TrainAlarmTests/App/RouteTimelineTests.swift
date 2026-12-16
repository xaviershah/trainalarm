import XCTest
@testable import TrainAlarm

final class RouteTimelineTests: XCTestCase {
    private typealias State = RouteTimeline.RowState

    private func t(_ hhmmss: String) -> Date { ServiceBuilder.time(hhmmss) }

    private func s(_ id: String, arr: String? = nil, dep: String? = nil, estArr: String? = nil, estDep: String? = nil,
                   arrived: Bool = false, arrCancelled: Bool = false, depCancelled: Bool = false,
                   display: StopDisplay? = nil) -> Stop {
        ServiceBuilder.stop(id, scheduledArrival: arr, estimatedArrival: estArr, isArrivalCancelled: arrCancelled,
                            isDepartureCancelled: depCancelled, displayAs: display, hasArrived: arrived,
                            scheduledDeparture: dep, estimatedDeparture: estDep)
    }

    private func make(_ stops: [Stop], from: String? = nil, to: String? = nil, now: String) -> RouteTimeline? {
        RouteTimeline.make(stops: stops, from: from ?? stops.first!.station.id, to: to ?? stops.last!.station.id, now: t(now))
    }

    private func timeline(_ stops: [Stop], from: String? = nil, to: String? = nil, now: String,
                          file: StaticString = #filePath, line: UInt = #line) throws -> RouteTimeline {
        try XCTUnwrap(make(stops, from: from, to: to, now: now), file: file, line: line)
    }

    private func states(_ tl: RouteTimeline) -> [State] { tl.rows.map(\.state) }
    private func ids(_ tl: RouteTimeline) -> [String] { tl.rows.map { $0.stop.station.id } }

    private func between(_ tl: RouteTimeline) -> (from: String, to: String, fraction: Double?)? {
        if case let .between(from, to, fraction) = tl.position { return (from.stop.station.id, to.stop.station.id, fraction) }
        return nil
    }

    private func atStopId(_ tl: RouteTimeline) -> String? {
        if case let .atStop(row) = tl.position { return row.stop.station.id }
        return nil
    }

    /// AAA -> BBB -> CCC -> DDD, on time, nobody has arrived anywhere.
    private var plain: [Stop] {
        [s("AAA", dep: "08:00:00"), s("BBB", arr: "08:10:00", dep: "08:11:00"),
         s("CCC", arr: "08:20:00", dep: "08:21:00"), s("DDD", arr: "08:30:00")]
    }

    // MARK: normal, delays, times

    func testNormalJourneyUnderway() throws {
        let tl = try timeline(plain, now: "08:05:00")
        XCTAssertEqual(ids(tl), ["AAA", "BBB", "CCC", "DDD"])
        XCTAssertEqual(states(tl), [.passed, .next, .upcoming, .upcoming])
        XCTAssertEqual(tl.rows.map(\.isDestination), [false, false, false, true])
        XCTAssertEqual(tl.rows.map(\.isCancelled), [false, false, false, false])
        XCTAssertEqual(tl.rows[0].time, t("08:00:00"), "boarding row shows its departure")
        XCTAssertEqual(tl.rows[1].time, t("08:10:00"), "other rows show their arrival")
        XCTAssertEqual(tl.rows.map(\.delayMinutes), [0, 0, 0, 0] as [Int?])
        let b = try XCTUnwrap(between(tl))
        XCTAssertEqual(b.from, "AAA")
        XCTAssertEqual(b.to, "BBB")
        XCTAssertEqual(try XCTUnwrap(b.fraction), 0.5, accuracy: 0.0001)
    }

    func testDelayedAndEarlyStopsReportRoundedMinutes() throws {
        let stops = [s("AAA", dep: "08:00:00", estDep: "08:00:00"), s("BBB", arr: "08:10:00", dep: "08:11:00", estArr: "08:14:00", estDep: "08:15:00"),
                     s("CCC", arr: "08:20:00", estArr: "08:18:00"), s("DDD", arr: "08:30:00", estArr: "08:30:20")]
        let tl = try timeline(stops, now: "08:01:00")
        XCTAssertEqual(tl.rows[1].time, t("08:14:00"))
        XCTAssertEqual(tl.rows[1].scheduledTime, t("08:10:00"))
        XCTAssertEqual(tl.rows.map(\.delayMinutes), [0, 4, -2, 0] as [Int?])
    }

    func testDelayIsNilWithoutBothTimes() throws {
        let tl = try timeline([s("AAA", estDep: "08:00:00"), s("BBB")], now: "07:00:00")
        XCTAssertNil(tl.rows[0].delayMinutes)
        XCTAssertNil(tl.rows[1].time)
        XCTAssertNil(tl.rows[1].scheduledTime)
        XCTAssertNil(tl.rows[1].delayMinutes)
    }

    func testRowTimeFallsBackToTheOtherActivity() throws {
        // Boarding row without a departure uses its arrival; a later row without an arrival uses its departure.
        let stops = [s("AAA", arr: "08:00:00"), s("BBB", dep: "08:10:00"), s("CCC", arr: "08:20:00")]
        let tl = try timeline(stops, from: "AAA", to: "CCC", now: "07:00:00")
        XCTAssertEqual(tl.rows[0].time, t("08:00:00"))
        XCTAssertEqual(tl.rows[1].time, t("08:10:00"))
        XCTAssertEqual(tl.rows[1].scheduledTime, t("08:10:00"))
    }

    // MARK: cancelled, pass

    func testCancelledIntermediateStopStaysAndIsSkippedAsAnchor() throws {
        var stops = plain
        stops[1] = s("BBB", arr: "08:10:00", dep: "08:11:00", arrCancelled: true, depCancelled: true, display: .cancelled)
        let tl = try timeline(stops, now: "08:15:00")
        XCTAssertEqual(ids(tl), ["AAA", "BBB", "CCC", "DDD"])
        XCTAssertEqual(tl.rows.map(\.isCancelled), [false, true, false, false])
        XCTAssertEqual(states(tl), [.passed, .passed, .next, .upcoming])
        let b = try XCTUnwrap(between(tl))
        XCTAssertEqual(b.from, "AAA", "the cancelled stop is not an anchor")
        XCTAssertEqual(b.to, "CCC")
        XCTAssertEqual(try XCTUnwrap(b.fraction), (15 * 60.0) / (20 * 60.0), accuracy: 0.0001)
    }

    func testPassStopsAreExcluded() throws {
        let stops = [s("AAA", dep: "08:00:00"), s("PPP", display: .pass), s("BBB", arr: "08:10:00", dep: "08:11:00"), s("CCC", arr: "08:20:00")]
        let tl = try timeline(stops, now: "08:05:00")
        XCTAssertEqual(ids(tl), ["AAA", "BBB", "CCC"])
    }

    func testFixtureWithAPassStopExcludesIt() throws {
        let service = try ServiceBuilder.loadFixture("gb-nr-service-display-as")
        let stops = service.journey.stops
        XCTAssertTrue(stops.contains { $0.displayAs == .pass }, "fixture must contain the PASS stop")
        let tl = try XCTUnwrap(RouteTimeline.make(stops: stops, from: "WAT", to: "BSK", now: t("12:10:00")))
        XCTAssertEqual(ids(tl), ["WAT", "SUR", "WOK", "WIN", "BSK"])
        XCTAssertFalse(ids(tl).contains("CLJ"))
        XCTAssertEqual(tl.rows[2].isCancelled, true, "the cancelled Woking call stays, flagged")
        XCTAssertEqual(tl.rows[4].time, t("12:48:00"))
        XCTAssertEqual(tl.rows[4].delayMinutes, 1)
    }

    func testFixtureOriginWithoutArrivalIsNeverAtStop() throws {
        let service = try ServiceBuilder.loadFixture("gb-nr-service")
        let tl = try XCTUnwrap(RouteTimeline.make(stops: service.journey.stops, from: "WAT", to: "BSK", now: t("08:10:00")))
        XCTAssertNil(service.journey.stops[0].scheduledArrival)
        XCTAssertEqual(tl.rows[0].time, t("08:00:00"))
        XCTAssertEqual(states(tl), [.passed, .next, .upcoming])
        XCTAssertEqual(tl.rows.map(\.delayMinutes), [0, 4, 5] as [Int?])
        XCTAssertNil(service.journey.stops[2].scheduledDeparture, "the last stop has no departure")
        XCTAssertEqual(tl.rows[2].time, t("08:52:00"))
        XCTAssertTrue(tl.rows[2].isDestination)
    }

    func testFixtureDepartureCancelledStopIsFlagged() throws {
        let service = try ServiceBuilder.loadFixture("gb-nr-service-departure-cancelled")
        let tl = try XCTUnwrap(RouteTimeline.make(stops: service.journey.stops, from: "WAT", to: "BSK", now: t("11:10:00")))
        XCTAssertEqual(tl.rows.map(\.isCancelled), [false, true, false])
        XCTAssertEqual(tl.rows[1].time, t("11:25:00"))
        XCTAssertEqual(tl.rows[1].delayMinutes, 2)
    }

    // MARK: not started, origin, atStop, between

    func testNotStarted() throws {
        let tl = try timeline(plain, now: "07:50:00")
        XCTAssertEqual(states(tl), [.next, .upcoming, .upcoming, .upcoming])
        XCTAssertEqual(tl.position, .beforeBoarding(onItsWay: false))
    }

    func testOriginRowIsNeverAtStopEvenIfFlaggedArrived() throws {
        var stops = plain
        stops[0] = s("AAA", dep: "08:00:00", arrived: true)
        let tl = try timeline(stops, now: "07:59:00")
        XCTAssertEqual(tl.rows[0].state, .next)
        XCTAssertEqual(tl.position, .beforeBoarding(onItsWay: false))
    }

    func testAtStop() throws {
        var stops = plain
        stops[1] = s("BBB", arr: "08:10:00", dep: "08:11:00", estArr: "08:10:00", arrived: true)
        let tl = try timeline(stops, now: "08:10:30")
        XCTAssertEqual(states(tl), [.passed, .atStop, .upcoming, .upcoming])
        XCTAssertEqual(atStopId(tl), "BBB")
    }

    func testAtStopEndsWhenItsDepartureTimePasses() throws {
        var stops = plain
        stops[1] = s("BBB", arr: "08:10:00", dep: "08:11:00", arrived: true)
        let tl = try timeline(stops, now: "08:11:00")
        XCTAssertEqual(states(tl), [.passed, .passed, .next, .upcoming])
        XCTAssertEqual(between(tl)?.from, "BBB")
    }

    func testBetweenFractionZeroMidAndOne() throws {
        let zero = try timeline(plain, now: "08:00:00")
        XCTAssertEqual(try XCTUnwrap(between(zero)?.fraction), 0, accuracy: 0.0001)
        let mid = try timeline(plain, now: "08:05:00")
        XCTAssertEqual(try XCTUnwrap(between(mid)?.fraction), 0.5, accuracy: 0.0001)
        // 08:10 is BBB's arrival, but it has not left (08:11), so the train is still "between", at the far end.
        let one = try timeline(plain, now: "08:10:00")
        XCTAssertEqual(between(one)?.to, "BBB")
        XCTAssertEqual(try XCTUnwrap(between(one)?.fraction), 1, accuracy: 0.0001)
    }

    func testFractionIsClampedWhenNowIsPastTheNextArrivalButTheStopIsNotPassed() throws {
        // BBB expects to leave at 08:11 but the train is "late": now is after both of BBB's times only if it has not
        // arrived; passed-by-time wins, so build a case with a later departure than arrival and now past the arrival.
        let stops = [s("AAA", dep: "08:00:00"), s("BBB", arr: "08:10:00", dep: "08:30:00"), s("CCC", arr: "08:40:00")]
        let tl = try timeline(stops, now: "08:20:00")
        XCTAssertEqual(try XCTUnwrap(between(tl)?.fraction), 1, accuracy: 0.0001)
    }

    func testIdenticalTimesGiveNoFractionAndNoCrash() throws {
        let stops = [s("AAA", dep: "08:00:00"), s("BBB", arr: "08:00:00", dep: "08:05:00"), s("CCC", arr: "08:20:00")]
        let tl = try timeline(stops, now: "08:00:00")
        let b = try XCTUnwrap(between(tl))
        XCTAssertEqual(b.from, "AAA")
        XCTAssertEqual(b.to, "BBB")
        XCTAssertNil(b.fraction)
    }

    func testMissingTimeOnAnAnchorGivesNoFraction() throws {
        let stops = [s("AAA", dep: "08:00:00"), s("BBB"), s("CCC", arr: "08:20:00")]
        let tl = try timeline(stops, now: "08:05:00")
        let b = try XCTUnwrap(between(tl))
        XCTAssertEqual(b.to, "BBB")
        XCTAssertNil(b.fraction)
    }

    func testNonMonotonicTimesNeverGoBackwards() throws {
        let stops = [s("AAA", dep: "08:00:00"), s("BBB", arr: "08:20:00", dep: "08:21:00"),
                     s("CCC", arr: "08:10:00"), s("DDD", arr: "08:40:00")]
        let early = try timeline(stops, now: "08:15:00")
        XCTAssertEqual(states(early), [.passed, .next, .upcoming, .upcoming])
        let later = try timeline(stops, now: "08:22:00")
        XCTAssertEqual(states(later), [.passed, .passed, .passed, .next], "CCC is raised to BBB's time, so it is passed with it")
        XCTAssertEqual(between(later)?.from, "CCC")
        XCTAssertEqual(between(later)?.to, "DDD")
    }

    func testARowWithNoTimesBetweenTwoPassedRowsIsPassed() throws {
        let stops = [s("AAA", dep: "08:00:00"), s("BBB"), s("CCC", arr: "08:20:00"), s("DDD", arr: "08:40:00")]
        let tl = try timeline(stops, now: "08:25:00")
        XCTAssertEqual(states(tl), [.passed, .passed, .passed, .next])
    }

    func testARowWithNoTimesAndNoLaterRowPassedIsNotPassed() throws {
        let stops = [s("AAA", dep: "08:00:00"), s("BBB"), s("CCC", arr: "08:20:00"), s("DDD", arr: "08:40:00")]
        let tl = try timeline(stops, now: "08:10:00")
        XCTAssertEqual(states(tl), [.passed, .next, .upcoming, .upcoming])
    }

    func testRowsAfterTheFirstUnpassedRowAreUpcomingWhateverTheirTimes() throws {
        // BBB is late (no data, time ahead) but CCC's time is in the past: CCC must not be passed before BBB.
        let stops = [s("AAA", dep: "08:00:00"), s("BBB", arr: "08:30:00"), s("CCC", arr: "08:10:00"), s("DDD", arr: "08:40:00")]
        let tl = try timeline(stops, now: "08:15:00")
        XCTAssertEqual(states(tl), [.passed, .next, .upcoming, .upcoming])
    }

    // MARK: end of line, destination, flags

    func testArrivedAtIntermediateStopWithDepartureCancelledIsTheEndOfTheLine() throws {
        var stops = plain
        stops[1] = s("BBB", arr: "08:10:00", dep: "08:11:00", arrived: true, depCancelled: true)
        let tl = try timeline(stops, now: "08:40:00")
        XCTAssertEqual(states(tl), [.passed, .atStop, .upcoming, .upcoming])
        XCTAssertEqual(tl.rows.map(\.isCancelled), [false, true, true, true])
        XCTAssertEqual(atStopId(tl), "BBB")
    }

    func testDestinationArrivedWithNoDeparture() throws {
        var stops = plain
        stops[2] = s("CCC", arr: "08:20:00", dep: "08:21:00", arrived: true)
        stops[3] = s("DDD", arr: "08:30:00", estArr: "08:35:00", arrived: true)
        let at = try timeline(stops, now: "08:32:00")
        XCTAssertEqual(states(at), [.passed, .passed, .passed, .atStop])
        XCTAssertEqual(atStopId(at), "DDD")
        let done = try timeline(stops, now: "08:36:00")
        XCTAssertEqual(states(done), [.passed, .passed, .passed, .passed])
        XCTAssertEqual(done.position, .arrived)
    }

    func testWholeServiceCancelledAndCancelledDestinationCombineFlags() throws {
        let all = plain.map { stop -> Stop in
            var c = stop
            c.isArrivalCancelled = true
            c.isDepartureCancelled = true
            return c
        }
        let tl = try timeline(all, now: "07:00:00")
        XCTAssertEqual(tl.rows.map(\.isCancelled), [true, true, true, true])
        XCTAssertEqual(tl.rows.last?.isDestination, true)

        var stops = plain
        stops[3] = s("DDD", arr: "08:30:00", arrCancelled: true)
        let dest = try timeline(stops, now: "08:05:00")
        XCTAssertEqual(dest.rows.map(\.isCancelled), [false, false, false, true])
        XCTAssertEqual(dest.rows[3].isDestination, true)
    }

    // MARK: boarding

    func testBoardingMidRouteWithAnEarlierStopArrivedIsOnItsWay() throws {
        let stops = [s("XXX", dep: "07:50:00"), s("AAA", arr: "08:00:00", dep: "08:01:00", estArr: "08:00:00", arrived: true),
                     s("BBB", arr: "08:10:00", dep: "08:11:00"), s("CCC", arr: "08:20:00")]
        let onWay = try timeline(stops, from: "BBB", to: "CCC", now: "08:05:00")
        XCTAssertEqual(ids(onWay), ["BBB", "CCC"])
        XCTAssertEqual(onWay.position, .beforeBoarding(onItsWay: true))
        let notYet = try timeline([s("XXX", dep: "08:03:00"), stops[2], stops[3]], from: "BBB", to: "CCC", now: "08:00:00")
        XCTAssertEqual(notYet.position, .beforeBoarding(onItsWay: false))
    }

    func testFromIdAppearingTwiceBoardsAtTheFirst() throws {
        let stops = [s("AAA", dep: "08:00:00"), s("BBB", arr: "08:10:00", dep: "08:11:00"), s("CCC", arr: "08:20:00", dep: "08:21:00"),
                     s("BBB", arr: "08:30:00", dep: "08:31:00"), s("DDD", arr: "08:40:00")]
        let tl = try timeline(stops, from: "BBB", to: "DDD", now: "08:05:00")
        XCTAssertEqual(ids(tl), ["BBB", "CCC", "BBB", "DDD"])
        XCTAssertEqual(tl.rows[0].time, t("08:11:00"))
    }

    func testToIdBeforeBoardingGivesNil() {
        XCTAssertNil(make(plain, from: "CCC", to: "AAA", now: "08:05:00"))
        XCTAssertNil(make(plain, from: "ZZZ", to: "DDD", now: "08:05:00"))
        XCTAssertNil(make(plain, from: "AAA", to: "ZZZ", now: "08:05:00"))
        XCTAssertNil(make(plain, from: "AAA", to: "AAA", now: "08:05:00"))
    }

    func testDestinationDirectlyAfterBoarding() throws {
        let tl = try timeline(plain, from: "CCC", to: "DDD", now: "08:25:00")
        XCTAssertEqual(ids(tl), ["CCC", "DDD"])
        XCTAssertEqual(states(tl), [.passed, .next])
    }

    func testEverythingPassedIsArrived() throws {
        let tl = try timeline(plain, now: "09:00:00")
        XCTAssertEqual(states(tl), [.passed, .passed, .passed, .passed])
        XCTAssertEqual(tl.position, .arrived)
    }

    // MARK: instants, midnight

    func testStopsAcrossMidnightCompareAsInstants() throws {
        func at(_ iso: String) -> Date { ISO8601DateFormatter().date(from: iso)! }
        func stop(_ id: String, arr: String? = nil, dep: String? = nil) -> Stop {
            Stop(station: ServiceBuilder.station(id), scheduledArrival: arr.map(at), scheduledDeparture: dep.map(at),
                 estimatedArrival: nil, estimatedDeparture: nil)
        }
        let stops = [stop("AAA", dep: "2026-09-13T23:50:00Z"), stop("BBB", arr: "2026-09-13T23:58:00Z", dep: "2026-09-13T23:59:00Z"),
                     stop("CCC", arr: "2026-09-14T00:10:00Z")]
        let tl = try XCTUnwrap(RouteTimeline.make(stops: stops, from: "AAA", to: "CCC", now: at("2026-09-14T00:00:00Z")))
        XCTAssertEqual(states(tl), [.passed, .passed, .next])
        XCTAssertEqual(try XCTUnwrap(between(tl)?.fraction), 1.0 / 11.0, accuracy: 0.0001)
    }

    // MARK: items

    private func longStops(_ n: Int) -> [Stop] {
        // Stop k: arrives 08:(10k), leaves one minute later (the origin only leaves).
        (0 ..< n).map { k in
            let arr = String(format: "%02d:%02d:00", 8 + (k * 10) / 60, (k * 10) % 60)
            let dep = String(format: "%02d:%02d:00", 8 + (k * 10 + 1) / 60, (k * 10 + 1) % 60)
            return k == 0 ? s("S0", dep: dep) : (k == n - 1 ? s("S\(k)", arr: arr) : s("S\(k)", arr: arr, dep: dep))
        }
    }

    private func describe(_ items: [RouteTimeline.Item]) -> [String] {
        items.map {
            switch $0 {
            case let .row(row): return row.stop.station.id
            case let .passed(count): return "passed \(count)"
            case let .more(count): return "more \(count)"
            }
        }
    }

    func testSevenRowsShowEverything() throws {
        let tl = try timeline(longStops(7), now: "08:35:00")
        XCTAssertEqual(describe(tl.items()), ["S0", "S1", "S2", "S3", "S4", "S5", "S6"])
        XCTAssertEqual(describe(tl.items(maxVisible: 7)), describe(tl.items()))
    }

    func testEightRowsCollapseAroundTheNextStop() throws {
        // 08:35 is after S3 left (08:31) and before S4 arrives (08:40): S3 is the previous row, S4 is next.
        let tl = try timeline(longStops(8), now: "08:35:00")
        XCTAssertEqual(describe(tl.items()), ["passed 2", "S3", "S4", "S5", "more 1", "S7"])
    }

    func testCollapseAtAStopUsesThatStopAsTheAnchor() throws {
        var stops = longStops(9)
        stops[4] = s("S4", arr: "08:40:00", dep: "08:41:00", arrived: true)
        let tl = try timeline(stops, now: "08:40:30")
        XCTAssertEqual(tl.rows[4].state, .atStop)
        XCTAssertEqual(describe(tl.items()), ["passed 3", "S4", "S5", "S6", "more 1", "S8"])
    }

    func testCollapseBeforeBoardingKeepsTheBoardingRowAndHidesTheMiddle() throws {
        let tl = try timeline(longStops(12), now: "07:00:00")
        XCTAssertEqual(describe(tl.items()), ["S0", "S1", "S2", "more 8", "S11"])
    }

    func testCollapseDropsAPassedBoardingRow() throws {
        let tl = try timeline(longStops(10), now: "08:05:00")
        XCTAssertEqual(tl.rows[0].state, .passed)
        XCTAssertEqual(describe(tl.items()), ["S1", "S2", "more 6", "S9"])
    }

    func testCollapseWhenEverythingIsPassedShowsTheDestination() throws {
        let tl = try timeline(longStops(10), now: "12:00:00")
        XCTAssertEqual(describe(tl.items()), ["passed 8", "S9"])
    }

    func testCollapseNearTheEndDoesNotRepeatTheDestination() throws {
        // Next stop is S8 of 0...9: previous S7, then S8 and S9 (the destination), no "more" line.
        let tl = try timeline(longStops(10), now: "09:15:00")
        XCTAssertEqual(tl.rows[8].state, .next)
        XCTAssertEqual(describe(tl.items()), ["passed 6", "S7", "S8", "S9"])
    }

    func testStopIndicesPointBackIntoTheInputSkippingPassStops() throws {
        let stops = [s("AAA", dep: "08:00:00"), s("PPP", display: .pass), s("BBB", arr: "08:10:00", dep: "08:11:00"), s("CCC", arr: "08:20:00")]
        let tl = try timeline(stops, now: "07:00:00")
        XCTAssertEqual(tl.stopIndices, [0, 2, 3])
        XCTAssertEqual(tl.stopIndices.count, tl.rows.count)
    }
}
