import XCTest
@testable import TrainAlarm

@MainActor
final class PlannerFactoryTests: XCTestCase {
    func testTheResolverResultBecomesThePlanner() throws {
        let directory = try StationDirectory.load()
        let url = URL(string: "https://planner.example.com/api/v6")!
        XCTAssertTrue(PlannerEndpoint.custom(baseURL: url).makePlanner(directory: directory, userAgent: "ua") is MotisPlanner)
        XCTAssertNil(PlannerEndpoint.unavailable.makePlanner(directory: directory, userAgent: "ua"))
        #if DEBUG
        XCTAssertTrue(PlannerEndpoint.publicServer(baseURL: url).makePlanner(directory: directory, userAgent: "ua") is MotisPlanner)
        XCTAssertTrue(PlannerEndpoint.demo.makePlanner(directory: directory, userAgent: "ua") is DemoPlanner)
        #endif
    }
}
