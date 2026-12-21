import XCTest
@testable import TrainAlarm

/// Every row of the resolver table in docs/release-prep.md, How the app picks its data source, plus the URL rules.
/// Android ports these cases verbatim.
final class RttEndpointTests: XCTestCase {
    private func url(_ text: String) -> URL { URL(string: text)! }

    private func resolve(token: String? = nil, proxy: String? = nil, debug: Bool, override: String? = nil) -> RttEndpoint {
        RttEndpoint.resolve(token: token, proxyBaseURL: proxy, isDebug: debug, debugOverride: override)
    }

    // MARK: the table, row by row

    func testRow1NothingConfiguredIsUnavailable() {
        XCTAssertEqual(resolve(debug: true), .unavailable)
        XCTAssertEqual(resolve(debug: false), .unavailable)
    }

    func testRow2DebugValidOverrideWinsOverEverything() {
        XCTAssertEqual(resolve(token: "tok", proxy: "https://build.example.com", debug: true, override: "https://override.example.com"),
                       .proxy(baseURL: url("https://override.example.com")))
        XCTAssertEqual(resolve(debug: true, override: "http://localhost:8080"), .proxy(baseURL: url("http://localhost:8080")))
    }

    func testRow3DebugTokenWithNoOrInvalidOverrideIsDirect() {
        XCTAssertEqual(resolve(token: "tok", debug: true), .direct(token: "tok"))
        XCTAssertEqual(resolve(token: "tok", debug: true, override: "not a url"), .direct(token: "tok"))
        XCTAssertEqual(resolve(token: "tok", proxy: "https://build.example.com", debug: true, override: "http://evil.example.com"), .direct(token: "tok"))
    }

    func testRow4DebugBuildProxyWithoutTokenIsProxy() {
        XCTAssertEqual(resolve(proxy: "https://build.example.com", debug: true), .proxy(baseURL: url("https://build.example.com")))
    }

    func testRow4bDebugTokenBeatsBuildProxy() {
        XCTAssertEqual(resolve(token: "tok", proxy: "https://build.example.com", debug: true), .direct(token: "tok"))
    }

    func testRow5ReleaseValidHttpsIsProxyAndNeverReadsTheTokenOrOverride() {
        XCTAssertEqual(resolve(token: "tok", proxy: "https://proxy.example.com", debug: false, override: "https://override.example.com"),
                       .proxy(baseURL: url("https://proxy.example.com")))
    }

    func testRow6ReleaseNoneOrInvalidIsUnavailableEvenWithATokenOrOverride() {
        XCTAssertEqual(resolve(token: "tok", debug: false), .unavailable)
        XCTAssertEqual(resolve(token: "tok", proxy: "garbage", debug: false, override: "https://override.example.com"), .unavailable)
        XCTAssertEqual(resolve(token: "tok", proxy: "$(RTT_PROXY_BASE_URL)", debug: false), .unavailable)
    }

    func testRow7ReleaseHttpIsUnavailableForAnyHost() {
        XCTAssertEqual(resolve(token: "tok", proxy: "http://proxy.example.com", debug: false), .unavailable)
        XCTAssertEqual(resolve(proxy: "http://localhost:8080", debug: false), .unavailable)
        XCTAssertEqual(resolve(proxy: "http://127.0.0.1:8080", debug: false), .unavailable)
    }

    func testRow8DebugHttpLoopbackBuildUrlWithoutTokenIsProxy() {
        XCTAssertEqual(resolve(proxy: "http://localhost:8080", debug: true), .proxy(baseURL: url("http://localhost:8080")))
        XCTAssertEqual(resolve(proxy: "http://127.0.0.1:8080", debug: true), .proxy(baseURL: url("http://127.0.0.1:8080")))
        XCTAssertEqual(resolve(proxy: "http://[::1]:8080", debug: true), .proxy(baseURL: url("http://[::1]:8080")))
    }

    func testRow9DebugInvalidOverrideAndHttpNonLoopbackBuildUrlIsUnavailable() {
        XCTAssertEqual(resolve(proxy: "http://proxy.example.com", debug: true, override: "bogus"), .unavailable)
    }

    func testEmptyTokenCountsAsNoToken() {
        XCTAssertEqual(resolve(token: "  ", debug: true), .unavailable)
        XCTAssertEqual(resolve(token: "", proxy: "https://p.example.com", debug: true), .proxy(baseURL: url("https://p.example.com")))
    }

    // MARK: URL rules

    private func valid(_ text: String?, debug: Bool = false) -> URL? { RttEndpoint.validatedBaseURL(text, isDebug: debug) }

    func testHttpsIsValidInBothBuilds() {
        XCTAssertEqual(valid("https://proxy.example.com"), url("https://proxy.example.com"))
        XCTAssertEqual(valid("https://proxy.example.com:8443/v1", debug: true), url("https://proxy.example.com:8443/v1"))
    }

    func testSchemeAndHostAreLowercasedButPathKeepsCase() {
        XCTAssertEqual(valid("HTTPS://Host/"), url("https://host"))
        XCTAssertEqual(valid("HTTPS://Proxy.Example.COM:8443/V1/Api/")?.absoluteString, "https://proxy.example.com:8443/V1/Api")
        XCTAssertEqual(valid("HTTP://LOCALHOST:8080", debug: true), url("http://localhost:8080"))
        XCTAssertNil(valid("HTTP://Proxy.Example.com", debug: true))
    }

