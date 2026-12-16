package com.trainalarm.app

import com.trainalarm.app.tracking.Coordinate
import java.time.Duration
import java.time.Instant

/**
 * Decides what the map must redraw on each tick, so only changes reach the map: the route when it differs, the
 * train marker at most every 5 seconds, the camera only for new bounds. Pure and unit-tested; the map view obeys it.
 */
class MapUpdatePolicy {
    private var lastLine: List<Coordinate>? = null
    private var lastStops: List<MapStop>? = null
    private var lastTrain: Coordinate? = null
    private var hasMovedTrain = false
    private var lastMoveAt: Instant? = null
    private var lastBounds: CoordinateBounds? = null

    /** Forget everything, so the next call of each kind says yes. */
    fun reset() {
        resetSources()
        lastBounds = null
    }

    /**
     * Forget what was drawn (a style reload empties the sources) but keep the camera: a theme change must not
     * discard the user's pan or zoom. The camera refits only when the route first appears or changes.
     */
    fun resetSources() {
        lastLine = null; lastStops = null
        lastTrain = null; hasMovedTrain = false; lastMoveAt = null
    }

    fun shouldReplaceRoute(map: RouteMap): Boolean {
        if (lastLine == map.line && lastStops == map.stops) return false
        lastLine = map.line
        lastStops = map.stops
        return true
    }

    fun shouldMoveTrain(train: Coordinate?, now: Instant): Boolean {
        if (hasMovedTrain) {
            if (train == lastTrain) return false
            // Appearing or disappearing is shown at once; only movement of a visible marker is throttled.
            val at = lastMoveAt
            if (train != null && lastTrain != null && at != null && Duration.between(at, now) < TRAIN_INTERVAL) return false
        }
        hasMovedTrain = true
        lastTrain = train
        lastMoveAt = now
        return true
    }

    fun shouldRefit(bounds: CoordinateBounds?): Boolean {
        if (bounds == null || bounds == lastBounds) return false
        lastBounds = bounds
        return true
    }

    companion object {
        val TRAIN_INTERVAL: Duration = Duration.ofSeconds(5)
    }
}

/**
 * Keeps the map on screen through a brief gap in the route (live stops empty for a tick during a refresh), so the
 * map view is not destroyed and its style reloaded. Pure.
 */
object MapGrace {
    val GRACE: Duration = Duration.ofSeconds(3)

    /** The route to show: the current one when it can be drawn, else the last good one for up to [GRACE], else null. */
    fun shown(current: RouteMap?, lastGood: RouteMap?, lastGoodAt: Instant?, now: Instant): RouteMap? {
        if (current != null && current.bounds != null) return current
        if (lastGood != null && lastGoodAt != null && Duration.between(lastGoodAt, now) <= GRACE) return lastGood
        return null
    }
}
