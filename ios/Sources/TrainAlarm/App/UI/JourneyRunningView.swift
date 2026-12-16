import SwiftUI

struct JourneyRunningView: View {
    let onGoToJourney: () -> Void
    @Environment(\.colors) private var c

    var body: some View {
        VStack {
            VStack(alignment: .leading, spacing: 10) {
                Text("Journey in progress").font(.anton(30)).textCase(.uppercase).foregroundStyle(c.head)
                Text("Open the Journey tab to see it or to stop tracking.").font(.footnote).foregroundStyle(c.text)
                BigButton(title: "Go to Journey", style: .ghost, action: onGoToJourney)
            }
            .frame(maxWidth: .infinity, alignment: .leading).padding(18)
            .background(c.surface, in: RoundedRectangle(cornerRadius: 18))
            .padding(18)
            Spacer()
        }
        .background(c.bg.ignoresSafeArea())
    }
}
