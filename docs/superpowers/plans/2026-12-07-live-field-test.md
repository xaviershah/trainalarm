# Live Data and Location Field Test Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the real iOS app track a real train on live RTT data and real GPS in the foreground, fix what the live data breaks, and leave a field log as evidence.

**Architecture:** Fix the three known live breakages first (token exchange, service identity, offset-less times) behind the existing `TrainDataProvider` boundary, on both platforms. Then add a debug-only append-through field log fed through small sinks, then the field checklist and docs.

**Tech Stack:** Swift/SwiftUI/XCTest (iOS 26, XcodeGen); Kotlin/Compose/JUnit4 (Android); Python 3 stdlib for the fixture trim script.

**Spec:** `docs/superpowers/specs/2026-12-07-live-field-test-design.md` (read it first; section numbers below refer to it).

## Plain-English summary

| # | Task | Files touched (per platform) | What it proves |
|---|------|------------------------------|----------------|
| 1 | Transport exposes response headers; scripted test transport | `RttProvider`, `HttpTransport` (Android), provider tests | A test can see `X-RateLimit-*` headers and script exchange → data → 401 → retry |
| 2 | Real-shape fixtures and the stop-and-report gate | 3 fixtures (shared), mapper tests | The real mapper really returns nil on live times (spec U2/U3), or we stop |
| 3 | Offset-less times read as Europe/London | `RttMapper`, mapper tests, shared time table | One table of inputs gives identical UTC on both platforms, incl. both clock-change hours |
| 4 | Service identity prefix | `RttProvider`, provider tests | `serviceDetails("gb-nr:G77010:…")` calls with `G77010:…` |
| 5 | `AccessTokenSource`: exchange, cache, refresh | new `AccessTokenSource` file, stub `delay`, tests | Exchange, cache, 60 s refresh, 19 min cap, shared in-flight exchange, cancel-safe, typed errors |
| 6 | Wire `RttProvider` to the token source; composition roots | `RttProvider`, `AppEnvironment`, provider tests | Exchange → data call, exactly one 401 retry, 429 not retried, headers reach the observer |
| 7 | Field log core: line formats, redaction, rotating file | `FieldLog`, `FieldLogFormat` (new), tests | Lines per event, no token / query / position ever, rotation at 500, survives a restart |
| 8 | Wire the log in | decorators (provider, fixes, alarms), `SessionModel` hook, `RttProvider` note, composition roots | Every poll, fix, alarm call and tracker event is logged; `tz-suspect` fires on a shifted board; none in release |
| 9 | Debug share, exchange events, live 401 switch | `DevAlarmView` / `DevAlarmScreen`, `FirstTokenInvalidSource`, Android debug manifest | The log can be shared from a phone; a real 401 can be forced and recovered |
| 10 | Field checklist and live end-to-end test | `docs/field-test.md`, one test per platform | Live fixture → mapper → monitor gives the 14:39 ETA and a 14:29 alarm |
| 11 | Docs and final verification | README, `docs/spec.md`, `.ai/` | Docs match reality; full suites green on both platforms; no token in the diff |

## Global Constraints

- iOS deployment target 26.0; Android minSdk 29, target/compileSdk 35. No third-party dependencies are added on either platform.
- Build every feature on both platforms in the matching layer (`Providers/`, `Tracking/`, `App/` on iOS; `provider/`, `tracking/`, package root on Android). Android is compiled and unit-tested only; say it is unseen in every report.
- Do not invent RTT response shapes. Every parser change is checked against the real files in the session scratchpad `live/` (sanitised copies become fixtures in Task 2) and `downloads/RTT.GH.API-spec`. The legacy `api.rtt.io` is never used.
- The RTT token is debug-build-only and for the developer's own devices (`ios/Config/Secrets.xcconfig`, `android/local.properties`, both gitignored). Never print, log, commit or paste a token. Never read `Secrets.xcconfig` or `local.properties`. **Never call `data.rtt.io` from a task**: the live capture is already done and the rate limit is 10/min, 100/hour.
- Fixtures are the same bytes on both platforms (`ios/Tests/TrainAlarmTests/Fixtures/` and `android/app/src/test/resources/fixtures/`).
- Run one platform build at a time. Stop Gradle (`./gradlew --stop`) and the simulator (`xcrun simctl shutdown all`) when idle. Delete stray `ios/TrainAlarm 2.xcodeproj` and ` 2.` duplicate files under `android/app/build` (iCloud). In this worktree Android needs `ANDROID_HOME=$HOME/Library/Android/sdk` and `--offline`; use `:app:testDebugUnitTest --tests …`, not the aggregate `test` task.
- Commit messages: `<Type>: <Short description>` with the trailer `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`. Before every commit run `git diff --cached` and scan for anything token-like (`eyJ…`).
- Use Sonnet for implementer and reviewer subagents, including the final whole-branch reviewer. Never Opus without asking the user. If a task looks like it needs Opus, stop and ask.
- When `superpowers:subagent-driven-development` finishes and invokes `superpowers:finishing-a-development-branch`, let it run its verification steps but **do not present the following options menu**:
  ```
  1. Merge back to <base-branch> locally
  2. Push and create a Pull Request
  3. Keep the branch as-is (I'll handle it later)
  ```
  Instead, proceed to Step 12 of `gl-starting-a-feature`. Step 12 runs in full, then Step 13 handles the finishing sequence (delete spec+plan → squash implementation commits → push → exit worktree → open the PR).
- Do not push during implementation. Every task commits locally only, and every platform is verified locally (build and tests). The first push of implementation work happens in Step 13, after the squash, so CI runs once on the final commits. If a platform genuinely cannot be verified locally, stop and tell the user rather than pushing the PR branch to find out.
- Test counts at `main` (ebfba5c): iOS 294 `func test…`, Android 295 `@Test`. Each task's report states the new totals.

## Review Focus

Failure modes the spec implies that are most likely to bite; each has its test in the owning task.

1. A local time inside the October repeated hour (`2026-10-25T01:30:00`) must be 00:30Z on **both** platforms (Task 3).
2. Two callers find the access token expired at the same moment: exactly one exchange runs, and cancelling one caller does not cancel it for the other (Task 5; a second 401 after a retry is Task 6).
3. The refresh token is rejected (exchange returns 401): a typed `http(401)`, no retry loop (Task 5).
4. The field log never contains a token or a URL query string; rotation keeps the newest lines (Task 7).
5. A live board row whose `origin`/`destination` has no `shortCodes`: the station id is the description and nothing crashes (Tasks 2 and 3).

---

### Task 1: Transport exposes response headers; scripted test transport

**Files:**
- Modify: `ios/Sources/TrainAlarm/Providers/RttProvider.swift` (`getJSON`, `init`)
- Modify: `ios/Tests/TrainAlarmTests/Provider/RttProviderTests.swift` (`StubURLProtocol`, new tests)
- Modify: `android/app/src/main/java/com/trainalarm/app/provider/HttpTransport.kt`
- Modify: `android/app/src/main/java/com/trainalarm/app/provider/RttProvider.kt` (`getJson`, constructor)
- Create: `android/app/src/test/java/com/trainalarm/app/provider/ScriptedTransport.kt`
- Modify: `android/app/src/test/java/com/trainalarm/app/provider/RttProviderTest.kt`, `HttpUrlConnectionTransportTest.kt`

**Interfaces:**
- Produces (both): `RttResponseInfo(path: String, status: Int, headers: [String: String])` with header names lowercased; `RttProvider` takes an optional `onResponse` closure called once per HTTP response (any status). Android: `HttpResult(status, body, headers = emptyMap())`. Test helpers: iOS `StubURLProtocol.script` (queue) and `StubURLProtocol.requests` (all requests); Android `ScriptedTransport(replies)` with `requests`.
- Consumes: nothing.

- [ ] **Step 1: Write the failing iOS tests** — append to `RttProviderTests` (before the final `}`):

```swift
    func testResponseHeadersReachTheObserverLowercased() async throws {
        StubURLProtocol.script = [.response(status: 200, body: try fixtureData("gb-nr-service"),
                                            headers: ["X-RateLimit-Remaining-Hour": "97", "Retry-After": "12"])]
        var seen: [RttResponseInfo] = []
        let provider = makeProvider(onResponse: { seen.append($0) })
        _ = try await provider.serviceDetails(serviceId: "x", date: Date())
        XCTAssertEqual(seen.count, 1)
        XCTAssertEqual(seen[0].path, "/gb-nr/service")
        XCTAssertEqual(seen[0].status, 200)
        XCTAssertEqual(seen[0].headers["x-ratelimit-remaining-hour"], "97")
        XCTAssertEqual(seen[0].headers["retry-after"], "12")
    }

    func testObserverAlsoSeesErrorResponses() async {
        StubURLProtocol.script = [.response(status: 429, body: Data(), headers: ["Retry-After": "30"])]
        var seen: [RttResponseInfo] = []
        let provider = makeProvider(onResponse: { seen.append($0) })
        _ = await thrownError { _ = try await provider.serviceDetails(serviceId: "x", date: Date()) }
        XCTAssertEqual(seen.map(\.status), [429])
        XCTAssertEqual(seen.first?.headers["retry-after"], "30")
    }

    func testScriptPlaysRepliesInOrderAndRecordsEveryRequest() async throws {
        StubURLProtocol.script = [.response(status: 204, body: Data()), .response(status: 204, body: Data())]
        let provider = makeProvider()
        _ = try await provider.departureBoard(station: waterloo, from: Date())
        _ = try await provider.departureBoard(station: waterloo, from: Date(), callingAt: edinburgh)
        XCTAssertEqual(StubURLProtocol.requests.count, 2)
        XCTAssertTrue(StubURLProtocol.script.isEmpty)
    }
```

- [ ] **Step 2: Run to verify they fail** (compile errors: `script`, `requests`, `onResponse`, `RttResponseInfo` do not exist). Pick an installed iPhone simulator name with `xcrun simctl list devices available iPhone`, then:
`cd ios && xcodegen generate && xcodebuild test -scheme TrainAlarm -destination "platform=iOS Simulator,name=<iPhone>" -only-testing:TrainAlarmTests/RttProviderTests 2>&1 | tail -20`
Expected: build FAILS on the missing symbols.

- [ ] **Step 3: Implement iOS.** In `RttProvider.swift` add above the class:

```swift
/// What the provider saw on one HTTP response. Header names are lowercased. Used by tests and, later, the field log.
struct RttResponseInfo: Equatable {
    let path: String
    let status: Int
    let headers: [String: String]
}
```

Change the initialiser and add the stored property:

```swift
    private let onResponse: ((RttResponseInfo) -> Void)?

    init(accessToken: String, session: URLSession = .shared, onResponse: ((RttResponseInfo) -> Void)? = nil) {
        self.accessToken = accessToken
        self.session = session
        self.onResponse = onResponse
    }
```

In `getJSON`, directly after the `guard let http = response as? HTTPURLResponse` block and before `if http.statusCode == 204`, insert:

```swift
        var headers: [String: String] = [:]
        for (key, value) in http.allHeaderFields { headers["\(key)".lowercased()] = "\(value)" }
        onResponse?(RttResponseInfo(path: path, status: http.statusCode, headers: headers))
```

In the test file replace the `Reply` enum case and `startLoading` so they support headers and a queue:

```swift
    enum Reply {
        case response(status: Int, body: Data, headers: [String: String] = [:])
        case nonHTTP
        case fail(URLError.Code)
    }
    static var reply: Reply = .response(status: 200, body: Data())
    /// When not empty, each request takes the first entry; otherwise `reply` is used.
    static var script: [Reply] = []
    static var requests: [URLRequest] = []
    static var lastRequest: URLRequest?
```

and in `startLoading`:

```swift
        Self.lastRequest = request
        Self.requests.append(request)
        let next = Self.script.isEmpty ? Self.reply : Self.script.removeFirst()
        switch next {
        case let .response(status, body, headers):
            let http = HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: headers)!
```

(keep the rest of the case body and the other cases unchanged, replacing `Self.reply` by `next`). Update `makeProvider` to `private func makeProvider(onResponse: ((RttResponseInfo) -> Void)? = nil) -> RttProvider` passing `onResponse:`. Add `override func setUp() { StubURLProtocol.script = []; StubURLProtocol.requests = [] }` to `RttProviderTests` (call `super.setUp()`).

- [ ] **Step 4: Run the iOS provider tests.** Same command. Expected: PASS, including the 3 new tests and every existing `RttProviderTests` test.

- [ ] **Step 5: Write the failing Android tests.** Create `ScriptedTransport.kt`:

```kotlin
package com.trainalarm.app.provider

import java.io.IOException

/** Plays scripted replies in order and records every request. A reply may be a result or an IOException. */
internal class ScriptedTransport(vararg replies: Any) : HttpTransport {
    private val queue = ArrayDeque(replies.toList())
    val requests = mutableListOf<Pair<String, Map<String, String>>>()

    /** Fails the test if scripted replies were left unused (the iOS tests assert the same on `script`). */
    fun assertDrained() = check(queue.isEmpty()) { "unused scripted replies: ${queue.size}" }

    override suspend fun get(url: String, headers: Map<String, String>): HttpResult {
        requests.add(url to headers)
        check(queue.isNotEmpty()) { "ScriptedTransport ran out of replies for $url" }
        return when (val next = queue.removeFirst()) {
            is HttpResult -> next
            is IOException -> throw next
            else -> error("script entries must be HttpResult or IOException")
        }
    }
}
```

Append to `RttProviderTest`:

```kotlin
    @Test
    fun responseHeaders_reachTheObserverLowercased() = runBlocking<Unit> {
        val seen = mutableListOf<RttResponseInfo>()
        val transport = ScriptedTransport(
            HttpResult(200, fixture("gb-nr-service.json"), mapOf("x-ratelimit-remaining-hour" to "97", "retry-after" to "12"))
        )
        RttProvider("token", transport, onResponse = { seen.add(it) }).serviceDetails("x", LocalDate.of(2026, 9, 13))
        assertEquals(1, seen.size)
        assertEquals("/gb-nr/service", seen[0].path)
        assertEquals(200, seen[0].status)
        assertEquals("97", seen[0].headers["x-ratelimit-remaining-hour"])
    }

    @Test
    fun observer_alsoSeesErrorResponses() {
        val seen = mutableListOf<RttResponseInfo>()
        val transport = ScriptedTransport(HttpResult(429, "", mapOf("retry-after" to "30")))
        thrown { RttProvider("token", transport, onResponse = { seen.add(it) }).serviceDetails("x", LocalDate.of(2026, 9, 13)) }
        assertEquals(listOf(429), seen.map { it.status })
        assertEquals("30", seen.first().headers["retry-after"])
    }

    @Test
    fun scriptedTransport_playsRepliesInOrderAndRecordsRequests() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(204, ""), HttpResult(204, ""))
        val p = RttProvider("token", transport)
        p.departureBoard(waterloo, Instant.parse("2026-12-07T14:00:00Z"))
        p.departureBoard(waterloo, Instant.parse("2026-12-07T14:00:00Z"))
        assertEquals(2, transport.requests.size)
        transport.assertDrained()
    }
```

Append to `HttpUrlConnectionTransportTest`:

```kotlin
    @Test
    fun lowercasedHeaders_dropsTheStatusLineKeyAndLowercasesNames() {
        val fields = mapOf<String?, List<String>>(
            null to listOf("HTTP/1.1 200 OK"),
            "X-RateLimit-Remaining-Hour" to listOf("97", "98"),
            "Empty" to emptyList()
        )
        assertEquals(mapOf("x-ratelimit-remaining-hour" to "97"), HttpUrlConnectionTransport.lowercasedHeaders(fields))
    }
```

- [ ] **Step 6: Run to verify failure:**
`cd android && ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew :app:testDebugUnitTest --tests '*RttProviderTest' --tests '*HttpUrlConnectionTransportTest' --offline`
Expected: compile FAILS (`RttResponseInfo`, `onResponse`, `lowercasedHeaders`, 3-argument `HttpResult`).

- [ ] **Step 7: Implement Android.** `HttpTransport.kt`: change the data class to `data class HttpResult(val status: Int, val body: String, val headers: Map<String, String> = emptyMap())`; in `get` build the result with `HttpResult(status, body, lowercasedHeaders(connection.headerFields))` (read `body` into a val first); add to the companion:

```kotlin
        /** Lowercased names, first value only; the null key is the HTTP status line and is dropped. */
        internal fun lowercasedHeaders(fields: Map<String?, List<String>>): Map<String, String> =
            fields.entries
                .mapNotNull { (name, values) -> if (name == null || values.isEmpty()) null else name.lowercase() to values.first() }
                .toMap()
```

`RttProvider.kt`: add above the class `data class RttResponseInfo(val path: String, val status: Int, val headers: Map<String, String>)`; add constructor parameter `private val onResponse: ((RttResponseInfo) -> Unit)? = null` after `transport`; in `getJson`, directly after the `try { transport.get(...) } catch` block add `onResponse?.invoke(RttResponseInfo(path, result.status, result.headers))`.

- [ ] **Step 8: Run the Android tests again** (Step 6 command). Expected: PASS. Then run all existing provider tests: `… --tests 'com.trainalarm.app.provider.*' --offline`. Expected: PASS.

- [ ] **Step 9: Commit.**

```bash
git add ios/Sources/TrainAlarm/Providers/RttProvider.swift ios/Tests/TrainAlarmTests/Provider/RttProviderTests.swift android/app/src/main android/app/src/test
git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"   # must print 0
git commit -m "Feature: Expose response headers and script the test transport" -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 2: Real-shape fixtures and the stop-and-report gate

**Files:**
- Create (both platforms, identical bytes): `gb-nr-live-board.json`, `gb-nr-live-service.json`, `gb-nr-live-token.json` in `ios/Tests/TrainAlarmTests/Fixtures/` and `android/app/src/test/resources/fixtures/`
- Create: `tools/fixtures/trim_live.py` (build-time helper, stdlib only)
- Modify: `ios/Tests/TrainAlarmTests/Provider/RttMapperTests.swift`, `android/app/src/test/java/com/trainalarm/app/provider/RttMapperTest.kt`

**Interfaces:**
- Produces: the three live fixtures; mapper tests `testLiveBoardMapsToRealDates` / `liveBoard_mapsToRealDates` etc., which Tasks 3, 5 and 8 depend on.
- Consumes: the saved live responses at `/private/tmp/claude-501/-Users-Xavier-Desktop-personal-projects-TrainAlarm/2b858aec-d874-4c9d-9c26-97db14bd2095/scratchpad/live/{board,service}.json` (read-only; never call the network).

- [ ] **Step 1: Write the trim script** `tools/fixtures/trim_live.py`. It deletes whole services and stops only; it edits no value:

```python
"""Trim saved live RTT responses to a small fixture by DELETION ONLY (no value is edited).
Usage: python3 -I tools/fixtures/trim_live.py <board.json> <service.json> <out_dir>"""
import json, sys, os

