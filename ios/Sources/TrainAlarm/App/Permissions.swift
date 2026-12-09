import Foundation

enum PermissionKind: Equatable, Hashable { case alarm, notifications, location, fullScreenIntent, backgroundLocation }
enum PermissionStatus: Equatable { case granted, denied, notDetermined }

/// What the app asks the OS for. The real implementation is `SystemPermissions`; tests use a fake. Main actor only: the OS prompts and `CLLocationManager` need it.
@MainActor
protocol PermissionsGateway {
    /// Refusing any of these blocks Start.
    var requiredKinds: [PermissionKind] { get }
    /// Refusing any of these only shows a warning.
    var optionalKinds: [PermissionKind] { get }
    /// Never requested by Start; only a Settings row asks for these (Always location).
    var settingsOnlyKinds: [PermissionKind] { get }
    func status(_ kind: PermissionKind) -> PermissionStatus
    /// Shows the system prompt when the status is `notDetermined`; returns the resulting status.
    func request(_ kind: PermissionKind) async -> PermissionStatus
}

/// Starts and stops GPS updates. The tracker only reads `LocationSource.latestFix()`, so something
/// has to start the updates: the model does, once location is allowed.
protocol LocationControl {
    /// Plain foreground GPS, used by the "Nearest" lookup. Sets no background behaviour.
    func start()
    /// The journey's GPS: also asks iOS to keep location updates going in the background.
    func startJourneyTracking()
    func stop()
}

extension CoreLocationSource: LocationControl {}
