import Foundation

/// What the provider saw on one HTTP response. Header names are lowercased. Used by tests and, later, the field log.
struct RttResponseInfo: Equatable {
    let path: String
    let status: Int
    let headers: [String: String]
}

/// Realtime Trains' next-generation API (data.rtt.io, gb-nr namespace).
/// Schema verified against the real OpenAPI spec on 2026-09-13 - see
/// docs/spec.md §3. NOT the legacy api.rtt.io, which RTT is shutting down
/// 30 Sep 2026.
///
/// Bearer tokens come from an `AccessTokenSource` (the real app exchanges a long-life refresh token
/// from https://api-portal.rtt.io). Per RTT's docs a token must not ship inside a distributable
/// client app; fine for the developer's own devices.
final class RttProvider: TrainDataProvider {
    /// nil = no-auth mode (a proxy holds the RTT token): no Authorization header, no exchange, no 401 retry.
    private let tokens: AccessTokenSource?
    private let baseUrl: URL
    private let session: URLSession

    private let onResponse: ((RttResponseInfo) -> Void)?
    private let onNote: ((String) -> Void)?

    static let defaultBaseUrl = URL(string: "https://data.rtt.io")!

    init(tokens: AccessTokenSource, session: URLSession = .shared, onResponse: ((RttResponseInfo) -> Void)? = nil,
         onNote: ((String) -> Void)? = nil, baseUrl: URL = RttProvider.defaultBaseUrl) {
        self.tokens = tokens
        self.baseUrl = Self.normalised(baseUrl)
        self.session = session
        self.onResponse = onResponse
        self.onNote = onNote
    }

    /// No-auth mode for a proxy: requests go to `proxyBaseUrl` with no Authorization header.
    init(proxyBaseUrl: URL, session: URLSession = .shared, onResponse: ((RttResponseInfo) -> Void)? = nil,
         onNote: ((String) -> Void)? = nil) {
        self.tokens = nil
        self.baseUrl = Self.normalised(proxyBaseUrl)
        self.session = session
        self.onResponse = onResponse
        self.onNote = onNote
    }

    /// A fixed bearer token that is never refreshed.
    convenience init(accessToken: String, session: URLSession = .shared, onResponse: ((RttResponseInfo) -> Void)? = nil,
                     onNote: ((String) -> Void)? = nil, baseUrl: URL = RttProvider.defaultBaseUrl) {
        self.init(tokens: StaticAccessToken(value: accessToken), session: session, onResponse: onResponse, onNote: onNote,
                  baseUrl: baseUrl)
    }