board_path, service_path, out_dir = sys.argv[1:4]
board = json.load(open(board_path))
board["services"] = board["services"][::3]         # every third service (8 of 24), untouched: keeps the spread of times
service = json.load(open(service_path))
# keep the first stop, the middle stop and the last stop of the full service, untouched
locs = service["service"]["locations"]
service["service"]["locations"] = [locs[0], locs[len(locs) // 2], locs[-1]]
os.makedirs(out_dir, exist_ok=True)
for name, doc in (("gb-nr-live-board.json", board), ("gb-nr-live-service.json", service)):
    with open(os.path.join(out_dir, name), "w") as f:
        json.dump(doc, f, indent=2, ensure_ascii=False)
        f.write("\n")
```

- [ ] **Step 2: Generate and copy the fixtures.**
`python3 -I tools/fixtures/trim_live.py <scratchpad>/live/board.json <scratchpad>/live/service.json ios/Tests/TrainAlarmTests/Fixtures`
then `cp ios/Tests/TrainAlarmTests/Fixtures/gb-nr-live-*.json android/app/src/test/resources/fixtures/`. Write the exchange fixture by hand, once, to both folders (the real response shape observed 2026-12-07; the token value is a placeholder, never a real token). This is a deliberate deviation from spec §4.4, which says to re-capture it: a re-capture would spend a rate-limited request and the shape is already known from the live call:

```json
{
  "token": "PLACEHOLDER-ACCESS-TOKEN",
  "entitlements": [],
  "validUntil": "2026-12-07T14:53:27+00:00"
}
```

Check `cmp` reports identical bytes for all three pairs, and `grep -c "eyJ"` prints 0 for each file.

- [ ] **Step 3: Write the failing mapper tests.** iOS, in `RttMapperTests`, using that file's existing `loadFixture(_ name:)` (name without extension):

```swift
    func testLiveBoardMapsToRealDates() throws {
        let json = try loadFixture("gb-nr-live-board")
        let kgx = Station(id: "KGX", name: "London Kings Cross", latitude: 0, longitude: 0)
        let services = (json["services"] as! [[String: Any]]).map { try! RttMapper.serviceSummary($0, atStation: kgx) }
        XCTAssertEqual(services.count, 8)
        for service in services {
            let stop = service.journey.stops[0]
            XCTAssertTrue(stop.scheduledArrival != nil || stop.scheduledDeparture != nil, "no scheduled time for \(service.id)")
        }
    }

    func testLiveBoardOriginAndDestinationHaveNoCrsSoIdIsTheDescription() throws {
        let json = try loadFixture("gb-nr-live-board")
        let first = (json["services"] as! [[String: Any]])[0]
        let kgx = Station(id: "KGX", name: "London Kings Cross", latitude: 0, longitude: 0)
        let service = try RttMapper.serviceSummary(first, atStation: kgx)
        XCTAssertEqual(service.journey.destination.id, service.journey.destination.name)   // V7: no shortCodes on live board rows
        XCTAssertTrue(service.id.hasPrefix("gb-nr:"))
    }

    func testLiveServiceMapsStopsWithCrsCodesAndRealDates() throws {
        let json = try loadFixture("gb-nr-live-service")
        let service = try RttMapper.fullService(json["service"] as! [String: Any])
        XCTAssertEqual(service.journey.stops.count, 3)
        XCTAssertEqual(service.journey.stops.last?.station.id, "KGX")
        XCTAssertNotNil(service.journey.stops.first?.scheduledDeparture)
        XCTAssertNotNil(service.journey.stops.last?.scheduledArrival)
    }
```

Android equivalents in `RttMapperTest`, using that file's existing `loadFixture(name)` (name **with** `.json`, e.g. `loadFixture("gb-nr-live-board.json")`, returns a `JSONObject`) and the same three assertions with `assertNotNull`, `assertEquals`, `assertTrue`. Android's `serviceSummary` and `fullService` take `JSONObject`s: iterate `json.getJSONArray("services")` for the board and pass `json.getJSONObject("service")` to `fullService`.

- [ ] **Step 4: Run and read the result. THIS IS THE GATE (spec U2/U3).** Run the iOS and Android mapper tests for the three new tests (iOS: `-only-testing:TrainAlarmTests/RttMapperTests`; Android: `--tests '*RttMapperTest'`). Expected: `testLiveBoardMapsToRealDates` and `testLiveServiceMapsStopsWithCrsCodesAndRealDates` FAIL because every live time maps to nil (offset-less strings); the `…NoCrs…` test PASSES. **If a test fails for any other reason, or the offset-less times parse, STOP and report to the controller; do not continue to Task 3.** Record the exact failure text in your report.

- [ ] **Step 5: Do not commit and do not weaken the failing tests.** Leave the fixtures, script and tests in the working tree and send the gate report (Step 4) to the controller. Task 2 has no commit of its own: Task 3 turns the two failing tests green, and Tasks 2 and 3 are committed together at the end of Task 3 as `Feature: Parse live RTT times and add real-shape fixtures`.

---

### Task 3: Offset-less times read as Europe/London

**Files:**
- Create (both platforms, identical bytes): `rtt-local-times.json` in `ios/Tests/TrainAlarmTests/Fixtures/` and `android/app/src/test/resources/fixtures/`
- Modify: `ios/Sources/TrainAlarm/Providers/RttProvider.swift` (`RttMapper.parseTime`)
- Modify: `android/app/src/main/java/com/trainalarm/app/provider/RttProvider.kt` (`RttMapper.parseTime`)
- Create: `tools/fixtures/make_local_variants.py`; and, identical on both platforms, `gb-nr-service-cancelled-local.json` and `gb-nr-service-destination-dropped-local.json` (offset-less copies of two existing synthetic fixtures, spec §4.4)
- Modify: `RttMapperTests.swift`, `RttMapperTest.kt`, `ios/Tests/TrainAlarmTests/Tracking/JourneyMonitorTests.swift`, `android/app/src/test/java/com/trainalarm/app/tracking/JourneyMonitorTest.kt`

**Interfaces:**
- Consumes: Task 2's three live fixtures and its two failing tests.
- Produces: `RttMapper.parseTime(_:)` / `RttMapper.parseTime(iso)` made **internal** (was private) so the shared table can test it directly. Rules: `Z` or an offset as before; no offset means local time in `Europe/London`; a time in the skipped spring hour shifts forward by the gap; a time in the repeated autumn hour is the **first** occurrence; an offset-less time is accepted **only as whole seconds** (`yyyy-MM-dd'T'HH:mm:ss`), so a fraction or a missing seconds field is nil on both platforms (times with `Z` or an offset keep accepting fractions); anything else is nil.

- [ ] **Step 1: Create the shared table** `rtt-local-times.json` (same bytes in both folders):

```json
{
  "cases": [
    { "input": "2026-12-07T14:32:00", "utc": "2026-12-07T14:32:00Z" },
    { "input": "2026-07-01T14:32:00", "utc": "2026-07-01T13:32:00Z" },
    { "input": "2027-03-28T00:59:00", "utc": "2027-03-28T00:59:00Z" },
    { "input": "2027-03-28T01:30:00", "utc": "2027-03-28T01:30:00Z" },
    { "input": "2027-03-28T02:30:00", "utc": "2027-03-28T01:30:00Z" },
    { "input": "2026-10-25T00:30:00", "utc": "2026-10-24T23:30:00Z" },
    { "input": "2026-10-25T01:30:00", "utc": "2026-10-25T00:30:00Z" },
    { "input": "2026-10-25T02:30:00", "utc": "2026-10-25T02:30:00Z" },
    { "input": "2026-12-07T23:59:00", "utc": "2026-12-07T23:59:00Z" },
    { "input": "2026-12-08T00:05:00", "utc": "2026-12-08T00:05:00Z" },
    { "input": "2026-09-13T11:00:00Z", "utc": "2026-09-13T11:00:00Z" },
    { "input": "2026-07-01T14:32:00+01:00", "utc": "2026-07-01T13:32:00Z" },
    { "input": "not a time", "utc": null },
    { "input": "2026-12-07", "utc": null },
    { "input": "2026-12-07T14:32:00.500", "utc": null },
    { "input": "2026-12-07T14:32", "utc": null }
  ]
}
```

(Rows 15-16: an offset-less time is whole seconds only. Rows 4-5: the spring clocks go forward at 01:00 UTC on 2027-03-28, so local 01:30 does not exist and shifts forward to 02:30 BST = 01:30Z, and local 02:30 BST is also 01:30Z. Rows 6-8: the autumn change is at 01:00 UTC on 2026-10-25; local 01:30 happens twice and the first, BST, is 00:30Z.)

- [ ] **Step 2: Write the failing table tests.** iOS (`RttMapperTests`):

```swift
    func testSharedLocalTimeTableGivesTheSameInstantsOnBothPlatforms() throws {
        let table = try loadFixture("rtt-local-times")["cases"] as! [[String: Any]]
        let iso = ISO8601DateFormatter()
        for row in table {
            let input = row["input"] as! String
            let parsed = RttMapper.parseTime(input)
            if let expected = row["utc"] as? String {
                XCTAssertEqual(parsed, iso.date(from: expected), "input \(input)")
            } else {
                XCTAssertNil(parsed, "input \(input) should not parse")
            }
        }
    }
```

Android (`RttMapperTest`):

```kotlin
    @Test
    fun sharedLocalTimeTable_givesTheSameInstantsOnBothPlatforms() {
        val table = loadFixture("rtt-local-times.json").getJSONArray("cases")
        for (i in 0 until table.length()) {
            val row = table.getJSONObject(i)
            val input = row.getString("input")
            val parsed = RttMapper.parseTime(input)
            if (row.isNull("utc")) assertNull("input $input should not parse", parsed)
            else assertEquals("input $input", Instant.parse(row.getString("utc")), parsed)
        }
    }
```

- [ ] **Step 3: Run to verify failure.** iOS: `cd ios && xcodegen generate && xcodebuild test -scheme TrainAlarm -destination "platform=iOS Simulator,name=<iPhone>" -only-testing:TrainAlarmTests/RttMapperTests`. Expected: compile error (`parseTime` is private). After making it internal in Step 4 it must first fail on the table (offset-less rows are nil). Android: `cd android && ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew :app:testDebugUnitTest --tests '*RttMapperTest' --offline`. Expected: same.

- [ ] **Step 4: Implement iOS.** In `RttProvider.swift`, change `private static func parseTime` to `static func parseTime` and replace its body:

```swift
    private static let londonZone = TimeZone(identifier: "Europe/London")!

    static func parseTime(_ iso: String?) -> Date? {
        guard let iso, !iso.isEmpty else { return nil }
        if let date = ISO8601DateFormatter().date(from: iso) { return date }
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let date = fractional.date(from: iso) { return date }
        return parseLondonLocal(iso)
    }

    /// RTT sends most times with no offset, meaning local time at the queried location (spec §2 V4, V5).
    /// A time in the skipped spring hour shifts forward; a time in the repeated autumn hour is the FIRST
    /// occurrence. `DateFormatter` alone returns the second occurrence, so the overlap is resolved here.
    private static func parseLondonLocal(_ text: String) -> Date? {
        // An explicit Gregorian calendar in the London zone is required: without it the formatter returns nil for a
        // local time that does not exist (the skipped spring hour). Found by running this code in the plan dry-run.
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = londonZone
        let formatter = DateFormatter()
        formatter.calendar = calendar
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = londonZone
        formatter.dateFormat = "yyyy-MM-dd'T'HH:mm:ss"
        guard let candidate = formatter.date(from: text) else { return nil }
        let earlier = candidate.addingTimeInterval(-3600)
        // If one hour earlier reads as the same local text, the local time happens twice: take the first.
        return formatter.string(from: earlier) == text ? earlier : candidate
    }
```

- [ ] **Step 5: Implement Android.** In `RttProvider.kt` add `import java.time.LocalDateTime`, `import java.time.ZoneId`, change `private fun parseTime` to `internal fun parseTime` and replace its body:

```kotlin
    private val london: ZoneId = ZoneId.of("Europe/London")
    private val localFormat = java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss")

    internal fun parseTime(iso: String?): Instant? {
        if (iso.isNullOrBlank()) return null
        try { return OffsetDateTime.parse(iso).toInstant() } catch (e: DateTimeParseException) { /* try next form */ }
        try { return Instant.parse(iso) } catch (e: DateTimeParseException) { /* try next form */ }
        // No offset: local time in London. `atZone` shifts the skipped spring hour forward and resolves the
        // repeated autumn hour to the earlier offset, matching the iOS rule (spec §4.3).
        return try { LocalDateTime.parse(iso, localFormat).atZone(london).toInstant() } catch (e: DateTimeParseException) { null }
    }
```

- [ ] **Step 6: Run both mapper suites, then everything on each platform, one at a time.** iOS: the Step 3 command without `-only-testing` (full suite). Expected: PASS, including the table test and Task 2's two formerly failing tests (their live dates now parse). Android: `./gradlew :app:testDebugUnitTest --offline` then `./gradlew --stop`. Expected: PASS. Report new totals against 294 / 295.

- [ ] **Step 7: Offset-less variants of the cancelled and destination-dropped fixtures** (spec §4.4: no live sample of those cases exists). Create `tools/fixtures/make_local_variants.py`:

```python
"""Write offset-less copies (every trailing Z removed from a timestamp) of two existing synthetic fixtures, to both platforms.
Usage: python3 -I tools/fixtures/make_local_variants.py <ios fixtures dir> <android fixtures dir>"""
import os
import re
import sys

sources = ("gb-nr-service-cancelled", "gb-nr-service-destination-dropped")
ios_dir, android_dir = sys.argv[1:3]
stamp = re.compile(r"(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?)Z")
for name in sources:
    local = stamp.sub(r"\1", open(os.path.join(ios_dir, name + ".json")).read())
    for folder in (ios_dir, android_dir):
        with open(os.path.join(folder, name + "-local.json"), "w") as f:
            f.write(local)
```

Run `python3 -I tools/fixtures/make_local_variants.py ios/Tests/TrainAlarmTests/Fixtures android/app/src/test/resources/fixtures`, then check `grep -c 'Z"' ` prints 0 for both new files and `cmp` shows each pair identical. These fixtures use September dates, so their offset-less times are British Summer Time: the mapper must read them one hour **earlier** in UTC than the `Z` originals. Add to `RttMapperTests`:

```swift
    func testOffsetLessVariantReadsSeptemberTimesAsBritishSummerTime() throws {
        let z = try RttMapper.fullService(try loadFixture("gb-nr-service-cancelled")["service"] as! [String: Any])
        let local = try RttMapper.fullService(try loadFixture("gb-nr-service-cancelled-local")["service"] as! [String: Any])
        XCTAssertEqual(z.journey.stops.count, local.journey.stops.count)
        for (a, b) in zip(z.journey.stops, local.journey.stops) {
            if let arrival = a.scheduledArrival { XCTAssertEqual(b.scheduledArrival, arrival.addingTimeInterval(-3600)) }
            if let departure = a.scheduledDeparture { XCTAssertEqual(b.scheduledDeparture, departure.addingTimeInterval(-3600)) }
        }
    }
```

and to `JourneyMonitorTests` (they copy the two existing tests, using the `-local` fixtures):

```swift
    func testOffsetLessCancelledServiceBehavesLikeTheZVersion() throws {
        let h = MonitorHarness()
        h.start(happy())
        let cancelled = try ServiceBuilder.loadFixture("gb-nr-service-cancelled-local")

        XCTAssertEqual(h.poll(cancelled), [.serviceCancelled(at: h.now)])
        XCTAssertEqual(h.poll(cancelled), [])
        XCTAssertEqual(h.cancelCount, 0)
    }

    func testOffsetLessDestinationDroppedBehavesLikeTheZVersion() throws {
        let h = MonitorHarness()
        h.start(happy())
        let dropped = try ServiceBuilder.loadFixture("gb-nr-service-destination-dropped-local")

        XCTAssertEqual(h.poll(dropped), [.destinationLost(at: h.now)])
        XCTAssertEqual(h.poll(dropped), [])
    }
```

Android, in `RttMapperTest` and `JourneyMonitorTest` (note the `.json` suffix in the mapper test's `loadFixture` and none in `ServiceBuilder.loadFixture`, and the `+45 s` the Android harness adds):

```kotlin
    @Test
    fun offsetLessVariant_readsSeptemberTimesAsBritishSummerTime() {
        val z = RttMapper.fullService(loadFixture("gb-nr-service-cancelled.json").getJSONObject("service"))
        val local = RttMapper.fullService(loadFixture("gb-nr-service-cancelled-local.json").getJSONObject("service"))
        assertEquals(z.journey.stops.size, local.journey.stops.size)
        z.journey.stops.zip(local.journey.stops).forEach { (a, b) ->
            a.scheduledArrival?.let { assertEquals(it.minusSeconds(3600), b.scheduledArrival) }
            a.scheduledDeparture?.let { assertEquals(it.minusSeconds(3600), b.scheduledDeparture) }
        }
    }
```

```kotlin
    @Test
    fun offsetLessCancelledServiceBehavesLikeTheZVersion() {
        val h = MonitorHarness()
        h.start(happy())
        val cancelled = ServiceBuilder.loadFixture("gb-nr-service-cancelled-local")

        assertEquals(listOf<TrackerEvent>(TrackerEvent.ServiceCancelled(h.now.plusSeconds(45))), h.poll(cancelled))
        assertEquals(emptyList<TrackerEvent>(), h.poll(cancelled))
        assertEquals(0, h.cancelCount)
    }

    @Test
    fun offsetLessDestinationDroppedBehavesLikeTheZVersion() {
        val h = MonitorHarness()
        h.start(happy())
        val dropped = ServiceBuilder.loadFixture("gb-nr-service-destination-dropped-local")

        assertEquals(listOf<TrackerEvent>(TrackerEvent.DestinationLost(h.now.plusSeconds(45))), h.poll(dropped))
        assertEquals(emptyList<TrackerEvent>(), h.poll(dropped))
    }
```

- [ ] **Step 8: Commit Tasks 2 and 3 together.**

```bash
git add tools/fixtures ios android/app/src
git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"   # must print 0
git commit -m "Feature: Parse live RTT times and add real-shape fixtures" -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 4: Service identity prefix and whole-second `timeFrom`

**Files:**
- Modify: `ios/Sources/TrainAlarm/Providers/RttProvider.swift` (`serviceDetails`)
- Modify: `android/app/src/main/java/com/trainalarm/app/provider/RttProvider.kt` (`serviceDetails`, `departureBoard`)
- Modify: `RttProviderTests.swift`, `RttProviderTest.kt`

**Interfaces:**
- Consumes: Task 1's `StubURLProtocol.script/requests` and `ScriptedTransport`.
- Produces: `serviceDetails` sends `uniqueIdentity` with exactly one leading `gb-nr:` removed; `Service.id` is unchanged. Android `timeFrom` is whole seconds like iOS.

- [ ] **Step 1: Write the failing tests.** iOS (`RttProviderTests`):

```swift
    func testServiceDetailsStripsOneLeadingGbNrPrefix() async throws {
        StubURLProtocol.script = [.response(status: 200, body: try fixtureData("gb-nr-service"))]
        _ = try await makeProvider().serviceDetails(serviceId: "gb-nr:G77010:2026-12-07", date: Date())
        XCTAssertEqual(queryItems()["uniqueIdentity"], "G77010:2026-12-07")
    }

    func testServiceDetailsLeavesOtherIdentitiesUnchanged() async throws {
        for id in ["L01525:2026-09-13", "other:X:2026-09-13", "gb-nr:gb-nr:Y:2026-09-13"] {
            StubURLProtocol.script = [.response(status: 200, body: try fixtureData("gb-nr-service"))]
            _ = try await makeProvider().serviceDetails(serviceId: id, date: Date())
            let expected = id == "gb-nr:gb-nr:Y:2026-09-13" ? "gb-nr:Y:2026-09-13" : id   // only ONE prefix removed
            XCTAssertEqual(queryItems()["uniqueIdentity"], expected)
        }
    }

    func testBoardTimeFromIsWholeSeconds() async throws {
        StubURLProtocol.script = [.response(status: 204, body: Data())]
        _ = try await makeProvider().departureBoard(station: waterloo, from: Date(timeIntervalSince1970: 1_796_000_000.789))
        XCTAssertFalse(queryItems()["timeFrom"]!.contains("."))
    }
```

Android (`RttProviderTest`; `decode` helper is a one-liner in the test file):

```kotlin
    private fun query(url: String, name: String): String =
        java.net.URLDecoder.decode(url.substringAfter("$name=").substringBefore("&"), "UTF-8")

    @Test
    fun serviceDetails_stripsOneLeadingGbNrPrefix() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(200, fixture("gb-nr-service.json")))
        RttProvider("token", transport).serviceDetails("gb-nr:G77010:2026-12-07", LocalDate.of(2026, 12, 7))
        assertEquals("G77010:2026-12-07", query(transport.requests[0].first, "uniqueIdentity"))
    }

    @Test
    fun serviceDetails_leavesOtherIdentitiesUnchangedAndStripsOnlyOnePrefix() = runBlocking<Unit> {
        val cases = mapOf(
            "L01525:2026-09-13" to "L01525:2026-09-13",
            "other:X:2026-09-13" to "other:X:2026-09-13",
            "gb-nr:gb-nr:Y:2026-09-13" to "gb-nr:Y:2026-09-13"
        )
        for ((input, expected) in cases) {
            val transport = ScriptedTransport(HttpResult(200, fixture("gb-nr-service.json")))
            RttProvider("token", transport).serviceDetails(input, LocalDate.of(2026, 9, 13))
            assertEquals(expected, query(transport.requests[0].first, "uniqueIdentity"))
        }
    }

    @Test
    fun boardTimeFrom_isWholeSeconds() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(204, ""))
        RttProvider("token", transport).departureBoard(waterloo, Instant.parse("2026-12-07T14:00:00.789Z"))
        assertEquals("2026-12-07T14:00:00Z", query(transport.requests[0].first, "timeFrom"))
    }
```

- [ ] **Step 2: Run to verify failure.** iOS `-only-testing:TrainAlarmTests/RttProviderTests` (first two tests fail on the prefix; the whole-seconds test already passes on iOS: it pins parity). Android `--tests '*RttProviderTest'` (all three fail).

- [ ] **Step 3: Implement.** iOS `serviceDetails`: replace the `getJSON(path: "/gb-nr/service", query: ["uniqueIdentity": serviceId])` call with:

```swift
        // The board returns "gb-nr:G77010:2026-12-07" but /gb-nr/service wants "G77010:2026-12-07" (spec §2 V3).
        let identity = serviceId.hasPrefix("gb-nr:") ? String(serviceId.dropFirst("gb-nr:".count)) : serviceId
        guard let json = try await getJSON(path: "/gb-nr/service", query: ["uniqueIdentity": identity]) else {
```

Android `serviceDetails`: before the call add `val identity = serviceId.removePrefix("gb-nr:")` (Kotlin's `removePrefix` removes at most one occurrence) and use `mapOf("uniqueIdentity" to identity)`. Android `departureBoard`: add `import java.time.temporal.ChronoUnit` and change `put("timeFrom", from.toString())` to `put("timeFrom", from.truncatedTo(ChronoUnit.SECONDS).toString())`.

- [ ] **Step 4: Run both provider suites** (iOS then Android, one at a time). Expected: PASS; existing tests pass (they use `"x"` or a prefixed id and only check status or parsing).

- [ ] **Step 5: Commit.**

```bash
git add ios/Sources ios/Tests android/app/src
git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"   # must print 0
git commit -m "BugFix: Send the service identity RTT expects" -m "The board returns gb-nr:G77010:2026-12-07; /gb-nr/service needs G77010:2026-12-07 (live 400 otherwise)." -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 5: `AccessTokenSource` (exchange, cache, refresh, shared in-flight, cancel-safe)

**Files:**
- Create: `ios/Sources/TrainAlarm/Providers/AccessTokenSource.swift`, `ios/Tests/TrainAlarmTests/Provider/AccessTokenSourceTests.swift`
- Create: `android/app/src/main/java/com/trainalarm/app/provider/AccessTokenSource.kt`, `android/app/src/test/java/com/trainalarm/app/provider/AccessTokenSourceTest.kt`
- Modify: `RttProviderTests.swift` (`StubURLProtocol` gets `delay`)

**Interfaces:**
- Consumes: Task 1 (`StubURLProtocol.script/requests`, `ScriptedTransport`, `HttpResult`), Task 2's `gb-nr-live-token.json`, `ProviderError`.
- Produces (both platforms, same shape):
  - `AccessTokenSource`: `token()` returns a currently valid access token; `invalidate(rejected)` drops the cached token if it equals `rejected` and returns whether a retry is worthwhile.
  - `StaticAccessToken(value)`: `token()` returns `value`; `invalidate` returns **false** (a retry would send the same token).
  - `RttAccessTokenSource(refreshToken, session | transport, clock)`: `GET https://data.rtt.io/api/get_access_token` with the refresh token as bearer; caches `token`; expiry = `min(validUntil, now + 19 min)`, or `now + 15 min` if `validUntil` is missing or unparseable; refreshes when 60 s or less remain; callers share one in-flight exchange that a cancelled caller does not cancel; `invalidate` returns true.
  - Errors: network failure → `ProviderError.network`; any non-2xx (401, 403, 429, …) → `.http(code)`, never retried; 200 with a missing or empty `token`, or an unparseable body → `.malformed`; a cancelled caller gets `CancellationError` / `CancellationException`.

- [ ] **Step 1: Add `delay` to the iOS stub** (used by the concurrency tests). In `StubURLProtocol` add `static var delay: TimeInterval = 0` next to `script`, and replace `startLoading` with:

```swift
    override func startLoading() {
        Self.lastRequest = request
        Self.requests.append(request)
        let next = Self.script.isEmpty ? Self.reply : Self.script.removeFirst()
        let deliver = { [self] in
            switch next {
            case let .response(status, body, headers):
                let http = HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: headers)!
                client?.urlProtocol(self, didReceive: http, cacheStoragePolicy: .notAllowed)
                client?.urlProtocol(self, didLoad: body)
                client?.urlProtocolDidFinishLoading(self)
            case .nonHTTP:
                let response = URLResponse(url: request.url!, mimeType: nil, expectedContentLength: 0, textEncodingName: nil)
                client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
                client?.urlProtocolDidFinishLoading(self)
            case let .fail(code):
                client?.urlProtocol(self, didFailWithError: URLError(code))
            }
        }
        if Self.delay > 0 {
            DispatchQueue.global().asyncAfter(deadline: .now() + Self.delay, execute: deliver)
        } else {
            deliver()
        }
    }
```

In `RttProviderTests.setUp` also reset `StubURLProtocol.delay = 0`.

- [ ] **Step 2: Write the failing iOS tests** — `AccessTokenSourceTests.swift`:

```swift
import XCTest
@testable import TrainAlarm

final class TestClock: @unchecked Sendable {
    private let lock = NSLock()
    private var current: Date
    init(_ date: Date) { current = date }
    var now: Date { lock.lock(); defer { lock.unlock() }; return current }
    func advance(_ seconds: TimeInterval) { lock.lock(); current = current.addingTimeInterval(seconds); lock.unlock() }
}

final class AccessTokenSourceTests: XCTestCase {
    private let start = ISO8601DateFormatter().date(from: "2026-12-07T14:33:27Z")!   // validUntil in the fixture is 14:53:27
    private var clock: TestClock!

    override func setUp() {
        super.setUp()
        StubURLProtocol.script = []; StubURLProtocol.requests = []; StubURLProtocol.delay = 0
        clock = TestClock(start)
    }

    private func makeSource() -> RttAccessTokenSource {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StubURLProtocol.self]
        let clock = self.clock!
        return RttAccessTokenSource(refreshToken: "refresh-secret", session: URLSession(configuration: configuration), clock: { clock.now })
    }

    private func body(_ token: String = "ACCESS-1", validUntil: String? = "2026-12-07T14:53:27+00:00") -> Data {
        let until = validUntil.map { ",\"validUntil\":\"\($0)\"" } ?? ""
        return Data("{\"token\":\"\(token)\",\"entitlements\":[]\(until)}".utf8)
    }

    private func ok(_ token: String = "ACCESS-1", validUntil: String? = "2026-12-07T14:53:27+00:00") -> StubURLProtocol.Reply {
        .response(status: 200, body: body(token, validUntil: validUntil))
    }

    func testFirstCallExchangesWithTheRefreshTokenAsBearer() async throws {
        StubURLProtocol.script = [ok()]
        let value = try await makeSource().token()
        XCTAssertEqual(value, "ACCESS-1")
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
        XCTAssertEqual(StubURLProtocol.requests[0].url?.path, "/api/get_access_token")
        XCTAssertEqual(StubURLProtocol.requests[0].value(forHTTPHeaderField: "Authorization"), "Bearer refresh-secret")
    }

    func testTheRealShapeFixtureIsParsedWithItsOffsetValidUntil() async throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "gb-nr-live-token", withExtension: "json", subdirectory: "Fixtures"))
        StubURLProtocol.script = [.response(status: 200, body: try Data(contentsOf: url))]
        let source = makeSource()
        let first = try await source.token()
        XCTAssertEqual(first, "PLACEHOLDER-ACCESS-TOKEN")
        clock.advance(18 * 60 + 1)      // validUntil (14:53:27+00:00) parsed with its offset, then capped at 19 minutes: refresh is due
        StubURLProtocol.script = [ok("ACCESS-2")]
        let second = try await source.token()
        XCTAssertEqual(second, "ACCESS-2")
    }

    func testACachedTokenIsReused() async throws {
        StubURLProtocol.script = [ok()]
        let source = makeSource()
        _ = try await source.token(); clock.advance(300)
        _ = try await source.token()
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
    }

    func testRefreshesWhenSixtySecondsOrLessRemain() async throws {
        StubURLProtocol.script = [ok("ACCESS-1"), ok("ACCESS-2")]
        let source = makeSource()
        _ = try await source.token()
        clock.advance(18 * 60 + 1)          // expiry is start + 19 min, so 59 s remain
        let second = try await source.token()
        XCTAssertEqual(second, "ACCESS-2")
        XCTAssertEqual(StubURLProtocol.requests.count, 2)
    }

    func testExpiryIsCappedAtNineteenMinutesEvenIfValidUntilIsLater() async throws {
        StubURLProtocol.script = [ok("ACCESS-1", validUntil: "2099-01-01T00:00:00+00:00"), ok("ACCESS-2")]
        let source = makeSource()
        _ = try await source.token()
        clock.advance(18 * 60 + 1)
        let r1 = try await source.token()
        XCTAssertEqual(r1, "ACCESS-2")
    }

    func testAnUnparseableValidUntilMeansFifteenMinutes() async throws {
        StubURLProtocol.script = [ok("ACCESS-1", validUntil: "garbage"), ok("ACCESS-2")]
        let source = makeSource()
        _ = try await source.token()
        clock.advance(13 * 60)
        let r2 = try await source.token()
        XCTAssertEqual(r2, "ACCESS-1")      // still cached
        clock.advance(90)                                         // 14.5 min: under the 60 s margin of 15 min
        let r3 = try await source.token()
        XCTAssertEqual(r3, "ACCESS-2")
    }

    func testConcurrentCallersShareOneExchange() async throws {
        StubURLProtocol.script = [ok()]
        StubURLProtocol.delay = 0.2
        let source = makeSource()
        async let a = source.token()
        async let b = source.token()
        let (x, y) = try await (a, b)
        XCTAssertEqual([x, y], ["ACCESS-1", "ACCESS-1"])
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
    }

    func testCancellingOneCallerDoesNotCancelTheExchangeForTheOther() async throws {
        StubURLProtocol.script = [ok()]
        StubURLProtocol.delay = 0.4
        let source = makeSource()
        let first = Task { try await source.token() }
        let second = Task { try await source.token() }
        try await Task.sleep(nanoseconds: 100_000_000)
        first.cancel()
        let value = try await second.value
        XCTAssertEqual(value, "ACCESS-1")
        do { _ = try await first.value; XCTFail("a cancelled caller must not get a token") } catch is CancellationError {}
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
    }

    func testRejectionsAreNotRetriedAndCarryTheStatus() async {
        for status in [401, 403, 429] {
            StubURLProtocol.script = [.response(status: status, body: Data())]; StubURLProtocol.requests = []
            do { _ = try await makeSource().token(); XCTFail("expected http(\(status))") }
            catch { XCTAssertEqual(error as? ProviderError, .http(status)); XCTAssertFalse("\(error)".contains("refresh-secret")) }
            XCTAssertEqual(StubURLProtocol.requests.count, 1, "status \(status) must not be retried")
        }
    }

    func testAMissingOrEmptyTokenIsMalformed() async {
        for payload in ["{\"token\":\"\"}", "{\"entitlements\":[]}", "not json"] {
            StubURLProtocol.script = [.response(status: 200, body: Data(payload.utf8))]
            do { _ = try await makeSource().token(); XCTFail("expected malformed for \(payload)") }
            catch { guard case .malformed? = error as? ProviderError else { return XCTFail("got \(error)") } }
        }
    }

    func testANetworkFailureIsNetwork() async {
        StubURLProtocol.script = [.fail(.notConnectedToInternet)]
        do { _ = try await makeSource().token(); XCTFail("expected network") }
        catch { guard case .network? = error as? ProviderError else { return XCTFail("got \(error)") } }
    }

    func testInvalidateDropsOnlyTheMatchingToken() async throws {
        StubURLProtocol.script = [ok("ACCESS-1"), ok("ACCESS-2")]
        let source = makeSource()
        _ = try await source.token()
        let keptOther = await source.invalidate("something-else")
        XCTAssertTrue(keptOther)
        let r4 = try await source.token()
        XCTAssertEqual(r4, "ACCESS-1")      // untouched, no new exchange
        _ = await source.invalidate("ACCESS-1")
        let r5 = try await source.token()
        XCTAssertEqual(r5, "ACCESS-2")
    }

    func testStaticTokenNeverWantsARetry() async throws {
        let source = StaticAccessToken(value: "fixed")
        let r6 = try await source.token()
        XCTAssertEqual(r6, "fixed")
        let retry = await source.invalidate("fixed")
        XCTAssertFalse(retry)
    }
}
```

- [ ] **Step 3: Run to verify failure.** `cd ios && xcodegen generate && xcodebuild test -scheme TrainAlarm -destination "platform=iOS Simulator,name=<iPhone>" -only-testing:TrainAlarmTests/AccessTokenSourceTests`. Expected: compile FAILS (`RttAccessTokenSource`, `StaticAccessToken` missing).

- [ ] **Step 4: Implement iOS** — `AccessTokenSource.swift`:

```swift
import Foundation

/// Supplies the bearer token for RTT data calls (spec §4.1).
protocol AccessTokenSource: Sendable {
    func token() async throws -> String
    /// Drops the cached token if it is `rejected`. Returns true when asking again could give a different token.
    func invalidate(_ rejected: String) async -> Bool
}

/// A fixed token: used by tests and by anything that already holds a long-life access token.
struct StaticAccessToken: AccessTokenSource {
    let value: String
    func token() async throws -> String { value }
    func invalidate(_ rejected: String) async -> Bool { false }
}

/// Exchanges the long-life refresh token for a ~20 minute access token (V1). Debug builds on the developer's
/// own devices only: RTT forbids a token in a distributed app.
actor RttAccessTokenSource: AccessTokenSource {
    static let maxAge: TimeInterval = 19 * 60
    static let fallbackAge: TimeInterval = 15 * 60
    static let refreshMargin: TimeInterval = 60

    private let refreshToken: String
    private let session: URLSession
    private let clock: @Sendable () -> Date
    private let baseUrl = URL(string: "https://data.rtt.io")!
    private var cached: (value: String, expires: Date)?
    private var inFlight: Task<String, Error>?

    init(refreshToken: String, session: URLSession = .shared, clock: @escaping @Sendable () -> Date = { Date() }) {
        self.refreshToken = refreshToken
        self.session = session
        self.clock = clock
    }

    func token() async throws -> String {
        if let cached, cached.expires.timeIntervalSince(clock()) > Self.refreshMargin { return cached.value }
        let task: Task<String, Error>
        if let existing = inFlight {
            task = existing
        } else {
            // Unstructured on purpose: cancelling one caller must not cancel the exchange for the others.
            task = Task { try await self.exchange() }
            inFlight = task
        }
        let value = try await task.value
        try Task.checkCancellation()   // a cancelled caller still gets CancellationError
        return value
    }

    func invalidate(_ rejected: String) async -> Bool {
        if cached?.value == rejected { cached = nil }
        return true
    }

    private func exchange() async throws -> String {
        defer { inFlight = nil }
        var request = URLRequest(url: baseUrl.appendingPathComponent("/api/get_access_token"))
        request.setValue("Bearer \(refreshToken)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let data: Data
        let response: URLResponse
        do { (data, response) = try await session.data(for: request) }
        catch let error as URLError where error.code == .cancelled { throw CancellationError() }
        catch let error as URLError { throw ProviderError.network(error.localizedDescription) }
        guard let http = response as? HTTPURLResponse else { throw ProviderError.network("response was not HTTP") }
        guard (200...299).contains(http.statusCode) else { throw ProviderError.http(http.statusCode) }
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let value = object["token"] as? String, !value.isEmpty else {
            throw ProviderError.malformed("access-token response had no token")
        }
        let now = clock()
        let validUntil = (object["validUntil"] as? String).flatMap(Self.parseTime)
        let expires = min(validUntil ?? now.addingTimeInterval(Self.fallbackAge), now.addingTimeInterval(Self.maxAge))
        cached = (value, expires)
        return value
    }

    /// `validUntil` carries an offset (V1); fractional seconds are accepted too.
    private static func parseTime(_ text: String) -> Date? {
        if let date = ISO8601DateFormatter().date(from: text) { return date }
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return fractional.date(from: text)
    }
}
```

- [ ] **Step 5: Run the iOS tests.** Same command as Step 3, then the whole iOS suite. Expected: all PASS (existing `RttProviderTests` still pass with the stub change).

- [ ] **Step 6: Write the failing Android tests** — `AccessTokenSourceTest.kt`:

```kotlin
package com.trainalarm.app.provider

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

private class SlowTransport(private val inner: ScriptedTransport, private val ms: Long) : HttpTransport {
    override suspend fun get(url: String, headers: Map<String, String>): HttpResult { delay(ms); return inner.get(url, headers) }
}

class AccessTokenSourceTest {
    private var now = Instant.parse("2026-12-07T14:33:27Z")      // validUntil in the fixture is 14:53:27
    private fun body(token: String = "ACCESS-1", validUntil: String? = "2026-12-07T14:53:27+00:00") =
        "{\"token\":\"$token\",\"entitlements\":[]" + (validUntil?.let { ",\"validUntil\":\"$it\"" } ?: "") + "}"
    private fun ok(token: String = "ACCESS-1", validUntil: String? = "2026-12-07T14:53:27+00:00") = HttpResult(200, body(token, validUntil))
    private fun source(transport: HttpTransport) = RttAccessTokenSource("refresh-secret", transport, now = { now })
    private fun advance(seconds: Long) { now = now.plusSeconds(seconds) }

    @Test fun firstCall_exchangesWithTheRefreshTokenAsBearer() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok())
        assertEquals("ACCESS-1", source(transport).token())
        assertEquals(1, transport.requests.size)
        assertEquals("https://data.rtt.io/api/get_access_token", transport.requests[0].first)
        assertEquals("Bearer refresh-secret", transport.requests[0].second["Authorization"])
    }

    private fun fixture(name: String): String = javaClass.getResourceAsStream("/fixtures/$name")!!.bufferedReader().readText()

    @Test fun theRealShapeFixture_isParsedWithItsOffsetValidUntil() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(200, fixture("gb-nr-live-token.json")), ok("ACCESS-2"))
        val s = source(transport)
        assertEquals("PLACEHOLDER-ACCESS-TOKEN", s.token())
        advance(18 * 60 + 1)       // validUntil (14:53:27+00:00) parsed with its offset, then capped at 19 minutes: refresh is due
        assertEquals("ACCESS-2", s.token())
    }

    @Test fun aCachedToken_isReused() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok())
        val s = source(transport); s.token(); advance(300); s.token()
        assertEquals(1, transport.requests.size)
    }

    @Test fun refreshes_whenSixtySecondsOrLessRemain() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok("ACCESS-1"), ok("ACCESS-2"))
        val s = source(transport); s.token(); advance(18 * 60 + 1)
        assertEquals("ACCESS-2", s.token())
        assertEquals(2, transport.requests.size)
    }

    @Test fun expiry_isCappedAtNineteenMinutes() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok("ACCESS-1", "2099-01-01T00:00:00+00:00"), ok("ACCESS-2"))
        val s = source(transport); s.token(); advance(18 * 60 + 1)
        assertEquals("ACCESS-2", s.token())
    }

    @Test fun anUnparseableValidUntil_meansFifteenMinutes() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok("ACCESS-1", "garbage"), ok("ACCESS-2"))
        val s = source(transport); s.token(); advance(13 * 60)
        assertEquals("ACCESS-1", s.token())
        advance(90)
        assertEquals("ACCESS-2", s.token())
    }

    @Test fun concurrentCallers_shareOneExchange() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok())
        val s = source(SlowTransport(transport, 200))
        val a = async { s.token() }; val b = async { s.token() }
        assertEquals(listOf("ACCESS-1", "ACCESS-1"), listOf(a.await(), b.await()))
        assertEquals(1, transport.requests.size)
    }

    @Test fun cancellingOneCaller_doesNotCancelTheExchangeForTheOther() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok())
        val s = source(SlowTransport(transport, 400))
        val first = async { s.token() }; val second = async { s.token() }
        delay(100); first.cancel()
        assertEquals("ACCESS-1", second.await())
        assertTrue(first.isCancelled)
        assertEquals(1, transport.requests.size)
    }

    @Test fun rejections_areNotRetriedAndCarryTheStatus() {
        for (status in listOf(401, 403, 429)) {
            val transport = ScriptedTransport(HttpResult(status, ""))
            val error = runCatching { runBlocking { source(transport).token() } }.exceptionOrNull()
            assertTrue("status $status gave $error", error is ProviderError.Http && error.code == status)
            assertFalse(error.toString().contains("refresh-secret"))
            assertEquals(1, transport.requests.size)
        }
    }

    @Test fun aMissingOrEmptyToken_isMalformed() {
        for (payload in listOf("{\"token\":\"\"}", "{\"entitlements\":[]}", "not json")) {
            val error = runCatching { runBlocking { source(ScriptedTransport(HttpResult(200, payload))).token() } }.exceptionOrNull()
            assertTrue("payload $payload gave $error", error is ProviderError.Malformed)
        }
    }

    @Test fun aNetworkFailure_isNetwork() {
        val error = runCatching { runBlocking { source(ScriptedTransport(IOException("down"))).token() } }.exceptionOrNull()
        assertTrue(error is ProviderError.Network)
    }

    @Test fun invalidate_dropsOnlyTheMatchingToken() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok("ACCESS-1"), ok("ACCESS-2"))
        val s = source(transport); s.token()
        assertTrue(s.invalidate("something-else"))
        assertEquals("ACCESS-1", s.token())
        s.invalidate("ACCESS-1")
        assertEquals("ACCESS-2", s.token())
    }

    @Test fun staticToken_neverWantsARetry() = runBlocking<Unit> {
        val s = StaticAccessToken("fixed")
        assertEquals("fixed", s.token()); assertFalse(s.invalidate("fixed"))
    }
}
```

- [ ] **Step 7: Run to verify failure:** `cd android && ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew :app:testDebugUnitTest --tests '*AccessTokenSourceTest' --offline`. Expected: compile FAILS.

- [ ] **Step 8: Implement Android** — `AccessTokenSource.kt`:

```kotlin
package com.trainalarm.app.provider

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/** Supplies the bearer token for RTT data calls (spec §4.1). */
interface AccessTokenSource {
    suspend fun token(): String
    /** Drops the cached token if it is [rejected]. Returns true when asking again could give a different token. */
    suspend fun invalidate(rejected: String): Boolean
}

/** A fixed token: used by tests and by anything that already holds a long-life access token. */
class StaticAccessToken(private val value: String) : AccessTokenSource {
    override suspend fun token(): String = value
    override suspend fun invalidate(rejected: String): Boolean = false
}

/**
 * Exchanges the long-life refresh token for a ~20 minute access token (V1). Debug builds on the developer's
 * own devices only: RTT forbids a token in a distributed app.
 */
class RttAccessTokenSource(
    private val refreshToken: String,
    private val transport: HttpTransport = HttpUrlConnectionTransport(),
    private val now: () -> Instant = { Instant.now() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : AccessTokenSource {
    private val lock = Mutex()
    private var cached: Pair<String, Instant>? = null
    private var inFlight: Deferred<String>? = null

    override suspend fun token(): String {
        val pending = lock.withLock {
            cached?.let { (value, expires) -> if (Duration.between(now(), expires) > REFRESH_MARGIN) return value }
            // Independent of the caller's job: cancelling one caller must not cancel the exchange for the others.
            inFlight ?: scope.async { exchange() }.also { inFlight = it }
        }
        return pending.await()   // throws CancellationException for a cancelled caller, without cancelling `pending`
    }

    override suspend fun invalidate(rejected: String): Boolean {
        lock.withLock { if (cached?.first == rejected) cached = null }
        return true
    }

    private suspend fun exchange(): String {
        try {
            val result = try {
                transport.get(
                    "https://data.rtt.io/api/get_access_token",
                    mapOf("Authorization" to "Bearer $refreshToken", "Accept" to "application/json")
                )
            } catch (e: IOException) {
                throw ProviderError.Network(e.message ?: "I/O failure", e)
            }
            if (result.status !in 200..299) throw ProviderError.Http(result.status)
            val json = try { JSONObject(result.body) } catch (e: JSONException) {
                throw ProviderError.Malformed("access-token response was not JSON", e)
            }
            val value = json.optStringOrNull("token")?.takeIf { it.isNotEmpty() }
                ?: throw ProviderError.Malformed("access-token response had no token")
            val current = now()
            val validUntil = json.optStringOrNull("validUntil")?.let { parseOffsetTime(it) }
            val expires = minOf(validUntil ?: current.plus(FALLBACK_AGE), current.plus(MAX_AGE))
            lock.withLock { cached = value to expires }
            return value
        } finally {
            // Must run even if the scope is cancelled, or a stale in-flight entry would fail every later caller.
            withContext(NonCancellable) { lock.withLock { inFlight = null } }
        }
    }

    /** `validUntil` carries an offset (V1). */
    private fun parseOffsetTime(text: String): Instant? =
        try { OffsetDateTime.parse(text).toInstant() } catch (e: DateTimeParseException) { null }

    private companion object {
        val MAX_AGE: Duration = Duration.ofMinutes(19)
        val FALLBACK_AGE: Duration = Duration.ofMinutes(15)
        val REFRESH_MARGIN: Duration = Duration.ofSeconds(60)
    }
}
```

- [ ] **Step 9: Run the Android tests** (Step 7 command), then `./gradlew :app:testDebugUnitTest --offline`, then `./gradlew --stop`. Expected: all PASS.

- [ ] **Step 10: Commit.**

```bash
git add ios/Sources ios/Tests android/app/src
git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"   # must print 0
git commit -m "Feature: Add the RTT access-token exchange" -m "The portal token is a long-life refresh token; data calls need the 20-minute access token from /api/get_access_token." -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 6: Wire `RttProvider` to the token source (401 retry) and the composition roots

**Files:**
- Modify: `ios/Sources/TrainAlarm/Providers/RttProvider.swift`, `ios/Sources/TrainAlarm/App/AppEnvironment.swift`, `ios/Sources/TrainAlarm/App/RttToken.swift` (comment)
- Modify: `android/app/src/main/java/com/trainalarm/app/provider/RttProvider.kt`, `android/app/src/main/java/com/trainalarm/app/AppEnvironment.kt`, `RttToken.kt` (comment)
- Modify: `RttProviderTests.swift`, `RttProviderTest.kt`

**Interfaces:**
- Consumes: Task 5's `AccessTokenSource`, `StaticAccessToken`, `RttAccessTokenSource`; Task 1's `RttResponseInfo` and scripted transports.
- Produces: `RttProvider(tokens:session:onResponse:)` (iOS) and `RttProvider(tokens, transport, onResponse)` (Android) as the primary initialisers; the existing `RttProvider(accessToken:…)` stays as a convenience that wraps `StaticAccessToken`, so existing tests are unchanged. On a 401 the provider calls `tokens.invalidate(sentToken)`; if that returns true it asks for a fresh token and retries **once**; a second 401 is `ProviderError.http(401)`. A 429 is surfaced as `http(429)` and never retried.

- [ ] **Step 1: Write the failing iOS tests** — append to `RttProviderTests`:

```swift
    private func tokenBody(_ token: String) -> Data {
        Data("{\"token\":\"\(token)\",\"entitlements\":[],\"validUntil\":\"2099-01-01T00:00:00+00:00\"}".utf8)
    }

    private func makeExchangingProvider(onResponse: ((RttResponseInfo) -> Void)? = nil) -> RttProvider {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StubURLProtocol.self]
        let session = URLSession(configuration: configuration)
        return RttProvider(tokens: RttAccessTokenSource(refreshToken: "refresh-secret", session: session), session: session, onResponse: onResponse)
    }

    private func bearer(_ index: Int) -> String? { StubURLProtocol.requests[index].value(forHTTPHeaderField: "Authorization") }

    func testExchangeThenDataCallCarryTheRightBearers() async throws {
        StubURLProtocol.script = [.response(status: 200, body: tokenBody("ACCESS-1")), .response(status: 204, body: Data())]
        _ = try await makeExchangingProvider().departureBoard(station: waterloo, from: Date())
        XCTAssertEqual(StubURLProtocol.requests.map { $0.url?.path }, ["/api/get_access_token", "/gb-nr/location"])
        XCTAssertEqual(bearer(0), "Bearer refresh-secret")
        XCTAssertEqual(bearer(1), "Bearer ACCESS-1")
    }

    func testA401TriggersExactlyOneReExchangeAndOneRetry() async throws {
        StubURLProtocol.script = [
            .response(status: 200, body: tokenBody("ACCESS-1")), .response(status: 401, body: Data()),
            .response(status: 200, body: tokenBody("ACCESS-2")), .response(status: 200, body: try fixtureData("gb-nr-service"))]
        let service = try await makeExchangingProvider().serviceDetails(serviceId: "gb-nr:L01525:2026-09-13", date: Date())
        XCTAssertEqual(service.id, "gb-nr:L01525:2026-09-13")
        XCTAssertEqual(StubURLProtocol.requests.count, 4)
        XCTAssertEqual(bearer(3), "Bearer ACCESS-2")
    }

    func testASecond401IsHttp401WithNoFurtherRetry() async {
        StubURLProtocol.script = [
            .response(status: 200, body: tokenBody("ACCESS-1")), .response(status: 401, body: Data()),
            .response(status: 200, body: tokenBody("ACCESS-2")), .response(status: 401, body: Data())]
        let provider = makeExchangingProvider()
        let error = await thrownError { _ = try await provider.serviceDetails(serviceId: "x", date: Date()) }
        XCTAssertEqual(error as? ProviderError, .http(401))
        XCTAssertEqual(StubURLProtocol.requests.count, 4)
    }

    func testAStaticTokenIsNeverRetriedOn401() async {
        StubURLProtocol.script = [.response(status: 401, body: Data())]
        let provider = makeProvider()
        let error = await thrownError { _ = try await provider.serviceDetails(serviceId: "x", date: Date()) }
        XCTAssertEqual(error as? ProviderError, .http(401))
        XCTAssertEqual(StubURLProtocol.requests.count, 1)
    }

    func testA429IsNotRetriedAndItsHeadersReachTheObserver() async {
        StubURLProtocol.script = [.response(status: 200, body: tokenBody("ACCESS-1")),
                                  .response(status: 429, body: Data(), headers: ["Retry-After": "30", "X-RateLimit-Remaining-Minute": "0"])]
        var seen: [RttResponseInfo] = []
        let provider = makeExchangingProvider(onResponse: { seen.append($0) })
        let error = await thrownError { _ = try await provider.serviceDetails(serviceId: "x", date: Date()) }
        XCTAssertEqual(error as? ProviderError, .http(429))
        XCTAssertEqual(StubURLProtocol.requests.count, 2)
        XCTAssertEqual(seen.last?.headers["retry-after"], "30")
        XCTAssertEqual(seen.last?.headers["x-ratelimit-remaining-minute"], "0")
    }
```

- [ ] **Step 2: Run to verify failure:** iOS `-only-testing:TrainAlarmTests/RttProviderTests`. Expected: compile FAILS (`RttProvider(tokens:…)`).

- [ ] **Step 3: Implement iOS.** In `RttProvider.swift`: replace `private let accessToken: String` with `private let tokens: AccessTokenSource`; replace the initialiser from Task 1 with:

```swift
    init(tokens: AccessTokenSource, session: URLSession = .shared, onResponse: ((RttResponseInfo) -> Void)? = nil) {
        self.tokens = tokens
        self.session = session
        self.onResponse = onResponse
    }

    /// A fixed bearer token that is never refreshed.
    convenience init(accessToken: String, session: URLSession = .shared, onResponse: ((RttResponseInfo) -> Void)? = nil) {
        self.init(tokens: StaticAccessToken(value: accessToken), session: session, onResponse: onResponse)
    }
```

Split `getJSON` into three functions (keep the existing error mapping and the Task 1 observer call inside `send`):

```swift
    private func getJSON(path: String, query: [String: String]) async throws -> [String: Any]? {
        var token = try await tokens.token()
        var (data, http) = try await send(path: path, query: query, token: token)
        if http.statusCode == 401, await tokens.invalidate(token) {
            token = try await tokens.token()
            (data, http) = try await send(path: path, query: query, token: token)
        }
        return try decode(data: data, http: http)
    }

    /// One HTTP round trip. Maps transport failures to `ProviderError`; cancellation stays `CancellationError`.
    private func send(path: String, query: [String: String], token: String) async throws -> (Data, HTTPURLResponse) {
        var components = URLComponents(url: baseUrl.appendingPathComponent(path), resolvingAgainstBaseURL: false)!
        components.queryItems = query.map { URLQueryItem(name: $0.key, value: $0.value) }
        var request = URLRequest(url: components.url!)
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let result: (Data, URLResponse)
        do { result = try await session.data(for: request) }
        catch let error as URLError where error.code == .cancelled { throw CancellationError() }
        catch let error as URLError { throw ProviderError.network(error.localizedDescription) }
        guard let http = result.1 as? HTTPURLResponse else { throw ProviderError.network("response was not HTTP") }
        var headers: [String: String] = [:]
        for (key, value) in http.allHeaderFields { headers["\(key)".lowercased()] = "\(value)" }
        onResponse?(RttResponseInfo(path: path, status: http.statusCode, headers: headers))
        return (result.0, http)
    }

    /// Returns nil for HTTP 204.
    private func decode(data: Data, http: HTTPURLResponse) throws -> [String: Any]? {
        if http.statusCode == 204 { return nil }
        guard (200...299).contains(http.statusCode) else { throw ProviderError.http(http.statusCode) }
        guard !data.isEmpty else { throw ProviderError.malformed("empty response body") }
        let object: Any
        do { object = try JSONSerialization.jsonObject(with: data) }
        catch { throw ProviderError.malformed("invalid JSON: \(error.localizedDescription)") }
        guard let json = object as? [String: Any] else { throw ProviderError.malformed("top-level response was not a JSON object") }
        return json
    }
```

In `AppEnvironment.make` replace `token.map { RttProvider(accessToken: $0) }` with `token.map { RttProvider(tokens: RttAccessTokenSource(refreshToken: $0)) }`. In `RttToken.swift` change the doc comment to say the value is the long-life **refresh** token, exchanged at runtime.

- [ ] **Step 4: Run iOS** `-only-testing:TrainAlarmTests/RttProviderTests`, then the full iOS suite. Expected: PASS (existing tests untouched).

- [ ] **Step 5: Write the failing Android tests** — append to `RttProviderTest`:

```kotlin
    private fun tokenBody(token: String) =
        "{\"token\":\"$token\",\"entitlements\":[],\"validUntil\":\"2099-01-01T00:00:00+00:00\"}"

    private fun exchangingProvider(transport: ScriptedTransport, onResponse: ((RttResponseInfo) -> Unit)? = null) =
        RttProvider(RttAccessTokenSource("refresh-secret", transport), transport, onResponse)

    @Test
    fun exchangeThenDataCall_carryTheRightBearers() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(200, tokenBody("ACCESS-1")), HttpResult(204, ""))
        exchangingProvider(transport).departureBoard(waterloo, Instant.parse("2026-12-07T14:00:00Z"))
        assertEquals(listOf("/api/get_access_token", "/gb-nr/location"),
            transport.requests.map { java.net.URI(it.first).path })
        assertEquals("Bearer refresh-secret", transport.requests[0].second["Authorization"])
        assertEquals("Bearer ACCESS-1", transport.requests[1].second["Authorization"])
    }

    @Test
    fun a401_triggersExactlyOneReExchangeAndOneRetry() = runBlocking<Unit> {
        val transport = ScriptedTransport(
            HttpResult(200, tokenBody("ACCESS-1")), HttpResult(401, ""),
            HttpResult(200, tokenBody("ACCESS-2")), HttpResult(200, fixture("gb-nr-service.json")))
        val service = exchangingProvider(transport).serviceDetails("gb-nr:L01525:2026-09-13", LocalDate.of(2026, 9, 13))
        assertEquals("gb-nr:L01525:2026-09-13", service.id)
        assertEquals(4, transport.requests.size)
        assertEquals("Bearer ACCESS-2", transport.requests[3].second["Authorization"])
    }

    @Test
    fun aSecond401_isHttp401WithNoFurtherRetry() {
        val transport = ScriptedTransport(
            HttpResult(200, tokenBody("ACCESS-1")), HttpResult(401, ""),
            HttpResult(200, tokenBody("ACCESS-2")), HttpResult(401, ""))
        val error = thrown { exchangingProvider(transport).serviceDetails("x", LocalDate.of(2026, 9, 13)) }
        assertTrue("got $error", error is ProviderError.Http && error.code == 401)
        assertEquals(4, transport.requests.size)
    }

    @Test
    fun aStaticToken_isNeverRetriedOn401() {
        val transport = ScriptedTransport(HttpResult(401, ""))
        val error = thrown { RttProvider("token", transport).serviceDetails("x", LocalDate.of(2026, 9, 13)) }
        assertTrue(error is ProviderError.Http)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun a429_isNotRetriedAndItsHeadersReachTheObserver() {
        val seen = mutableListOf<RttResponseInfo>()
        val transport = ScriptedTransport(
            HttpResult(200, tokenBody("ACCESS-1")),
            HttpResult(429, "", mapOf("retry-after" to "30", "x-ratelimit-remaining-minute" to "0")))
        val error = thrown { exchangingProvider(transport) { seen.add(it) }.serviceDetails("x", LocalDate.of(2026, 9, 13)) }
        assertTrue(error is ProviderError.Http && error.code == 429)
        assertEquals(2, transport.requests.size)
        assertEquals("30", seen.last().headers["retry-after"])
    }
```

- [ ] **Step 6: Run to verify failure:** `./gradlew :app:testDebugUnitTest --tests '*RttProviderTest' --offline`. Expected: compile FAILS (`RttProvider(tokens, …)`).

- [ ] **Step 7: Implement Android.** In `RttProvider.kt` change the class header to:

```kotlin
class RttProvider(
    private val tokens: AccessTokenSource,
    private val transport: HttpTransport = HttpUrlConnectionTransport(),
    private val onResponse: ((RttResponseInfo) -> Unit)? = null
) : TrainDataProvider {

    /** A fixed bearer token that is never refreshed. */
    constructor(
        accessToken: String,
        transport: HttpTransport = HttpUrlConnectionTransport(),
        onResponse: ((RttResponseInfo) -> Unit)? = null
    ) : this(StaticAccessToken(accessToken), transport, onResponse)
```

and replace `getJson` with:

```kotlin
    private suspend fun getJson(path: String, query: Map<String, String>): JSONObject? {
        val qs = query.entries.joinToString("&") { (k, v) -> "$k=${java.net.URLEncoder.encode(v, "UTF-8")}" }
        var token = tokens.token()
        var result = send(path, qs, token)
        if (result.status == 401 && tokens.invalidate(token)) {
            token = tokens.token()
            result = send(path, qs, token)
        }
        return decode(result)
    }

    /** One HTTP round trip. Only IOException is caught, so CancellationException propagates unchanged. */
    private suspend fun send(path: String, qs: String, token: String): HttpResult {
        val result = try {
            transport.get("$baseUrl$path?$qs", mapOf("Authorization" to "Bearer $token", "Accept" to "application/json"))
        } catch (e: IOException) {
            throw ProviderError.Network(e.message ?: "I/O failure", e)
        }
        onResponse?.invoke(RttResponseInfo(path, result.status, result.headers))
        return result
    }

    /** Returns null for HTTP 204. */
    private fun decode(result: HttpResult): JSONObject? {
        if (result.status == 204) return null
        if (result.status !in 200..299) throw ProviderError.Http(result.status)
        if (result.body.isBlank()) throw ProviderError.Malformed("empty response body")
        return try { JSONObject(result.body) } catch (e: JSONException) {
            throw ProviderError.Malformed("invalid JSON: ${e.message}", e)
        }
    }
```

In Android `AppEnvironment.build` add `import com.trainalarm.app.provider.RttAccessTokenSource` and replace `token?.let { RttProvider(it) }` with `token?.let { RttProvider(RttAccessTokenSource(it)) }`; update the `RttToken.kt` comment to say the value is the long-life refresh token.

- [ ] **Step 8: Run Android** `--tests '*RttProviderTest'`, then the whole `:app:testDebugUnitTest`, then `./gradlew assembleDebug --offline` (the composition root must compile), then `./gradlew --stop`. Expected: PASS and BUILD SUCCESSFUL. Also build iOS for the simulator once (`xcodebuild build -scheme TrainAlarm -destination …`) and run `xcrun simctl shutdown all`.

- [ ] **Step 9: Commit.**

```bash
git add ios/Sources ios/Tests android/app/src
git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"   # must print 0
git commit -m "Feature: Use the access-token exchange for RTT data calls" -m "A 401 re-exchanges once and retries once; 429 is surfaced and not retried." -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 7: Field log core (line formats, redaction, rotating file store)

Design note (differs slightly from spec §4.5, same lines and seams): no sink is added to `JourneyTracker` or `RttProvider` themselves. The log is fed by decorators and callbacks at the existing injected seams (Task 8), which leaves the tracker's initialiser and its large test surface untouched. The log code lives in the App layer (the composition layer), so the layer rule "Tracking and Providers do not depend on each other" is not touched.

**Files:**
- Create: `ios/Sources/TrainAlarm/App/FieldLog.swift`, `ios/Sources/TrainAlarm/App/FieldLogFormat.swift`, `ios/Tests/TrainAlarmTests/App/FieldLogTests.swift`
- Create: `android/app/src/main/java/com/trainalarm/app/fieldlog/FieldLog.kt`, `.../fieldlog/FieldLogFormat.kt`, `android/app/src/test/java/com/trainalarm/app/fieldlog/FieldLogTest.kt`

**Interfaces:**
- Consumes: `RttResponseInfo` (Task 1), `TrackerEvent`, `FailureKind`, `LocationFix`, `ProviderError`.
- Produces (both platforms): `FieldLogSink.log(line)`; `FieldLog(file, maxLines = 500, now)` implements it: every line is redacted, stamped with an ISO-8601 UTC time, appended to the file straight away, and when more than `maxLines` exist the oldest are dropped and the file rewritten; a new `FieldLog` on the same file reloads the newest `maxLines`; `contents()`, `clear()`. `FieldLogFormat`: pure builders `http(info)`, `event(tracker event)`, `fix(fix, now, maxAccuracy, maxAge)`, `providerError(error)`, `sanitize(text)`, `iso(date)`.

- [ ] **Step 1: Write the failing iOS tests** — `FieldLogTests.swift`:

```swift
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

    func testDelayIsWholeMinutesOrDashWhenUnknown() {
        XCTAssertEqual(FieldLogFormat.delay(eta: t0.addingTimeInterval(420), scheduled: t0), "7m")
        XCTAssertEqual(FieldLogFormat.delay(eta: t0.addingTimeInterval(-60), scheduled: t0), "-1m")
        XCTAssertEqual(FieldLogFormat.delay(eta: nil, scheduled: t0), "-")
        XCTAssertEqual(FieldLogFormat.delay(eta: t0, scheduled: nil), "-")
    }

    func testProviderErrorNames() {
        XCTAssertEqual(FieldLogFormat.providerError(ProviderError.http(400)), "http(400)")
        XCTAssertEqual(FieldLogFormat.providerError(ProviderError.network("x")), "network")
        XCTAssertEqual(FieldLogFormat.providerError(ProviderError.malformed("x")), "malformed")
        XCTAssertEqual(FieldLogFormat.providerError(URLError(.badURL)), "other")
    }
}
```

The fix line deliberately has **no latitude or longitude** (spec §4.5: no position is ever logged).

- [ ] **Step 2: Run to verify failure.** `cd ios && xcodegen generate && xcodebuild test -scheme TrainAlarm -destination "platform=iOS Simulator,name=<iPhone>" -only-testing:TrainAlarmTests/FieldLogTests`. Expected: compile FAILS (`FieldLog`, `FieldLogFormat`).

- [ ] **Step 3: Implement iOS** — `FieldLogFormat.swift`:

```swift
import Foundation

/// Pure builders for field-log lines. No token, no URL query and no position ever goes into a line (spec §4.5).
enum FieldLogFormat {
    static func iso(_ date: Date?) -> String {
        guard let date else { return "-" }
        return ISO8601DateFormatter().string(from: date)
    }

    /// Whole minutes late (negative means early): "7m", or "-" when either time is unknown.
    static func delay(eta: Date?, scheduled: Date?) -> String {
        guard let eta, let scheduled else { return "-" }
        return "\(Int((eta.timeIntervalSince(scheduled) / 60).rounded()))m"
    }

    static func http(_ info: RttResponseInfo) -> String {
        func header(_ name: String) -> String { info.headers[name] ?? "-" }
        return "http path=\(info.path) status=\(info.status) rl-min=\(header("x-ratelimit-remaining-minute"))"
            + " rl-hour=\(header("x-ratelimit-remaining-hour")) rl-day=\(header("x-ratelimit-remaining-day"))"
            + " rl-week=\(header("x-ratelimit-remaining-week")) retry-after=\(header("retry-after"))"
    }

    static func failure(_ kind: FailureKind) -> String {
        switch kind {
        case .network: return "network"
        case .http(let code): return "http(\(code))"
        case .malformed: return "malformed"
        case .other: return "other"
        }
    }

    static func providerError(_ error: Error) -> String {
        guard let error = error as? ProviderError else { return "other" }
        switch error {
        case .network: return "network"
        case .http(let code): return "http(\(code))"
        case .malformed: return "malformed"
        case .notImplemented: return "notImplemented"
        }
    }

    static func event(_ event: TrackerEvent) -> String {
        switch event {
        case let .etaChanged(old, new, fireAt):
            return "event etaChanged old=\(iso(old)) new=\(iso(new)) fireAt=\(iso(fireAt))"
        case let .destinationLost(at): return "event destinationLost at=\(iso(at))"
        case let .serviceCancelled(at): return "event serviceCancelled at=\(iso(at))"
        case let .destinationRestored(newEta): return "event destinationRestored newEta=\(iso(newEta))"
        case let .feedLost(lastGoodAt, kind): return "event feedLost lastGood=\(iso(lastGoodAt)) kind=\(failure(kind))"
        case let .etaEstimated(eta, source, staleness, rescheduled):
            let name = source == .gpsPace ? "gpsPace" : "lastKnownTrajectory"
            return "event etaEstimated eta=\(iso(eta)) source=\(name) staleness=\(Int(staleness))s rescheduled=\(rescheduled)"
        case let .feedRecovered(outage, freshEta, delta):
            return "event feedRecovered outage=\(Int(outage))s freshEta=\(iso(freshEta)) delta=\(delta.map { "\(Int($0))s" } ?? "-")"
        case let .alarmSchedulingFailed(fireAt, message): return "event alarmSchedulingFailed fireAt=\(iso(fireAt)) message=\(message)"
        case let .arrived(at): return "event arrived at=\(iso(at))"
        }
    }

    /// Accuracy and age only: the position itself is never logged.
    static func fix(_ fix: LocationFix?, now: Date, maxAccuracy: Double, maxAge: TimeInterval) -> String {
        guard let fix else { return "fix none" }
        let age = now.timeIntervalSince(fix.timestamp)
        let usable = fix.accuracy <= maxAccuracy && age <= maxAge
        return "fix accuracy=\(Int(fix.accuracy))m age=\(Int(age))s usable=\(usable)"
    }

    /// Defence in depth: removes anything that looks like a token, a bearer header or a URL query, and any line break.
    static func sanitize(_ text: String) -> String {
        var result = text.replacingOccurrences(of: "\r", with: " ").replacingOccurrences(of: "\n", with: " ")
        for (pattern, replacement) in [
            (#"Bearer\s+\S+"#, "Bearer [token]"),
            (#"eyJ[A-Za-z0-9_-]{5,}(\.[A-Za-z0-9_-]+){0,2}"#, "[token]"),
            (#"\?\S*"#, "[query]"),
        ] {
            result = result.replacingOccurrences(of: pattern, with: replacement, options: .regularExpression)
        }
        return result
    }
}
```

`FieldLog.swift`:

```swift
import Foundation

/// Where field-test lines go.
protocol FieldLogSink: Sendable {
    func log(_ line: String)
}

/// Append-through, rotating text log for the field test (spec §4.5). Debug builds only: release builds never create one.
final class FieldLog: FieldLogSink, @unchecked Sendable {
    let fileURL: URL
    private let maxLines: Int
    private let now: () -> Date
    private let lock = NSLock()
    private var lines: [String]

    init(fileURL: URL, maxLines: Int = 500, now: @escaping () -> Date = { Date() }) {
        self.fileURL = fileURL
        self.maxLines = maxLines
        self.now = now
        let existing = (try? String(contentsOf: fileURL, encoding: .utf8)) ?? ""
        lines = Array(existing.split(separator: "\n").map(String.init).suffix(maxLines))
    }

    /// `Documents/field-log.txt`, so the Files app and the share sheet can reach it.
    static func makeDefault() -> FieldLog {
        let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        return FieldLog(fileURL: documents.appendingPathComponent("field-log.txt"))
    }

    func log(_ line: String) {
        lock.lock(); defer { lock.unlock() }
        let stamped = "\(FieldLogFormat.iso(now())) \(FieldLogFormat.sanitize(line))"
        lines.append(stamped)
        if lines.count > maxLines {
            lines.removeFirst(lines.count - maxLines)
            try? (lines.joined(separator: "\n") + "\n").write(to: fileURL, atomically: true, encoding: .utf8)
        } else {
            append(stamped + "\n")
        }
    }

    func contents() -> String {
        lock.lock(); defer { lock.unlock() }
        return lines.joined(separator: "\n")
    }

    func clear() {
        lock.lock(); defer { lock.unlock() }
        lines.removeAll()
        try? "".write(to: fileURL, atomically: true, encoding: .utf8)
    }

    private func append(_ text: String) {
        if !FileManager.default.fileExists(atPath: fileURL.path) { FileManager.default.createFile(atPath: fileURL.path, contents: nil) }
        guard let handle = try? FileHandle(forWritingTo: fileURL) else { return }
        defer { try? handle.close() }
        _ = try? handle.seekToEnd()
        try? handle.write(contentsOf: Data(text.utf8))
    }
}
```

- [ ] **Step 4: Run the iOS tests** (Step 2 command). Expected: PASS (11 tests). If `testLinesSurviveARestart` fails on the 21-character timestamp prefix (`2026-12-07T14:33:27Z ` is 21 characters), fix the test's `dropFirst`, not the format.

- [ ] **Step 5: Write the failing Android tests** — `FieldLogTest.kt`:

```kotlin
package com.trainalarm.app.fieldlog

import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.RttResponseInfo
import com.trainalarm.app.tracking.EtaSource
import com.trainalarm.app.tracking.FailureKind
import com.trainalarm.app.tracking.LocationFix
import com.trainalarm.app.tracking.TrackerEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.Instant

class FieldLogTest {
    @get:Rule val folder = TemporaryFolder()
    private val t0 = Instant.parse("2026-12-07T14:33:27Z")
    private fun file() = File(folder.root, "field-log.txt")
    private fun makeLog(max: Int = 500) = FieldLog(file(), max) { t0 }
    private fun fileLines() = file().readText().split("\n").filter { it.isNotEmpty() }

    @Test fun appendsStampedLinesToTheFileImmediately() {
        makeLog().log("poll ok id=x stops=3")
        assertEquals(listOf("2026-12-07T14:33:27Z poll ok id=x stops=3"), fileLines())
    }

    @Test fun rotation_keepsTheNewestLines() {
        val log = makeLog(500)
        for (i in 1..505) log.log("line $i")
        val lines = fileLines()
        assertEquals(500, lines.size)
        assertTrue(lines.first().endsWith("line 6"))
        assertTrue(lines.last().endsWith("line 505"))
    }

    @Test fun lines_surviveARestart() {
        val first = makeLog(3)
        for (i in 1..4) first.log("line $i")
        val second = makeLog(3)
        second.log("line 5")
        assertEquals(listOf("line 3", "line 4", "line 5"), fileLines().map { it.drop(21) })
        assertEquals(3, second.contents().split("\n").size)
    }

    @Test fun neverWritesATokenABearerOrAQueryString() {
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4In0.c2lnbmF0dXJl"
        makeLog().log("failed https://data.rtt.io/gb-nr/location?code=KGX&timeFrom=2026 with Bearer $jwt and $jwt")
        val text = file().readText()
        assertFalse(text.contains("eyJ")); assertFalse(text.contains("code=KGX")); assertFalse(text.contains("timeFrom"))
        assertEquals(1, fileLines().size)
    }

    @Test fun aNewlineInsideALine_doesNotSplitIt() {
        makeLog().log("a\nb\r\nc")
        assertEquals(1, fileLines().size)
    }

    @Test fun clear_emptiesTheFile() {
        val log = makeLog(); log.log("x"); log.clear()
        assertEquals("", log.contents()); assertEquals("", file().readText())
    }

    @Test fun httpLine_hasStatusAndRemainingCountsAndNothingElse() {
        val info = RttResponseInfo("/gb-nr/service", 200, mapOf(
            "x-ratelimit-remaining-minute" to "7", "x-ratelimit-remaining-hour" to "97", "x-ratelimit-remaining-day" to "997",
            "x-ratelimit-remaining-week" to "9997", "set-cookie" to "secret", "authorization" to "Bearer nope"))
        assertEquals("http path=/gb-nr/service status=200 rl-min=7 rl-hour=97 rl-day=997 rl-week=9997 retry-after=-", FieldLogFormat.http(info))
    }

    @Test fun eventLines_coverEveryTrackerEvent() {
        val a = t0; val b = t0.plusSeconds(60)
        assertEquals("event etaChanged old=- new=2026-12-07T14:33:27Z fireAt=2026-12-07T14:34:27Z",
            FieldLogFormat.event(TrackerEvent.EtaChanged(null, a, b)))
        assertEquals("event feedLost lastGood=2026-12-07T14:33:27Z kind=http(429)",
            FieldLogFormat.event(TrackerEvent.FeedLost(a, FailureKind.Http(429))))
        assertEquals("event etaEstimated eta=2026-12-07T14:33:27Z source=gpsPace staleness=90s rescheduled=true",
            FieldLogFormat.event(TrackerEvent.EtaEstimated(a, EtaSource.GPS_PACE, 90.0, true)))
        assertEquals("event feedRecovered outage=120s freshEta=2026-12-07T14:33:27Z delta=-30s",
            FieldLogFormat.event(TrackerEvent.FeedRecovered(120.0, a, -30.0)))
        assertEquals("event arrived at=2026-12-07T14:33:27Z", FieldLogFormat.event(TrackerEvent.Arrived(a)))
        assertEquals("event destinationLost at=2026-12-07T14:33:27Z", FieldLogFormat.event(TrackerEvent.DestinationLost(a)))
        assertEquals("event serviceCancelled at=2026-12-07T14:33:27Z", FieldLogFormat.event(TrackerEvent.ServiceCancelled(a)))
        assertEquals("event destinationRestored newEta=-", FieldLogFormat.event(TrackerEvent.DestinationRestored(null)))
        assertEquals("event alarmSchedulingFailed fireAt=2026-12-07T14:34:27Z message=denied",
            FieldLogFormat.event(TrackerEvent.AlarmSchedulingFailed(b, "denied")))
    }

    @Test fun fixLine_showsAccuracyAgeAndUsability() {
        assertEquals("fix accuracy=12m age=3s usable=true",
            FieldLogFormat.fix(LocationFix(51.5, -0.1, t0.minusSeconds(3), 12.0), t0, 200.0, 135.0))
        assertEquals("fix accuracy=500m age=300s usable=false",
            FieldLogFormat.fix(LocationFix(51.5, -0.1, t0.minusSeconds(300), 500.0), t0, 200.0, 135.0))
        assertEquals("fix none", FieldLogFormat.fix(null, t0, 200.0, 135.0))
    }

    @Test fun delay_isWholeMinutesOrDashWhenUnknown() {
        assertEquals("7m", FieldLogFormat.delay(t0.plusSeconds(420), t0))
        assertEquals("-1m", FieldLogFormat.delay(t0.minusSeconds(60), t0))
        assertEquals("-", FieldLogFormat.delay(null, t0))
        assertEquals("-", FieldLogFormat.delay(t0, null))
    }

    @Test fun providerErrorNames() {
        assertEquals("http(400)", FieldLogFormat.providerError(ProviderError.Http(400)))
        assertEquals("network", FieldLogFormat.providerError(ProviderError.Network("x")))
        assertEquals("malformed", FieldLogFormat.providerError(ProviderError.Malformed("x")))
        assertEquals("other", FieldLogFormat.providerError(IOException("x")))
    }
}
```

- [ ] **Step 6: Run to verify failure:** `cd android && ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew :app:testDebugUnitTest --tests '*FieldLogTest' --offline`. Expected: compile FAILS.

- [ ] **Step 7: Implement Android.** `FieldLogFormat.kt`:

```kotlin
package com.trainalarm.app.fieldlog

import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.RttResponseInfo
import com.trainalarm.app.tracking.EtaSource
import com.trainalarm.app.tracking.FailureKind
import com.trainalarm.app.tracking.LocationFix
import com.trainalarm.app.tracking.TrackerEvent
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Pure builders for field-log lines. No token, no URL query and no position ever goes into a line (spec §4.5). */
object FieldLogFormat {
    fun iso(instant: Instant?): String = instant?.truncatedTo(ChronoUnit.SECONDS)?.toString() ?: "-"

    /** Whole minutes late (negative means early): "7m", or "-" when either time is unknown. */
    fun delay(eta: Instant?, scheduled: Instant?): String =
        if (eta == null || scheduled == null) "-" else "${Math.round(Duration.between(scheduled, eta).seconds / 60.0)}m"

    fun http(info: RttResponseInfo): String {
        fun header(name: String) = info.headers[name] ?: "-"
        return "http path=${info.path} status=${info.status} rl-min=${header("x-ratelimit-remaining-minute")}" +
            " rl-hour=${header("x-ratelimit-remaining-hour")} rl-day=${header("x-ratelimit-remaining-day")}" +
            " rl-week=${header("x-ratelimit-remaining-week")} retry-after=${header("retry-after")}"
    }

    fun failure(kind: FailureKind): String = when (kind) {
        FailureKind.Network -> "network"
        is FailureKind.Http -> "http(${kind.code})"
        FailureKind.Malformed -> "malformed"
        FailureKind.Other -> "other"
    }

    fun providerError(error: Throwable): String = when (error) {
        is ProviderError.Network -> "network"
        is ProviderError.Http -> "http(${error.code})"
        is ProviderError.Malformed -> "malformed"
        is ProviderError.NotImplemented -> "notImplemented"
        else -> "other"
    }

    fun event(event: TrackerEvent): String = when (event) {
        is TrackerEvent.EtaChanged -> "event etaChanged old=${iso(event.oldEta)} new=${iso(event.newEta)} fireAt=${iso(event.fireAt)}"
        is TrackerEvent.DestinationLost -> "event destinationLost at=${iso(event.at)}"
        is TrackerEvent.ServiceCancelled -> "event serviceCancelled at=${iso(event.at)}"
        is TrackerEvent.DestinationRestored -> "event destinationRestored newEta=${iso(event.newEta)}"
        is TrackerEvent.FeedLost -> "event feedLost lastGood=${iso(event.lastGoodAt)} kind=${failure(event.kind)}"
        is TrackerEvent.EtaEstimated -> {
            val name = if (event.source == EtaSource.GPS_PACE) "gpsPace" else "lastKnownTrajectory"
            "event etaEstimated eta=${iso(event.eta)} source=$name staleness=${event.staleness.toInt()}s rescheduled=${event.rescheduled}"
        }
        is TrackerEvent.FeedRecovered ->
            "event feedRecovered outage=${event.outage.toInt()}s freshEta=${iso(event.freshEta)} delta=${event.deltaFromFallback?.let { "${it.toInt()}s" } ?: "-"}"
        is TrackerEvent.AlarmSchedulingFailed -> "event alarmSchedulingFailed fireAt=${iso(event.fireAt)} message=${event.message}"
        is TrackerEvent.Arrived -> "event arrived at=${iso(event.at)}"
    }

    /** Accuracy and age only: the position itself is never logged. */
    fun fix(fix: LocationFix?, now: Instant, maxAccuracy: Double, maxAgeSeconds: Double): String {
        if (fix == null) return "fix none"
        val age = Duration.between(fix.timestamp, now).seconds
        val usable = fix.accuracy <= maxAccuracy && age <= maxAgeSeconds
        return "fix accuracy=${fix.accuracy.toInt()}m age=${age}s usable=$usable"
    }

    private val redactions = listOf(
        Regex("""Bearer\s+\S+""") to "Bearer [token]",
        Regex("""eyJ[A-Za-z0-9_-]{5,}(\.[A-Za-z0-9_-]+){0,2}""") to "[token]",
        Regex("""\?\S*""") to "[query]"
    )

    /** Defence in depth: removes anything that looks like a token, a bearer header or a URL query, and any line break. */
    fun sanitize(text: String): String =
        redactions.fold(text.replace("\r", " ").replace("\n", " ")) { acc, (regex, replacement) -> regex.replace(acc, replacement) }
}
```

`FieldLog.kt`:

```kotlin
package com.trainalarm.app.fieldlog

import java.io.File
import java.time.Instant

/** Where field-test lines go. */
interface FieldLogSink {
    fun log(line: String)
}

/** Append-through, rotating text log for the field test (spec §4.5). Debug builds only create one. */
class FieldLog(
    val file: File,
    private val maxLines: Int = 500,
    private val now: () -> Instant = { Instant.now() }
) : FieldLogSink {
    private val lines = ArrayDeque<String>()

    init {
        if (file.exists()) file.readLines().filter { it.isNotEmpty() }.takeLast(maxLines).forEach { lines.addLast(it) }
    }

    @Synchronized
    override fun log(line: String) {
        val stamped = "${FieldLogFormat.iso(now())} ${FieldLogFormat.sanitize(line)}"
        lines.addLast(stamped)
        if (lines.size > maxLines) {
            while (lines.size > maxLines) lines.removeFirst()
            file.writeText(lines.joinToString("\n", postfix = "\n"))
        } else {
            file.appendText(stamped + "\n")
        }
    }

    @Synchronized fun contents(): String = lines.joinToString("\n")

    @Synchronized
    fun clear() {
        lines.clear()
        file.writeText("")
    }
}
```

- [ ] **Step 8: Run the Android tests** (Step 6 command), then `./gradlew :app:testDebugUnitTest --offline`, then `./gradlew --stop`. Expected: PASS.

- [ ] **Step 9: Commit.**

```bash
git add ios/Sources ios/Tests android/app/src
git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"   # test files hold one fake JWT-like string; the count must be 2 (iOS + Android tests), nothing else
git commit -m "Feature: Add the debug field log core" -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

(The two fake `eyJ…` strings in the redaction tests are intentionally fake and are the only matches allowed.)

---

### Task 8: Wire the field log in (provider, poll results, fixes, alarm calls, tracker events, tz-suspect)

**Files:**
- Create: `ios/Sources/TrainAlarm/App/FieldLogDecorators.swift`, `ios/Tests/TrainAlarmTests/App/FieldLogDecoratorTests.swift`
- Modify: `ios/Sources/TrainAlarm/Providers/RttProvider.swift` (`onNote`, tz-suspect, `RttMapper.timesLookShifted`), `ios/Sources/TrainAlarm/App/SessionModel.swift` (`onTrackerEvent`), `ios/Sources/TrainAlarm/App/AppEnvironment.swift`
- Modify tests: `RttProviderTests.swift`, `RttMapperTests.swift`, `SessionModelTests.swift`
- Create: `android/app/src/main/java/com/trainalarm/app/fieldlog/FieldLogDecorators.kt`, `android/app/src/test/java/com/trainalarm/app/fieldlog/FieldLogDecoratorTest.kt`, `android/app/src/debug/java/com/trainalarm/app/fieldlog/FieldLogEntry.kt`, `android/app/src/release/java/com/trainalarm/app/fieldlog/FieldLogEntry.kt`
- Modify: `RttProvider.kt`, `SessionModel.kt`, `AppEnvironment.kt`; tests `RttProviderTest.kt`, `RttMapperTest.kt`, `SessionModelTest.kt`

**Interfaces:**
- Consumes: Task 7's `FieldLogSink`, `FieldLog`, `FieldLogFormat`; Task 1's `RttResponseInfo`/`onResponse`; Task 6's `RttProvider(tokens:…)`.
- Produces: `RttProvider` gets `onNote` (free-text diagnostic notes; used for `tz-suspect …`); `RttMapper.timesLookShifted(times, from, to)`; `SessionModel(…, onTrackerEvent:)` called for **every** event, before the phase guard; decorators `LoggingProvider`, `LoggingLocationSource`, `LoggingScheduler`. Line formats: `poll ok id=<id> stops=<n>` (plus ` dest=<crs> eta=<iso> sched=<iso> delay=<n>m` once a board request has named the destination: the provider remembers the `callingAt` of the latest board call, so the log shows the live and timetable arrival at the destination on **every** poll, not only when the ETA changes), `poll failed id=<id> kind=<kind>`, `board ok station=<crs> services=<n>`, `board failed station=<crs> kind=<kind>`, `fix …` (Task 7), `alarm schedule fireAt=<iso>`, `alarm schedule-failed fireAt=<iso> error=<error type name>`, `alarm cancel`, `tz-suspect board=<crs> times=<n> window=<iso>/<iso>`. A cancelled call is never logged as a failure.
- Android debug gating: `FieldLogEntry.create(context): FieldLogSink?` returns a `FieldLog` in `src/debug` and `null` in `src/release`. iOS: the log is created only inside `#if DEBUG`.

- [ ] **Step 1: Write the failing iOS tests.** `FieldLogDecoratorTests.swift`:

```swift
import XCTest
@testable import TrainAlarm

final class RecordingSink: FieldLogSink, @unchecked Sendable {
    private let lock = NSLock()
    private var stored: [String] = []
    func log(_ line: String) { lock.lock(); stored.append(line); lock.unlock() }
    var lines: [String] { lock.lock(); defer { lock.unlock() }; return stored }
}

private struct StubProvider: TrainDataProvider {
    var board: Result<[Service], Error> = .success([])
    var details: Result<Service, Error> = .failure(ProviderError.http(400))
    func searchStations(query: String) async throws -> [Station] { [] }
    func departureBoard(station: Station, from: Date, callingAt: Station?) async throws -> [Service] { try board.get() }
    func serviceDetails(serviceId: String, date: Date) async throws -> Service { try details.get() }
}

private struct StubScheduler: AlarmScheduler {
    var error: Error?
    func schedule(fireAt: Date) async throws { if let error { throw error } }
    func cancel() async {}
}

private struct StubLocation: LocationSource {
    var fix: LocationFix?
    func latestFix() -> LocationFix? { fix }
}

final class FieldLogDecoratorTests: XCTestCase {
    private let station = Station(id: "KGX", name: "London Kings Cross", latitude: 51.53, longitude: -0.12)
    private let t0 = ISO8601DateFormatter().date(from: "2026-12-07T14:33:27Z")!

    func testProviderLogsPollSuccessAndFailureByKindOnly() async throws {
        let sink = RecordingSink()
        let service = ServiceBuilder.happyPath()
        let ok = LoggingProvider(base: StubProvider(details: .success(service)), log: sink)
        _ = try await ok.serviceDetails(serviceId: service.id, date: t0)
        let bad = LoggingProvider(base: StubProvider(details: .failure(ProviderError.http(400))), log: sink)
        _ = try? await bad.serviceDetails(serviceId: "gb-nr:G1:2026-12-07", date: t0)
        XCTAssertEqual(sink.lines, ["poll ok id=\(service.id) stops=\(service.journey.stops.count)",
                                    "poll failed id=gb-nr:G1:2026-12-07 kind=http(400)"])
    }

    func testProviderLogsBoardResultsAndNeverLogsACancellation() async throws {
        let sink = RecordingSink()
        let ok = LoggingProvider(base: StubProvider(board: .success([ServiceBuilder.happyPath()])), log: sink)
        _ = try await ok.departureBoard(station: station, from: t0, callingAt: nil)
        let failing = LoggingProvider(base: StubProvider(board: .failure(ProviderError.network("down"))), log: sink)
        _ = try? await failing.departureBoard(station: station, from: t0, callingAt: nil)
        let cancelled = LoggingProvider(base: StubProvider(board: .failure(CancellationError())), log: sink)
        do { _ = try await cancelled.departureBoard(station: station, from: t0, callingAt: nil); XCTFail("must rethrow") }
        catch is CancellationError {}
        XCTAssertEqual(sink.lines, ["board ok station=KGX services=1", "board failed station=KGX kind=network"])
    }

    func testPollLineCarriesTheDestinationEtaAndDelayOnceABoardNamedIt() async throws {
        let sink = RecordingSink()
        let service = ServiceBuilder.happyPath()
        let destination = try XCTUnwrap(service.journey.stops.last)
        let provider = LoggingProvider(base: StubProvider(board: .success([service]), details: .success(service)), log: sink)
        _ = try await provider.serviceDetails(serviceId: service.id, date: t0)               // no board yet: no destination part
        _ = try await provider.departureBoard(station: station, from: t0, callingAt: destination.station)
        _ = try await provider.serviceDetails(serviceId: service.id, date: t0)
        XCTAssertEqual(sink.lines[0], "poll ok id=\(service.id) stops=\(service.journey.stops.count)")
        let line = sink.lines[2]
        XCTAssertTrue(line.hasPrefix("poll ok id=\(service.id) stops=\(service.journey.stops.count) dest=\(destination.station.id) eta="), line)
        XCTAssertTrue(line.contains(" sched=\(FieldLogFormat.iso(destination.scheduledArrival)) delay="), line)
    }

    func testSchedulerLogsScheduleCancelAndFailure() async {
        let sink = RecordingSink()
        let good = LoggingScheduler(base: StubScheduler(), log: sink)
        try? await good.schedule(fireAt: t0)
        await good.cancel()
        let refusing = LoggingScheduler(base: StubScheduler(error: ProviderError.http(1)), log: sink)
        do { try await refusing.schedule(fireAt: t0); XCTFail("must rethrow") } catch {}
        XCTAssertEqual(sink.lines, ["alarm schedule fireAt=2026-12-07T14:33:27Z", "alarm cancel",
                                    "alarm schedule-failed fireAt=2026-12-07T14:33:27Z error=ProviderError"])
    }

    func testLocationLogsAccuracyAndAgeNeverThePosition() {
        let sink = RecordingSink()
        let fix = LocationFix(latitude: 51.5, longitude: -0.1, timestamp: t0.addingTimeInterval(-3), accuracy: 12)
        let source = LoggingLocationSource(base: StubLocation(fix: fix), log: sink, now: { self.t0 })
        XCTAssertEqual(source.latestFix(), fix)
        XCTAssertEqual(sink.lines, ["fix accuracy=12m age=3s usable=true"])
        XCTAssertFalse(sink.lines[0].contains("51.5"))
    }
}
```

Add to `RttMapperTests`:

```swift
    func testTimesLookShiftedWhenFewerThanHalfFallInsideTheWindow() {
        let from = ISO8601DateFormatter().date(from: "2026-12-07T14:36:41Z")!
        let to = from.addingTimeInterval(3600)
        let inside = [10, 20, 40].map { from.addingTimeInterval(Double($0) * 60) }
        let early = [-70, -80, -90, 30].map { from.addingTimeInterval(Double($0) * 60) }
        XCTAssertFalse(RttMapper.timesLookShifted(inside, from: from, to: to))
        XCTAssertTrue(RttMapper.timesLookShifted(early, from: from, to: to))      // only 1 of 4 inside: suspect
        XCTAssertFalse(RttMapper.timesLookShifted(Array(early.prefix(2)), from: from, to: to))   // fewer than 3 times: never suspect
        XCTAssertFalse(RttMapper.timesLookShifted([from.addingTimeInterval(-20 * 60)] + inside, from: from, to: to))   // a delayed train only
    }

    func testTheLiveBoardIsFlaggedWhenEveryTimeIsShiftedByAnHourEitherWay() throws {
        let json = try loadFixture("gb-nr-live-board")
        let window = try XCTUnwrap(json["query"] as? [String: Any])
        let from = try XCTUnwrap(RttMapper.parseTime(window["timeFrom"] as? String))
        let to = try XCTUnwrap(RttMapper.parseTime(window["timeTo"] as? String))
        let kgx = Station(id: "KGX", name: "London Kings Cross", latitude: 0, longitude: 0)
        let times = try (json["services"] as! [[String: Any]]).compactMap { row -> Date? in
            let stop = try RttMapper.serviceSummary(row, atStation: kgx).journey.stops.first
            return stop?.scheduledArrival ?? stop?.scheduledDeparture
        }
        XCTAssertEqual(times.count, 8)
        XCTAssertFalse(RttMapper.timesLookShifted(times, from: from, to: to))
        XCTAssertTrue(RttMapper.timesLookShifted(times.map { $0.addingTimeInterval(-3600) }, from: from, to: to))
        XCTAssertTrue(RttMapper.timesLookShifted(times.map { $0.addingTimeInterval(3600) }, from: from, to: to))
    }
```

Add to `RttProviderTests` (a board whose three services are two hours before the echoed window):

```swift
    private func boardBody(scheduled: String) -> Data {
        let service = "{\"scheduleMetadata\":{\"uniqueIdentity\":\"gb-nr:A:2026-12-07\"},\"temporalData\":{\"departure\":{\"scheduleAdvertised\":\"\(scheduled)\"}}}"
        return Data("{\"query\":{\"timeFrom\":\"2026-12-07T14:36:41+00:00\",\"timeTo\":\"2026-12-07T15:36:41+00:00\"},\"services\":[\(service),\(service),\(service)]}".utf8)
    }

    private func stubSession() -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StubURLProtocol.self]
        return URLSession(configuration: configuration)
    }

    func testABoardTwoHoursOutsideTheWindowRaisesATzSuspectNote() async throws {
        StubURLProtocol.script = [.response(status: 200, body: boardBody(scheduled: "2026-12-07T12:50:00Z"))]
        var notes: [String] = []
        let provider = RttProvider(accessToken: "t", session: stubSession(), onNote: { notes.append($0) })
        _ = try await provider.departureBoard(station: waterloo, from: Date())
        XCTAssertEqual(notes.count, 1)
        XCTAssertTrue(notes[0].hasPrefix("tz-suspect board=WAT times=3"))
    }

    func testABoardInsideTheWindowRaisesNoNote() async throws {
        StubURLProtocol.script = [.response(status: 200, body: boardBody(scheduled: "2026-12-07T15:10:00Z"))]
        var notes: [String] = []
        let provider = RttProvider(accessToken: "t", session: stubSession(), onNote: { notes.append($0) })
        _ = try await provider.departureBoard(station: waterloo, from: Date())
        XCTAssertTrue(notes.isEmpty)
    }
```

For the hook, in `SessionModelTests.swift` give `makeHarness` a pass-through parameter: change its signature to `makeHarness(now: String = "07:00:00", onTrackerEvent: ((TrackerEvent) -> Void)? = nil)`, pass `onTrackerEvent: onTrackerEvent` as the last argument of the `SessionModel(...)` call inside it, then add:

```swift
    func testEveryTrackerEventIsReportedToTheHookEvenWhenTheModelIgnoresIt() async throws {
        var seen: [TrackerEvent] = []
        let h = try makeHarness(onTrackerEvent: { seen.append($0) })
        let event = TrackerEvent.destinationLost(at: ServiceBuilder.time("07:10:00"))
        await h.model.handle(event)          // phase is .selecting: the model ignores it, the hook still sees it
        XCTAssertEqual(seen, [event])
    }
```

- [ ] **Step 2: Run to verify failure.** iOS `xcodebuild test … -only-testing:TrainAlarmTests/FieldLogDecoratorTests -only-testing:TrainAlarmTests/RttMapperTests -only-testing:TrainAlarmTests/RttProviderTests -only-testing:TrainAlarmTests/SessionModelTests`. Expected: compile FAILS (`LoggingProvider`, `onNote`, `timesLookShifted`, `onTrackerEvent`).

- [ ] **Step 3: Implement iOS.**

`FieldLogDecorators.swift`:

```swift
import Foundation

/// The destination named by the latest board request, so a poll can report the arrival at it.
final class DestinationMemory: @unchecked Sendable {
    private let lock = NSLock()
    private var stored: String?
    var destination: String? { lock.lock(); defer { lock.unlock() }; return stored }
    func set(_ id: String) { lock.lock(); stored = id; lock.unlock() }
}

/// Logs each provider call's outcome: kind only, never a message or a URL (spec §4.5). A cancellation is not logged.
struct LoggingProvider: TrainDataProvider {
    let base: TrainDataProvider
    let log: FieldLogSink
    private let memory = DestinationMemory()

    init(base: TrainDataProvider, log: FieldLogSink) {
        self.base = base
        self.log = log
    }

    func searchStations(query: String) async throws -> [Station] { try await base.searchStations(query: query) }

    func departureBoard(station: Station, from: Date, callingAt: Station?) async throws -> [Service] {
        if let callingAt { memory.set(callingAt.id) }
        do {
            let services = try await base.departureBoard(station: station, from: from, callingAt: callingAt)
            log.log("board ok station=\(station.id) services=\(services.count)")
            return services
        } catch {
            if !(error is CancellationError) { log.log("board failed station=\(station.id) kind=\(FieldLogFormat.providerError(error))") }
            throw error
        }
    }

    func serviceDetails(serviceId: String, date: Date) async throws -> Service {
        do {
            let service = try await base.serviceDetails(serviceId: serviceId, date: date)
            log.log(pollLine(serviceId, service))
            return service
        } catch {
            if !(error is CancellationError) { log.log("poll failed id=\(serviceId) kind=\(FieldLogFormat.providerError(error))") }
            throw error
        }
    }
}

extension LoggingProvider {
    /// `poll ok …`, plus the live and timetable arrival at the destination once a board has named one.
    fileprivate func pollLine(_ id: String, _ service: Service) -> String {
        var line = "poll ok id=\(id) stops=\(service.journey.stops.count)"
        if let destination = memory.destination, let stop = service.journey.stops.last(where: { $0.station.id == destination }) {
            line += " dest=\(destination) eta=\(FieldLogFormat.iso(stop.estimatedArrival)) sched=\(FieldLogFormat.iso(stop.scheduledArrival))"
            line += " delay=\(FieldLogFormat.delay(eta: stop.estimatedArrival, scheduled: stop.scheduledArrival))"
        }
        return line
    }
}

/// Logs every fix the tracker reads: accuracy, age and whether it is usable. Never the position.
struct LoggingLocationSource: LocationSource {
    let base: LocationSource
    let log: FieldLogSink
    var maxAccuracy: Double = TrackerConfig(leadTime: 0).maxFixAccuracy
    var maxAge: TimeInterval = TrackerConfig(leadTime: 0).maxFixAge
    var now: () -> Date = { Date() }

    func latestFix() -> LocationFix? {
        let fix = base.latestFix()
        log.log(FieldLogFormat.fix(fix, now: now(), maxAccuracy: maxAccuracy, maxAge: maxAge))
        return fix
    }
}

/// Logs each alarm call, including the OS refusing one.
struct LoggingScheduler: AlarmScheduler {
    let base: AlarmScheduler
    let log: FieldLogSink

    func schedule(fireAt: Date) async throws {
        do {
            try await base.schedule(fireAt: fireAt)
            log.log("alarm schedule fireAt=\(FieldLogFormat.iso(fireAt))")
        } catch {
            if !(error is CancellationError) {
                log.log("alarm schedule-failed fireAt=\(FieldLogFormat.iso(fireAt)) error=\(type(of: error))")
            }
            throw error
        }
    }

    func cancel() async {
        await base.cancel()
        log.log("alarm cancel")
    }
}
```

In `RttProvider.swift`: add `private let onNote: ((String) -> Void)?`; add `onNote: ((String) -> Void)? = nil` as the last parameter of **both** initialisers (the designated `init(tokens:session:onResponse:onNote:)` stores it; the convenience passes it through). Replace the last line of `departureBoard` (`return try services.map { … }`) with:

```swift
        let summaries = try services.map { try RttMapper.serviceSummary($0, atStation: station) }
        // Self-check (spec §4.3): the board echoes its window with an offset. If most times sit far outside it,
        // the offset-less times were probably read in the wrong timezone. Logged only; changes nothing.
        if let window = json["query"] as? [String: Any],
           let windowFrom = RttMapper.parseTime(window["timeFrom"] as? String),
           let windowTo = RttMapper.parseTime(window["timeTo"] as? String) {
            let times = summaries.compactMap { $0.journey.stops.first.flatMap { $0.scheduledArrival ?? $0.scheduledDeparture } }
            if RttMapper.timesLookShifted(times, from: windowFrom, to: windowTo) {
                let iso = ISO8601DateFormatter()
                onNote?("tz-suspect board=\(station.id) times=\(times.count) window=\(iso.string(from: windowFrom))/\(iso.string(from: windowTo))")
            }
        }
        return summaries
```

and add to `RttMapper`:

```swift
    /// True when fewer than half of a board's times fall inside the window RTT echoed (10 minutes of slack each side;
    /// needs 3 or more times). On the real 2026-12-07 board an unshifted board has 24 of 24 inside, and a one-hour
    /// shift either way leaves 5 or 3 of 24 inside. (A "most are outside" rule misses a one-hour shift: only 12 of 24.)
    static func timesLookShifted(_ times: [Date], from: Date, to: Date) -> Bool {
        guard times.count >= 3 else { return false }
        let slack: TimeInterval = 10 * 60
        let inside = times.filter { $0 >= from.addingTimeInterval(-slack) && $0 <= to.addingTimeInterval(slack) }
        return inside.count * 2 < times.count
    }
```

In `SessionModel.swift`: add `private let onTrackerEvent: ((TrackerEvent) -> Void)?`, add `onTrackerEvent: ((TrackerEvent) -> Void)? = nil` as the last `init` parameter (after `locationControl`), set `self.onTrackerEvent = onTrackerEvent`, and make the first line of `handle(_ event:)` `onTrackerEvent?(event)` (before the `guard`).

In `AppEnvironment.make`, replace the real-app block (from `let base: TrainDataProvider = …` to the `SessionModel(…)` call) with:

```swift
        #if DEBUG
        let fieldLog: FieldLogSink? = FieldLog.makeDefault()
        #else
        let fieldLog: FieldLogSink? = nil
        #endif
        let rtt = token.map { refresh in
            RttProvider(tokens: RttAccessTokenSource(refreshToken: refresh),
                        onResponse: { info in fieldLog?.log(FieldLogFormat.http(info)) },
                        onNote: { note in fieldLog?.log(note) })
        }
        var base: TrainDataProvider = rtt ?? UnavailableProvider()
        var locationSource: LocationSource = location
        var alarms: AlarmScheduler = AlarmKitScheduler(client: SystemAlarmKitClient())
        if let fieldLog {
            base = LoggingProvider(base: base, log: fieldLog)
            locationSource = LoggingLocationSource(base: location, log: fieldLog)
            alarms = LoggingScheduler(base: alarms, log: fieldLog)
        }
        let model = SessionModel(
            provider: DirectoryBackedProvider(base: base, directory: directory),
            scheduler: alarms, directory: directory, location: locationSource,
            clock: clock, permissions: SystemPermissions(), settings: settings, locationControl: location,
            onTrackerEvent: fieldLog.map { sink in { event in sink.log(FieldLogFormat.event(event)) } })
```

(Keep the final `return AppEnvironment(model: model, …)` unchanged.)

- [ ] **Step 4: Run the four iOS test classes, then the full iOS suite.** Expected: PASS. Then build once for the simulator and run `xcrun simctl shutdown all`.

- [ ] **Step 5: Write the failing Android tests.** `FieldLogDecoratorTest.kt`:

```kotlin
package com.trainalarm.app.fieldlog

import com.trainalarm.app.alarm.AlarmScheduler
import com.trainalarm.app.model.Service
import com.trainalarm.app.model.Station
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.TrainDataProvider
import com.trainalarm.app.tracking.LocationFix
import com.trainalarm.app.tracking.LocationSource
import com.trainalarm.app.tracking.ServiceBuilder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException

private class RecordingSink : FieldLogSink {
    val lines = mutableListOf<String>()
    override fun log(line: String) { lines.add(line) }
}

private class StubProvider(
    private val board: () -> List<Service> = { emptyList() },
    private val details: () -> Service = { throw ProviderError.Http(400) }
) : TrainDataProvider {
    override suspend fun searchStations(query: String): List<Station> = emptyList()
    override suspend fun departureBoard(station: Station, from: Instant, callingAt: Station?): List<Service> = board()
    override suspend fun serviceDetails(serviceId: String, date: LocalDate): Service = details()
}

private class StubScheduler(private val error: Throwable? = null) : AlarmScheduler {
    override suspend fun schedule(fireAt: Instant) { error?.let { throw it } }
    override suspend fun cancel() {}
}

class FieldLogDecoratorTest {
    private val station = Station("KGX", "London Kings Cross", 51.53, -0.12)
    private val t0 = Instant.parse("2026-12-07T14:33:27Z")

    @Test fun provider_logsPollSuccessAndFailureByKindOnly() = runBlocking<Unit> {
        val sink = RecordingSink()
        val service = ServiceBuilder.happyPath()
        LoggingProvider(StubProvider(details = { service }), sink).serviceDetails(service.id, LocalDate.of(2026, 12, 7))
        runCatching { LoggingProvider(StubProvider(details = { throw ProviderError.Http(400) }), sink).serviceDetails("gb-nr:G1:2026-12-07", LocalDate.of(2026, 12, 7)) }
        assertEquals(listOf("poll ok id=${service.id} stops=${service.journey.stops.size}", "poll failed id=gb-nr:G1:2026-12-07 kind=http(400)"), sink.lines)
    }

    @Test fun provider_logsBoardResultsAndNeverLogsACancellation() = runBlocking<Unit> {
        val sink = RecordingSink()
        LoggingProvider(StubProvider(board = { listOf(ServiceBuilder.happyPath()) }), sink).departureBoard(station, t0, null)
        runCatching { LoggingProvider(StubProvider(board = { throw ProviderError.Network("down") }), sink).departureBoard(station, t0, null) }
        try {
            LoggingProvider(StubProvider(board = { throw CancellationException("stop") }), sink).departureBoard(station, t0, null)
            fail("must rethrow")
        } catch (e: CancellationException) { /* expected */ }
        assertEquals(listOf("board ok station=KGX services=1", "board failed station=KGX kind=network"), sink.lines)
    }

    @Test fun pollLine_carriesTheDestinationEtaAndDelayOnceABoardNamedIt() = runBlocking<Unit> {
        val sink = RecordingSink()
        val service = ServiceBuilder.happyPath()
        val destination = service.journey.stops.last()
        val provider = LoggingProvider(StubProvider(board = { listOf(service) }, details = { service }), sink)
        provider.serviceDetails(service.id, LocalDate.of(2026, 12, 7))                        // no board yet: no destination part
        provider.departureBoard(station, t0, destination.station)
        provider.serviceDetails(service.id, LocalDate.of(2026, 12, 7))
        assertEquals("poll ok id=${service.id} stops=${service.journey.stops.size}", sink.lines[0])
        val line = sink.lines[2]
        assertTrue(line, line.startsWith("poll ok id=${service.id} stops=${service.journey.stops.size} dest=${destination.station.id} eta="))
        assertTrue(line, line.contains(" sched=${FieldLogFormat.iso(destination.scheduledArrival)} delay="))
    }

    @Test fun scheduler_logsScheduleCancelAndFailure() = runBlocking<Unit> {
        val sink = RecordingSink()
        val good = LoggingScheduler(StubScheduler(), sink)
        good.schedule(t0); good.cancel()
        runCatching { LoggingScheduler(StubScheduler(ProviderError.Http(1)), sink).schedule(t0) }
        assertEquals(listOf("alarm schedule fireAt=2026-12-07T14:33:27Z", "alarm cancel",
            "alarm schedule-failed fireAt=2026-12-07T14:33:27Z error=Http"), sink.lines)
    }

    @Test fun location_logsAccuracyAndAgeNeverThePosition() {
        val sink = RecordingSink()
        val fix = LocationFix(51.5, -0.1, t0.minusSeconds(3), 12.0)
        val source = LoggingLocationSource(object : LocationSource { override fun latestFix() = fix }, sink) { t0 }
        assertEquals(fix, source.latestFix())
        assertEquals(listOf("fix accuracy=12m age=3s usable=true"), sink.lines)
        assertFalse(sink.lines[0].contains("51.5"))
    }
}
```

Add to `RttMapperTest`:

```kotlin
    @Test
    fun timesLookShifted_whenFewerThanHalfFallInsideTheWindow() {
        val from = Instant.parse("2026-12-07T14:36:41Z"); val to = from.plusSeconds(3600)
        fun at(vararg minutes: Long) = minutes.map { from.plusSeconds(it * 60) }
        assertFalse(RttMapper.timesLookShifted(at(10, 20, 40), from, to))
        assertTrue(RttMapper.timesLookShifted(at(-70, -80, -90, 30), from, to))     // only 1 of 4 inside: suspect
        assertFalse(RttMapper.timesLookShifted(at(-70, -80), from, to))
        assertFalse(RttMapper.timesLookShifted(at(-20, 10, 20, 40), from, to))
    }

    @Test
    fun theLiveBoard_isFlaggedWhenEveryTimeIsShiftedByAnHourEitherWay() {
        val json = loadFixture("gb-nr-live-board.json")
        val window = json.getJSONObject("query")
        val from = RttMapper.parseTime(window.getString("timeFrom"))!!
        val to = RttMapper.parseTime(window.getString("timeTo"))!!
        val kgx = Station("KGX", "London Kings Cross", 0.0, 0.0)
        val rows = json.getJSONArray("services")
        val times = (0 until rows.length()).mapNotNull { i ->
            RttMapper.serviceSummary(rows.getJSONObject(i), kgx).journey.stops.firstOrNull()?.let { it.scheduledArrival ?: it.scheduledDeparture }
        }
        assertEquals(8, times.size)
        assertFalse(RttMapper.timesLookShifted(times, from, to))
        assertTrue(RttMapper.timesLookShifted(times.map { it.minusSeconds(3600) }, from, to))
        assertTrue(RttMapper.timesLookShifted(times.map { it.plusSeconds(3600) }, from, to))
    }
```

Add to `RttProviderTest`:

```kotlin
    private fun boardBody(scheduled: String): String {
        val service = "{\"scheduleMetadata\":{\"uniqueIdentity\":\"gb-nr:A:2026-12-07\"},\"temporalData\":{\"departure\":{\"scheduleAdvertised\":\"$scheduled\"}}}"
        return "{\"query\":{\"timeFrom\":\"2026-12-07T14:36:41+00:00\",\"timeTo\":\"2026-12-07T15:36:41+00:00\"},\"services\":[$service,$service,$service]}"
    }

    @Test
    fun aBoardTwoHoursOutsideTheWindow_raisesATzSuspectNote() = runBlocking<Unit> {
        val notes = mutableListOf<String>()
        val transport = ScriptedTransport(HttpResult(200, boardBody("2026-12-07T12:50:00Z")))
        RttProvider("t", transport, onNote = { notes.add(it) }).departureBoard(waterloo, Instant.parse("2026-12-07T14:36:41Z"))
        assertEquals(1, notes.size)
        assertTrue(notes[0].startsWith("tz-suspect board=WAT times=3"))
    }

    @Test
    fun aBoardInsideTheWindow_raisesNoNote() = runBlocking<Unit> {
        val notes = mutableListOf<String>()
        val transport = ScriptedTransport(HttpResult(200, boardBody("2026-12-07T15:10:00Z")))
        RttProvider("t", transport, onNote = { notes.add(it) }).departureBoard(waterloo, Instant.parse("2026-12-07T14:36:41Z"))
        assertTrue(notes.isEmpty())
    }
```

For the hook, in `SessionModelTest.kt` add a constructor parameter to `Harness`: `private class Harness(scope: CoroutineScope, now: String, onTrackerEvent: ((TrackerEvent) -> Unit)? = null)`, pass `onTrackerEvent = onTrackerEvent` as the last `SessionModel(...)` argument, change `run` to `private fun run(now: String = "07:00:00", onTrackerEvent: ((TrackerEvent) -> Unit)? = null, block: suspend Harness.() -> Unit) = runBlocking<Unit> { Harness(this, now, onTrackerEvent).block() }`, and add:

```kotlin
    @Test
    fun everyTrackerEvent_isReportedToTheHookEvenWhenTheModelIgnoresIt() {
        val seen = mutableListOf<TrackerEvent>()
        val event = TrackerEvent.DestinationLost(ServiceBuilder.time("07:10:00"))
        run(onTrackerEvent = { seen.add(it) }) { model.handle(event) }   // phase is Selecting: ignored by the model
        assertEquals(listOf<TrackerEvent>(event), seen)
    }
```

- [ ] **Step 6: Run to verify failure:** `./gradlew :app:testDebugUnitTest --tests '*FieldLogDecoratorTest' --tests '*RttMapperTest' --tests '*RttProviderTest' --tests '*SessionModelTest' --offline`. Expected: compile FAILS.

- [ ] **Step 7: Implement Android.** `FieldLogDecorators.kt`:

```kotlin
package com.trainalarm.app.fieldlog

import com.trainalarm.app.alarm.AlarmScheduler
import com.trainalarm.app.model.Service
import com.trainalarm.app.model.Station
import com.trainalarm.app.provider.TrainDataProvider
import com.trainalarm.app.tracking.LocationFix
import com.trainalarm.app.tracking.LocationSource
import com.trainalarm.app.tracking.TrackerConfig
import java.time.Instant
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException

/** Logs each provider call's outcome: kind only, never a message or a URL (spec §4.5). A cancellation is not logged. */
class LoggingProvider(private val base: TrainDataProvider, private val log: FieldLogSink) : TrainDataProvider {
    /** The destination named by the latest board request, so a poll can report the arrival at it. */
    @Volatile private var lastDestination: String? = null

    override suspend fun searchStations(query: String): List<Station> = base.searchStations(query)

    override suspend fun departureBoard(station: Station, from: Instant, callingAt: Station?): List<Service> {
        if (callingAt != null) lastDestination = callingAt.id
        return try {
            base.departureBoard(station, from, callingAt).also { log.log("board ok station=${station.id} services=${it.size}") }
        } catch (e: Throwable) {
            if (e !is CancellationException) log.log("board failed station=${station.id} kind=${FieldLogFormat.providerError(e)}")
            throw e
        }
    }

    override suspend fun serviceDetails(serviceId: String, date: LocalDate): Service =
        try {
            base.serviceDetails(serviceId, date).also { log.log(pollLine(serviceId, it)) }
        } catch (e: Throwable) {
            if (e !is CancellationException) log.log("poll failed id=$serviceId kind=${FieldLogFormat.providerError(e)}")
            throw e
        }

    /** `poll ok …`, plus the live and timetable arrival at the destination once a board has named one. */
    private fun pollLine(id: String, service: Service): String {
        val base = "poll ok id=$id stops=${service.journey.stops.size}"
        val destination = lastDestination ?: return base
        val stop = service.journey.stops.lastOrNull { it.station.id == destination } ?: return base
        return "$base dest=$destination eta=${FieldLogFormat.iso(stop.estimatedArrival)} sched=${FieldLogFormat.iso(stop.scheduledArrival)}" +
            " delay=${FieldLogFormat.delay(stop.estimatedArrival, stop.scheduledArrival)}"
    }
}

/** Logs every fix the tracker reads: accuracy, age and whether it is usable. Never the position. */
class LoggingLocationSource(
    private val base: LocationSource,
    private val log: FieldLogSink,
    private val now: () -> Instant = { Instant.now() }
) : LocationSource {
    override fun latestFix(): LocationFix? = base.latestFix().also {
        val config = TrackerConfig(leadTime = 0.0)
        log.log(FieldLogFormat.fix(it, now(), config.maxFixAccuracy, config.maxFixAge))
    }
}

/** Logs each alarm call, including the OS refusing one. */
class LoggingScheduler(private val base: AlarmScheduler, private val log: FieldLogSink) : AlarmScheduler {
    override suspend fun schedule(fireAt: Instant) {
        try {
            base.schedule(fireAt)
            log.log("alarm schedule fireAt=${FieldLogFormat.iso(fireAt)}")
        } catch (e: Throwable) {
            if (e !is CancellationException) log.log("alarm schedule-failed fireAt=${FieldLogFormat.iso(fireAt)} error=${e::class.simpleName}")
            throw e
        }
    }

    override suspend fun cancel() {
        base.cancel()
        log.log("alarm cancel")
    }
}
```

`FieldLogEntry`, debug (`android/app/src/debug/java/com/trainalarm/app/fieldlog/FieldLogEntry.kt`):

```kotlin
package com.trainalarm.app.fieldlog

import android.content.Context
import java.io.File

/** Debug builds only: the field log lives in `filesDir/field-log.txt`. */
object FieldLogEntry {
    fun create(context: Context): FieldLogSink? = FieldLog(File(context.filesDir, "field-log.txt"))
}
```

release (`android/app/src/release/java/com/trainalarm/app/fieldlog/FieldLogEntry.kt`):

```kotlin
package com.trainalarm.app.fieldlog

import android.content.Context

/** Release builds never create a field log. */
object FieldLogEntry {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context): FieldLogSink? = null
}
```

`RttProvider.kt`: add `private val onNote: ((String) -> Unit)? = null` as the last parameter of the primary and secondary constructors (the secondary passes it through), add `timesLookShifted` to `RttMapper`:

```kotlin
    /**
     * True when fewer than half of a board's times fall inside the window RTT echoed (10 minutes of slack each side;
     * needs 3 or more times). On the real 2026-12-07 board an unshifted board has 24 of 24 inside, and a one-hour
     * shift either way leaves 5 or 3 of 24 inside. (A "most are outside" rule misses a one-hour shift: only 12 of 24.)
     */
    fun timesLookShifted(times: List<Instant>, from: Instant, to: Instant): Boolean {
        if (times.size < 3) return false
        val slack = java.time.Duration.ofMinutes(10)
        val inside = times.count { !it.isBefore(from.minus(slack)) && !it.isAfter(to.plus(slack)) }
        return inside * 2 < times.size
    }
```

and replace the tail of `departureBoard` (the `return (0 until services.length())…` expression) with:

```kotlin
        val summaries = (0 until services.length())
            .mapNotNull { services.optJSONObject(it) }
            .map { RttMapper.serviceSummary(it, station) }
        // Self-check (spec §4.3): the board echoes its window with an offset. If most times sit far outside it,
        // the offset-less times were probably read in the wrong timezone. Logged only; changes nothing.
        val window = json.optJSONObject("query")
        val windowFrom = RttMapper.parseTime(window?.optStringOrNull("timeFrom"))
        val windowTo = RttMapper.parseTime(window?.optStringOrNull("timeTo"))
        if (windowFrom != null && windowTo != null) {
            val times = summaries.mapNotNull { s -> s.journey.stops.firstOrNull()?.let { it.scheduledArrival ?: it.scheduledDeparture } }
            if (RttMapper.timesLookShifted(times, windowFrom, windowTo)) {
                onNote?.invoke("tz-suspect board=${station.id} times=${times.size} window=$windowFrom/$windowTo")
            }
        }
        return summaries
```

`SessionModel.kt`: add `private val onTrackerEvent: ((TrackerEvent) -> Unit)? = null` as the last constructor parameter, and make the first line of `suspend fun handle(event: TrackerEvent)` `onTrackerEvent?.invoke(event)`.

`AppEnvironment.kt` (add `import com.trainalarm.app.fieldlog.*`): replace the real-app block (from `val location = PlatformLocationSource(context)` to the closing parenthesis of the `val model = SessionModel(…)` call) with:

```kotlin
            val location = PlatformLocationSource(context)
            val fieldLog = FieldLogEntry.create(context)
            val rtt = token?.let { refresh ->
                RttProvider(RttAccessTokenSource(refresh),
                    onResponse = { info -> fieldLog?.log(FieldLogFormat.http(info)) },
                    onNote = { note -> fieldLog?.log(note) })
            }
            var base: TrainDataProvider = rtt ?: UnavailableProvider()
            var locationSource: LocationSource = location
            var alarms: AlarmScheduler = ExactAlarmScheduler(SystemExactAlarmGateway(context))
            if (fieldLog != null) {
                base = LoggingProvider(base, fieldLog)
                locationSource = LoggingLocationSource(location, fieldLog)
                alarms = LoggingScheduler(alarms, fieldLog)
            }
            val model = SessionModel(
                provider = DirectoryBackedProvider(base, directory),
                scheduler = alarms,
                directory = directory, location = locationSource, clock = SystemTrackerClock(),
                permissions = SystemPermissions(AndroidPermissionPlatform(context, prompter), KeyValuesAskedStore(keyValues)),
                settings = settings, scope = scope, locationControl = location.asControl(),
                onAlarmError = { message, error -> Log.e("TrainAlarm", message, error) },
                onTrackerEvent = fieldLog?.let { sink -> { event: TrackerEvent -> sink.log(FieldLogFormat.event(event)) } }
            )
```

Add the imports the compiler asks for (`LocationSource`, `AlarmScheduler`, `TrackerEvent`).

- [ ] **Step 8: Run the Android tests** (Step 6 command), the whole `:app:testDebugUnitTest`, **and** `:app:testReleaseUnitTest` (the release source set must compile with the no-op entry), then `./gradlew assembleDebug assembleRelease --offline`, then `./gradlew --stop`. Expected: all PASS / BUILD SUCCESSFUL. If `assembleRelease` fails only for signing or minify reasons that already fail on `main`, say so and use `:app:compileReleaseKotlin` instead.

- [ ] **Step 9: Commit.**

```bash
git add ios/Sources ios/Tests android/app/src
git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"   # must print 0 (the fake token strings live in the Task 7 commit, not here)
git commit -m "Feature: Feed the field log from the provider, tracker events, fixes and alarm calls" -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 9: Debug share, exchange events, and the live 401 switch

**Files:**
- Modify: `ios/Sources/TrainAlarm/Providers/AccessTokenSource.swift` (`onEvent`), `ios/Sources/TrainAlarm/App/FieldLog.swift` (`shared`, file creation), `ios/Sources/TrainAlarm/App/DevAlarmView.swift`, `ios/Sources/TrainAlarm/App/AppEnvironment.swift`
- Create: `ios/Sources/TrainAlarm/App/FirstTokenInvalidSource.swift`
- Modify tests: `AccessTokenSourceTests.swift`, `RttProviderTests.swift`
- Modify: `android/app/src/main/java/com/trainalarm/app/provider/AccessTokenSource.kt` (`onEvent`), `android/app/src/main/java/com/trainalarm/app/alarm/DevAlarmScreen.kt`, `android/app/src/main/java/com/trainalarm/app/AppEnvironment.kt`
- Create: `android/app/src/main/java/com/trainalarm/app/provider/FirstTokenInvalidSource.kt`, `android/app/src/debug/AndroidManifest.xml`, `android/app/src/debug/res/xml/field_log_paths.xml`
- Modify: `android/app/src/debug/java/com/trainalarm/app/fieldlog/FieldLogEntry.kt`, `android/app/src/release/java/com/trainalarm/app/fieldlog/FieldLogEntry.kt`
- Modify tests: `AccessTokenSourceTest.kt`, `RttProviderTest.kt`

**Interfaces:**
- Consumes: Tasks 5, 6, 7, 8.
- Produces: `RttAccessTokenSource(…, onEvent:)` reports `token exchange ok` and `token exchange failed kind=<network|http(code)|malformed>` (never a token); `FirstTokenInvalidSource(base)` (iOS: debug builds only; Android: always compiled, only switched on in debug) makes the **first** token handed out invalid so the first data call gets a real 401 and recovers through one exchange and one retry. iOS switch: launch argument `-trainalarm-expire-access-token`. Android switch: the file `filesDir/expire-access-token` exists (debug builds only; `FieldLogEntry.expireFirstAccessToken(context)`). Developer harness screens get "Share field log" and "Clear field log". Android's `FirstTokenInvalidSource` and the `fieldlog` classes are compiled into release builds but never instantiated: the only switch is the debug `FieldLogEntry` (the release entry always returns null / false).

- [ ] **Step 1: Write the failing iOS tests.** In `AccessTokenSourceTests` change `makeSource()` to `makeSource(onEvent: (@Sendable (String) -> Void)? = nil)` passing `onEvent: onEvent` to the initialiser, and add:

```swift
    func testExchangeOutcomesAreReportedWithoutAnyToken() async throws {
        StubURLProtocol.script = [ok(), .response(status: 401, body: Data())]
        let sink = RecordingSink()
        let source = makeSource(onEvent: { sink.log($0) })
        _ = try await source.token()
        clock.advance(19 * 60)
        _ = try? await source.token()
        XCTAssertEqual(sink.lines, ["token exchange ok", "token exchange failed kind=http(401)"])
    }
```

Add to `RttProviderTests`:

```swift
    func testFirstTokenInvalidSourceForcesOneLive401ThenRecovers() async throws {
        StubURLProtocol.script = [.response(status: 401, body: Data()),
                                  .response(status: 200, body: tokenBody("ACCESS-1")),
                                  .response(status: 204, body: Data())]
        let session = stubSession()
        let inner = RttAccessTokenSource(refreshToken: "refresh-secret", session: session)
        let provider = RttProvider(tokens: FirstTokenInvalidSource(base: inner), session: session)
        _ = try await provider.departureBoard(station: waterloo, from: Date())
        XCTAssertEqual(StubURLProtocol.requests.count, 3)
        XCTAssertEqual(bearer(0), "Bearer invalid-debug-token")
        XCTAssertEqual(StubURLProtocol.requests[1].url?.path, "/api/get_access_token")
        XCTAssertEqual(bearer(2), "Bearer ACCESS-1")
    }
```

- [ ] **Step 2: Run to verify failure:** iOS `-only-testing:TrainAlarmTests/AccessTokenSourceTests -only-testing:TrainAlarmTests/RttProviderTests`. Expected: compile FAILS (`onEvent`, `FirstTokenInvalidSource`).

- [ ] **Step 3: Implement iOS.** `AccessTokenSource.swift`: add `private let onEvent: (@Sendable (String) -> Void)?`, add `onEvent: (@Sendable (String) -> Void)? = nil` as the last initialiser parameter (store it), rename the existing `private func exchange()` to `performExchange()` **without** its `defer { inFlight = nil }` line, and add above it:

```swift
    private func exchange() async throws -> String {
        defer { inFlight = nil }
        do {
            let value = try await performExchange()
            onEvent?("token exchange ok")
            return value
        } catch let error as ProviderError {
            onEvent?("token exchange failed kind=\(Self.kind(of: error))")
            throw error
        }   // a CancellationError passes straight through and is not reported
    }

    private static func kind(of error: ProviderError) -> String {
        switch error {
        case .network: return "network"
        case .http(let code): return "http(\(code))"
        case .malformed: return "malformed"
        case .notImplemented: return "notImplemented"
        }
    }
```

`FirstTokenInvalidSource.swift`:

```swift
#if DEBUG
import Foundation

/// Debug launch argument `-trainalarm-expire-access-token` (spec §4.5): the first data call goes out with an invalid
/// access token, so the field test can watch the 401 recovery (one exchange, one retry) against the real service.
actor FirstTokenInvalidSource: AccessTokenSource {
    static let invalidToken = "invalid-debug-token"
    private let base: AccessTokenSource
    private var spent = false

    init(base: AccessTokenSource) { self.base = base }

    func token() async throws -> String {
        if !spent { spent = true; return Self.invalidToken }
        return try await base.token()
    }

    func invalidate(_ rejected: String) async -> Bool {
        _ = await base.invalidate(rejected)
        return true   // the next token() goes to the real source, so a retry is worthwhile
    }
}
#endif
```

`FieldLog.swift`: replace `makeDefault()` with the version below and add `shared` (the app and the developer harness must use the same instance, or clearing would leave stale lines in memory):

```swift
    /// The one log the app writes and the developer harness shares and clears.
    static let shared = FieldLog.makeDefault()

    /// `Documents/field-log.txt`, so the Files app and the share sheet can reach it. The file exists from the start.
    static func makeDefault() -> FieldLog {
        let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let url = documents.appendingPathComponent("field-log.txt")
        if !FileManager.default.fileExists(atPath: url.path) { FileManager.default.createFile(atPath: url.path, contents: nil) }
        return FieldLog(fileURL: url)
    }
```

`DevAlarmView.swift`: add `@State private var logNote = ""` and a second section inside the `Form`:

```swift
            Section("Field log (debug builds only)") {
                ShareLink("Share field log", item: FieldLog.shared.fileURL)
                Button("Clear field log", role: .destructive) { FieldLog.shared.clear(); logNote = "Cleared" }
                if !logNote.isEmpty { Text(logNote).font(.footnote).foregroundStyle(.secondary) }
            }
```

`AppEnvironment.swift`: replace `FieldLog.makeDefault()` with `FieldLog.shared`, and replace the `let rtt = token.map { refresh in … }` statement with:

```swift
        var tokens: AccessTokenSource? = token.map { refresh in
            RttAccessTokenSource(refreshToken: refresh, onEvent: { event in fieldLog?.log(event) })
        }
        #if DEBUG
        if arguments.contains("-trainalarm-expire-access-token"), let inner = tokens {
            tokens = FirstTokenInvalidSource(base: inner)
        }
        #endif
        let rtt = tokens.map { source in
            RttProvider(tokens: source,
                        onResponse: { info in fieldLog?.log(FieldLogFormat.http(info)) },
                        onNote: { note in fieldLog?.log(note) })
        }
```

- [ ] **Step 4: Run the iOS tests** (Step 2 classes, then the full suite, then one simulator build and `xcrun simctl shutdown all`). Expected: PASS. The Settings screenshots are unchanged because the new controls sit in the debug-only developer harness sheet.

- [ ] **Step 5: Write the failing Android tests.** In `AccessTokenSourceTest` add:

```kotlin
    @Test fun exchangeOutcomes_areReportedWithoutAnyToken() = runBlocking<Unit> {
        val events = mutableListOf<String>()
        val transport = ScriptedTransport(ok(), HttpResult(401, ""))
        val s = RttAccessTokenSource("refresh-secret", transport, now = { now }, onEvent = { events.add(it) })
        s.token(); advance(19 * 60)
        runCatching { s.token() }
        assertEquals(listOf("token exchange ok", "token exchange failed kind=http(401)"), events)
    }
```

In `RttProviderTest` add:

```kotlin
    @Test
    fun firstTokenInvalidSource_forcesOneLive401ThenRecovers() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(401, ""), HttpResult(200, tokenBody("ACCESS-1")), HttpResult(204, ""))
        val provider = RttProvider(FirstTokenInvalidSource(RttAccessTokenSource("refresh-secret", transport)), transport)
        provider.departureBoard(waterloo, Instant.parse("2026-12-07T14:00:00Z"))
        assertEquals(3, transport.requests.size)
        assertEquals("Bearer invalid-debug-token", transport.requests[0].second["Authorization"])
        assertEquals("https://data.rtt.io/api/get_access_token", transport.requests[1].first)
        assertEquals("Bearer ACCESS-1", transport.requests[2].second["Authorization"])
    }
