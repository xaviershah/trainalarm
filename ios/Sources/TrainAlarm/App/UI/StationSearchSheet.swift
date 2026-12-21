import SwiftUI

/// Picks a station. What happens with the pick is the caller's business (`onPick`), so the plan flow never touches the live-board pair.
struct StationSearchSheet: View {
    @Bindable var model: SessionModel
    let title: String
    let prompt: String
    let onPick: (Station) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.colors) private var c
    @State private var query = ""

    var body: some View {
        let results = query.isEmpty ? model.recentStations : model.search(query)
        NavigationStack {
            List {
                if query.isEmpty && !results.isEmpty {
                    Text(PlanText.recentHeader).font(.footnote.bold()).foregroundStyle(c.muted).listRowBackground(c.bg)
                        .accessibilityAddTraits(.isHeader)
                }
                ForEach(results) { station in
                    Button { onPick(station); dismiss() } label: {
                        HStack { Text(station.name); Spacer(); Text(station.id).font(.footnote.monospaced()).foregroundStyle(c.muted) }
                    }
                    .foregroundStyle(c.head)
                    .listRowBackground(c.surface)
                    .accessibilityLabel("\(station.name), \(station.id)")
                }
            }
            .scrollContentBackground(.hidden)
            .background(c.bg)
            .searchable(text: $query, prompt: prompt)
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .overlay {
                if query.isEmpty && results.isEmpty { Text("Type a station name").foregroundStyle(c.muted) }
                else if !query.isEmpty && results.isEmpty { Text("No station called that").foregroundStyle(c.muted) }
            }
        }
        .presentationBackground(c.bg)
    }
}
