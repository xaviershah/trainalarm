import XCTest
@testable import TrainAlarm

final class MapStyleLoaderTests: XCTestCase {
    private func json(_ url: URL) throws -> [String: Any] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
    }

    func testNormalLaunchUsesTheBundledStyleForTheTheme() throws {
        XCTAssertEqual(try MapStyleLoader.styleURL(dark: true, arguments: []).lastPathComponent, "trainalarm-dark.json")
        XCTAssertEqual(try MapStyleLoader.styleURL(dark: false, arguments: []).lastPathComponent, "trainalarm-light.json")
    }

    #if DEBUG
    func testTilesOffRemovesTheVectorSourceAndItsLayersButKeepsTheBackground() throws {
        let style = try json(MapStyleLoader.styleURL(dark: true, arguments: ["-map-tiles", "off"]))
        XCTAssertNil((style["sources"] as? [String: Any])?["openmaptiles"])
        let layers = try XCTUnwrap(style["layers"] as? [[String: Any]])
        XCTAssertTrue(layers.contains { $0["type"] as? String == "background" })
        XCTAssertFalse(layers.contains { $0["source-layer"] != nil })
    }

    func testTilesBrokenKeepsTheLayersButPointsTheSourceAtAnUnreachableAddress() throws {
        let real = try json(MapStyleLoader.styleURL(dark: false, arguments: []))
        let broken = try json(MapStyleLoader.styleURL(dark: false, arguments: ["-map-tiles", "broken"]))
        func url(_ s: [String: Any]) -> String? { ((s["sources"] as? [String: Any])?["openmaptiles"] as? [String: Any])?["url"] as? String }
        XCTAssertNotNil(url(broken))
        XCTAssertNotEqual(url(broken), url(real))
        XCTAssertEqual((broken["layers"] as? [[String: Any]])?.count, (real["layers"] as? [[String: Any]])?.count)
    }
    #endif
}
