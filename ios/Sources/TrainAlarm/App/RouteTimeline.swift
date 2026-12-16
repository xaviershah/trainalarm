import Foundation

/// The stops from boarding to destination with a derived state per row and an estimated train position, for the
/// tracking screen's vertical timeline. Pure: everything is a function of the stops, the two station ids and `now`.
/// Rules: rows from boarding to destination (PASS stops left out), state from one frontier in stop order, position an estimate.
struct RouteTimeline: Equatable {
    enum RowState: Equatable { case passed, atStop, next, upcoming }

    struct Row: Equatable {
        /// Position within `rows` (stable across ticks; station ids can repeat on a loop).
        let index: Int
        let stop: Stop
        let state: RowState
        /// Boarding row: best departure, else best arrival. Every other row: best arrival, else best departure.
        let time: Date?
        let scheduledTime: Date?
        /// Rounded minutes late (negative = early); nil without both times.
        let delayMinutes: Int?
        /// Either activity cancelled, or the train ends at an earlier stop (arrived, departure cancelled).
        let isCancelled: Bool
        let isDestination: Bool
    }

    /// An estimate, never a measurement.
    enum Position: Equatable {
        case beforeBoarding(onItsWay: Bool)
        case atStop(Row)
        case between(from: Row, to: Row, fraction: Double?)
        case arrived
    }

    enum Item: Equatable {
        case row(Row)
        case passed(count: Int)
        case more(count: Int)
    }

    let rows: [Row]
    let position: Position
    /// Index into the input `stops` for each row, same order as `rows` (PASS stops have none).
    let stopIndices: [Int]

    static func make(stops: [Stop], from fromId: String, to toId: String, now: Date) -> RouteTimeline? {
        guard let boardIndex = stops.firstIndex(where: { $0.station.id == fromId }),
              let destIndex = stops.indices.first(where: { $0 > boardIndex && stops[$0].station.id == toId }) else { return nil }
        let kept = (boardIndex ... destIndex).filter { $0 == boardIndex || $0 == destIndex || stops[$0].displayAs != .pass }
        let rs = kept.map { stops[$0] }
        let n = rs.count
        let last = n - 1

        // The origin of the whole list can never be "at" a stop: nothing arrives there.
        let arrived = kept.indices.map { rs[$0].hasArrived && kept[$0] != 0 }
        // Arrived at a non-final stop with the departure cancelled: the end of the line.
        let endOfLine = rs.indices.map { arrived[$0] && rs[$0].isDepartureCancelled && $0 != last }
        func departure(_ i: Int) -> Date? { endOfLine[i] ? nil : rs[i].bestDeparture }

        var eff: [Date?] = []
        for i in rs.indices {
            let own = departure(i) ?? rs[i].bestArrival
            let previous = eff.last ?? nil
            eff.append(own.map { max($0, previous ?? $0) } ?? previous)
        }

        let a = arrived.lastIndex(of: true) ?? -1
        var passed = [Bool](repeating: false, count: n)
        var chain = true
        for i in rs.indices {
            let timed = rs[i].bestDeparture != nil || rs[i].bestArrival != nil
            if i < a {
                passed[i] = true
            } else if i == a {
                let dep = departure(i) ?? (i == last ? rs[i].bestArrival : nil)
                passed[i] = dep.map { $0 <= now } ?? false
                chain = passed[i]
            } else if timed {
                passed[i] = chain && (eff[i].map { $0 <= now } ?? false)
                chain = passed[i]
            } else {
                passed[i] = false // resolved below: no times, passed only if a later row is
            }
        }
        for i in rs.indices where i > a && rs[i].bestDeparture == nil && rs[i].bestArrival == nil {
            passed[i] = passed.indices.contains { $0 > i && passed[$0] }
        }
        // The passed rows are a prefix of the route.
        let first = passed.firstIndex(of: false) ?? n

        func delay(_ time: Date?, _ scheduled: Date?) -> Int? {
            guard let time, let scheduled else { return nil }
            return Int((time.timeIntervalSince(scheduled) / 60).rounded())
        }
        var ended = false
        let rows: [Row] = rs.indices.map { i in
            let stop = rs[i]
            let state: RowState = i < first ? .passed : (i == first ? (arrived[i] ? .atStop : .next) : .upcoming)
            let time = i == 0 ? (stop.bestDeparture ?? stop.bestArrival) : (stop.bestArrival ?? stop.bestDeparture)
            let scheduled = i == 0 ? (stop.scheduledDeparture ?? stop.scheduledArrival) : (stop.scheduledArrival ?? stop.scheduledDeparture)
            let cancelled = stop.isCancelled || ended
            if endOfLine[i] { ended = true }
            return Row(index: i, stop: stop, state: state, time: time, scheduledTime: scheduled, delayMinutes: delay(time, scheduled),
                       isCancelled: cancelled, isDestination: i == last)
        }

        let position: Position
        if first >= n {
            position = .arrived
        } else if rows[first].state == .atStop {
            position = .atStop(rows[first])
        } else if first == 0 {
            let earlierArrived = stops[..<boardIndex].contains { $0.hasArrived }
            position = .beforeBoarding(onItsWay: boardIndex > 0 && earlierArrived)
        } else {
            let from = rows[..<first].last { !$0.isCancelled } ?? rows[first - 1]
            let to = rows[first...].first { !$0.isCancelled } ?? rows[last]
            var fraction: Double?
            if let t0 = departure(from.index) ?? from.stop.bestArrival, let t1 = to.stop.bestArrival ?? to.stop.bestDeparture, t1 > t0 {
                fraction = min(1, max(0, now.timeIntervalSince(t0) / t1.timeIntervalSince(t0)))
            }
            position = .between(from: from, to: to, fraction: fraction)
        }
        return RouteTimeline(rows: rows, position: position, stopIndices: kept)
    }

    /// What to draw: every row up to `maxVisible`; longer routes collapse to a "passed" line, the current or previous
    /// row, the next two rows, a "more" line and the destination. A passed boarding row is dropped, not counted.
    func items(maxVisible: Int = 7) -> [Item] {
        guard rows.count > maxVisible else { return rows.map(Item.row) }
        let last = rows.count - 1
        let firstUnpassed = rows.firstIndex { $0.state != .passed } ?? rows.count
        let anchor: Int
        if firstUnpassed >= rows.count { anchor = last } else if rows[firstUnpassed].state == .atStop { anchor = firstUnpassed } else { anchor = max(firstUnpassed - 1, 0) }
        var items: [Item] = []
        if anchor > 1 { items.append(.passed(count: anchor - 1)) }
        if !(anchor == 0 && rows[0].state == .passed) { items.append(.row(rows[anchor])) }
        let tail = min(anchor + 2, last)
        if anchor < last {
            for i in (anchor + 1) ... tail { items.append(.row(rows[i])) }
        }
        if tail < last {
            if last - tail - 1 > 0 { items.append(.more(count: last - tail - 1)) }
            items.append(.row(rows[last]))
        }
        return items
    }
}