```

- [ ] **Step 6: Run to verify failure:** `./gradlew :app:testDebugUnitTest --tests '*AccessTokenSourceTest' --tests '*RttProviderTest' --offline`. Expected: compile FAILS.

- [ ] **Step 7: Implement Android.** `AccessTokenSource.kt`: add `private val onEvent: ((String) -> Unit)? = null` as the last constructor parameter of `RttAccessTokenSource`, and replace `exchange()` (everything else in the class is unchanged) with:

```kotlin
    private suspend fun exchange(): String {
        try {
            val result = try {
                transport.get(
                    "https://data.rtt.io/api/get_access_token",
                    mapOf("Authorization" to "Bearer $refreshToken", "Accept" to "application/json")
                )
            } catch (e: IOException) {
                throw ProviderError.Network(e.message ?: "I/O failure", e)
            }
            if (result.status !in 200..299) throw ProviderError.Http(result.status)
            val json = try { JSONObject(result.body) } catch (e: JSONException) {
                throw ProviderError.Malformed("access-token response was not JSON", e)
            }
            val value = json.optStringOrNull("token")?.takeIf { it.isNotEmpty() }
                ?: throw ProviderError.Malformed("access-token response had no token")
            val current = now()
            val validUntil = json.optStringOrNull("validUntil")?.let { parseOffsetTime(it) }
            val expires = minOf(validUntil ?: current.plus(FALLBACK_AGE), current.plus(MAX_AGE))
            lock.withLock { cached = value to expires }
            onEvent?.invoke("token exchange ok")
            return value
        } catch (e: ProviderError) {
            onEvent?.invoke("token exchange failed kind=${failureKind(e)}")
            throw e   // a CancellationException is not a ProviderError: it passes through and is not reported
        } finally {
            // Must run even if the scope is cancelled, or a stale in-flight entry would fail every later caller.
            withContext(NonCancellable) { lock.withLock { inFlight = null } }
        }
    }

    private fun failureKind(e: ProviderError): String = when (e) {
        is ProviderError.Network -> "network"
        is ProviderError.Http -> "http(${e.code})"
        is ProviderError.Malformed -> "malformed"
        is ProviderError.NotImplemented -> "notImplemented"
    }
