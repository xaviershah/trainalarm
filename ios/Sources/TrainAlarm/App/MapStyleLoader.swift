import Foundation

enum MapStyleError: Error { case missing(String), malformed }

/// Finds the bundled map style for the theme. In debug builds, `-map-tiles off` serves a copy without the vector
/// tile source (screenshots are then deterministic) and `-map-tiles broken` one whose tiles can never load.
enum MapStyleLoader {
    static func styleURL(dark: Bool, arguments: [String]) throws -> URL {
        let name = dark ? "trainalarm-dark" : "trainalarm-light"
        guard let url = Bundle.main.url(forResource: name, withExtension: "json") else { throw MapStyleError.missing(name) }
        #if DEBUG
        if let i = arguments.firstIndex(of: "-map-tiles"), arguments.indices.contains(i + 1) {
            switch arguments[i + 1] {
            case "off": return try modified(url, name: "\(name)-off") { style in
                var sources = style["sources"] as? [String: Any] ?? [:]
                sources["openmaptiles"] = nil
                style["sources"] = sources
                style["layers"] = (style["layers"] as? [[String: Any]] ?? []).filter { $0["source"] as? String != "openmaptiles" && $0["source-layer"] == nil }
            }
            case "broken": return try modified(url, name: "\(name)-broken") { style in
                var sources = style["sources"] as? [String: Any] ?? [:]
                if var vector = sources["openmaptiles"] as? [String: Any] {
                    vector["url"] = "https://tiles.invalid/planet"
                    sources["openmaptiles"] = vector
                }
                style["sources"] = sources
            }
            default: break
            }
        }
        #endif
        return url
    }

    #if DEBUG
    private static func modified(_ url: URL, name: String, _ change: (inout [String: Any]) -> Void) throws -> URL {
        guard var style = try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any] else { throw MapStyleError.malformed }
        change(&style)
        let out = FileManager.default.temporaryDirectory.appendingPathComponent("\(name).json")
        try JSONSerialization.data(withJSONObject: style).write(to: out, options: .atomic)
        return out
    }
    #endif
}
