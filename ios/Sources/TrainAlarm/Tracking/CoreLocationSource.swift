import CoreLocation
import Foundation

extension LocationFix {
    /// Core Location reports a negative horizontal accuracy for an invalid fix. It becomes infinite
    /// so the tracker's `maxFixAccuracy` check drops it.
    init(location: CLLocation) {
        self.init(latitude: location.coordinate.latitude, longitude: location.coordinate.longitude,
                  timestamp: location.timestamp,
                  accuracy: location.horizontalAccuracy >= 0 ? location.horizontalAccuracy : .infinity)
    }
}

/// A held `CLBackgroundActivitySession`, behind a seam so tests need no real one.
protocol BackgroundActivitySession: AnyObject {
    func invalidate()
}

extension CLBackgroundActivitySession: BackgroundActivitySession {}

/// The slice of `CLLocationManager` that `CoreLocationSource` configures. A seam so the configuration is unit-tested.
protocol LocationManaging: AnyObject {
    var delegate: CLLocationManagerDelegate? { get set }
    var desiredAccuracy: CLLocationAccuracy { get set }
    var allowsBackgroundLocationUpdates: Bool { get set }
    var pausesLocationUpdatesAutomatically: Bool { get set }
    var showsBackgroundLocationIndicator: Bool { get set }
    var authorizationStatus: CLAuthorizationStatus { get }
    func startUpdatingLocation()
    func stopUpdatingLocation()
    func startMonitoringSignificantLocationChanges()
    func stopMonitoringSignificantLocationChanges()
    func makeBackgroundActivitySession() -> BackgroundActivitySession
}

extension CLLocationManager: LocationManaging {
    func makeBackgroundActivitySession() -> BackgroundActivitySession { CLBackgroundActivitySession() }
}

/// Keeps the latest GPS fix for the tracker. `start()` is plain foreground GPS (the Nearest lookup);
/// `startJourneyTracking()` additionally asks for background updates. Whether that keeps the app running
/// on a device is unconfirmed (see docs/device-test-stage5.md); the simulator shows nothing.
final class CoreLocationSource: NSObject, LocationSource, CLLocationManagerDelegate {
    private let manager: LocationManaging
    private let lock = NSLock()
    private var latest: LocationFix?
    private var session: BackgroundActivitySession?

    init(manager: LocationManaging = CLLocationManager()) {
        self.manager = manager
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
    }

    /// Call only after the user has allowed location while in use.
    func start() { manager.startUpdatingLocation() }

    func startJourneyTracking() {
        manager.allowsBackgroundLocationUpdates = true
        manager.pausesLocationUpdatesAutomatically = false
        manager.showsBackgroundLocationIndicator = true
        session?.invalidate()
        session = manager.makeBackgroundActivitySession()
        manager.startUpdatingLocation()
        if manager.authorizationStatus == .authorizedAlways { manager.startMonitoringSignificantLocationChanges() }
    }

    /// Idempotent: safe to call with nothing running, and twice.
    func stop() {
        manager.stopUpdatingLocation()
        manager.stopMonitoringSignificantLocationChanges()
        session?.invalidate()
        session = nil
        manager.allowsBackgroundLocationUpdates = false
        manager.showsBackgroundLocationIndicator = false
        manager.pausesLocationUpdatesAutomatically = true
    }

    func latestFix() -> LocationFix? {
        lock.lock()
        defer { lock.unlock() }
        return latest
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let location = locations.last else { return }
        lock.lock()
        latest = LocationFix(location: location)
        lock.unlock()
    }
}