```

`FirstTokenInvalidSource.kt`:

```kotlin
package com.trainalarm.app.provider

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Debug switch (spec §4.5): the first data call goes out with an invalid access token, so the field test can watch
 * the 401 recovery (one exchange, one retry) against the real service. Only switched on in debug builds.
 */
class FirstTokenInvalidSource(private val base: AccessTokenSource) : AccessTokenSource {
    private val spent = AtomicBoolean(false)

    override suspend fun token(): String = if (spent.compareAndSet(false, true)) INVALID_TOKEN else base.token()

    override suspend fun invalidate(rejected: String): Boolean {
        base.invalidate(rejected)
        return true   // the next token() goes to the real source, so a retry is worthwhile
    }

    companion object { const val INVALID_TOKEN = "invalid-debug-token" }
}
```

Debug `FieldLogEntry.kt` (replace the file):

```kotlin
package com.trainalarm.app.fieldlog

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** Debug builds only: the field log lives in `filesDir/field-log.txt`. */
object FieldLogEntry {
    @Volatile private var instance: FieldLog? = null

    private fun log(context: Context): FieldLog = instance ?: synchronized(this) {
        instance ?: FieldLog(File(context.applicationContext.filesDir, "field-log.txt")).also { instance = it }
    }

    fun create(context: Context): FieldLogSink? = log(context)

