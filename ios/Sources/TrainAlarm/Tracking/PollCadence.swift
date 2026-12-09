import Foundation

/// Pure rules for how long the tracker waits between polls.
enum PollCadence {
    static let maxBackoff: TimeInterval = 600

    /// Wait before the next poll, from the time left until the alarm fires: more than 60 min gives
    /// 180 s, 20 to 60 min (both ends inclusive) gives 90 s, under 20 min (or no/past fire time)
    /// gives `base`.
    static func interval(base: TimeInterval, fireAt: Date?, now: Date) -> TimeInterval {
        guard let fireAt else { return base }
        let remaining = fireAt.timeIntervalSince(now)
        if remaining > 3600 { return 180 }
        if remaining >= 1200 { return 90 }
        return base
    }

    /// Wait after the `consecutive`-th rate-limited poll in a row (1 for the first): the larger of
    /// the server's `Retry-After` and a backoff that starts at `interval`, doubles per 429 and caps at 600 s.
    static func rateLimitedWait(interval: TimeInterval, consecutive: Int, retryAfter: TimeInterval?) -> TimeInterval {
        let doublings = Double(max(0, consecutive - 1))
        let backoff = min(maxBackoff, interval * pow(2, doublings))
        return max(retryAfter ?? 0, backoff)
    }
}
