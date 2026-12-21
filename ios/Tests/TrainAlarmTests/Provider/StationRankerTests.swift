import XCTest
@testable import TrainAlarm

/// Shared expectations: the Android suite (StationRankerTest.kt) carries the same table.
final class StationRankerTests: XCTestCase {
    private func bundled() throws -> StationDirectory { try StationDirectory.load() }
    private func ids(_ query: String) throws -> [String] { try bundled().search(name: query).map(\.id) }

    private func small(_ names: [String]) throws -> StationDirectory {
        let records = names.enumerated().map { i, name -> String in
            let c = Character(UnicodeScalar(UInt8(65 + i)))
            return "{\"crs\":\"A\(c)\(c)\",\"name\":\"\(name)\",\"lat\":51.5,\"lon\":-0.1}"
        }
        return try StationDirectory.parse(Data("[\(records.joined(separator: ","))]".utf8))
    }

    /// Full result lists (CRS) for the section 5.1 cases, identical on both platforms.
    static let table: [(query: String, ids: [String])] = [
        ("rdg", ["RDG", "ARD"]),
        ("kings cr", ["KGX"]),
        ("st pancras", ["STP", "SPL"]),
        ("highbury & islington", ["HHY", "HII"]),
        ("birm new", ["BHM"]),
        ("readng", ["RDG", "RDW", "RGP"]),
        ("edinb", ["EDB", "EDP", "EGY"]),
        ("pad", ["PAD", "PDG", "PDW"]),
        ("wat", ["WAT", "WBC", "WTG", "WTO", "WTR", "WFN", "WAS", "WFJ", "WFH", "WLO", "ZCW", "MRW"]),
        ("kings x", []),
        ("cross", ["CKY", "COI", "CFL", "CMY", "CRG", "NWX", "HNX", "KBX", "BMC", "WLC", "GER", "NXG"]),
        ("man", ["MAN", "MNE", "MAS", "MFT", "MRB", "MNP", "MNR", "MNG", "MIA", "MCV", "MSW", "MUF"]),
        ("KGX", ["KGX"]),
    ]

    func testTheSharedCaseTable() throws {
        for (query, expected) in Self.table {
            XCTAssertEqual(try ids(query), expected, "query \"\(query)\"")
        }
    }

    func testNamedCasesFromTheSpec() throws {
        XCTAssertEqual(try ids("rdg").first, "RDG")                              // CRS exact match first
        XCTAssertEqual(try ids("kings cr").first, "KGX")                         // every word a prefix of some word
        XCTAssertEqual(try ids("birm new").first, "BHM")
        XCTAssertTrue(try ids("readng").contains("RDG"))                         // one letter missing
        XCTAssertLessThan(try XCTUnwrap(ids("edinb").firstIndex(of: "EDB")), try XCTUnwrap(ids("edinb").firstIndex(of: "EDP")))
        XCTAssertEqual(try ids("pad").first, "PAD")
        XCTAssertTrue(try ids("wat").prefix(3).contains("WAT"))
        let pancras = try ids("st pancras")
        XCTAssertLessThan(try XCTUnwrap(pancras.firstIndex(of: "STP")), try XCTUnwrap(pancras.firstIndex(of: "SPL")))
    }

    func testTwoStationsWithTheSameNameComeOutInCrsOrder() throws {
        XCTAssertEqual(try ids("highbury"), ["HHY", "HII"])
    }

    func testBlankAndPunctuationOnlyQueriesGiveNothing() throws {
        let dir = try bundled()
        for query in ["", "   ", "(", "[-", " & "] { XCTAssertTrue(dir.search(name: query).isEmpty, "query \"\(query)\"") }
    }

    func testNeverMoreThanTwelveResults() throws {
        let dir = try bundled()
        XCTAssertEqual(dir.search(name: "a").count, 12)
        for query in ["a", "e", "st", "north", "london", "wat", "cross", "man"] {
            XCTAssertLessThanOrEqual(dir.search(name: query).count, 12, query)
        }
    }

    func testFuzzyMatchNeedsFourLettersAndOneEdit() throws {
        let dir = try small(["Reading"])
        XCTAssertEqual(dir.search(name: "readng").count, 1)        // one letter missing
        XCTAssertEqual(dir.search(name: "reaxing").count, 1)       // one letter wrong
        XCTAssertEqual(dir.search(name: "rxd").count, 0)           // three letters: no fuzzy
        XCTAssertEqual(dir.search(name: "rexxing").count, 0)       // two edits
    }

    func testShorterNameBreaksATieThenCrs() throws {
        let dir = try small(["Gerrards Cross", "Waltham Cross", "Cross Gates"])
        XCTAssertEqual(dir.search(name: "cross").map(\.name), ["Cross Gates", "Waltham Cross", "Gerrards Cross"])
    }

    func testPunctuationInNamesDoesNotBreakMatching() throws {
        let dir = try bundled()
        XCTAssertTrue(dir.search(name: "harrow & wealdstone").contains { $0.id == "HRW" })
        XCTAssertTrue(dir.search(name: "richmond london").contains { $0.id == "RMD" })
    }

    func testEveryStationNameIsAsciiSoLengthTiesAgreeAcrossPlatforms() throws {
        XCTAssertTrue(try bundled().stations.allSatisfy { $0.name.allSatisfy(\.isASCII) })
    }
}