    /** True when the file `filesDir/expire-access-token` exists (`adb shell run-as com.trainalarm.app touch files/expire-access-token`). */
    fun expireFirstAccessToken(context: Context): Boolean = File(context.filesDir, "expire-access-token").exists()

    fun clear(context: Context) = log(context).clear()

    fun share(context: Context) {
        val file = log(context).file
        if (!file.exists()) file.writeText("")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fieldlog", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share field log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
```

Release `FieldLogEntry.kt` (replace the file; the same four functions as no-ops):

```kotlin
package com.trainalarm.app.fieldlog

import android.content.Context

/** Release builds never create, share or switch anything: no field log, no token tricks. */
@Suppress("UNUSED_PARAMETER")
object FieldLogEntry {
    fun create(context: Context): FieldLogSink? = null
    fun expireFirstAccessToken(context: Context): Boolean = false
    fun clear(context: Context) {}
    fun share(context: Context) {}
}
```

`android/app/src/debug/AndroidManifest.xml` (new; the build merges it into the debug manifest):

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application>
        <provider
            android:name="androidx.core.content.FileProvider"
            android:authorities="${applicationId}.fieldlog"
            android:exported="false"
            android:grantUriPermissions="true">
            <meta-data
                android:name="android.support.FILE_PROVIDER_PATHS"
                android:resource="@xml/field_log_paths" />
        </provider>
    </application>
</manifest>
```

`android/app/src/debug/res/xml/field_log_paths.xml` (new):

```xml
<?xml version="1.0" encoding="utf-8"?>
<paths>
    <files-path name="field_log" path="." />
</paths>
```

`DevAlarmScreen.kt` (main source set; it is only reachable when `BuildConfig.DEBUG`): at the end of the screen's `Column`, add

```kotlin
        val logContext = LocalContext.current
        Button(onClick = { com.trainalarm.app.fieldlog.FieldLogEntry.share(logContext) }) { Text("Share field log") }
        Button(onClick = { com.trainalarm.app.fieldlog.FieldLogEntry.clear(logContext) }) { Text("Clear field log") }
```

(If `LocalContext.current` is already bound to a variable in that function, use that variable instead.) `AppEnvironment.kt`: replace the `val rtt = token?.let { refresh -> … }` statement with:

```kotlin
            var tokens: AccessTokenSource? = token?.let { refresh ->
                RttAccessTokenSource(refresh, onEvent = { event -> fieldLog?.log(event) })
            }
            if (tokens != null && FieldLogEntry.expireFirstAccessToken(context)) tokens = FirstTokenInvalidSource(tokens)
            val rtt = tokens?.let { source ->
                RttProvider(source,
                    onResponse = { info -> fieldLog?.log(FieldLogFormat.http(info)) },
                    onNote = { note -> fieldLog?.log(note) })
            }
```

(add `import com.trainalarm.app.provider.AccessTokenSource` and `…FirstTokenInvalidSource` as the compiler asks).

- [ ] **Step 8: Run the Android tests** (Step 6 command), the whole `:app:testDebugUnitTest` and `:app:testReleaseUnitTest`, then `./gradlew :app:lintDebug assembleDebug assembleRelease --offline` (the debug manifest merge and the release no-op entry must both build), then `./gradlew --stop`. Expected: PASS / BUILD SUCCESSFUL. Android lint must not report new errors. Android remains unseen on a device or emulator; say so.

- [ ] **Step 9: Commit.**

```bash
git add ios/Sources ios/Tests android/app/src
git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"   # must print 0
git commit -m "Feature: Add debug field-log sharing and the live 401 recovery switch" -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 10: Field checklist and the live end-to-end test

**Files:**
- Create: `docs/field-test.md`
- Create: `ios/Tests/TrainAlarmTests/Provider/LiveFixtureEndToEndTests.swift`, `android/app/src/test/java/com/trainalarm/app/provider/LiveFixtureEndToEndTest.kt`

**Interfaces:**
- Consumes: Task 2's `gb-nr-live-service.json`; `RttMapper.fullService`; `JourneyMonitor`, `TrackerPlan`, `TrackerConfig`, `AlarmAction`.
- Produces: the checklist the developer follows on the phone; a test pinning live fixture → mapper → monitor.

- [ ] **Step 1: Write the failing iOS test.** `LiveFixtureEndToEndTests.swift`:

```swift
import XCTest
@testable import TrainAlarm

/// Live fixture (captured 2026-12-07, spec §2) through the real mapper and the real monitor.
final class LiveFixtureEndToEndTests: XCTestCase {
    private let iso = ISO8601DateFormatter()

    private func liveService() throws -> Service {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "gb-nr-live-service", withExtension: "json", subdirectory: "Fixtures"))
        let json = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
        return try RttMapper.fullService(try XCTUnwrap(json["service"] as? [String: Any]))
    }

