import SwiftUI

struct RootView: View {
    let environment: AppEnvironment
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        ThemedRoot(settings: environment.settings) {
            Group {
                if case .ringing = environment.model.phase {
                    RingingView(model: environment.model)          // full screen, no tab bar
                } else {
                    TabShell(environment: environment)
                }
            }
            .task {
                await environment.applyScenario?()
                environment.navigation.launched(phase: environment.model.phase, opensSettings: environment.opensSettings)
            }
            .task {
                await environment.resumeJourneyIfReal()
                environment.navigation.phaseChanged(environment.model.phase)
            }
            .task {
                // Real builds only: the demo alarm scheduler never rings.
                guard !environment.isDemo else { return }
                for await _ in AlarmRingSignal.stream() { environment.model.alarmRang() }
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active { environment.model.appBecameActive(now: Date()) }
            }
            .onChange(of: environment.model.phase) { _, phase in environment.navigation.phaseChanged(phase) }
        }
    }
}

private struct TabShell: View {
    let environment: AppEnvironment
    @Environment(\.colors) private var c          // \.colors is set inside ThemedRoot, so this lives in a child view

    var body: some View {
        VStack(spacing: 0) {
            content
            AppTabBar(selected: environment.navigation.tabs.selected) { environment.navigation.select($0) }
        }
        .background(c.bg.ignoresSafeArea())
    }

    @ViewBuilder private var content: some View {
        switch environment.navigation.tabs.selected {
        case .plan:
            if environment.model.phase.hasActiveJourney {
                JourneyRunningView { environment.navigation.select(.journey) }
            } else if environment.model.hasPlanner {
                PlanHomeView(model: environment.model, isDemo: environment.isDemo)
            } else {
                HomeView(model: environment.model, liveDataSetUp: environment.liveDataSetUp, isDemo: environment.isDemo)
            }
        case .journey:
            switch environment.model.phase {
            case .tracking: TrackingView(model: environment.model)
            case .ended(let reason): EndedView(model: environment.model, reason: reason)
            default: NoJourneyView { environment.navigation.select(.plan) }
            }
        case .settings:
            SettingsView(model: environment.model, settings: environment.settings)
        }
    }
}
