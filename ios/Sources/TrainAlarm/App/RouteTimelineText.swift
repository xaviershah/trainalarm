import Foundation

/// The words on the tracking screen's route timeline: header, row labels, position and notices. Pure, so the
/// wording is unit-tested; the view only lays them out. Times go through `TimeText`, so they are London time.
enum RouteTimelineText {
    static let routeChanged = "Route changed"

    /// The time and delay a row shows. The destination row shows the tracker's live `eta` when it differs from the polled time.
    static func display(_ row: RouteTimeline.Row, eta: Date?) -> (time: Date?, delayMinutes: Int?) {
        guard row.isDestination, let eta, eta != row.time else { return (row.time, row.delayMinutes) }
        let delay = row.scheduledTime.map { Int((eta.timeIntervalSince($0) / 60).rounded()) }
        return (eta, delay)
    }

    static func timeText(_ row: RouteTimeline.Row, eta: Date?) -> String? {
        display(row, eta: eta).time.map { TimeText.clock($0).plain }
    }

    /// "N stops left. Next: X": rows not passed, and the first next or at-stop row (which may have no time).
    static func header(_ timeline: RouteTimeline) -> String {
        let left = timeline.rows.filter { $0.state != .passed }
        guard let next = left.first else { return "No stops left" }
        return "\(left.count) \(left.count == 1 ? "stop" : "stops") left. Next: \(next.stop.station.name)"
    }

    /// "Peterborough, expected 14:05, 3 minutes late, next stop".
    static func rowLabel(_ row: RouteTimeline.Row, eta: Date?) -> String {
        let name = row.stop.station.name
        if row.isCancelled { return "\(name), cancelled" }
        let shown = display(row, eta: eta)
        var parts = [name]
        if let time = shown.time { parts.append((row.state == .passed || row.state == .atStop) ? TimeText.clock(time).plain : "expected \(TimeText.clock(time).plain)") }
        if row.state != .passed, let delay = shown.delayMinutes, delay != 0 {
            let n = abs(delay)
            parts.append("\(n) \(n == 1 ? "minute" : "minutes") \(delay > 0 ? "late" : "early")")
        }
        switch row.state {
        case .passed: parts.append("passed")
        case .atStop: parts.append("train is here")
        case .next: parts.append("next stop")
        case .upcoming: break
        }
        if row.isDestination { parts.append("destination") }
        return parts.joined(separator: ", ")
    }

    /// The estimated position, labelled as an estimate. nil once arrived.
    static func positionLabel(_ timeline: RouteTimeline) -> String? {
        switch timeline.position {
        case .beforeBoarding(let onItsWay):
            return onItsWay ? "Train is on its way to \(timeline.rows[0].stop.station.name)" : "Not left yet"
        case .atStop(let row): return "At \(row.stop.station.name) (estimated)"
        case .between(let from, let to, _): return "Train is between \(from.stop.station.name) and \(to.stop.station.name) (estimated)"
        case .arrived: return nil
        }
    }

    /// Shown instead of the position marker when the times cannot be trusted as live; nil when they can.
    static func notice(_ display: TrackingDisplay) -> String? {
        if display.cancelled { return "Train cancelled" }
        guard display.feedLost || display.destinationDropped else { return nil }
        return "Times as of " + (display.lastGoodAt.map { TimeText.clock($0).plain } ?? "the last update")
    }

    static func collapseLabel(_ item: RouteTimeline.Item) -> String {
        switch item {
        case .passed(let n): return "\(n) \(n == 1 ? "stop" : "stops") passed"
        case .more(let n): return "\(n) more \(n == 1 ? "stop" : "stops")"
        case .row: return ""
        }
    }
}
