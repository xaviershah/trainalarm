package com.trainalarm.app.ui

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.trainalarm.app.MapStyleLoader
import com.trainalarm.app.CoordinateBounds
import com.trainalarm.app.MapUpdatePolicy
import com.trainalarm.app.RouteMap
import com.trainalarm.app.RouteTimeline
import com.trainalarm.app.theme.LocalColors
import com.trainalarm.app.theme.Palette
import com.trainalarm.app.tracking.Coordinate
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * The route map on the Journey tab: a thin MapLibre view. All decisions (what changed, how often) are
 * [MapUpdatePolicy]'s, and what to draw is `RouteMapModel`'s. The route, stop dots and train marker are plain GeoJSON
 * layers with no glyphs, so they should show even when the vector tiles, TileJSON or fonts cannot be reached.
 * Not unit tested (no test creates a MapView); behaviour on a device is unverified.
 */
@Composable
fun RouteMapView(map: RouteMap, now: Instant, isDark: Boolean, onFailure: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalColors.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val controller = remember { MapController() }

    Box(modifier) {
        AndroidView(
            // The factory is the one place the MapView is created, so a view that is never composed into the tree never
            // exists. MapLibre must be initialised first; if it cannot start, report it and show nothing.
            factory = { ctx ->
                try {
                    MapLibre.getInstance(ctx)
                    MapView(ctx).also {
                        // The timeline under the map is the accessible description of the same data.
                        it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        controller.attach(it, lifecycle)
                    }
                } catch (e: Exception) {
                    controller.reportFailure()
                    View(ctx)
                }
            },
            modifier = Modifier.matchParentSize(),
            // The inputs are read inside this lambda on purpose: with strong skipping the lambda is memoized on what it
            // captures, so it must capture map, now, isDark and onFailure to be re-run when any of them changes. A lambda
            // that only captured the remembered controller would run once and never again.
            update = {
                controller.onFailure = onFailure
                controller.latest = map
                controller.now = now
                controller.wantDark = isDark
                controller.apply()
            },
            onRelease = { controller.release() },
        )
        Box(
            Modifier.align(Alignment.TopEnd).padding(10.dp).size(48.dp).clip(RoundedCornerShape(10.dp)).background(c.surface)
                .clickable(role = Role.Button) { controller.refit() }
                .semantics { contentDescription = "Recentre map" },
            contentAlignment = Alignment.Center,
        ) {
            val head = c.head
            Canvas(Modifier.size(22.dp)) {   // a scope: ring, centre dot and four ticks
                val centre = Offset(size.width / 2, size.height / 2)
                val radius = size.minDimension * 0.28f
                val stroke = Stroke(width = 2.dp.toPx())
                drawCircle(head, radius, centre, style = stroke)
                drawCircle(head, 2.dp.toPx(), centre)
                val tick = size.minDimension * 0.18f
                drawLine(head, Offset(centre.x, 0f), Offset(centre.x, tick), stroke.width)
                drawLine(head, Offset(centre.x, size.height - tick), Offset(centre.x, size.height), stroke.width)
                drawLine(head, Offset(0f, centre.y), Offset(tick, centre.y), stroke.width)
                drawLine(head, Offset(size.width - tick, centre.y), Offset(size.width, centre.y), stroke.width)
            }
        }
    }
}

/** Holds the live map objects and applies [MapUpdatePolicy]. Main thread only. */
private class MapController {
    var onFailure: () -> Unit = {}
    var latest: RouteMap? = null
    var wantDark: Boolean = true
    var now: Instant = Instant.now()

    private val policy = MapUpdatePolicy()
    private var view: MapView? = null
    private var map: MapLibreMap? = null
    private var appliedDark: Boolean? = null
    private var styleLoaded = false
    private var lineSource: GeoJsonSource? = null
    private var stopSource: GeoJsonSource? = null
    private var trainSource: GeoJsonSource? = null

    private var detach: (() -> Unit)? = null

