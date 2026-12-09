import XCTest
@testable import TrainAlarm

/// `SessionModel.resumeIfNeeded()`: the rules, the failure cases and the races (spec "Resume").
@MainActor
final class SessionModelResumeTests: XCTestCase {
    struct Harness {
        let model: SessionModel
        let provider: SessionModelTests.ScriptedProvider
        let scheduler: FakeAlarmScheduler
        let clock: FakeClock
        let permissions: SessionModelTests.FakePermissions
        let journeys: InMemoryActiveJourneyStore
        let control: SessionModelNearestTests.FakeLocationControl
        let wat: Station
        let bsk: Station
    }

    private let directoryJSON = #"[{"crs":"WAT","name":"London Waterloo","lat":51.5031,"lon":-0.1132},{"crs":"WOK","name":"Woking","lat":51.3189,"lon":-0.5569},{"crs":"BSK","name":"Basingstoke","lat":51.2686,"lon":-1.0872}]"#
    private var suite = ""

    override func setUp() { suite = "resume-test-\(UUID().uuidString)" }
    override func tearDown() { UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite) }

    private func t(_ hhmmss: String) -> Date { ServiceBuilder.time(hhmmss) }

    private func record(alarmAt: String = "08:37:00", eta: String? = "08:52:00", serviceId: String = ServiceBuilder.happyPathId,
                        destination: String = "BSK") -> ActiveJourneyRecord {
        ActiveJourneyRecord(serviceId: serviceId, boardingId: "WAT", destinationId: destination, leadMinutes: 15,
                            alarmAt: t(alarmAt), eta: eta.map(t))
    }

    private func makeHarness(now: String = "08:00:00", saved: ActiveJourneyRecord? = nil,
                             directoryJSON override: String? = nil) throws -> Harness {
        let directory = try StationDirectory.parse(Data((override ?? directoryJSON).utf8))
        let provider = SessionModelTests.ScriptedProvider()
        let scheduler = FakeAlarmScheduler()
        let clock = FakeClock(start: t(now))
        let permissions = SessionModelTests.FakePermissions()
        let journeys = InMemoryActiveJourneyStore(saved)
        let control = SessionModelNearestTests.FakeLocationControl()
        let model = SessionModel(provider: provider, scheduler: scheduler, directory: directory,
                                 location: FakeLocationSource(), clock: clock, permissions: permissions,
                                 settings: SettingsStore(defaults: UserDefaults(suiteName: suite)!),
                                 locationControl: control, activeJourneys: journeys)
        return Harness(model: model, provider: provider, scheduler: scheduler, clock: clock, permissions: permissions,
                       journeys: journeys, control: control,
                       wat: try XCTUnwrap(directory.station(crs: "WAT")), bsk: try XCTUnwrap(directory.station(crs: "BSK")))
    }

    private func waitUntil(_ condition: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async {
        for _ in 0..<2000 {
            if condition() { return }
            try? await Task.sleep(nanoseconds: 1_000_000)
        }
        XCTFail("timed out", file: file, line: line)
    }

    // MARK: Happy path

    func testAResumeRestoresTheTrackingSession() async throws {
        let h = try makeHarness(saved: record())
        await h.model.resumeIfNeeded()
        XCTAssertEqual(h.model.phase, .tracking)
        XCTAssertEqual(h.model.from?.id, "WAT")
        XCTAssertEqual(h.model.to?.id, "BSK")
        XCTAssertEqual(h.model.confirm?.leadMinutes, 15)
        XCTAssertEqual(h.model.display.eta, t("08:52:00"))
        XCTAssertEqual(h.model.display.scheduledArrival, t("08:47:00"))
        XCTAssertEqual(h.model.display.alarmAt, t("08:37:00"))
        XCTAssertFalse(h.model.display.locationOff)
        XCTAssertEqual(h.control.journeyStarted, 1)
        XCTAssertEqual(h.permissions.requested, [], "resume never prompts")
        XCTAssertEqual(h.journeys.load(), record(), "the record stays while the journey runs")
        await h.clock.waitForSleepCount(1)
        await h.model.imOff()
    }

    func testAResumeWiresLiveStopsFromTheFreshSnapshotAndKeepsThemLive() async throws {
        let h = try makeHarness(saved: record())
        await h.model.resumeIfNeeded()
        XCTAssertEqual(h.model.liveStops, ServiceBuilder.happyPath().journey.stops)
        await h.clock.waitForSleepCount(1)
        let refreshed = ServiceBuilder.happyPath(destinationEstimate: "08:57:00")
        h.provider.details = .success(refreshed)
        h.clock.tick(advancing: 60)
        await waitUntil { h.model.liveStops == refreshed.journey.stops }
        await h.model.imOff()
    }

    func testResumeWithLocationNotGrantedStartsNoLocationAndWarns() async throws {
        let h = try makeHarness(saved: record())
        h.permissions.statuses[.location] = .notDetermined
        await h.model.resumeIfNeeded()
        XCTAssertEqual(h.model.phase, .tracking)
        XCTAssertEqual(h.control.journeyStarted, 0)
        XCTAssertTrue(h.model.display.locationOff)
        XCTAssertEqual(h.permissions.requested, [])
        await h.clock.waitForSleepCount(1)
        await h.model.imOff()
    }

    // MARK: Rules 1 and 2

    func testARecordOlderThanTheEtaPlusAnHourIsClearedAndIgnored() async throws {
        let h = try makeHarness(now: "09:53:00", saved: record())     // eta 08:52 + 1 h = 09:52
        await h.model.resumeIfNeeded()
        XCTAssertEqual(h.model.phase, .selecting)
        XCTAssertNil(h.journeys.load())
        XCTAssertEqual(h.control.stopped, 1)
        XCTAssertEqual(h.scheduler.attempts, [])
    }

    func testARecordWithNoEtaExpiresAnHourAfterTheAlarmTime() async throws {
        let stale = try makeHarness(now: "09:38:00", saved: record(eta: nil))   // alarm 08:37 + 1 h = 09:37
        await stale.model.resumeIfNeeded()
        XCTAssertNil(stale.journeys.load())
        XCTAssertEqual(stale.model.phase, .selecting)
    }

    func testARecordJustInsideTheExpiryWindowIsNotExpiredByRuleOne() async throws {
        // Past the alarm time (rule 2 clears it) but inside eta + 1 h: it is rule 2 that acts, with no fetch.
        let h = try makeHarness(now: "09:00:00", saved: record())
        await h.model.resumeIfNeeded()
        XCTAssertNil(h.journeys.load())
        XCTAssertEqual(h.model.phase, .selecting)
    }

    func testAnAlarmTimeThatHasPassedIsClearedWithoutRingingAgain() async throws {
        let h = try makeHarness(now: "08:37:00", saved: record())      // alarmAt <= now
        await h.model.resumeIfNeeded()
        XCTAssertEqual(h.model.phase, .selecting)
        XCTAssertNil(h.journeys.load())
        XCTAssertEqual(h.scheduler.attempts, [])
        XCTAssertEqual(h.control.stopped, 1)
    }

    func testNoRecordStopsLocationAndStaysHome() async throws {
        let h = try makeHarness()
        await h.model.resumeIfNeeded()
        XCTAssertEqual(h.model.phase, .selecting)
        XCTAssertEqual(h.control.stopped, 1)
        XCTAssertEqual(h.control.journeyStarted, 0)
    }

    // MARK: Failure cases keep the record

    func testAFailedFetchKeepsTheRecordAndStaysHome() async throws {
        let h = try makeHarness(saved: record())
        h.provider.details = .failure(ProviderError.network("offline"))
        await h.model.resumeIfNeeded()
        XCTAssertEqual(h.model.phase, .selecting)
        XCTAssertEqual(h.journeys.load(), record())
        XCTAssertEqual(h.control.journeyStarted, 0)
        XCTAssertFalse(h.model.isResuming)
    }

    func testARateLimitedFetchKeepsTheRecordAndStaysHome() async throws {
        let h = try makeHarness(saved: record())
        h.provider.details = .failure(ProviderError.rateLimited(retryAfter: 30))
        await h.model.resumeIfNeeded()
        XCTAssertEqual(h.model.phase, .selecting)
        XCTAssertEqual(h.journeys.load(), record())
    }

    func testAnHttp429FetchKeepsTheRecordAndStaysHome() async throws {
        let h = try makeHarness(saved: record())
        h.provider.details = .failure(ProviderError.http(429))
        await h.model.resumeIfNeeded()
        XCTAssertEqual(h.model.phase, .selecting)
        XCTAssertEqual(h.journeys.load(), record())
    }

    func testAnUnexpectedErrorKeepsTheRecordAndStaysHome() async throws {
        struct Boom: Error {}
        let h = try makeHarness(saved: record())
        h.provider.details = .failure(Boom())
        await h.model.resumeIfNeeded()
        XCTAssertEqual(h.model.phase, .selecting)
        XCTAssertEqual(h.journeys.load(), record())
        XCTAssertFalse(h.model.isResuming)
        XCTAssertEqual(h.control.journeyStarted, 0)
    }

    func testAStationMissingFromTheDirectoryKeepsTheRecordAndStaysHome() async throws {
        let h = try makeHarness(saved: record(destination: "XXX"))
        await h.model.resumeIfNeeded()
        XCTAssertEqual(h.model.phase, .selecting)
        XCTAssertEqual(h.journeys.load(), record(destination: "XXX"))
        XCTAssertEqual(h.control.journeyStarted, 0)
    }

    // MARK: The armed alarm is left alone

    func testAnUnchangedEtaMakesNoSchedulerCall() async throws {
        let h = try makeHarness(saved: record())
        await h.model.resumeIfNeeded()
        await h.clock.waitForSleepCount(1)
        XCTAssertEqual(h.scheduler.attempts, [])
        await h.model.imOff()
    }

    func testAShiftedEtaSchedulesOnceAndUpdatesTheRecord() async throws {
        let h = try makeHarness(saved: record())
        h.provider.details = .success(ServiceBuilder.happyPath(destinationEstimate: "09:07:00"))   // 15 min later
        await h.model.resumeIfNeeded()
        await h.clock.waitForSleepCount(1)
        XCTAssertEqual(h.scheduler.attempts, [t("08:52:00")])
        await waitUntil { h.journeys.load()?.alarmAt == self.t("08:52:00") }
        await h.model.imOff()
    }

    // MARK: Races

    private func gatedHarness(saved: ActiveJourneyRecord?) throws -> (SessionModel, SessionModelTests.GatedProvider, InMemoryActiveJourneyStore, FakeClock) {
        let directory = try StationDirectory.parse(Data(directoryJSON.utf8))
        let provider = SessionModelTests.GatedProvider()
        let clock = FakeClock(start: t("08:00:00"))
        let journeys = InMemoryActiveJourneyStore(saved)
        let model = SessionModel(provider: provider, scheduler: FakeAlarmScheduler(), directory: directory,
                                 location: FakeLocationSource(), clock: clock,
                                 permissions: SessionModelTests.FakePermissions(),
                                 settings: SettingsStore(defaults: UserDefaults(suiteName: suite)!),
                                 activeJourneys: journeys)
        return (model, provider, journeys, clock)
    }

    func testASecondResumeWhileOneIsInFlightDoesNothing() async throws {
        let (model, provider, _, clock) = try gatedHarness(saved: record())
        let first = Task { await model.resumeIfNeeded() }
        await provider.waitForDetailCalls(1)
        XCTAssertTrue(model.isResuming)
        await model.resumeIfNeeded()           // returns at once
        XCTAssertEqual(provider.detailWaiters.count, 1)
        provider.detailWaiters[0].resume(returning: ServiceBuilder.happyPath())
        await first.value
        XCTAssertEqual(model.phase, .tracking)
        XCTAssertFalse(model.isResuming)
        await model.resumeIfNeeded()           // now not selecting: no-op, still one tracker
        XCTAssertEqual(provider.detailWaiters.count, 1)
        await clock.waitForSleepCount(1)
        await model.imOff()
    }

    func testImOffWithNoTrackerStillCancelsTheAlarmAndClearsTheRecord() async throws {
        let h = try makeHarness(saved: record())
        await h.model.imOff()
        XCTAssertEqual(h.scheduler.cancelCount, 1)
        XCTAssertNil(h.journeys.load())
        XCTAssertEqual(h.control.stopped, 1)
        XCTAssertEqual(h.model.phase, .ended(.imOff))
    }

    func testImOffDuringAnInFlightResumeLeavesNoTrackerAndNoRecord() async throws {
        let (model, provider, journeys, _) = try gatedHarness(saved: record())
        let resume = Task { await model.resumeIfNeeded() }
        await provider.waitForDetailCalls(1)
        await model.imOff()
        provider.detailWaiters[0].resume(returning: ServiceBuilder.happyPath())
        await resume.value
        XCTAssertEqual(model.phase, .ended(.imOff))
        XCTAssertNil(model.from, "the late resume result must not start a session")
        XCTAssertNil(journeys.load())
        XCTAssertFalse(model.isResuming)
    }

    func testReturnHomeDuringAResumeDropsTheResult() async throws {
        let (model, provider, journeys, _) = try gatedHarness(saved: record())
        let resume = Task { await model.resumeIfNeeded() }
        await provider.waitForDetailCalls(1)
        model.returnHome()
        provider.detailWaiters[0].resume(returning: ServiceBuilder.happyPath())
        await resume.value
        XCTAssertEqual(model.phase, .selecting)
        XCTAssertNil(model.from)
        XCTAssertEqual(journeys.load(), record(), "dropping the result does not delete the record")
        XCTAssertFalse(model.isResuming)
    }

    func testPickingAndChoosingAreIgnoredWhileResuming() async throws {
        let (model, provider, _, _) = try gatedHarness(saved: record())
        let directory = try StationDirectory.parse(Data(directoryJSON.utf8))
        let resume = Task { await model.resumeIfNeeded() }
        await provider.waitForDetailCalls(1)
        model.selectFrom(directory.station(crs: "WOK"))
        model.selectTo(directory.station(crs: "BSK"))
        XCTAssertNil(model.from)
        XCTAssertNil(model.to)
        XCTAssertFalse(model.canStart)
        await model.choose(ServiceBuilder.happyPath())
        XCTAssertEqual(provider.detailWaiters.count, 1, "choose made no request")
        provider.detailWaiters[0].resume(returning: ServiceBuilder.happyPath())
        await resume.value
        XCTAssertEqual(model.phase, .tracking)
        XCTAssertEqual(model.from?.id, "WAT")
        await model.imOff()
    }

    func testResumeRacingStartLeavesOneTracker() async throws {
        // Start is mid-prompt (phase .confirming) when the resume arrives: the resume does nothing.
        let h = try makeHarness(saved: record())
        h.provider.board = .success([ServiceBuilder.happyPath()])
        h.permissions.statuses[.alarm] = .notDetermined
        h.permissions.answers[.alarm] = .granted
        h.model.selectFrom(h.wat)
        h.model.selectTo(h.bsk)
        await h.model.loadBoard()
        guard case let .loaded(services) = h.model.board else { return XCTFail("board not loaded") }
        await h.model.choose(services[0])
        h.model.setLead(15)
        await h.model.start()
        await h.model.resumeIfNeeded()
        await h.clock.waitForSleepCount(1)
        XCTAssertEqual(h.model.phase, .tracking)
        XCTAssertEqual(h.scheduler.attempts.count, 1, "only the started session scheduled")
        await h.model.imOff()
    }

    func testResumeIsIgnoredWhenNotSelecting() async throws {
        let h = try makeHarness(saved: record())
        h.provider.board = .success([ServiceBuilder.happyPath()])
        h.model.selectFrom(h.wat)
        h.model.selectTo(h.bsk)
        await h.model.loadBoard()
        guard case let .loaded(services) = h.model.board else { return XCTFail("board not loaded") }
        await h.model.choose(services[0])
        XCTAssertEqual(h.model.phase, .confirming)
        await h.model.resumeIfNeeded()
        XCTAssertEqual(h.model.phase, .confirming)
        XCTAssertEqual(h.journeys.load(), record(), "nothing was cleared either")
        XCTAssertEqual(h.control.stopped, 0)
    }

    // MARK: After midnight

    func testAnEtaAfterMidnightResumes() async throws {
        let day: TimeInterval = 86400
        let midnightEta = t("00:20:00").addingTimeInterval(day)
        let service = ServiceBuilder.service(stops: [
            ServiceBuilder.stop("WAT"),
            Stop(station: ServiceBuilder.station("BSK"), scheduledArrival: midnightEta, scheduledDeparture: nil,
                 estimatedArrival: midnightEta, estimatedDeparture: nil, isArrivalCancelled: false,
                 isDepartureCancelled: false, displayAs: nil, hasArrived: false),
        ])
        let saved = ActiveJourneyRecord(serviceId: ServiceBuilder.happyPathId, boardingId: "WAT", destinationId: "BSK",
                                        leadMinutes: 15, alarmAt: t("00:05:00").addingTimeInterval(day), eta: midnightEta)
        let h = try makeHarness(now: "23:30:00", saved: saved)
        h.provider.details = .success(service)
        await h.model.resumeIfNeeded()
        XCTAssertEqual(h.model.phase, .tracking)
        XCTAssertEqual(h.model.display.eta, midnightEta)
        await h.clock.waitForSleepCount(1)
        XCTAssertEqual(h.scheduler.attempts, [])
        await h.model.imOff()
    }

    // MARK: App wiring

    private func environment(_ h: Harness, isDemo: Bool) -> AppEnvironment {
        AppEnvironment(model: h.model, settings: SettingsStore(defaults: UserDefaults(suiteName: suite)!),
                       liveDataSetUp: true, isDemo: isDemo, opensSettings: false, applyScenario: nil)
    }

    func testDemoModeNeverResumes() async throws {
        let h = try makeHarness(saved: record())
        await environment(h, isDemo: true).resumeJourneyIfReal()
        XCTAssertEqual(h.model.phase, .selecting)
        XCTAssertEqual(h.journeys.load(), record())
        XCTAssertEqual(h.control.stopped, 0)
    }

    func testRealModeResumesFromTheEnvironment() async throws {
        let h = try makeHarness(saved: record())
        await environment(h, isDemo: false).resumeJourneyIfReal()
        XCTAssertEqual(h.model.phase, .tracking)
        await h.clock.waitForSleepCount(1)
        await h.model.imOff()
    }
}
