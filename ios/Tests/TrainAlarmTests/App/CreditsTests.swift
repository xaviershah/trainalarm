import XCTest
@testable import TrainAlarm

final class CreditsTests: XCTestCase {
    func testSiteLink() {
        XCTAssertEqual(Credits.siteText, "Train times: Realtime Trains")
        XCTAssertEqual(Credits.siteURL.absoluteString, "https://www.realtimetrains.co.uk")
        XCTAssertEqual(Credits.siteURL.scheme, "https")
        XCTAssertEqual(Credits.siteURL.host, "www.realtimetrains.co.uk")
    }

    func testTermsLink() {
        XCTAssertEqual(Credits.termsText, "Realtime Trains terms")
        XCTAssertEqual(Credits.termsURL.absoluteString, "https://www.realtimetrains.co.uk/legal/")
        XCTAssertEqual(Credits.termsURL.scheme, "https")
        XCTAssertEqual(Credits.termsURL.host, "www.realtimetrains.co.uk")
    }

    func testAccessibilityLabelsSayTheyOpenTheWebsite() {
        XCTAssertEqual(Credits.siteAccessibilityLabel, "Train times: Realtime Trains. Opens the website.")
        XCTAssertEqual(Credits.termsAccessibilityLabel, "Realtime Trains terms. Opens the website.")
    }

    func testMapCreditIsTheExactString() {
        XCTAssertEqual(Credits.mapText, "Map data © OpenStreetMap contributors, © OpenMapTiles, tiles by OpenFreeMap")
        XCTAssertEqual(Credits.mapAccessibilityLabel, "Map data from OpenStreetMap contributors, OpenMapTiles, tiles by OpenFreeMap.")
    }

    func testJourneyPlanCredits() {
        XCTAssertEqual(Credits.plannerText, "Journey plans: Transitous (MOTIS)")
        XCTAssertEqual(Credits.plannerURL.absoluteString, "https://transitous.org/sources")
        XCTAssertEqual(Credits.nreText, "Powered by National Rail Enquiries")
        XCTAssertEqual(Credits.plannerPrivacyText, "Journey searches send the coordinates of the two stations, the date and the time to the journey planner. Your own location is never sent.")
        XCTAssertTrue(Credits.plannerAccessibilityLabel.hasSuffix("Opens the website."))
    }
}