    /// Drops any query, fragment and trailing slash so appended paths never produce `//` or inherit a query.
    private static func normalised(_ url: URL) -> URL {
        guard var components = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return url }
        components.query = nil
        components.fragment = nil
        while components.path.hasSuffix("/") { components.path.removeLast() }
        return components.url ?? url
    }

    func searchStations(query: String) async throws -> [Station] {
        // RTT's API is location-code based (CRS/TIPLOC), not a free-text
        // station search endpoint - see docs/spec.md §3. A real
        // implementation needs a separate static station name->code
        // dataset to resolve free text before calling /gb-nr/location.
        // Left unimplemented rather than guessed.
        throw ProviderError.notImplemented(
            "RTT has no free-text station search endpoint; resolve to a CRS/TIPLOC code via a static station list first."
        )
    }

    func departureBoard(station: Station, from: Date, callingAt: Station?) async throws -> [Service] {
        let iso = ISO8601DateFormatter().string(from: from)
        var query = ["code": station.id, "timeFrom": iso]
        // filterTo: only trains that subsequently call at this location (/gb-nr/location in the RTT spec).
        if let callingAt { query["filterTo"] = callingAt.id }
        // 204 is "valid query, no services found": an empty board, not an error.
        guard let json = try await getJSON(path: "/gb-nr/location", query: query) else {
            return []
        }
        let services = (json["services"] as? [Any] ?? []).compactMap { $0 as? [String: Any] }
        let summaries = try services.map { try RttMapper.serviceSummary($0, atStation: station) }
        // Self-check (spec §4.3): the board echoes its window with an offset. If most times sit far outside it,
        // the offset-less times were probably read in the wrong timezone. Logged only; changes nothing.
        if let window = json["query"] as? [String: Any],
           let windowFrom = RttMapper.parseTime(window["timeFrom"] as? String),
           let windowTo = RttMapper.parseTime(window["timeTo"] as? String) {
            let times = summaries.compactMap { $0.journey.stops.first.flatMap { $0.scheduledArrival ?? $0.scheduledDeparture } }
            if RttMapper.timesLookShifted(times, from: windowFrom, to: windowTo) {
                let iso = ISO8601DateFormatter()
                onNote?("tz-suspect board=\(station.id) times=\(times.count) window=\(iso.string(from: windowFrom))/\(iso.string(from: windowTo))")
            }
        }
        return summaries
    }

    /// `date` is currently ignored: `serviceId` already identifies the day. Reuse `service.id` when polling.
    func serviceDetails(serviceId: String, date: Date) async throws -> Service {
        // The board returns "gb-nr:G77010:2026-12-07" but /gb-nr/service wants "G77010:2026-12-07" (spec §2 V3).
        let identity = serviceId.hasPrefix("gb-nr:") ? String(serviceId.dropFirst("gb-nr:".count)) : serviceId
        guard let json = try await getJSON(path: "/gb-nr/service", query: ["uniqueIdentity": identity]) else {
            throw ProviderError.malformed("empty (204) response")
        }
        guard let service = json["service"] as? [String: Any] else {
            throw ProviderError.malformed("missing 'service' object")
        }
        return try RttMapper.fullService(service)
    }

    private func getJSON(path: String, query: [String: String]) async throws -> [String: Any]? {
        guard let tokens else {
            let (data, http) = try await send(path: path, query: query, token: nil)
            return try decode(data: data, http: http)
        }
        var token = try await tokens.token()
        var (data, http) = try await send(path: path, query: query, token: token)
        if http.statusCode == 401, await tokens.invalidate(token) {
            token = try await tokens.token()
            (data, http) = try await send(path: path, query: query, token: token)
        }
        return try decode(data: data, http: http)
    }

    /// One HTTP round trip. Maps transport failures to `ProviderError`; cancellation stays `CancellationError`.
    private func send(path: String, query: [String: String], token: String?) async throws -> (Data, HTTPURLResponse) {
        var components = URLComponents(url: baseUrl.appendingPathComponent(path), resolvingAgainstBaseURL: false)!
        components.queryItems = query.map { URLQueryItem(name: $0.key, value: $0.value) }
        var request = URLRequest(url: components.url!)
        if let token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let result: (Data, URLResponse)
        do { result = try await session.data(for: request) }
        catch let error as URLError where error.code == .cancelled { throw CancellationError() }
        catch let error as URLError { throw ProviderError.network(error.localizedDescription) }
        guard let http = result.1 as? HTTPURLResponse else { throw ProviderError.network("response was not HTTP") }
        var headers: [String: String] = [:]
        for (key, value) in http.allHeaderFields { headers["\(key)".lowercased()] = "\(value)" }
        onResponse?(RttResponseInfo(path: path, status: http.statusCode, headers: headers))
        return (result.0, http)
    }

    /// Returns nil for HTTP 204.
    private func decode(data: Data, http: HTTPURLResponse) throws -> [String: Any]? {
        if http.statusCode == 204 { return nil }
        if http.statusCode == 429 { throw ProviderError.rateLimited(retryAfter: RetryAfter.parse(http)) }
        guard (200...299).contains(http.statusCode) else { throw ProviderError.http(http.statusCode) }
        guard !data.isEmpty else { throw ProviderError.malformed("empty response body") }
        let object: Any
        do { object = try JSONSerialization.jsonObject(with: data) }
        catch { throw ProviderError.malformed("invalid JSON: \(error.localizedDescription)") }
        guard let json = object as? [String: Any] else { throw ProviderError.malformed("top-level response was not a JSON object") }
        return json
    }
}

/// Pure JSON -> domain-model mapping, factored out so it's testable against
/// fixture JSON without a network call. Field names here must match the
/// verified schema in docs/spec.md §3 - do not add a field without checking
/// it against the real spec first.
enum RttMapper {
    /// True when fewer than half of a board's times fall inside the window RTT echoed (10 minutes of slack each side;
    /// needs 3 or more times). On the real 2026-12-07 board an unshifted board has 24 of 24 inside, and a one-hour
    /// shift either way leaves 5 or 3 of 24 inside. (A "most are outside" rule misses a one-hour shift: only 12 of 24.)
    static func timesLookShifted(_ times: [Date], from: Date, to: Date) -> Bool {
        guard times.count >= 3 else { return false }
        let slack: TimeInterval = 10 * 60
        let inside = times.filter { $0 >= from.addingTimeInterval(-slack) && $0 <= to.addingTimeInterval(slack) }
        return inside.count * 2 < times.count
    }


