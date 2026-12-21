import SwiftUI

/// The Plan tab when a planner exists. It only ever uses `setPlanFrom`/`setPlanTo`, never `selectFrom`/`selectTo`,
/// so planning does not trigger the live-board load; the board appears only after "Live departures".
struct PlanHomeView: View {
    @Bindable var model: SessionModel
    let isDemo: Bool
    @Environment(\.colors) private var c
    @State private var picking: Field?
    @State private var showWhenSheet = false
    @Environment(\.dynamicTypeSize) private var typeSize
    enum Field: Identifiable { case from, to; var id: Self { self } }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Text(PlanText.planTitle).font(.anton(20)).textCase(.uppercase).foregroundStyle(c.head)
                    if isDemo { Pill(text: "Demo data") }
                }
                if let offer = model.nextOffer { NextTrainCard(model: model, offer: offer) }
                if let journey = model.selectedJourney {
                    JourneyDetailView(model: model, journey: journey)
                } else {
                    if model.planState == .idle {
                        Text(PlanText.whereTo).font(.anton(58)).textCase(.uppercase).foregroundStyle(c.head)
                            .lineLimit(2).minimumScaleFactor(0.5).dynamicTypeSize(...DynamicTypeSize.xxxLarge)   // display type: scales, but stops before it breaks words
                            .accessibilityAddTraits(.isHeader)
                    }
                    searchCard
                    if model.planFrom == nil { nearestChip }
                    if model.planState != .idle { PlanResultsView(model: model) } else { PlanListsView(model: model) }
                    liveDepartures
                }
            }
            .padding(18)
        }
        .background(c.bg.ignoresSafeArea())
        .onAppear { model.reloadPlanStores() }
        .onDisappear { model.leavePlanScreen() }
        .sheet(item: $picking) { field in
            StationSearchSheet(model: model, title: field == .from ? PlanText.fromTitle : PlanText.toTitle,
                               prompt: field == .from ? PlanText.fromPrompt : PlanText.toPrompt) { station in
                if field == .from { model.setPlanFrom(station) } else { model.setPlanTo(station) }
            }
        }
        .sheet(isPresented: $showWhenSheet) { WhenSheet(model: model) }
        .sheet(isPresented: Binding(get: { model.phase == .confirming }, set: { if !$0 { model.backToSelecting() } })) {
            ConfirmSheet(model: model)
        }
    }

    private var searchCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            stationRow(PlanText.fromTitle, model.planFrom) { picking = .from }
            stationRow(PlanText.toTitle, model.planTo) { picking = .to }
            swapAndWhen
            BigButton(title: PlanText.buttonSearch, isEnabled: model.canSearchPlans) { Task { await model.searchPlans() } }
                .accessibilityLabel(PlanText.a11ySearch)
        }
        .padding(16)
        .background(c.surface, in: RoundedRectangle(cornerRadius: 18))
    }

    /// Swap and the When button; stacked at accessibility sizes so neither word wraps mid-word.
    private var swapAndWhen: some View {
        let stacked = typeSize.isAccessibilitySize
        let layout = stacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0)) : AnyLayout(HStackLayout())
        return layout {
            Button { model.swapPlanStations() } label: { Label(PlanText.buttonSwap, systemImage: "arrow.up.arrow.down").tapTarget() }
                .accessibilityLabel(PlanText.a11ySwap)
            if !stacked { Spacer() }
            Button { showWhenSheet = true } label: {
                Text(PlanText.whenLabel(model.planWhen)).multilineTextAlignment(stacked ? .leading : .trailing)
                    .tapTarget(alignment: stacked ? .leading : .trailing)
            }
            .accessibilityLabel(PlanText.a11yWhen(model.planWhen))
            .accessibilityHint(PlanText.a11yWhenHint)
        }
        .font(.footnote).foregroundStyle(c.text).fixedSize(horizontal: false, vertical: true)
    }

    private func stationRow(_ title: String, _ station: Station?, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.caption).foregroundStyle(c.muted)
                Text(station?.name ?? PlanText.chooseStation).font(.title3.bold()).foregroundStyle(station == nil ? c.muted : c.head)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(PlanText.a11yStation(title, station?.name))
    }

    /// Fills the plan's From only; the live-board pair is not touched.
    private var nearestChip: some View {
        VStack(alignment: .leading, spacing: 6) {
            Button {
                Task { await model.useNearestStationForPlan() }
            } label: {
                Text(model.isFindingNearest ? PlanText.nearestFinding : PlanText.nearestChip)
                    .font(.footnote).foregroundStyle(c.text)
                    .padding(.horizontal, 12).padding(.vertical, 5)
                    .frame(minHeight: 44)
                    .overlay(Capsule().stroke(c.muted.opacity(0.6), lineWidth: 1.5))
                    .contentShape(Capsule())
            }
            .buttonStyle(.plain)
            .disabled(model.isFindingNearest)
            if let failure = model.nearestFailure {
                Text(failure == .permissionDenied ? PlanText.nearestDenied : PlanText.nearestNoFix)
                    .font(.footnote).foregroundStyle(c.muted)
            }
        }
    }

    @ViewBuilder private var liveDepartures: some View {
        if model.planFrom != nil && model.planTo != nil && model.planState == .idle {
            BigButton(title: PlanText.buttonLiveDepartures, style: .ghost) { Task { await model.showLiveDepartures() } }
                .accessibilityLabel(PlanText.a11yLive)
        }
        if model.board != .idle { BoardSection(model: model) }
    }
}

/// Now, Leave at, Arrive by. The date picker is bounded by `PlanConfig.maxDaysAhead` and shows London time.
private struct WhenSheet: View {
    @Bindable var model: SessionModel
    @Environment(\.dismiss) private var dismiss
    @State private var mode = 0
    @State private var date = Date()

    var body: some View {
        NavigationStack {
            Form {
                Picker("When", selection: $mode) { Text(PlanText.whenNow).tag(0); Text(PlanText.whenLeaveAt).tag(1); Text(PlanText.whenArriveBy).tag(2) }
                    .pickerStyle(.segmented)
                if mode != 0 {
                    DatePicker(PlanText.whenDateTime, selection: $date, in: Date()...Date().addingTimeInterval(Double(PlanConfig.maxDaysAhead) * 86_400),
                               displayedComponents: [.date, .hourAndMinute])
                        .environment(\.timeZone, LondonTime.zone)
                }
            }
            .navigationTitle("When").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button(PlanText.buttonDone) { apply(); dismiss() } } }
        }
        .presentationDetents([.medium])
        .onAppear {
            switch model.planWhen {
            case .now: mode = 0
            case .departAt(let d): mode = 1; date = max(d, Date())
            case .arriveBy(let d): mode = 2; date = max(d, Date())
            }
        }
    }

    /// Only a changed value reaches the model (setting it clears any results), with seconds dropped so "08:00" means 08:00.
    private func apply() {
        let minute = Date(timeIntervalSince1970: (date.timeIntervalSince1970 / 60).rounded(.down) * 60)
        let chosen: PlanWhen = mode == 0 ? .now : mode == 1 ? .departAt(minute) : .arriveBy(minute)
        if chosen != model.planWhen { model.setPlanWhen(chosen) }
    }
}
