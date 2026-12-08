import Foundation

/// Supplies the bearer token for RTT data calls (spec §4.1).
protocol AccessTokenSource: Sendable {
    func token() async throws -> String
    /// Drops the cached token if it is `rejected`. Returns true when asking again could give a different token.
    func invalidate(_ rejected: String) async -> Bool
}

/// A fixed token: used by tests and by anything that already holds a long-life access token.
struct StaticAccessToken: AccessTokenSource {
    let value: String
    func token() async throws -> String { value }
    func invalidate(_ rejected: String) async -> Bool { false }
}

/// Exchanges the long-life refresh token for a ~20 minute access token (V1). Debug builds on the developer's
/// own devices only: RTT forbids a token in a distributed app.
actor RttAccessTokenSource: AccessTokenSource {
    static let maxAge: TimeInterval = 19 * 60
    static let fallbackAge: TimeInterval = 15 * 60
    static let refreshMargin: TimeInterval = 60

    private let refreshToken: String
    private let session: URLSession
    private let clock: @Sendable () -> Date
    private let baseUrl = URL(string: "https://data.rtt.io")!
    private var cached: (value: String, expires: Date)?
    private var inFlight: Task<String, Error>?
    private let onEvent: (@Sendable (String) -> Void)?

    init(refreshToken: String, session: URLSession = .shared, clock: @escaping @Sendable () -> Date = { Date() },
         onEvent: (@Sendable (String) -> Void)? = nil) {
        self.refreshToken = refreshToken
        self.session = session
        self.clock = clock
        self.onEvent = onEvent
    }

    func token() async throws -> String {
        if let cached, cached.expires.timeIntervalSince(clock()) > Self.refreshMargin { return cached.value }
        let task: Task<String, Error>
        if let existing = inFlight {
            task = existing
        } else {
            // Unstructured on purpose: cancelling one caller must not cancel the exchange for the others.
            task = Task { try await self.exchange() }
            inFlight = task
        }
        let value: String
        do { value = try await task.value }
        catch { try Task.checkCancellation(); throw error }   // a cancelled caller gets CancellationError, not the exchange's error
        try Task.checkCancellation()   // a cancelled caller still gets CancellationError
        return value
    }

    func invalidate(_ rejected: String) async -> Bool {
        if cached?.value == rejected { cached = nil }
        return true
    }

    private func exchange() async throws -> String {
        defer { inFlight = nil }
        do {
            let value = try await performExchange()
            onEvent?("token exchange ok")
            return value
        } catch let error as ProviderError {
            onEvent?("token exchange failed kind=\(Self.kind(of: error))")
            throw error
        }   // a CancellationError passes straight through and is not reported
    }

    private static func kind(of error: ProviderError) -> String {
        switch error {
        case .network: return "network"
        case .http(let code): return "http(\(code))"
        case .rateLimited: return "http(429)"
        case .malformed: return "malformed"
        case .notImplemented: return "notImplemented"
        }
    }

    private func performExchange() async throws -> String {
        var request = URLRequest(url: baseUrl.appendingPathComponent("/api/get_access_token"))
        request.setValue("Bearer \(refreshToken)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.timeoutInterval = 10   // a cancelled caller still waits for the shared exchange, so keep it short
        let data: Data
        let response: URLResponse
        do { (data, response) = try await session.data(for: request) }
        catch let error as URLError where error.code == .cancelled { throw CancellationError() }
        catch let error as URLError { throw ProviderError.network(error.localizedDescription) }
        guard let http = response as? HTTPURLResponse else { throw ProviderError.network("response was not HTTP") }
        if http.statusCode == 429 { throw ProviderError.rateLimited(retryAfter: RetryAfter.parse(http)) }
        guard (200...299).contains(http.statusCode) else { throw ProviderError.http(http.statusCode) }
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let value = object["token"] as? String, !value.isEmpty else {
            throw ProviderError.malformed("access-token response had no token")
        }
        let now = clock()
        let validUntil = (object["validUntil"] as? String).flatMap(Self.parseTime)
        let expires = min(validUntil ?? now.addingTimeInterval(Self.fallbackAge), now.addingTimeInterval(Self.maxAge))
        cached = (value, expires)
        return value
    }

    /// `validUntil` carries an offset (V1); fractional seconds are accepted too.
    private static func parseTime(_ text: String) -> Date? {
        if let date = ISO8601DateFormatter().date(from: text) { return date }
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return fractional.date(from: text)
    }
}