    static func station(from geographicLocation: [String: Any]) -> Station {
        let shortCodes = geographicLocation["shortCodes"] as? [String]
        let description = geographicLocation["description"] as? String ?? "UNKNOWN"
        let id = shortCodes?.first ?? description
        return Station(
            id: id,
            name: description,
            // RTT's GeographicLocation doesn't carry lat/lon - a separate
            // static station dataset supplies coordinates for GPS use.
            // See docs/spec.md §3.
            latitude: 0,
            longitude: 0
        )
    }

    private static let londonZone = TimeZone(identifier: "Europe/London")!

    static func parseTime(_ iso: String?) -> Date? {
        guard let iso, !iso.isEmpty else { return nil }
        if let date = ISO8601DateFormatter().date(from: iso) { return date }
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let date = fractional.date(from: iso) { return date }
        return parseLondonLocal(iso)
    }

    /// RTT sends most times with no offset, meaning local time at the queried location (spec §2 V4, V5).
    /// A time in the skipped spring hour shifts forward; a time in the repeated autumn hour is the FIRST
    /// occurrence. `DateFormatter` alone returns the second occurrence, so the overlap is resolved here.
    /// `DateFormatter` rolls over impossible fields (Feb 30, hour 24) instead of rejecting them; the spec says
    /// malformed is nil on both platforms, so check the fields are a real calendar date and clock time first.
    private static func isRealLocalTimestamp(_ text: String) -> Bool {
        let digits = text.split(whereSeparator: { "-T:".contains($0) }).compactMap { Int($0) }
        guard digits.count == 6, text.count == 19 else { return false }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        let parts = DateComponents(year: digits[0], month: digits[1], day: digits[2])
        guard let date = calendar.date(from: parts),
              calendar.dateComponents([.year, .month, .day], from: date) == parts else { return false }
        return digits[3] < 24 && digits[4] < 60 && digits[5] < 60
    }

    private static func parseLondonLocal(_ text: String) -> Date? {
        // An explicit Gregorian calendar in the London zone is required: without it the formatter returns nil for a
        // local time that does not exist (the skipped spring hour). Found by running this code in the plan dry-run.
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = londonZone
        let formatter = DateFormatter()
        formatter.calendar = calendar
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = londonZone
        formatter.dateFormat = "yyyy-MM-dd'T'HH:mm:ss"
        guard isRealLocalTimestamp(text), let candidate = formatter.date(from: text) else { return nil }
        let earlier = candidate.addingTimeInterval(-3600)
        // If one hour earlier reads as the same local text, the local time happens twice: take the first.
        return formatter.string(from: earlier) == text ? earlier : candidate
    }

    /// Best real-time instant for one activity (arrival/departure), per IndividualTemporalData.
    private static func bestRealtime(_ temporal: [String: Any]?) -> Date? {
        guard let temporal else { return nil }
        return parseTime(temporal["realtimeActual"] as? String)
            ?? parseTime(temporal["realtimeForecast"] as? String)
            ?? parseTime(temporal["realtimeEstimate"] as? String)
    }

    private static func scheduled(_ temporal: [String: Any]?) -> Date? {
        parseTime(temporal?["scheduleAdvertised"] as? String)
    }

    private static func isActivityCancelled(_ activity: [String: Any]?) -> Bool {
        activity?["isCancelled"] as? Bool ?? false
    }

    /// `displayAs` is per location, not per activity. Absent or JSON null is nil;
    /// an unrecognised string is `.unknown`.
    private static func displayAs(_ raw: Any?) -> StopDisplay? {
        guard let value = raw as? String else { return nil }
        switch value {
        case "CALL": return .call
        case "CANCELLED": return .cancelled
        case "DIVERTED": return .diverted
        case "STARTS": return .starts
        case "TERMINATES": return .terminates
        case "PASS": return .pass
        default: return .unknown
        }
    }

