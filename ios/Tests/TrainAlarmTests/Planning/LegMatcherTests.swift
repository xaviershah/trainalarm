import XCTest
@testable import TrainAlarm

@MainActor
final class LegMatcherTests: XCTestCase {
    private var directory: StationDirectory!
    private let provider = PlanProvider()
    // 2026-12-23 07:25 GMT; the day is "today" for every test except the future-day one.
    private let dep = PlanFixtures.date("2026-12-23T07:25:00Z")
    private var leg: TrainLeg!
    private var nowDate = PlanFixtures.date("2026-12-23T06:00:00Z")
    private var matcher: LegMatcher!

    override func setUpWithError() throws {
        directory = try StationDirectory.load()
        leg = TrainLeg(from: "RDG", to: "PAD", departure: dep, arrival: dep.addingTimeInterval(27 * 60), operatorName: "GWR", headsign: "London Paddington",
                       tripId: "20261223_07:25_gb-national-rail_W76844_1")
        matcher = LegMatcher(provider: provider, directory: directory, now: { self.nowDate })
    }
    private func real(_ id: String = "W76844:2026-12-23", shift: TimeInterval = 0, arrivalShift: TimeInterval = 0) -> Service {
        PlanServices.service(for: leg, id: id, directory: directory, shift: shift, arrivalShift: arrivalShift)
    }
    private func row(_ id: String, offset: TimeInterval) -> Service {
        PlanServices.service(id: id, directory: directory, [("RDG", nil, dep.addingTimeInterval(offset))])
    }

    func testTheTripIdUidBecomesAServiceId() {
        XCTAssertEqual(LegMatcher.serviceId(fromTripId: "20261223_07:25_gb-national-rail_W76844_1"), "W76844:2026-12-23")
        XCTAssertNil(LegMatcher.serviceId(fromTripId: "garbage"))
        XCTAssertNil(LegMatcher.serviceId(fromTripId: "2026122_07:25_x_W1_1"))
    }

    func testTheUidRouteMatchesWithOneCallAndNoBoard() async throws {
        provider.details["W76844:2026-12-23"] = .success(real())
        let r1 = try await matcher.match(leg); XCTAssertEqual(r1, .matched(real()))
        XCTAssertEqual(provider.detailCalls, ["W76844:2026-12-23"])
        XCTAssertTrue(provider.boardCalls.isEmpty)
    }

    func testAUidServiceThatDoesNotCallAtBothEndsFallsBackToTheBoard() async throws {
        provider.details["W76844:2026-12-23"] = .success(real(arrivalShift: 600))     // arrives 10 minutes off: not this train
        provider.boardResult = .success([row("X1:2026-12-23", offset: 0)])
        provider.details["X1:2026-12-23"] = .success(real("X1:2026-12-23"))
        let r2 = try await matcher.match(leg); XCTAssertEqual(r2, .matched(real("X1:2026-12-23")))
        XCTAssertEqual(provider.boardCalls.count, 1)
    }

    func testAUid404FallsThroughToTheBoardAndDisablesTheUidRouteForTheSession() async throws {
        provider.boardResult = .success([row("B1", offset: 30)])
        provider.details["B1"] = .success(real("B1", shift: 30))
        let r3 = try await matcher.match(leg); XCTAssertEqual(r3, .matched(real("B1", shift: 30)))
        XCTAssertTrue(matcher.uidRouteDisabled)
        XCTAssertEqual(provider.detailCalls, ["W76844:2026-12-23", "B1"])
        _ = try await matcher.match(leg)
        XCTAssertEqual(provider.detailCalls, ["W76844:2026-12-23", "B1", "B1"])      // no second UID call
    }

    func testANon404UidFailureDoesNotDisableTheUidRoute() async throws {
        provider.details["W76844:2026-12-23"] = .failure(ProviderError.network("offline"))
        _ = try await matcher.match(leg)
        XCTAssertFalse(matcher.uidRouteDisabled)
    }

    func testTheBoardRequestNeverAsksForThePastAndFiltersByDestination() async throws {
        nowDate = dep.addingTimeInterval(-60)                                         // one minute before: dep - 120 s is in the past
        _ = try await matcher.match(leg)
        let call = try XCTUnwrap(provider.boardCalls.first)
        XCTAssertEqual(call.station, "RDG")
        XCTAssertEqual(call.callingAt, "PAD")
        XCTAssertEqual(call.from, nowDate)                                            // max(now, dep - 120 s)
        nowDate = dep.addingTimeInterval(-3600)
        _ = try await matcher.match(leg)
        XCTAssertEqual(provider.boardCalls.last?.from, dep.addingTimeInterval(-120))
    }

