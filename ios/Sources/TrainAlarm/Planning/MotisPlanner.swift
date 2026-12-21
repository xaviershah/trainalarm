import Foundation

/// The MOTIS 2 `/plan` client. HTTP goes through a `URLSession`, the same seam `RttProvider` uses, so tests pass an
/// ephemeral session whose `protocolClasses` is `StubURLProtocol`.
final class MotisPlanner: JourneyPlanner {
    static let timeout: TimeInterval = 20

    private let baseURL: URL
    private let directory: StationDirectory
    private let userAgent: String
    private let session: URLSession
    private let now: () -> Date

    init(baseURL: URL, directory: StationDirectory, userAgent: String, session: URLSession = .shared,
         now: @escaping () -> Date = Date.init) {
        self.baseURL = Self.normalised(baseURL)
        self.directory = directory
        self.userAgent = userAgent
        self.session = session
        self.now = now
    }

    func plan(_ query: PlanQuery, page: PageToken?) async throws -> PlanPage {
        let effective = page?.query ?? Self.resolved(query, now: now())
        let request = try Self.request(baseURL: baseURL, query: effective, cursor: page?.cursor, userAgent: userAgent)
        let json = try await send(request)
        return try MotisMapper.page(json, query: effective, directory: directory)
    }

    /// `now` becomes a fixed departure, so a later page asks about the same moment.
    static func resolved(_ query: PlanQuery, now: Date) -> PlanQuery {
        if case .now = query.when { return PlanQuery(from: query.from, to: query.to, when: .departAt(now)) }
        return query
    }

    static func request(baseURL: URL, query: PlanQuery, cursor: String?, userAgent: String) throws -> URLRequest {
        guard query.from.hasCoordinate, query.to.hasCoordinate else { throw ProviderError.malformed("a station has no coordinates") }
        let time: Date, arriveBy: Bool
        switch query.when {
        case .now: throw ProviderError.malformed("the query time was not resolved")
        case .departAt(let date): (time, arriveBy) = (date, false)
        case .arriveBy(let date): (time, arriveBy) = (date, true)
        }
        var items = [
            "fromPlace": place(query.from), "toPlace": place(query.to), "transitModes": "RAIL",
            "maxPreTransitTime": String(PlanConfig.walkCapSeconds), "maxPostTransitTime": String(PlanConfig.walkCapSeconds),
            "detailedTransfers": "false", "time": ISO8601DateFormatter().string(from: time),
            "arriveBy": arriveBy ? "true" : "false", "numItineraries": String(PlanConfig.pageSize),
        ]
        if let cursor { items["pageCursor"] = cursor }
        var components = URLComponents(url: baseURL.appendingPathComponent("plan"), resolvingAgainstBaseURL: false)!
        components.queryItems = items.sorted { $0.key < $1.key }.map { URLQueryItem(name: $0.key, value: $0.value) }
        var request = URLRequest(url: components.url!, timeoutInterval: timeout)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        return request
    }

    /// "lat,lon" with six decimals, identical on both platforms (no exponent form).
    private static func place(_ station: Station) -> String { String(format: "%.6f,%.6f", station.latitude, station.longitude) }

    private static func normalised(_ url: URL) -> URL {
        guard var components = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return url }
        components.query = nil
        components.fragment = nil
        while components.path.hasSuffix("/") { components.path.removeLast() }
        return components.url ?? url
    }

    /// One round trip. Transport failures map to `ProviderError`; cancellation stays `CancellationError`.
    private func send(_ request: URLRequest) async throws -> [String: Any] {
        let result: (Data, URLResponse)
        do { result = try await session.data(for: request) }
        catch let error as URLError where error.code == .cancelled { throw CancellationError() }
        catch let error as URLError { throw ProviderError.network(error.localizedDescription) }
        guard let http = result.1 as? HTTPURLResponse else { throw ProviderError.network("response was not HTTP") }
        if http.statusCode == 429 { throw ProviderError.rateLimited(retryAfter: RetryAfter.parse(http)) }
        guard (200...299).contains(http.statusCode) else { throw ProviderError.http(http.statusCode) }
        guard !result.0.isEmpty else { throw ProviderError.malformed("empty response body") }
        let object: Any
        do { object = try JSONSerialization.jsonObject(with: result.0) }
        catch { throw ProviderError.malformed("invalid JSON: \(error.localizedDescription)") }
        guard let json = object as? [String: Any] else { throw ProviderError.malformed("top-level response was not a JSON object") }
        return json
    }
}
