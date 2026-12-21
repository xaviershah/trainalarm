import XCTest
@testable import TrainAlarm

/// The resolver table (spec section 3). Android ports these rows (PlannerEndpointTest.kt). Tests run in Debug, so the
/// Debug-only cases exist; a Release build has no `.publicServer` and no `.demo` at all.
final class PlannerEndpointTests: XCTestCase {
    private func url(_ s: String) -> URL { URL(string: s)! }
    private func resolve(_ base: String?, debug: Bool, demo: Bool = false) -> PlannerEndpoint {
        PlannerEndpoint.resolve(baseURL: base, isDebug: debug, demo: demo)
    }

    func testDemoWinsInDebugEvenWithAUrl() {
        XCTAssertEqual(resolve("https://planner.example.com", debug: true, demo: true), .demo)
        XCTAssertEqual(resolve(nil, debug: true, demo: true), .demo)
    }
    func testDebugWithNoUrlUsesThePublicServer() {
        let expected = PlannerEndpoint.publicServer(baseURL: url("https://api.transitous.org/api/v6"))
        XCTAssertEqual(resolve(nil, debug: true), expected)
        XCTAssertEqual(resolve("   ", debug: true), expected)
        XCTAssertEqual(resolve("$(PLANNER_BASE_URL)", debug: true), expected)   // the unexpanded build setting counts as no URL
    }
    func testAValidHttpsUrlIsCustomInBothBuilds() {
        XCTAssertEqual(resolve("https://Planner.Example.com/api/v6/", debug: true), .custom(baseURL: url("https://planner.example.com/api/v6")))
        XCTAssertEqual(resolve("https://planner.example.com/api/v6", debug: false), .custom(baseURL: url("https://planner.example.com/api/v6")))
    }
    func testLoopbackHttpIsCustomOnlyInDebug() {
        XCTAssertEqual(resolve("http://localhost:8080", debug: true), .custom(baseURL: url("http://localhost:8080")))
        XCTAssertEqual(resolve("http://localhost:8080", debug: false), .unavailable)
    }
    func testAnInvalidUrlIsUnavailableNotThePublicServer() {
        for bad in ["not a url", "http://planner.example.com", "ftp://x.example.com", "https://u:p@x.example.com", "https://x.example.com/?q=1"] {
            XCTAssertEqual(resolve(bad, debug: true), .unavailable, bad)
            XCTAssertEqual(resolve(bad, debug: false), .unavailable, bad)
        }
    }
    func testReleaseWithNoUrlHasNoPlannerAndIgnoresTheDemoFlag() {
        XCTAssertEqual(resolve(nil, debug: false), .unavailable)
        XCTAssertEqual(resolve("$(PLANNER_BASE_URL)", debug: false), .unavailable)
        XCTAssertEqual(resolve(nil, debug: false, demo: true), .unavailable)
    }
    func testUserAgentNamesTheAppAndOnlyAddsAContactWhenThereIsOne() {
        XCTAssertEqual(PlannerEndpoint.userAgent(version: "0.1", contact: nil), "TrainAlarm/0.1")
        XCTAssertEqual(PlannerEndpoint.userAgent(version: "0.1", contact: "  "), "TrainAlarm/0.1")
        XCTAssertEqual(PlannerEndpoint.userAgent(version: "0.1", contact: "$(PLANNER_CONTACT)"), "TrainAlarm/0.1")
        XCTAssertEqual(PlannerEndpoint.userAgent(version: "0.1", contact: "mailto:hello@example.com"), "TrainAlarm/0.1 (mailto:hello@example.com)")
    }
}
