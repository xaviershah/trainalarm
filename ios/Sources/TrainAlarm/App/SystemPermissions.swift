import CoreLocation
import Foundation

enum PermissionMapping {
    static func status(_ authorization: AlarmAuthorization) -> PermissionStatus {
        switch authorization {
        case .authorized: return .granted
        case .denied: return .denied
        case .notDetermined: return .notDetermined
        }
    }

    static func status(_ authorization: CLAuthorizationStatus) -> PermissionStatus {
        switch authorization {
        case .authorizedAlways, .authorizedWhenInUse: return .granted
        case .denied, .restricted: return .denied
        case .notDetermined: return .notDetermined
        @unknown default: return .denied
        }
    }
}

/// The bit of `CLLocationManager` the Always upgrade needs, so the ask-once logic is unit-testable.
@MainActor
protocol AlwaysLocationClient: AnyObject {
    var authorization: CLAuthorizationStatus { get }
    func requestAlways()
}

/// Always-location status and request. iOS shows the When-In-Use to Always upgrade prompt only once,
/// so a persisted flag records that we asked: after that a When-In-Use grant reads as `denied`.
@MainActor
final class AlwaysLocationPermission {
    static let askedKey = "askedAlwaysLocation"
    private let client: AlwaysLocationClient
    private let defaults: UserDefaults
    private let timeout: Duration
    private var pending: CheckedContinuation<PermissionStatus, Never>?

    init(client: AlwaysLocationClient, defaults: UserDefaults = .standard, timeout: Duration = .seconds(15)) {
        self.client = client
        self.defaults = defaults
        self.timeout = timeout
    }

    var status: PermissionStatus {
        switch client.authorization {
        case .authorizedAlways: return .granted
        case .authorizedWhenInUse: return defaults.bool(forKey: Self.askedKey) ? .denied : .notDetermined
        case .denied, .restricted: return .denied
        case .notDetermined: return .notDetermined
        @unknown default: return .denied
        }
    }

    func request() async -> PermissionStatus {
        guard client.authorization == .authorizedWhenInUse, !defaults.bool(forKey: Self.askedKey), pending == nil else { return status }
        defaults.set(true, forKey: Self.askedKey)
        let timeout = self.timeout
        return await withCheckedContinuation { continuation in
            pending = continuation
            client.requestAlways()
            Task { @MainActor [weak self] in
                try? await Task.sleep(for: timeout)
                self?.finish()
            }
        }
    }

    /// Called on every authorization change.
    func authorizationChanged() { finish() }

    private func finish() {
        guard let continuation = pending else { return }
        pending = nil
        continuation.resume(returning: status)
    }
}

/// The real iOS permissions: AlarmKit (required) and location while in use (optional). Notification
/// and full-screen-intent permissions are Android only, so they are always granted here.
@MainActor
final class SystemPermissions: NSObject, PermissionsGateway, CLLocationManagerDelegate {
    var requiredKinds: [PermissionKind] { [.alarm] }
    var optionalKinds: [PermissionKind] { [.location] }
    var settingsOnlyKinds: [PermissionKind] { [.backgroundLocation] }

    private let alarmClient: AlarmKitClient
    private let manager = CLLocationManager()
    private var pending: CheckedContinuation<PermissionStatus, Never>?
    private lazy var always = AlwaysLocationPermission(client: ManagerAlwaysClient(manager: manager))

    init(alarmClient: AlarmKitClient = SystemAlarmKitClient()) {
        self.alarmClient = alarmClient
        super.init()
        manager.delegate = self
    }

    func status(_ kind: PermissionKind) -> PermissionStatus {
        switch kind {
        case .alarm: return PermissionMapping.status(alarmClient.authorization)
        case .location: return PermissionMapping.status(manager.authorizationStatus)
        case .backgroundLocation: return always.status
        case .notifications, .fullScreenIntent: return .granted
        }
    }

    func request(_ kind: PermissionKind) async -> PermissionStatus {
        switch kind {
        case .alarm:
            guard let result = try? await alarmClient.requestAuthorization() else { return .denied }
            return PermissionMapping.status(result)
        case .location:
            guard manager.authorizationStatus == .notDetermined else { return status(.location) }
            return await withCheckedContinuation { continuation in
                pending = continuation
                manager.requestWhenInUseAuthorization()
            }
        case .backgroundLocation:
            return await always.request()
        case .notifications, .fullScreenIntent:
            return .granted
        }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        Task { @MainActor in
            self.always.authorizationChanged()
            let status = self.manager.authorizationStatus
            guard status != .notDetermined, let continuation = self.pending else { return }
            self.pending = nil
            continuation.resume(returning: PermissionMapping.status(status))
        }
    }
}

@MainActor
private final class ManagerAlwaysClient: AlwaysLocationClient {
    let manager: CLLocationManager
    init(manager: CLLocationManager) { self.manager = manager }
    var authorization: CLAuthorizationStatus { manager.authorizationStatus }
    func requestAlways() { manager.requestAlwaysAuthorization() }
}