    func testOnlyTheThreeClosestCandidatesWithinAMinuteAreVerifiedSoAMatchCostsAtMostFiveCalls() async throws {
        let offsets: [TimeInterval] = [50, -10, 30, 5, 70]
        provider.boardResult = .success(offsets.enumerated().map { row("C\($0.offset)", offset: $0.element) })
        let r4 = try await matcher.match(leg); XCTAssertEqual(r4, .notFound)
        XCTAssertEqual(provider.detailCalls.filter { $0.hasPrefix("C") }, ["C3", "C1", "C2"])   // deltas 5, 10, 30; 50 is fourth, 70 is outside
        XCTAssertEqual(provider.totalCalls, 5)                                        // UID + board + 3
    }

    func testMaxCandidatesLimitsTheVerifications() async throws {
        provider.boardResult = .success([row("C0", offset: 5), row("C1", offset: 10)])
        _ = try await matcher.match(leg, maxCandidates: 1)
        XCTAssertEqual(provider.detailCalls.filter { $0.hasPrefix("C") }, ["C0"])
    }

    func testAnArrivalMoreThanAMinuteOffRejectsTheCandidate() async throws {
        provider.boardResult = .success([row("D", offset: 0)])
        provider.details["D"] = .success(real("D", arrivalShift: 61))
        let r5 = try await matcher.match(leg); XCTAssertEqual(r5, .notFound)
        provider.details["D"] = .success(real("D", arrivalShift: 60))
        let r6 = try await matcher.match(leg); XCTAssertEqual(r6, .matched(real("D", arrivalShift: 60)))
    }

    func testRateLimitingPropagatesFromEitherRoute() async {
        provider.details["W76844:2026-12-23"] = .failure(ProviderError.rateLimited(retryAfter: 30))
        await assertThrows(ProviderError.rateLimited(retryAfter: 30))
        provider.details["W76844:2026-12-23"] = .failure(ProviderError.http(429))
        await assertThrows(ProviderError.http(429))
        provider.details = [:]
        provider.boardResult = .failure(ProviderError.rateLimited(retryAfter: nil))
        await assertThrows(ProviderError.rateLimited(retryAfter: nil))
    }

    func testCancellationPropagates() async {
        provider.details["W76844:2026-12-23"] = .failure(CancellationError())
        do { _ = try await matcher.match(leg); XCTFail("expected cancellation") } catch { XCTAssertTrue(error is CancellationError) }
    }

    func testABoardFailureThatIsNotRateLimitingIsNotFoundNotAnError() async throws {
        provider.boardResult = .failure(ProviderError.network("offline"))
        let r7 = try await matcher.match(leg); XCTAssertEqual(r7, .notFound)
    }

    func testAnotherDayMakesNoRequests() async throws {
        let tomorrow = TrainLeg(from: leg.from, to: leg.to, departure: dep.addingTimeInterval(86_400), arrival: leg.arrival.addingTimeInterval(86_400),
                                operatorName: "GWR", headsign: "", tripId: "20261224_07:25_gb-national-rail_W76844_1")
        let r8 = try await matcher.match(tomorrow); XCTAssertEqual(r8, .notToday)
        XCTAssertEqual(provider.totalCalls, 0)
    }

    func testATrainThatHasAlreadyLeftIsNotFoundWithoutRequests() async throws {
        nowDate = dep.addingTimeInterval(61)
        let r9 = try await matcher.match(leg); XCTAssertEqual(r9, .notFound)
        XCTAssertEqual(provider.totalCalls, 0)
        nowDate = dep.addingTimeInterval(60)                                          // still inside the tolerance: asks
        _ = try await matcher.match(leg)
        XCTAssertGreaterThan(provider.totalCalls, 0)
    }

    func testTodayIsDecidedInLondonNotUtc() async throws {
        // 23:30 UTC on 23 June is 00:30 BST on the 24th.
        let summerDep = PlanFixtures.date("2026-06-23T23:30:00Z")
        let l = TrainLeg(from: "RDG", to: "PAD", departure: summerDep, arrival: summerDep.addingTimeInterval(1500), operatorName: "", headsign: "", tripId: "x")
        nowDate = PlanFixtures.date("2026-06-23T23:00:00Z")          // 00:00 BST on the 24th: same London day
        let r10 = try await matcher.match(l); XCTAssertNotEqual(r10, .notToday)
        nowDate = PlanFixtures.date("2026-06-23T10:00:00Z")          // still the 23rd in London
        let r11 = try await matcher.match(l); XCTAssertEqual(r11, .notToday)
    }

    private func assertThrows(_ expected: ProviderError, file: StaticString = #filePath, line: UInt = #line) async {
        do { _ = try await matcher.match(leg); XCTFail("expected \(expected)", file: file, line: line) }
        catch { XCTAssertEqual(error as? ProviderError, expected, file: file, line: line) }
    }
}
