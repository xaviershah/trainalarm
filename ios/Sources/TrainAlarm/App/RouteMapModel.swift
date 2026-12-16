import Foundation

struct CoordinateBounds: Equatable {
    let southWest: Coordinate
    let northEast: Coordinate
}

struct MapStop: Equatable {
    /// The timeline row index (stable on a loop where station ids repeat).
    let index: Int
    let coordinate: Coordinate
    let state: RouteTimeline.RowState
    let isDestination: Bool
}

struct RouteMap: Equatable {
    /// Every positioned stop from boarding to destination, PASS stops included.
    let line: [Coordinate]
    /// The timeline's rows that have a coordinate.
    let stops: [MapStop]
    /// An estimate; nil when it cannot be placed or the times cannot be trusted.
    let train: Coordinate?
    let bounds: CoordinateBounds?
}

/// What the route map draws, derived from the same timeline as the vertical list. Pure: no map SDK types.
enum RouteMapModel {
    private static let minimumSpan = 0.005

    static func make(stops: [Stop], from fromId: String, to toId: String, now: Date, display: TrackingDisplay) -> RouteMap? {
        guard let timeline = RouteTimeline.make(stops: stops, from: fromId, to: toId, now: now),
              let firstIndex = timeline.stopIndices.first, let lastIndex = timeline.stopIndices.last else { return nil }

        let vertices: [(stopIndex: Int, coordinate: Coordinate)] = (firstIndex ... lastIndex).compactMap { i in
            positioned(stops[i].station) ? (i, coordinate(stops[i].station)) : nil
        }
        let line = vertices.map(\.coordinate)

        let mapStops: [MapStop] = timeline.rows.compactMap { row in
            positioned(row.stop.station)
                ? MapStop(index: row.index, coordinate: coordinate(row.stop.station), state: row.state, isDestination: row.isDestination)
                : nil
        }

        var train: Coordinate?
        if RouteTimelineText.notice(display) == nil {
            func at(_ row: RouteTimeline.Row) -> Coordinate? { positioned(row.stop.station) ? coordinate(row.stop.station) : nil }
            switch timeline.position {
            case .arrived:
                train = timeline.rows.last.flatMap(at)
            case .atStop(let row):
                train = at(row)
            case .beforeBoarding(let onItsWay):
                train = onItsWay ? timeline.rows.first.flatMap(at) : nil
            case .between(let from, let to, let fraction):
                if at(from) != nil, at(to) != nil {
                    let range = timeline.stopIndices[from.index] ... timeline.stopIndices[to.index]
                    let path = vertices.filter { range.contains($0.stopIndex) }.map(\.coordinate)
                    train = pointAlong(path, fraction ?? 0.5)
                }
            }
        }
        return RouteMap(line: line, stops: mapStops, train: train, bounds: bounds(line))
    }

    private static func positioned(_ station: Station) -> Bool { station.latitude != 0 || station.longitude != 0 }
    private static func coordinate(_ station: Station) -> Coordinate { Coordinate(latitude: station.latitude, longitude: station.longitude) }

    /// Equirectangular length: fine at the scale of a rail route, and cheap.
    private static func length(_ a: Coordinate, _ b: Coordinate) -> Double {
        let meanLat = (a.latitude + b.latitude) / 2 * .pi / 180
        return hypot((b.longitude - a.longitude) * cos(meanLat), b.latitude - a.latitude)
    }

    static func pointAlong(_ path: [Coordinate], _ fraction: Double) -> Coordinate? {
        guard let first = path.first else { return nil }
        let lengths = zip(path, path.dropFirst()).map { length($0, $1) }
        let total = lengths.reduce(0, +)
        guard total > 0 else { return first }
        var remaining = min(1, max(0, fraction)) * total
        for (i, segment) in lengths.enumerated() {
            if remaining <= segment || i == lengths.count - 1 {
                let t = segment > 0 ? min(1, remaining / segment) : 0
                let a = path[i], b = path[i + 1]
                return Coordinate(latitude: a.latitude + (b.latitude - a.latitude) * t,
                                  longitude: a.longitude + (b.longitude - a.longitude) * t)
            }
            remaining -= segment
        }
        return first
    }

    private static func bounds(_ line: [Coordinate]) -> CoordinateBounds? {
        guard line.count >= 2 else { return nil }
        func padded(_ values: [Double]) -> (Double, Double) {
            var low = values.min()!, high = values.max()!
            if high - low < minimumSpan {
                let centre = (low + high) / 2
                low = centre - minimumSpan / 2; high = centre + minimumSpan / 2
            }
            let pad = (high - low) * 0.1
            return (low - pad, high + pad)
        }
        let lat = padded(line.map(\.latitude)), lon = padded(line.map(\.longitude))
        return CoordinateBounds(southWest: Coordinate(latitude: lat.0, longitude: lon.0),
                                northEast: Coordinate(latitude: lat.1, longitude: lon.1))
    }
}
