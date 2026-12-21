import SwiftUI

/// "Next train" between two legs of a followed plan. Shown on the Plan tab and on the ended screen.
struct NextTrainCard: View {
    let model: SessionModel
    let offer: PlanOffer
    @Environment(\.colors) private var c

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            VStack(alignment: .leading, spacing: 8) {
                StateCardView(card: StateCard(tone: .info, title: PlanText.nextTrainTitle,
                                              detail: PlanText.nextTrain(to: model.stationName(offer.to), at: offer.departure, platform: offer.platform)))
                if let message = model.matchMessage { Text(message).font(.footnote).foregroundStyle(c.text) }
                BigButton(title: PlanText.buttonTrackNext, isEnabled: model.canTrackLeg(now: context.date)) { Task { await model.trackNextOffer() } }
                    .accessibilityLabel(PlanText.a11yTrackNext(to: model.stationName(offer.to)))
                BigButton(title: PlanText.buttonDismiss, style: .ghost) { model.dismissOffer() }
                    .accessibilityLabel(PlanText.a11yDismissOffer)
            }
        }
    }
}
