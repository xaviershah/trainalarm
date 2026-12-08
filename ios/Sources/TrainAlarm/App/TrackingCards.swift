import Foundation

struct StateCard: Equatable {
    enum Tone { case warn, error, info, plain }
    let tone: Tone
    let title: String
    let detail: String
}

enum TrackingCards {
    /// The line under the cards. It must not over-claim background tracking until the device checklist passes.
    static func footer(locationOff: Bool) -> String {
        locationOff ? "Location is off, so live updates pause when you leave the app. Your alarm is still set."
                    : "Your alarm is set either way. Live updates should continue if you leave the app."
    }

    /// The cards the tracking screen shows, most urgent first (spec section 6).
    static func make(display d: TrackingDisplay, destination: String) -> [StateCard] {
        var cards: [StateCard] = []
        if d.alarmNotSet {
            cards.append(StateCard(tone: .error, title: "Your alarm is NOT set",
                                   detail: "TrainAlarm could not schedule it and will keep trying. Do not rely on it yet."))
        }
        if d.cancelled {
            cards.append(StateCard(tone: .warn, title: "Train cancelled",
                                   detail: "This train will not run. Your alarm stays set until you tap I'm off."))
        }
        if d.destinationDropped {
            cards.append(StateCard(tone: .error, title: "\(destination) is no longer on this route",
                                   detail: "The train has been diverted. Your alarm stays set. Check with station staff."))
        }
        if d.locationOff {
            cards.append(StateCard(tone: .warn, title: "Location is off",
                                   detail: "There is no GPS backup if live data drops. Turn it on in Settings."))
        }
        if d.rateLimited {
            cards.append(StateCard(tone: .plain, title: "Train data is busy", detail: "Too many requests. Retrying shortly."))
        } else if d.feedLost {
            let last = d.lastGoodAt.map { " Last good update \(TimeText.clock($0).plain)." } ?? ""
            let how = d.locationOff ? "Using the timetable only." : "Using the timetable and your GPS."
            cards.append(StateCard(tone: .plain, title: "No live data", detail: "\(how)\(last)"))
        }
        if d.isEstimated {
            let how = d.estimateSource == .gpsPace ? "Worked out from your speed and position." : "Worked out from the last live update."
            cards.append(StateCard(tone: .info, title: "Estimated arrival", detail: how))
        }
        return cards
    }
}
