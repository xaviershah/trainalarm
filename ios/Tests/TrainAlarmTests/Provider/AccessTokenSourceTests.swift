import XCTest
@testable import TrainAlarm

final class TestClock: @unchecked Sendable {
    private let lock = NSLock()
    private var current: Date
    init(_ date: Date) { current = date }
    var now: Date { lock.lock(); defer { lock.unlock() }; return current }
    func advance(_ seconds: TimeInterval) { lock.lock(); current = current.addingTimeInterval(seconds); lock.unlock() }
}

final class AccessTokenSourceTests: XCTestCase {
    private let start = ISO8601DateFormatter().date(from: "2026-12-07T14:33:27Z")!   // validUntil in the fixture is 14:53:27
    private var clock: TestClock!

    override func setUp() {
        super.setUp()
        StubURLProtocol.script = []; StubURLProtocol.requests = []; StubURLProtocol.delay = 0
        clock = TestClock(start)
    }

    private func makeSource(onEvent: (@Sendable (String) -> Void)? = nil) -> RttAccessTokenSource {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StubURLProtocol.self]
        let clock = self.clock!
        return RttAccessTokenSource(refreshToken: "refresh-secret", session: URLSession(configuration: configuration), clock: { clock.now }, onEvent: onEvent)
    }

    private func body(_ token: String = "ACCESS-1", validUntil: String? = "2026-12-07T14:53:27+00:00") -> Data {
        let until = validUntil.map { ",\"validUntil\":\"\($0)\"" } ?? ""
        return Data("{\"token\":\"\(token)\",\"entitlements\":[]\(until)}".utf8)
    }

    private func ok(_ token: String = "ACCESS-1", validUntil: String? = "2026-12-07T14:53:27+00:00") -> StubURLProtocol.Reply {
        .response(status: 200, body: body(token, validUntil: validUntil))
    }

    func testExchangeOutcomesAreReportedWithoutAnyToken() async throws {
        StubURLProtocol.script = [ok(), .response(status: 401, body: Data())]
        let sink = RecordingSink()
        let source = makeSource(onEvent: { sink.log($0) })
        _ = try await source.token()
        clock.advance(19 * 60)
        _ = try? await source.token()
        XCTAssertEqual(sink.lines, ["token exchange ok", "token exchange failed kind=http(401)"])
    }

    func testFirstCallExchangesWithTheRefreshTokenAsBearer() async throws {
        StubURLProtocol.script = [ok()]
        let value = try await makeSource().token()
        XCTAssertEqual(value, "ACCESS-1")
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
        XCTAssertEqual(StubURLProtocol.requests[0].url?.path, "/api/get_access_token")
        XCTAssertEqual(StubURLProtocol.requests[0].value(forHTTPHeaderField: "Authorization"), "Bearer refresh-secret")
    }

    func testTheRealShapeFixtureIsParsedWithItsOffsetValidUntil() async throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "gb-nr-live-token", withExtension: "json", subdirectory: "Fixtures"))
        StubURLProtocol.script = [.response(status: 200, body: try Data(contentsOf: url))]
        let source = makeSource()
        let first = try await source.token()
        XCTAssertEqual(first, "PLACEHOLDER-ACCESS-TOKEN")
        clock.advance(18 * 60 + 1)      // validUntil (14:53:27+00:00) parsed with its offset, then capped at 19 minutes: refresh is due
        StubURLProtocol.script = [ok("ACCESS-2")]
        let second = try await source.token()
        XCTAssertEqual(second, "ACCESS-2")
    }

    func testACachedTokenIsReused() async throws {
        StubURLProtocol.script = [ok()]
        let source = makeSource()
        _ = try await source.token(); clock.advance(300)
        _ = try await source.token()
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
    }

    func testRefreshesWhenSixtySecondsOrLessRemain() async throws {
        StubURLProtocol.script = [ok("ACCESS-1"), ok("ACCESS-2")]
        let source = makeSource()
        _ = try await source.token()
        clock.advance(18 * 60 + 1)          // expiry is start + 19 min, so 59 s remain
        let second = try await source.token()
        XCTAssertEqual(second, "ACCESS-2")
        XCTAssertEqual(StubURLProtocol.requests.count, 2)
    }

    func testExpiryIsCappedAtNineteenMinutesEvenIfValidUntilIsLater() async throws {
        StubURLProtocol.script = [ok("ACCESS-1", validUntil: "2099-01-01T00:00:00+00:00"), ok("ACCESS-2")]
        let source = makeSource()
        _ = try await source.token()
        clock.advance(18 * 60 + 1)
        let r1 = try await source.token()
        XCTAssertEqual(r1, "ACCESS-2")
    }

    func testAnEarlierValidUntilThanTheCapDrivesTheExpiry() async throws {
        StubURLProtocol.script = [ok("ACCESS-1", validUntil: "2026-12-07T14:38:27+00:00"), ok("ACCESS-2")]
        let source = makeSource()
        _ = try await source.token()
        clock.advance(3 * 60 + 59)          // 5 min validUntil: 61 s remain, still cached
        let cached = try await source.token()
        XCTAssertEqual(cached, "ACCESS-1")
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
        clock.advance(2)                    // 4 min 1 s after start: 59 s remain
        let refreshed = try await source.token()
        XCTAssertEqual(refreshed, "ACCESS-2")
        XCTAssertEqual(StubURLProtocol.requests.count, 2)
    }

    func testAnUnparseableValidUntilMeansFifteenMinutes() async throws {
        StubURLProtocol.script = [ok("ACCESS-1", validUntil: "garbage"), ok("ACCESS-2")]
        let source = makeSource()
        _ = try await source.token()
        clock.advance(13 * 60)
        let r2 = try await source.token()
        XCTAssertEqual(r2, "ACCESS-1")      // still cached
        clock.advance(90)                                         // 14.5 min: under the 60 s margin of 15 min
        let r3 = try await source.token()
        XCTAssertEqual(r3, "ACCESS-2")
    }

    func testConcurrentCallersShareOneExchange() async throws {
        StubURLProtocol.script = [ok()]
        StubURLProtocol.delay = 0.2
        let source = makeSource()
        async let a = source.token()
        async let b = source.token()
        let (x, y) = try await (a, b)
        XCTAssertEqual([x, y], ["ACCESS-1", "ACCESS-1"])
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
    }

    func testCancellingOneCallerDoesNotCancelTheExchangeForTheOther() async throws {
        StubURLProtocol.script = [ok()]
        StubURLProtocol.delay = 1.0
        let source = makeSource()
        let first = Task { try await source.token() }
        let second = Task { try await source.token() }
        try await Task.sleep(nanoseconds: 100_000_000)
        first.cancel()
        let value = try await second.value
        XCTAssertEqual(value, "ACCESS-1")
        do { _ = try await first.value; XCTFail("a cancelled caller must not get a token") } catch is CancellationError {}
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
    }

    func testACancelledCallerWhoseExchangeFailsGetsCancellationError() async throws {
        StubURLProtocol.script = [.response(status: 500, body: Data())]
        StubURLProtocol.delay = 0.4
        let source = makeSource()
        let caller = Task { try await source.token() }
        try await Task.sleep(nanoseconds: 100_000_000)
        caller.cancel()
        do { _ = try await caller.value; XCTFail("expected CancellationError") }
        catch is CancellationError {}
        catch { XCTFail("a cancelled caller must get CancellationError, got \(error)") }
    }

    func testAFailedExchangeIsClearedSoTheNextCallRetries() async throws {
        StubURLProtocol.script = [.response(status: 500, body: Data()), ok("ACCESS-2")]
        let source = makeSource()
        do { _ = try await source.token(); XCTFail("expected http(500)") }
        catch { XCTAssertEqual(error as? ProviderError, .http(500)) }
        let value = try await source.token()
        XCTAssertEqual(value, "ACCESS-2")
        XCTAssertEqual(StubURLProtocol.requests.count, 2)
    }

    func testConcurrentWaitersOnAFailingExchangeShareTheSameError() async throws {
        StubURLProtocol.script = [.response(status: 500, body: Data())]
        StubURLProtocol.delay = 0.2
        let source = makeSource()
        let a = Task { try await source.token() }
        let b = Task { try await source.token() }
        for task in [a, b] {
            do { _ = try await task.value; XCTFail("expected http(500)") }
            catch { XCTAssertEqual(error as? ProviderError, .http(500)) }
        }
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
    }

    func testRejectionsAreNotRetriedAndCarryTheStatus() async {
        for status in [401, 403] {
            StubURLProtocol.script = [.response(status: status, body: Data())]; StubURLProtocol.requests = []
            do { _ = try await makeSource().token(); XCTFail("expected http(\(status))") }
            catch { XCTAssertEqual(error as? ProviderError, .http(status)); XCTAssertFalse("\(error)".contains("refresh-secret")) }
            XCTAssertEqual(StubURLProtocol.requests.count, 1, "status \(status) must not be retried")
        }
    }

    func testExchange429CarriesRetryAfterAndIsNotRetried() async {
        StubURLProtocol.script = [.response(status: 429, body: Data(), headers: ["Retry-After": "45"])]
        do { _ = try await makeSource().token(); XCTFail("expected rateLimited") }
        catch { XCTAssertEqual(error as? ProviderError, .rateLimited(retryAfter: 45)) }
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
    }

    func testExchange429WithoutUsableRetryAfterHasNil() async {
        for headers in [[:], ["Retry-After": "soon"], ["Retry-After": "Wed, 21 Oct 2026 07:28:00 GMT"]] as [[String: String]] {
            StubURLProtocol.script = [.response(status: 429, body: Data(), headers: headers)]
            do { _ = try await makeSource().token(); XCTFail("expected rateLimited") }
            catch { XCTAssertEqual(error as? ProviderError, .rateLimited(retryAfter: nil)) }
        }
    }

    func testExchange429IsReportedAsRateLimitedKind() async {
        StubURLProtocol.script = [.response(status: 429, body: Data(), headers: ["Retry-After": "45"])]
        let sink = RecordingSink()
        _ = try? await makeSource(onEvent: { sink.log($0) }).token()
        XCTAssertEqual(sink.lines, ["token exchange failed kind=http(429)"])
    }

    func testAMissingOrEmptyTokenIsMalformed() async {
        for payload in ["{\"token\":\"\"}", "{\"entitlements\":[]}", "not json"] {
            StubURLProtocol.script = [.response(status: 200, body: Data(payload.utf8))]
            do { _ = try await makeSource().token(); XCTFail("expected malformed for \(payload)") }
            catch { guard case .malformed? = error as? ProviderError else { return XCTFail("got \(error)") } }
        }
    }

    func testANetworkFailureIsNetwork() async {
        StubURLProtocol.script = [.fail(.notConnectedToInternet)]
        do { _ = try await makeSource().token(); XCTFail("expected network") }
        catch { guard case .network? = error as? ProviderError else { return XCTFail("got \(error)") } }
    }

    func testInvalidateDropsOnlyTheMatchingToken() async throws {
        StubURLProtocol.script = [ok("ACCESS-1"), ok("ACCESS-2")]
        let source = makeSource()
        _ = try await source.token()
        let keptOther = await source.invalidate("something-else")
        XCTAssertTrue(keptOther)
        let r4 = try await source.token()
        XCTAssertEqual(r4, "ACCESS-1")      // untouched, no new exchange
        _ = await source.invalidate("ACCESS-1")
        let r5 = try await source.token()
        XCTAssertEqual(r5, "ACCESS-2")
    }

    func testStaticTokenNeverWantsARetry() async throws {
        let source = StaticAccessToken(value: "fixed")
        let r6 = try await source.token()
        XCTAssertEqual(r6, "fixed")
        let retry = await source.invalidate("fixed")
        XCTAssertFalse(retry)
    }
}