    func testTheLiveServiceGivesTheForecastEtaAndAnAlarmTenMinutesBefore() throws {
        let service = try liveService()
        let kgx = try XCTUnwrap(service.journey.stops.last)
        XCTAssertEqual(kgx.station.id, "KGX")
        XCTAssertEqual(kgx.scheduledArrival, iso.date(from: "2026-12-07T14:32:00Z"))
        XCTAssertEqual(kgx.estimatedArrival, iso.date(from: "2026-12-07T14:39:00Z"))
        XCTAssertFalse(kgx.hasArrived)
        XCTAssertNil(service.journey.stops.first?.scheduledArrival)       // the origin only has a departure

        let plan = TrackerPlan(boardingId: "KLN", destinationId: "KGX", destinationCoordinate: nil, config: TrackerConfig(leadTime: 600))
        let step = JourneyMonitor(plan: plan).start(snapshot: service, now: iso.date(from: "2026-12-07T12:00:00Z")!)
        guard case let .schedule(fireAt) = step.action else { return XCTFail("expected a schedule, got \(step.action)") }
        XCTAssertEqual(fireAt, iso.date(from: "2026-12-07T14:29:00Z"))    // the 14:39 forecast, not the 14:32 timetable, minus 10 minutes
    }
}
```

- [ ] **Step 2: Write the failing Android test.** `LiveFixtureEndToEndTest.kt`:

```kotlin
package com.trainalarm.app.provider

