import Foundation

/// Every planner string, in one place. Android: `PlanText.kt`, character for character.
enum PlanText {
    static func changesLabel(_ n: Int) -> String { n == 0 ? "Direct" : n == 1 ? "1 change" : "\(n) changes" }

    static func durationLabel(_ minutes: Int) -> String {
        let h = minutes / 60, m = minutes % 60
        if h == 0 { return "\(m) min" }
        return m == 0 ? "\(h) h" : "\(h) h \(m) min"
    }

    /// Distinct operators in order of first appearance.
    static func operatorsLabel(_ names: [String]) -> String {
        var seen: [String] = []
        for n in names where !n.isEmpty && !seen.contains(n) { seen.append(n) }
        return seen.joined(separator: ", ")
    }

    static func changeRowLabel(_ leg: ChangeLeg, fromName: String, toName: String) -> String {
        switch leg.kind {
        case .sameStation: return "\(leg.minutes) min to change at \(fromName)"
        case .tube: return "\(leg.minutes) min change: Underground to \(toName)"
        case .walk: return "\(leg.minutes) min change: walk to \(toName)"
        }
    }

    static func trackButtonLabel(from: String, to: String) -> String { "Track \(from) to \(to)" }

    static func whenLabel(_ when: PlanWhen) -> String {
        switch when {
        case .now: return "Leave now"
        case .departAt(let d): return "Leave \(format(d, "EEE d MMM HH:mm"))"
        case .arriveBy(let d): return "Arrive by \(format(d, "EEE d MMM HH:mm"))"
        }
    }

    /// `HH:mm` in London time.
    static func clock(_ date: Date) -> String { format(date, "HH:mm") }

