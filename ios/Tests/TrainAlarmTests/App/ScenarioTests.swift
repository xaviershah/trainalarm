#if DEBUG
import XCTest
@testable import TrainAlarm

@MainActor
final class ScenarioTests: XCTestCase {
    private let json = #"[{"crs":"KGX","name":"London Kings Cross","lat":51.5309,"lon":-0.1233},{"crs":"PBO","name":"Peterborough","lat":52.5748,"lon":-0.2504},{"crs":"EDB","name":"Edinburgh","lat":55.9521,"lon":-3.1894}]"#
    private var suite = ""
    private var settings: SettingsStore!

    override func setUp() { suite = "scenario-test-\(UUID().uuidString)" }
    override func tearDown() { UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite) }

    private func make(for scenario: Scenario? = nil) throws -> (SessionModel, StationDirectory, FakeClock) {
        let directory = try StationDirectory.parse(Data(json.utf8))
        let clock = FakeClock(start: Date(timeIntervalSince1970: 1_783_000_000))
        settings = SettingsStore(defaults: UserDefaults(suiteName: suite)!)
        let provider = DemoProvider(clock: clock, underway: scenario?.trainIsUnderway ?? false, atStop: scenario?.trainIsAtStop ?? false,
                                    long: scenario?.usesLongRoute ?? false)
        let model = SessionModel(provider: provider, scheduler: NoopAlarmScheduler(), directory: directory,
                                 location: FakeLocationSource(), clock: clock, permissions: DemoPermissions(),
                                 settings: settings)
        return (model, directory, clock)
    }

    private func makePlanning(_ scenario: Scenario) throws -> (SessionModel, StationDirectory, PlanningDependencies) {
        let directory = try StationDirectory.parse(Data(json.utf8))
        let clock = FakeClock(start: Date(timeIntervalSince1970: 1_783_000_000))
        settings = SettingsStore(defaults: UserDefaults(suiteName: suite)!)
        let planning = DemoPlanning.make(directory: directory, now: { clock.now() }, scenario: scenario)
        let model = SessionModel(provider: DemoProvider(clock: clock), scheduler: NoopAlarmScheduler(), directory: directory,
                                 location: FakeLocationSource(), clock: clock, permissions: DemoPermissions(),
                                 settings: settings, planning: planning)
        return (model, directory, planning)
    }

    private func run(_ scenario: Scenario) async throws -> (SessionModel, Date) {
        let (model, directory, clock) = try make(for: scenario)
        await scenario.apply(to: model, settings: settings, directory: directory, now: clock.now())
        return (model, clock.now())
    }

    func testTheLaunchArgumentNamesAScenario() {
        XCTAssertEqual(Scenario.from(arguments: ["app", "-scenario", "tracking-late"]), .trackingLate)
        XCTAssertEqual(Scenario.from(arguments: ["-scenario", "feed-lost"]), .feedLost)
        XCTAssertNil(Scenario.from(arguments: ["-scenario", "nonsense"]))
        XCTAssertNil(Scenario.from(arguments: ["-scenario"]))
        XCTAssertNil(Scenario.from(arguments: []))
    }

    func testEveryScenarioNameRoundTrips() {
        for scenario in Scenario.allCases { XCTAssertEqual(Scenario(rawValue: scenario.rawValue), scenario) }
        XCTAssertEqual(Scenario.allCases.count, 20)   // 14 original + 6 plan scenarios
    }

    func testDemoBoardHasThreeTrainsOneCancelledAndOnlyFromKingsCross() async throws {
        let clock = FakeClock(start: Date(timeIntervalSince1970: 1_783_000_000))
        let provider = DemoProvider(clock: clock)
        let kgx = Station(id: "KGX", name: "London Kings Cross", latitude: 0, longitude: 0)
        let edb = Station(id: "EDB", name: "Edinburgh", latitude: 0, longitude: 0)
        let board = try await provider.departureBoard(station: kgx, from: clock.now(), callingAt: edb)
        XCTAssertEqual(board.count, 3)
        XCTAssertTrue(board[2].journey.stops[0].isCancelled)
        let none = try await provider.departureBoard(station: edb, from: clock.now(), callingAt: kgx)
        XCTAssertEqual(none, [])
        let details = try await provider.serviceDetails(serviceId: "demo-1", date: clock.now())
        XCTAssertEqual(details.journey.stops.count, 5)
    }

    func testHomeAndSettingsLeaveTheModelAlone() async throws {
        for scenario in [Scenario.home, .settings] {
            let (model, _) = try await run(scenario)
            XCTAssertEqual(model.phase, .selecting)
            XCTAssertNil(model.from)
        }
        XCTAssertTrue(Scenario.settings.opensSettings)
        XCTAssertFalse(Scenario.home.opensSettings)
    }

    func testBoardAndConfirmScenarios() async throws {
        let (boardModel, _) = try await run(.board)
        guard case .loaded(let services) = boardModel.board else { return XCTFail("board not loaded") }
        XCTAssertEqual(services.count, 3)
        let (confirmModel, _) = try await run(.confirm)
        XCTAssertEqual(confirmModel.phase, .confirming)
        XCTAssertEqual(confirmModel.confirm?.leadMinutes, 7)
        XCTAssertNotNil(confirmModel.alarmAt)
    }

    func testTheConfirmScenarioUsesAnOddLeadTimeAndTheTrackingScenariosKeepFifteen() async throws {
        let (confirmModel, _) = try await run(.confirm)
        XCTAssertEqual(confirmModel.confirm?.leadMinutes, 7)
        let (trackingModel, _) = try await run(.tracking)
        XCTAssertEqual(trackingModel.confirm?.leadMinutes, 15)
    }

    func testTheSettingsScenarioSetsTheDefaultLeadTimeToSeven() async throws {
        _ = try await run(.settings)
        XCTAssertEqual(settings.defaultLeadMinutes, 7)
    }

    func testTrackingScenariosShowTheirStates() async throws {
        let (tracking, _) = try await run(.tracking)
        XCTAssertEqual(tracking.phase, .tracking)
        XCTAssertEqual(tracking.display.delayMinutes, 0)
        await tracking.imOff()

        let (late, _) = try await run(.trackingLate)
        XCTAssertEqual(late.display.delayMinutes, 4)
        await late.imOff()

        let (cancelled, _) = try await run(.cancelled)
        XCTAssertTrue(cancelled.display.cancelled)
        await cancelled.imOff()

        let (dropped, _) = try await run(.dropped)
        XCTAssertTrue(dropped.display.destinationDropped)
        await dropped.imOff()

        let (feed, _) = try await run(.feedLost)
        XCTAssertTrue(feed.display.feedLost)
        XCTAssertNotNil(feed.display.lastGoodAt)
        await feed.imOff()

        let (unset, _) = try await run(.alarmNotSet)
        XCTAssertTrue(unset.display.alarmNotSet)
        await unset.imOff()
    }

    func testRingingAndEndedScenarios() async throws {
        let (ringing, _) = try await run(.ringing)
        XCTAssertEqual(ringing.phase, .ringing)
        await ringing.imOff()
        let (ended, _) = try await run(.ended)
        XCTAssertEqual(ended.phase, .ended(.arrived))
    }

    func testDemoSpeedArgument() {
        XCTAssertEqual(Scenario.speed(from: ["app", "-demo-speed", "60"]), 60)
        XCTAssertEqual(Scenario.speed(from: ["app"]), 1)
        XCTAssertEqual(Scenario.speed(from: ["-demo-speed"]), 1)
        XCTAssertEqual(Scenario.speed(from: ["-demo-speed", "0"]), 1)
        XCTAssertEqual(Scenario.speed(from: ["-demo-speed", "fast"]), 1)
    }

    func testDemoClockRunsFasterThanTheWallClock() async throws {
        let clock = DemoClock(speed: 60)
        let before = clock.now()
        try await Task.sleep(nanoseconds: 100_000_000)
        XCTAssertGreaterThan(clock.now().timeIntervalSince(before), 3)   // 0.1 s of wall time is 6 s of demo time
    }

    func testDemoClockSleepIsShortenedBySpeed() async throws {
        let start = Date()
        try await DemoClock(speed: 60).sleep(for: 6)   // 0.1 s of wall time
        XCTAssertLessThan(Date().timeIntervalSince(start), 1.0)
    }

    func testDemoAlarmRingsWhenTheClockReachesTheFireTime() async throws {
        let clock = FakeClock(start: Date(timeIntervalSince1970: 1_000))
        var rang = 0
        let scheduler = DemoAlarmScheduler(clock: clock) { rang += 1 }
        try await scheduler.schedule(fireAt: clock.now().addingTimeInterval(30))
        await clock.waitForSleepCount(1)
        XCTAssertEqual(rang, 0)
        clock.tick(advancing: 30)
        for _ in 0..<2000 where rang == 0 { try await Task.sleep(nanoseconds: 1_000_000) }
        XCTAssertEqual(rang, 1)
    }

    func testCancellingTheDemoAlarmStopsItRinging() async throws {
        let clock = FakeClock(start: Date(timeIntervalSince1970: 1_000))
        var rang = 0
        let scheduler = DemoAlarmScheduler(clock: clock) { rang += 1 }
        try await scheduler.schedule(fireAt: clock.now().addingTimeInterval(30))
        await clock.waitForSleepCount(1)
        await scheduler.cancel()
        clock.tick(advancing: 30)
        try await Task.sleep(nanoseconds: 50_000_000)
        XCTAssertEqual(rang, 0)
    }

    func testDemoTimesDoNotMoveWhenTheClockDoes() async throws {
        let clock = FakeClock(start: Date(timeIntervalSince1970: 1_783_000_000))
        let provider = DemoProvider(clock: clock)
        let first = try await provider.serviceDetails(serviceId: "demo-1", date: clock.now())
        clock.tick(advancing: 120)
        let second = try await provider.serviceDetails(serviceId: "demo-1", date: clock.now())
        XCTAssertEqual(first.journey.stops.map(\.scheduledDeparture), second.journey.stops.map(\.scheduledDeparture))
    }

    func testDemoBoardPlatforms() async throws {
        let clock = FakeClock(start: Date(timeIntervalSince1970: 1_783_000_000))
        let board = try await DemoProvider(clock: clock).departureBoard(
            station: Station(id: "KGX", name: "London Kings Cross", latitude: 0, longitude: 0), from: clock.now(), callingAt: nil)
        XCTAssertEqual(board.map { $0.journey.stops[0].platform }, ["4", "0", nil])
    }

    func testAnUnderwayDemoTrainShowsTheRouteTimelinePartWayAlong() async throws {
        let clock = FakeClock(start: Date(timeIntervalSince1970: 1_783_000_000))
        let details = try await DemoProvider(clock: clock, underway: true).serviceDetails(serviceId: "demo-1", date: clock.now())
        let timeline = try XCTUnwrap(RouteTimeline.make(stops: details.journey.stops, from: "KGX", to: "EDB", now: clock.now()))
        XCTAssertEqual(timeline.rows.first?.state, .passed)
        XCTAssertEqual(timeline.rows.last?.state, .upcoming)
        let next = try XCTUnwrap(timeline.rows.first { $0.state == .next || $0.state == .atStop })
        XCTAssertGreaterThan(next.index, 0)
        XCTAssertTrue(timeline.rows.prefix(next.index).allSatisfy { $0.state == .passed })
        XCTAssertTrue(Scenario.tracking.trainIsUnderway)
        XCTAssertFalse(Scenario.confirm.trainIsUnderway)
    }

    func testTheLongVariantHasAtLeastNineStopsAndKeepsKingsCrossAndEdinburgh() async throws {
        let clock = FakeClock(start: Date(timeIntervalSince1970: 1_783_000_000))
        let details = try await DemoProvider(clock: clock, long: true).serviceDetails(serviceId: "demo-1", date: clock.now())
        let ids = details.journey.stops.map(\.station.id)
        XCTAssertGreaterThanOrEqual(ids.count, 9)
        XCTAssertEqual(ids.first, "KGX")
        XCTAssertEqual(ids.last, "EDB")
        let (model, _) = try await run(.trackingLong)
        XCTAssertEqual(model.phase, .tracking)
        XCTAssertTrue(Scenario.trackingLong.trainIsUnderway)
        XCTAssertTrue(Scenario.trackingLong.usesLongRoute)
        XCTAssertFalse(Scenario.tracking.usesLongRoute)
        await model.imOff()
    }

    func testIntermediateStopsDwellAndTheDefaultRouteIsStillFiveStops() async throws {
        let clock = FakeClock(start: Date(timeIntervalSince1970: 1_783_000_000))
        let stops = try await DemoProvider(clock: clock).serviceDetails(serviceId: "demo-1", date: clock.now()).journey.stops
        XCTAssertEqual(stops.count, 5)
        for stop in stops.dropFirst().dropLast() {
            let dwell = try XCTUnwrap(stop.scheduledDeparture).timeIntervalSince(try XCTUnwrap(stop.scheduledArrival))
            XCTAssertTrue((120...180).contains(dwell), "dwell \(dwell)")
        }
    }

    func testTheAtStopScenarioSitsAtAnIntermediateStop() async throws {
        let clock = FakeClock(start: Date(timeIntervalSince1970: 1_783_000_000))
        let provider = DemoProvider(clock: clock, atStop: true)
        let details = try await provider.serviceDetails(serviceId: "demo-1", date: clock.now())
        let timeline = try XCTUnwrap(RouteTimeline.make(stops: details.journey.stops, from: "KGX", to: "EDB", now: clock.now()))
        guard case .atStop(let row) = timeline.position else { return XCTFail("not at a stop: \(timeline.position)") }
        XCTAssertEqual(row.state, .atStop)
        XCTAssertEqual(row.stop.station.id, "PBO")
        XCTAssertTrue(row.stop.hasArrived)
        XCTAssertTrue(Scenario.trackingAtStop.trainIsUnderway)
        XCTAssertTrue(Scenario.trackingAtStop.trainIsAtStop)
        let (model, _) = try await run(.trackingAtStop)
        XCTAssertEqual(model.phase, .tracking)
        await model.imOff()
    }

    func testTheUnderwayScenarioMarksPassedStopsArrivedAndStillHasANextStop() async throws {
        let clock = FakeClock(start: Date(timeIntervalSince1970: 1_783_000_000))
        let details = try await DemoProvider(clock: clock, underway: true).serviceDetails(serviceId: "demo-1", date: clock.now())
        let stops = details.journey.stops
        XCTAssertFalse(stops[0].hasArrived)
        XCTAssertTrue(stops[1].hasArrived)
        XCTAssertFalse(stops[2].hasArrived)
        let timeline = try XCTUnwrap(RouteTimeline.make(stops: stops, from: "KGX", to: "EDB", now: clock.now()))
        XCTAssertEqual(timeline.rows.first { $0.state != .passed }?.state, .next)
    }

    private static let planScenarios: [Scenario] = [.plan, .planResults, .planDetail, .planEmpty, .planError, .planNext]

    func testThePlanScenariosParseAndOnlyTheyUseAPlanner() {
        for scenario in Self.planScenarios {
            XCTAssertEqual(Scenario.from(arguments: ["-scenario", scenario.rawValue]), scenario)
            XCTAssertTrue(scenario.usesPlanner, scenario.rawValue)
        }
        XCTAssertEqual(Scenario.planResults.rawValue, "plan-results")
        let old = Scenario.allCases.filter { !Self.planScenarios.contains($0) }
        XCTAssertEqual(old.count, 14)
        XCTAssertTrue(old.allSatisfy { !$0.usesPlanner })
    }

    func testPlanScenarioSeedsTheStores() async throws {
        let (model, directory, planning) = try makePlanning(.plan)
        await Scenario.plan.apply(to: model, settings: settings, directory: directory, now: Date(), planning: planning)
        XCTAssertEqual(model.saved.count, 1)
        XCTAssertEqual(model.recents.count, 2)
        XCTAssertEqual(model.planFrom?.id, "KGX")
        XCTAssertEqual(model.planTo?.id, "EDB")
    }

    func testPlanResultsScenarioLeavesFiveJourneysAndNoActiveJourney() async throws {
        let (model, directory, planning) = try makePlanning(.planResults)
        await Scenario.planResults.apply(to: model, settings: settings, directory: directory, now: Date(), planning: planning)
        guard case .loaded(let journeys, _, _) = model.planState else { return XCTFail("\(model.planState)") }
        XCTAssertEqual(journeys.count, 5)
        XCTAssertEqual(model.phase, .selecting)
    }

    func testPlanDetailScenarioSelectsAChangeJourney() async throws {
        let (model, directory, planning) = try makePlanning(.planDetail)
        await Scenario.planDetail.apply(to: model, settings: settings, directory: directory, now: Date(), planning: planning)
        XCTAssertEqual(model.selectedJourney?.changes, 1)
    }

    func testPlanNextScenarioShowsTheOffer() async throws {
        let (model, directory, planning) = try makePlanning(.planNext)
        await Scenario.planNext.apply(to: model, settings: settings, directory: directory, now: Date(), planning: planning)
        XCTAssertNotNil(model.nextOffer)
    }

    func testPlanEmptyAndPlanErrorScenarios() async throws {
        let (m1, d1, p1) = try makePlanning(.planEmpty)
        await Scenario.planEmpty.apply(to: m1, settings: settings, directory: d1, now: Date(), planning: p1)
        XCTAssertEqual(m1.planState, .empty)
        let (m2, d2, p2) = try makePlanning(.planError)
        await Scenario.planError.apply(to: m2, settings: settings, directory: d2, now: Date(), planning: p2)
        if case .failed = m2.planState {} else { XCTFail("\(m2.planState)") }
    }

    func testEveryScenarioLandsOnItsTab() async throws {
        let expected: [Scenario: AppTab] = [
            .home: .plan, .board: .plan, .confirm: .plan,
            .tracking: .journey, .trackingLate: .journey, .trackingAtStop: .journey, .trackingLong: .journey,
            .cancelled: .journey, .dropped: .journey, .feedLost: .journey, .alarmNotSet: .journey,
            .ringing: .journey, .ended: .journey, .settings: .settings,
            .plan: .plan, .planResults: .plan, .planDetail: .plan, .planEmpty: .plan, .planError: .plan, .planNext: .plan,
        ]
        XCTAssertEqual(Set(expected.keys), Set(Scenario.allCases), "give every scenario a tab")
        for scenario in Scenario.allCases {
            let (model, _) = try await run(scenario)
            let navigation = NavigationModel()
            navigation.launched(phase: model.phase, opensSettings: scenario.opensSettings)
            XCTAssertEqual(navigation.tabs.selected, expected[scenario], "scenario \(scenario.rawValue)")
        }
    }
}
#endif
