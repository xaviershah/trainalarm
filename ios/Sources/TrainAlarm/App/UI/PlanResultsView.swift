import SwiftUI

/// The result of a search: option rows with Earlier and Later, or the empty, error and busy cards.
struct PlanResultsView: View {
    @Bindable var model: SessionModel
    @Environment(\.colors) private var c

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            switch model.planState {
            case .idle:
                EmptyView()
            case .loading:
                ProgressView().frame(maxWidth: .infinity).padding(.top, 12)
            case .loaded(let journeys, let earlier, let later):
                Text(PlanText.scheduledTimes).font(.footnote.bold()).foregroundStyle(c.muted)
                if earlier != nil && !journeys.isEmpty {
                    BigButton(title: PlanText.buttonEarlier, style: .ghost, isEnabled: !model.isPagingPlans) { Task { await model.loadMorePlans(earlier: true) } }
                        .accessibilityLabel(PlanText.a11yEarlier)
                }
                ForEach(journeys, id: \.id) { journey in
                    Button { model.selectJourney(journey) } label: { PlanOptionRow(journey: journey) }
                        .buttonStyle(.plain)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(PlanText.journeySummary(journey))
                        .accessibilityHint(PlanText.a11yOptionHint)
                }
                if later != nil && !journeys.isEmpty {
                    BigButton(title: PlanText.buttonLater, style: .ghost, isEnabled: !model.isPagingPlans) { Task { await model.loadMorePlans(earlier: false) } }
                        .accessibilityLabel(PlanText.a11yLater)
                }
                liveButton
            case .empty:
                StateCardView(card: StateCard(tone: .plain, title: PlanText.noJourneysTitle,
                                              detail: PlanText.emptyMessage(horizonExceeded: PlanText.exceedsHorizon(model.planWhen, now: Date()))))
                liveButton
            case .failed(let text):
                StateCardView(card: StateCard(tone: .error, title: PlanText.couldNotPlanTitle, detail: text))
                BigButton(title: PlanText.buttonTryAgain, style: .ghost, isEnabled: model.canSearchPlans) { Task { await model.searchPlans() } }
                liveButton
            case .rateLimited:
                StateCardView(card: StateCard(tone: .warn, title: PlanText.plannerBusyTitle, detail: PlanText.plannerBusyDetail))
                BigButton(title: PlanText.buttonTryAgain, style: .ghost, isEnabled: model.canSearchPlans) { Task { await model.searchPlans() } }
                liveButton
            }
        }
    }

    private var liveButton: some View {
        BigButton(title: PlanText.liveInstead, style: .ghost) { Task { await model.showLiveDepartures() } }
            .accessibilityLabel(PlanText.liveInstead)
    }
}

private struct PlanOptionRow: View {
    let journey: PlannedJourney
    @Environment(\.colors) private var c
    @Environment(\.dynamicTypeSize) private var typeSize

    /// Times and facts side by side; stacked at accessibility sizes so nothing is truncated.
    private var layout: AnyLayout {
        typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 12))
    }

    private var timesLayout: AnyLayout {
        typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0)) : AnyLayout(HStackLayout(spacing: 6))
    }

    var body: some View {
        layout {
            VStack(alignment: .leading, spacing: 2) {
                timesLayout {
                    Text(PlanText.clock(journey.departure)).font(.title3.bold().monospacedDigit()).foregroundStyle(c.head).fixedSize()
                    Text("to").font(.footnote).foregroundStyle(c.muted)
                    Text(PlanText.clock(journey.arrival)).font(.title3.bold().monospacedDigit()).foregroundStyle(c.head).fixedSize()
                }
                if let label = TimeText.dateLabel(for: journey.departure, now: Date()) { Text(label).font(.caption2).foregroundStyle(c.muted) }
                Text(PlanText.operatorsLabel(journey.trainLegs.map(\.operatorName))).font(.footnote).foregroundStyle(c.muted).fixedSize(horizontal: false, vertical: true)
            }
            if !typeSize.isAccessibilitySize { Spacer() }
            VStack(alignment: typeSize.isAccessibilitySize ? .leading : .trailing, spacing: 2) {
                Text(PlanText.durationLabel(journey.durationMinutes)).font(.subheadline.bold()).foregroundStyle(c.text)
                Pill(text: PlanText.changesLabel(journey.changes))
            }
        }
        .padding(.horizontal, 14).padding(.vertical, 12)
        .frame(maxWidth: .infinity)
        .background(c.surface, in: RoundedRectangle(cornerRadius: 16))
    }
}