    /// US month names like `TimeText.dateLabel`, so both platforms print `Jul` and `Sep`.
    private static func format(_ date: Date, _ pattern: String) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = LondonTime.zone
        f.dateFormat = pattern
        return f.string(from: date)
    }

    static func exceedsHorizon(_ when: PlanWhen, now: Date) -> Bool {
        switch when {
        case .now: return false
        case .departAt(let d), .arriveBy(let d): return d.timeIntervalSince(now) > Double(PlanConfig.maxDaysAhead) * 86_400
        }
    }

    static func emptyMessage(horizonExceeded: Bool) -> String {
        horizonExceeded ? "Timetables usually reach about five months ahead. Try an earlier date."
                        : "No trains found for this search. Try another time or station."
    }

    static func nextTrain(to name: String, at departure: Date, platform: String?) -> String {
        "Next train to \(name) at \(clock(departure))" + (platform.map { ", platform \($0)" } ?? "")
    }

    static func journeySummary(_ journey: PlannedJourney) -> String {
        let minutes = Int((journey.arrival.timeIntervalSince(journey.departure) / 60).rounded())
        let operators = operatorsLabel(journey.trainLegs.map(\.operatorName))
        return "Departs \(clock(journey.departure)), arrives \(clock(journey.arrival)), \(minutes) minutes, \(changesLabel(journey.changes).lowercased())"
            + (operators.isEmpty ? "" : ", \(operators)")
    }

    static let legNotToday = "Only trains running today can be tracked."
    static let legNotFound = "Could not find this train in live data. Try the live departures."
    static let legRateLimited = "Too many requests. Try again in a minute."
    static let liveInstead = "Show live departures instead"

    // MARK: Screen wording (view strings live here so Android can mirror them)

    static let planTitle = "Plan"
    static let whereTo = "Where to?"
    static let scheduledTimes = "Scheduled times"
    static func scheduledTimesSummary(_ journey: PlannedJourney) -> String { "\(scheduledTimes). \(journeySummary(journey))" }
    static let nextTrainTitle = "Next train"
    static let noJourneysTitle = "No journeys"
    static let couldNotPlanTitle = "Could not plan"
    static let plannerBusyTitle = "The planner is busy"
    static let plannerBusyDetail = "Wait a moment, then try again."
    static let couldNotTrackTitle = "Could not track"
    static func legOperatorLine(operatorName: String, headsign: String) -> String {
        [operatorName, headsign.isEmpty ? "" : "Towards \(headsign)"].filter { !$0.isEmpty }.joined(separator: ". ")
    }
    static let findingTrain = "Finding the train..."
    static func retryIn(seconds: Int) -> String { "Try again in \(seconds) s." }
    static func notTodayCaption(day: String) -> String { "\(day). \(legNotToday)" }

    static let nearestChip = "Use my nearest station"
    static let nearestFinding = "Finding your nearest station..."
    static let nearestDenied = "Location is off. Search for your station instead."
    static let nearestNoFix = "Could not find you yet. Search for your station instead."

    static let fromTitle = "From"
    static let toTitle = "To"
    static let chooseStation = "Choose a station"
    static let fromPrompt = "Where are you now?"
    static let toPrompt = "Where are you going?"

    static let sectionUpcoming = "Upcoming"
    static let sectionRecent = "Recent searches"
    static let sectionPast = "Past journeys"
    static let recentHeader = "Recent"

    static let buttonSearch = "Search"
    static let buttonSwap = "Swap"
    static let buttonEarlier = "Earlier"
    static let buttonLater = "Later"
    static let buttonTryAgain = "Try again"
    static let buttonLiveDepartures = "Live departures"
    static let buttonTrackThisTrain = "Track this train"
    static let buttonTrackNext = "Track next train"
    static let buttonDismiss = "Dismiss"
    static let buttonBack = "Back"
    static let buttonSave = "Save for later"
    static let buttonSaved = "Saved"
    static let buttonRemove = "Remove"
    static let buttonAgain = "Again"
    static let buttonDone = "Done"

    static let whenNow = "Now"
    static let whenLeaveAt = "Leave at"
    static let whenArriveBy = "Arrive by"
    static let whenDateTime = "Date and time"

    /// "Tue 22 Dec 15:10" or just "15:10" on the same London day as `now`.
    static func dayAndClock(_ date: Date, now: Date) -> String {
        (TimeText.dateLabel(for: date, now: now).map { "\($0) " } ?? "") + clock(date)
    }
    static func pairTitle(from: String, to: String) -> String { "\(from) to \(to)" }
    static func savedRowDetail(_ journey: PlannedJourney, now: Date) -> String {
        "\(dayAndClock(journey.departure, now: now)) to \(clock(journey.arrival)), \(changesLabel(journey.changes))"
    }
    static func pastDayLabel(_ date: Date, now: Date) -> String { TimeText.dateLabel(for: date, now: now) ?? "Today" }

    // Accessibility labels of the new controls
    static func a11yStation(_ title: String, _ name: String?) -> String { "\(title): \(name ?? "not chosen")" }
    static let a11ySwap = "Swap From and To"
    static func a11yWhen(_ when: PlanWhen) -> String { "When: \(whenLabel(when))" }
    static let a11yWhenHint = "Opens the time picker."
    static let a11ySearch = "Search journeys"
    static let a11yEarlier = "Show earlier trains"
    static let a11yLater = "Show later trains"
    static let a11yOptionHint = "Shows the trains and changes."
    static let a11yLive = "Show live departures"
    static func a11yTrackNext(to name: String) -> String { "Track next train to \(name)" }
    static let a11yDismissOffer = "Dismiss the next train"
    static let a11yBack = "Back to the results"
    static let a11ySave = "Save this journey for later"
    static let a11ySaved = "Saved. Double tap to remove from Upcoming."
    static func a11ySavedRow(from: String, to: String, departs: String) -> String { "Saved: \(from) to \(to), departs \(departs)" }
    static func a11yRemoveSaved(to name: String) -> String { "Remove saved journey to \(name)" }
    static func a11ySearchPair(from: String, to: String) -> String { "Search \(from) to \(to)" }
    static func a11yAgain(from: String, to: String) -> String { "Plan \(from) to \(to) again" }
}
