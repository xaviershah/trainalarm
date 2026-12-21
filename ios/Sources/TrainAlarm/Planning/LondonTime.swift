import Foundation

/// London wall-clock helpers shared by the matcher, the planner UI and the demo planner.
enum LondonTime {
    static let zone = TimeZone(identifier: "Europe/London")!

    static var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        return calendar
    }

    /// True when both instants fall on the same London calendar day.
    static func sameDay(_ a: Date, _ b: Date) -> Bool { calendar.isDate(a, inSameDayAs: b) }

    /// A London wall-clock time as an instant, with one rule on both platforms (Android: `atZone`): a time that does not
    /// exist (clocks go forward) is read with the offset from before the change, which moves it forward; a time that
    /// happens twice takes the first occurrence. Written with `secondsFromGMT(for:)` on purpose, so the result does not
    /// depend on how `Calendar` treats gaps (unverified); `LondonTimeTests` is the proof.
    static func date(year: Int, month: Int, day: Int, hour: Int, minute: Int) -> Date? {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(identifier: "UTC")!
        guard let wall = utc.date(from: DateComponents(year: year, month: month, day: day, hour: hour, minute: minute)) else { return nil }
        let before = zone.secondsFromGMT(for: wall.addingTimeInterval(-86_400))
        let after = zone.secondsFromGMT(for: wall.addingTimeInterval(86_400))
        let valid = Set([before, after])
            .map { (offset: Int) in (offset, wall.addingTimeInterval(-Double(offset))) }
            .filter { zone.secondsFromGMT(for: $0.1) == $0.0 }
            .map(\.1)
        return valid.min() ?? wall.addingTimeInterval(-Double(before))
    }
}
