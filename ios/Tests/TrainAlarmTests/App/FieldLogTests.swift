import XCTest
@testable import TrainAlarm

final class FieldLogTests: XCTestCase {
    private var directory: URL!
    private var file: URL!

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory.appendingPathComponent("fieldlog-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        file = directory.appendingPathComponent("field-log.txt")
    }
    override func tearDownWithError() throws { try? FileManager.default.removeItem(at: directory) }

    private let t0 = ISO8601DateFormatter().date(from: "2026-12-07T14:33:27Z")!
    private func makeLog(max: Int = 500) -> FieldLog { FieldLog(fileURL: file, maxLines: max, now: { self.t0 }) }
    private func fileLines() throws -> [String] {
        try String(contentsOf: file, encoding: .utf8).split(separator: "\n").map(String.init)
    }

    func testAppendsStampedLinesToTheFileImmediately() throws {
        makeLog().log("poll ok id=x stops=3")
        XCTAssertEqual(try fileLines(), ["2026-12-07T14:33:27Z poll ok id=x stops=3"])
    }

    func testRotationKeepsTheNewestLines() throws {
        let log = makeLog(max: 500)
        for i in 1...505 { log.log("line \(i)") }
        let lines = try fileLines()
        XCTAssertEqual(lines.count, 500)
        XCTAssertTrue(lines.first!.hasSuffix("line 6"))
        XCTAssertTrue(lines.last!.hasSuffix("line 505"))
    }

    func testLinesSurviveARestart() throws {
        let first = makeLog(max: 3)
        for i in 1...4 { first.log("line \(i)") }
        let second = makeLog(max: 3)
        second.log("line 5")
        XCTAssertEqual(try fileLines().map { String($0.dropFirst(21)) }, ["line 3", "line 4", "line 5"])
        XCTAssertEqual(second.contents().split(separator: "\n").count, 3)
    }

    func testNeverWritesATokenABearerOrAQueryString() throws {
        let jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4In0.c2lnbmF0dXJl"
        makeLog().log("failed https://data.rtt.io/gb-nr/location?code=KGX&timeFrom=2026 with Bearer \(jwt) and \(jwt)")
        let text = try String(contentsOf: file, encoding: .utf8)
        XCTAssertFalse(text.contains("eyJ"))
        XCTAssertFalse(text.contains("code=KGX"))
        XCTAssertFalse(text.contains("timeFrom"))
        XCTAssertEqual(text.split(separator: "\n").count, 1)
        XCTAssertTrue(text.contains("[token]"))
        XCTAssertTrue(text.contains("[query]"))
    }

    func testBearerRedactionIsCaseInsensitive() {
        XCTAssertEqual(FieldLogFormat.sanitize("auth bearer abc and BEARER def"), "auth Bearer [token] and Bearer [token]")
    }

    func testLoggingToAMissingDirectoryDoesNotCrashAndKeepsTheLineInMemory() {
        let missing = directory.appendingPathComponent("nope/deeper/field-log.txt")
        let log = FieldLog(fileURL: missing, maxLines: 500, now: { self.t0 })
        log.log("still here")
        XCTAssertTrue(log.contents().contains("still here"))
    }

    func testLoggingStillWorksAfterClear() throws {
        let log = makeLog()
        log.log("one"); log.clear(); log.log("two")
        XCTAssertEqual(try fileLines(), ["2026-12-07T14:33:27Z two"])
    }

    func testNonFiniteNumbersDoNotCrashTheFormat() {
        XCTAssertEqual(FieldLogFormat.event(.etaEstimated(eta: t0, source: .gpsPace, staleness: .nan, rescheduled: true)),
                       "event etaEstimated eta=2026-12-07T14:33:27Z source=gpsPace staleness=0s rescheduled=true")
    }

    func testANewlineInsideALineDoesNotSplitIt() throws {
        makeLog().log("a\nb\r\nc")
        XCTAssertEqual(try fileLines().count, 1)
    }

    func testClearEmptiesTheFile() throws {
        let log = makeLog(); log.log("x"); log.clear()
        XCTAssertEqual(log.contents(), "")
        XCTAssertEqual(try String(contentsOf: file, encoding: .utf8), "")
    }

    func testHttpLineHasStatusAndRemainingCountsAndNothingElse() {
        let info = RttResponseInfo(path: "/gb-nr/service", status: 200, headers: [
            "x-ratelimit-remaining-minute": "7", "x-ratelimit-remaining-hour": "97", "x-ratelimit-remaining-day": "997",
            "x-ratelimit-remaining-week": "9997", "set-cookie": "secret", "authorization": "Bearer nope"])
        XCTAssertEqual(FieldLogFormat.http(info),
                       "http path=/gb-nr/service status=200 rl-min=7 rl-hour=97 rl-day=997 rl-week=9997 retry-after=-")
    }

