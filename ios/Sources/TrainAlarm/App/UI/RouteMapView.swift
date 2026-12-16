import SwiftUI
import UIKit
import MapLibre

/// The route map on the Journey tab: a thin MapLibre view. All decisions (what changed, how often) are `MapUpdatePolicy`'s,
/// and what to draw is `RouteMapModel`'s. The route, stop dots and train marker are plain GeoJSON layers with no glyphs,
/// so they show even when the vector tiles, TileJSON or fonts cannot be reached.
struct RouteMapView: UIViewRepresentable {
    let map: RouteMap
    let isDark: Bool
    let onFailure: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onFailure: onFailure) }

    func makeUIView(context: Context) -> MLNMapView {
        let view = MLNMapView(frame: .zero)
        view.allowsRotating = false
        view.allowsTilting = false
        view.isAccessibilityElement = false   // the timeline under the map is the accessible description of the same data
        view.delegate = context.coordinator
        context.coordinator.attach(to: view)
        context.coordinator.latest = map
        context.coordinator.setStyle(dark: isDark)
        return view
    }

    func updateUIView(_ view: MLNMapView, context: Context) {
        let coordinator = context.coordinator
        coordinator.onFailure = onFailure
        coordinator.latest = map
        coordinator.setStyle(dark: isDark)
        coordinator.apply(map, now: Date())
    }

    @MainActor
    final class Coordinator: NSObject, @preconcurrency MLNMapViewDelegate {
        var onFailure: () -> Void
        var latest: RouteMap?
        private weak var mapView: MLNMapView?
        private var policy = MapUpdatePolicy()
        private var dark: Bool?
        private var styleLoaded = false
        private var lineSource: MLNShapeSource?
        private var stopSource: MLNShapeSource?
        private var trainSource: MLNShapeSource?
        private var recentre: UIButton?

        init(onFailure: @escaping () -> Void) { self.onFailure = onFailure }

        func attach(to view: MLNMapView) {
            mapView = view
            let button = UIButton(type: .system)
            button.layer.cornerRadius = 10
            button.accessibilityLabel = "Recentre map"
            button.addAction(UIAction { [weak self] _ in self?.refit() }, for: .touchUpInside)
            button.translatesAutoresizingMaskIntoConstraints = false
            view.addSubview(button)
            NSLayoutConstraint.activate([
                button.widthAnchor.constraint(equalToConstant: 44), button.heightAnchor.constraint(equalToConstant: 44),
                button.topAnchor.constraint(equalTo: view.topAnchor, constant: 10),
                button.trailingAnchor.constraint(equalTo: view.trailingAnchor, constant: -10)
            ])
            recentre = button
        }

        /// Loads the style for the theme; a change reloads it, and `didFinishLoading` then rebuilds the layers.
        func setStyle(dark isDark: Bool) {
            guard dark != isDark, let view = mapView else { return }
            dark = isDark
            styleLoaded = false
            applyTheme(dark: isDark, to: view)
            do {
                view.styleURL = try MapStyleLoader.styleURL(dark: isDark, arguments: ProcessInfo.processInfo.arguments)
            } catch {
                // Not synchronously: this can run inside a SwiftUI view update, and onFailure changes view state.
                DispatchQueue.main.async { [weak self] in self?.onFailure() }
            }
        }

        /// The recentre button and MapLibre's own ornaments take the palette, not the system blue.
        private func applyTheme(dark isDark: Bool, to view: MLNMapView) {
            let tokens = isDark ? Palette.dark : Palette.light
            let head = UIColor(hex: tokens.head)
            view.tintColor = head
            recentre?.backgroundColor = UIColor(hex: tokens.surface)
            recentre?.setImage(UIImage(systemName: "scope")?.withTintColor(head, renderingMode: .alwaysOriginal), for: .normal)
        }

        // MARK: Style load

        func mapView(_ mapView: MLNMapView, didFinishLoading style: MLNStyle) {
            styleLoaded = true
            policy.resetSources()   // the new sources start empty; the camera (and any pan or zoom) is left alone
            let isDark = dark ?? true
            let route = isDark ? UIColor(hex: Palette.dark.accent) : UIColor(hex: 0x201D1C)
            let ground = isDark ? UIColor(hex: 0x1B2626) : UIColor(hex: 0xAFBDB6)
            let halo = isDark ? ground.withAlphaComponent(0.9) : UIColor(hex: 0xF1EBE3).withAlphaComponent(0.9)
            let muted = UIColor(hex: isDark ? Palette.dark.muted : Palette.light.muted)
            let ring = UIColor(hex: isDark ? Palette.dark.head : Palette.light.head)

            let empty = MLNShapeCollectionFeature(shapes: [])
            let line = MLNShapeSource(identifier: "route-line", shape: empty, options: nil)
            let stops = MLNShapeSource(identifier: "route-stops", shape: empty, options: nil)
            let train = MLNShapeSource(identifier: "train", shape: empty, options: nil)
            for source in [line, stops, train] { style.addSource(source) }

            let haloLayer = MLNLineStyleLayer(identifier: "route-halo", source: line)
            haloLayer.lineColor = NSExpression(forConstantValue: halo)
            haloLayer.lineWidth = NSExpression(forConstantValue: 7)
            haloLayer.lineJoin = NSExpression(forConstantValue: "round")
            haloLayer.lineCap = NSExpression(forConstantValue: "round")
            let lineLayer = MLNLineStyleLayer(identifier: "route-line", source: line)
            lineLayer.lineColor = NSExpression(forConstantValue: route)
            lineLayer.lineWidth = NSExpression(forConstantValue: 4)
            lineLayer.lineJoin = NSExpression(forConstantValue: "round")
            lineLayer.lineCap = NSExpression(forConstantValue: "round")

            // Stop dots by state. Passed: small and muted. Next and at-stop: filled in the route colour with a halo.
            // Upcoming: a ring (ground fill). The destination is larger. Radius and stroke come from the feature.
            let dots = MLNCircleStyleLayer(identifier: "route-stops", source: stops)
            dots.circleRadius = NSExpression(forKeyPath: "radius")
            dots.circleColor = byState(passed: muted, upcoming: ground, other: route)
            dots.circleStrokeColor = byState(passed: muted, upcoming: route, other: halo)
            dots.circleStrokeWidth = byState(passed: 0, upcoming: 2, other: 3)

            // The marker is the largest dot and has a ring, so it reads by size and shape, not colour alone.
            let marker = MLNCircleStyleLayer(identifier: "train-marker", source: train)
            marker.circleRadius = NSExpression(forConstantValue: 9)
            marker.circleColor = NSExpression(forConstantValue: UIColor(hex: Palette.dark.accent))
            marker.circleStrokeColor = NSExpression(forConstantValue: ring)
            marker.circleStrokeWidth = NSExpression(forConstantValue: 2)

            for layer in [haloLayer, lineLayer, dots, marker] { style.addLayer(layer) }
            lineSource = line; stopSource = stops; trainSource = train
            if let latest { apply(latest, now: Date()) }
        }

        /// A data-driven value from the feature's `state` attribute.
        private func byState(passed: Any, upcoming: Any, other: Any) -> NSExpression {
            NSExpression(forMLNMatchingKey: NSExpression(forKeyPath: "state"),
                         in: [NSExpression(forConstantValue: "passed"): NSExpression(forConstantValue: passed),
                              NSExpression(forConstantValue: "upcoming"): NSExpression(forConstantValue: upcoming)],
                         default: NSExpression(forConstantValue: other))
        }

        func mapViewDidFailLoadingMap(_ mapView: MLNMapView, withError error: Error) {
            // Only a style that never loaded hides the map. A later tile or glyph failure leaves the route showing.
            if !styleLoaded { onFailure() }
        }

        // MARK: Updates (data only; never layers)

        func apply(_ map: RouteMap, now: Date) {
            guard styleLoaded, let view = mapView, let line = lineSource, let stops = stopSource, let train = trainSource else { return }
            if policy.shouldReplaceRoute(map) {
                var coordinates = map.line.map { CLLocationCoordinate2D(latitude: $0.latitude, longitude: $0.longitude) }
                line.shape = MLNPolylineFeature(coordinates: &coordinates, count: UInt(coordinates.count))
                stops.shape = MLNShapeCollectionFeature(shapes: map.stops.map { stop in
                    let feature = MLNPointFeature()
                    feature.coordinate = CLLocationCoordinate2D(latitude: stop.coordinate.latitude, longitude: stop.coordinate.longitude)
                    feature.attributes = ["state": Self.stateName(stop.state), "radius": stop.isDestination ? 8 : 5]
                    return feature
                })
            }
            if policy.shouldMoveTrain(map.train, at: now) {
                train.shape = map.train.map { c in
                    let feature = MLNPointFeature()
                    feature.coordinate = CLLocationCoordinate2D(latitude: c.latitude, longitude: c.longitude)
                    return feature
                } ?? MLNShapeCollectionFeature(shapes: [])
            }
            if view.bounds.size != .zero, policy.shouldRefit(map.bounds), let bounds = map.bounds {
                fit(bounds, animated: false)
            }
        }

        private func refit() {
            if let bounds = latest?.bounds { fit(bounds, animated: true) }
        }

        private func fit(_ bounds: CoordinateBounds, animated: Bool) {
            let box = MLNCoordinateBounds(
                sw: CLLocationCoordinate2D(latitude: bounds.southWest.latitude, longitude: bounds.southWest.longitude),
                ne: CLLocationCoordinate2D(latitude: bounds.northEast.latitude, longitude: bounds.northEast.longitude))
            mapView?.setVisibleCoordinateBounds(box, edgePadding: UIEdgeInsets(top: 24, left: 24, bottom: 36, right: 24),
                                                animated: animated, completionHandler: nil)
        }

        private static func stateName(_ state: RouteTimeline.RowState) -> String {
            switch state { case .passed: return "passed"; case .atStop: return "atStop"; case .next: return "next"; case .upcoming: return "upcoming" }
        }
    }
}

private extension UIColor {
    convenience init(hex: UInt32) {
        self.init(red: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255, blue: CGFloat(hex & 0xFF) / 255, alpha: 1)
    }
}
