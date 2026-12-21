import Foundation

/// Pure ranking for predictive station search (spec section 5.1). The rules and the results are identical on
/// Android (`StationRanker.kt`); both suites carry the same expectation table.
enum StationRanker {
    static let maxResults = 12

    /// Lowercase, every non letter or digit becomes a space, runs of spaces collapse, trim.
    static func normalise(_ text: String) -> String {
        let mapped = text.lowercased().map { $0.isLetter || $0.isNumber ? $0 : " " }
        return String(mapped).split(separator: " ").joined(separator: " ")
    }

    static func rank(_ query: String, in stations: [Station]) -> [Station] {
        let q = normalise(query)
        guard !q.isEmpty else { return [] }
        let words = q.split(separator: " ").map(String.init)
        let letters = q.filter { $0 != " " }.count
        var scored: [(tier: Int, length: Int, station: Station)] = []
        for station in stations {
            if let tier = tierOf(q, words, letters, station) { scored.append((tier, station.name.count, station)) }
        }
        scored.sort { a, b in
            if a.tier != b.tier { return a.tier < b.tier }
            if a.length != b.length { return a.length < b.length }
            return a.station.id < b.station.id
        }
        return scored.prefix(maxResults).map(\.station)
    }

    private static func tierOf(_ q: String, _ words: [String], _ letters: Int, _ station: Station) -> Int? {
        if words.count == 1, q.count == 3, station.id.lowercased() == q { return 0 }
        let name = normalise(station.name)
        if name.hasPrefix(q) { return 1 }
        let nameWords = name.split(separator: " ").map(String.init)
        if words.allSatisfy({ w in nameWords.contains { $0.hasPrefix(w) } }) { return 2 }
        if name.contains(q) { return 3 }
        if letters >= 4,
           words.allSatisfy({ w in nameWords.contains { $0.hasPrefix(w) || (w.count >= 3 && withinOneEdit(w, $0)) } }) { return 4 }
        return nil
    }

    /// Levenshtein distance <= 1 (one insertion, deletion or substitution).
    static func withinOneEdit(_ a: String, _ b: String) -> Bool {
        let x = Array(a), y = Array(b)
        if x == y { return true }
        if abs(x.count - y.count) > 1 { return false }
        var i = 0
        while i < min(x.count, y.count), x[i] == y[i] { i += 1 }
        if x.count == y.count { return x[(i + 1)...] == y[(i + 1)...] }
        if x.count < y.count { return x[i...] == y[(i + 1)...] }
        return x[(i + 1)...] == y[i...]
    }
}
