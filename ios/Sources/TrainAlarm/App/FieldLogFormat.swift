import Foundation

/// Pure builders for field-log lines. No token, no URL query and no position ever goes into a line (spec §4.5).
enum FieldLogFormat {
    static func iso(_ date: Date?) -> String {
        guard let date else { return "-" }
        return ISO8601DateFormatter().string(from: date)
    }

    /// Truncates to a whole number; NaN and infinity become 0 and huge values clamp, so formatting can never trap.
    private static func whole(_ value: Double) -> Int {
        guard value.isFinite else { return 0 }
        if value >= Double(Int.max) { return Int.max }
        if value <= Double(Int.min) { return Int.min }
        return Int(value)
    }

    /// Whole minutes late (negative means early): "7m", or "-" when either time is unknown.
    static func delay(eta: Date?, scheduled: Date?) -> String {
        guard let eta, let scheduled else { return "-" }
        return "\(whole((eta.timeIntervalSince(scheduled) / 60).rounded()))m"
    }

    static func http(_ info: RttResponseInfo) -> String {
        func header(_ name: String) -> String { info.headers[name] ?? "-" }
        return "http path=\(info.path) status=\(info.status) rl-min=\(header("x-ratelimit-remaining-minute"))"
            + " rl-hour=\(header("x-ratelimit-remaining-hour")) rl-day=\(header("x-ratelimit-remaining-day"))"
            + " rl-week=\(header("x-ratelimit-remaining-week")) retry-after=\(header("retry-after"))"
    }

    static func failure(_ kind: FailureKind) -> String {
        switch kind {
        case .network: return "network"
        case .http(let code): return "http(\(code))"
        case .malformed: return "malformed"
        case .other: return "other"
        }
    }

    static func providerError(_ error: Error) -> String {
        guard let error = error as? ProviderError else { return "other" }
        switch error {
        case .network: return "network"
        case .http(let code): return "http(\(code))"
        case .rateLimited: return "http(429)"
        case .malformed: return "malformed"
        case .notImplemented: return "notImplemented"
        }
    }

    static func event(_ event: TrackerEvent) -> String {
        switch event {
        case let .etaChanged(old, new, fireAt):
            return "event etaChanged old=\(iso(old)) new=\(iso(new)) fireAt=\(iso(fireAt))"
        case let .destinationLost(at): return "event destinationLost at=\(iso(at))"
        case let .serviceCancelled(at): return "event serviceCancelled at=\(iso(at))"
        case let .destinationRestored(newEta): return "event destinationRestored newEta=\(iso(newEta))"
        case let .feedLost(lastGoodAt, kind): return "event feedLost lastGood=\(iso(lastGoodAt)) kind=\(failure(kind))"
        case let .etaEstimated(eta, source, staleness, rescheduled):
            let name = source == .gpsPace ? "gpsPace" : "lastKnownTrajectory"
            return "event etaEstimated eta=\(iso(eta)) source=\(name) staleness=\(whole(staleness))s rescheduled=\(rescheduled)"
        case let .feedRecovered(outage, freshEta, delta):
            return "event feedRecovered outage=\(whole(outage))s freshEta=\(iso(freshEta)) delta=\(delta.map { "\(whole($0))s" } ?? "-")"
        case let .alarmSchedulingFailed(fireAt, message): return "event alarmSchedulingFailed fireAt=\(iso(fireAt)) message=\(message)"
        case let .arrived(at): return "event arrived at=\(iso(at))"
        }
    }

    /// Accuracy and age only: the position itself is never logged.
    static func fix(_ fix: LocationFix?, now: Date, maxAccuracy: Double, maxAge: TimeInterval) -> String {
        guard let fix else { return "fix none" }
        let age = now.timeIntervalSince(fix.timestamp)
        // CoreLocation reports an invalid fix as accuracy infinity: say so rather than print a misleading number.
        guard fix.accuracy.isFinite else { return "fix accuracy=invalid age=\(whole(age))s usable=false" }
        let usable = fix.accuracy <= maxAccuracy && age <= maxAge
        return "fix accuracy=\(whole(fix.accuracy))m age=\(whole(age))s usable=\(usable)"
    }

    /// Defence in depth: removes anything that looks like a token, a bearer header or a URL query, and any line break.
    static func sanitize(_ text: String) -> String {
        var result = text.replacingOccurrences(of: "\r", with: " ").replacingOccurrences(of: "\n", with: " ")
        for (pattern, replacement) in [
            (#"Bearer\s+\S+"#, "Bearer [token]"),
            (#"eyJ[A-Za-z0-9_-]{5,}(\.[A-Za-z0-9_-]+){0,2}"#, "[token]"),
            (#"\?\S*"#, "[query]"),
        ] {
            let options: String.CompareOptions = pattern.hasPrefix("Bearer") ? [.regularExpression, .caseInsensitive] : .regularExpression
            result = result.replacingOccurrences(of: pattern, with: replacement, options: options)
        }
        return result
    }
}
