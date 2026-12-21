import XCTest
@testable import TrainAlarm

final class PlanStoresTests: XCTestCase {
    private var suite = ""
    private var defaults: UserDefaults!
    private var clockNow = PlanFixtures.t0

    override func setUp() {
        suite = "plan-stores-\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suite)!
        clockNow = PlanFixtures.t0
    }
    override func tearDown() { UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite) }

    private func saved() -> UserDefaultsSavedJourneyStore { UserDefaultsSavedJourneyStore(defaults: defaults, now: { self.clockNow }) }
    private func minutes(_ n: Double) -> Date { PlanFixtures.t0.addingTimeInterval(n * 60) }

    // MARK: Saved (Upcoming)

    func testSavedKeepsSoonestFirstAndDedupesOnFirstDepartureAndTripIds() {
        let store = saved()
        store.add(PlanFixtures.direct(dep: minutes(120), id: "late"))
        store.add(PlanFixtures.direct(dep: minutes(60), id: "early"))
        store.add(PlanFixtures.direct(dep: minutes(60), id: "early"))      // the same journey twice
        XCTAssertEqual(store.load().map { $0.trainLegs[0].tripId }, ["early", "late"])
        store.add(PlanFixtures.direct(dep: minutes(60), id: "other"))      // same time, other trip: a different journey
        XCTAssertEqual(store.load().count, 3)
    }

    func testSavedCapIsTwentyAndEvictsTheLatestDeparting() {
        let store = saved()
        for i in 0..<20 { store.add(PlanFixtures.direct(dep: minutes(Double(60 + i)), id: "j\(i)")) }
        store.add(PlanFixtures.direct(dep: minutes(30), id: "sooner"))     // enters; the latest (j19) is evicted
        let ids = store.load().map { $0.trainLegs[0].tripId }
        XCTAssertEqual(ids.count, 20)
        XCTAssertEqual(ids.first, "sooner")
        XCTAssertFalse(ids.contains("j19"))
        store.add(PlanFixtures.direct(dep: minutes(900), id: "too-late"))  // later than everything kept: not kept
        XCTAssertFalse(store.load().map { $0.trainLegs[0].tripId }.contains("too-late"))
    }

    func testSavedDropsAJourneyFifteenMinutesAfterItsFirstDeparture() {
        let store = saved()
        store.add(PlanFixtures.direct(dep: minutes(60), id: "x"))
        clockNow = minutes(60 + 14.9)
        XCTAssertEqual(store.load().count, 1)
        clockNow = minutes(60 + 15)
        XCTAssertTrue(store.load().isEmpty)
    }

    func testSavedSurvivesARelaunchAndRemovesById() {
        let journey = PlanFixtures.withChange(dep: minutes(60))
        saved().add(journey)
        let relaunched = saved()
        XCTAssertEqual(relaunched.load(), [journey])
        relaunched.remove(id: journey.id)
        XCTAssertTrue(saved().load().isEmpty)
    }

    func testCorruptAndUnknownVersionDataLoadAsEmpty() {
        defaults.set(Data("not json".utf8), forKey: UserDefaultsSavedJourneyStore.key)
        XCTAssertTrue(saved().load().isEmpty)
        defaults.set(Data(#"{"v":2,"items":[]}"#.utf8), forKey: UserDefaultsSavedJourneyStore.key)
        XCTAssertTrue(saved().load().isEmpty)
        defaults.set(Data(#"{"v":1,"items":[{"legs":"nope"}]}"#.utf8), forKey: UserDefaultsSavedJourneyStore.key)
        XCTAssertTrue(saved().load().isEmpty)
        saved().add(PlanFixtures.direct(dep: minutes(60)))                  // and a bad value never blocks a later save
        XCTAssertEqual(saved().load().count, 1)
    }

    func testAJourneyRoundTripsThroughTheCoding() throws {
        let journey = PlanFixtures.withChange(dep: minutes(5))
        let decoded = try XCTUnwrap(PlanCoding.journey(PlanCoding.json(journey)))
        XCTAssertEqual(decoded, journey)
        XCTAssertNil(PlanCoding.journey(["legs": [] as [[String: Any]]]))
    }

    // MARK: Recent searches

    func testRecentSearchesDedupeByPairLatestFirstAndCapAtEight() {
        let store = UserDefaultsRecentSearchStore(defaults: defaults)
        for i in 0..<10 { store.record(StationPair(from: "A\(i)", to: "B\(i)")) }
        XCTAssertEqual(store.load().count, 8)
        XCTAssertEqual(store.load().first, StationPair(from: "A9", to: "B9"))
        store.record(StationPair(from: "A5", to: "B5"))                     // an old pair moves to the front, no duplicate
        XCTAssertEqual(store.load().first, StationPair(from: "A5", to: "B5"))
        XCTAssertEqual(store.load().filter { $0 == StationPair(from: "A5", to: "B5") }.count, 1)
        XCTAssertEqual(UserDefaultsRecentSearchStore(defaults: defaults).load(), store.load())
    }

    func testRecentSearchesIgnoreCorruptData() {
        defaults.set(Data("{".utf8), forKey: UserDefaultsRecentSearchStore.key)
        XCTAssertTrue(UserDefaultsRecentSearchStore(defaults: defaults).load().isEmpty)
    }

    // MARK: History

    func testHistoryIsNewestFirstCappedAtFiftyAndSurvivesARelaunch() {
        let store = UserDefaultsJourneyHistoryStore(defaults: defaults)
        for i in 0..<55 {
            store.add(HistoryEntry(from: "RDG", to: "PAD", departure: minutes(Double(i)), arrival: minutes(Double(i + 25)), changes: 0, completedAt: minutes(Double(i + 30))))
        }
        let loaded = UserDefaultsJourneyHistoryStore(defaults: defaults).load()
        XCTAssertEqual(loaded.count, 50)
        XCTAssertEqual(loaded.first?.completedAt, minutes(84))
        XCTAssertEqual(loaded.last?.completedAt, minutes(35))
    }

    func testHistoryIgnoresUnknownVersions() {
        defaults.set(Data(#"{"v":9,"items":[{"f":"A","to":"B","d":1,"a":2,"c":0,"at":3}]}"#.utf8), forKey: UserDefaultsJourneyHistoryStore.key)
        XCTAssertTrue(UserDefaultsJourneyHistoryStore(defaults: defaults).load().isEmpty)
    }

    // MARK: Plan progress

    private func progress() -> UserDefaultsPlanProgressStore { UserDefaultsPlanProgressStore(defaults: defaults, now: { self.clockNow }) }

    func testProgressRoundTripsAndClears() {
        let journey = PlanFixtures.withChange(dep: minutes(10))
        let store = progress()
        store.save(PlanProgress(journey: journey, nextLegIndex: 2))
        XCTAssertEqual(progress().load(), PlanProgress(journey: journey, nextLegIndex: 2))
        store.clear()
        XCTAssertNil(progress().load())
    }

    func testProgressExpiresAnHourAfterTheNextLegDeparts() {
        let journey = PlanFixtures.withChange(dep: minutes(0))               // the next train leaves at +102 minutes
        progress().save(PlanProgress(journey: journey, nextLegIndex: 2))
        clockNow = minutes(102 + 59.9)
        XCTAssertNotNil(progress().load())
        clockNow = minutes(102 + 60.1)
        XCTAssertNil(progress().load())
    }

    func testProgressForTheLastLegExpiresAnHourAfterArrival() {
        let journey = PlanFixtures.withChange(dep: minutes(0))               // arrives at +113 minutes
        progress().save(PlanProgress(journey: journey, nextLegIndex: nil))
        clockNow = minutes(113 + 59)
        XCTAssertNotNil(progress().load())
        clockNow = minutes(113 + 61)
        XCTAssertNil(progress().load())
    }

    func testProgressWithAnIndexThatIsNotATrainLegLoadsAsNothing() {
        let journey = PlanFixtures.withChange(dep: minutes(0))
        progress().save(PlanProgress(journey: journey, nextLegIndex: 1))     // leg 1 is the change row
        XCTAssertNil(progress().load())
    }
}
