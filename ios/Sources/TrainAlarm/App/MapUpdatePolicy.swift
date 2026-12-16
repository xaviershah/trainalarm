import Foundation

/// Decides what the map must redraw on each tick, so only changes reach the map: the route when it differs, the
/// train marker at most every 5 seconds, the camera only for new bounds. Pure and unit-tested; the map view obeys it.
struct MapUpdatePolicy: Equatable {
    static let trainInterval: TimeInterval = 5

    private var lastLine: [Coordinate]?
    private var lastStops: [MapStop]?
    private var lastTrain: Coordinate?
    private var hasMovedTrain = false
    private var lastMoveAt: Date?
    private var lastBounds: CoordinateBounds?

    /// Forget everything, so the next call of each kind says yes (used when a style reload empties the sources).
    mutating func reset() { self = MapUpdatePolicy() }

    /// Forget what was drawn (a style reload empties the sources) but keep the camera: a theme change must not
    /// discard the user's pan or zoom. The camera refits only when the route first appears or changes.
    mutating func resetSources() {
        lastLine = nil; lastStops = nil
        lastTrain = nil; hasMovedTrain = false; lastMoveAt = nil
    }

    mutating func shouldReplaceRoute(_ map: RouteMap) -> Bool {
        if lastLine == map.line, lastStops == map.stops { return false }
        lastLine = map.line
        lastStops = map.stops
        return true
    }

    mutating func shouldMoveTrain(_ train: Coordinate?, at now: Date) -> Bool {
        if hasMovedTrain {
            if train == lastTrain { return false }
            // Appearing or disappearing is shown at once; only movement of a visible marker is throttled.
            if train != nil, lastTrain != nil, let at = lastMoveAt, now.timeIntervalSince(at) < Self.trainInterval { return false }
        }
        hasMovedTrain = true
        lastTrain = train
        lastMoveAt = now
        return true
    }

    mutating func shouldRefit(_ bounds: CoordinateBounds?) -> Bool {
        guard let bounds, bounds != lastBounds else { return false }
        lastBounds = bounds
        return true
    }
}

/// Keeps the map on screen through a brief gap in the route (live stops empty for a tick during a refresh), so the
/// map view is not destroyed and its style reloaded. Pure.
enum MapGrace {
    static let seconds: TimeInterval = 3

    /// The route to show: the current one when it can be drawn, else the last good one for up to `seconds`, else nil.
    static func shown(current: RouteMap?, lastGood: RouteMap?, lastGoodAt: Date?, now: Date) -> RouteMap? {
        if let current, current.bounds != nil { return current }
        if let lastGood, let at = lastGoodAt, now.timeIntervalSince(at) <= seconds { return lastGood }
        return nil
    }
}
