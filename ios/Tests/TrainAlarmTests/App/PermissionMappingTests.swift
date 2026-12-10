import CoreLocation
import XCTest
@testable import TrainAlarm

@MainActor
final class PermissionMappingTests: XCTestCase {
    func testAlarmKitAuthorizationMapsToPermissionStatus() {
        XCTAssertEqual(PermissionMapping.status(AlarmAuthorization.authorized), .granted)
        XCTAssertEqual(PermissionMapping.status(AlarmAuthorization.denied), .denied)
        XCTAssertEqual(PermissionMapping.status(AlarmAuthorization.notDetermined), .notDetermined)
    }

    func testLocationAuthorizationMapsToPermissionStatus() {
        XCTAssertEqual(PermissionMapping.status(CLAuthorizationStatus.authorizedWhenInUse), .granted)
        XCTAssertEqual(PermissionMapping.status(CLAuthorizationStatus.authorizedAlways), .granted)
        XCTAssertEqual(PermissionMapping.status(CLAuthorizationStatus.denied), .denied)
        XCTAssertEqual(PermissionMapping.status(CLAuthorizationStatus.restricted), .denied)
        XCTAssertEqual(PermissionMapping.status(CLAuthorizationStatus.notDetermined), .notDetermined)
    }

    func testIosRequiresAlarmsAndOnlyAsksForLocationOptionally() {
        let permissions = SystemPermissions()
        XCTAssertEqual(permissions.requiredKinds, [.alarm])
        XCTAssertEqual(permissions.optionalKinds, [.location])
        XCTAssertEqual(permissions.status(.notifications), .granted)
        XCTAssertEqual(permissions.status(.fullScreenIntent), .granted)
    }

    func testBackgroundLocationIsSettingsOnlyAndNeverRequiredOrOptional() {
        let permissions = SystemPermissions()
        XCTAssertEqual(permissions.settingsOnlyKinds, [.backgroundLocation])
        XCTAssertFalse(permissions.requiredKinds.contains(.backgroundLocation))
        XCTAssertFalse(permissions.optionalKinds.contains(.backgroundLocation))
    }
}

@MainActor
final class AlwaysLocationPermissionTests: XCTestCase {
    private final class FakeClient: AlwaysLocationClient {
        var authorization: CLAuthorizationStatus
        private(set) var alwaysRequests = 0
        init(_ authorization: CLAuthorizationStatus) { self.authorization = authorization }
        func requestAlways() { alwaysRequests += 1 }
    }

    private func make(_ auth: CLAuthorizationStatus, timeout: Duration = .seconds(15))
        -> (AlwaysLocationPermission, FakeClient, UserDefaults) {
        let defaults = UserDefaults(suiteName: "always-test-\(UUID().uuidString)")!
        let client = FakeClient(auth)
        return (AlwaysLocationPermission(client: client, defaults: defaults, timeout: timeout), client, defaults)
    }

    func testAlwaysIsGranted() {
        XCTAssertEqual(make(.authorizedAlways).0.status, .granted)
    }

    func testWhenInUseIsNotDeterminedUntilAskedThenDenied() async {
        let (permission, client, _) = make(.authorizedWhenInUse, timeout: .milliseconds(20))
        XCTAssertEqual(permission.status, .notDetermined)
        _ = await permission.request()
        XCTAssertEqual(client.alwaysRequests, 1)
        XCTAssertEqual(permission.status, .denied)
    }

    func testDeniedAndNotDeterminedMapAsLocationDoes() {
        XCTAssertEqual(make(.denied).0.status, .denied)
        XCTAssertEqual(make(.restricted).0.status, .denied)
        XCTAssertEqual(make(.notDetermined).0.status, .notDetermined)
    }

    func testRequestReturnsAtOnceWhenWhenInUseIsNotGranted() async {
        for auth in [CLAuthorizationStatus.notDetermined, .denied, .authorizedAlways] {
            let (permission, client, defaults) = make(auth)
            let result = await permission.request()
            XCTAssertEqual(result, permission.status)
            XCTAssertEqual(client.alwaysRequests, 0)
            XCTAssertFalse(defaults.bool(forKey: AlwaysLocationPermission.askedKey))
        }
    }

    func testRequestReturnsAtOnceWhenAlreadyAsked() async {
        let (permission, client, defaults) = make(.authorizedWhenInUse)
        defaults.set(true, forKey: AlwaysLocationPermission.askedKey)
        let result = await permission.request()
        XCTAssertEqual(result, .denied)
        XCTAssertEqual(client.alwaysRequests, 0)
    }

    func testRequestAsksOnceAndResumesOnTheNextAuthorizationChange() async {
        let (permission, client, defaults) = make(.authorizedWhenInUse)
        let task = Task { await permission.request() }
        while client.alwaysRequests == 0 { await Task.yield() }
        XCTAssertTrue(defaults.bool(forKey: AlwaysLocationPermission.askedKey))
        client.authorization = .authorizedAlways
        permission.authorizationChanged()
        let result = await task.value
        XCTAssertEqual(result, .granted)
    }

    func testRequestTimesOutWithTheCurrentStatus() async {
        let (permission, client, _) = make(.authorizedWhenInUse, timeout: .milliseconds(30))
        let result = await permission.request()
        XCTAssertEqual(client.alwaysRequests, 1)
        XCTAssertEqual(result, .denied, "asked flag is set, still When-In-Use")
    }
}
