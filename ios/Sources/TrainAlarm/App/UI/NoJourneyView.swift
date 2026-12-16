import SwiftUI

struct NoJourneyView: View {
    let onGoToPlan: () -> Void
    @Environment(\.colors) private var c

    var body: some View {
        VStack {
            VStack(alignment: .leading, spacing: 10) {
                Text("No journey running").font(.anton(30)).textCase(.uppercase).foregroundStyle(c.head)
                Text("Pick a train on the Plan tab to start tracking.").font(.footnote).foregroundStyle(c.text)
                BigButton(title: "Go to Plan", style: .ghost, action: onGoToPlan)
            }
            .frame(maxWidth: .infinity, alignment: .leading).padding(18)
            .background(c.surface, in: RoundedRectangle(cornerRadius: 18))
            .padding(18)
            Spacer()
        }
        .background(c.bg.ignoresSafeArea())
    }
}
