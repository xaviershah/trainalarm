import XCTest
@testable import TrainAlarm

/// The expectation rows are written from the recorded files (tools/fixtures/planner/), not from the mapper.
/// The Android suite (MotisMapperTest.kt) carries the same table. Row format:
/// "dep-arr|minutes|changes|operators|change rows" with change rows "FROM>TO minutes kind".
final class MotisMapperTests: XCTestCase {
    private struct Expected { let later: String?; let earlier: String?; let rows: [String] }

    private static let expected: [String: Expected] = [
        "motis-plan-direct.json": Expected(later: "LATER|1798013880", earlier: "EARLIER|1798012800", rows: [
            "08:02-08:27|25|0|GWR|", "08:10-08:36|26|0|GWR|", "08:14-08:40|26|0|GWR|", "08:18-08:45|27|0|GWR|"]),
        "motis-plan-direct-next.json": Expected(later: "LATER|1798021140", earlier: "EARLIER|1798013880", rows: [
            "08:25-08:51|26|0|GWR|", "08:30-08:56|26|0|GWR|", "08:36-09:00|24|0|GWR|", "08:42-09:06|24|0|GWR|", "08:58-09:22|24|0|GWR|"]),
        "motis-plan-arrive-by.json": Expected(later: "LATER|1798020060", earlier: "EARLIER|1798019040", rows: [
            "09:17-09:43|26|0|GWR|", "09:20-09:45|25|0|GWR|", "09:28-09:53|25|0|GWR|", "09:31-09:56|25|0|GWR|", "09:35-09:58|23|0|GWR|"]),
        "motis-plan-bst.json": Expected(later: "LATER|1806300900", earlier: "EARLIER|1806300000", rows: [
            "07:02-07:27|25|0|GWR|", "07:07-07:37|30|0|GWR|", "07:15-07:40|25|0|GWR|"]),
        "motis-plan-changes.json": Expected(later: "LATER|1798018200", earlier: "EARLIER|1798012800", rows: [
            "08:30-12:21|231|2|GWR/Elizabeth line/Greater Anglia|PAD>PAD 5 sameStation;LST>LST 7 sameStation",
            "08:33-15:12|399|1|CrossCountry/EMR|SHF>SHF 22 sameStation",
            "09:00-12:47|227|3|CrossCountry/GWR/Elizabeth line/Greater Anglia|BPW>BPW 7 sameStation;PAD>PAD 5 sameStation;LST>LST 7 sameStation",
            "09:30-13:18|228|2|GWR/Elizabeth line/Greater Anglia|PAD>PAD 4 sameStation;LST>LST 7 sameStation"]),
        "motis-plan-long.json": Expected(later: "LATER|1798024500", earlier: "EARLIER|1798012800", rows: [
            "08:15-23:19|904|2|GWR/LNER/ScotRail|PAD>KGX 33 tube;EDB>EDB 66 sameStation",
            "08:15-22:42|867|3|GWR/LNER/ScotRail|PAD>KGX 33 tube;EDB>EDB 13 sameStation;PTH>PTH 15 sameStation",
            "09:10-23:19|849|4|GWR/CrossCountry/Avanti West Coast/ScotRail|PLY>PLY 18 sameStation;BHM>BHM 12 sameStation;GLC>GLQ 12 walk;PTH>PTH 25 sameStation",
            "11:15-12:07|1492|1|CrossCountry/ScotRail|EDB>EDB 624 sameStation",
            "11:15-08:26|1271|3|CrossCountry/Avanti West Coast/ScotRail|BHM>BHM 12 sameStation;GLC>GLQ 27 walk;ABD>ABD 342 sameStation"]),
        "motis-plan-beyond-horizon.json": Expected(later: "LATER|1815120000", earlier: "EARLIER|1815120000", rows: []),
    ]

    private var directory: StationDirectory!
    override func setUpWithError() throws { directory = try StationDirectory.load() }

