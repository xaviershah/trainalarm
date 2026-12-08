import XCTest
@testable import TrainAlarm

/// Serves canned responses so RttProvider's error mapping is tested without a network.
final class StubURLProtocol: URLProtocol {
    enum Reply {
        case response(status: Int, body: Data, headers: [String: String] = [:])
        case nonHTTP
        case fail(URLError.Code)
    }
    static var reply: Reply = .response(status: 200, body: Data())
    /// When not empty, each request takes the first entry; otherwise `reply` is used.
    static var script: [Reply] = []
    static var requests: [URLRequest] = []
    static var delay: TimeInterval = 0

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    static var lastRequest: URLRequest?

    override func startLoading() {
        Self.lastRequest = request
        Self.requests.append(request)
        let next = Self.script.isEmpty ? Self.reply : Self.script.removeFirst()
        let deliver = { [self] in
            switch next {
            case let .response(status, body, headers):
                let http = HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: headers)!
                client?.urlProtocol(self, didReceive: http, cacheStoragePolicy: .notAllowed)
                client?.urlProtocol(self, didLoad: body)
                client?.urlProtocolDidFinishLoading(self)
            case .nonHTTP:
                let response = URLResponse(url: request.url!, mimeType: nil, expectedContentLength: 0, textEncodingName: nil)
                client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
                client?.urlProtocolDidFinishLoading(self)
            case let .fail(code):
                client?.urlProtocol(self, didFailWithError: URLError(code))
            }
        }
        if Self.delay > 0 {
            DispatchQueue.global().asyncAfter(deadline: .now() + Self.delay, execute: deliver)
        } else {
            deliver()
        }
    }

    override func stopLoading() {}
}

final class RttProviderTests: XCTestCase {
    private let waterloo = Station(id: "WAT", name: "London Waterloo", latitude: 51.5031, longitude: -0.1132)

    private let edinburgh = Station(id: "EDB", name: "Edinburgh", latitude: 55.9521, longitude: -3.1894)

