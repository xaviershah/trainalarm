import XCTest
@testable import TrainAlarm

final class ActiveJourneyStoreTests: XCTestCase {
    private var defaults: UserDefaults!
    private var store: UserDefaultsActiveJourneyStore!

    override func setUp() {
        defaults = UserDefaults(suiteName: "ActiveJourneyStoreTests")!
        defaults.removePersistentDomain(forName: "ActiveJourneyStoreTests")
        store = UserDefaultsActiveJourneyStore(defaults: defaults)
    }

    private func record(eta: Date? = Date(timeIntervalSince1970: 1_800_000_600)) -> ActiveJourneyRecord {
        ActiveJourneyRecord(serviceId: "W12345:2026-12-08", boardingId: "WAT", destinationId: "BSK", leadMinutes: 10,
                            alarmAt: Date(timeIntervalSince1970: 1_800_000_000), eta: eta)
    }

    func testEmptyStoreLoadsNil() { XCTAssertNil(store.load()) }

    func testRoundTripWithEta() {
        store.save(record())
        XCTAssertEqual(store.load(), record())
    }

    func testRoundTripWithoutEta() {
        store.save(record(eta: nil))
        XCTAssertEqual(store.load(), record(eta: nil))
        XCTAssertNil(store.load()?.eta)
    }

    func testClearRemovesTheRecord() {
        store.save(record())
        store.clear()
        XCTAssertNil(store.load())
    }

    func testSaveOverwrites() {
        store.save(record())
        var other = record()
        other.leadMinutes = 5
        other.alarmAt = Date(timeIntervalSince1970: 1_800_000_300)
        store.save(other)
        XCTAssertEqual(store.load(), other)
    }

    func testCorruptDataReadsAsNil() {
        defaults.set(Data("not json".utf8), forKey: UserDefaultsActiveJourneyStore.key)
        XCTAssertNil(store.load())
        defaults.set("a string, not data", forKey: UserDefaultsActiveJourneyStore.key)
        XCTAssertNil(store.load())
    }

    func testInMemoryFakeBehavesTheSame() {
        let fake = InMemoryActiveJourneyStore()
        XCTAssertNil(fake.load())
        fake.save(record())
        XCTAssertEqual(fake.load(), record())
        fake.clear()
        XCTAssertNil(fake.load())
    }
}