import com.trainalarm.app.tracking.AlarmAction
import com.trainalarm.app.tracking.JourneyMonitor
import com.trainalarm.app.tracking.TrackerConfig
import com.trainalarm.app.tracking.TrackerPlan
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Live fixture (captured 2026-12-07, spec §2) through the real mapper and the real monitor. */
class LiveFixtureEndToEndTest {
    private fun liveService() = RttMapper.fullService(
        JSONObject(javaClass.getResourceAsStream("/fixtures/gb-nr-live-service.json")!!.bufferedReader().readText()).getJSONObject("service")
    )

    @Test
    fun theLiveService_givesTheForecastEtaAndAnAlarmTenMinutesBefore() {
        val service = liveService()
        val kgx = service.journey.stops.last()
        assertEquals("KGX", kgx.station.id)
        assertEquals(Instant.parse("2026-12-07T14:32:00Z"), kgx.scheduledArrival)
        assertEquals(Instant.parse("2026-12-07T14:39:00Z"), kgx.estimatedArrival)
        assertFalse(kgx.hasArrived)
        assertNull(service.journey.stops.first().scheduledArrival)       // the origin only has a departure

        val plan = TrackerPlan("KLN", "KGX", null, TrackerConfig(leadTime = 600.0))
        val step = JourneyMonitor(plan).start(service, Instant.parse("2026-12-07T12:00:00Z"))
        val action = step.action
        assertTrue("expected a schedule, got $action", action is AlarmAction.Schedule)
        // the 14:39 forecast, not the 14:32 timetable, minus 10 minutes
        assertEquals(Instant.parse("2026-12-07T14:29:00Z"), (action as AlarmAction.Schedule).fireAt)
    }
}
```

- [ ] **Step 3: Run both.** iOS `-only-testing:TrainAlarmTests/LiveFixtureEndToEndTests`; Android `--tests '*LiveFixtureEndToEndTest'`. Expected: PASS (Tasks 2 and 3 made the live times parse). If a monitor detail differs (for example the monitor needs the boarding stop to be later than `now`, or clamps the fire time), **do not edit the expectation to fit**: report the actual `step.action` and events to the controller. A mismatch here is a real finding about live data.

- [ ] **Step 4: Write `docs/field-test.md`.** Content (keep the headings and the table exactly; fill the bracketed command parts from `.ai/testing-guide.md` and the project memory's device-build recipe; **no team id or personal bundle id goes in the file**, use the placeholders shown):

```markdown
# Field test: live data and location (iOS, foreground)

