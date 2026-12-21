#if DEBUG
import Foundation

/// Opens the app in a named state with no live data, for screenshots and demos. Debug builds only.
/// iOS reads `-scenario <name>` from the launch arguments.
enum Scenario: String, CaseIterable {
    case home, board, confirm, tracking
    case trackingLate = "tracking-late"
    case trackingAtStop = "tracking-at-stop"
    case trackingLong = "tracking-long"
    case cancelled, dropped
    case feedLost = "feed-lost"
    case alarmNotSet = "alarm-not-set"
    case ringing, ended, settings
    case plan
    case planResults = "plan-results"
    case planDetail = "plan-detail"
    case planEmpty = "plan-empty"
    case planError = "plan-error"
    case planNext = "plan-next"

    static func from(arguments: [String]) -> Scenario? {
        guard let index = arguments.firstIndex(of: "-scenario"), arguments.indices.contains(index + 1) else { return nil }
        return Scenario(rawValue: arguments[index + 1])
    }

    /// The default lead time the `settings` scenario shows, and the lead time of the `confirm` scenario.
    /// Both are not multiples of 5, so the screenshots show a minute that has no label of its own.
    static let settingsLead = 7
    static let confirmLead = 7

    var usesPlanner: Bool {
        switch self { case .plan, .planResults, .planDetail, .planEmpty, .planError, .planNext: return true; default: return false }
    }

    var opensSettings: Bool { self == .settings }

    /// The screens with a route timeline show a train that has already left, so the marker is part-way along.
    var trainIsUnderway: Bool {
        switch self {
        case .tracking, .trackingLate, .trackingAtStop, .trackingLong, .cancelled, .dropped, .feedLost, .alarmNotSet: return true
        default: return false
        }
    }

    /// The first train is sitting at its first intermediate stop (an at-stop row on the timeline).
    var trainIsAtStop: Bool { self == .trackingAtStop }

    /// The first train runs the long route, so the timeline collapses.
    var usesLongRoute: Bool { self == .trackingLong }

    /// `-demo-speed N` runs the demo clock N times faster (default 1; anything below 1 or not a number is 1).
    static func speed(from arguments: [String]) -> Double {
        guard let index = arguments.firstIndex(of: "-demo-speed"), arguments.indices.contains(index + 1),
              let value = Double(arguments[index + 1]), value >= 1 else { return 1 }
        return value
    }

    /// Drives the model from its empty state to this scenario, using the demo trains from KGX to EDB.
    @MainActor
    func apply(to model: SessionModel, settings: SettingsStore, directory: StationDirectory, now: Date,
               planning: PlanningDependencies = PlanningDependencies(planner: nil)) async {
        if self == .settings { settings.setDefaultLeadMinutes(Self.settingsLead) }
        if usesPlanner { await applyPlan(to: model, directory: directory, planning: planning); return }
        guard self != .home, self != .settings,
              let from = directory.station(crs: "KGX"), let to = directory.station(crs: "EDB") else { return }
        model.selectFrom(from)
        model.selectTo(to)
        await model.loadBoard()
        if self == .board { return }
        guard case let .loaded(services) = model.board else { return }
        await model.choose(services[0])
        model.setLead(self == .confirm ? Self.confirmLead : 15)
        if self == .confirm { return }
        await model.start()
        // The tracker publishes its own start-up events. Let them arrive first, or they overwrite ours.
        try? await Task.sleep(nanoseconds: 500_000_000)
        let eta = model.display.eta ?? now
        let alarm = model.display.alarmAt ?? now
        switch self {
        case .trackingLate: await model.handle(.etaChanged(oldEta: eta, newEta: eta + 240, fireAt: alarm + 240))
        case .cancelled: await model.handle(.serviceCancelled(at: now))
        case .dropped: await model.handle(.destinationLost(at: now))
        case .feedLost: await model.handle(.feedLost(lastGoodAt: now.addingTimeInterval(-360), kind: .network))
        case .alarmNotSet: await model.handle(.alarmSchedulingFailed(fireAt: alarm, message: "demo"))
        case .ringing: model.alarmRang()
        case .ended: await model.handle(.arrived(at: now))
        default: break
        }
    }

    @MainActor
    private func applyPlan(to model: SessionModel, directory: StationDirectory, planning: PlanningDependencies) async {
        model.setPlanFrom(directory.station(crs: "KGX")); model.setPlanTo(directory.station(crs: "EDB"))
        switch self {
        case .planResults, .planEmpty, .planError: await model.searchPlans()
        case .planDetail:
            await model.searchPlans()
            if case .loaded(let journeys, _, _) = model.planState { model.selectJourney(journeys.first { $0.changes == 1 } ?? journeys.first) }
        case .planNext:
            await model.searchPlans()
            if case .loaded(let journeys, _, _) = model.planState, let j = journeys.first(where: { $0.changes == 1 }), let next = j.nextTrainLegIndex(after: 0) {
                planning.progress.save(PlanProgress(journey: j, nextLegIndex: next))
                model.reloadPlanStores()
            }
        default: break
        }
    }
}
#endif
