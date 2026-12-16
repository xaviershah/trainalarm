import Foundation
import Observation

enum AppTab: Equatable { case plan, journey, settings }

/// The selected tab as a small reducer. The session phase can auto-select Journey, but never pulls the user off Settings.
struct TabState: Equatable {
    private(set) var selected: AppTab = .plan

    mutating func select(_ tab: AppTab) { selected = tab }

    mutating func phaseChanged(_ phase: SessionPhase) {
        switch phase {
        case .tracking, .ringing, .ended:
            if selected != .settings { selected = .journey }
        case .selecting, .confirming:
            if selected == .journey { selected = .plan }
        }
    }
}

/// Held by `AppEnvironment`, which lives for the whole app, so the selection survives `RootView` swapping screens.
@MainActor @Observable
final class NavigationModel {
    private(set) var tabs = TabState()
    func select(_ tab: AppTab) { tabs.select(tab) }
    func phaseChanged(_ phase: SessionPhase) { tabs.phaseChanged(phase) }

    /// The launch wiring, one call so it is testable: the phase decides first (a resumed journey or a tracking scenario
    /// lands on Journey), then a scenario that opens Settings wins.
    func launched(phase: SessionPhase, opensSettings: Bool) {
        tabs.phaseChanged(phase)
        if opensSettings { tabs.select(.settings) }
    }
}

extension SessionPhase {
    /// True while a journey exists (tracking, ringing or just ended). The Plan tab then shows "Journey in progress".
    var hasActiveJourney: Bool {
        switch self { case .tracking, .ringing, .ended: return true; case .selecting, .confirming: return false }
    }
}

extension AppTab {
    var title: String {
        switch self { case .plan: return "Plan"; case .journey: return "Journey"; case .settings: return "Settings" }
    }
    var systemImage: String {
        switch self { case .plan: return "magnifyingglass"; case .journey: return "map"; case .settings: return "gearshape" }
    }
}
