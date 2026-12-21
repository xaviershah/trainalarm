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

    /// The map credit, shown in Settings > About. The map also shows MapLibre's own attribution button.
    static let mapText = "Map data © OpenStreetMap contributors, © OpenMapTiles, tiles by OpenFreeMap"
    static let mapAccessibilityLabel = "Map data from OpenStreetMap contributors, OpenMapTiles, tiles by OpenFreeMap."

    static let plannerText = "Journey plans: Transitous (MOTIS)"
    static let plannerURL = URL(string: "https://transitous.org/sources")!
    static let plannerAccessibilityLabel = "\(plannerText). Opens the website."
    static let nreText = "Powered by National Rail Enquiries"
    static let plannerPrivacyText = "Journey searches send the coordinates of the two stations, the date and the time to the journey planner. Your own location is never sent."
}