    private func queryItems() -> [String: String] {
        let url = StubURLProtocol.lastRequest!.url!
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)!.queryItems ?? []
        return Dictionary(uniqueKeysWithValues: items.map { ($0.name, $0.value ?? "") })
    }

    func testDepartureBoardSendsFilterToWhenCallingAtIsGiven() async throws {
        reply(204)
        _ = try await makeProvider().departureBoard(station: waterloo, from: Date(), callingAt: edinburgh)
        XCTAssertEqual(queryItems()["filterTo"], "EDB")
        XCTAssertEqual(queryItems()["code"], "WAT")
        XCTAssertEqual(StubURLProtocol.lastRequest!.url!.path, "/gb-nr/location")
    }

    func testDepartureBoardOmitsFilterToByDefault() async throws {
        reply(204)
        _ = try await makeProvider().departureBoard(station: waterloo, from: Date())
        XCTAssertNil(queryItems()["filterTo"])
    }

    override func setUp() {
        super.setUp()
        StubURLProtocol.script = []
        StubURLProtocol.requests = []
        StubURLProtocol.delay = 0
    }

    private func makeProvider(onResponse: ((RttResponseInfo) -> Void)? = nil) -> RttProvider {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StubURLProtocol.self]
        return RttProvider(accessToken: "test", session: URLSession(configuration: configuration), onResponse: onResponse)
    }

    private func reply(_ status: Int, _ body: String = "") {
        StubURLProtocol.reply = .response(status: status, body: Data(body.utf8))
    }

    private func thrownError(_ operation: () async throws -> Void) async -> Error? {
        do { try await operation(); return nil } catch { return error }
    }

    private func serviceDetailsError() async -> Error? {
        let provider = makeProvider()
        return await thrownError {
            _ = try await provider.serviceDetails(serviceId: "gb-nr:L01525:2026-09-13", date: Date())
        }
    }

    private func fixtureData(_ name: String) throws -> Data {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: name, withExtension: "json", subdirectory: "Fixtures"))
        return try Data(contentsOf: url)
    }

    func testSearchStationsIsNotImplemented() async {
        let provider = RttProvider(accessToken: "test")
        do {
            _ = try await provider.searchStations(query: "Reading")
            XCTFail("expected ProviderError.notImplemented")
        } catch let error as ProviderError {
            guard case .notImplemented = error else {
                return XCTFail("expected notImplemented, got \(error)")
            }
        } catch {
            XCTFail("unexpected error \(error)")
        }
    }

    func testServiceDetailsParsesAGoodResponse() async throws {
        StubURLProtocol.reply = .response(status: 200, body: try fixtureData("gb-nr-service"))
        let service = try await makeProvider().serviceDetails(serviceId: "x", date: Date())
        XCTAssertEqual(service.id, "gb-nr:L01525:2026-09-13")
    }

    func testHttpErrorsCarryTheStatusCode() async {
        for status in [401, 404, 500] {  // 401 bad token; 429 is rateLimited, tested below
            reply(status)
            let error = await serviceDetailsError()
            XCTAssertEqual(error as? ProviderError, .http(status))
        }
    }

    func test429CarriesRetryAfterSeconds() async {
        StubURLProtocol.script = [.response(status: 429, body: Data(), headers: ["Retry-After": "30"])]
        let error = await serviceDetailsError()
        XCTAssertEqual(error as? ProviderError, .rateLimited(retryAfter: 30))
    }

    func test429WithoutRetryAfterHasNil() async {
        StubURLProtocol.script = [.response(status: 429, body: Data())]
        let error = await serviceDetailsError()
        XCTAssertEqual(error as? ProviderError, .rateLimited(retryAfter: nil))
    }

    func test429WithUnparseableRetryAfterHasNil() async {
        for value in ["abc", "Wed, 21 Oct 2026 07:28:00 GMT", "-5", "1.5", ""] {
            StubURLProtocol.script = [.response(status: 429, body: Data(), headers: ["Retry-After": value])]
            let error = await serviceDetailsError()
        XCTAssertEqual(error as? ProviderError, .rateLimited(retryAfter: nil), value)
        }
    }

    func test429RetryAfterIsCappedAt900() async {
        StubURLProtocol.script = [.response(status: 429, body: Data(), headers: ["Retry-After": "5000"])]
        let error = await serviceDetailsError()
        XCTAssertEqual(error as? ProviderError, .rateLimited(retryAfter: 900))
    }

    func test500WithRetryAfterStaysHttp500() async {
        StubURLProtocol.script = [.response(status: 500, body: Data(), headers: ["Retry-After": "30"])]
        let error = await serviceDetailsError()
        XCTAssertEqual(error as? ProviderError, .http(500))
    }

    func testBoard429CarriesRetryAfter() async {
        StubURLProtocol.script = [.response(status: 429, body: Data(), headers: ["Retry-After": "7"])]
        let provider = makeProvider()
        let error = await thrownError { _ = try await provider.departureBoard(station: Station(id: "WAT", name: "W", latitude: 0, longitude: 0), from: Date(), callingAt: nil) }
        XCTAssertEqual(error as? ProviderError, .rateLimited(retryAfter: 7))
    }

    func testTransportFailureIsNetwork() async {
        StubURLProtocol.reply = .fail(.notConnectedToInternet)
        let error = await serviceDetailsError()
        guard case .network? = error as? ProviderError else { return XCTFail("expected network, got \(String(describing: error))") }
    }

    func testNonHTTPResponseIsNetwork() async {
        StubURLProtocol.reply = .nonHTTP
        let error = await serviceDetailsError()
        guard case .network? = error as? ProviderError else { return XCTFail("expected network, got \(String(describing: error))") }
    }

    func testCancelledRequestIsCancellationErrorNotNetwork() async {
        StubURLProtocol.reply = .fail(.cancelled)
        let error = await serviceDetailsError()
        XCTAssertTrue(error is CancellationError, "got \(String(describing: error))")
    }

    func testNonJsonBodyIsMalformed() async {
        reply(200, "<html>oops</html>")
        let error = await serviceDetailsError()
        guard case .malformed? = error as? ProviderError else { return XCTFail("expected malformed, got \(String(describing: error))") }
    }

    func testEmptyOkBodyIsMalformed() async {
        reply(200, "")
        let error = await serviceDetailsError()
        guard case .malformed? = error as? ProviderError else { return XCTFail("expected malformed, got \(String(describing: error))") }
    }

    func testJsonArrayBodyIsMalformed() async {
        reply(200, "[]")
        let error = await serviceDetailsError()
        guard case .malformed? = error as? ProviderError else { return XCTFail("expected malformed, got \(String(describing: error))") }
    }

    func testMissingServiceObjectIsMalformed() async {
        reply(200, "{}")
        let error = await serviceDetailsError()
        XCTAssertEqual(error as? ProviderError, .malformed("missing 'service' object"))
    }

    func testServiceDetails204IsMalformed() async {
        reply(204)
        let error = await serviceDetailsError()
        XCTAssertEqual(error as? ProviderError, .malformed("empty (204) response"))
    }

    func testDepartureBoard204IsAnEmptyBoardNotAnError() async throws {
        reply(204)
        let board = try await makeProvider().departureBoard(station: waterloo, from: Date())
        XCTAssertEqual(board, [])
    }

    func testDepartureBoardReturnsEveryLineUp() async throws {
        StubURLProtocol.reply = .response(status: 200, body: try fixtureData("gb-nr-location"))
        let board = try await makeProvider().departureBoard(station: waterloo, from: Date())
        XCTAssertEqual(board.map(\.id), ["gb-nr:L02001:2026-09-13", "gb-nr:L02002:2026-09-13"])
    }

    func testDepartureBoardWithNoServicesKeyIsEmpty() async throws {
        reply(200, "{}")
        let board = try await makeProvider().departureBoard(station: waterloo, from: Date())
        XCTAssertEqual(board, [])
    }

    func testResponseHeadersReachTheObserverLowercased() async throws {
        StubURLProtocol.script = [.response(status: 200, body: try fixtureData("gb-nr-service"),
                                            headers: ["X-RateLimit-Remaining-Hour": "97", "Retry-After": "12"])]
        var seen: [RttResponseInfo] = []
        let provider = makeProvider(onResponse: { seen.append($0) })
        _ = try await provider.serviceDetails(serviceId: "x", date: Date())
        XCTAssertEqual(seen.count, 1)
        XCTAssertEqual(seen[0].path, "/gb-nr/service")
        XCTAssertEqual(seen[0].status, 200)
        XCTAssertEqual(seen[0].headers["x-ratelimit-remaining-hour"], "97")
        XCTAssertEqual(seen[0].headers["retry-after"], "12")
    }

    func testObserverAlsoSeesErrorResponses() async {
        StubURLProtocol.script = [.response(status: 429, body: Data(), headers: ["Retry-After": "30"])]
        var seen: [RttResponseInfo] = []
        let provider = makeProvider(onResponse: { seen.append($0) })
        _ = await thrownError { _ = try await provider.serviceDetails(serviceId: "x", date: Date()) }
        XCTAssertEqual(seen.map(\.status), [429])
        XCTAssertEqual(seen.first?.headers["retry-after"], "30")
    }

    func testScriptPlaysRepliesInOrderAndRecordsEveryRequest() async throws {
        StubURLProtocol.script = [.response(status: 204, body: Data()), .response(status: 204, body: Data())]
        let provider = makeProvider()
        _ = try await provider.departureBoard(station: waterloo, from: Date())
        _ = try await provider.departureBoard(station: waterloo, from: Date(), callingAt: edinburgh)
        XCTAssertEqual(StubURLProtocol.requests.count, 2)
        XCTAssertTrue(StubURLProtocol.script.isEmpty)
    }

    func testServiceDetailsStripsOneLeadingGbNrPrefix() async throws {
        StubURLProtocol.script = [.response(status: 200, body: try fixtureData("gb-nr-service"))]
        _ = try await makeProvider().serviceDetails(serviceId: "gb-nr:G77010:2026-12-07", date: Date())
        XCTAssertEqual(queryItems()["uniqueIdentity"], "G77010:2026-12-07")
    }

    func testServiceDetailsLeavesOtherIdentitiesUnchanged() async throws {
        for id in ["L01525:2026-09-13", "other:X:2026-09-13", "gb-nr:gb-nr:Y:2026-09-13"] {
            StubURLProtocol.script = [.response(status: 200, body: try fixtureData("gb-nr-service"))]
            _ = try await makeProvider().serviceDetails(serviceId: id, date: Date())
            let expected = id == "gb-nr:gb-nr:Y:2026-09-13" ? "gb-nr:Y:2026-09-13" : id   // only ONE prefix removed
            XCTAssertEqual(queryItems()["uniqueIdentity"], expected)
        }
    }

    func testBoardTimeFromIsWholeSeconds() async throws {
        StubURLProtocol.script = [.response(status: 204, body: Data())]
        _ = try await makeProvider().departureBoard(station: waterloo, from: Date(timeIntervalSince1970: 1_796_000_000.789))
        XCTAssertFalse(queryItems()["timeFrom"]!.contains("."))
    }

    private func tokenBody(_ token: String) -> Data {
        Data("{\"token\":\"\(token)\",\"entitlements\":[],\"validUntil\":\"2099-01-01T00:00:00+00:00\"}".utf8)
    }

    private func makeExchangingProvider(onResponse: ((RttResponseInfo) -> Void)? = nil) -> RttProvider {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StubURLProtocol.self]
        let session = URLSession(configuration: configuration)
        return RttProvider(tokens: RttAccessTokenSource(refreshToken: "refresh-secret", session: session), session: session, onResponse: onResponse)
    }

    private func bearer(_ index: Int) -> String? { StubURLProtocol.requests[index].value(forHTTPHeaderField: "Authorization") }

    func testExchangeThenDataCallCarryTheRightBearers() async throws {
        StubURLProtocol.script = [.response(status: 200, body: tokenBody("ACCESS-1")), .response(status: 204, body: Data())]
        _ = try await makeExchangingProvider().departureBoard(station: waterloo, from: Date())
        XCTAssertEqual(StubURLProtocol.requests.map { $0.url?.path }, ["/api/get_access_token", "/gb-nr/location"])
        XCTAssertEqual(bearer(0), "Bearer refresh-secret")
        XCTAssertEqual(bearer(1), "Bearer ACCESS-1")
    }

    func testA401TriggersExactlyOneReExchangeAndOneRetry() async throws {
        StubURLProtocol.script = [
            .response(status: 200, body: tokenBody("ACCESS-1")), .response(status: 401, body: Data()),
            .response(status: 200, body: tokenBody("ACCESS-2")), .response(status: 200, body: try fixtureData("gb-nr-service"))]
        let service = try await makeExchangingProvider().serviceDetails(serviceId: "gb-nr:L01525:2026-09-13", date: Date())
        XCTAssertEqual(service.id, "gb-nr:L01525:2026-09-13")
        XCTAssertEqual(StubURLProtocol.requests.count, 4)
        XCTAssertEqual(bearer(3), "Bearer ACCESS-2")
    }

    func testASecond401IsHttp401WithNoFurtherRetry() async {
        StubURLProtocol.script = [
            .response(status: 200, body: tokenBody("ACCESS-1")), .response(status: 401, body: Data()),
            .response(status: 200, body: tokenBody("ACCESS-2")), .response(status: 401, body: Data())]
        let provider = makeExchangingProvider()
        let error = await thrownError { _ = try await provider.serviceDetails(serviceId: "x", date: Date()) }
        XCTAssertEqual(error as? ProviderError, .http(401))
        XCTAssertEqual(StubURLProtocol.requests.count, 4)
    }

    func testAStaticTokenIsNeverRetriedOn401() async {
        StubURLProtocol.script = [.response(status: 401, body: Data())]
        let provider = makeProvider()
        let error = await thrownError { _ = try await provider.serviceDetails(serviceId: "x", date: Date()) }
        XCTAssertEqual(error as? ProviderError, .http(401))
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
    }

    func testA429IsNotRetriedAndItsHeadersReachTheObserver() async {
        StubURLProtocol.script = [.response(status: 200, body: tokenBody("ACCESS-1")),
                                  .response(status: 429, body: Data(), headers: ["Retry-After": "30", "X-RateLimit-Remaining-Minute": "0"])]
        var seen: [RttResponseInfo] = []
        let provider = makeExchangingProvider(onResponse: { seen.append($0) })
        let error = await thrownError { _ = try await provider.serviceDetails(serviceId: "x", date: Date()) }
        XCTAssertEqual(error as? ProviderError, .rateLimited(retryAfter: 30))
        XCTAssertEqual(StubURLProtocol.requests.count, 2)
        XCTAssertEqual(seen.last?.headers["retry-after"], "30")
        XCTAssertEqual(seen.last?.headers["x-ratelimit-remaining-minute"], "0")
    }

    private func boardBody(scheduled: String) -> Data {
        let service = "{\"scheduleMetadata\":{\"uniqueIdentity\":\"gb-nr:A:2026-12-07\"},\"temporalData\":{\"departure\":{\"scheduleAdvertised\":\"\(scheduled)\"}}}"
        return Data("{\"query\":{\"timeFrom\":\"2026-12-07T14:36:41+00:00\",\"timeTo\":\"2026-12-07T15:36:41+00:00\"},\"services\":[\(service),\(service),\(service)]}".utf8)
    }

    private func stubSession() -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StubURLProtocol.self]
        return URLSession(configuration: configuration)
    }

    func testABoardTwoHoursOutsideTheWindowRaisesATzSuspectNote() async throws {
        StubURLProtocol.script = [.response(status: 200, body: boardBody(scheduled: "2026-12-07T12:50:00Z"))]
        var notes: [String] = []
        let provider = RttProvider(accessToken: "t", session: stubSession(), onNote: { notes.append($0) })
        _ = try await provider.departureBoard(station: waterloo, from: Date())
        XCTAssertEqual(notes.count, 1)
        XCTAssertTrue(notes[0].hasPrefix("tz-suspect board=WAT times=3"))
    }

    func testABoardInsideTheWindowRaisesNoNote() async throws {
        StubURLProtocol.script = [.response(status: 200, body: boardBody(scheduled: "2026-12-07T15:10:00Z"))]
        var notes: [String] = []
        let provider = RttProvider(accessToken: "t", session: stubSession(), onNote: { notes.append($0) })
        _ = try await provider.departureBoard(station: waterloo, from: Date())
        XCTAssertTrue(notes.isEmpty)
    }

    func testFirstTokenInvalidSourceForcesOneLive401ThenRecovers() async throws {
        StubURLProtocol.script = [.response(status: 401, body: Data()),
                                  .response(status: 200, body: tokenBody("ACCESS-1")),
                                  .response(status: 204, body: Data())]
        let session = stubSession()
        let inner = RttAccessTokenSource(refreshToken: "refresh-secret", session: session)
        let provider = RttProvider(tokens: FirstTokenInvalidSource(base: inner), session: session)
        _ = try await provider.departureBoard(station: waterloo, from: Date())
        XCTAssertEqual(StubURLProtocol.requests.count, 3)
        XCTAssertEqual(bearer(0), "Bearer invalid-debug-token")
        XCTAssertEqual(StubURLProtocol.requests[1].url?.path, "/api/get_access_token")
        XCTAssertEqual(bearer(2), "Bearer ACCESS-1")
    }
}
