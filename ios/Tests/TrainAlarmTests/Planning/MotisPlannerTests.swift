import XCTest
@testable import TrainAlarm

final class MotisPlannerTests: XCTestCase {
    private let base = URL(string: "https://api.transitous.org/api/v6")!
    private let departAt = ISO8601DateFormatter().date(from: "2026-12-23T08:00:00Z")!
    private var directory: StationDirectory!

    override func setUpWithError() throws {
        directory = try StationDirectory.load()
        StubURLProtocol.script = []
        StubURLProtocol.requests = []
        StubURLProtocol.delay = 0
    }

    private func session() -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StubURLProtocol.self]
        return URLSession(configuration: configuration)
    }
    private func planner(base: URL? = nil, now: Date? = nil) -> MotisPlanner {
        MotisPlanner(baseURL: base ?? self.base, directory: directory, userAgent: "TrainAlarm/0.1 (test)", session: session(),
                     now: { now ?? self.departAt })
    }
    private func fixtureData(_ name: String) throws -> Data {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: name, withExtension: "json", subdirectory: "Fixtures"))
        return try Data(contentsOf: url)
    }
    private func query(_ from: String = "RDG", _ to: String = "PAD", when: PlanWhen? = nil) -> PlanQuery {
        PlanQuery(from: directory.station(crs: from)!, to: directory.station(crs: to)!, when: when ?? .departAt(departAt))
    }
    private func items(_ request: URLRequest) -> [String: String] {
        let components = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)!
        return Dictionary(uniqueKeysWithValues: (components.queryItems ?? []).map { ($0.name, $0.value ?? "") })
    }
    private func thrown(_ op: () async throws -> Void) async -> Error? { do { try await op(); return nil } catch { return error } }

    func testRequestCarriesTheDocumentedParameters() async throws {
        StubURLProtocol.reply = .response(status: 200, body: try fixtureData("motis-plan-direct"))
        let page = try await planner().plan(query(), page: nil)
        let request = try XCTUnwrap(StubURLProtocol.requests.first)
        XCTAssertEqual(request.url?.host, "api.transitous.org")
        XCTAssertEqual(request.url?.path, "/api/v6/plan")
        XCTAssertEqual(items(request), [
            "fromPlace": "51.458786,-0.971863", "toPlace": "51.515996,-0.176174", "transitModes": "RAIL",
            "maxPreTransitTime": "60", "maxPostTransitTime": "60", "detailedTransfers": "false",
            "time": "2026-12-23T08:00:00Z", "arriveBy": "false", "numItineraries": "5",
        ])
        XCTAssertEqual(request.value(forHTTPHeaderField: "User-Agent"), "TrainAlarm/0.1 (test)")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Accept"), "application/json")
        XCTAssertEqual(page.journeys.count, 4)
    }

    func testArriveByAndACursorRepeatTheFullQuery() async throws {
        StubURLProtocol.script = [.response(status: 200, body: try fixtureData("motis-plan-arrive-by")),
                                  .response(status: 200, body: try fixtureData("motis-plan-direct-next"))]
        let q = query(when: .arriveBy(departAt))
        let first = try await planner().plan(q, page: nil)
        XCTAssertEqual(items(StubURLProtocol.requests[0])["arriveBy"], "true")
        let later = try XCTUnwrap(first.laterToken)
        // Even if a caller passes another query, the token's own query is the one sent.
        _ = try await planner().plan(query("PAD", "RDG"), page: later)
        let second = items(StubURLProtocol.requests[1])
        XCTAssertEqual(second["pageCursor"], "LATER|1798020060")
        XCTAssertEqual(second["fromPlace"], "51.458786,-0.971863")
        XCTAssertEqual(second["arriveBy"], "true")
        XCTAssertEqual(second["time"], "2026-12-23T08:00:00Z")
        XCTAssertEqual(second["transitModes"], "RAIL")
    }

    func testNowIsResolvedByTheClockAndCarriedInTheToken() async throws {
        let now = ISO8601DateFormatter().date(from: "2026-12-23T07:30:00Z")!
        StubURLProtocol.reply = .response(status: 200, body: try fixtureData("motis-plan-direct"))
        let page = try await planner(now: now).plan(query(when: .now), page: nil)
        XCTAssertEqual(items(try XCTUnwrap(StubURLProtocol.requests.first))["time"], "2026-12-23T07:30:00Z")
        XCTAssertEqual(page.laterToken?.query.when, .departAt(now))
    }

    func testEveryFixtureIsPairedWithItsQueryThroughTheManifest() async throws {
        let manifest = try XCTUnwrap(JSONSerialization.jsonObject(with: fixtureData("motis-plan-manifest")) as? [String: Any])
        let files = try XCTUnwrap(manifest["files"] as? [String: [String: String]])
        let fixed = try XCTUnwrap(manifest["fixedParams"] as? [String: String])
        XCTAssertEqual(files.count, 7)
        for (name, entry) in files {
            StubURLProtocol.requests = []
            StubURLProtocol.reply = .response(status: 200, body: try fixtureData((name as NSString).deletingPathExtension))
            let time = ISO8601DateFormatter().date(from: entry["time"]!)!
            let q = query(entry["from"]!, entry["to"]!, when: entry["arriveBy"] == "true" ? .arriveBy(time) : .departAt(time))
            let token = entry["pageCursor"].map { PageToken(cursor: $0, query: q) }
            _ = try await planner().plan(q, page: token)
            let sent = items(try XCTUnwrap(StubURLProtocol.requests.first))
            XCTAssertEqual(sent["time"], entry["time"], name)
            XCTAssertEqual(sent["arriveBy"], entry["arriveBy"] ?? "false", name)
            XCTAssertEqual(sent["pageCursor"], entry["pageCursor"], name)
            for (key, value) in fixed { XCTAssertEqual(sent[key], value, "\(name) \(key)") }
        }
    }

    func testAnEmptyResultIsAnEmptyPage() async throws {
        StubURLProtocol.reply = .response(status: 200, body: try fixtureData("motis-plan-beyond-horizon"))
        let page = try await planner().plan(query(), page: nil)
        XCTAssertTrue(page.journeys.isEmpty)
    }

    func testFailuresMapToTheExistingProviderErrors() async throws {
        let cases: [(StubURLProtocol.Reply, ProviderError)] = [
            (.response(status: 400, body: Data(#"{"error":"missing parameter: fromPlace"}"#.utf8)), .http(400)),
            (.response(status: 404, body: Data()), .http(404)),
            (.response(status: 500, body: Data()), .http(500)),
            (.response(status: 429, body: Data(), headers: ["Retry-After": "30"]), .rateLimited(retryAfter: 30)),
            (.nonHTTP, .network("response was not HTTP")),
            (.response(status: 200, body: Data()), .malformed("empty response body")),
            (.response(status: 200, body: Data("[]".utf8)), .malformed("top-level response was not a JSON object")),
        ]
        for (reply, expected) in cases {
            StubURLProtocol.reply = reply
            let error = await thrown { _ = try await planner().plan(query(), page: nil) }
            XCTAssertEqual(error as? ProviderError, expected, "\(reply)")
        }
        // The message of a bare URLError is system text, so only the case is pinned.
        StubURLProtocol.reply = .fail(.timedOut)
        let timedOut = await thrown { _ = try await planner().plan(query(), page: nil) }
        guard case .network? = timedOut as? ProviderError else { return XCTFail("expected network, got \(String(describing: timedOut))") }
        StubURLProtocol.reply = .response(status: 200, body: Data("not json".utf8))
        let bad = await thrown { _ = try await planner().plan(query(), page: nil) }
        guard case .malformed(let reason)? = bad as? ProviderError else { return XCTFail("expected malformed, got \(String(describing: bad))") }
        XCTAssertTrue(reason.hasPrefix("invalid JSON"))
    }

    func testCancellationStaysCancellation() async {
        StubURLProtocol.reply = .fail(.cancelled)
        let error = await thrown { _ = try await planner().plan(query(), page: nil) }
        XCTAssertTrue(error is CancellationError)
    }

    func testAStationWithNoCoordinatesThrowsMalformedAndSendsNothing() async {
        let none = Station(id: "XXX", name: "Nowhere", latitude: 0, longitude: 0)
        let error = await thrown { _ = try await planner().plan(PlanQuery(from: none, to: directory.station(crs: "PAD")!, when: .now), page: nil) }
        XCTAssertEqual(error as? ProviderError, .malformed("a station has no coordinates"))
        XCTAssertTrue(StubURLProtocol.requests.isEmpty)
    }

    func testABaseUrlWithATrailingSlashAndAQueryIsNormalised() async throws {
        StubURLProtocol.reply = .response(status: 200, body: try fixtureData("motis-plan-direct"))
        _ = try await planner(base: URL(string: "https://planner.example.com/api/v6/?x=1#f")!).plan(query(), page: nil)
        let url = try XCTUnwrap(StubURLProtocol.requests.first?.url)
        XCTAssertEqual(url.path, "/api/v6/plan")
        XCTAssertFalse(url.absoluteString.contains("x=1"))
        XCTAssertFalse(url.absoluteString.contains("#"))
    }
}
