import XCTest

final class MapStyleTests: XCTestCase {
    private static let allowedSourceLayers: Set<String> = ["landcover", "landuse", "park", "water", "waterway", "building",
        "transportation", "transportation_name", "place", "water_name", "boundary"]
    private static let allowedFonts: Set<String> = ["Noto Sans Regular", "Noto Sans Bold"]

    private func style(_ name: String) throws -> [String: Any] {
        let url = try XCTUnwrap(Bundle.main.url(forResource: name, withExtension: "json"))   // iOS resources are flat in the bundle
        return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
    }

    func testBothStylesAreValidAndUseTheRealSourceAndGlyphs() throws {
        for name in ["trainalarm-dark", "trainalarm-light"] {
            let s = try style(name)
            XCTAssertEqual(s["version"] as? Int, 8, name)
            let sources = try XCTUnwrap(s["sources"] as? [String: Any])
            let vector = try XCTUnwrap(sources["openmaptiles"] as? [String: Any])
            XCTAssertEqual(vector["url"] as? String, "https://tiles.openfreemap.org/planet", name)
            XCTAssertEqual(vector["type"] as? String, "vector", name)
            XCTAssertEqual(s["glyphs"] as? String, "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf", name)
            XCTAssertNil(s["sprite"], name)
        }
    }

    func testEveryLayerUsesARealSourceLayerAndAllowedFonts() throws {
        for name in ["trainalarm-dark", "trainalarm-light"] {
            let layers = try XCTUnwrap(try style(name)["layers"] as? [[String: Any]])
            XCTAssertFalse(layers.isEmpty)
            for layer in layers {
                let id = layer["id"] as? String ?? "?"
                if let source = layer["source-layer"] as? String {
                    XCTAssertTrue(Self.allowedSourceLayers.contains(source), "\(name) \(id): \(source)")
                } else {
                    XCTAssertEqual(layer["type"] as? String, "background", "\(name) \(id) has no source-layer")
                }
                if let layout = layer["layout"] as? [String: Any], let fonts = layout["text-font"] as? [String] {
                    XCTAssertTrue(Set(fonts).isSubset(of: Self.allowedFonts), "\(name) \(id): \(fonts)")
                }
            }
        }
    }

    func testTheStylesUseTheDocumentedGroundAndWaterColours() throws {
        let expect = ["trainalarm-dark": ("#1B2626", "#0F4650"), "trainalarm-light": ("#AFBDB6", "#86A5A6")]
        for (name, colours) in expect {
            let layers = try XCTUnwrap(try style(name)["layers"] as? [[String: Any]])
            let bg = try XCTUnwrap(layers.first { $0["type"] as? String == "background" })
            XCTAssertEqual((bg["paint"] as? [String: Any])?["background-color"] as? String, colours.0, name)
            let water = try XCTUnwrap(layers.first { $0["id"] as? String == "water" })
            XCTAssertEqual((water["paint"] as? [String: Any])?["fill-color"] as? String, colours.1, name)
        }
    }
}
