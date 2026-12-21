#if DEBUG
import XCTest
@testable import TrainAlarm

final class DemoPlannerTests: XCTestCase {
    private let nowDate = PlanFixtures.date("2026-12-23T08:00:00Z")

    func testItReturnsFiveJourneysFromTheQueryTimeAndPages() async throws {
        let directory = try StationDirectory.load()
        let planner = DemoPlanner(directory: directory, now: { self.nowDate })
        let q = PlanQuery(from: directory.station(crs: "KGX")!, to: directory.station(crs: "EDB")!, when: .now)
        let page = try await planner.plan(q, page: nil)
        XCTAssertEqual(page.journeys.count, 5)
        XCTAssertTrue(page.journeys.allSatisfy { $0.from == "KGX" && $0.to == "EDB" && $0.departure > nowDate })
        XCTAssertEqual(page.journeys.map(\.departure), page.journeys.map(\.departure).sorted())
        XCTAssertTrue(page.journeys.contains { $0.changes == 1 })        // at least one journey with a change, for the UI
        XCTAssertTrue(page.journeys.contains { $0.changes == 0 })
        let later = try await planner.plan(q, page: try XCTUnwrap(page.laterToken))
        XCTAssertGreaterThan(try XCTUnwrap(later.journeys.first).departure, try XCTUnwrap(page.journeys.last).departure)
    }
    func testTheEmptyAndFailingModes() async throws {
        let directory = try StationDirectory.load()
        let q = PlanQuery(from: directory.station(crs: "KGX")!, to: directory.station(crs: "EDB")!, when: .now)
        let empty = try await DemoPlanner(directory: directory, mode: .empty).plan(q, page: nil)
        XCTAssertTrue(empty.journeys.isEmpty)
        do { _ = try await DemoPlanner(directory: directory, mode: .failing).plan(q, page: nil); XCTFail("expected a failure") }
        catch { XCTAssertEqual(error as? ProviderError, .network("demo planner failure")) }
    }
}
#endif
