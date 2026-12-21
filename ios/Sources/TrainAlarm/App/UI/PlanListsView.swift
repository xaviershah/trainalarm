import SwiftUI

/// Upcoming (saved), Recent searches and Past journeys. Each section is hidden when empty, so a first run shows none.
struct PlanListsView: View {
    @Bindable var model: SessionModel
    @Environment(\.colors) private var c

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            if !model.saved.isEmpty {
                section(PlanText.sectionUpcoming) {
                    ForEach(model.saved, id: \.id) { journey in
                        HStack(spacing: 10) {
                            Button { model.selectJourney(journey) } label: {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(PlanText.pairTitle(from: model.stationName(journey.from), to: model.stationName(journey.to))).font(.subheadline.bold()).foregroundStyle(c.head)
                                    Text(PlanText.savedRowDetail(journey, now: Date()))
                                        .font(.footnote).foregroundStyle(c.muted)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(PlanText.a11ySavedRow(from: model.stationName(journey.from), to: model.stationName(journey.to), departs: PlanText.dayAndClock(journey.departure, now: Date())))
                            Button { model.unsave(id: journey.id) } label: { Text(PlanText.buttonRemove).tapTarget(alignment: .trailing) }
                                .font(.footnote).foregroundStyle(c.tealText)
                                .accessibilityLabel(PlanText.a11yRemoveSaved(to: model.stationName(journey.to)))
                        }
                        .rowStyle(c)
                    }
                }
            }
            if !model.recents.isEmpty {
                section(PlanText.sectionRecent) {
                    ForEach(Array(model.recents.enumerated()), id: \.offset) { _, pair in
                        Button { model.usePair(pair) } label: {
                            Text(PlanText.pairTitle(from: model.stationName(pair.from), to: model.stationName(pair.to)))
                                .font(.subheadline).foregroundStyle(c.head)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(PlanText.a11ySearchPair(from: model.stationName(pair.from), to: model.stationName(pair.to)))
                        .rowStyle(c)
                    }
                }
            }
            if !model.history.isEmpty {
                section(PlanText.sectionPast) {
                    ForEach(Array(model.history.enumerated()), id: \.offset) { _, entry in
                        HStack(spacing: 10) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(PlanText.pairTitle(from: model.stationName(entry.from), to: model.stationName(entry.to))).font(.subheadline.bold()).foregroundStyle(c.head)
                                Text(PlanText.pastDayLabel(entry.departure, now: Date())).font(.footnote).foregroundStyle(c.muted)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .accessibilityElement(children: .combine)
                            Button { model.again(entry) } label: { Text(PlanText.buttonAgain).tapTarget(alignment: .trailing) }
                                .font(.footnote.bold()).foregroundStyle(c.tealText)
                                .accessibilityLabel(PlanText.a11yAgain(from: model.stationName(entry.from), to: model.stationName(entry.to)))
                        }
                        .rowStyle(c)
                    }
                }
            }
        }
    }

    private func section<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.anton(20)).textCase(.uppercase).foregroundStyle(c.head).accessibilityAddTraits(.isHeader)
            content()
        }
    }
}

private extension View {
    func rowStyle(_ c: AppColors) -> some View {
        padding(.horizontal, 14).padding(.vertical, 12)
            .frame(maxWidth: .infinity)
            .background(c.surface, in: RoundedRectangle(cornerRadius: 16))
    }
}