    private func fixtureURL(_ name: String) throws -> URL {
        let base = (name as NSString).deletingPathExtension
        return try XCTUnwrap(Bundle(for: Self.self).url(forResource: base, withExtension: "json", subdirectory: "Fixtures"), name)
    }
    private func load(_ name: String) throws -> [String: Any] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: fixtureURL(name))) as? [String: Any])
    }
    private func query(for fixture: String) throws -> PlanQuery {
        let manifest = try load("motis-plan-manifest.json")
        let entry = try XCTUnwrap((manifest["files"] as? [String: [String: String]])?[fixture])
        return PlanQuery(from: try XCTUnwrap(directory.station(crs: entry["from"]!)), to: try XCTUnwrap(directory.station(crs: entry["to"]!)),
                         when: .departAt(Date(timeIntervalSince1970: 0)))
    }
    private func map(_ json: [String: Any], _ query: PlanQuery) throws -> PlanPage { try MotisMapper.page(json, query: query, directory: directory) }

    private func row(_ j: PlannedJourney) -> String {
        let changes = j.legs.compactMap { leg -> String? in
            if case .change(let c) = leg { return "\(c.from)>\(c.to) \(c.minutes) \(c.kind.rawValue)" }
            return nil
        }
        return "\(TimeText.clock(j.departure).plain)-\(TimeText.clock(j.arrival).plain)|\(j.durationMinutes)|\(j.changes)|"
            + "\(j.operators.joined(separator: "/"))|\(changes.joined(separator: ";"))"
    }

    private func mutate(_ json: [String: Any], itinerary: Int, leg: Int, _ edit: (inout [String: Any]) -> Void) -> [String: Any] {
        var root = json
        var itineraries = root["itineraries"] as! [[String: Any]]
        var legs = itineraries[itinerary]["legs"] as! [[String: Any]]
        edit(&legs[leg])
        itineraries[itinerary]["legs"] = legs
        root["itineraries"] = itineraries
        return root
    }

    // MARK: the table

    func testEveryFixtureMapsToTheExpectedJourneys() throws {
        XCTAssertEqual(Set(Self.expected.keys).count, 7)
        for (name, want) in Self.expected {
            let q = try query(for: name)
            let page = try map(try load(name), q)
            XCTAssertEqual(page.journeys.map(row), want.rows, name)
            XCTAssertEqual(page.laterToken?.cursor, want.later, name)
            XCTAssertEqual(page.earlierToken?.cursor, want.earlier, name)
            XCTAssertEqual(page.laterToken?.query, q, name)
            XCTAssertEqual(page.skipped, 0, name)
        }
    }

    func testDirectFixtureUsesTheTrainLegTimesNotTheItineraryTimes() throws {
        let q = try query(for: "motis-plan-direct.json")
        let first = try XCTUnwrap(map(try load("motis-plan-direct.json"), q).journeys.first)
        XCTAssertEqual(TimeText.clock(first.departure).plain, "08:02")     // the itinerary says 08:01 (it includes a 60 s walk)
        XCTAssertEqual(TimeText.clock(first.arrival).plain, "08:27")       // the itinerary says 08:28
        XCTAssertEqual(first.trainLegs[0].tripId, "20261223_07:25_gb-national-rail_W76844_20261214_20270514")
        XCTAssertEqual(first.trainLegs[0].headsign, "London Paddington")
    }

    func testLongFixtureCountsTheTubeAsAChangeRowNotATransfer() throws {
        let q = try query(for: "motis-plan-long.json")
        let first = try XCTUnwrap(map(try load("motis-plan-long.json"), q).journeys.first)
        XCTAssertEqual(first.changes, 2)                                    // the itinerary says transfers: 3
        guard case .change(let tube) = first.legs[1] else { return XCTFail("leg 1 should be a change") }
        XCTAssertEqual([tube.from, tube.to, "\(tube.minutes)", tube.kind.rawValue], ["PAD", "KGX", "33", "tube"])
    }

    func testBritishSummerTimeFixtureShowsLondonTimes() throws {
        let q = try query(for: "motis-plan-bst.json")
        let first = try XCTUnwrap(map(try load("motis-plan-bst.json"), q).journeys.first)
        XCTAssertEqual(first.departure, ISO8601DateFormatter().date(from: "2027-03-29T06:02:00Z"))
        XCTAssertEqual(TimeText.clock(first.departure).plain, "07:02")      // 06:02Z is 07:02 in London on 2027-03-29
    }

    func testALegOnTheNextDayCarriesADateLabel() throws {
        let q = try query(for: "motis-plan-long.json")
        let j = try XCTUnwrap(map(try load("motis-plan-long.json"), q).journeys.dropFirst(3).first)
        XCTAssertNil(TimeText.dateLabel(for: j.trainLegs[0].departure, now: j.departure))
        XCTAssertEqual(TimeText.dateLabel(for: j.trainLegs[1].arrival, now: j.departure), "Thu 24 Dec")
    }

    func testAnEmptyPageStillCarriesItsCursors() throws {
        let q = try query(for: "motis-plan-beyond-horizon.json")
        let page = try map(try load("motis-plan-beyond-horizon.json"), q)
        XCTAssertTrue(page.journeys.isEmpty)
        XCTAssertNotNil(page.laterToken)
    }

    // MARK: skips, rejects and bad input

    func testAnItineraryThatDoesNotStartAtFromIsRejectedAndCounted() throws {
        var q = try query(for: "motis-plan-direct.json")
        q = PlanQuery(from: q.to, to: q.from, when: q.when)                // the fixture runs RDG to PAD, the query says PAD to RDG
        let page = try map(try load("motis-plan-direct.json"), q)
        XCTAssertEqual(page.journeys.count, 0)
        XCTAssertEqual(page.skipped, 4)
    }

    func testAnUnknownModeSkipsTheItineraryAndCountsIt() throws {
        let q = try query(for: "motis-plan-direct.json")
        let json = mutate(try load("motis-plan-direct.json"), itinerary: 1, leg: 1) { $0["mode"] = "FUNICULAR" }
        let page = try map(json, q)
        XCTAssertEqual(page.journeys.count, 3)
        XCTAssertEqual(page.skipped, 1)
    }

    func testARailLegWithNoStopCodeSkipsTheItinerary() throws {
        let q = try query(for: "motis-plan-changes.json")
        let json = mutate(try load("motis-plan-changes.json"), itinerary: 0, leg: 3) {
            var from = $0["from"] as! [String: Any]; from.removeValue(forKey: "stopCode"); $0["from"] = from
        }
        let page = try map(json, q)
        XCTAssertEqual(page.journeys.count, 3)
        XCTAssertEqual(page.skipped, 1)
    }

    func testACrsNotInTheDirectorySkipsTheItinerary() throws {
        let q = try query(for: "motis-plan-changes.json")
        let json = mutate(try load("motis-plan-changes.json"), itinerary: 1, leg: 1) {
            var to = $0["to"] as! [String: Any]; to["stopCode"] = "QQQ"; $0["to"] = to
        }
        XCTAssertEqual(try map(json, q).skipped, 1)
    }

    func testAConnectionThatLeavesBeforeTheArrivalSkipsTheItinerary() throws {
        let q = try query(for: "motis-plan-changes.json")
        let json = mutate(try load("motis-plan-changes.json"), itinerary: 1, leg: 3) {
            $0["scheduledStartTime"] = "2026-12-23T10:00:00Z"              // before the first train's 11:18 arrival
        }
        XCTAssertEqual(try map(json, q).skipped, 1)
    }

    func testAResponseWithNoItinerariesArrayIsMalformed() throws {
        let q = try query(for: "motis-plan-direct.json")
        XCTAssertThrowsError(try map(["direct": []], q)) { XCTAssertEqual($0 as? ProviderError, .malformed("plan response had no itineraries array")) }
    }

    func testFixtureCopiesMatchTheRecordedFiles() throws {
        var root = URL(fileURLWithPath: #filePath)
        for _ in 0..<5 { root.deleteLastPathComponent() }
        let recorded = root.appendingPathComponent("tools/fixtures/planner")
        for name in Self.expected.keys {
            XCTAssertEqual(try Data(contentsOf: fixtureURL(name)), try Data(contentsOf: recorded.appendingPathComponent(name)), name)
        }
        XCTAssertEqual(try Data(contentsOf: fixtureURL("motis-plan-manifest.json")),
                       try Data(contentsOf: recorded.appendingPathComponent("manifest.json")))
    }
}