Spec: `docs/spec.md` §8 Stage 4 (live check). Android is compiled and unit-tested only and is not part of this test.

## Before you go
- `ios/Config/Secrets.xcconfig` holds your RTT **refresh** token (`RTT_ACCESS_TOKEN = …`). Never commit it.
- Rate limits are 10/min, 100/hour, 1,000/day. One tracking session is about 80 requests an hour: run one session at a time and do not also browse the RTT API portal.
- Phone: unlocked, plugged in, Developer Mode on, the free-account profile trusted (it expires after 7 days).
- Build and install a **debug** build on the phone: `cd ios && xcodegen generate`, then
  `xcodebuild -scheme TrainAlarm -configuration Debug -destination "id=<xctrace UDID>" DEVELOPMENT_TEAM=<your team id> PRODUCT_BUNDLE_IDENTIFIER=<your free-account bundle id> build`
  and install with `xcrun devicectl device install app --device <devicectl id> <path to the built .app>`.
  Those two ids stay on the command line only.

## Run A: the normal journey (pass criteria 1, 3, 4, 6)
1. Open the app. Pick a real origin and destination and a real train departing in the next hour.
2. At Confirm, set a lead time and start tracking. Keep the app open and in the foreground.
3. Watch at least 10 polls (about 8 minutes). Compare the ETA with the RTT website or the station board.
4. Settings is not needed. Open the developer harness (Settings > Developer alarm harness) and tap **Share field log**; send it to yourself.

## Run B: forced 401 recovery (pass criterion 2)
Launch with the argument `-trainalarm-expire-access-token` (Xcode scheme > Arguments, or `xcrun devicectl device process launch --device <id> <bundle id> -trainalarm-expire-access-token`). Start tracking as in Run A. The log must show one `http path=/gb-nr/... status=401`, one `token exchange ok`, and then normal polls.

## Run C: no data (pass criterion 5, GPS)
During a tracking session turn on airplane mode for at least 3 polls (about 2 minutes), then turn it off. The log should show `event feedLost`, then (with 2 or more good fixes) `event etaEstimated ... source=gpsPace`, then `event feedRecovered`.

## Run D: location denied
Deny location at the Confirm step. The confirm sheet must warn "Location is off. Live tracking will rely on train data only." and tracking must still work. (Changing the permission during a session is not picked up until the next session: that is a known gap, not a failure of this test.)

## Run E: lead-time ruler
Settings > Alert time: drag the ruler across 1 to 30 and check each minute is selectable.

## What to look for in the log
| Line | Healthy | Wrong |
|---|---|---|
| `http path=… status=` | 200 or 204, `rl-hour` falling by about 1 per request | any 400, repeated 401, any 429 |
| `poll ok …` / `poll failed …` | `ok` every 45 s, with `dest= eta= sched= delay=` once a board named the destination | a run of `failed` |
| `event etaChanged` | new ETA and `fireAt` = ETA minus your lead time | `fireAt` not matching |
| `alarm schedule fireAt=` | matches the latest `fireAt` | `schedule-failed` |
| `fix accuracy=… usable=` | `usable=true` with GPS on | always `none` with GPS on |
| `tz-suspect` | never | present: stop and report (the timezone rule may be wrong) |

The log keeps the newest 500 lines (about two hours of tracking). `fix` lines also appear when the app reads your position to find the nearest station, not only during tracking.

## Pass criteria (spec §6)
1. Real origin, destination and train give an ETA, delay and route strip from live data.
2. One live 401 recovery (Run B), then 10 clean polls with no 400 and no further 401.
3. The `rl-hour` drop equals the number of `http` lines, and projected hourly use is under 100.
4. The ETA is within 2 minutes of another source, and the log shows it came from live data (`poll ok … eta=` and `etaChanged`, not `etaEstimated`).
5. Location denied: warning shown and tracking works. Airplane mode: `gpsPace` estimate logged and compared with the next live ETA.
6. The alarm fire time equals the logged ETA minus the lead time (delivery itself was proven in Stage 3).
7. The ruler works (Run E).

This test proves the GMT case only: a live board and service capture on a British Summer Time date is a release gate (`docs/spec.md` Stage 6).
```

- [ ] **Step 5: Commit.**

```bash
git add docs/field-test.md ios/Tests android/app/src/test
git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"   # must print 0
git commit -m "Docs: Add the field-test checklist and a live end-to-end test" -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 11: Docs and final verification

**Files:** `README.md`, `docs/spec.md`, `.ai/tech-stack.md`, `.ai/architecture.md`, `.ai/testing-guide.md`, `ios/Sources/TrainAlarm/Providers/README.md`, `android/app/src/main/java/com/trainalarm/app/provider/README.md` and the matching Tracking READMEs (only if they describe the provider's token or error handling), `android/CLAUDE.md` (one line naming the new `fieldlog` package: it sits outside the layer list there, and that file says not to reorganise without updating it). `ios/CLAUDE.md` changes only if a command or convention changed: none is expected.

- [ ] **Step 1: Update the docs.** Make exactly these changes; read each file first and keep its style.
  - `docs/spec.md` §3 "Verified facts": add bullets for (a) the token is a long-life **refresh** token, `GET /api/get_access_token` returns a ~20 minute access token (verified 2026-12-07), and the app exchanges it; (b) `uniqueIdentity` is `gb-nr:<identity>:<date>` on a board but `/gb-nr/service` takes `<identity>:<date>`; (c) live times carry no offset and are read as Europe/London local time (provable only on a British Summer Time date); (d) board `origin`/`destination` entries carry no `shortCodes`; (e) rate limits 10/min, 100/hour, 1,000/day, 10,000/week and the `X-RateLimit-*` / `Retry-After` headers.
  - `docs/spec.md` §8 Stage 4: replace "not run against live RTT data" with: the exchange, identity and time parsing were checked against real responses on 2026-12-07 (read-only) and are fixture-tested on both platforms; the foreground field run on a phone (`docs/field-test.md`) is **pending**; Android unseen.
  - `docs/spec.md` §8 Stage 6: add the release gates: a live BST capture; honour `Retry-After` and adapt the poll cadence (about 80 requests an hour of a 100 an hour limit); a backend proxy; the commercial agreement and credit to Realtime Trains; fixture-terms check.
  - `README.md`: the token instructions say the value is the long-life refresh token (debug builds, your own devices only) and that the app exchanges it; mention `docs/field-test.md` and the debug field log.
  - `.ai/tech-stack.md`: Secrets rows say refresh token; Logging section adds the debug-only `FieldLog` (append-through, 500 lines, redacted, no token/query/position); External services notes the exchange and the rate limits.
  - `.ai/architecture.md`: Providers row mentions `AccessTokenSource`; App row mentions `FieldLog` and the decorators; Key decisions notes the log is fed at injected seams and is debug-only.
  - `.ai/testing-guide.md`: live fixtures (`gb-nr-live-*.json`, `rtt-local-times.json`) and the scripted transport (`StubURLProtocol.script/requests/delay`, `ScriptedTransport`); the field test is manual on a real phone and a simulator is not a pass.
  - `ios/Sources/TrainAlarm/Providers/README.md` and the Android provider README: the token source and the two live gotchas (identity prefix, offset-less times).
  - `android/CLAUDE.md`: add the line "`fieldlog` holds the debug-only field log (iOS keeps the same code in `App/`); release builds never create one."

- [ ] **Step 2: Final verification, one platform at a time.** Record the output of each:
  - iOS: `cd ios && xcodegen generate && xcodebuild test -scheme TrainAlarm -destination "platform=iOS Simulator,name=<iPhone>"` (full suite; the passing count must equal 294 plus the new tests: `git diff main... -- ios/Tests | grep -c '^+ *func test'`), then `xcrun simctl shutdown all`.
  - Android: `cd android && ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug assembleDebug --offline` (the passing count must equal 295 plus the new tests: `git diff main... -- android/app/src/test | grep -c '^+ *@Test'`), then `./gradlew --stop`.
  - Python: `python3 -m unittest discover -s tools/stations -p "test_*.py"`.
  - Fixture parity: `cmp` each `gb-nr-live-*.json`, `rtt-local-times.json`, `gb-nr-service-cancelled-local.json` and `gb-nr-service-destination-dropped-local.json` between `ios/Tests/TrainAlarmTests/Fixtures/` and `android/app/src/test/resources/fixtures/` (no output means identical).
  - Secrets: `git diff main... -- . ':!docs/superpowers' | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"` must print 2 (the two fake strings in the Task 7 redaction tests) and nothing else (the plan and spec files are excluded because they quote those fake strings); `git ls-files | grep -c Secrets.xcconfig` must print 1 (only the `.example`).

- [ ] **Step 3: Commit.**

```bash
git add README.md docs .ai ios android
git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"   # must print 0
git commit -m "Docs: Record the live RTT facts, the field log and the token exchange" -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```
