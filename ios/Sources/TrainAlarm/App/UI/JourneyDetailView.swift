import SwiftUI

/// Whether the Track button of one train leg can be used right now. Pure, so it is tested without drawing.
enum TrackAvailability: Equatable {
    case ready
    case notToday(dayLabel: String)
    case coolingDown(seconds: Int)
    case busy

    static func of(_ leg: TrainLeg, now: Date, blockedUntil: Date?, canTrack: Bool) -> TrackAvailability {
        if !LondonTime.sameDay(leg.departure, now) { return .notToday(dayLabel: TimeText.dateLabel(for: leg.departure, now: now) ?? "") }
        if let until = blockedUntil, until > now { return .coolingDown(seconds: Int(until.timeIntervalSince(now).rounded(.up))) }
        return canTrack ? .ready : .busy
    }

    var isEnabled: Bool { self == .ready }

    /// The line under a disabled button; nil when it is usable.
    var caption: String? {
        switch self {
        case .ready: return nil
        case .busy: return PlanText.findingTrain
        case .notToday(let day): return PlanText.notTodayCaption(day: day)
        case .coolingDown(let seconds): return PlanText.retryIn(seconds: seconds)
        }
    }
}

/// One journey option in full: each train with a Track button, each change as a row, and Save for later.
struct JourneyDetailView: View {
    @Bindable var model: SessionModel
    let journey: PlannedJourney
    @Environment(\.colors) private var c
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Button { model.selectJourney(nil) } label: { Label(PlanText.buttonBack, systemImage: "chevron.left").tapTarget() }
                .font(.subheadline.bold()).foregroundStyle(c.tealText)
                .accessibilityLabel(PlanText.a11yBack)
            Text("\(model.stationName(journey.from)) to \(model.stationName(journey.to))")
                .font(.anton(30)).textCase(.uppercase).foregroundStyle(c.head)
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge).accessibilityAddTraits(.isHeader)
            Text(PlanText.scheduledTimesSummary(journey)).font(.footnote).foregroundStyle(c.muted)
            TimelineView(.periodic(from: .now, by: 1)) { context in
                VStack(alignment: .leading, spacing: 10) {
                    ForEach(Array(journey.legs.enumerated()), id: \.offset) { index, leg in
                        switch leg {
                        case .train(let train): trainBlock(train, index: index, now: context.date)
                        case .change(let change):
                            let label = PlanText.changeRowLabel(change, fromName: model.stationName(change.from), toName: model.stationName(change.to))
                            Text(label).font(.footnote).foregroundStyle(c.muted)
                                .frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 6)
                                .accessibilityLabel(label)
                        }
                    }
                }
            }
            if let message = model.matchMessage {
                StateCardView(card: StateCard(tone: .warn, title: PlanText.couldNotTrackTitle, detail: message))
            }
            saveButton
        }
    }

    private func trainBlock(_ leg: TrainLeg, index: Int, now: Date) -> some View {
        let availability = TrackAvailability.of(leg, now: now, blockedUntil: model.matchBlockedUntil, canTrack: model.canTrackLeg(now: now))
        let from = model.stationName(leg.from), to = model.stationName(leg.to)
        return VStack(alignment: .leading, spacing: 8) {
            stopRow(PlanText.clock(leg.departure), from)
            stopRow(PlanText.clock(leg.arrival), to)
            Text(PlanText.legOperatorLine(operatorName: leg.operatorName, headsign: leg.headsign))
                .font(.footnote).foregroundStyle(c.muted)
            BigButton(title: PlanText.buttonTrackThisTrain, isEnabled: availability.isEnabled) {
                Task { await model.trackLeg(journey, legIndex: index) }
            }
            .accessibilityLabel(PlanText.trackButtonLabel(from: from, to: to))
            if let caption = availability.caption {
                HStack(spacing: 8) {
                    if availability == .busy { ProgressView() }
                    Text(caption).font(.caption).foregroundStyle(c.muted)
                }
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(c.surface, in: RoundedRectangle(cornerRadius: 16))
    }

    /// Time and station side by side; stacked at accessibility text sizes so neither is cut off.
    private func stopRow(_ time: String, _ name: String) -> some View {
        let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2)) : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 6))
        return layout {
            Text(time).font(.title3.bold().monospacedDigit()).foregroundStyle(c.head)
            Text(name).font(.subheadline.bold()).foregroundStyle(c.head).fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder private var saveButton: some View {
        if model.saved.contains(where: { $0.id == journey.id }) {
            BigButton(title: PlanText.buttonSaved, style: .ghost) { model.unsave(id: journey.id) }
                .accessibilityLabel(PlanText.a11ySaved)
        } else {
            BigButton(title: PlanText.buttonSave, style: .ghost) { model.save(journey) }
                .accessibilityLabel(PlanText.a11ySave)
        }
    }
}
