import Foundation

/// The credit to Realtime Trains shown in Settings > About. Plain text and two links only: no logo, no claim of partnership.
/// The terms URL is the API spec's `termsOfService` (downloads/RTT.GH.API-spec).
enum Credits {
    static let siteText = "Train times: Realtime Trains"
    static let siteURL = URL(string: "https://www.realtimetrains.co.uk")!
    static let siteAccessibilityLabel = "\(siteText). Opens the website."

    static let termsText = "Realtime Trains terms"
    static let termsURL = URL(string: "https://www.realtimetrains.co.uk/legal/")!
    static let termsAccessibilityLabel = "\(termsText). Opens the website."
}
