import XCTest
@testable import TrainAlarm

/// RttProvider with a proxy base URL and no authentication, and direct mode unchanged beside it.
final class RttProviderProxyTests: XCTestCase {
    private let waterloo = Station(id: "WAT", name: "London Waterloo", latitude: 0, longitude: 0)

    override func setUp() {
        super.setUp()
        StubURLProtocol.script = []
        StubURLProtocol.requests = []
        StubURLProtocol.delay = 0
    }

    private func session() -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StubURLProtocol.self]
        return URLSession(configuration: configuration)
    }

    private func proxyProvider(_ base: String = "https://proxy.example.com") -> RttProvider {
        RttProvider(proxyBaseUrl: URL(string: base)!, session: session())
    }

    private func thrownError(_ operation: () async throws -> Void) async -> Error? {
        do { try await operation(); return nil } catch { return error }
    }

    func testProxyRequestsGoToTheProxyHostWithNoAuthorizationHeader() async throws {
        StubURLProtocol.script = [.response(status: 204, body: Data())]
        _ = try await proxyProvider().departureBoard(station: waterloo, from: Date())
        let request = try XCTUnwrap(StubURLProtocol.requests.first)
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
        XCTAssertEqual(request.url?.host, "proxy.example.com")
        XCTAssertEqual(request.url?.scheme, "https")
        XCTAssertEqual(request.url?.path, "/gb-nr/location")
        XCTAssertNil(request.value(forHTTPHeaderField: "Authorization"))
        XCTAssertEqual(request.value(forHTTPHeaderField: "Accept"), "application/json")
    }

    func testProxyMakesNoTokenExchangeCall() async throws {
        StubURLProtocol.script = [.response(status: 204, body: Data()), .response(status: 204, body: Data())]
        let provider = proxyProvider()
        _ = try await provider.departureBoard(station: waterloo, from: Date())
        _ = try? await provider.serviceDetails(serviceId: "x", date: Date())
        XCTAssertFalse(StubURLProtocol.requests.contains { $0.url?.path == "/api/get_access_token" })
        XCTAssertTrue(StubURLProtocol.requests.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == nil })
    }

    func testProxy401IsPlainHttp401WithExactlyOneRequest() async {
        StubURLProtocol.reply = .response(status: 401, body: Data())
        let provider = proxyProvider()
        let error = await thrownError { _ = try await provider.serviceDetails(serviceId: "x", date: Date()) }
        XCTAssertEqual(error as? ProviderError, .http(401))
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
    }

    func testProxyBaseUrlWithTrailingSlashQueryAndFragmentIsNormalised() async throws {
        StubURLProtocol.reply = .response(status: 204, body: Data())
        _ = try await proxyProvider("https://proxy.example.com/v1/?x=1#f").departureBoard(station: waterloo, from: Date())
        let url = try XCTUnwrap(StubURLProtocol.requests.first?.url)
        XCTAssertEqual(url.path, "/v1/gb-nr/location")
        XCTAssertFalse(url.absoluteString.contains("x=1"))
        XCTAssertFalse(url.absoluteString.contains("#"))
        XCTAssertFalse(url.absoluteString.contains("//gb-nr"))
    }

    func testProxyKeepsAPathPrefix() async throws {
        StubURLProtocol.reply = .response(status: 204, body: Data())
        _ = try await proxyProvider("https://proxy.example.com/rtt").departureBoard(station: waterloo, from: Date())
        XCTAssertEqual(StubURLProtocol.requests.first?.url?.path, "/rtt/gb-nr/location")
    }

    func testProxyStillReportsResponsesToTheFieldLog() async throws {
        StubURLProtocol.reply = .response(status: 204, body: Data())
        var seen: [RttResponseInfo] = []
        let provider = RttProvider(proxyBaseUrl: URL(string: "https://proxy.example.com")!, session: session(), onResponse: { seen.append($0) })
        _ = try await provider.departureBoard(station: waterloo, from: Date())
        XCTAssertEqual(seen.map(\.status), [204])
    }

    // MARK: direct mode unchanged

    func testDirectModeDefaultsToDataRttIoAndSendsBearer() async throws {
        StubURLProtocol.script = [.response(status: 204, body: Data())]
        _ = try await RttProvider(accessToken: "dummy", session: session()).departureBoard(station: waterloo, from: Date())
        let request = try XCTUnwrap(StubURLProtocol.requests.first)
        XCTAssertEqual(request.url?.host, "data.rtt.io")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer dummy")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Accept"), "application/json")
    }

    private struct RotatingSource: AccessTokenSource {
        func token() async throws -> String { "t" }
        func invalidate(_ rejected: String) async -> Bool { true }
    }

    func testDirectModeStillRetriesOnceOn401() async {
        StubURLProtocol.reply = .response(status: 401, body: Data())
        let provider = RttProvider(tokens: RotatingSource(), session: session())
        let error = await thrownError { _ = try await provider.serviceDetails(serviceId: "x", date: Date()) }
        XCTAssertEqual(error as? ProviderError, .http(401))
        XCTAssertEqual(StubURLProtocol.requests.count, 2)
        XCTAssertTrue(StubURLProtocol.requests.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == "Bearer t" })
    }

    func testDirectModeWithABaseUrlOverrideStillSendsBearer() async throws {
        StubURLProtocol.script = [.response(status: 204, body: Data())]
        let provider = RttProvider(accessToken: "dummy", session: session(), baseUrl: URL(string: "https://other.example.com")!)
        _ = try await provider.departureBoard(station: waterloo, from: Date())
        XCTAssertEqual(StubURLProtocol.requests.first?.url?.host, "other.example.com")
        XCTAssertEqual(StubURLProtocol.requests.first?.value(forHTTPHeaderField: "Authorization"), "Bearer dummy")
    }
}