    func testEventLinesCoverEveryTrackerEvent() {
        let a = t0, b = t0.addingTimeInterval(60)
        XCTAssertEqual(FieldLogFormat.event(.etaChanged(oldEta: nil, newEta: a, fireAt: b)),
                       "event etaChanged old=- new=2026-12-07T14:33:27Z fireAt=2026-12-07T14:34:27Z")
        XCTAssertEqual(FieldLogFormat.event(.feedLost(lastGoodAt: a, kind: .http(429))),
                       "event feedLost lastGood=2026-12-07T14:33:27Z kind=http(429)")
        XCTAssertEqual(FieldLogFormat.event(.etaEstimated(eta: a, source: .gpsPace, staleness: 90, rescheduled: true)),
                       "event etaEstimated eta=2026-12-07T14:33:27Z source=gpsPace staleness=90s rescheduled=true")
        XCTAssertEqual(FieldLogFormat.event(.feedRecovered(outage: 120, freshEta: a, deltaFromFallback: -30)),
                       "event feedRecovered outage=120s freshEta=2026-12-07T14:33:27Z delta=-30s")
        XCTAssertEqual(FieldLogFormat.event(.arrived(at: a)), "event arrived at=2026-12-07T14:33:27Z")
        XCTAssertEqual(FieldLogFormat.event(.destinationLost(at: a)), "event destinationLost at=2026-12-07T14:33:27Z")
        XCTAssertEqual(FieldLogFormat.event(.serviceCancelled(at: a)), "event serviceCancelled at=2026-12-07T14:33:27Z")
        XCTAssertEqual(FieldLogFormat.event(.destinationRestored(newEta: nil)), "event destinationRestored newEta=-")
        XCTAssertEqual(FieldLogFormat.event(.alarmSchedulingFailed(fireAt: b, message: "denied")),
                       "event alarmSchedulingFailed fireAt=2026-12-07T14:34:27Z message=denied")
    }

    func testFixLineShowsAccuracyAgeAndUsability() {
        let fix = LocationFix(latitude: 51.5, longitude: -0.1, timestamp: t0.addingTimeInterval(-3), accuracy: 12)
        XCTAssertEqual(FieldLogFormat.fix(fix, now: t0, maxAccuracy: 200, maxAge: 135), "fix accuracy=12m age=3s usable=true")
        let poor = LocationFix(latitude: 51.5, longitude: -0.1, timestamp: t0.addingTimeInterval(-300), accuracy: 500)
        XCTAssertEqual(FieldLogFormat.fix(poor, now: t0, maxAccuracy: 200, maxAge: 135), "fix accuracy=500m age=300s usable=false")
        XCTAssertEqual(FieldLogFormat.fix(nil, now: t0, maxAccuracy: 200, maxAge: 135), "fix none")
    }

    func testFixLineShowsInvalidForANonFiniteAccuracy() {
        let invalid = LocationFix(latitude: 51.5, longitude: -0.1, timestamp: t0.addingTimeInterval(-3), accuracy: .infinity)
        XCTAssertEqual(FieldLogFormat.fix(invalid, now: t0, maxAccuracy: 200, maxAge: 135), "fix accuracy=invalid age=3s usable=false")
        let nan = LocationFix(latitude: 51.5, longitude: -0.1, timestamp: t0.addingTimeInterval(-3), accuracy: .nan)
        XCTAssertEqual(FieldLogFormat.fix(nan, now: t0, maxAccuracy: 200, maxAge: 135), "fix accuracy=invalid age=3s usable=false")
    }

    func testDelayIsWholeMinutesOrDashWhenUnknown() {
        XCTAssertEqual(FieldLogFormat.delay(eta: t0.addingTimeInterval(420), scheduled: t0), "7m")
        XCTAssertEqual(FieldLogFormat.delay(eta: t0.addingTimeInterval(-60), scheduled: t0), "-1m")
        XCTAssertEqual(FieldLogFormat.delay(eta: nil, scheduled: t0), "-")
        XCTAssertEqual(FieldLogFormat.delay(eta: t0, scheduled: nil), "-")
    }

    func testProviderErrorNames() {
        XCTAssertEqual(FieldLogFormat.providerError(ProviderError.http(400)), "http(400)")
        XCTAssertEqual(FieldLogFormat.providerError(ProviderError.network("x")), "network")
        XCTAssertEqual(FieldLogFormat.providerError(ProviderError.rateLimited(retryAfter: 30)), "http(429)")
        XCTAssertEqual(FieldLogFormat.providerError(ProviderError.malformed("x")), "malformed")
        XCTAssertEqual(FieldLogFormat.providerError(URLError(.badURL)), "other")
    }
}