    /// The platform for a location: actual, then forecast, then planned, trimmed. "0" is a real platform, so
    /// only nil and blank are skipped.
    static func platform(_ metadata: [String: Any]?) -> String? {
        guard let platforms = metadata?["platform"] as? [String: Any] else { return nil }
        for key in ["actual", "forecast", "planned"] {
            if let value = (platforms[key] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty { return value }
        }
        return nil
    }

    /// Builds a `Stop` from one location's `temporalData`. The `pass` activity is
    /// deliberately not mapped: a PASS stop has nil arrival and departure.
    private static func makeStop(station: Station, temporal: [String: Any], metadata: [String: Any]?) -> Stop {
        let arrival = temporal["arrival"] as? [String: Any]
        let departure = temporal["departure"] as? [String: Any]
        return Stop(
            station: station,
            scheduledArrival: scheduled(arrival),
            scheduledDeparture: scheduled(departure),
            estimatedArrival: bestRealtime(arrival),
            estimatedDeparture: bestRealtime(departure),
            isArrivalCancelled: isActivityCancelled(arrival),
            isDepartureCancelled: isActivityCancelled(departure),
            displayAs: displayAs(temporal["displayAs"]),
            hasArrived: parseTime(arrival?["realtimeActual"] as? String) != nil,
            platform: platform(metadata)
        )
    }

    /// Maps one entry of NetworkRailServiceLocations into a `Stop`.
    static func stop(from serviceLocation: [String: Any]) throws -> Stop {
        guard let locationJSON = serviceLocation["location"] as? [String: Any],
              let temporal = serviceLocation["temporalData"] as? [String: Any] else {
            throw ProviderError.malformed("service location missing 'location' or 'temporalData'")
        }
        return makeStop(station: station(from: locationJSON), temporal: temporal,
                        metadata: serviceLocation["locationMetadata"] as? [String: Any])
    }

    /// A /gb-nr/location entry only carries this one station's temporal data
    /// plus origin/destination - not the full calling pattern. This builds a
    /// single-stop Journey suitable for a departure-board picker screen;
    /// call `RttProvider.serviceDetails` afterward for the full stop list.
    static func serviceSummary(_ lineUp: [String: Any], atStation: Station) throws -> Service {
        guard let scheduleMetadata = lineUp["scheduleMetadata"] as? [String: Any],
              let uniqueIdentity = scheduleMetadata["uniqueIdentity"] as? String,
              let temporal = lineUp["temporalData"] as? [String: Any] else {
            throw ProviderError.malformed("location line-up missing scheduleMetadata/temporalData")
        }
        let thisStop = makeStop(station: atStation, temporal: temporal, metadata: lineUp["locationMetadata"] as? [String: Any])
        let originPairs = lineUp["origin"] as? [[String: Any]]
        let destinationPairs = lineUp["destination"] as? [[String: Any]]
        let origin = originPairs?.first.flatMap { $0["location"] as? [String: Any] }.map(station) ?? atStation
        let destination = destinationPairs?.first.flatMap { $0["location"] as? [String: Any] }.map(station) ?? atStation

        let operatorName = (scheduleMetadata["operator"] as? [String: Any])?["name"] as? String ?? "Unknown"
        return Service(
            id: uniqueIdentity,
            operatorName: operatorName,
            journey: try Journey(origin: origin, destination: destination, stops: [thisStop])
        )
    }

    /// Maps a full /gb-nr/service response body into a `Service` with its complete stop list.
    static func fullService(_ service: [String: Any]) throws -> Service {
        guard let scheduleMetadata = service["scheduleMetadata"] as? [String: Any],
              let uniqueIdentity = scheduleMetadata["uniqueIdentity"] as? String,
              let locations = service["locations"] as? [[String: Any]] else {
            throw ProviderError.malformed("service missing scheduleMetadata/locations")
        }
        let stops = try locations.map { try stop(from: $0) }
        guard let firstStop = stops.first, let lastStop = stops.last else {
            throw ProviderError.malformed("service had no locations")
        }

        let originPairs = service["origin"] as? [[String: Any]]
        let destinationPairs = service["destination"] as? [[String: Any]]
        let origin = originPairs?.first.flatMap { $0["location"] as? [String: Any] }.map(station) ?? firstStop.station
        let destination = destinationPairs?.first.flatMap { $0["location"] as? [String: Any] }.map(station) ?? lastStop.station

        let operatorName = (scheduleMetadata["operator"] as? [String: Any])?["name"] as? String ?? "Unknown"
        return Service(
            id: uniqueIdentity,
            operatorName: operatorName,
            journey: try Journey(origin: origin, destination: destination, stops: stops)
        )
    }
}