    fun attach(mapView: MapView, lifecycle: Lifecycle) {
        view = mapView
        mapView.addOnDidFailLoadingMapListener {
            // Only a style that never loaded hides the map. A later tile or glyph failure leaves the route showing.
            if (!styleLoaded) postFailure()
        }
        // The first fit is skipped while the view has no size; retry it when the view is laid out.
        mapView.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) apply()
        }
        mapView.getMapAsync { ready ->
            ready.uiSettings.setRotateGesturesEnabled(false)
            ready.uiSettings.setTiltGesturesEnabled(false)
            ready.uiSettings.setCompassEnabled(false)
            ready.uiSettings.setAttributionEnabled(true)
            map = ready
            setStyle()
        }

        // Forward the lifecycle to the view.
        val context = mapView.context
        var destroyed = false
        mapView.onCreate(null)
        val observer = LifecycleEventObserver { _, event ->
            if (destroyed) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> { destroyed = true; mapView.onDestroy() }
                else -> Unit
            }
        }
        val callbacks = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() { mapView.onLowMemory() }
            override fun onTrimMemory(level: Int) = Unit
        }
        context.registerComponentCallbacks(callbacks)
        lifecycle.addObserver(observer)   // replays the events up to the current state
        detach = {
            lifecycle.removeObserver(observer)
            context.unregisterComponentCallbacks(callbacks)
            if (!destroyed) {   // the map leaves the screen while the screen lives on: wind the view down by hand
                destroyed = true
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
                mapView.onDestroy()
            }
        }
    }

    fun release() {
        detach?.invoke()
        detach = null
        view = null; map = null
        lineSource = null; stopSource = null; trainSource = null
    }

    fun reportFailure() = postFailure()

    private fun postFailure() { Handler(Looper.getMainLooper()).post { onFailure() } }

    /** Loads the style for the theme; a change reloads it, and the loaded callback then rebuilds the sources and layers. */
    private fun setStyle() {
        val ready = map ?: return
        val dark = wantDark
        if (appliedDark == dark) return
        appliedDark = dark
        styleLoaded = false
        val json = try {
            MapStyleLoader.styleJson({ name -> view!!.context.assets.open(name).bufferedReader().use { it.readText() } }, dark)
        } catch (e: Exception) {
            postFailure()
            return
        }
        ready.setStyle(Style.Builder().fromJson(json)) { style -> onStyleLoaded(style, dark) }
    }

    private fun onStyleLoaded(style: Style, dark: Boolean) {
        if (dark != appliedDark) return   // superseded by a later theme change
        styleLoaded = true
        policy.resetSources()   // the new sources start empty; the camera (and any pan or zoom) is left alone
        val t = if (dark) Palette.dark else Palette.light
        val route = argb(if (dark) t.accent else 0x201D1C)
        val ground = argb(if (dark) 0x1B2626 else 0xAFBDB6)
        val halo = withAlpha(if (dark) 0x1B2626 else 0xF1EBE3, 0.9f)
        val muted = argb(t.muted)
        val ring = argb(t.head)

        val line = GeoJsonSource("route-line", EMPTY)
        val stops = GeoJsonSource("route-stops", EMPTY)
        val train = GeoJsonSource("train", EMPTY)
        style.addSource(line); style.addSource(stops); style.addSource(train)

        style.addLayer(LineLayer("route-halo", "route-line").withProperties(
            PropertyFactory.lineColor(halo), PropertyFactory.lineWidth(7f),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND), PropertyFactory.lineCap(Property.LINE_CAP_ROUND)))
        style.addLayer(LineLayer("route-line", "route-line").withProperties(
            PropertyFactory.lineColor(route), PropertyFactory.lineWidth(4f),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND), PropertyFactory.lineCap(Property.LINE_CAP_ROUND)))

        // Stop dots by state. Passed: small and muted. Next and at-stop: filled in the route colour with a halo.
        // Upcoming: a ring (ground fill). The destination is larger. Radius comes from the feature.
        style.addLayer(CircleLayer("route-stops", "route-stops").withProperties(
            PropertyFactory.circleRadius(Expression.get("radius")),
            PropertyFactory.circleColor(byState(Expression.color(route), "passed" to Expression.color(muted), "upcoming" to Expression.color(ground))),
            PropertyFactory.circleStrokeColor(byState(Expression.color(halo), "passed" to Expression.color(muted), "upcoming" to Expression.color(route))),
            PropertyFactory.circleStrokeWidth(byState(Expression.literal(3), "passed" to Expression.literal(0), "upcoming" to Expression.literal(2)))))

        // The marker is the largest dot and has a ring, so it reads by size and shape, not colour alone.
        style.addLayer(CircleLayer("train-marker", "train").withProperties(
            PropertyFactory.circleRadius(9f), PropertyFactory.circleColor(argb(Palette.dark.accent)),
            PropertyFactory.circleStrokeColor(ring), PropertyFactory.circleStrokeWidth(2f)))

        lineSource = line; stopSource = stops; trainSource = train
        apply()
    }

    private fun byState(other: Expression, vararg cases: Pair<String, Expression>): Expression =
        Expression.match(Expression.get("state"), other, *cases.map { Expression.stop(it.first, it.second) }.toTypedArray())

    /** Data only; never layers. */
    fun apply() {
        setStyle()
        val route = latest ?: return
        val view = view ?: return
        val ready = map ?: return
        val line = lineSource; val stops = stopSource; val train = trainSource
        if (!styleLoaded || line == null || stops == null || train == null) return
        if (policy.shouldReplaceRoute(route)) {
            line.setGeoJson(lineJson(route.line))
            stops.setGeoJson(stopsJson(route))
        }
        if (policy.shouldMoveTrain(route.train, now)) train.setGeoJson(trainJson(route.train))
        val bounds = route.bounds
        if (view.width > 0 && view.height > 0 && policy.shouldRefit(bounds) && bounds != null) fit(ready, bounds, animated = false)
    }

    fun refit() {
        val ready = map ?: return
        latest?.bounds?.let { fit(ready, it, animated = true) }
    }

    private fun fit(ready: MapLibreMap, bounds: CoordinateBounds, animated: Boolean) {
        val density = view?.resources?.displayMetrics?.density ?: 1f
        fun px(dp: Int) = (dp * density).toInt()
        // LatLngBounds(latNorth, lonEast, latSouth, lonWest)
        val box = LatLngBounds.from(bounds.northEast.latitude, bounds.northEast.longitude, bounds.southWest.latitude, bounds.southWest.longitude)
        val update = CameraUpdateFactory.newLatLngBounds(box, px(24), px(24), px(24), px(36))
        if (animated) ready.animateCamera(update) else ready.moveCamera(update)
    }

    private companion object {
        const val EMPTY = """{"type":"FeatureCollection","features":[]}"""

        fun argb(hex: Int): Int = 0xFF000000.toInt() or hex
        fun withAlpha(hex: Int, alpha: Float): Int = ((alpha * 255).toInt() shl 24) or hex

        fun position(c: Coordinate) = JSONArray().put(c.longitude).put(c.latitude)   // GeoJSON is [lon, lat]

        fun feature(geometry: JSONObject, properties: JSONObject = JSONObject()) =
            JSONObject().put("type", "Feature").put("geometry", geometry).put("properties", properties)

        fun collection(features: List<JSONObject>) =
            JSONObject().put("type", "FeatureCollection").put("features", JSONArray(features)).toString()

        fun lineJson(line: List<Coordinate>): String =
            if (line.size < 2) EMPTY
            else collection(listOf(feature(JSONObject().put("type", "LineString").put("coordinates", JSONArray(line.map { position(it) })))))

        fun stopsJson(route: RouteMap): String = collection(route.stops.map { stop ->
            feature(
                JSONObject().put("type", "Point").put("coordinates", position(stop.coordinate)),
                JSONObject().put("state", stateName(stop.state)).put("radius", if (stop.isDestination) 8 else 5),
            )
        })

        fun trainJson(train: Coordinate?): String =
            if (train == null) EMPTY else collection(listOf(feature(JSONObject().put("type", "Point").put("coordinates", position(train)))))

        fun stateName(state: RouteTimeline.RowState) = when (state) {
            RouteTimeline.RowState.PASSED -> "passed"
            RouteTimeline.RowState.AT_STOP -> "atStop"
            RouteTimeline.RowState.NEXT -> "next"
            RouteTimeline.RowState.UPCOMING -> "upcoming"
        }
    }
}
