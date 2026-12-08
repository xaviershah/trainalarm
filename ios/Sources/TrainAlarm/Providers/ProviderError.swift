import Foundation

/// How a `TrainDataProvider` call can fail. Identical on every provider and on
/// both platforms, so tracking code can treat "the feed is down" the same
/// everywhere. Cancellation is NOT an error: it propagates as `CancellationError`.
enum ProviderError: Error, Equatable {
    /// Transport failure: no connection, timeout, DNS, TLS, or a non-HTTP response.
    case network(String)
    /// Non-2xx HTTP status.
    case http(Int)
    /// HTTP 429. `retryAfter` is the whole-second `Retry-After` value, capped at 900; nil when absent or unusable.
    case rateLimited(retryAfter: TimeInterval?)
    /// Body was not valid JSON, was empty on a 200, or a required field was missing.
    case malformed(String)
    /// A capability the provider deliberately lacks (e.g. free-text station search).
    case notImplemented(String)
}

/// Reads a `Retry-After` header. Only the whole-seconds form counts; an HTTP-date or junk gives nil.
enum RetryAfter {
    static let cap: TimeInterval = 900

    static func parse(_ value: String?) -> TimeInterval? {
        guard let text = value?.trimmingCharacters(in: .whitespaces), !text.isEmpty,
              text.allSatisfy({ $0.isASCII && $0.isNumber }) else { return nil }
        guard let seconds = Int(text) else { return cap }   // all digits but too long for an Int: certainly over the cap
        return min(TimeInterval(seconds), cap)
    }

    /// Case-insensitive lookup in an `HTTPURLResponse`.
    static func parse(_ http: HTTPURLResponse) -> TimeInterval? {
        parse(http.value(forHTTPHeaderField: "Retry-After"))
    }
}
