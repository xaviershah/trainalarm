import Foundation

/// Where journey plans come from, decided once at launch. Pure (no Bundle, no compile flags beyond `#if DEBUG` around
/// the cases that must not exist in Release), mirroring `RttEndpoint`. Android: `PlannerEndpoint.kt`.
enum PlannerEndpoint: Equatable {
    /// A planner the developer configured (a self-hosted MOTIS): a valid https URL, or loopback in Debug.
    case custom(baseURL: URL)
    /// No planner: the Plan tab keeps today's live-board behaviour.
    case unavailable
    #if DEBUG
    /// The public Transitous server, for developer builds only (its terms do not allow a shipped app).
    case publicServer(baseURL: URL)
    /// Canned journeys (`DemoPlanner`).
    case demo
    #endif

    static let placeholder = "$(PLANNER_BASE_URL)"
    static let contactPlaceholder = "$(PLANNER_CONTACT)"

    #if DEBUG
    static let publicBaseURL = URL(string: "https://api.transitous.org/api/v6")!
    #endif

    /// - Debug and `demo`: `.demo`. Else no (or placeholder) URL: Debug gives the public server, Release gives `.unavailable`.
    /// - A URL that fails validation is `.unavailable` (never the public server). A valid one is `.custom`.
    static func resolve(baseURL: String?, isDebug: Bool, demo: Bool) -> PlannerEndpoint {
        #if DEBUG
        if isDebug && demo { return .demo }
        #endif
        guard let cleaned = RttEndpoint.parseBuildValue(baseURL, placeholder: placeholder) else {
            #if DEBUG
            if isDebug { return .publicServer(baseURL: publicBaseURL) }
            #endif
            return .unavailable
        }
        guard let url = RttEndpoint.validatedBaseURL(cleaned, isDebug: isDebug, placeholder: placeholder) else { return .unavailable }
        return .custom(baseURL: url)
    }

    static func userAgent(version: String, contact: String?) -> String {
        let text = contact?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return text.isEmpty || text == contactPlaceholder ? "TrainAlarm/\(version)" : "TrainAlarm/\(version) (\(text))"
    }

    static var buildBaseURL: String? { RttEndpoint.parseBuildValue(Bundle.main.object(forInfoDictionaryKey: "PlannerBaseURL"), placeholder: placeholder) }
    static var buildContact: String? { RttEndpoint.parseBuildValue(Bundle.main.object(forInfoDictionaryKey: "PlannerContact"), placeholder: contactPlaceholder) }
    static var appVersion: String { Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0" }
}

extension PlannerEndpoint {
    /// The planner this endpoint stands for; nil when there is none. The only place the three cases become objects.
    @MainActor
    func makePlanner(directory: StationDirectory, userAgent: String) -> JourneyPlanner? {
        switch self {
        case .custom(let url): return MotisPlanner(baseURL: url, directory: directory, userAgent: userAgent)
        case .unavailable: return nil
        #if DEBUG
        case .publicServer(let url): return MotisPlanner(baseURL: url, directory: directory, userAgent: userAgent)
        case .demo: return DemoPlanner(directory: directory)
        #endif
        }
    }
}
