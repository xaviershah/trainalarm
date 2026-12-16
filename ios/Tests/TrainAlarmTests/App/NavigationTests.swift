import XCTest
@testable import TrainAlarm

final class NavigationTests: XCTestCase {
    func testStartsOnPlan() { XCTAssertEqual(TabState().selected, .plan) }

    func testTrackingSelectsJourney() {
        var t = TabState(); t.phaseChanged(.tracking)
        XCTAssertEqual(t.selected, .journey)
    }
    func testRingingAndEndedSelectJourney() {
        var t = TabState(); t.phaseChanged(.ringing); XCTAssertEqual(t.selected, .journey)
        t = TabState(); t.phaseChanged(.ended(.arrived)); XCTAssertEqual(t.selected, .journey)
        t = TabState(); t.phaseChanged(.ended(.imOff)); XCTAssertEqual(t.selected, .journey)
    }
    func testAJourneyStartingDoesNotPullTheUserOffSettings() {
        var t = TabState(); t.select(.settings); t.phaseChanged(.tracking)
        XCTAssertEqual(t.selected, .settings)
    }
    func testLeavingSettingsGoesToThePressedTab() {
        var t = TabState(); t.select(.settings); t.phaseChanged(.tracking)
        t.select(.plan); XCTAssertEqual(t.selected, .plan)
        t.select(.settings); t.select(.journey); XCTAssertEqual(t.selected, .journey)
    }
    func testReturningHomeFromJourneyGoesToPlan() {
        var t = TabState(); t.phaseChanged(.tracking); t.phaseChanged(.ended(.arrived)); t.phaseChanged(.selecting)
        XCTAssertEqual(t.selected, .plan)
    }
    func testNoJourneyPhasesLeavePlanAndSettingsAlone() {
        var t = TabState(); t.select(.settings); t.phaseChanged(.selecting); t.phaseChanged(.confirming)
        XCTAssertEqual(t.selected, .settings)
        t.select(.plan); t.phaseChanged(.confirming); XCTAssertEqual(t.selected, .plan)
    }
    func testUserCanSwitchToPlanWhileTracking() {
        var t = TabState(); t.phaseChanged(.tracking); t.select(.plan)
        XCTAssertEqual(t.selected, .plan)
    }
    func testOnlyTrackingRingingAndEndedHaveAnActiveJourney() {
        XCTAssertFalse(SessionPhase.selecting.hasActiveJourney)
        XCTAssertFalse(SessionPhase.confirming.hasActiveJourney)
        XCTAssertTrue(SessionPhase.tracking.hasActiveJourney)
        XCTAssertTrue(SessionPhase.ringing.hasActiveJourney)
        XCTAssertTrue(SessionPhase.ended(.arrived).hasActiveJourney)
    }
    @MainActor func testLaunchedOnATrackingPhaseGoesToJourneyWithoutSettingsRequested() {
        let n = NavigationModel(); n.launched(phase: .tracking, opensSettings: false)
        XCTAssertEqual(n.tabs.selected, .journey)
    }
    @MainActor func testLaunchedWithOpensSettingsEndsOnSettings() {
        let n = NavigationModel(); n.launched(phase: .selecting, opensSettings: true)
        XCTAssertEqual(n.tabs.selected, .settings)
    }

    func testTabLabelsAndIconsAreFixed() {
        XCTAssertEqual([AppTab.plan, .journey, .settings].map(\.title), ["Plan", "Journey", "Settings"])
        XCTAssertEqual([AppTab.plan, .journey, .settings].map(\.systemImage), ["magnifyingglass", "map", "gearshape"])
    }
}
