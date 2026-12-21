import XCTest
@testable import TrainAlarm

@MainActor
final class SessionModelPlanTests: XCTestCase {
    private var directory: StationDirectory!
    private let provider = PlanProvider()
    private let planner = FakePlanner()
    private var recents: InMemoryRecentSearchStore!
    private var saved: InMemorySavedJourneyStore!
    private var history: InMemoryJourneyHistoryStore!
    private var progress: InMemoryPlanProgressStore!
    private var active: InMemoryActiveJourneyStore!
    private var clock: FakeClock!
    private var suite = ""
    private var model: SessionModel!
    private var journey: PlannedJourney!
    private var legA: TrainLeg!
    private var legB: TrainLeg!

    override func setUpWithError() throws {
        directory = try StationDirectory.load()
        suite = "plan-session-\(UUID().uuidString)"
        legA = TrainLeg(from: "WAT", to: "WOK", departure: ServiceBuilder.time("08:00:00"), arrival: ServiceBuilder.time("08:23:00"),
                        operatorName: "SWR", headsign: "Woking", tripId: "20260913_08:00_gb-national-rail_AAA_1")
        legB = TrainLeg(from: "WOK", to: "BSK", departure: ServiceBuilder.time("08:30:00"), arrival: ServiceBuilder.time("08:47:00"),
                        operatorName: "SWR", headsign: "Basingstoke", tripId: "20260913_08:30_gb-national-rail_BBB_1")
        journey = PlanFixtures.journey(.train(legA), PlanFixtures.change("WOK", 7), .train(legB))
        clock = FakeClock(start: ServiceBuilder.time("07:30:00"))
        recents = InMemoryRecentSearchStore()
        saved = InMemorySavedJourneyStore(now: { self.clock.now() })
        history = InMemoryJourneyHistoryStore()
        progress = InMemoryPlanProgressStore(now: { self.clock.now() })
        active = InMemoryActiveJourneyStore()
        planner.handler = { q, _ in PlanPage(journeys: [self.journey], earlierToken: nil, laterToken: PageToken(cursor: "L", query: q), skipped: 0) }
        provider.details["AAA:2026-09-13"] = .success(PlanServices.service(for: legA, id: "AAA:2026-09-13", directory: directory))
        provider.details["BBB:2026-09-13"] = .success(PlanServices.service(for: legB, id: "BBB:2026-09-13", directory: directory))
        model = makeModel()
    }
    override func tearDown() { UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite) }

    private func makeModel(withPlanner: Bool = true) -> SessionModel {
        SessionModel(provider: provider, scheduler: FakeAlarmScheduler(), directory: directory, location: FakeLocationSource(), clock: clock,
                     permissions: SessionModelTests.FakePermissions(), settings: SettingsStore(defaults: UserDefaults(suiteName: suite)!),
                     activeJourneys: active,
                     planning: PlanningDependencies(planner: withPlanner ? planner : nil, saved: saved, recents: recents, history: history, progress: progress))
    }
    private func pick() { model.setPlanFrom(directory.station(crs: "WAT")); model.setPlanTo(directory.station(crs: "BSK")) }
    private func arrive(_ m: SessionModel? = nil) async { await (m ?? model).handle(.arrived(at: clock.now())) }
    private func startLeg(_ index: Int) async {
        await model.trackLeg(journey, legIndex: index)
        model.setLead(10)
        await model.start()
    }
    private func waitUntil(_ condition: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async {
        for _ in 0..<2000 {
            if condition() { return }
            try? await Task.sleep(nanoseconds: 1_000_000)
        }
        XCTFail("timed out", file: file, line: line)
    }

    func testStationNameFallsBackToTheCode() {
        XCTAssertEqual(model.stationName("WAT"), directory.station(crs: "WAT")?.name)
        XCTAssertEqual(model.stationName("ZZZ"), "ZZZ")
    }

    func testUsePairFillsTheStationsAndKeepsTheTime() {
        model.setPlanWhen(.departAt(legA.departure))
        model.usePair(StationPair(from: "RDG", to: "PAD"))
        XCTAssertEqual(model.planFrom?.id, "RDG"); XCTAssertEqual(model.planTo?.id, "PAD")
        XCTAssertEqual(model.planWhen, .departAt(legA.departure))
    }

    func testSearchRecordsRecentsAndShowsTheJourneys() async {
        pick(); await model.searchPlans()
        guard case .loaded(let journeys, _, let later) = model.planState else { return XCTFail("\(model.planState)") }
        XCTAssertEqual(journeys, [journey]); XCTAssertNotNil(later)
        XCTAssertEqual(recents.load(), [StationPair(from: "WAT", to: "BSK")])
        XCTAssertEqual(planner.calls.first?.0.when, .now)
    }

    func testFromEqualToOrAStationWithoutCoordinatesCannotSearch() async {
        model.setPlanFrom(directory.station(crs: "WAT")); model.setPlanTo(directory.station(crs: "WAT"))
        XCTAssertFalse(model.canSearchPlans)
        model.setPlanTo(Station(id: "XXX", name: "Nowhere", latitude: 0, longitude: 0))
        XCTAssertFalse(model.canSearchPlans)
        await model.searchPlans()
        XCTAssertTrue(planner.calls.isEmpty)
    }

    func testAStaleSearchResponseIsDropped() async {
        let gate = AsyncGate()
        planner.handler = { _, _ in await gate.wait(); return PlanPage(journeys: [self.journey], earlierToken: nil, laterToken: nil, skipped: 0) }
        pick()
        let first = Task { await model.searchPlans() }
        await waitUntil { self.model.planState == .loading }
        model.setPlanTo(directory.station(crs: "WOK"))          // changing the query invalidates the in-flight search
        XCTAssertEqual(model.planState, .idle)
        await gate.open(); await first.value
        XCTAssertEqual(model.planState, .idle)
    }

    func testAStalePagingResponseIsDropped() async {
        pick(); await model.searchPlans()
        let gate = AsyncGate()
        planner.handler = { _, _ in await gate.wait(); return PlanPage(journeys: [PlanFixtures.direct()], earlierToken: nil, laterToken: nil, skipped: 0) }
        let paging = Task { await model.loadMorePlans(earlier: false) }
        await waitUntil { self.model.isPagingPlans }
        model.setPlanFrom(directory.station(crs: "RDG"))
        await gate.open(); await paging.value
        XCTAssertEqual(model.planState, .idle)
        XCTAssertFalse(model.isPagingPlans)
    }

    func testLeavingThePlanScreenDropsALateResponse() async {
        let gate = AsyncGate()
        planner.handler = { _, _ in await gate.wait(); return PlanPage(journeys: [self.journey], earlierToken: nil, laterToken: nil, skipped: 0) }
        pick()
        let search = Task { await model.searchPlans() }
        await waitUntil { self.model.planState == .loading }
        model.leavePlanScreen()
        XCTAssertEqual(model.planState, .idle)
        await gate.open(); await search.value
        XCTAssertEqual(model.planState, .idle)
        XCTAssertTrue(recents.load().isEmpty)                    // a dropped search is not recorded
    }

    func testPagingAppendsLaterJourneysWithoutDuplicates() async {
        pick(); await model.searchPlans()
        let next = PlanFixtures.direct("WAT", "BSK", dep: legA.departure.addingTimeInterval(1800), id: "N1")
        planner.handler = { _, _ in PlanPage(journeys: [self.journey, next], earlierToken: nil, laterToken: nil, skipped: 0) }
        await model.loadMorePlans(earlier: false)
        guard case .loaded(let journeys, _, let later) = model.planState else { return XCTFail() }
        XCTAssertEqual(journeys, [journey, next]); XCTAssertNil(later)
        XCTAssertEqual(planner.calls.last?.1?.cursor, "L")
    }

    func testEmptyResultAndFailuresAreStates() async {
        pick()
        planner.handler = { _, _ in PlanPage(journeys: [], earlierToken: nil, laterToken: nil, skipped: 0) }
        await model.searchPlans(); XCTAssertEqual(model.planState, .empty)
        planner.handler = { _, _ in throw ProviderError.network("offline") }
        await model.searchPlans()
        if case .failed(let message) = model.planState { XCTAssertFalse(message.isEmpty) } else { XCTFail("\(model.planState)") }
        planner.handler = { _, _ in throw ProviderError.rateLimited(retryAfter: 5) }
        await model.searchPlans(); XCTAssertEqual(model.planState, .rateLimited)
        planner.handler = { _, _ in throw ProviderError.http(429) }
        await model.searchPlans(); XCTAssertEqual(model.planState, .rateLimited)
    }

    func testAPlannerFailureCanFallBackToTheLiveBoard() async {
        pick()
        planner.handler = { _, _ in throw ProviderError.http(500) }
        await model.searchPlans()
        provider.boardResult = .success([ServiceBuilder.happyPath()])
        await model.showLiveDepartures()
        XCTAssertEqual(model.from?.id, "WAT"); XCTAssertEqual(model.to?.id, "BSK")
        if case .loaded = model.board {} else { XCTFail("\(model.board)") }
    }

    func testTrackLegMatchesAndMovesToConfirmingWithoutASecondFetch() async {
        pick(); await model.searchPlans()
        await model.trackLeg(journey, legIndex: 0)
        XCTAssertEqual(model.phase, .confirming)
        XCTAssertEqual(model.confirm?.service.id, "AAA:2026-09-13")
        XCTAssertEqual(model.from?.id, "WAT"); XCTAssertEqual(model.to?.id, "WOK")
        XCTAssertEqual(provider.detailCalls, ["AAA:2026-09-13"])
        XCTAssertEqual(model.followedLegIndex, 0)
    }

    func testTrackLegIsIgnoredWhileConfirming() async {
        await model.trackLeg(journey, legIndex: 0)
        XCTAssertEqual(model.phase, .confirming)
        await model.trackLeg(journey, legIndex: 2)
        XCTAssertEqual(model.followedLegIndex, 0)
        XCTAssertEqual(provider.detailCalls, ["AAA:2026-09-13"])
    }

    func testTrackLegFailuresKeepThePlanScreenAndSayWhy() async {
        provider.details = [:]; provider.boardResult = .success([])
        await model.trackLeg(journey, legIndex: 0)
        XCTAssertEqual(model.phase, .selecting); XCTAssertEqual(model.matchMessage, PlanText.legNotFound)
        clock.tick(advancing: 21)
        provider.boardResult = .failure(ProviderError.rateLimited(retryAfter: 9))      // the first miss disabled the UID route, so the board answers now
        await model.trackLeg(journey, legIndex: 0)
        XCTAssertEqual(model.matchMessage, PlanText.legRateLimited)
        clock.tick(advancing: 21)
        let tomorrow = PlanFixtures.journey(.train(TrainLeg(from: "WAT", to: "WOK", departure: legA.departure.addingTimeInterval(86_400), arrival: legA.arrival.addingTimeInterval(86_400),
                                                           operatorName: "SWR", headsign: "", tripId: "20260914_08:00_gb-national-rail_ZZZ_1")))
        await model.trackLeg(tomorrow, legIndex: 0)
        XCTAssertEqual(model.matchMessage, PlanText.legNotToday)
        XCTAssertNil(model.matchBlockedUntil)                    // a not-today answer cost nothing, so no cooldown
        XCTAssertFalse(model.isMatching)
    }

    func testAFailedOrRateLimitedMatchCoolsDownForTwentySecondsOrRetryAfter() async {
        provider.details = [:]; provider.boardResult = .success([])
        await model.trackLeg(journey, legIndex: 0)               // notFound
        let calls = provider.totalCalls
        XCTAssertFalse(model.canTrackLeg(now: clock.now()))
        await model.trackLeg(journey, legIndex: 0)               // inside the cooldown: no requests
        XCTAssertEqual(provider.totalCalls, calls)
        clock.tick(advancing: 20)
        XCTAssertTrue(model.canTrackLeg(now: clock.now()))
        provider.boardResult = .failure(ProviderError.rateLimited(retryAfter: 90))     // the UID route is already disabled by the first miss
        await model.trackLeg(journey, legIndex: 0)               // rate limited with Retry-After 90
        clock.tick(advancing: 60)
        XCTAssertFalse(model.canTrackLeg(now: clock.now()))      // 90 s beats the 20 s default
        clock.tick(advancing: 31)
        XCTAssertTrue(model.canTrackLeg(now: clock.now()))
    }

    func testADoubleTapOnTrackLegMatchesOnce() async {
        let gate = AsyncGate()
        provider.detailGate = gate
        let first = Task { await model.trackLeg(journey, legIndex: 0) }
        await waitUntil { self.model.isMatching }
        await model.trackLeg(journey, legIndex: 0)               // ignored
        await gate.open(); await first.value
        XCTAssertEqual(provider.detailCalls, ["AAA:2026-09-13"])
        XCTAssertEqual(model.phase, .confirming)
    }

    func testTheTwoLegFlowWritesOneHistoryEntryAndTheOfferSurvivesReturnHome() async {
        pick(); await model.searchPlans()
        await startLeg(0)
        await waitUntil { self.active.load() != nil }
        XCTAssertEqual(active.load()?.planRef, PlanRef(journeyId: journey.id, legIndex: 0))
        XCTAssertEqual(progress.load(), PlanProgress(journey: journey, nextLegIndex: 2))
        XCTAssertNil(model.nextOffer)                            // still on the first train
        await arrive()
        XCTAssertEqual(model.nextOffer?.legIndex, 2)
        XCTAssertEqual(model.nextOffer?.departure, legB.departure)
        XCTAssertTrue(history.load().isEmpty)                    // the plan is not finished
        model.returnHome()
        XCTAssertEqual(model.nextOffer?.legIndex, 2)             // returnHome keeps the offer
        await model.trackNextOffer()
        XCTAssertEqual(model.phase, .confirming); XCTAssertEqual(model.to?.id, "BSK")
        XCTAssertNil(model.nextOffer)
        model.setLead(10); await model.start()
        XCTAssertEqual(progress.load(), PlanProgress(journey: journey, nextLegIndex: nil))
        await arrive()
        XCTAssertNil(model.nextOffer)
        XCTAssertNil(progress.load())
        XCTAssertEqual(history.load().count, 1)
        XCTAssertEqual(history.load().first?.changes, 1)
        XCTAssertEqual(history.load().first?.from, "WAT"); XCTAssertEqual(history.load().first?.to, "BSK")
    }

    func testTrackNextOfferWorksStraightFromTheEndedScreen() async {
        await startLeg(0); await arrive()
        XCTAssertEqual(model.phase, .ended(.arrived))
        await model.trackNextOffer()                              // no returnHome by the caller
        XCTAssertEqual(model.phase, .confirming)
        XCTAssertEqual(model.confirm?.service.id, "BBB:2026-09-13")
    }

    func testAPlainJourneyArrivalWritesHistoryToo() async {
        model.selectFrom(directory.station(crs: "WAT")); model.selectTo(directory.station(crs: "WOK"))
        let service = PlanServices.service(for: legA, id: "AAA:2026-09-13", directory: directory)
        provider.boardResult = .success([service])
        await model.loadBoard(); await model.choose(service)
        model.setLead(10); await model.start()
        await arrive()
        XCTAssertEqual(history.load().count, 1)
        XCTAssertEqual(history.load().first?.changes, 0)
        XCTAssertNil(model.nextOffer)
    }

    func testSavingTwiceKeepsOneAndUnsaveRemoves() {
        model.save(journey); model.save(journey)
        XCTAssertEqual(model.saved, [journey])
        model.unsave(id: journey.id)
        XCTAssertTrue(model.saved.isEmpty)
    }

    func testImOffClearsTheOfferAndTheProgressAndWritesNoHistory() async {
        await startLeg(0); await arrive()
        XCTAssertNotNil(model.nextOffer)
        await model.imOff()
        XCTAssertNil(model.nextOffer); XCTAssertNil(progress.load())
        model.reloadPlanStores()
        XCTAssertNil(model.nextOffer)                            // and it does not come back
        XCTAssertTrue(history.load().isEmpty)
    }

    func testAKilledAndResumedLegAdvancesThroughThePlanReference() async {
        await startLeg(0)
        await waitUntil { self.active.load() != nil }
        let relaunched = makeModel()                              // same stores, new model: the app was killed
        await relaunched.resumeIfNeeded()
        XCTAssertEqual(relaunched.phase, .tracking)
        XCTAssertEqual(relaunched.followed, journey); XCTAssertEqual(relaunched.followedLegIndex, 0)
        await arrive(relaunched)
        XCTAssertEqual(relaunched.nextOffer?.legIndex, 2)
    }

    func testAnOfferSurvivesAKillAfterArrivalAndExpiresAnHourAfterTheNextDeparture() async {
        await startLeg(0); await arrive()
        let relaunched = makeModel()
        XCTAssertEqual(relaunched.nextOffer?.legIndex, 2)        // rebuilt from the progress store
        clock.tick(advancing: 2 * 3600 + 1)                       // 09:30:01, an hour after the 08:30 departure
        relaunched.reloadPlanStores()
        XCTAssertNil(relaunched.nextOffer)
    }

    func testAFailedMatchOfTheNextTrainKeepsTheOffer() async {
        await startLeg(0); await arrive()
        provider.details["BBB:2026-09-13"] = nil; provider.boardResult = .success([])
        await model.trackNextOffer()
        XCTAssertEqual(model.matchMessage, PlanText.legNotFound)
        XCTAssertEqual(model.nextOffer?.legIndex, 2)
        XCTAssertNotEqual(model.phase, .confirming)
    }

    func testDismissClearsTheOfferForGood() async {
        await startLeg(0); await arrive()
        model.dismissOffer()
        XCTAssertNil(model.nextOffer); XCTAssertNil(progress.load())
        model.reloadPlanStores()
        XCTAssertNil(model.nextOffer)
    }

    func testReturnHomeRestoresTheLivePairAndClearsThePlan() async {
        model.selectFrom(directory.station(crs: "RDG")); model.selectTo(directory.station(crs: "PAD"))
        pick(); await model.searchPlans()
        model.selectJourney(journey)
        await startLeg(0); await arrive()
        model.returnHome()
        XCTAssertEqual(model.from?.id, "RDG"); XCTAssertEqual(model.to?.id, "PAD")
        XCTAssertNil(model.followed); XCTAssertNil(model.selectedJourney); XCTAssertNil(model.matchMessage)
        XCTAssertEqual(model.phase, .selecting)
    }

    func testAgainRefillsThePlanQueryFromAHistoryEntry() {
        let entry = HistoryEntry(from: "RDG", to: "PAD", departure: legA.departure, arrival: legA.arrival, changes: 0, completedAt: legA.arrival)
        model.setPlanWhen(.departAt(legA.departure))
        model.again(entry)
        XCTAssertEqual(model.planFrom?.id, "RDG"); XCTAssertEqual(model.planTo?.id, "PAD")
        XCTAssertEqual(model.planWhen, .now)
        XCTAssertEqual(model.planState, .idle)
        XCTAssertTrue(model.canSearchPlans)
    }

    func testRecentStationsAreDerivedFromRecentsWithoutRepeats() {
        recents.record(StationPair(from: "RDG", to: "PAD")); recents.record(StationPair(from: "WAT", to: "RDG"))
        model.reloadPlanStores()
        XCTAssertEqual(model.recentStations.map(\.id), ["WAT", "RDG", "PAD"])
    }

    func testThePlatformLookupIsBestEffortAndCapped() async {
        var withPlatform = PlanServices.service(for: legB, id: "BBB:2026-09-13", directory: directory)
        withPlatform = ServiceBuilder.replacing(withPlatform, stopAt: 0, with: { var s = withPlatform.journey.stops[0]; s.platform = "3"; return s }())
        provider.details["BBB:2026-09-13"] = .success(withPlatform)
        await startLeg(0); await arrive()
        await waitUntil { self.model.nextOffer?.platform == "3" }
        XCTAssertEqual(provider.detailCalls.filter { $0.hasPrefix("BBB") }.count, 1)
        XCTAssertTrue(provider.boardCalls.isEmpty)               // the UID route answered; no board
    }

    func testARateLimitedPlatformLookupStartsTheCooldownAndLeavesTheOffer() async {
        provider.details["BBB:2026-09-13"] = .failure(ProviderError.rateLimited(retryAfter: nil))
        await startLeg(0); await arrive()
        await waitUntil { self.model.matchBlockedUntil != nil }
        XCTAssertEqual(model.nextOffer?.legIndex, 2); XCTAssertNil(model.nextOffer?.platform)
        let calls = provider.totalCalls
        await model.trackNextOffer()                              // inside the cooldown: nothing is requested
        XCTAssertEqual(provider.totalCalls, calls)
    }

    func testNoPlannerMeansNoPlanFlow() async {
        let plain = makeModel(withPlanner: false)
        XCTAssertFalse(plain.hasPlanner)
        plain.setPlanFrom(directory.station(crs: "WAT")); plain.setPlanTo(directory.station(crs: "BSK"))
        XCTAssertFalse(plain.canSearchPlans)
        await plain.searchPlans()
        XCTAssertEqual(plain.planState, .idle)
        XCTAssertTrue(planner.calls.isEmpty)
    }

    // MARK: Review fixes

    func testAnExpiredRecordOnRelaunchStillShowsTheNextTrainOffer() async {
        await startLeg(0)
        await waitUntil { self.active.load() != nil }
        let relaunched = makeModel()                              // killed mid-leg-1
        XCTAssertNil(relaunched.nextOffer)                        // the active record hides it for now
        clock.tick(advancing: 3600)                               // past the alarm: the resume is dropped
        await relaunched.resumeIfNeeded()
        XCTAssertNil(active.load())
        XCTAssertEqual(relaunched.nextOffer?.legIndex, 2)
    }

    /// Arrives on leg 1 with the next train's lookup held open at the gate and answering 429 when released.
    private func arriveWithAHeldRateLimitedLookup() async -> (AsyncGate, Task<Void, Never>?, Int) {
        await startLeg(0)
        let gate = AsyncGate()
        provider.detailGate = gate
        provider.details["BBB:2026-09-13"] = .failure(ProviderError.rateLimited(retryAfter: nil))
        await arrive()
        await waitUntil { self.provider.detailCalls.contains { $0.hasPrefix("BBB") } }
        return (gate, model.platformFillTask, provider.totalCalls)
    }

    func testAnInvalidatedLookupByImOffWritesNothingAndStartsNoCooldown() async {
        let (gate, fill, calls) = await arriveWithAHeldRateLimitedLookup()
        await model.imOff()
        await gate.open(); await fill?.value
        XCTAssertNil(model.nextOffer)
        XCTAssertNil(model.matchBlockedUntil)                    // the late 429 is not allowed to start a cooldown
        XCTAssertTrue(model.canTrackLeg(now: clock.now()))
        XCTAssertEqual(provider.totalCalls, calls)
    }

    func testAnInvalidatedLookupByDismissStartsNoCooldown() async {
        let (gate, fill, calls) = await arriveWithAHeldRateLimitedLookup()
        model.dismissOffer()
        await gate.open(); await fill?.value
        XCTAssertNil(model.matchBlockedUntil)
        XCTAssertTrue(model.canTrackLeg(now: clock.now()))
        XCTAssertEqual(provider.totalCalls, calls)
    }

    func testASuccessfulTrackInvalidatesTheHeldLookup() async {
        await startLeg(0)
        let gate = AsyncGate()
        provider.detailGate = gate
        var withPlatform = PlanServices.service(for: legB, id: "BBB:2026-09-13", directory: directory)
        withPlatform = ServiceBuilder.replacing(withPlatform, stopAt: 0, with: { var s = withPlatform.journey.stops[0]; s.platform = "3"; return s }())
        // The lookup is the first caller (it gets the 429), the Track is the second (it gets the service).
        provider.detailSequence["BBB:2026-09-13"] = [.failure(ProviderError.rateLimited(retryAfter: nil)), .success(withPlatform)]
        await arrive()
        await waitUntil { self.provider.detailCalls.contains { $0.hasPrefix("BBB") } }
        let fill = model.platformFillTask
        model.returnHome()
        let track = Task { await model.trackLeg(journey, legIndex: 2) }
        await waitUntil { self.provider.detailCalls.filter { $0.hasPrefix("BBB") }.count == 2 }
        await gate.open(); await track.value; await fill?.value
        XCTAssertEqual(model.phase, .confirming)
        XCTAssertNil(model.matchBlockedUntil)                    // the invalidated lookup's 429 did not start a cooldown
        XCTAssertEqual(provider.detailCalls.filter { $0.hasPrefix("BBB") }.count, 2)
    }

    func testARateLimitInAStillValidLookupStartsTheCooldown() async {
        provider.details["BBB:2026-09-13"] = .failure(ProviderError.rateLimited(retryAfter: 90))
        await startLeg(0); await arrive()
        await model.platformFillTask?.value
        XCTAssertNotNil(model.matchBlockedUntil)
        XCTAssertFalse(model.canTrackLeg(now: clock.now()))
        clock.tick(advancing: 60)
        XCTAssertFalse(model.canTrackLeg(now: clock.now()))      // Retry-After 90 beats the 20 s default
    }

    func testTheLookupDoesNothingWhileATrackMatchIsInFlight() async {
        await startLeg(0)
        let gate = AsyncGate()
        provider.detailGate = gate
        await arrive()                                            // queues the lookup; it has not run yet
        model.returnHome()
        let opener = Task {
            await self.waitUntil { self.provider.detailCalls.contains { $0.hasPrefix("BBB") } }
            await gate.open()
        }
        await model.trackLeg(journey, legIndex: 2)               // holds isMatching while the queued lookup starts
        await opener.value
        XCTAssertEqual(model.phase, .confirming)
        XCTAssertEqual(provider.detailCalls.filter { $0.hasPrefix("BBB") }.count, 1)     // the Track's call only
    }

    func testALatePlatformIsNotWrittenToADifferentOfferWithTheSameIndex() async {
        await startLeg(0)
        let gate = AsyncGate()
        provider.detailGate = gate
        var withPlatform = PlanServices.service(for: legB, id: "BBB:2026-09-13", directory: directory)
        withPlatform = ServiceBuilder.replacing(withPlatform, stopAt: 0, with: { var s = withPlatform.journey.stops[0]; s.platform = "3"; return s }())
        provider.details["BBB:2026-09-13"] = .success(withPlatform)
        await arrive()
        await waitUntil { self.provider.detailCalls.contains { $0.hasPrefix("BBB") } }
        let fill = model.platformFillTask
        let other = PlanFixtures.journey(.train(legA), PlanFixtures.change("WOK", 9), .train(legB), PlanFixtures.change("BSK", 5),
                                         .train(TrainLeg(from: "BSK", to: "RDG", departure: ServiceBuilder.time("09:00:00"), arrival: ServiceBuilder.time("09:40:00"),
                                                         operatorName: "SWR", headsign: "", tripId: "20260913_09:00_gb-national-rail_CCC_1")))
        planning_progressReplace(PlanProgress(journey: other, nextLegIndex: 2))   // same index 2, different journey
        model.reloadPlanStores()
        XCTAssertNotEqual(model.nextOffer?.journey.id, journey.id)
        await gate.open(); await fill?.value
        XCTAssertEqual(model.nextOffer?.legIndex, 2)
        XCTAssertNil(model.nextOffer?.platform)
    }
    private func planning_progressReplace(_ p: PlanProgress) { progress.save(p) }

    func testBackToSelectingRestoresThePreTrackPairAndTheOffer() async {
        model.selectFrom(directory.station(crs: "RDG")); model.selectTo(directory.station(crs: "PAD"))
        await startLeg(0); await arrive()
        model.returnHome()
        await model.trackNextOffer()
        XCTAssertEqual(model.phase, .confirming); XCTAssertNil(model.nextOffer)
        model.backToSelecting()
        XCTAssertEqual(model.phase, .selecting)
        XCTAssertEqual(model.from?.id, "RDG"); XCTAssertEqual(model.to?.id, "PAD")
        XCTAssertNil(model.followed)
        XCTAssertEqual(model.nextOffer?.legIndex, 2)
    }

    func testTrackLegIsIgnoredWhileTrackingAndRinging() async {
        await startLeg(0)
        XCTAssertEqual(model.phase, .tracking)
        let calls = provider.totalCalls
        await model.trackLeg(journey, legIndex: 2)
        XCTAssertEqual(provider.totalCalls, calls); XCTAssertEqual(model.followedLegIndex, 0)
        model.alarmRang()
        XCTAssertEqual(model.phase, .ringing)
        await model.trackLeg(journey, legIndex: 2)
        XCTAssertEqual(provider.totalCalls, calls); XCTAssertEqual(model.followedLegIndex, 0)
    }

    func testALateMatchIsDroppedWhenThePhaseChangedDuringTheAwait() async {
        let gate = AsyncGate()
        provider.detailGate = gate
        let first = Task { await model.trackLeg(journey, legIndex: 0) }
        await waitUntil { self.model.isMatching }
        await model.imOff()                                       // phase is now .ended
        await gate.open(); await first.value
        XCTAssertEqual(model.phase, .ended(.imOff))
        XCTAssertNil(model.confirm); XCTAssertNil(model.followed)
        XCTAssertFalse(model.isMatching)
    }

    // MARK: Fix round 1

    func testAMatchInFlightCannotOpenConfirmingAfterImOffAndReturnHome() async {
        let gate = AsyncGate()
        provider.detailGate = gate
        let first = Task { await model.trackLeg(journey, legIndex: 0) }
        await waitUntil { self.model.isMatching }
        await model.imOff(); model.returnHome()
        XCTAssertEqual(model.phase, .selecting)
        await gate.open(); await first.value
        XCTAssertEqual(model.phase, .selecting)
        XCTAssertNil(model.confirm); XCTAssertNil(model.followed)
        XCTAssertFalse(model.isMatching)
    }

    func testChangingThePairOnAFollowedConfirmSheetBringsTheOfferBack() async {
        await startLeg(0); await arrive()
        model.returnHome()
        await model.trackNextOffer()
        XCTAssertEqual(model.phase, .confirming); XCTAssertNil(model.nextOffer)
        model.selectFrom(directory.station(crs: "RDG"))
        XCTAssertEqual(model.phase, .selecting)
        XCTAssertEqual(model.nextOffer?.legIndex, 2)
    }
}