    func testTrailingSlashIsStripped() {
        XCTAssertEqual(valid("https://proxy.example.com/"), url("https://proxy.example.com"))
        XCTAssertEqual(valid("https://proxy.example.com/v1/"), url("https://proxy.example.com/v1"))
        XCTAssertEqual(valid("https://proxy.example.com//"), url("https://proxy.example.com"))
    }

    func testSurroundingWhitespaceIsTrimmed() {
        XCTAssertEqual(valid("  https://proxy.example.com\n"), url("https://proxy.example.com"))
    }

    func testHttpIsValidOnlyInDebugOnExactLoopbackHosts() {
        for host in ["localhost", "127.0.0.1", "[::1]"] {
            XCTAssertNil(valid("http://\(host):8080"), host)
            XCTAssertEqual(valid("http://\(host):8080", debug: true), url("http://\(host):8080"), host)
        }
        XCTAssertNil(valid("http://proxy.example.com", debug: true))
        XCTAssertNil(valid("http://10.0.2.2:8080", debug: true))  // Android-only emulator host
    }

    func testLoopbackLookalikesAreRejected() {
        XCTAssertNil(valid("http://127.0.0.1.evil.com", debug: true))
        XCTAssertNil(valid("http://localhost.evil.com", debug: true))
        XCTAssertNil(valid("http://localhost@evil.com", debug: true))
        XCTAssertNil(valid("http://evil.com@localhost", debug: true))
        XCTAssertNil(valid("http://127.0.0.2", debug: true))
    }

    func testUserinfoQueryAndFragmentAreRejected() {
        XCTAssertNil(valid("https://user@proxy.example.com"))
        XCTAssertNil(valid("https://user:pw@proxy.example.com"))
        XCTAssertNil(valid("https://proxy.example.com?x=1"))
        XCTAssertNil(valid("https://proxy.example.com/?"))
        XCTAssertNil(valid("https://proxy.example.com#frag"))
        XCTAssertNil(valid("https://proxy.example.com/#"))
    }

    func testPlaceholderEmptyAndSchemeOnlyAreInvalid() {
        XCTAssertNil(valid("$(RTT_PROXY_BASE_URL)", debug: true))
        XCTAssertNil(valid(nil, debug: true))
        XCTAssertNil(valid("", debug: true))
        XCTAssertNil(valid("   ", debug: true))
        XCTAssertNil(valid("https:", debug: true))
        XCTAssertNil(valid("https://", debug: true))
        XCTAssertNil(valid("https:///path", debug: true))
        XCTAssertNil(valid("proxy.example.com", debug: true))
        XCTAssertNil(valid("ftp://proxy.example.com", debug: true))
    }

    // MARK: Info.plist value

    func testParseBuildValueMirrorsRttToken() {
        XCTAssertNil(RttEndpoint.parseBuildValue(nil))
        XCTAssertNil(RttEndpoint.parseBuildValue(""))
        XCTAssertNil(RttEndpoint.parseBuildValue("   "))
        XCTAssertNil(RttEndpoint.parseBuildValue(7))
        XCTAssertNil(RttEndpoint.parseBuildValue("$(RTT_PROXY_BASE_URL)"))
        XCTAssertEqual(RttEndpoint.parseBuildValue("  https://p.example.com\n"), "https://p.example.com")
    }

    // MARK: composition seam (AppEnvironment)

    private let direct = RttEndpoint.direct(token: "tok")
    private let proxy = RttEndpoint.proxy(baseURL: URL(string: "https://proxy.example.com")!)

    func testLiveDataSetUpForEachEndpoint() {
        XCTAssertTrue(direct.liveDataSetUp)
        XCTAssertTrue(proxy.liveDataSetUp)
        XCTAssertFalse(RttEndpoint.unavailable.liveDataSetUp)
    }

    func testDemoGatingForEachEndpoint() {
        XCTAssertFalse(direct.entersDemo(hasScenario: false, demoArgument: false))
        XCTAssertFalse(proxy.entersDemo(hasScenario: false, demoArgument: false))
        XCTAssertTrue(RttEndpoint.unavailable.entersDemo(hasScenario: false, demoArgument: false))
        for endpoint in [direct, proxy, RttEndpoint.unavailable] {
            XCTAssertTrue(endpoint.entersDemo(hasScenario: true, demoArgument: false))
            XCTAssertTrue(endpoint.entersDemo(hasScenario: false, demoArgument: true))
        }
    }

    func testDebugOverrideArgument() {
        XCTAssertEqual(RttEndpoint.debugOverride(arguments: ["app", "-trainalarm-proxy-url", "http://localhost:1"]), "http://localhost:1")
        XCTAssertNil(RttEndpoint.debugOverride(arguments: ["app"]))
        XCTAssertNil(RttEndpoint.debugOverride(arguments: ["app", "-trainalarm-proxy-url"]))
    }

    func testTheValidatorTakesItsPlaceholderAsAParameter() {
        XCTAssertNil(RttEndpoint.validatedBaseURL("$(PLANNER_BASE_URL)", isDebug: true, placeholder: "$(PLANNER_BASE_URL)"))
        XCTAssertNil(RttEndpoint.parseBuildValue("$(PLANNER_BASE_URL)", placeholder: "$(PLANNER_BASE_URL)"))
        XCTAssertEqual(RttEndpoint.parseBuildValue(" https://x.example.com ", placeholder: "$(PLANNER_BASE_URL)"), "https://x.example.com")
        XCTAssertNil(RttEndpoint.validatedBaseURL("$(RTT_PROXY_BASE_URL)", isDebug: false))   // the default is unchanged
    }
}
