# Route search with changes: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: use `superpowers:subagent-driven-development` (one fresh Sonnet subagent per task, review between tasks). Steps use checkbox (`- [ ]`) syntax. Each task has an iOS sub-step and an Android sub-step; do them one platform at a time.

**Goal:** Turn the Plan tab into a Trainline-style route search on both platforms: predictive station search, journey options with changes (Now, Leave at, Arrive by), journey detail, leg-by-leg tracking through the existing RTT confirm/alarm/tracking flow, Upcoming (saved) journeys, Recent searches and Past journeys.

**Spec (agreed and audited, do not re-decide):** `docs/superpowers/specs/2026-12-21-route-search-design.md`. Data-source write-up: `docs/route-search-data-sources.md`. Branch: `feature/route-search` (stacked on `feature/home-and-map`). Written 2026-12-21.

**Architecture in one paragraph:** a new `planning` layer (iOS `Planning/`, Android `planning/`) holds the models, a pure `MotisMapper`, a `MotisPlanner` (HTTP behind the same fake seam as `RttProvider`), `PlannerEndpoint`, four small stores, `LegMatcher`, `PlanText` and `LondonTime`. `StationRanker` sits in `Providers/` and backs `StationDirectory.search`. `SessionModel` gains the plan flow and still holds no tracking logic; `JourneyTracker` and `RttProvider` are untouched. The concrete planner is built only in the two composition roots. Native only: the shared contract is the fixtures in `tools/fixtures/planner/` plus identical expectation tables in both test suites.

---

## 1. Summary

| Task | Platforms | Files touched (new unless marked *edit*) | What it proves |
|---|---|---|---|
| T1 `StationRanker` + `StationDirectory.search` | iOS + Android | `Providers/StationRanker.swift`, `provider/StationRanker.kt`, tests; *edit* both `StationDirectory`, both `StationSearchSheet` (Android loses `take(30)`), old `search` test | A1: same ranked top results on both platforms for the section 5.1 cases, cap 12, CRS tie-break, against the real `stations.json` |
| T2 planning models, `MotisMapper`, fixtures | iOS + Android | `Planning/PlanModels.swift`, `Planning/MotisMapper.swift`, `planning/PlanModels.kt`, `planning/MotisMapper.kt`, `tools/fixtures/sync_planner.sh`, fixture copies, tests | A2: the 7 recorded fixtures map to the same journeys (counts, times, CRS, operators, change minutes, cursors, empty page, BST); unknown mode, missing `stopCode`, unknown CRS skip and count |
| T3 `MotisPlanner`, `PlannerEndpoint`, config plumbing | iOS + Android | `Planning/MotisPlanner.swift`, `Planning/PlannerEndpoint.swift`, `planning/*.kt`, *edit* `RttEndpoint` (both), `project.yml`, xcconfigs, `.gitignore`, `build.gradle.kts`, debug/release `PlannerEntry.kt` | A3: request building, error mapping, paging token, resolver table, no public server or demo in Release (build fact plus test) |
| T4 stores + `ActiveJourneyRecord.planRef` | iOS + Android | `Planning/PlanStores.swift`, `planning/PlanStores.kt`, *edit* `ActiveJourneyStore` (both), tests | A5: persistence, caps, ordering, dedupe, eviction, corrupt/unknown version, past departures, decode-compatible record |
| T5 `LegMatcher`, `LondonTime` | iOS + Android | `Planning/LegMatcher.swift`, `Planning/LondonTime.swift`, `planning/LegMatcher.kt`, `planning/LondonTime.kt`, `PlanFakes`, tests (incl. iOS `LondonTimeTests`) | A4: UID route then board route, 60 s dual-time check, never a past `timeFrom`, at most 5 calls, UID route skipped after a 404, `notFound` not a wrong train (built rows only, see section 15) |
| T6 `PlanText` and the `SessionModel` plan flow | iOS + Android | `Planning/PlanText.swift`, `planning/PlanText.kt`, `App/PlanSession.swift`, `PlanSession.kt`, *edit* both `SessionModel`, tests | A6: the full scenario list, stale responses, double tap, cooldown, resume linkage, next-train offer that survives `returnHome`, history, Again |
| T7 `DemoPlanner`, wiring, Credits, scenarios | iOS + Android | `App/Demo/DemoPlanner.swift`, `demo/DemoPlanner.kt` (debug source set), *edit* `AppEnvironment`, `Credits`, `Scenario`, debug `DemoEntry`, tests | config-to-planner wiring, credits strings, demo scenarios build, Release contains no demo planner or public server address |
| T8 iOS UI | iOS | `App/UI/PlanHomeView.swift`, `PlanResultsView.swift`, `JourneyDetailView.swift`, `PlanListsView.swift`, `NextTrainCard.swift`, *edit* `HomeView` (expose `BoardSection`), `StationSearchSheet` (`onPick`), `RootView` (`.plan` branch only; `Navigation.swift` is NOT changed), `TrackingView.swift` (`EndedView`), `SettingsView` (credits) | The screens show what the flow produces; build plus tests green |
| T9 Android UI | Android | `ui/PlanHomeScreen.kt`, `PlanResultsScreen.kt`, `JourneyDetailScreen.kt`, `PlanListsScreen.kt`, `NextTrainCard.kt`, *edit* `HomeScreen` (expose the board section), `StationSearchSheet` (`onPick`), `RootScreen.kt` (`AppTab.PLAN` branch only; `Navigation.kt` is NOT changed), `TrackingScreen.kt` (`EndedScreen`), `SettingsScreen.kt` (credits) | Same, plus Material 3 pickers and the UTC-midnight to London conversion |
| T10 docs | docs only | `README.md`, stale `.ai/*.md` (`architecture.md`, `testing-guide.md`, others found stale), `docs/spec.md`, `docs/release-prep.md`, `docs/store-prep.md`, `docs/needs-xavier.md`, `docs/device-test-route-search.md` (new), `docs/known-minors.md`; `CHANGELOG.md` only if it exists (it does not today) | The planner is documented, the privacy wording is updated, the device checklist exists |
| T11 screenshots and final verification | both | `tools/screenshots/ios.sh`, `android.sh` (headers and default lists), new `docs/ui-screenshots/ios/plan*.png` (committed), no other PNG rewritten | A7 screenshots (iOS simulator; Android only if an emulator runs), A9 builds and suites, A8 manual gate |

Dependency order: T1 and T2 are independent but T2 first reads fixtures; T3 needs T2 models; T4 needs T2 models; T5 needs T2 models; T6 needs T3 (interface), T4, T5; T7 needs T2, T6; T8 and T9 need T6 and T7; T10 can run any time after T7 but is placed late so it states what was built; T11 last.

---

## 2. Global Constraints

These apply to every task and every subagent.

- **(a) Finishing menu.** Verbatim from `gl-starting-a-feature` (referred to below as "(a)"):

  > When `superpowers:subagent-driven-development` finishes and invokes `superpowers:finishing-a-development-branch`, let it run its verification steps but **do not present the following options menu**:
  > ```
  > 1. Merge back to <base-branch> locally
  > 2. Push and create a Pull Request
  > 3. Keep the branch as-is (I'll handle it later)
  > ```
  > Instead, proceed to Step 12 of this skill (`gl-starting-a-feature`). Step 12 runs in full, then Step 13 handles the finishing sequence (delete spec+plan → squash implementation commits → push → exit worktree → open the PR).
- **(b) No push.** Verbatim from `gl-starting-a-feature` (referred to below as "(b)"):

  > Do not push during implementation. Every task commits locally only, and every platform is verified locally (build and tests). The first push of implementation work happens in Step 13, after the squash, so CI runs once on the final commits. If a platform genuinely cannot be verified locally, stop and tell the user rather than pushing the PR branch to find out.
- Helper agents are **Sonnet only**. Never Opus unless Xavier asks for it.
- Never open `ios/Config/Secrets.xcconfig` or `android/local.properties`. Never print a token. Neither file is staged or committed.
- No invented RTT shapes: `RttProvider` and `RttMapper` are **not changed** (the plan only calls `RttMapper.parseTime`). No new RTT fields are read.
- Stations come only from `data/stations.json` through `StationDirectory`. No coordinates are invented. `RttProvider.searchStations` stays unwired.
- No shared cross-platform layer (no React Native, Flutter, KMP). Build every feature on both platforms in the matching layer.
- One platform build or test run at a time (the machine is slow; runs are sequential).
- Stray iCloud duplicates named like `X 2` (an `.xcodeproj` copy, dex or Gradle outputs) break builds. Delete only those: before Gradle run `find android/app/build -name "* [0-9]*" -prune -exec rm -rf {} +` (source: `docs/fast-track-resume.md`). Do **not** touch `docs/ux-reference/* 2.jpeg` (untracked, Xavier's decision).
- Never build with a derived-data or output folder inside the repo tree beyond the already-gitignored defaults. iOS: never pass `-derivedDataPath build`; the default DerivedData under `~/Library` is used for tests, and Release or screenshot builds use a derived-data folder in the scratchpad (`docs/field-test.md`, `docs/release-prep.md` section 3, `tools/screenshots/ios.sh` use a temp dir). Android outputs stay in the gitignored `android/app/build`. (`ios/CLAUDE.md` and `android/CLAUDE.md` do not themselves say this; the rule comes from those docs.)
- Gradle needs the `clean...` tasks for a fresh test run (up-to-date checks otherwise skip the tests). Run `./gradlew --stop` when idle.
- Scratch files go in `/private/tmp/claude-501/s/700343203418/scratchpad`, not `/tmp`.
- No claim about alarm or device behaviour from a simulator, emulator or unit test. Alarm delivery, leg matching against live RTT, "does a planner trip UID equal an RTT identity", and Android screens are **not verified** by this stage unless stated.
- Every change needs a test, a build or a screenshot before it is called done (project rule).
- Commit format `Type: Short description` plus the trailer `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`. Commit locally on `feature/route-search`; never switch branches; never `git push`; never force anything.
- If a commit touches one platform only, say which in the subject.
- Before every `git add` of `android/app/src` or `ios/`, run `git status --short` and look for stray `X 2` iCloud duplicates among the files; never add them (delete them if they are untracked copies of a file you did not create).
- Release unit tests (and the Release-only `PlannerEntryReleaseTest`) run only through the Gradle Release tasks (`cleanTestReleaseUnitTest testReleaseUnitTest`); the plain `test` task runs Debug only.
- The two platforms use different HTTP timeouts on purpose-of-history, not design: iOS `MotisPlanner` 20 s, Android `HttpUrlConnectionTransport` 10 s (its existing default; not changed here).
- Rail legs follow the spec's positive rule: a leg counts only when its mode is one of RAIL, HIGHSPEED_RAIL, LONG_DISTANCE, NIGHT_RAIL, REGIONAL_FAST_RAIL, REGIONAL_RAIL, SUBURBAN **and** both ends have a `stopCode`; any other mode skips the whole itinerary. (`tools/planner/probe.py` carries the same list.)
- Leg matching budget (spec section 3): at most 5 RTT calls per Track, typically 2 to 3; a 20 s cooldown after a failed or rate-limited match (longer when `Retry-After` says so); the UID route is skipped for the rest of the session once it has answered 404.

### Commands used throughout (all dry-run on 2026-12-21, see section 14)

**iOS test** (one class; add `-only-testing:` per class, or none for the whole suite):

```bash
cd /Users/Xavier/Desktop/personal_projects/TrainAlarm/ios && xcodegen generate >/dev/null && \
xcodebuild test -scheme TrainAlarm -destination "platform=iOS Simulator,name=iPhone 17" \
  -only-testing:TrainAlarmTests/<ClassName> 2>&1 | grep -E "error:|Executed [0-9]+ tests|TEST (SUCCEEDED|FAILED)"
```

`xcodegen generate` is required whenever a file is added, because test files are source groups (`ios/CLAUDE.md`). A failing run prints `error:` lines and `** TEST FAILED **`; a good run prints `Executed N tests, with 0 failures` and `** TEST SUCCEEDED **`.

**Android test** (one class; add `--tests "<fqcn>"` per class):

```bash
cd /Users/Xavier/Desktop/personal_projects/TrainAlarm/android && \
./gradlew cleanTestDebugUnitTest testDebugUnitTest --tests "com.trainalarm.app.<pkg>.<ClassName>" --offline
```

Expected good run: `BUILD SUCCESSFUL`. A failing test prints `FAILED` and `BUILD FAILED`; a missing type prints `Unresolved reference`. Drop `--offline` only if a dependency is missing from the Gradle cache (none are expected).

**Full suites**: iOS same command with no `-only-testing`; Android `./gradlew cleanTestDebugUnitTest testDebugUnitTest cleanTestReleaseUnitTest testReleaseUnitTest lint --offline`.

**Builds**: iOS Release `cd ios && xcodegen generate && xcodebuild -project TrainAlarm.xcodeproj -scheme TrainAlarm -configuration Release -sdk iphonesimulator -derivedDataPath /private/tmp/claude-501/s/700343203418/scratchpad/dd-release CODE_SIGNING_ALLOWED=NO build`; Android `./gradlew assembleDebug assembleRelease --offline`.

**Commit helper** (each task ends with one; replace paths and subject):

```bash
cd /Users/Xavier/Desktop/personal_projects/TrainAlarm && git add <exact paths> && git status --short && \
git commit -m "<Type>: <Subject>" -m "<why>" -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

Scan `git diff --cached` for anything token-like before each commit (`.ai/git.md`).

---

## 3. Shared contract (read before T1)

These names and rules are identical on both platforms. Swift on the left of each pair of code blocks in the tasks, Kotlin on the right (package `com.trainalarm.app.planning`, files under `android/app/src/main/java/com/trainalarm/app/planning/`).

### 3.1 Station ranking rule (A1)

`normalise(text)`: lowercase, every character that is not a letter or digit becomes a space, runs of spaces collapse, trim. A query is blank when its normalised form is empty (blank gives no results; a query such as `(` is blank).

Tier of a station for query `q` (words `w1..wn`, `letters` = characters of `q` without spaces); first rule that holds wins, lower is better:

| Tier | Rule |
|---|---|
| 0 | `q` is exactly 3 characters (one word) and equals the station's CRS, case-insensitive |
| 1 | normalised name starts with `q` |
| 2 | every query word is a prefix of some word of the normalised name |
| 3 | normalised name contains `q` |
| 4 | `letters >= 4` and every query word is a prefix of a name word **or** (word length >= 3 and within one edit, Levenshtein <= 1, of a whole name word) |

Order by (tier, `name.count` of the original name, CRS ascending). Return the first 12. Blank gives `[]`.

Consequence recorded on purpose: `kings x` does not match Kings Cross (an `x` is neither a prefix nor within one edit of a word of three or more letters). The old test `["Cross Gates", "Gerrards Cross", "Waltham Cross"]` becomes `["Cross Gates", "Waltham Cross", "Gerrards Cross"]` because the two non-prefix matches now tie in tier and the shorter name wins.

### 3.2 Planning types (T2)

```
PlanWhen            now | departAt(Date) | arriveBy(Date)
PlanQuery           from: Station, to: Station, when: PlanWhen
ChangeKind          walk | tube | sameStation
TrainLeg            from(CRS), to(CRS), departure, arrival, operatorName, headsign, tripId
ChangeLeg           from(CRS), to(CRS), minutes, kind
PlannedLeg          train(TrainLeg) | change(ChangeLeg)
PlannedJourney      legs; departure, arrival (first/last train leg), durationMinutes, changes
                    (= train legs - 1), operators (distinct, in order), id, from, to,
                    nextTrainLegIndex(after:)
PageToken           cursor: String, query: PlanQuery   (the cursor with the query it belongs to)
PlanPage            journeys, earlierToken?, laterToken?, skipped: Int
JourneyPlanner      plan(query, page: PageToken?) -> PlanPage
```

`PlannedJourney.id` is `"<first departure epoch seconds>-<trip ids joined with +>"`. Stores keep CRS codes and epoch seconds only (no `Station`, no names).

### 3.3 Fixture expectation table (A2), written from the files

All times Europe/London (December rows equal UTC). `dur` is the journey duration from the first train leg's scheduled start to the last train leg's scheduled end, not the itinerary's `duration`. `chg` lists the collapsed change rows as `from>to minutes kind`. The cursors are `later` (`nextPageCursor`) and `earlier` (`previousPageCursor`).

| Fixture (query) | later / earlier | Journeys (dep to arr, dur, changes, operators) |
|---|---|---|
| `motis-plan-direct.json` (RDG to PAD) | `LATER|1798013880` / `EARLIER|1798012800` | 4: 08:02 to 08:27 25 min (itinerary says 08:01 to 08:28); 08:10 to 08:36 26; 08:14 to 08:40 26; 08:18 to 08:45 27. All 0 changes, GWR. First trip id `20261223_07:25_gb-national-rail_W76844_20261214_20270514` |
| `motis-plan-direct-next.json` (RDG to PAD, cursor `LATER|1798013880`) | `LATER|1798021140` / `EARLIER|1798013880` | 5: 08:25 to 08:51; 08:30 to 08:56; 08:36 to 09:00; 08:42 to 09:06; 08:58 to 09:22. 0 changes, GWR |
| `motis-plan-arrive-by.json` (RDG to PAD, arriveBy) | `LATER|1798020060` / `EARLIER|1798019040` | 5: 09:17 to 09:43 26; 09:20 to 09:45 25; 09:28 to 09:53 25; 09:31 to 09:56 25; 09:35 to 09:58 23. 0 changes, GWR |
| `motis-plan-bst.json` (RDG to PAD, 2027-03-29) | `LATER|1806300900` / `EARLIER|1806300000` | 3: first 06:02Z to 06:27Z = **07:02 to 07:27 London** (25 min); 07:07 to 07:37 (30); 07:15 to 07:40 (25). 0 changes, GWR |
| `motis-plan-changes.json` (BRI to NRW) | `LATER|1798018200` / `EARLIER|1798012800` | 4. J0 08:30 to 12:21, 231 min, **2 changes**: GWR BRI-PAD 08:30-10:07, chg PAD>PAD 5 sameStation, Elizabeth line PAD-LST 10:12-10:23, chg LST>LST 7 sameStation, Greater Anglia LST-NRW 10:30-12:21 (itinerary `transfers: 2`, starts 08:29). J1 08:33 to 15:12, 399 min, 1 change, chg SHF>SHF 22, CrossCountry then EMR. J2 09:00 to 12:47, 227 min, 3 changes (BPW 7, PAD 5, LST 7), ops CrossCountry, GWR, Elizabeth line, Greater Anglia. J3 09:30 to 13:18, 228 min, 2 changes (PAD 4, LST 7) |
| `motis-plan-long.json` (PNZ to INV) | `LATER|1798024500` / `EARLIER|1798012800` | 5. **J0 08:15 to 23:19, 904 min, 2 changes**, ops GWR, LNER, ScotRail: chg **PAD>KGX 33 tube** (three connector legs: WALK, SUBWAY, WALK), chg EDB>EDB 66 sameStation (itinerary says `transfers: 3`, 08:14 to 23:20). J1 08:15 to 22:42, 867 min, 3 changes (PAD>KGX 33 tube, EDB 13, PTH 15). J2 09:10 to 23:19, 849 min, 4 changes (PLY 18, BHM 12, GLC>GLQ 12 walk, PTH 25). J3 Wed 11:15 to Thu 24 12:07, 1492 min, 1 change, chg EDB>EDB 624. J4 Wed 11:15 to Thu 24 08:26, 1271 min, 3 changes (BHM 12, GLC>GLQ 27 walk, ABD 342) |
| `motis-plan-beyond-horizon.json` (RDG to PAD, 2027-07-09) | `LATER|1815120000` / `EARLIER|1815120000` | 0 journeys (an empty page that still carries cursors) |

Modes seen in the fixtures: `WALK` (75 legs), `LONG_DISTANCE` (32), `REGIONAL_RAIL` (15), `SUBWAY` (2). The Elizabeth line leg Paddington to Liverpool Street is `REGIONAL_RAIL` with `stopCode` on both ends, so it is a train leg.

Cross-check done for this plan: a Python prototype of the mapping rules run over all seven files produced exactly the rows above (0 skipped). Every CRS used (RDG PAD BRI NRW SHF BPW LST PNZ INV KGX EDB PLY BHM GLC GLQ PTH ABD) exists in `data/stations.json`.

### 3.4 Store envelope

All four stores write `{"v": 1, "items": [...]}` as one value (`UserDefaults` data on iOS, one string in `KeyValues` on Android). Missing, corrupt, wrong-shape or `v != 1` data reads as empty. Journeys are encoded by `PlanCoding` (`legs` array; train legs `{"t":"train","f","to","d","a","op","h","id"}`, change legs `{"t":"change","f","to","m","k"}`; times are epoch seconds).

---

## 4. Task T1: `StationRanker` and `StationDirectory.search`

**Proves:** A1. Predictive search ranks the same way on both platforms and never returns more than 12.

**Files**
- Create `ios/Sources/TrainAlarm/Providers/StationRanker.swift`
- Modify `ios/Sources/TrainAlarm/Providers/StationDirectory.swift` (the `search(name:)` body)
- Create `ios/Tests/TrainAlarmTests/Provider/StationRankerTests.swift`
- Modify `ios/Tests/TrainAlarmTests/Provider/StationDirectoryTests.swift` (the cross-order test)
- Create `android/app/src/main/java/com/trainalarm/app/provider/StationRanker.kt`
- Modify `android/app/src/main/java/com/trainalarm/app/provider/StationDirectory.kt`
- Modify `android/app/src/main/java/com/trainalarm/app/ui/StationSearchSheet.kt` (remove `take(30)`)
- Create `android/app/src/test/java/com/trainalarm/app/provider/StationRankerTest.kt`
- Modify `android/app/src/test/java/com/trainalarm/app/provider/StationDirectoryTest.kt`

The expected lists below come from a reference prototype of the rule in section 3.1 run over the real `data/stations.json` (scratchpad `rank.py`). If a platform disagrees with a list, the implementation is wrong, not the list; the rule table is the contract.

### T1-iOS

- [ ] **Step 1: write the failing test** `ios/Tests/TrainAlarmTests/Provider/StationRankerTests.swift`

```swift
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
        for query in ["", "   ", "(", "[a-", " & "] { XCTAssertTrue(dir.search(name: query).isEmpty, "query \"\(query)\"") }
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
```

Also change the old order test in `StationDirectoryTests.swift` (it encoded the previous alphabetical rule):

```swift
func testSearchPutsPrefixMatchesBeforeOtherMatches() throws {
    let dir = try small(["Waltham Cross", "Gerrards Cross", "Cross Gates"])
    XCTAssertEqual(dir.search(name: "cross").map(\.name), ["Cross Gates", "Waltham Cross", "Gerrards Cross"])
}
```

- [ ] **Step 2: run it, see it fail.** iOS test command with `-only-testing:TrainAlarmTests/StationRankerTests`. Expected: `testTheSharedCaseTable` and `testFuzzyMatch...` fail (the old search is substring-only: `readng` finds nothing, `kings cr` finds nothing); `** TEST FAILED **`.

- [ ] **Step 3: implement** `ios/Sources/TrainAlarm/Providers/StationRanker.swift`

```swift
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
```

Replace the body of `search(name:)` in `StationDirectory.swift` (keep the file's other code):

```swift
    /// Ranked predictive search (see `StationRanker`): at most 12 results, best first. Blank gives nothing.
    func search(name: String) -> [Station] { StationRanker.rank(name, in: stations) }
```

- [ ] **Step 4: run, see pass.** iOS test command with `-only-testing:TrainAlarmTests/StationRankerTests -only-testing:TrainAlarmTests/StationDirectoryTests -only-testing:TrainAlarmTests/StationDirectoryNearestTests`. Expected: `** TEST SUCCEEDED **`.

- [ ] **Step 4b: whole suite.** The search change reaches every caller of `directory.search`, so run the entire iOS unit suite once (`xcodebuild test -scheme TrainAlarm -destination "platform=iOS Simulator,name=iPhone 17"`, no `-only-testing`), including `DirectoryBackedProviderTests`. Expected `** TEST SUCCEEDED **`.

### T1-Android

- [ ] **Step 5: write the failing test** `android/app/src/test/java/com/trainalarm/app/provider/StationRankerTest.kt`

```kotlin
package com.trainalarm.app.provider

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shared expectations: the iOS suite (StationRankerTests.swift) carries the same table. */
class StationRankerTest {
    private val bundled = File("src/main/assets/stations.json")
    private val directory by lazy { StationDirectory.parse(bundled.readText(Charsets.UTF_8)) }
    private fun ids(query: String) = directory.search(query).map { it.id }

    private fun small(vararg names: String) = StationDirectory.parse(
        names.mapIndexed { i, n -> """{"crs":"A${('A' + i)}${('A' + i)}","name":"$n","lat":51.5,"lon":-0.1}""" }
            .joinToString(",", "[", "]")
    )

    private val table = listOf(
        "rdg" to listOf("RDG", "ARD"),
        "kings cr" to listOf("KGX"),
        "st pancras" to listOf("STP", "SPL"),
        "highbury & islington" to listOf("HHY", "HII"),
        "birm new" to listOf("BHM"),
        "readng" to listOf("RDG", "RDW", "RGP"),
        "edinb" to listOf("EDB", "EDP", "EGY"),
        "pad" to listOf("PAD", "PDG", "PDW"),
        "wat" to listOf("WAT", "WBC", "WTG", "WTO", "WTR", "WFN", "WAS", "WFJ", "WFH", "WLO", "ZCW", "MRW"),
        "kings x" to emptyList(),
        "cross" to listOf("CKY", "COI", "CFL", "CMY", "CRG", "NWX", "HNX", "KBX", "BMC", "WLC", "GER", "NXG"),
        "man" to listOf("MAN", "MNE", "MAS", "MFT", "MRB", "MNP", "MNR", "MNG", "MIA", "MCV", "MSW", "MUF"),
        "KGX" to listOf("KGX")
    )

    @Test fun theSharedCaseTable() {
        for ((query, expected) in table) assertEquals("query \"$query\"", expected, ids(query))
    }

    @Test fun namedCasesFromTheSpec() {
        assertEquals("RDG", ids("rdg").first())
        assertEquals("KGX", ids("kings cr").first())
        assertEquals("BHM", ids("birm new").first())
        assertTrue(ids("readng").contains("RDG"))
        assertTrue(ids("edinb").indexOf("EDB") < ids("edinb").indexOf("EDP"))
        assertEquals("PAD", ids("pad").first())
        assertTrue(ids("wat").take(3).contains("WAT"))
        val pancras = ids("st pancras")
        assertTrue(pancras.indexOf("STP") in 0 until pancras.indexOf("SPL"))
    }

    @Test fun twoStationsWithTheSameNameComeOutInCrsOrder() = assertEquals(listOf("HHY", "HII"), ids("highbury"))

    @Test fun blankAndPunctuationOnlyQueriesGiveNothing() {
        for (q in listOf("", "   ", "(", "[a-", " & ")) assertTrue("query \"$q\"", directory.search(q).isEmpty())
    }

    @Test fun neverMoreThanTwelveResults() {
        assertEquals(12, directory.search("a").size)
        for (q in listOf("a", "e", "st", "north", "london", "wat", "cross", "man")) assertTrue(q, directory.search(q).size <= 12)
    }

    @Test fun fuzzyMatchNeedsFourLettersAndOneEdit() {
        val dir = small("Reading")
        assertEquals(1, dir.search("readng").size)
        assertEquals(1, dir.search("reaxing").size)
        assertEquals(0, dir.search("rxd").size)
        assertEquals(0, dir.search("rexxing").size)
    }

    @Test fun shorterNameBreaksATieThenCrs() {
        val dir = small("Gerrards Cross", "Waltham Cross", "Cross Gates")
        assertEquals(listOf("Cross Gates", "Waltham Cross", "Gerrards Cross"), dir.search("cross").map { it.name })
    }

    @Test fun punctuationInNamesDoesNotBreakMatching() {
        assertTrue(directory.search("harrow & wealdstone").any { it.id == "HRW" })
        assertTrue(directory.search("richmond london").any { it.id == "RMD" })
    }

    @Test fun everyStationNameIsAsciiSoLengthTiesAgreeAcrossPlatforms() =
        assertTrue(directory.stations.all { s -> s.name.all { it.code < 128 } })
}
```

In `StationDirectoryTest.kt` change the old order test:

```kotlin
    @Test fun searchPutsPrefixMatchesBeforeOtherMatches() {
        val dir = small("Waltham Cross", "Gerrards Cross", "Cross Gates")
        assertEquals(listOf("Cross Gates", "Waltham Cross", "Gerrards Cross"), dir.search("cross").map { it.name })
    }
```

- [ ] **Step 6: run, see fail.** Android test command with `--tests "com.trainalarm.app.provider.StationRankerTest"`. Expected: `FAILED` (same reasons as iOS).

- [ ] **Step 7: implement** `android/app/src/main/java/com/trainalarm/app/provider/StationRanker.kt`

```kotlin
package com.trainalarm.app.provider

import com.trainalarm.app.model.Station

/**
 * Pure ranking for predictive station search (spec section 5.1). Same rules and same results as iOS
 * (`StationRanker.swift`); both suites carry the same expectation table.
 */
object StationRanker {
    const val MAX_RESULTS = 12

    /** Lowercase, every non letter or digit becomes a space, runs of spaces collapse, trim. */
    fun normalise(text: String): String =
        buildString { for (c in text.lowercase()) append(if (c.isLetterOrDigit()) c else ' ') }
            .split(' ').filter { it.isNotEmpty() }.joinToString(" ")

    private class Scored(val tier: Int, val length: Int, val station: Station)

    fun rank(query: String, stations: List<Station>): List<Station> {
        val q = normalise(query)
        if (q.isEmpty()) return emptyList()
        val words = q.split(' ')
        val letters = q.count { it != ' ' }
        return stations
            .mapNotNull { s -> tierOf(q, words, letters, s)?.let { Scored(it, s.name.length, s) } }
            .sortedWith(compareBy<Scored>({ it.tier }, { it.length }, { it.station.id }))
            .take(MAX_RESULTS)
            .map { it.station }
    }

    private fun tierOf(q: String, words: List<String>, letters: Int, station: Station): Int? {
        if (words.size == 1 && q.length == 3 && station.id.lowercase() == q) return 0
        val name = normalise(station.name)
        if (name.startsWith(q)) return 1
        val nameWords = name.split(' ')
        if (words.all { w -> nameWords.any { it.startsWith(w) } }) return 2
        if (name.contains(q)) return 3
        if (letters >= 4 && words.all { w -> nameWords.any { it.startsWith(w) || (w.length >= 3 && withinOneEdit(w, it)) } }) return 4
        return null
    }

    /** Levenshtein distance <= 1 (one insertion, deletion or substitution). */
    fun withinOneEdit(a: String, b: String): Boolean {
        if (a == b) return true
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        while (i < minOf(a.length, b.length) && a[i] == b[i]) i += 1
        return when {
            a.length == b.length -> a.substring(i + 1) == b.substring(i + 1)
            a.length < b.length -> a.substring(i) == b.substring(i + 1)
            else -> a.substring(i + 1) == b.substring(i)
        }
    }
}
```

Replace `search` in `StationDirectory.kt`:

```kotlin
    /** Ranked predictive search (see [StationRanker]): at most 12 results, best first. Blank gives nothing. */
    fun search(name: String): List<Station> = StationRanker.rank(name, stations)
```

In `ui/StationSearchSheet.kt` replace `items(results.take(30), key = { it.id })` with `items(results, key = { it.id })` (the ranker already caps at 12).

- [ ] **Step 8: run, see pass.** Android test command with `--tests "com.trainalarm.app.provider.StationRankerTest" --tests "com.trainalarm.app.provider.StationDirectoryTest" --tests "com.trainalarm.app.provider.StationDirectoryNearestTest" --tests "com.trainalarm.app.provider.DirectoryBackedProviderTest"`. Expected `BUILD SUCCESSFUL`.

- [ ] **Step 8b: whole suite.** `./gradlew cleanTestDebugUnitTest testDebugUnitTest --offline` with no `--tests`, so every existing test (including `DirectoryBackedProviderTest` and the updated search-order test) runs. Expected `BUILD SUCCESSFUL`; then `./gradlew --stop`.

- [ ] **Step 9: commit**

```bash
git add ios/Sources/TrainAlarm/Providers/StationRanker.swift ios/Sources/TrainAlarm/Providers/StationDirectory.swift \
  ios/Tests/TrainAlarmTests/Provider/StationRankerTests.swift ios/Tests/TrainAlarmTests/Provider/StationDirectoryTests.swift \
  android/app/src/main/java/com/trainalarm/app/provider/StationRanker.kt android/app/src/main/java/com/trainalarm/app/provider/StationDirectory.kt \
  android/app/src/main/java/com/trainalarm/app/ui/StationSearchSheet.kt android/app/src/test/java/com/trainalarm/app/provider/StationRankerTest.kt \
  android/app/src/test/java/com/trainalarm/app/provider/StationDirectoryTest.kt
git commit -m "Feature: Rank station search results the same way on both platforms" -m "Predictive search: CRS match, name prefix, word prefixes, substring, one-edit fuzzy; best 12. Android no longer shows 30." -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## 5. Task T2: planning models, `MotisMapper`, fixtures

**Proves:** A2. The seven recorded fixtures map to the same journeys on both platforms.

**Files**
- Create `tools/fixtures/sync_planner.sh` (copy and `--check`)
- Create fixture copies: `ios/Tests/TrainAlarmTests/Fixtures/motis-plan-*.json` (7 files) and `motis-plan-manifest.json`; `android/app/src/test/resources/fixtures/` same names (written by the script, never by hand)
- Create `ios/Sources/TrainAlarm/Planning/PlanModels.swift`, `ios/Sources/TrainAlarm/Planning/MotisMapper.swift`
- Create `ios/Tests/TrainAlarmTests/Planning/MotisMapperTests.swift`
- Create `android/app/src/main/java/com/trainalarm/app/planning/PlanModels.kt`, `.../planning/MotisMapper.kt`
- Create `android/app/src/test/java/com/trainalarm/app/planning/MotisMapperTest.kt`

- [ ] **Step 1: the fixture copy script and the copies**

`tools/fixtures/sync_planner.sh` (then `chmod +x`):

```bash
#!/bin/bash
# Copies the recorded planner fixtures (tools/fixtures/planner/) into each platform's test resources.
# `--check` copies nothing and fails if a copy differs from the recording. The tests also compare the copies.
set -euo pipefail
cd "$(dirname "$0")/../.."
SRC=tools/fixtures/planner
DESTS="ios/Tests/TrainAlarmTests/Fixtures android/app/src/test/resources/fixtures"
sync() {   # sync <source file> <destination name>
  for dest in $DESTS; do
    if [ "${MODE:-copy}" = "check" ]; then
      cmp -s "$1" "$dest/$2" || { echo "stale or missing: $dest/$2"; exit 1; }
    else
      cp -f "$1" "$dest/$2"
    fi
  done
}
[ "${1:-}" = "--check" ] && MODE=check
for f in "$SRC"/motis-plan-*.json; do sync "$f" "$(basename "$f")"; done
sync "$SRC/manifest.json" "motis-plan-manifest.json"
echo "planner fixtures OK (${MODE:-copy})"
```

Run `tools/fixtures/sync_planner.sh` then `tools/fixtures/sync_planner.sh --check`. Expected: `planner fixtures OK (copy)` then `planner fixtures OK (check)`; `git status` shows 16 new fixture files plus the script. The iOS `Fixtures` folder is a folder reference in `project.yml`, so no project edit is needed.

### T2-iOS

- [ ] **Step 2: write the failing test** `ios/Tests/TrainAlarmTests/Planning/MotisMapperTests.swift`

```swift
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
```

- [ ] **Step 3: run it, see it fail.** iOS test command, `-only-testing:TrainAlarmTests/MotisMapperTests`. Expected: build error `cannot find 'MotisMapper' in scope` / `cannot find type 'PlanQuery'`; `** TEST FAILED **`.

- [ ] **Step 4: implement** `ios/Sources/TrainAlarm/Planning/PlanModels.swift`

```swift
import Foundation

/// When the rider wants to travel. `now` is resolved by the planner's clock.
enum PlanWhen: Equatable {
    case now
    case departAt(Date)
    case arriveBy(Date)
}

/// The question. From and To are directory stations (they carry the coordinates the planner needs).
struct PlanQuery: Equatable {
    let from: Station
    let to: Station
    let when: PlanWhen
}

enum ChangeKind: String, Equatable { case walk, tube, sameStation }

/// One train. Stations are CRS codes (names come from the directory); times are the scheduled times.
struct TrainLeg: Equatable {
    let from: String
    let to: String
    let departure: Date
    let arrival: Date
    let operatorName: String
    let headsign: String
    let tripId: String
}

/// All connector legs between two trains, collapsed into one row.
struct ChangeLeg: Equatable {
    let from: String
    let to: String
    let minutes: Int
    let kind: ChangeKind
}

enum PlannedLeg: Equatable {
    case train(TrainLeg)
    case change(ChangeLeg)

    var isTrain: Bool { if case .train = self { return true } else { return false } }
}

/// One journey option: trains separated by change rows. Value type, no map or UI types.
struct PlannedJourney: Equatable {
    let legs: [PlannedLeg]

    /// nil unless at least one train leg exists.
    init?(legs: [PlannedLeg]) {
        guard legs.contains(where: \.isTrain) else { return nil }
        self.legs = legs
    }

    var trainLegs: [TrainLeg] { legs.compactMap { if case .train(let t) = $0 { return t } else { return nil } } }
    var departure: Date { trainLegs[0].departure }
    var arrival: Date { trainLegs[trainLegs.count - 1].arrival }
    var from: String { trainLegs[0].from }
    var to: String { trainLegs[trainLegs.count - 1].to }
    var changes: Int { trainLegs.count - 1 }
    var durationMinutes: Int { Int(arrival.timeIntervalSince(departure) / 60) }

    /// Distinct operator names in travel order.
    var operators: [String] {
        var seen: [String] = []
        for leg in trainLegs where !leg.operatorName.isEmpty && !seen.contains(leg.operatorName) { seen.append(leg.operatorName) }
        return seen
    }

    /// First departure plus every trip id: the dedupe key for saving and the link from a tracked leg back to its plan.
    var id: String { "\(Int(departure.timeIntervalSince1970))-" + trainLegs.map(\.tripId).joined(separator: "+") }

    /// Index into `legs` of the next train leg after `index`, or nil.
    func nextTrainLegIndex(after index: Int) -> Int? { legs.indices.first { $0 > index && legs[$0].isTrain } }

    /// The change row that sits immediately before the train at `legIndex`, if any.
    func change(before legIndex: Int) -> ChangeLeg? {
        guard legIndex > 0, case .change(let change) = legs[legIndex - 1] else { return nil }
        return change
    }
}

/// An opaque paging token: the server cursor with the query it belongs to, so a cursor is never sent with another query.
struct PageToken: Equatable {
    let cursor: String
    let query: PlanQuery
}

struct PlanPage: Equatable {
    let journeys: [PlannedJourney]
    let earlierToken: PageToken?
    let laterToken: PageToken?
    /// Itineraries dropped (unknown mode, no stopCode, unknown CRS, wrong ends, inconsistent times).
    let skipped: Int
}

/// The only thing UI and session code know about planning, as `TrainDataProvider` is for live data.
/// When `page` is given the planner uses `page.query`, so a cursor can never be sent with a different query.
protocol JourneyPlanner {
    func plan(_ query: PlanQuery, page: PageToken?) async throws -> PlanPage
}

/// Planner constants (not literals in the UI).
enum PlanConfig {
    /// Journeys asked for per request.
    static let pageSize = 5
    /// The date picker's upper limit, in days from today. The timetable ends about five months ahead.
    static let maxDaysAhead = 140
    /// Walk caps sent as maxPreTransitTime and maxPostTransitTime (60 s is the floor the live probe found).
    static let walkCapSeconds = 60
}
```

`ios/Sources/TrainAlarm/Planning/MotisMapper.swift`:

```swift
import Foundation

/// Pure JSON to model mapping for a MOTIS 2 `/plan` response (spec section 3, "Request and mapping").
/// Built from the recorded fixtures in tools/fixtures/planner/; not from memory.
enum MotisMapper {
    /// Legs that connect trains. A SUBWAY leg has no `stopCode`, so these are classified before the stopCode rule.
    static let connectorModes: Set<String> = ["WALK", "BIKE", "CAR", "SUBWAY", "TRAM", "BUS", "FERRY"]
    /// Modes treated as a train. Seen in the fixtures: LONG_DISTANCE, REGIONAL_RAIL. The others are MOTIS rail modes
    /// that are not in any fixture; any mode in neither set skips the itinerary.
    static let railModes: Set<String> = ["RAIL", "HIGHSPEED_RAIL", "LONG_DISTANCE", "NIGHT_RAIL",
                                         "REGIONAL_FAST_RAIL", "REGIONAL_RAIL", "SUBURBAN"]

    static func page(_ json: [String: Any], query: PlanQuery, directory: StationDirectory) throws -> PlanPage {
        guard let itineraries = json["itineraries"] as? [[String: Any]] else {
            throw ProviderError.malformed("plan response had no itineraries array")
        }
        var journeys: [PlannedJourney] = []
        var skipped = 0
        for itinerary in itineraries {
            if let journey = journey(itinerary, query: query, directory: directory) { journeys.append(journey) } else { skipped += 1 }
        }
        func token(_ key: String) -> PageToken? {
            guard let cursor = json[key] as? String, !cursor.isEmpty else { return nil }
            return PageToken(cursor: cursor, query: query)
        }
        return PlanPage(journeys: journeys, earlierToken: token("previousPageCursor"), laterToken: token("nextPageCursor"), skipped: skipped)
    }

    /// nil means "skip and count": unknown mode, a train leg without stopCode, CRS, times or trip id, wrong ends, or a
    /// connection that leaves before the previous train arrived.
    static func journey(_ itinerary: [String: Any], query: PlanQuery, directory: StationDirectory) -> PlannedJourney? {
        guard let legs = itinerary["legs"] as? [[String: Any]] else { return nil }
        var trains: [TrainLeg] = []
        var connectors: [[String]] = [[]]          // connectors[i] = connector modes before trains[i]; the last array trails
        for leg in legs {
            guard let mode = leg["mode"] as? String else { return nil }
            if connectorModes.contains(mode) { connectors[connectors.count - 1].append(mode); continue }
            guard railModes.contains(mode),
                  let from = stopCode(leg, "from"), let to = stopCode(leg, "to"),
                  directory.station(crs: from) != nil, directory.station(crs: to) != nil,
                  let start = instant(leg["scheduledStartTime"] ?? leg["startTime"]),
                  let end = instant(leg["scheduledEndTime"] ?? leg["endTime"]),
                  let tripId = leg["tripId"] as? String, !tripId.isEmpty else { return nil }
            trains.append(TrainLeg(from: from, to: to, departure: start, arrival: end,
                                   operatorName: leg["agencyName"] as? String ?? "",
                                   headsign: leg["headsign"] as? String ?? "", tripId: tripId))
            connectors.append([])
        }
        guard let first = trains.first, let last = trains.last, first.from == query.from.id, last.to == query.to.id else { return nil }
        var out: [PlannedLeg] = []
        for (i, train) in trains.enumerated() {
            if i > 0 {
                let previous = trains[i - 1]
                let minutes = Int(train.departure.timeIntervalSince(previous.arrival) / 60)
                guard minutes >= 0 else { return nil }
                let kind: ChangeKind = connectors[i].contains("SUBWAY") ? .tube : (previous.to != train.from ? .walk : .sameStation)
                out.append(.change(ChangeLeg(from: previous.to, to: train.from, minutes: minutes, kind: kind)))
            }
            out.append(.train(train))
        }
        return PlannedJourney(legs: out)
    }

    private static func stopCode(_ leg: [String: Any], _ end: String) -> String? {
        guard let code = (leg[end] as? [String: Any])?["stopCode"] as? String, !code.isEmpty else { return nil }
        return code
    }

    /// MOTIS times are ISO-8601 UTC (`...Z`).
    static func instant(_ value: Any?) -> Date? {
        guard let text = value as? String, !text.isEmpty else { return nil }
        if let date = ISO8601DateFormatter().date(from: text) { return date }
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return fractional.date(from: text)
    }
}
```

- [ ] **Step 5: run, see pass.** iOS test command, `-only-testing:TrainAlarmTests/MotisMapperTests`. Expected `** TEST SUCCEEDED **`, 13 tests.

### T2-Android

- [ ] **Step 6: write the failing test** `android/app/src/test/java/com/trainalarm/app/planning/MotisMapperTest.kt`

```kotlin
package com.trainalarm.app.planning

import com.trainalarm.app.TimeText
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import java.io.File
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Same expectation table as MotisMapperTests.swift; rows are written from the recorded files. */
class MotisMapperTest {
    private class Expected(val later: String?, val earlier: String?, val rows: List<String>)

    private val expected = mapOf(
        "motis-plan-direct.json" to Expected("LATER|1798013880", "EARLIER|1798012800", listOf(
            "08:02-08:27|25|0|GWR|", "08:10-08:36|26|0|GWR|", "08:14-08:40|26|0|GWR|", "08:18-08:45|27|0|GWR|")),
        "motis-plan-direct-next.json" to Expected("LATER|1798021140", "EARLIER|1798013880", listOf(
            "08:25-08:51|26|0|GWR|", "08:30-08:56|26|0|GWR|", "08:36-09:00|24|0|GWR|", "08:42-09:06|24|0|GWR|", "08:58-09:22|24|0|GWR|")),
        "motis-plan-arrive-by.json" to Expected("LATER|1798020060", "EARLIER|1798019040", listOf(
            "09:17-09:43|26|0|GWR|", "09:20-09:45|25|0|GWR|", "09:28-09:53|25|0|GWR|", "09:31-09:56|25|0|GWR|", "09:35-09:58|23|0|GWR|")),
        "motis-plan-bst.json" to Expected("LATER|1806300900", "EARLIER|1806300000", listOf(
            "07:02-07:27|25|0|GWR|", "07:07-07:37|30|0|GWR|", "07:15-07:40|25|0|GWR|")),
        "motis-plan-changes.json" to Expected("LATER|1798018200", "EARLIER|1798012800", listOf(
            "08:30-12:21|231|2|GWR/Elizabeth line/Greater Anglia|PAD>PAD 5 sameStation;LST>LST 7 sameStation",
            "08:33-15:12|399|1|CrossCountry/EMR|SHF>SHF 22 sameStation",
            "09:00-12:47|227|3|CrossCountry/GWR/Elizabeth line/Greater Anglia|BPW>BPW 7 sameStation;PAD>PAD 5 sameStation;LST>LST 7 sameStation",
            "09:30-13:18|228|2|GWR/Elizabeth line/Greater Anglia|PAD>PAD 4 sameStation;LST>LST 7 sameStation")),
        "motis-plan-long.json" to Expected("LATER|1798024500", "EARLIER|1798012800", listOf(
            "08:15-23:19|904|2|GWR/LNER/ScotRail|PAD>KGX 33 tube;EDB>EDB 66 sameStation",
            "08:15-22:42|867|3|GWR/LNER/ScotRail|PAD>KGX 33 tube;EDB>EDB 13 sameStation;PTH>PTH 15 sameStation",
            "09:10-23:19|849|4|GWR/CrossCountry/Avanti West Coast/ScotRail|PLY>PLY 18 sameStation;BHM>BHM 12 sameStation;GLC>GLQ 12 walk;PTH>PTH 25 sameStation",
            "11:15-12:07|1492|1|CrossCountry/ScotRail|EDB>EDB 624 sameStation",
            "11:15-08:26|1271|3|CrossCountry/Avanti West Coast/ScotRail|BHM>BHM 12 sameStation;GLC>GLQ 27 walk;ABD>ABD 342 sameStation")),
        "motis-plan-beyond-horizon.json" to Expected("LATER|1815120000", "EARLIER|1815120000", emptyList())
    )

    private val directory = StationDirectory.parse(File("src/main/assets/stations.json").readText(Charsets.UTF_8))
    private fun text(name: String) = javaClass.getResourceAsStream("/fixtures/$name")!!.bufferedReader().readText()
    private fun load(name: String) = JSONObject(text(name))
    private fun query(fixture: String): PlanQuery {
        val entry = load("motis-plan-manifest.json").getJSONObject("files").getJSONObject(fixture)
        return PlanQuery(directory.station(entry.getString("from"))!!, directory.station(entry.getString("to"))!!, PlanWhen.DepartAt(Instant.EPOCH))
    }
    private fun map(json: JSONObject, q: PlanQuery) = MotisMapper.page(json, q, directory)

    private fun row(j: PlannedJourney): String {
        val changes = j.legs.filterIsInstance<PlannedLeg.Change>().map { "${it.from}>${it.to} ${it.minutes} ${it.kind.code}" }
        return "${TimeText.clock(j.departure).plain}-${TimeText.clock(j.arrival).plain}|${j.durationMinutes}|${j.changes}|" +
            "${j.operators.joinToString("/")}|${changes.joinToString(";")}"
    }

    private fun leg(json: JSONObject, itinerary: Int, leg: Int): JSONObject =
        json.getJSONArray("itineraries").getJSONObject(itinerary).getJSONArray("legs").getJSONObject(leg)

    @Test fun everyFixtureMapsToTheExpectedJourneys() {
        assertEquals(7, expected.size)
        for ((name, want) in expected) {
            val q = query(name)
            val page = map(load(name), q)
            assertEquals(name, want.rows, page.journeys.map(::row))
            assertEquals(name, want.later, page.laterToken?.cursor)
            assertEquals(name, want.earlier, page.earlierToken?.cursor)
            assertEquals(name, q, page.laterToken?.query)
            assertEquals(name, 0, page.skipped)
        }
    }

    @Test fun directFixtureUsesTheTrainLegTimesNotTheItineraryTimes() {
        val first = map(load("motis-plan-direct.json"), query("motis-plan-direct.json")).journeys.first()
        assertEquals("08:02", TimeText.clock(first.departure).plain)    // the itinerary says 08:01
        assertEquals("08:27", TimeText.clock(first.arrival).plain)      // the itinerary says 08:28
        assertEquals("20261223_07:25_gb-national-rail_W76844_20261214_20270514", first.trainLegs[0].tripId)
        assertEquals("London Paddington", first.trainLegs[0].headsign)
    }

    @Test fun longFixtureCountsTheTubeAsAChangeRowNotATransfer() {
        val first = map(load("motis-plan-long.json"), query("motis-plan-long.json")).journeys.first()
        assertEquals(2, first.changes)                                   // the itinerary says transfers: 3
        val tube = first.legs[1] as PlannedLeg.Change
        assertEquals(listOf("PAD", "KGX", 33, ChangeKind.TUBE), listOf(tube.from, tube.to, tube.minutes, tube.kind))
    }

    @Test fun britishSummerTimeFixtureShowsLondonTimes() {
        val first = map(load("motis-plan-bst.json"), query("motis-plan-bst.json")).journeys.first()
        assertEquals(Instant.parse("2027-03-29T06:02:00Z"), first.departure)
        assertEquals("07:02", TimeText.clock(first.departure).plain)
    }

    @Test fun aLegOnTheNextDayCarriesADateLabel() {
        val j = map(load("motis-plan-long.json"), query("motis-plan-long.json")).journeys[3]
        assertNull(TimeText.dateLabel(j.trainLegs[0].departure, j.departure))
        assertEquals("Thu 24 Dec", TimeText.dateLabel(j.trainLegs[1].arrival, j.departure))
    }

    @Test fun anEmptyPageStillCarriesItsCursors() {
        val page = map(load("motis-plan-beyond-horizon.json"), query("motis-plan-beyond-horizon.json"))
        assertTrue(page.journeys.isEmpty())
        assertNotNull(page.laterToken)
    }

    @Test fun anItineraryThatDoesNotStartAtFromIsRejectedAndCounted() {
        val q = query("motis-plan-direct.json")
        val page = map(load("motis-plan-direct.json"), PlanQuery(q.to, q.from, q.timing))
        assertEquals(0, page.journeys.size)
        assertEquals(4, page.skipped)
    }

    @Test fun anUnknownModeSkipsTheItineraryAndCountsIt() {
        val json = load("motis-plan-direct.json")
        leg(json, 1, 1).put("mode", "FUNICULAR")
        val page = map(json, query("motis-plan-direct.json"))
        assertEquals(3, page.journeys.size)
        assertEquals(1, page.skipped)
    }

    @Test fun aRailLegWithNoStopCodeSkipsTheItinerary() {
        val json = load("motis-plan-changes.json")
        leg(json, 0, 3).getJSONObject("from").remove("stopCode")
        val page = map(json, query("motis-plan-changes.json"))
        assertEquals(3, page.journeys.size)
        assertEquals(1, page.skipped)
    }

    @Test fun aCrsNotInTheDirectorySkipsTheItinerary() {
        val json = load("motis-plan-changes.json")
        leg(json, 1, 1).getJSONObject("to").put("stopCode", "QQQ")
        assertEquals(1, map(json, query("motis-plan-changes.json")).skipped)
    }

    @Test fun aConnectionThatLeavesBeforeTheArrivalSkipsTheItinerary() {
        val json = load("motis-plan-changes.json")
        leg(json, 1, 3).put("scheduledStartTime", "2026-12-23T10:00:00Z")
        assertEquals(1, map(json, query("motis-plan-changes.json")).skipped)
    }

    @Test fun aResponseWithNoItinerariesArrayIsMalformed() {
        try {
            map(JSONObject().put("direct", JSONArray()), query("motis-plan-direct.json"))
            fail("expected Malformed")
        } catch (e: ProviderError.Malformed) {
            assertEquals("plan response had no itineraries array", e.reason)
        }
    }

    @Test fun fixtureCopiesMatchTheRecordedFiles() {
        val recorded = File("../../tools/fixtures/planner")
        for (name in expected.keys) assertEquals(name, File(recorded, name).readText(), text(name))
        assertEquals(File(recorded, "manifest.json").readText(), text("motis-plan-manifest.json"))
    }
}
```

- [ ] **Step 7: run, see fail.** Android test command, `--tests "com.trainalarm.app.planning.MotisMapperTest"`. Expected: `Unresolved reference: planning`.

- [ ] **Step 8: implement** `android/app/src/main/java/com/trainalarm/app/planning/PlanModels.kt`

```kotlin
package com.trainalarm.app.planning

import com.trainalarm.app.model.Station
import java.time.Instant

/** When the rider wants to travel. [Now] is resolved by the planner's clock. */
sealed interface PlanWhen {
    data object Now : PlanWhen
    data class DepartAt(val at: Instant) : PlanWhen
    data class ArriveBy(val at: Instant) : PlanWhen
}

/** The question. [from] and [to] are directory stations (they carry the coordinates the planner needs). */
data class PlanQuery(val from: Station, val to: Station, val timing: PlanWhen)

enum class ChangeKind(val code: String) { WALK("walk"), TUBE("tube"), SAME_STATION("sameStation") }

sealed interface PlannedLeg {
    /** One train. Stations are CRS codes (names come from the directory); times are the scheduled times. */
    data class Train(
        val from: String, val to: String, val departure: Instant, val arrival: Instant,
        val operatorName: String, val headsign: String, val tripId: String
    ) : PlannedLeg

    /** All connector legs between two trains, collapsed into one row. */
    data class Change(val from: String, val to: String, val minutes: Int, val kind: ChangeKind) : PlannedLeg
}

/** One journey option: trains separated by change rows. Value type, no map or UI types. */
data class PlannedJourney(val legs: List<PlannedLeg>) {
    init { require(legs.any { it is PlannedLeg.Train }) { "a journey needs at least one train leg" } }

    val trainLegs: List<PlannedLeg.Train> get() = legs.filterIsInstance<PlannedLeg.Train>()
    val departure: Instant get() = trainLegs.first().departure
    val arrival: Instant get() = trainLegs.last().arrival
    val from: String get() = trainLegs.first().from
    val to: String get() = trainLegs.last().to
    val changes: Int get() = trainLegs.size - 1
    val durationMinutes: Int get() = ((arrival.epochSecond - departure.epochSecond) / 60).toInt()

    /** Distinct operator names in travel order. */
    val operators: List<String> get() = trainLegs.map { it.operatorName }.filter { it.isNotEmpty() }.distinct()

    /** First departure plus every trip id: the dedupe key for saving and the link from a tracked leg back to its plan. */
    val id: String get() = "${departure.epochSecond}-" + trainLegs.joinToString("+") { it.tripId }

    /** Index into [legs] of the next train leg after [index], or null. */
    fun nextTrainLegIndex(after: Int): Int? = legs.indices.firstOrNull { it > after && legs[it] is PlannedLeg.Train }

    /** The change row that sits immediately before the train at [legIndex], if any. */
    fun changeBefore(legIndex: Int): PlannedLeg.Change? = if (legIndex > 0) legs[legIndex - 1] as? PlannedLeg.Change else null
}

/** An opaque paging token: the server cursor with the query it belongs to. */
data class PageToken(val cursor: String, val query: PlanQuery)

data class PlanPage(val journeys: List<PlannedJourney>, val earlierToken: PageToken?, val laterToken: PageToken?, val skipped: Int)

/** The only thing UI and session code know about planning. When [page] is given the planner uses `page.query`. */
interface JourneyPlanner {
    suspend fun plan(query: PlanQuery, page: PageToken? = null): PlanPage
}

/** Planner constants (not literals in the UI). */
object PlanConfig {
    const val PAGE_SIZE = 5
    /** The date picker's upper limit, in days from today. The timetable ends about five months ahead. */
    const val MAX_DAYS_AHEAD = 140
    /** Walk caps sent as maxPreTransitTime and maxPostTransitTime (60 s is the floor the live probe found). */
    const val WALK_CAP_SECONDS = 60
}
```

`android/app/src/main/java/com/trainalarm/app/planning/MotisMapper.kt`:

```kotlin
package com.trainalarm.app.planning

import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import java.time.Instant
import java.time.format.DateTimeParseException
import org.json.JSONObject

/** Pure JSON to model mapping for a MOTIS 2 `/plan` response. Mirrors `MotisMapper.swift`. */
object MotisMapper {
    /** A SUBWAY leg has no `stopCode`, so these are classified before the stopCode rule. */
    private val connectorModes = setOf("WALK", "BIKE", "CAR", "SUBWAY", "TRAM", "BUS", "FERRY")
    /** Seen in the fixtures: LONG_DISTANCE, REGIONAL_RAIL. Any mode in neither set skips the itinerary. */
    private val railModes = setOf("RAIL", "HIGHSPEED_RAIL", "LONG_DISTANCE", "NIGHT_RAIL", "REGIONAL_FAST_RAIL", "REGIONAL_RAIL", "SUBURBAN")

    fun page(json: JSONObject, query: PlanQuery, directory: StationDirectory): PlanPage {
        val itineraries = json.optJSONArray("itineraries") ?: throw ProviderError.Malformed("plan response had no itineraries array")
        val journeys = ArrayList<PlannedJourney>()
        var skipped = 0
        for (i in 0 until itineraries.length()) {
            val journey = itineraries.optJSONObject(i)?.let { journey(it, query, directory) }
            if (journey == null) skipped += 1 else journeys += journey
        }
        fun token(key: String): PageToken? = text(json, key)?.let { PageToken(it, query) }
        return PlanPage(journeys, token("previousPageCursor"), token("nextPageCursor"), skipped)
    }

    /** null means "skip and count": see the iOS doc comment. */
    fun journey(itinerary: JSONObject, query: PlanQuery, directory: StationDirectory): PlannedJourney? {
        val legs = itinerary.optJSONArray("legs") ?: return null
        val trains = ArrayList<PlannedLeg.Train>()
        val connectors = ArrayList<MutableList<String>>().apply { add(mutableListOf()) }   // connectors[i] = before trains[i]
        for (i in 0 until legs.length()) {
            val leg = legs.optJSONObject(i) ?: return null
            val mode = text(leg, "mode") ?: return null
            if (mode in connectorModes) { connectors.last().add(mode); continue }
            if (mode !in railModes) return null
            val from = stopCode(leg, "from") ?: return null
            val to = stopCode(leg, "to") ?: return null
            if (directory.station(from) == null || directory.station(to) == null) return null
            val start = instant(text(leg, "scheduledStartTime") ?: text(leg, "startTime")) ?: return null
            val end = instant(text(leg, "scheduledEndTime") ?: text(leg, "endTime")) ?: return null
            val tripId = text(leg, "tripId") ?: return null
            trains += PlannedLeg.Train(from, to, start, end, text(leg, "agencyName") ?: "", text(leg, "headsign") ?: "", tripId)
            connectors.add(mutableListOf())
        }
        val first = trains.firstOrNull() ?: return null
        if (first.from != query.from.id || trains.last().to != query.to.id) return null
        val out = ArrayList<PlannedLeg>()
        for ((i, train) in trains.withIndex()) {
            if (i > 0) {
                val previous = trains[i - 1]
                val minutes = ((train.departure.epochSecond - previous.arrival.epochSecond) / 60).toInt()
                if (minutes < 0) return null
                val kind = when {
                    "SUBWAY" in connectors[i] -> ChangeKind.TUBE
                    previous.to != train.from -> ChangeKind.WALK
                    else -> ChangeKind.SAME_STATION
                }
                out += PlannedLeg.Change(previous.to, train.from, minutes, kind)
            }
            out += train
        }
        return PlannedJourney(out)
    }

    private fun text(o: JSONObject, key: String): String? = if (o.isNull(key)) null else o.optString(key, "").takeIf { it.isNotEmpty() }

    private fun stopCode(leg: JSONObject, end: String): String? = leg.optJSONObject(end)?.let { text(it, "stopCode") }

    /** MOTIS times are ISO-8601 UTC (`...Z`). */
    fun instant(text: String?): Instant? = try { text?.let { Instant.parse(it) } } catch (e: DateTimeParseException) { null }
}
```

- [ ] **Step 9: run, see pass.** Android test command, `--tests "com.trainalarm.app.planning.MotisMapperTest"`. Expected `BUILD SUCCESSFUL`.

- [ ] **Step 10: fixture check and commit**

Run `tools/fixtures/sync_planner.sh --check` (expect `planner fixtures OK (check)`).

```bash
git add tools/fixtures/sync_planner.sh ios/Tests/TrainAlarmTests/Fixtures/motis-plan-*.json android/app/src/test/resources/fixtures/motis-plan-*.json \
  ios/Sources/TrainAlarm/Planning/PlanModels.swift ios/Sources/TrainAlarm/Planning/MotisMapper.swift ios/Tests/TrainAlarmTests/Planning/MotisMapperTests.swift \
  android/app/src/main/java/com/trainalarm/app/planning/PlanModels.kt android/app/src/main/java/com/trainalarm/app/planning/MotisMapper.kt \
  android/app/src/test/java/com/trainalarm/app/planning/MotisMapperTest.kt
git commit -m "Feature: Map planner responses to journeys with changes on both platforms" -m "Pure MotisMapper built from the seven recorded fixtures; connector legs collapse into change rows; unknown modes and half-made itineraries are skipped and counted." -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## 6. Task T3: `MotisPlanner`, `PlannerEndpoint`, config plumbing

**Proves:** A3. The request is built as documented, failures map to the existing `ProviderError` cases, a paging token carries its query, and the resolver never lets the public server or the demo planner into a Release build.

**Files**
- Create `ios/Sources/TrainAlarm/Planning/MotisPlanner.swift`, `ios/Sources/TrainAlarm/Planning/PlannerEndpoint.swift`
- Modify `ios/Sources/TrainAlarm/App/RttEndpoint.swift` (generalise the placeholder; defaults keep every existing call and test unchanged)
- Modify `ios/project.yml` (two Info.plist keys), `ios/Config/Base.xcconfig`, `ios/Config/Release.xcconfig`, create `ios/Config/Planner.xcconfig.example`, modify `.gitignore`
- Create `ios/Tests/TrainAlarmTests/Planning/MotisPlannerTests.swift`, `ios/Tests/TrainAlarmTests/Planning/PlannerEndpointTests.swift`; modify `ios/Tests/TrainAlarmTests/App/RttEndpointTests.swift`
- Create `android/app/src/main/java/com/trainalarm/app/planning/MotisPlanner.kt`, `.../planning/PlannerEndpoint.kt`
- Create `android/app/src/debug/java/com/trainalarm/app/planning/PlannerEntry.kt`, `android/app/src/release/java/com/trainalarm/app/planning/PlannerEntry.kt`
- Modify `android/app/src/main/java/com/trainalarm/app/RttEndpoint.kt`, `android/app/build.gradle.kts`
- Create `android/app/src/test/java/com/trainalarm/app/planning/MotisPlannerTest.kt`, `PlannerEndpointTest.kt`; `android/app/src/testDebug/java/com/trainalarm/app/planning/PlannerEntryDebugTest.kt`, `android/app/src/testRelease/java/com/trainalarm/app/planning/PlannerEntryReleaseTest.kt`; modify `android/app/src/test/java/com/trainalarm/app/RttEndpointTest.kt`

### T3-iOS

- [ ] **Step 1: failing tests.** `ios/Tests/TrainAlarmTests/Planning/PlannerEndpointTests.swift`:

```swift
import XCTest
@testable import TrainAlarm

/// The resolver table (spec section 3). Android ports these rows (PlannerEndpointTest.kt). Tests run in Debug, so the
/// Debug-only cases exist; a Release build has no `.publicServer` and no `.demo` at all.
final class PlannerEndpointTests: XCTestCase {
    private func url(_ s: String) -> URL { URL(string: s)! }
    private func resolve(_ base: String?, debug: Bool, demo: Bool = false) -> PlannerEndpoint {
        PlannerEndpoint.resolve(baseURL: base, isDebug: debug, demo: demo)
    }

    func testDemoWinsInDebugEvenWithAUrl() {
        XCTAssertEqual(resolve("https://planner.example.com", debug: true, demo: true), .demo)
        XCTAssertEqual(resolve(nil, debug: true, demo: true), .demo)
    }
    func testDebugWithNoUrlUsesThePublicServer() {
        let expected = PlannerEndpoint.publicServer(baseURL: url("https://api.transitous.org/api/v6"))
        XCTAssertEqual(resolve(nil, debug: true), expected)
        XCTAssertEqual(resolve("   ", debug: true), expected)
        XCTAssertEqual(resolve("$(PLANNER_BASE_URL)", debug: true), expected)   // the unexpanded build setting counts as no URL
    }
    func testAValidHttpsUrlIsCustomInBothBuilds() {
        XCTAssertEqual(resolve("https://Planner.Example.com/api/v6/", debug: true), .custom(baseURL: url("https://planner.example.com/api/v6")))
        XCTAssertEqual(resolve("https://planner.example.com/api/v6", debug: false), .custom(baseURL: url("https://planner.example.com/api/v6")))
    }
    func testLoopbackHttpIsCustomOnlyInDebug() {
        XCTAssertEqual(resolve("http://localhost:8080", debug: true), .custom(baseURL: url("http://localhost:8080")))
        XCTAssertEqual(resolve("http://localhost:8080", debug: false), .unavailable)
    }
    func testAnInvalidUrlIsUnavailableNotThePublicServer() {
        for bad in ["not a url", "http://planner.example.com", "ftp://x.example.com", "https://u:p@x.example.com", "https://x.example.com/?q=1"] {
            XCTAssertEqual(resolve(bad, debug: true), .unavailable, bad)
            XCTAssertEqual(resolve(bad, debug: false), .unavailable, bad)
        }
    }
    func testReleaseWithNoUrlHasNoPlannerAndIgnoresTheDemoFlag() {
        XCTAssertEqual(resolve(nil, debug: false), .unavailable)
        XCTAssertEqual(resolve("$(PLANNER_BASE_URL)", debug: false), .unavailable)
        XCTAssertEqual(resolve(nil, debug: false, demo: true), .unavailable)
    }
    func testUserAgentNamesTheAppAndOnlyAddsAContactWhenThereIsOne() {
        XCTAssertEqual(PlannerEndpoint.userAgent(version: "0.1", contact: nil), "TrainAlarm/0.1")
        XCTAssertEqual(PlannerEndpoint.userAgent(version: "0.1", contact: "  "), "TrainAlarm/0.1")
        XCTAssertEqual(PlannerEndpoint.userAgent(version: "0.1", contact: "$(PLANNER_CONTACT)"), "TrainAlarm/0.1")
        XCTAssertEqual(PlannerEndpoint.userAgent(version: "0.1", contact: "mailto:hello@example.com"), "TrainAlarm/0.1 (mailto:hello@example.com)")
    }
}
```

Add to `RttEndpointTests.swift`:

```swift
    func testTheValidatorTakesItsPlaceholderAsAParameter() {
        XCTAssertNil(RttEndpoint.validatedBaseURL("$(PLANNER_BASE_URL)", isDebug: true, placeholder: "$(PLANNER_BASE_URL)"))
        XCTAssertNil(RttEndpoint.parseBuildValue("$(PLANNER_BASE_URL)", placeholder: "$(PLANNER_BASE_URL)"))
        XCTAssertEqual(RttEndpoint.parseBuildValue(" https://x.example.com ", placeholder: "$(PLANNER_BASE_URL)"), "https://x.example.com")
        XCTAssertNil(RttEndpoint.validatedBaseURL("$(RTT_PROXY_BASE_URL)", isDebug: false))   // the default is unchanged
    }
```

`ios/Tests/TrainAlarmTests/Planning/MotisPlannerTests.swift`:

```swift
import XCTest
@testable import TrainAlarm

final class MotisPlannerTests: XCTestCase {
    private let base = URL(string: "https://api.transitous.org/api/v6")!
    private let departAt = ISO8601DateFormatter().date(from: "2026-12-23T08:00:00Z")!
    private var directory: StationDirectory!

    override func setUpWithError() throws {
        directory = try StationDirectory.load()
        StubURLProtocol.script = []
        StubURLProtocol.requests = []
        StubURLProtocol.delay = 0
    }

    private func session() -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StubURLProtocol.self]
        return URLSession(configuration: configuration)
    }
    private func planner(base: URL? = nil, now: Date? = nil) -> MotisPlanner {
        MotisPlanner(baseURL: base ?? self.base, directory: directory, userAgent: "TrainAlarm/0.1 (test)", session: session(),
                     now: { now ?? self.departAt })
    }
    private func fixtureData(_ name: String) throws -> Data {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: name, withExtension: "json", subdirectory: "Fixtures"))
        return try Data(contentsOf: url)
    }
    private func query(_ from: String = "RDG", _ to: String = "PAD", when: PlanWhen? = nil) -> PlanQuery {
        PlanQuery(from: directory.station(crs: from)!, to: directory.station(crs: to)!, when: when ?? .departAt(departAt))
    }
    private func items(_ request: URLRequest) -> [String: String] {
        let components = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)!
        return Dictionary(uniqueKeysWithValues: (components.queryItems ?? []).map { ($0.name, $0.value ?? "") })
    }
    private func thrown(_ op: () async throws -> Void) async -> Error? { do { try await op(); return nil } catch { return error } }

    func testRequestCarriesTheDocumentedParameters() async throws {
        StubURLProtocol.reply = .response(status: 200, body: try fixtureData("motis-plan-direct"))
        let page = try await planner().plan(query(), page: nil)
        let request = try XCTUnwrap(StubURLProtocol.requests.first)
        XCTAssertEqual(request.url?.host, "api.transitous.org")
        XCTAssertEqual(request.url?.path, "/api/v6/plan")
        XCTAssertEqual(items(request), [
            "fromPlace": "51.458786,-0.971863", "toPlace": "51.515996,-0.176174", "transitModes": "RAIL",
            "maxPreTransitTime": "60", "maxPostTransitTime": "60", "detailedTransfers": "false",
            "time": "2026-12-23T08:00:00Z", "arriveBy": "false", "numItineraries": "5",
        ])
        XCTAssertEqual(request.value(forHTTPHeaderField: "User-Agent"), "TrainAlarm/0.1 (test)")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Accept"), "application/json")
        XCTAssertEqual(page.journeys.count, 4)
    }

    func testArriveByAndACursorRepeatTheFullQuery() async throws {
        StubURLProtocol.script = [.response(status: 200, body: try fixtureData("motis-plan-arrive-by")),
                                  .response(status: 200, body: try fixtureData("motis-plan-direct-next"))]
        let q = query(when: .arriveBy(departAt))
        let first = try await planner().plan(q, page: nil)
        XCTAssertEqual(items(StubURLProtocol.requests[0])["arriveBy"], "true")
        let later = try XCTUnwrap(first.laterToken)
        // Even if a caller passes another query, the token's own query is the one sent.
        _ = try await planner().plan(query("PAD", "RDG"), page: later)
        let second = items(StubURLProtocol.requests[1])
        XCTAssertEqual(second["pageCursor"], "LATER|1798020060")
        XCTAssertEqual(second["fromPlace"], "51.458786,-0.971863")
        XCTAssertEqual(second["arriveBy"], "true")
        XCTAssertEqual(second["time"], "2026-12-23T08:00:00Z")
        XCTAssertEqual(second["transitModes"], "RAIL")
    }

    func testNowIsResolvedByTheClockAndCarriedInTheToken() async throws {
        let now = ISO8601DateFormatter().date(from: "2026-12-23T07:30:00Z")!
        StubURLProtocol.reply = .response(status: 200, body: try fixtureData("motis-plan-direct"))
        let page = try await planner(now: now).plan(query(when: .now), page: nil)
        XCTAssertEqual(items(try XCTUnwrap(StubURLProtocol.requests.first))["time"], "2026-12-23T07:30:00Z")
        XCTAssertEqual(page.laterToken?.query.when, .departAt(now))
    }

    func testEveryFixtureIsPairedWithItsQueryThroughTheManifest() async throws {
        let manifest = try XCTUnwrap(JSONSerialization.jsonObject(with: fixtureData("motis-plan-manifest")) as? [String: Any])
        let files = try XCTUnwrap(manifest["files"] as? [String: [String: String]])
        let fixed = try XCTUnwrap(manifest["fixedParams"] as? [String: String])
        XCTAssertEqual(files.count, 7)
        for (name, entry) in files {
            StubURLProtocol.requests = []
            StubURLProtocol.reply = .response(status: 200, body: try fixtureData((name as NSString).deletingPathExtension))
            let time = ISO8601DateFormatter().date(from: entry["time"]!)!
            let q = query(entry["from"]!, entry["to"]!, when: entry["arriveBy"] == "true" ? .arriveBy(time) : .departAt(time))
            let token = entry["pageCursor"].map { PageToken(cursor: $0, query: q) }
            _ = try await planner().plan(q, page: token)
            let sent = items(try XCTUnwrap(StubURLProtocol.requests.first))
            XCTAssertEqual(sent["time"], entry["time"], name)
            XCTAssertEqual(sent["arriveBy"], entry["arriveBy"] ?? "false", name)
            XCTAssertEqual(sent["pageCursor"], entry["pageCursor"], name)
            for (key, value) in fixed { XCTAssertEqual(sent[key], value, "\(name) \(key)") }
        }
    }

    func testAnEmptyResultIsAnEmptyPage() async throws {
        StubURLProtocol.reply = .response(status: 200, body: try fixtureData("motis-plan-beyond-horizon"))
        let page = try await planner().plan(query(), page: nil)
        XCTAssertTrue(page.journeys.isEmpty)
    }

    func testFailuresMapToTheExistingProviderErrors() async throws {
        let cases: [(StubURLProtocol.Reply, ProviderError)] = [
            (.response(status: 400, body: Data(#"{"error":"missing parameter: fromPlace"}"#.utf8)), .http(400)),
            (.response(status: 404, body: Data()), .http(404)),
            (.response(status: 500, body: Data()), .http(500)),
            (.response(status: 429, body: Data(), headers: ["Retry-After": "30"]), .rateLimited(retryAfter: 30)),
            (.fail(.timedOut), .network("The request timed out.")),
            (.nonHTTP, .network("response was not HTTP")),
            (.response(status: 200, body: Data()), .malformed("empty response body")),
            (.response(status: 200, body: Data("[]".utf8)), .malformed("top-level response was not a JSON object")),
        ]
        for (reply, expected) in cases {
            StubURLProtocol.reply = reply
            let error = await thrown { _ = try await planner().plan(query(), page: nil) }
            XCTAssertEqual(error as? ProviderError, expected, "\(reply)")
        }
        StubURLProtocol.reply = .response(status: 200, body: Data("not json".utf8))
        let bad = await thrown { _ = try await planner().plan(query(), page: nil) }
        guard case .malformed(let reason)? = bad as? ProviderError else { return XCTFail("expected malformed, got \(String(describing: bad))") }
        XCTAssertTrue(reason.hasPrefix("invalid JSON"))
    }

    func testCancellationStaysCancellation() async {
        StubURLProtocol.reply = .fail(.cancelled)
        let error = await thrown { _ = try await planner().plan(query(), page: nil) }
        XCTAssertTrue(error is CancellationError)
    }

    func testAStationWithNoCoordinatesThrowsMalformedAndSendsNothing() async {
        let none = Station(id: "XXX", name: "Nowhere", latitude: 0, longitude: 0)
        let error = await thrown { _ = try await planner().plan(PlanQuery(from: none, to: directory.station(crs: "PAD")!, when: .now), page: nil) }
        XCTAssertEqual(error as? ProviderError, .malformed("a station has no coordinates"))
        XCTAssertTrue(StubURLProtocol.requests.isEmpty)
    }

    func testABaseUrlWithATrailingSlashAndAQueryIsNormalised() async throws {
        StubURLProtocol.reply = .response(status: 200, body: try fixtureData("motis-plan-direct"))
        _ = try await planner(base: URL(string: "https://planner.example.com/api/v6/?x=1#f")!).plan(query(), page: nil)
        let url = try XCTUnwrap(StubURLProtocol.requests.first?.url)
        XCTAssertEqual(url.path, "/api/v6/plan")
        XCTAssertFalse(url.absoluteString.contains("x=1"))
        XCTAssertFalse(url.absoluteString.contains("#"))
    }
}
```

- [ ] **Step 2: run, see fail.** iOS test command with `-only-testing:TrainAlarmTests/MotisPlannerTests -only-testing:TrainAlarmTests/PlannerEndpointTests -only-testing:TrainAlarmTests/RttEndpointTests`. Expected: `cannot find 'MotisPlanner' in scope`, `** TEST FAILED **`.

- [ ] **Step 3: implement.** In `RttEndpoint.swift` change the two helpers (everything else stays):

```swift
    static let proxyPlaceholder = "$(RTT_PROXY_BASE_URL)"

    static func validatedBaseURL(_ raw: String?, isDebug: Bool, placeholder: String = RttEndpoint.proxyPlaceholder) -> URL? {
        guard let text = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty,
              text != placeholder,
              var components = URLComponents(string: text),
              // ... the rest of the existing guard and body are unchanged
```

```swift
    /// Reads the Info.plist value: nil for nothing, whitespace, or the unexpanded build-setting placeholder.
    static func parseBuildValue(_ raw: Any?, placeholder: String = RttEndpoint.proxyPlaceholder) -> String? {
        guard let text = (raw as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
              !text.isEmpty, text != placeholder else { return nil }
        return text
    }
```

`ios/Sources/TrainAlarm/Planning/PlannerEndpoint.swift`:

```swift
import Foundation

/// Where journey plans come from, decided once at launch. Pure (no Bundle, no compile flags beyond `#if DEBUG` around
/// the cases that must not exist in Release), mirroring `RttEndpoint`. Android: `PlannerEndpoint.kt`.
enum PlannerEndpoint: Equatable {
    /// A planner the developer configured (a self-hosted MOTIS): a valid https URL, or loopback in Debug.
    case custom(baseURL: URL)
    /// No planner: the Plan tab keeps today's live-board behaviour.
    case unavailable
    #if DEBUG
    /// The public Transitous server, for developer builds only (its terms do not allow a shipped app).
    case publicServer(baseURL: URL)
    /// Canned journeys (`DemoPlanner`).
    case demo
    #endif

    static let placeholder = "$(PLANNER_BASE_URL)"
    static let contactPlaceholder = "$(PLANNER_CONTACT)"

    #if DEBUG
    static let publicBaseURL = URL(string: "https://api.transitous.org/api/v6")!
    #endif

    /// - Debug and `demo`: `.demo`. Else no (or placeholder) URL: Debug gives the public server, Release gives `.unavailable`.
    /// - A URL that fails validation is `.unavailable` (never the public server). A valid one is `.custom`.
    static func resolve(baseURL: String?, isDebug: Bool, demo: Bool) -> PlannerEndpoint {
        #if DEBUG
        if isDebug && demo { return .demo }
        #endif
        guard let cleaned = RttEndpoint.parseBuildValue(baseURL, placeholder: placeholder) else {
            #if DEBUG
            if isDebug { return .publicServer(baseURL: publicBaseURL) }
            #endif
            return .unavailable
        }
        guard let url = RttEndpoint.validatedBaseURL(cleaned, isDebug: isDebug, placeholder: placeholder) else { return .unavailable }
        return .custom(baseURL: url)
    }

    static func userAgent(version: String, contact: String?) -> String {
        let text = contact?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return text.isEmpty || text == contactPlaceholder ? "TrainAlarm/\(version)" : "TrainAlarm/\(version) (\(text))"
    }

    static var buildBaseURL: String? { RttEndpoint.parseBuildValue(Bundle.main.object(forInfoDictionaryKey: "PlannerBaseURL"), placeholder: placeholder) }
    static var buildContact: String? { RttEndpoint.parseBuildValue(Bundle.main.object(forInfoDictionaryKey: "PlannerContact"), placeholder: contactPlaceholder) }
    static var appVersion: String { Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0" }
}
```

`ios/Sources/TrainAlarm/Planning/MotisPlanner.swift`:

```swift
import Foundation

/// The MOTIS 2 `/plan` client. HTTP goes through a `URLSession`, the same seam `RttProvider` uses, so tests pass an
/// ephemeral session whose `protocolClasses` is `StubURLProtocol`.
final class MotisPlanner: JourneyPlanner {
    static let timeout: TimeInterval = 20

    private let baseURL: URL
    private let directory: StationDirectory
    private let userAgent: String
    private let session: URLSession
    private let now: () -> Date

    init(baseURL: URL, directory: StationDirectory, userAgent: String, session: URLSession = .shared,
         now: @escaping () -> Date = Date.init) {
        self.baseURL = Self.normalised(baseURL)
        self.directory = directory
        self.userAgent = userAgent
        self.session = session
        self.now = now
    }

    func plan(_ query: PlanQuery, page: PageToken?) async throws -> PlanPage {
        let effective = page?.query ?? Self.resolved(query, now: now())
        let request = try Self.request(baseURL: baseURL, query: effective, cursor: page?.cursor, userAgent: userAgent)
        let json = try await send(request)
        return try MotisMapper.page(json, query: effective, directory: directory)
    }

    /// `now` becomes a fixed departure, so a later page asks about the same moment.
    static func resolved(_ query: PlanQuery, now: Date) -> PlanQuery {
        if case .now = query.when { return PlanQuery(from: query.from, to: query.to, when: .departAt(now)) }
        return query
    }

    static func request(baseURL: URL, query: PlanQuery, cursor: String?, userAgent: String) throws -> URLRequest {
        guard query.from.hasCoordinate, query.to.hasCoordinate else { throw ProviderError.malformed("a station has no coordinates") }
        let time: Date, arriveBy: Bool
        switch query.when {
        case .now: throw ProviderError.malformed("the query time was not resolved")
        case .departAt(let date): (time, arriveBy) = (date, false)
        case .arriveBy(let date): (time, arriveBy) = (date, true)
        }
        var items = [
            "fromPlace": place(query.from), "toPlace": place(query.to), "transitModes": "RAIL",
            "maxPreTransitTime": String(PlanConfig.walkCapSeconds), "maxPostTransitTime": String(PlanConfig.walkCapSeconds),
            "detailedTransfers": "false", "time": ISO8601DateFormatter().string(from: time),
            "arriveBy": arriveBy ? "true" : "false", "numItineraries": String(PlanConfig.pageSize),
        ]
        if let cursor { items["pageCursor"] = cursor }
        var components = URLComponents(url: baseURL.appendingPathComponent("plan"), resolvingAgainstBaseURL: false)!
        components.queryItems = items.sorted { $0.key < $1.key }.map { URLQueryItem(name: $0.key, value: $0.value) }
        var request = URLRequest(url: components.url!, timeoutInterval: timeout)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        return request
    }

    /// "lat,lon" with six decimals, identical on both platforms (no exponent form).
    private static func place(_ station: Station) -> String { String(format: "%.6f,%.6f", station.latitude, station.longitude) }

    private static func normalised(_ url: URL) -> URL {
        guard var components = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return url }
        components.query = nil
        components.fragment = nil
        while components.path.hasSuffix("/") { components.path.removeLast() }
        return components.url ?? url
    }

    /// One round trip. Transport failures map to `ProviderError`; cancellation stays `CancellationError`.
    private func send(_ request: URLRequest) async throws -> [String: Any] {
        let result: (Data, URLResponse)
        do { result = try await session.data(for: request) }
        catch let error as URLError where error.code == .cancelled { throw CancellationError() }
        catch let error as URLError { throw ProviderError.network(error.localizedDescription) }
        guard let http = result.1 as? HTTPURLResponse else { throw ProviderError.network("response was not HTTP") }
        if http.statusCode == 429 { throw ProviderError.rateLimited(retryAfter: RetryAfter.parse(http)) }
        guard (200...299).contains(http.statusCode) else { throw ProviderError.http(http.statusCode) }
        guard !result.0.isEmpty else { throw ProviderError.malformed("empty response body") }
        let object: Any
        do { object = try JSONSerialization.jsonObject(with: result.0) }
        catch { throw ProviderError.malformed("invalid JSON: \(error.localizedDescription)") }
        guard let json = object as? [String: Any] else { throw ProviderError.malformed("top-level response was not a JSON object") }
        return json
    }
}
```

Config files. `ios/project.yml`, under `info: properties:` after `RTTProxyBaseURL`:

```yaml
        PlannerBaseURL: "$(PLANNER_BASE_URL)"
        PlannerContact: "$(PLANNER_CONTACT)"
```

Append to `ios/Config/Base.xcconfig` and to `ios/Config/Release.xcconfig` (the `PLANNER_*` lines are the only difference in meaning: Debug with an empty URL reaches the public server in code, Release with an empty URL has no planner):

```
// Journey planner (route search): see Planner.xcconfig.example. Empty here means: Debug uses the public Transitous
// server (developer builds only), Release has no planner and the Plan tab shows today's live board.
PLANNER_BASE_URL =
PLANNER_CONTACT =
#include? "Planner.xcconfig"
```

Create `ios/Config/Planner.xcconfig.example`:

```
// Optional, gitignored. Copy to Planner.xcconfig and set the journey planner base URL (no real URL is committed).
//
// TRAP: in an xcconfig, "//" starts a comment, so write the URL with an empty "$()" between the slashes.
// The base includes the API version, for example a self-hosted MOTIS at /api/v6:
PLANNER_BASE_URL = https:/$()/your-motis.example.com/api/v6
// The contact the public server's terms ask for in the User-Agent. Leave blank until Xavier decides (docs/needs-xavier.md).
// An email or a URL; a URL needs the same "$()" trick.
PLANNER_CONTACT =
```

Add `ios/Config/Planner.xcconfig` to `.gitignore` under the `ios/Config/Proxy.xcconfig` line.

- [ ] **Step 4: run, see pass.** Same command as Step 2. Expected `** TEST SUCCEEDED **` (RttEndpointTests keeps all its existing rows).

### T3-Android

- [ ] **Step 5: failing tests.** `android/app/src/test/java/com/trainalarm/app/planning/PlannerEndpointTest.kt`:

```kotlin
package com.trainalarm.app.planning

import org.junit.Assert.assertEquals
import org.junit.Test

/** The resolver table (spec section 3); the iOS suite carries the same rows. */
class PlannerEndpointTest {
    private val publicUrl = "https://api.transitous.org/api/v6"
    private fun resolve(base: String?, debug: Boolean, publicUrl: String? = this.publicUrl) =
        PlannerEndpoint.resolve(base, debug, publicUrl)

    // The demo planner has no row here: on Android the debug `DemoEntry` builds it and never asks this resolver.
    @Test fun debugWithNoUrlUsesThePublicServer() {
        val expected = PlannerEndpoint.Public(publicUrl)
        assertEquals(expected, resolve(null, debug = true))
        assertEquals(expected, resolve("   ", debug = true))
        assertEquals(expected, resolve("\$(PLANNER_BASE_URL)", debug = true))
    }
    @Test fun aValidHttpsUrlIsCustomInBothBuilds() {
        assertEquals(PlannerEndpoint.Custom("https://planner.example.com/api/v6"), resolve("https://Planner.Example.com/api/v6/", debug = true))
        assertEquals(PlannerEndpoint.Custom("https://planner.example.com/api/v6"), resolve("https://planner.example.com/api/v6", debug = false))
    }
    @Test fun loopbackHttpIsCustomOnlyInDebug() {
        assertEquals(PlannerEndpoint.Custom("http://localhost:8080"), resolve("http://localhost:8080", debug = true))
        assertEquals(PlannerEndpoint.Custom("http://10.0.2.2:8080"), resolve("http://10.0.2.2:8080", debug = true))
        assertEquals(PlannerEndpoint.Unavailable, resolve("http://localhost:8080", debug = false))
    }
    @Test fun anInvalidUrlIsUnavailableNotThePublicServer() {
        for (bad in listOf("not a url", "http://planner.example.com", "ftp://x.example.com", "https://u:p@x.example.com", "https://x.example.com/?q=1")) {
            assertEquals(bad, PlannerEndpoint.Unavailable, resolve(bad, debug = true))
            assertEquals(bad, PlannerEndpoint.Unavailable, resolve(bad, debug = false))
        }
    }
    @Test fun releaseWithNoUrlHasNoPlannerAndIgnoresThePublicUrl() {
        assertEquals(PlannerEndpoint.Unavailable, resolve(null, debug = false))
        assertEquals(PlannerEndpoint.Unavailable, resolve("\$(PLANNER_BASE_URL)", debug = false))
        assertEquals(PlannerEndpoint.Unavailable, resolve(null, debug = false, publicUrl = "https://x.example.com"))    // never used in release
        assertEquals(PlannerEndpoint.Unavailable, resolve(null, debug = true, publicUrl = null))    // a release source set supplies no public URL
    }
    @Test fun userAgentNamesTheAppAndOnlyAddsAContactWhenThereIsOne() {
        assertEquals("TrainAlarm/0.1", PlannerEndpoint.userAgent("0.1", null))
        assertEquals("TrainAlarm/0.1", PlannerEndpoint.userAgent("0.1", "  "))
        assertEquals("TrainAlarm/0.1 (mailto:hello@example.com)", PlannerEndpoint.userAgent("0.1", "mailto:hello@example.com"))
    }
}
```

`android/app/src/testDebug/java/com/trainalarm/app/planning/PlannerEntryDebugTest.kt`:

```kotlin
package com.trainalarm.app.planning

import org.junit.Assert.assertEquals
import org.junit.Test

class PlannerEntryDebugTest {
    @Test fun debugBuildsKnowThePublicServer() = assertEquals("https://api.transitous.org/api/v6", PlannerEntry.publicBaseUrl)
}
```

`android/app/src/testRelease/java/com/trainalarm/app/planning/PlannerEntryReleaseTest.kt`:

```kotlin
package com.trainalarm.app.planning

import org.junit.Assert.assertNull
import org.junit.Test

class PlannerEntryReleaseTest {
    @Test fun releaseBuildsContainNoPublicServerUrl() = assertNull(PlannerEntry.publicBaseUrl)
}
```

Add to `RttEndpointTest.kt`:

```kotlin
    @Test fun theValidatorTakesItsPlaceholderAsAParameter() {
        assertNull(RttEndpoint.validatedBaseUrl("\$(PLANNER_BASE_URL)", isDebug = true, placeholder = "\$(PLANNER_BASE_URL)"))
        assertNull(RttEndpoint.parseBuildValue("\$(PLANNER_BASE_URL)", "\$(PLANNER_BASE_URL)"))
        assertEquals("https://x.example.com", RttEndpoint.parseBuildValue(" https://x.example.com ", "\$(PLANNER_BASE_URL)"))
        assertNull(RttEndpoint.validatedBaseUrl("\$(RTT_PROXY_BASE_URL)", isDebug = false))   // the default is unchanged
    }
```

`android/app/src/test/java/com/trainalarm/app/planning/MotisPlannerTest.kt`:

```kotlin
package com.trainalarm.app.planning

import com.trainalarm.app.provider.HttpResult
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.ScriptedTransport
import com.trainalarm.app.provider.StationDirectory
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MotisPlannerTest {
    private val base = "https://api.transitous.org/api/v6"
    private val departAt = Instant.parse("2026-12-23T08:00:00Z")
    private val directory = StationDirectory.parse(File("src/main/assets/stations.json").readText(Charsets.UTF_8))

    private fun fixture(name: String) = javaClass.getResourceAsStream("/fixtures/$name.json")!!.bufferedReader().readText()
    private fun ok(name: String) = HttpResult(200, fixture(name))
    private fun planner(t: ScriptedTransport, baseUrl: String = base, now: Instant = departAt) =
        MotisPlanner(baseUrl, directory, "TrainAlarm/0.1 (test)", t) { now }
    private fun query(from: String = "RDG", to: String = "PAD", timing: PlanWhen = PlanWhen.DepartAt(departAt)) =
        PlanQuery(directory.station(from)!!, directory.station(to)!!, timing)
    private fun items(url: String): Map<String, String> = url.substringAfter('?').split('&').associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }
    private fun thrown(block: suspend () -> Unit): Throwable? = runBlocking { try { block(); null } catch (e: Throwable) { e } }

    @Test fun requestCarriesTheDocumentedParameters() = runBlocking<Unit> {
        val t = ScriptedTransport(ok("motis-plan-direct"))
        val page = planner(t).plan(query())
        val (url, headers) = t.requests.single()
        assertTrue(url, url.startsWith("https://api.transitous.org/api/v6/plan?"))
        assertEquals(mapOf(
            "fromPlace" to "51.458786,-0.971863", "toPlace" to "51.515996,-0.176174", "transitModes" to "RAIL",
            "maxPreTransitTime" to "60", "maxPostTransitTime" to "60", "detailedTransfers" to "false",
            "time" to "2026-12-23T08:00:00Z", "arriveBy" to "false", "numItineraries" to "5"
        ), items(url))
        assertEquals("TrainAlarm/0.1 (test)", headers["User-Agent"])
        assertEquals("application/json", headers["Accept"])
        assertEquals(4, page.journeys.size)
    }

    @Test fun arriveByAndACursorRepeatTheFullQuery() = runBlocking<Unit> {
        val t = ScriptedTransport(ok("motis-plan-arrive-by"), ok("motis-plan-direct-next"))
        val first = planner(t).plan(query(timing = PlanWhen.ArriveBy(departAt)))
        assertEquals("true", items(t.requests[0].first)["arriveBy"])
        planner(t).plan(query("PAD", "RDG"), first.laterToken)       // the token's own query wins
        val second = items(t.requests[1].first)
        assertEquals("LATER|1798020060", second["pageCursor"])
        assertEquals("51.458786,-0.971863", second["fromPlace"])
        assertEquals("true", second["arriveBy"])
        assertEquals("2026-12-23T08:00:00Z", second["time"])
        assertEquals("RAIL", second["transitModes"])
    }

    @Test fun nowIsResolvedByTheClockAndCarriedInTheToken() = runBlocking<Unit> {
        val now = Instant.parse("2026-12-23T07:30:00Z")
        val t = ScriptedTransport(ok("motis-plan-direct"))
        val page = planner(t, now = now).plan(query(timing = PlanWhen.Now))
        assertEquals("2026-12-23T07:30:00Z", items(t.requests.single().first)["time"])
        assertEquals(PlanWhen.DepartAt(now), page.laterToken?.query?.timing)
    }

    @Test fun everyFixtureIsPairedWithItsQueryThroughTheManifest() = runBlocking<Unit> {
        val manifest = JSONObject(fixture("motis-plan-manifest"))
        val files = manifest.getJSONObject("files")
        val fixed = manifest.getJSONObject("fixedParams")
        assertEquals(7, files.length())
        for (name in files.keys()) {
            val entry = files.getJSONObject(name)
            val t = ScriptedTransport(ok(name.removeSuffix(".json")))
            val time = Instant.parse(entry.getString("time"))
            val q = query(entry.getString("from"), entry.getString("to"),
                if (entry.optString("arriveBy") == "true") PlanWhen.ArriveBy(time) else PlanWhen.DepartAt(time))
            val token = if (entry.has("pageCursor")) PageToken(entry.getString("pageCursor"), q) else null
            planner(t).plan(q, token)
            val sent = items(t.requests.single().first)
            assertEquals(name, entry.getString("time"), sent["time"])
            assertEquals(name, entry.optString("arriveBy", "false"), sent["arriveBy"])
            assertEquals(name, if (entry.has("pageCursor")) entry.getString("pageCursor") else null, sent["pageCursor"])
            for (key in fixed.keys()) assertEquals("$name $key", fixed.getString(key), sent[key])
        }
    }

    @Test fun anEmptyResultIsAnEmptyPage() = runBlocking<Unit> {
        assertTrue(planner(ScriptedTransport(ok("motis-plan-beyond-horizon"))).plan(query()).journeys.isEmpty())
    }

    @Test fun failuresMapToTheExistingProviderErrors() {
        fun error(reply: Any): Throwable? = thrown { planner(ScriptedTransport(reply)).plan(query()) }
        assertEquals(400, (error(HttpResult(400, """{"error":"missing parameter: fromPlace"}""")) as ProviderError.Http).code)
        assertEquals(404, (error(HttpResult(404, "")) as ProviderError.Http).code)
        assertEquals(500, (error(HttpResult(500, "")) as ProviderError.Http).code)
        assertEquals(30L, (error(HttpResult(429, "", mapOf("retry-after" to "30"))) as ProviderError.RateLimited).retryAfterSeconds)
        assertTrue(error(SocketTimeoutException("timed out")) is ProviderError.Network)
        assertTrue(error(IOException("no route")) is ProviderError.Network)
        assertEquals("empty response body", (error(HttpResult(200, "")) as ProviderError.Malformed).reason)
        assertEquals("top-level response was not a JSON object", (error(HttpResult(200, "[]")) as ProviderError.Malformed).reason)
        assertTrue((error(HttpResult(200, "not json")) as ProviderError.Malformed).reason.startsWith("invalid JSON"))
    }

    @Test fun cancellationStaysCancellation() {
        val transport = object : com.trainalarm.app.provider.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): HttpResult = throw CancellationException("cancelled")
        }
        assertTrue(thrown { MotisPlanner(base, directory, "ua", transport).plan(query()) } is CancellationException)
    }

    @Test fun aStationWithNoCoordinatesThrowsMalformedAndSendsNothing() {
        val t = ScriptedTransport()
        val none = com.trainalarm.app.model.Station("XXX", "Nowhere", 0.0, 0.0)
        val error = thrown { planner(t).plan(PlanQuery(none, directory.station("PAD")!!, PlanWhen.Now)) }
        assertEquals("a station has no coordinates", (error as ProviderError.Malformed).reason)
        assertTrue(t.requests.isEmpty())
    }

    @Test fun aBaseUrlWithATrailingSlashAndAQueryIsNormalised() = runBlocking<Unit> {
        val t = ScriptedTransport(ok("motis-plan-direct"))
        planner(t, "https://planner.example.com/api/v6/?x=1#f").plan(query())
        val url = t.requests.single().first
        assertTrue(url, url.startsWith("https://planner.example.com/api/v6/plan?"))
        assertFalse(url.contains("x=1"))
        assertFalse(url.contains("#"))
    }
}
```

- [ ] **Step 6: run, see fail.** Android test command with `--tests "com.trainalarm.app.planning.MotisPlannerTest" --tests "com.trainalarm.app.planning.PlannerEndpointTest" --tests "com.trainalarm.app.RttEndpointTest"`. Expected: `Unresolved reference: MotisPlanner`.

- [ ] **Step 7: implement.** `RttEndpoint.kt`: make the placeholder a parameter (defaults keep callers working):

```kotlin
        private const val PLACEHOLDER = "\$(RTT_PROXY_BASE_URL)"
        // ...
        fun validatedBaseUrl(raw: String?, isDebug: Boolean, placeholder: String = PLACEHOLDER): String? {
            val text = raw?.trim() ?: return null
            if (text.isEmpty() || text == placeholder) return null
            // ... rest unchanged
        }

        /** Reads the BuildConfig value: null for nothing, whitespace, or the unexpanded placeholder. */
        fun parseBuildValue(raw: String?, placeholder: String = PLACEHOLDER): String? =
            raw?.trim()?.takeIf { it.isNotEmpty() && it != placeholder }
```

`android/app/src/main/java/com/trainalarm/app/planning/PlannerEndpoint.kt`:

```kotlin
package com.trainalarm.app.planning

import com.trainalarm.app.RttEndpoint

/** Where journey plans come from, decided once at launch. Pure; mirrors `PlannerEndpoint.swift`. */
sealed class PlannerEndpoint {
    /** A planner the developer configured: a valid https URL, or loopback (or the emulator host) in debug. */
    data class Custom(val baseUrl: String) : PlannerEndpoint()
    /** The public Transitous server, developer builds only. */
    data class Public(val baseUrl: String) : PlannerEndpoint()
    data object Unavailable : PlannerEndpoint()

    companion object {
        private const val PLACEHOLDER = "\$(PLANNER_BASE_URL)"

        /**
         * [publicBaseUrl] comes from the debug source set (`PlannerEntry`); the release source set supplies null, so the
         * public server's address is not in a release build at all (the `Public` class exists in every build, but carries no address of its own). No (or placeholder) URL:
         * debug with a public URL gives [Public], anything else [Unavailable]. An invalid URL is [Unavailable].
         */
        fun resolve(baseUrl: String?, isDebug: Boolean, publicBaseUrl: String?): PlannerEndpoint {
            val cleaned = RttEndpoint.parseBuildValue(baseUrl, PLACEHOLDER)
                ?: return if (isDebug && publicBaseUrl != null) Public(publicBaseUrl) else Unavailable
            return RttEndpoint.validatedBaseUrl(cleaned, isDebug, PLACEHOLDER)?.let { Custom(it) } ?: Unavailable
        }

        fun userAgent(version: String, contact: String?): String {
            val text = contact?.trim().orEmpty()
            return if (text.isEmpty()) "TrainAlarm/$version" else "TrainAlarm/$version ($text)"
        }
    }
}
```

`android/app/src/debug/java/com/trainalarm/app/planning/PlannerEntry.kt`:

```kotlin
package com.trainalarm.app.planning

/** Debug builds only: the public Transitous server developer builds use when no PLANNER_BASE_URL is set. */
object PlannerEntry {
    val publicBaseUrl: String? = "https://api.transitous.org/api/v6"
}
```

`android/app/src/release/java/com/trainalarm/app/planning/PlannerEntry.kt`:

```kotlin
package com.trainalarm.app.planning

/** Release builds contain no public planner server address. */
object PlannerEntry {
    val publicBaseUrl: String? = null
}
```

`android/app/src/main/java/com/trainalarm/app/planning/MotisPlanner.kt`:

```kotlin
package com.trainalarm.app.planning

import com.trainalarm.app.provider.HttpTransport
import com.trainalarm.app.provider.HttpUrlConnectionTransport
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.RetryAfter
import com.trainalarm.app.provider.StationDirectory
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/**
 * The MOTIS 2 `/plan` client. HTTP goes through the same [HttpTransport] seam as `RttProvider`; tests pass a
 * `ScriptedTransport`. Mirrors `MotisPlanner.swift`.
 */
class MotisPlanner(
    baseUrl: String,
    private val directory: StationDirectory,
    private val userAgent: String,
    private val transport: HttpTransport = HttpUrlConnectionTransport(),
    private val now: () -> Instant = { Instant.now() }
) : JourneyPlanner {
    private val base = baseUrl.substringBefore('?').substringBefore('#').trimEnd('/')

    override suspend fun plan(query: PlanQuery, page: PageToken?): PlanPage {
        val effective = page?.query ?: resolved(query, now())
        val url = requestUrl(base, effective, page?.cursor)
        val result = try {
            transport.get(url, mapOf("Accept" to "application/json", "User-Agent" to userAgent))
        } catch (e: IOException) {
            throw ProviderError.Network(e.message ?: "network error", e)
        }
        if (result.status == 429) throw ProviderError.RateLimited(RetryAfter.parse(result.headers))
        if (result.status !in 200..299) throw ProviderError.Http(result.status)
        if (result.body.isEmpty()) throw ProviderError.Malformed("empty response body")
        if (!result.body.trimStart().startsWith("{")) {
            throw ProviderError.Malformed(if (result.body.trimStart().startsWith("[")) "top-level response was not a JSON object" else "invalid JSON: not an object")
        }
        val json = try { JSONObject(result.body) } catch (e: JSONException) { throw ProviderError.Malformed("invalid JSON: ${e.message}", e) }
        return MotisMapper.page(json, effective, directory)
    }

    companion object {
        /** [PlanWhen.Now] becomes a fixed departure, so a later page asks about the same moment. */
        fun resolved(query: PlanQuery, now: Instant): PlanQuery =
            if (query.timing is PlanWhen.Now) query.copy(timing = PlanWhen.DepartAt(now)) else query

        fun requestUrl(base: String, query: PlanQuery, cursor: String?): String {
            if (!query.from.hasCoordinate() || !query.to.hasCoordinate()) throw ProviderError.Malformed("a station has no coordinates")
            val (time, arriveBy) = when (val t = query.timing) {
                PlanWhen.Now -> throw ProviderError.Malformed("the query time was not resolved")
                is PlanWhen.DepartAt -> t.at to false
                is PlanWhen.ArriveBy -> t.at to true
            }
            val items = sortedMapOf(
                "fromPlace" to place(query.from), "toPlace" to place(query.to), "transitModes" to "RAIL",
                "maxPreTransitTime" to PlanConfig.WALK_CAP_SECONDS.toString(), "maxPostTransitTime" to PlanConfig.WALK_CAP_SECONDS.toString(),
                "detailedTransfers" to "false", "time" to DateTimeFormatter.ISO_INSTANT.format(time.truncatedTo(ChronoUnit.SECONDS)),
                "arriveBy" to arriveBy.toString(), "numItineraries" to PlanConfig.PAGE_SIZE.toString()
            )
            if (cursor != null) items["pageCursor"] = cursor
            return "$base/plan?" + items.entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        }

        /** "lat,lon" with six decimals, identical on both platforms (no exponent form). */
        private fun place(s: com.trainalarm.app.model.Station) = String.format(Locale.ROOT, "%.6f,%.6f", s.latitude, s.longitude)

        private fun com.trainalarm.app.model.Station.hasCoordinate() = latitude != 0.0 || longitude != 0.0
    }
}
```

(`Station.hasCoordinate` exists as an extension in `provider/DirectoryBackedProvider.kt` or `StationDirectoryNearest.kt`; if it is public, import `com.trainalarm.app.provider.hasCoordinate` and delete the private copy.)

`android/app/build.gradle.kts`: after `gradleProxyBaseUrl` add

```kotlin
// The journey planner (no secret): Gradle properties for both build types, empty by default.
val gradlePlannerBaseUrl: String = providers.gradleProperty("planner.baseUrl").orNull ?: ""
val gradlePlannerContact: String = providers.gradleProperty("planner.contact").orNull ?: ""
```

and in `defaultConfig { ... }`:

```kotlin
        buildConfigField("String", "PLANNER_BASE_URL", javaStringLiteral(gradlePlannerBaseUrl))
        buildConfigField("String", "PLANNER_CONTACT", javaStringLiteral(gradlePlannerContact))
```

- [ ] **Step 8: run, see pass.** Android command as Step 6 plus `--tests "com.trainalarm.app.planning.PlannerEntryDebugTest"`. Then run the Release variant of the same classes: `./gradlew cleanTestReleaseUnitTest testReleaseUnitTest --tests "com.trainalarm.app.planning.PlannerEntryReleaseTest" --tests "com.trainalarm.app.planning.PlannerEndpointTest" --offline`. Expected `BUILD SUCCESSFUL` for both.

- [ ] **Step 8b: prove nothing public ships in Release.** Honest scope first. iOS: the `.publicServer` and `.demo` cases, `publicBaseURL` and (T7) `DemoPlanner` are inside `#if DEBUG`, so they are not compiled into Release at all. Android: the public URL string lives only in the debug `PlannerEntry`, and `DemoPlanner` (T7) only in the debug source set; the `PlannerEndpoint.Public` class itself exists in every build but carries no address. Then check the binaries, from the repo root:

```bash
# iOS Release (the build command in section 2 with -derivedDataPath <scratchpad>/dd-release)
strings <scratchpad>/dd-release/Build/Products/Release-iphonesimulator/TrainAlarm.app/TrainAlarm | grep -c "api.transitous.org"     # expect 0
# Android Release: after assembleRelease, unzip the classes out of the apk into the scratchpad
unzip -o -q android/app/build/outputs/apk/release/app-release-unsigned.apk 'classes*.dex' -d <scratchpad>/rel-dex && cat <scratchpad>/rel-dex/classes*.dex | strings | grep -c "api.transitous.org"   # expect 0
```

If the apk file name differs, list `android/app/build/outputs/apk/release/` first. A count above 0 is a failure: find the reference and move it behind `#if DEBUG` or into the debug source set.

- [ ] **Step 9: commit**

```bash
git add ios/Sources/TrainAlarm/Planning/MotisPlanner.swift ios/Sources/TrainAlarm/Planning/PlannerEndpoint.swift ios/Sources/TrainAlarm/App/RttEndpoint.swift \
  ios/project.yml ios/Config/Base.xcconfig ios/Config/Release.xcconfig ios/Config/Planner.xcconfig.example .gitignore \
  ios/Tests/TrainAlarmTests/Planning/MotisPlannerTests.swift ios/Tests/TrainAlarmTests/Planning/PlannerEndpointTests.swift ios/Tests/TrainAlarmTests/App/RttEndpointTests.swift \
  android/app/src/main/java/com/trainalarm/app/planning/MotisPlanner.kt android/app/src/main/java/com/trainalarm/app/planning/PlannerEndpoint.kt \
  android/app/src/debug/java/com/trainalarm/app/planning/PlannerEntry.kt android/app/src/release/java/com/trainalarm/app/planning/PlannerEntry.kt \
  android/app/src/main/java/com/trainalarm/app/RttEndpoint.kt android/app/build.gradle.kts \
  android/app/src/test/java/com/trainalarm/app/planning android/app/src/testDebug/java/com/trainalarm/app/planning android/app/src/testRelease/java/com/trainalarm/app/planning \
  android/app/src/test/java/com/trainalarm/app/RttEndpointTest.kt
git commit -m "Feature: Add the MOTIS planner client and its endpoint resolver on both platforms" -m "Request building, error mapping onto ProviderError, paging tokens that carry their query, and a resolver that keeps the public server and demo planner out of Release." -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## 7. Task T4: the four stores and `ActiveJourneyRecord.planRef`

**Proves:** A5. Saved journeys, recent searches, history and plan progress survive a relaunch, keep their caps, ordering, dedupe and eviction rules, ignore corrupt or unknown-version data and drop past departures; the active-journey record stays decode-compatible.

**Files**
- Create `ios/Sources/TrainAlarm/Planning/PlanStores.swift`; modify `ios/Sources/TrainAlarm/Tracking/ActiveJourneyStore.swift`
- Create `ios/Tests/TrainAlarmTests/Planning/PlanFixtures.swift`, `PlanStoresTests.swift`; modify `ios/Tests/TrainAlarmTests/Tracking/ActiveJourneyStoreTests.swift`
- Create `android/app/src/main/java/com/trainalarm/app/planning/PlanStores.kt`; modify `android/app/src/main/java/com/trainalarm/app/tracking/ActiveJourneyStore.kt`
- Create `android/app/src/test/java/com/trainalarm/app/planning/PlanFixtures.kt`, `PlanStoresTest.kt`; modify `android/app/src/test/java/com/trainalarm/app/tracking/ActiveJourneyStoreTest.kt`

Store rules (spec 5.3): Saved cap 20, evicting the latest-departing, dedupe on `PlannedJourney.id`, an entry is dropped 15 minutes after its first departure (on load). Recent searches cap 8, dedupe by pair, latest first. History cap 50, newest first, no dedupe. Plan progress: one record; it expires an hour after the next leg's departure (or an hour after the journey's arrival when no train follows). Entries whose CRS is not in the directory are dropped where names are resolved (`SessionModel`, T6), because the stores hold CRS codes only.

### T4-iOS

- [ ] **Step 1: test helpers and failing tests.** `ios/Tests/TrainAlarmTests/Planning/PlanFixtures.swift` (shared by T4, T5, T6):

```swift
import Foundation
@testable import TrainAlarm

/// Builds journeys for store, matcher and session tests. All instants are UTC on 2026-12-23 unless given.
enum PlanFixtures {
    static func date(_ iso: String) -> Date { ISO8601DateFormatter().date(from: iso)! }
    static let t0 = date("2026-12-23T08:00:00Z")

    static func train(_ from: String, _ to: String, dep: Date, arr: Date, op: String = "GWR", head: String = "Somewhere", id: String) -> PlannedLeg {
        .train(TrainLeg(from: from, to: to, departure: dep, arrival: arr, operatorName: op, headsign: head, tripId: id))
    }
    static func change(_ from: String, _ minutes: Int, to: String? = nil, kind: ChangeKind = .sameStation) -> PlannedLeg {
        .change(ChangeLeg(from: from, to: to ?? from, minutes: minutes, kind: kind))
    }
    static func journey(_ legs: PlannedLeg...) -> PlannedJourney { PlannedJourney(legs: legs)! }

    /// One train, `minutes` long, leaving at `dep`.
    static func direct(_ from: String = "RDG", _ to: String = "PAD", dep: Date = t0, minutes: Int = 30, id: String = "T1") -> PlannedJourney {
        journey(train(from, to, dep: dep, arr: dep.addingTimeInterval(Double(minutes) * 60), id: id))
    }
    /// Two trains with a change between them.
    static func withChange(dep: Date = t0, id: String = "A") -> PlannedJourney {
        journey(train("BRI", "PAD", dep: dep, arr: dep.addingTimeInterval(97 * 60), id: id + "1"),
                change("PAD", 5),
                train("PAD", "LST", dep: dep.addingTimeInterval(102 * 60), arr: dep.addingTimeInterval(113 * 60), op: "Elizabeth line", id: id + "2"))
    }
}
```

`ios/Tests/TrainAlarmTests/Planning/PlanStoresTests.swift`:

```swift
import XCTest
@testable import TrainAlarm

final class PlanStoresTests: XCTestCase {
    private var suite = ""
    private var defaults: UserDefaults!
    private var clockNow = PlanFixtures.t0

    override func setUp() {
        suite = "plan-stores-\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suite)!
        clockNow = PlanFixtures.t0
    }
    override func tearDown() { UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite) }

    private func saved() -> UserDefaultsSavedJourneyStore { UserDefaultsSavedJourneyStore(defaults: defaults, now: { self.clockNow }) }
    private func minutes(_ n: Double) -> Date { PlanFixtures.t0.addingTimeInterval(n * 60) }

    // MARK: Saved (Upcoming)

    func testSavedKeepsSoonestFirstAndDedupesOnFirstDepartureAndTripIds() {
        let store = saved()
        store.add(PlanFixtures.direct(dep: minutes(120), id: "late"))
        store.add(PlanFixtures.direct(dep: minutes(60), id: "early"))
        store.add(PlanFixtures.direct(dep: minutes(60), id: "early"))      // the same journey twice
        XCTAssertEqual(store.load().map { $0.trainLegs[0].tripId }, ["early", "late"])
        store.add(PlanFixtures.direct(dep: minutes(60), id: "other"))      // same time, other trip: a different journey
        XCTAssertEqual(store.load().count, 3)
    }

    func testSavedCapIsTwentyAndEvictsTheLatestDeparting() {
        let store = saved()
        for i in 0..<20 { store.add(PlanFixtures.direct(dep: minutes(Double(60 + i)), id: "j\(i)")) }
        store.add(PlanFixtures.direct(dep: minutes(30), id: "sooner"))     // enters; the latest (j19) is evicted
        let ids = store.load().map { $0.trainLegs[0].tripId }
        XCTAssertEqual(ids.count, 20)
        XCTAssertEqual(ids.first, "sooner")
        XCTAssertFalse(ids.contains("j19"))
        store.add(PlanFixtures.direct(dep: minutes(900), id: "too-late"))  // later than everything kept: not kept
        XCTAssertFalse(store.load().map { $0.trainLegs[0].tripId }.contains("too-late"))
    }

    func testSavedDropsAJourneyFifteenMinutesAfterItsFirstDeparture() {
        let store = saved()
        store.add(PlanFixtures.direct(dep: minutes(60), id: "x"))
        clockNow = minutes(60 + 14.9)
        XCTAssertEqual(store.load().count, 1)
        clockNow = minutes(60 + 15)
        XCTAssertTrue(store.load().isEmpty)
    }

    func testSavedSurvivesARelaunchAndRemovesById() {
        let journey = PlanFixtures.withChange(dep: minutes(60))
        saved().add(journey)
        let relaunched = saved()
        XCTAssertEqual(relaunched.load(), [journey])
        relaunched.remove(id: journey.id)
        XCTAssertTrue(saved().load().isEmpty)
    }

    func testCorruptAndUnknownVersionDataLoadAsEmpty() {
        defaults.set(Data("not json".utf8), forKey: UserDefaultsSavedJourneyStore.key)
        XCTAssertTrue(saved().load().isEmpty)
        defaults.set(Data(#"{"v":2,"items":[]}"#.utf8), forKey: UserDefaultsSavedJourneyStore.key)
        XCTAssertTrue(saved().load().isEmpty)
        defaults.set(Data(#"{"v":1,"items":[{"legs":"nope"}]}"#.utf8), forKey: UserDefaultsSavedJourneyStore.key)
        XCTAssertTrue(saved().load().isEmpty)
        saved().add(PlanFixtures.direct(dep: minutes(60)))                  // and a bad value never blocks a later save
        XCTAssertEqual(saved().load().count, 1)
    }

    func testAJourneyRoundTripsThroughTheCoding() throws {
        let journey = PlanFixtures.withChange(dep: minutes(5))
        let decoded = try XCTUnwrap(PlanCoding.journey(PlanCoding.json(journey)))
        XCTAssertEqual(decoded, journey)
        XCTAssertNil(PlanCoding.journey(["legs": [] as [[String: Any]]]))
    }

    // MARK: Recent searches

    func testRecentSearchesDedupeByPairLatestFirstAndCapAtEight() {
        let store = UserDefaultsRecentSearchStore(defaults: defaults)
        for i in 0..<10 { store.record(StationPair(from: "A\(i)", to: "B\(i)")) }
        XCTAssertEqual(store.load().count, 8)
        XCTAssertEqual(store.load().first, StationPair(from: "A9", to: "B9"))
        store.record(StationPair(from: "A5", to: "B5"))                     // an old pair moves to the front, no duplicate
        XCTAssertEqual(store.load().first, StationPair(from: "A5", to: "B5"))
        XCTAssertEqual(store.load().filter { $0 == StationPair(from: "A5", to: "B5") }.count, 1)
        XCTAssertEqual(UserDefaultsRecentSearchStore(defaults: defaults).load(), store.load())
    }

    func testRecentSearchesIgnoreCorruptData() {
        defaults.set(Data("{".utf8), forKey: UserDefaultsRecentSearchStore.key)
        XCTAssertTrue(UserDefaultsRecentSearchStore(defaults: defaults).load().isEmpty)
    }

    // MARK: History

    func testHistoryIsNewestFirstCappedAtFiftyAndSurvivesARelaunch() {
        let store = UserDefaultsJourneyHistoryStore(defaults: defaults)
        for i in 0..<55 {
            store.add(HistoryEntry(from: "RDG", to: "PAD", departure: minutes(Double(i)), arrival: minutes(Double(i + 25)), changes: 0, completedAt: minutes(Double(i + 30))))
        }
        let loaded = UserDefaultsJourneyHistoryStore(defaults: defaults).load()
        XCTAssertEqual(loaded.count, 50)
        XCTAssertEqual(loaded.first?.completedAt, minutes(84))
        XCTAssertEqual(loaded.last?.completedAt, minutes(35))
    }

    func testHistoryIgnoresUnknownVersions() {
        defaults.set(Data(#"{"v":9,"items":[{"f":"A","to":"B","d":1,"a":2,"c":0,"at":3}]}"#.utf8), forKey: UserDefaultsJourneyHistoryStore.key)
        XCTAssertTrue(UserDefaultsJourneyHistoryStore(defaults: defaults).load().isEmpty)
    }

    // MARK: Plan progress

    private func progress() -> UserDefaultsPlanProgressStore { UserDefaultsPlanProgressStore(defaults: defaults, now: { self.clockNow }) }

    func testProgressRoundTripsAndClears() {
        let journey = PlanFixtures.withChange(dep: minutes(10))
        let store = progress()
        store.save(PlanProgress(journey: journey, nextLegIndex: 2))
        XCTAssertEqual(progress().load(), PlanProgress(journey: journey, nextLegIndex: 2))
        store.clear()
        XCTAssertNil(progress().load())
    }

    func testProgressExpiresAnHourAfterTheNextLegDeparts() {
        let journey = PlanFixtures.withChange(dep: minutes(0))               // the next train leaves at +102 minutes
        progress().save(PlanProgress(journey: journey, nextLegIndex: 2))
        clockNow = minutes(102 + 59.9)
        XCTAssertNotNil(progress().load())
        clockNow = minutes(102 + 60.1)
        XCTAssertNil(progress().load())
    }

    func testProgressForTheLastLegExpiresAnHourAfterArrival() {
        let journey = PlanFixtures.withChange(dep: minutes(0))               // arrives at +113 minutes
        progress().save(PlanProgress(journey: journey, nextLegIndex: nil))
        clockNow = minutes(113 + 59)
        XCTAssertNotNil(progress().load())
        clockNow = minutes(113 + 61)
        XCTAssertNil(progress().load())
    }

    func testProgressWithAnIndexThatIsNotATrainLegLoadsAsNothing() {
        let journey = PlanFixtures.withChange(dep: minutes(0))
        progress().save(PlanProgress(journey: journey, nextLegIndex: 1))     // leg 1 is the change row
        XCTAssertNil(progress().load())
    }
}
```

Add to `ActiveJourneyStoreTests.swift`:

```swift
    func testAnOldRecordWithNoPlanReferenceStillDecodes() throws {
        let old = #"{"serviceId":"a","boardingId":"WAT","destinationId":"BSK","leadMinutes":10,"alarmAt":1800000000}"#
        let decoder = JSONDecoder(); decoder.dateDecodingStrategy = .secondsSince1970
        let record = try decoder.decode(ActiveJourneyRecord.self, from: Data(old.utf8))
        XCTAssertNil(record.planRef)
        XCTAssertNil(record.eta)
    }

    func testThePlanReferenceRoundTrips() {
        let suite = "active-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = UserDefaultsActiveJourneyStore(defaults: defaults)
        let record = ActiveJourneyRecord(serviceId: "a", boardingId: "WAT", destinationId: "BSK", leadMinutes: 10,
                                         alarmAt: Date(timeIntervalSince1970: 1_800_000_000), eta: nil,
                                         planRef: PlanRef(journeyId: "1798-T1", legIndex: 2))
        store.save(record)
        XCTAssertEqual(store.load(), record)
    }
```

- [ ] **Step 2: run, see fail.** iOS command, `-only-testing:TrainAlarmTests/PlanStoresTests -only-testing:TrainAlarmTests/ActiveJourneyStoreTests`. Expected build error `cannot find 'UserDefaultsSavedJourneyStore' in scope`.

- [ ] **Step 3: implement.** Edit `Tracking/ActiveJourneyStore.swift`:

```swift
/// Which leg of which followed plan a tracked journey is (decode-compatible: absent in older records).
struct PlanRef: Codable, Equatable {
    var journeyId: String
    var legIndex: Int
}

struct ActiveJourneyRecord: Codable, Equatable {
    // ... existing properties unchanged ...
    var eta: Date?
    /// Set when the journey is one leg of a followed plan; nil for an ordinary tracked train.
    var planRef: PlanRef? = nil
}
```

`ios/Sources/TrainAlarm/Planning/PlanStores.swift`:

```swift
import Foundation

// MARK: envelope and coding

/// One JSON value `{"v":1,"items":[...]}` per store. Anything unreadable or of another version reads as empty.
enum VersionedBlob {
    static let version = 1

    static func read(_ defaults: UserDefaults, key: String) -> [[String: Any]] {
        guard let data = defaults.data(forKey: key),
              let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              object["v"] as? Int == version,
              let items = object["items"] as? [[String: Any]] else { return [] }
        return items
    }

    static func write(_ defaults: UserDefaults, key: String, items: [[String: Any]]) {
        let object: [String: Any] = ["v": version, "items": items]
        guard let data = try? JSONSerialization.data(withJSONObject: object) else { return }
        defaults.set(data, forKey: key)
    }
}

/// Journeys as JSON: CRS codes and epoch seconds only (no names, no tokens).
enum PlanCoding {
    static func json(_ journey: PlannedJourney) -> [String: Any] { ["legs": journey.legs.map(json)] }

    static func json(_ leg: PlannedLeg) -> [String: Any] {
        switch leg {
        case .train(let t):
            return ["t": "train", "f": t.from, "to": t.to, "d": Int(t.departure.timeIntervalSince1970), "a": Int(t.arrival.timeIntervalSince1970),
                    "op": t.operatorName, "h": t.headsign, "id": t.tripId]
        case .change(let c):
            return ["t": "change", "f": c.from, "to": c.to, "m": c.minutes, "k": c.kind.rawValue]
        }
    }

    static func journey(_ object: [String: Any]) -> PlannedJourney? {
        guard let raw = object["legs"] as? [[String: Any]] else { return nil }
        var legs: [PlannedLeg] = []
        for item in raw {
            guard let leg = leg(item) else { return nil }
            legs.append(leg)
        }
        return PlannedJourney(legs: legs)
    }

    static func leg(_ o: [String: Any]) -> PlannedLeg? {
        guard let kind = o["t"] as? String, let from = o["f"] as? String, let to = o["to"] as? String else { return nil }
        switch kind {
        case "train":
            guard let d = o["d"] as? Int, let a = o["a"] as? Int, let id = o["id"] as? String else { return nil }
            return .train(TrainLeg(from: from, to: to, departure: Date(timeIntervalSince1970: Double(d)), arrival: Date(timeIntervalSince1970: Double(a)),
                                   operatorName: o["op"] as? String ?? "", headsign: o["h"] as? String ?? "", tripId: id))
        case "change":
            guard let m = o["m"] as? Int, let k = (o["k"] as? String).flatMap(ChangeKind.init(rawValue:)) else { return nil }
            return .change(ChangeLeg(from: from, to: to, minutes: m, kind: k))
        default: return nil
        }
    }
}

/// A small generic list in one `UserDefaults` value.
struct DefaultsList<Item> {
    let defaults: UserDefaults
    let key: String
    let encode: (Item) -> [String: Any]
    let decode: ([String: Any]) -> Item?
    func read() -> [Item] { VersionedBlob.read(defaults, key: key).compactMap(decode) }
    func write(_ items: [Item]) { VersionedBlob.write(defaults, key: key, items: items.map(encode)) }
}

// MARK: Saved journeys (Upcoming)

enum SavedJourneyList {
    static let cap = 20
    static let graceAfterDeparture: TimeInterval = 15 * 60

    /// Soonest first, without journeys whose first departure was 15 minutes ago or more.
    static func live(_ list: [PlannedJourney], now: Date) -> [PlannedJourney] {
        list.filter { now < $0.departure.addingTimeInterval(graceAfterDeparture) }.sorted { $0.departure < $1.departure }
    }

    /// Dedupe on `id`; when over the cap the latest-departing is dropped (which can be the new one).
    static func adding(_ journey: PlannedJourney, to list: [PlannedJourney], now: Date) -> [PlannedJourney] {
        var items = live(list, now: now)
        guard !items.contains(where: { $0.id == journey.id }) else { return items }
        items.append(journey)
        items.sort { $0.departure < $1.departure }
        if items.count > cap { items.removeLast(items.count - cap) }
        return items
    }
}

protocol SavedJourneyStoring {
    func load() -> [PlannedJourney]
    func add(_ journey: PlannedJourney)
    func remove(id: String)
}

struct UserDefaultsSavedJourneyStore: SavedJourneyStoring {
    static let key = "savedJourneys"
    private let list: DefaultsList<PlannedJourney>
    private let now: () -> Date

    init(defaults: UserDefaults = .standard, now: @escaping () -> Date = Date.init) {
        list = DefaultsList(defaults: defaults, key: Self.key, encode: PlanCoding.json(_:) as (PlannedJourney) -> [String: Any], decode: PlanCoding.journey)
        self.now = now
    }
    func load() -> [PlannedJourney] { SavedJourneyList.live(list.read(), now: now()) }
    func add(_ journey: PlannedJourney) { list.write(SavedJourneyList.adding(journey, to: list.read(), now: now())) }
    func remove(id: String) { list.write(list.read().filter { $0.id != id }) }
}

final class InMemorySavedJourneyStore: SavedJourneyStoring {
    private var items: [PlannedJourney]
    private let now: () -> Date
    init(_ items: [PlannedJourney] = [], now: @escaping () -> Date = Date.init) { self.items = items; self.now = now }
    func load() -> [PlannedJourney] { SavedJourneyList.live(items, now: now()) }
    func add(_ journey: PlannedJourney) { items = SavedJourneyList.adding(journey, to: items, now: now()) }
    func remove(id: String) { items.removeAll { $0.id == id } }
}

// MARK: Recent searches

struct StationPair: Equatable {
    let from: String
    let to: String
}

enum RecentSearchList {
    static let cap = 8
    static func adding(_ pair: StationPair, to list: [StationPair]) -> [StationPair] {
        Array(([pair] + list.filter { $0 != pair }).prefix(cap))
    }
}

protocol RecentSearchStoring {
    func load() -> [StationPair]
    func record(_ pair: StationPair)
}

struct UserDefaultsRecentSearchStore: RecentSearchStoring {
    static let key = "recentSearches"
    private let list: DefaultsList<StationPair>
    init(defaults: UserDefaults = .standard) {
        list = DefaultsList(defaults: defaults, key: Self.key,
                            encode: { ["f": $0.from, "to": $0.to] },
                            decode: { o in (o["f"] as? String).flatMap { f in (o["to"] as? String).map { StationPair(from: f, to: $0) } } })
    }
    func load() -> [StationPair] { list.read() }
    func record(_ pair: StationPair) { list.write(RecentSearchList.adding(pair, to: list.read())) }
}

final class InMemoryRecentSearchStore: RecentSearchStoring {
    private var items: [StationPair]
    init(_ items: [StationPair] = []) { self.items = items }
    func load() -> [StationPair] { items }
    func record(_ pair: StationPair) { items = RecentSearchList.adding(pair, to: items) }
}

// MARK: History (Past journeys)

struct HistoryEntry: Equatable {
    let from: String
    let to: String
    let departure: Date
    let arrival: Date
    let changes: Int
    let completedAt: Date
}

enum HistoryList {
    static let cap = 50
    static func adding(_ entry: HistoryEntry, to list: [HistoryEntry]) -> [HistoryEntry] { Array(([entry] + list).prefix(cap)) }
}

protocol JourneyHistoryStoring {
    func load() -> [HistoryEntry]
    func add(_ entry: HistoryEntry)
}

struct UserDefaultsJourneyHistoryStore: JourneyHistoryStoring {
    static let key = "journeyHistory"
    private let list: DefaultsList<HistoryEntry>
    init(defaults: UserDefaults = .standard) {
        list = DefaultsList(defaults: defaults, key: Self.key, encode: { e in
            ["f": e.from, "to": e.to, "d": Int(e.departure.timeIntervalSince1970), "a": Int(e.arrival.timeIntervalSince1970),
             "c": e.changes, "at": Int(e.completedAt.timeIntervalSince1970)]
        }, decode: { o in
            guard let f = o["f"] as? String, let t = o["to"] as? String, let d = o["d"] as? Int, let a = o["a"] as? Int,
                  let c = o["c"] as? Int, let at = o["at"] as? Int else { return nil }
            return HistoryEntry(from: f, to: t, departure: Date(timeIntervalSince1970: Double(d)), arrival: Date(timeIntervalSince1970: Double(a)),
                                changes: c, completedAt: Date(timeIntervalSince1970: Double(at)))
        })
    }
    func load() -> [HistoryEntry] { list.read() }
    func add(_ entry: HistoryEntry) { list.write(HistoryList.adding(entry, to: list.read())) }
}

final class InMemoryJourneyHistoryStore: JourneyHistoryStoring {
    private var items: [HistoryEntry]
    init(_ items: [HistoryEntry] = []) { self.items = items }
    func load() -> [HistoryEntry] { items }
    func add(_ entry: HistoryEntry) { items = HistoryList.adding(entry, to: items) }
}

// MARK: Plan progress

/// The plan being followed. `nextLegIndex` is the index (into `journey.legs`) of the train after the one now tracked;
/// nil when the tracked train is the last.
struct PlanProgress: Equatable {
    let journey: PlannedJourney
    let nextLegIndex: Int?
    static let keepAfter: TimeInterval = 3600

    /// An hour after the next leg's departure; an hour after arrival when no train follows.
    var expiresAt: Date {
        if let i = nextLegIndex, case .train(let leg) = journey.legs[i] { return leg.departure.addingTimeInterval(Self.keepAfter) }
        return journey.arrival.addingTimeInterval(Self.keepAfter)
    }
    /// True when `nextLegIndex` is nil or points at a train leg.
    var isConsistent: Bool {
        guard let i = nextLegIndex else { return true }
        return journey.legs.indices.contains(i) && journey.legs[i].isTrain
    }
}

protocol PlanProgressStoring {
    /// nil when nothing is stored, the data is unreadable, or the progress has expired.
    func load() -> PlanProgress?
    func save(_ progress: PlanProgress)
    func clear()
}

struct UserDefaultsPlanProgressStore: PlanProgressStoring {
    static let key = "planProgress"
    private let defaults: UserDefaults
    private let now: () -> Date
    init(defaults: UserDefaults = .standard, now: @escaping () -> Date = Date.init) { self.defaults = defaults; self.now = now }

    func load() -> PlanProgress? {
        guard let object = VersionedBlob.read(defaults, key: Self.key).first, let journey = (object["journey"] as? [String: Any]).flatMap(PlanCoding.journey) else { return nil }
        let progress = PlanProgress(journey: journey, nextLegIndex: object["next"] as? Int)
        return progress.isConsistent && now() <= progress.expiresAt ? progress : nil
    }
    func save(_ progress: PlanProgress) {
        var item: [String: Any] = ["journey": PlanCoding.json(progress.journey)]
        if let next = progress.nextLegIndex { item["next"] = next }
        VersionedBlob.write(defaults, key: Self.key, items: [item])
    }
    func clear() { defaults.removeObject(forKey: Self.key) }
}

final class InMemoryPlanProgressStore: PlanProgressStoring {
    private var progress: PlanProgress?
    private let now: () -> Date
    init(_ progress: PlanProgress? = nil, now: @escaping () -> Date = Date.init) { self.progress = progress; self.now = now }
    func load() -> PlanProgress? { progress.flatMap { $0.isConsistent && now() <= $0.expiresAt ? $0 : nil } }
    func save(_ progress: PlanProgress) { self.progress = progress }
    func clear() { progress = nil }
}
```

(`PlanCoding.json(_:) as (PlannedJourney) -> [String: Any]` disambiguates the overloaded function reference; if the compiler accepts `encode: { PlanCoding.json($0) }` use that.)

- [ ] **Step 4: run, see pass.** Same command as Step 2. Expected `** TEST SUCCEEDED **`.

### T4-Android

- [ ] **Step 5: helpers and failing tests.** `android/app/src/test/java/com/trainalarm/app/planning/PlanFixtures.kt`:

```kotlin
package com.trainalarm.app.planning

import com.trainalarm.app.KeyValues
import java.time.Instant

/** Builds journeys for store, matcher and session tests. All instants are UTC on 2026-12-23 unless given. */
object PlanFixtures {
    val t0: Instant = Instant.parse("2026-12-23T08:00:00Z")
    fun minutes(n: Double): Instant = t0.plusMillis((n * 60_000).toLong())

    fun train(from: String, to: String, dep: Instant, arr: Instant, id: String, op: String = "GWR", head: String = "Somewhere") =
        PlannedLeg.Train(from, to, dep, arr, op, head, id)
    fun change(at: String, minutes: Int, to: String = at, kind: ChangeKind = ChangeKind.SAME_STATION) = PlannedLeg.Change(at, to, minutes, kind)
    fun journey(vararg legs: PlannedLeg) = PlannedJourney(legs.toList())

    fun direct(from: String = "RDG", to: String = "PAD", dep: Instant = t0, minutes: Int = 30, id: String = "T1") =
        journey(train(from, to, dep, dep.plusSeconds(minutes * 60L), id))

    fun withChange(dep: Instant = t0, id: String = "A") = journey(
        train("BRI", "PAD", dep, dep.plusSeconds(97 * 60), id + "1"),
        change("PAD", 5),
        train("PAD", "LST", dep.plusSeconds(102 * 60), dep.plusSeconds(113 * 60), id + "2", op = "Elizabeth line")
    )

    class MemoryKeyValues : KeyValues {
        val strings = mutableMapOf<String, String>()
        val ints = mutableMapOf<String, Int>()
        override fun getString(key: String): String? = strings[key]
        override fun putString(key: String, value: String) { strings[key] = value }
        override fun getInt(key: String): Int? = ints[key]
        override fun putInt(key: String, value: Int) { ints[key] = value }
    }
}
```

`android/app/src/test/java/com/trainalarm/app/planning/PlanStoresTest.kt`:

```kotlin
package com.trainalarm.app.planning

import com.trainalarm.app.planning.PlanFixtures.minutes
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanStoresTest {
    private val kv = PlanFixtures.MemoryKeyValues()
    private var clockNow: Instant = PlanFixtures.t0
    private fun saved() = KeyValuesSavedJourneyStore(kv) { clockNow }
    private fun ids(list: List<PlannedJourney>) = list.map { it.trainLegs[0].tripId }

    @Test fun savedKeepsSoonestFirstAndDedupesOnFirstDepartureAndTripIds() {
        val store = saved()
        store.add(PlanFixtures.direct(dep = minutes(120.0), id = "late"))
        store.add(PlanFixtures.direct(dep = minutes(60.0), id = "early"))
        store.add(PlanFixtures.direct(dep = minutes(60.0), id = "early"))
        assertEquals(listOf("early", "late"), ids(store.load()))
        store.add(PlanFixtures.direct(dep = minutes(60.0), id = "other"))
        assertEquals(3, store.load().size)
    }

    @Test fun savedCapIsTwentyAndEvictsTheLatestDeparting() {
        val store = saved()
        for (i in 0 until 20) store.add(PlanFixtures.direct(dep = minutes(60.0 + i), id = "j$i"))
        store.add(PlanFixtures.direct(dep = minutes(30.0), id = "sooner"))
        val loaded = ids(store.load())
        assertEquals(20, loaded.size)
        assertEquals("sooner", loaded.first())
        assertFalse(loaded.contains("j19"))
        store.add(PlanFixtures.direct(dep = minutes(900.0), id = "too-late"))
        assertFalse(ids(store.load()).contains("too-late"))
    }

    @Test fun savedDropsAJourneyFifteenMinutesAfterItsFirstDeparture() {
        val store = saved()
        store.add(PlanFixtures.direct(dep = minutes(60.0), id = "x"))
        clockNow = minutes(60 + 14.9)
        assertEquals(1, store.load().size)
        clockNow = minutes(60 + 15.0)
        assertTrue(store.load().isEmpty())
    }

    @Test fun savedSurvivesARelaunchAndRemovesById() {
        val journey = PlanFixtures.withChange(dep = minutes(60.0))
        saved().add(journey)
        val relaunched = saved()
        assertEquals(listOf(journey), relaunched.load())
        relaunched.remove(journey.id)
        assertTrue(saved().load().isEmpty())
    }

    @Test fun corruptAndUnknownVersionDataLoadAsEmpty() {
        kv.putString(KeyValuesSavedJourneyStore.KEY, "not json")
        assertTrue(saved().load().isEmpty())
        kv.putString(KeyValuesSavedJourneyStore.KEY, """{"v":2,"items":[]}""")
        assertTrue(saved().load().isEmpty())
        kv.putString(KeyValuesSavedJourneyStore.KEY, """{"v":1,"items":[{"legs":"nope"}]}""")
        assertTrue(saved().load().isEmpty())
        saved().add(PlanFixtures.direct(dep = minutes(60.0)))
        assertEquals(1, saved().load().size)
    }

    @Test fun aJourneyRoundTripsThroughTheCoding() {
        val journey = PlanFixtures.withChange(dep = minutes(5.0))
        assertEquals(journey, PlanCoding.journey(PlanCoding.json(journey)))
        assertNull(PlanCoding.journey(org.json.JSONObject("""{"legs":[]}""")))
    }

    @Test fun recentSearchesDedupeByPairLatestFirstAndCapAtEight() {
        val store = KeyValuesRecentSearchStore(kv)
        for (i in 0 until 10) store.record(StationPair("A$i", "B$i"))
        assertEquals(8, store.load().size)
        assertEquals(StationPair("A9", "B9"), store.load().first())
        store.record(StationPair("A5", "B5"))
        assertEquals(StationPair("A5", "B5"), store.load().first())
        assertEquals(1, store.load().count { it == StationPair("A5", "B5") })
        assertEquals(store.load(), KeyValuesRecentSearchStore(kv).load())
    }

    @Test fun recentSearchesIgnoreCorruptData() {
        kv.putString(KeyValuesRecentSearchStore.KEY, "{")
        assertTrue(KeyValuesRecentSearchStore(kv).load().isEmpty())
    }

    @Test fun historyIsNewestFirstCappedAtFiftyAndSurvivesARelaunch() {
        val store = KeyValuesJourneyHistoryStore(kv)
        for (i in 0 until 55) store.add(HistoryEntry("RDG", "PAD", minutes(i.toDouble()), minutes(i + 25.0), 0, minutes(i + 30.0)))
        val loaded = KeyValuesJourneyHistoryStore(kv).load()
        assertEquals(50, loaded.size)
        assertEquals(minutes(84.0), loaded.first().completedAt)
        assertEquals(minutes(35.0), loaded.last().completedAt)
    }

    @Test fun historyIgnoresUnknownVersions() {
        kv.putString(KeyValuesJourneyHistoryStore.KEY, """{"v":9,"items":[{"f":"A","to":"B","d":1,"a":2,"c":0,"at":3}]}""")
        assertTrue(KeyValuesJourneyHistoryStore(kv).load().isEmpty())
    }

    private fun progress() = KeyValuesPlanProgressStore(kv) { clockNow }

    @Test fun progressRoundTripsAndClears() {
        val journey = PlanFixtures.withChange(dep = minutes(10.0))
        progress().save(PlanProgress(journey, 2))
        assertEquals(PlanProgress(journey, 2), progress().load())
        progress().clear()
        assertNull(progress().load())
    }

    @Test fun progressExpiresAnHourAfterTheNextLegDeparts() {
        progress().save(PlanProgress(PlanFixtures.withChange(dep = minutes(0.0)), 2))   // the next train leaves at +102 minutes
        clockNow = minutes(102 + 59.9)
        assertNotNull(progress().load())
        clockNow = minutes(102 + 60.1)
        assertNull(progress().load())
    }

    @Test fun progressForTheLastLegExpiresAnHourAfterArrival() {
        progress().save(PlanProgress(PlanFixtures.withChange(dep = minutes(0.0)), null))   // arrives at +113 minutes
        clockNow = minutes(113 + 59.0)
        assertNotNull(progress().load())
        clockNow = minutes(113 + 61.0)
        assertNull(progress().load())
    }

    @Test fun progressWithAnIndexThatIsNotATrainLegLoadsAsNothing() {
        progress().save(PlanProgress(PlanFixtures.withChange(dep = minutes(0.0)), 1))   // leg 1 is the change row
        assertNull(progress().load())
    }
}
```

Add to `ActiveJourneyStoreTest.kt`:

```kotlin
    @Test fun anOldRecordWithNoPlanReferenceStillLoads() {
        kv.putString(KeyValuesActiveJourneyStore.KEY, """{"serviceId":"a","boardingId":"WAT","destinationId":"BSK","leadMinutes":10,"alarmAt":1800000000}""")
        val record = store.load()!!
        assertNull(record.planRef)
        assertNull(record.eta)
    }

    @Test fun thePlanReferenceRoundTrips() {
        val withPlan = record().copy(planRef = PlanRef("1798-T1", 2))
        store.save(withPlan)
        assertEquals(withPlan, store.load())
    }
```

- [ ] **Step 6: run, see fail.** Android command with `--tests "com.trainalarm.app.planning.PlanStoresTest" --tests "com.trainalarm.app.tracking.ActiveJourneyStoreTest"`. Expected `Unresolved reference: KeyValuesSavedJourneyStore`.

- [ ] **Step 7: implement.** `ActiveJourneyStore.kt`:


```kotlin
/** Which leg of which followed plan a tracked journey is (absent in older records). */
data class PlanRef(val journeyId: String, val legIndex: Int)

data class ActiveJourneyRecord(
    // ... existing properties unchanged ...
    val eta: Instant?,
    /** Set when the journey is one leg of a followed plan; null for an ordinary tracked train. */
    val planRef: PlanRef? = null
)
```

In `KeyValuesActiveJourneyStore.load()` add to the constructor call `planRef = if (json.has("planJourneyId") && !json.isNull("planJourneyId")) PlanRef(json.getString("planJourneyId"), json.getInt("planLegIndex")) else null`, and in `save()` add `record.planRef?.let { json.put("planJourneyId", it.journeyId).put("planLegIndex", it.legIndex) }`.

`android/app/src/main/java/com/trainalarm/app/planning/PlanStores.kt`:

```kotlin
package com.trainalarm.app.planning

import com.trainalarm.app.KeyValues
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

// envelope and coding

/** One JSON string `{"v":1,"items":[...]}` per store. Anything unreadable or of another version reads as empty. */
object VersionedBlob {
    const val VERSION = 1

    fun read(store: KeyValues, key: String): List<JSONObject> {
        val text = store.getString(key)?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return try {
            val root = JSONObject(text)
            if (root.optInt("v", -1) != VERSION) return emptyList()
            val items = root.getJSONArray("items")
            (0 until items.length()).map { items.getJSONObject(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun write(store: KeyValues, key: String, items: List<JSONObject>) =
        store.putString(key, JSONObject().put("v", VERSION).put("items", JSONArray(items)).toString())
}

/** Journeys as JSON: CRS codes and epoch seconds only (no names, no tokens). */
object PlanCoding {
    fun json(journey: PlannedJourney): JSONObject = JSONObject().put("legs", JSONArray(journey.legs.map { json(it) }))

    fun json(leg: PlannedLeg): JSONObject = when (leg) {
        is PlannedLeg.Train -> JSONObject().put("t", "train").put("f", leg.from).put("to", leg.to)
            .put("d", leg.departure.epochSecond).put("a", leg.arrival.epochSecond)
            .put("op", leg.operatorName).put("h", leg.headsign).put("id", leg.tripId)
        is PlannedLeg.Change -> JSONObject().put("t", "change").put("f", leg.from).put("to", leg.to)
            .put("m", leg.minutes).put("k", leg.kind.code)
    }

    fun journey(o: JSONObject): PlannedJourney? = try {
        val raw = o.getJSONArray("legs")
        val legs = (0 until raw.length()).map { leg(raw.getJSONObject(it)) ?: return null }
        if (legs.none { it is PlannedLeg.Train }) null else PlannedJourney(legs)
    } catch (e: Exception) {
        null
    }

    fun leg(o: JSONObject): PlannedLeg? = try {
        when (o.getString("t")) {
            "train" -> PlannedLeg.Train(o.getString("f"), o.getString("to"), Instant.ofEpochSecond(o.getLong("d")), Instant.ofEpochSecond(o.getLong("a")),
                o.optString("op", ""), o.optString("h", ""), o.getString("id"))
            "change" -> ChangeKind.values().firstOrNull { it.code == o.getString("k") }
                ?.let { PlannedLeg.Change(o.getString("f"), o.getString("to"), o.getInt("m"), it) }
            else -> null
        }
    } catch (e: Exception) {
        null
    }
}

// Saved journeys (Upcoming)

object SavedJourneyList {
    const val CAP = 20
    const val GRACE_AFTER_DEPARTURE_SECONDS = 15 * 60L

    /** Soonest first, without journeys whose first departure was 15 minutes ago or more. */
    fun live(list: List<PlannedJourney>, now: Instant): List<PlannedJourney> =
        list.filter { now.isBefore(it.departure.plusSeconds(GRACE_AFTER_DEPARTURE_SECONDS)) }.sortedBy { it.departure }

    /** Dedupe on id; when over the cap the latest-departing is dropped (which can be the new one). */
    fun adding(journey: PlannedJourney, list: List<PlannedJourney>, now: Instant): List<PlannedJourney> {
        val items = live(list, now)
        if (items.any { it.id == journey.id }) return items
        return (items + journey).sortedBy { it.departure }.take(CAP)
    }
}

interface SavedJourneyStoring {
    fun load(): List<PlannedJourney>
    fun add(journey: PlannedJourney)
    fun remove(id: String)
}

class KeyValuesSavedJourneyStore(private val store: KeyValues, private val now: () -> Instant = { Instant.now() }) : SavedJourneyStoring {
    private fun read() = VersionedBlob.read(store, KEY).mapNotNull(PlanCoding::journey)
    private fun write(items: List<PlannedJourney>) = VersionedBlob.write(store, KEY, items.map { PlanCoding.json(it) })
    override fun load() = SavedJourneyList.live(read(), now())
    override fun add(journey: PlannedJourney) = write(SavedJourneyList.adding(journey, read(), now()))
    override fun remove(id: String) = write(read().filter { it.id != id })
    companion object { const val KEY = "savedJourneys" }
}

class InMemorySavedJourneyStore(items: List<PlannedJourney> = emptyList(), private val now: () -> Instant = { Instant.now() }) : SavedJourneyStoring {
    private var items = items
    override fun load() = SavedJourneyList.live(items, now())
    override fun add(journey: PlannedJourney) { items = SavedJourneyList.adding(journey, items, now()) }
    override fun remove(id: String) { items = items.filter { it.id != id } }
}

// Recent searches

data class StationPair(val from: String, val to: String)

object RecentSearchList {
    const val CAP = 8
    fun adding(pair: StationPair, list: List<StationPair>): List<StationPair> = (listOf(pair) + list.filter { it != pair }).take(CAP)
}

interface RecentSearchStoring {
    fun load(): List<StationPair>
    fun record(pair: StationPair)
}

class KeyValuesRecentSearchStore(private val store: KeyValues) : RecentSearchStoring {
    override fun load(): List<StationPair> = VersionedBlob.read(store, KEY).mapNotNull { o ->
        if (o.has("f") && o.has("to")) StationPair(o.optString("f"), o.optString("to")) else null
    }
    override fun record(pair: StationPair) =
        VersionedBlob.write(store, KEY, RecentSearchList.adding(pair, load()).map { JSONObject().put("f", it.from).put("to", it.to) })
    companion object { const val KEY = "recentSearches" }
}

class InMemoryRecentSearchStore(items: List<StationPair> = emptyList()) : RecentSearchStoring {
    private var items = items
    override fun load() = items
    override fun record(pair: StationPair) { items = RecentSearchList.adding(pair, items) }
}

// History (Past journeys)

data class HistoryEntry(val from: String, val to: String, val departure: Instant, val arrival: Instant, val changes: Int, val completedAt: Instant)

object HistoryList {
    const val CAP = 50
    fun adding(entry: HistoryEntry, list: List<HistoryEntry>): List<HistoryEntry> = (listOf(entry) + list).take(CAP)
}

interface JourneyHistoryStoring {
    fun load(): List<HistoryEntry>
    fun add(entry: HistoryEntry)
}

class KeyValuesJourneyHistoryStore(private val store: KeyValues) : JourneyHistoryStoring {
    override fun load(): List<HistoryEntry> = VersionedBlob.read(store, KEY).mapNotNull { o ->
        try {
            HistoryEntry(o.getString("f"), o.getString("to"), Instant.ofEpochSecond(o.getLong("d")), Instant.ofEpochSecond(o.getLong("a")),
                o.getInt("c"), Instant.ofEpochSecond(o.getLong("at")))
        } catch (e: Exception) { null }
    }
    override fun add(entry: HistoryEntry) = VersionedBlob.write(store, KEY, HistoryList.adding(entry, load()).map { e ->
        JSONObject().put("f", e.from).put("to", e.to).put("d", e.departure.epochSecond).put("a", e.arrival.epochSecond)
            .put("c", e.changes).put("at", e.completedAt.epochSecond)
    })
    companion object { const val KEY = "journeyHistory" }
}

class InMemoryJourneyHistoryStore(items: List<HistoryEntry> = emptyList()) : JourneyHistoryStoring {
    private var items = items
    override fun load() = items
    override fun add(entry: HistoryEntry) { items = HistoryList.adding(entry, items) }
}

// Plan progress

/** The plan being followed. [nextLegIndex] indexes `journey.legs` for the train after the one now tracked; null when the tracked train is last. */
data class PlanProgress(val journey: PlannedJourney, val nextLegIndex: Int?) {
    /** An hour after the next leg's departure; an hour after arrival when no train follows. */
    val expiresAt: Instant
        get() = ((nextLegIndex?.let { journey.legs[it] as? PlannedLeg.Train })?.departure ?: journey.arrival).plusSeconds(KEEP_AFTER_SECONDS)

    /** True when [nextLegIndex] is null or points at a train leg. */
    val isConsistent: Boolean get() = nextLegIndex == null || (nextLegIndex in journey.legs.indices && journey.legs[nextLegIndex] is PlannedLeg.Train)

    companion object { const val KEEP_AFTER_SECONDS = 3600L }
}

interface PlanProgressStoring {
    /** null when nothing is stored, the data is unreadable, or the progress has expired. */
    fun load(): PlanProgress?
    fun save(progress: PlanProgress)
    fun clear()
}

class KeyValuesPlanProgressStore(private val store: KeyValues, private val now: () -> Instant = { Instant.now() }) : PlanProgressStoring {
    override fun load(): PlanProgress? {
        val o = VersionedBlob.read(store, KEY).firstOrNull() ?: return null
        val journey = o.optJSONObject("journey")?.let(PlanCoding::journey) ?: return null
        val progress = PlanProgress(journey, if (o.has("next")) o.optInt("next") else null)
        return progress.takeIf { it.isConsistent && !now().isAfter(it.expiresAt) }
    }
    override fun save(progress: PlanProgress) {
        val item = JSONObject().put("journey", PlanCoding.json(progress.journey))
        progress.nextLegIndex?.let { item.put("next", it) }
        VersionedBlob.write(store, KEY, listOf(item))
    }
    /** `KeyValues` cannot remove a key, so an empty string stands for nothing. */
    override fun clear() = store.putString(KEY, "")
    companion object { const val KEY = "planProgress" }
}

class InMemoryPlanProgressStore(private var progress: PlanProgress? = null, private val now: () -> Instant = { Instant.now() }) : PlanProgressStoring {
    override fun load() = progress?.takeIf { it.isConsistent && !now().isAfter(it.expiresAt) }
    override fun save(progress: PlanProgress) { this.progress = progress }
    override fun clear() { progress = null }
}
```

- [ ] **Step 8: run, see pass.** Android command as Step 6 (also add `--tests "com.trainalarm.app.SessionModelTest"` as a regression check that `ActiveJourneyRecord` still builds). Expected `BUILD SUCCESSFUL`.

- [ ] **Step 9: commit**

```bash
git add ios/Sources/TrainAlarm/Planning/PlanStores.swift ios/Sources/TrainAlarm/Tracking/ActiveJourneyStore.swift \
  ios/Tests/TrainAlarmTests/Planning/PlanFixtures.swift ios/Tests/TrainAlarmTests/Planning/PlanStoresTests.swift ios/Tests/TrainAlarmTests/Tracking/ActiveJourneyStoreTests.swift \
  android/app/src/main/java/com/trainalarm/app/planning/PlanStores.kt android/app/src/main/java/com/trainalarm/app/tracking/ActiveJourneyStore.kt \
  android/app/src/test/java/com/trainalarm/app/planning/PlanFixtures.kt android/app/src/test/java/com/trainalarm/app/planning/PlanStoresTest.kt \
  android/app/src/test/java/com/trainalarm/app/tracking/ActiveJourneyStoreTest.kt
git commit -m "Feature: Add saved, recent, history and plan-progress stores on both platforms" -m "One versioned JSON value each, caps and eviction per the spec, corrupt data reads as empty; the active-journey record gains an optional plan reference that old records still decode without." -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## 8. Task T5: `LegMatcher` and `LondonTime` (planned train to a real RTT service)

**Proves:** A4. A planned train leg is matched to exactly one real RTT service, by UID when the trip id carries one and by the departure board otherwise; every match is verified at both ends (departure at `from` and arrival at `to`, both within 60 s of the plan); one match costs at most 5 RTT calls; rate limits and cancellation are never swallowed; the UID route is skipped for the session once it has answered 404; nothing is requested for a train that is not today or has already left. `LondonTime` resolves wall-clock times across the clock changes the same way on both platforms. Verified with **built service rows** (`PlanServices`), not with the real `RttMapper` fixtures; that gap is listed in section 15.

**Files**
- Create `ios/Sources/TrainAlarm/Planning/LegMatcher.swift`, `ios/Sources/TrainAlarm/Planning/LondonTime.swift`
- Create `ios/Tests/TrainAlarmTests/Planning/PlanFakes.swift`, `LegMatcherTests.swift`, `LondonTimeTests.swift`
- Create `android/app/src/main/java/com/trainalarm/app/planning/LegMatcher.kt`, `.../planning/LondonTime.kt`
- Create `android/app/src/test/java/com/trainalarm/app/planning/PlanFakes.kt`, `LegMatcherTest.kt`, `LondonTimeTest.kt`

Design (the spec's section 3, with section 15 item 1 resolved): RTT board rows carry only the boarding-station stop, so a board row proves the departure but not the arrival at `leg.to`; each candidate is therefore verified with one `serviceDetails` call. Order of attempts:

1. The leg's day is not today in London: `.notToday`, no request. The leg left more than 60 s ago: `.notFound`, no request.
2. UID route (skipped when `uidRouteDisabled`). A trip id of the form `20261223_07:25_gb-national-rail_W76844_...` becomes service id `W76844:2026-12-23`; one `serviceDetails` call, verified. A 404 sets `uidRouteDisabled` for the life of the matcher (the session). Any other failure falls through to step 3, except `rateLimited` / HTTP 429 and cancellation, which propagate.
3. Board route. `timeFrom = max(now, departure - 120 s)`, `callingAt: leg.to`; rows whose stop at `leg.from` departs within 60 s of the plan, closest first, at most `maxCandidates` (default 3); each verified through `serviceDetails`. First verified match wins; none gives `.notFound`.

Worst case: 1 (UID) + 1 (board) + 3 (verify) = 5 calls. The matcher is `@MainActor` on iOS (one instance per `SessionModel`, so the 404 flag lives for the session).

Real signatures used (read from the repo): iOS `TrainDataProvider.departureBoard(station:from:callingAt:)` and `serviceDetails(serviceId:date: Date)`; Android `departureBoard(station, from: Instant, callingAt)` and `serviceDetails(serviceId: String, date: LocalDate)`, so the Android matcher passes `LondonTime.dayOf(leg.departure)`. iOS `FakeClock(start:)`, Android `FakeClock(start: Instant)`. Android `ProviderError.RateLimited(retryAfterSeconds: Long?)` and `Http(code)` are plain classes (no `equals`), so Android tests assert type and fields.

### T5-iOS

- [ ] **Step 1: shared fakes.** `ios/Tests/TrainAlarmTests/Planning/PlanFakes.swift` (used again by T6 and T7). The existing `SessionModelTests` has a private-by-use `Harness` but its `FakePermissions` is a nested, non-private class (`SessionModelTests.FakePermissions`, required `.alarm`, optional `.location`, both granted by default), which T6 uses directly. The provider fake is new and named `PlanProvider` (the existing `FakeProvider` in `TrackingFakes.swift` serves the tracker tests and is not scriptable per service id).

```swift
import Foundation
@testable import TrainAlarm

/// Lets a test hold a call open and release it later.
actor AsyncGate {
    private var isOpen = false
    private var waiters: [CheckedContinuation<Void, Never>] = []
    func wait() async { if isOpen { return }; await withCheckedContinuation { waiters.append($0) } }
    func open() { isOpen = true; waiters.forEach { $0.resume() }; waiters = [] }
}

/// A provider whose answers are scripted per call. Counts every call so tests can assert "no request".
final class PlanProvider: TrainDataProvider {
    var boardResult: Result<[Service], Error> = .success([])
    var details: [String: Result<Service, Error>] = [:]
    /// When set, `serviceDetails` waits on it first (a held-open match).
    var detailGate: AsyncGate?
    private(set) var boardCalls: [(station: String, from: Date, callingAt: String?)] = []
    private(set) var detailCalls: [String] = []

    func searchStations(query: String) async throws -> [Station] { [] }
    func departureBoard(station: Station, from: Date, callingAt: Station?) async throws -> [Service] {
        boardCalls.append((station.id, from, callingAt?.id))
        return try boardResult.get()
    }
    func serviceDetails(serviceId: String, date: Date) async throws -> Service {
        detailCalls.append(serviceId)
        if let detailGate { await detailGate.wait() }
        guard let result = details[serviceId] else { throw ProviderError.http(404) }
        return try result.get()
    }
    var totalCalls: Int { boardCalls.count + detailCalls.count }
}

/// A planner that answers from a closure; records every call.
final class FakePlanner: JourneyPlanner {
    var handler: (PlanQuery, PageToken?) async throws -> PlanPage = { _, _ in PlanPage(journeys: [], earlierToken: nil, laterToken: nil, skipped: 0) }
    private(set) var calls: [(PlanQuery, PageToken?)] = []
    func plan(_ query: PlanQuery, page: PageToken?) async throws -> PlanPage {
        calls.append((query, page))
        return try await handler(query, page)
    }
}

enum PlanServices {
    /// A service with the given stops: (CRS, arrival, departure). Stations come from the directory so they carry coordinates.
    static func service(id: String, directory: StationDirectory, _ stops: [(String, Date?, Date?)]) -> Service {
        ServiceBuilder.service(id: id, stops: stops.map { crs, arr, dep in
            Stop(station: directory.station(crs: crs)!, scheduledArrival: arr, scheduledDeparture: dep, estimatedArrival: arr, estimatedDeparture: dep)
        })
    }
    /// The stand-in for one planned train leg, optionally shifted.
    static func service(for leg: TrainLeg, id: String, directory: StationDirectory, shift: TimeInterval = 0, arrivalShift: TimeInterval = 0) -> Service {
        service(id: id, directory: directory, [(leg.from, nil, leg.departure.addingTimeInterval(shift)), (leg.to, leg.arrival.addingTimeInterval(arrivalShift), nil)])
    }
}
```

- [ ] **Step 2: failing tests.** `ios/Tests/TrainAlarmTests/Planning/LegMatcherTests.swift`:

```swift
import XCTest
@testable import TrainAlarm

@MainActor
final class LegMatcherTests: XCTestCase {
    private var directory: StationDirectory!
    private let provider = PlanProvider()
    // 2026-12-23 07:25 GMT; the day is "today" for every test except the future-day one.
    private let dep = PlanFixtures.date("2026-12-23T07:25:00Z")
    private var leg: TrainLeg!
    private var nowDate = PlanFixtures.date("2026-12-23T06:00:00Z")
    private var matcher: LegMatcher!

    override func setUpWithError() throws {
        directory = try StationDirectory.load()
        leg = TrainLeg(from: "RDG", to: "PAD", departure: dep, arrival: dep.addingTimeInterval(27 * 60), operatorName: "GWR", headsign: "London Paddington",
                       tripId: "20261223_07:25_gb-national-rail_W76844_1")
        matcher = LegMatcher(provider: provider, directory: directory, now: { self.nowDate })
    }
    private func real(_ id: String = "W76844:2026-12-23", shift: TimeInterval = 0, arrivalShift: TimeInterval = 0) -> Service {
        PlanServices.service(for: leg, id: id, directory: directory, shift: shift, arrivalShift: arrivalShift)
    }
    private func row(_ id: String, offset: TimeInterval) -> Service {
        PlanServices.service(id: id, directory: directory, [("RDG", nil, dep.addingTimeInterval(offset))])
    }

    func testTheTripIdUidBecomesAServiceId() {
        XCTAssertEqual(LegMatcher.serviceId(fromTripId: "20261223_07:25_gb-national-rail_W76844_1"), "W76844:2026-12-23")
        XCTAssertNil(LegMatcher.serviceId(fromTripId: "garbage"))
        XCTAssertNil(LegMatcher.serviceId(fromTripId: "2026122_07:25_x_W1_1"))
    }

    func testTheUidRouteMatchesWithOneCallAndNoBoard() async throws {
        provider.details["W76844:2026-12-23"] = .success(real())
        XCTAssertEqual(try await matcher.match(leg), .matched(real()))
        XCTAssertEqual(provider.detailCalls, ["W76844:2026-12-23"])
        XCTAssertTrue(provider.boardCalls.isEmpty)
    }

    func testAUidServiceThatDoesNotCallAtBothEndsFallsBackToTheBoard() async throws {
        provider.details["W76844:2026-12-23"] = .success(real(arrivalShift: 600))     // arrives 10 minutes off: not this train
        provider.boardResult = .success([row("X1:2026-12-23", offset: 0)])
        provider.details["X1:2026-12-23"] = .success(real("X1:2026-12-23"))
        XCTAssertEqual(try await matcher.match(leg), .matched(real("X1:2026-12-23")))
        XCTAssertEqual(provider.boardCalls.count, 1)
    }

    func testAUid404FallsThroughToTheBoardAndDisablesTheUidRouteForTheSession() async throws {
        provider.boardResult = .success([row("B1", offset: 30)])
        provider.details["B1"] = .success(real("B1", shift: 30))
        XCTAssertEqual(try await matcher.match(leg), .matched(real("B1", shift: 30)))
        XCTAssertTrue(matcher.uidRouteDisabled)
        XCTAssertEqual(provider.detailCalls, ["W76844:2026-12-23", "B1"])
        _ = try await matcher.match(leg)
        XCTAssertEqual(provider.detailCalls, ["W76844:2026-12-23", "B1", "B1"])      // no second UID call
    }

    func testANon404UidFailureDoesNotDisableTheUidRoute() async throws {
        provider.details["W76844:2026-12-23"] = .failure(ProviderError.network("offline"))
        _ = try await matcher.match(leg)
        XCTAssertFalse(matcher.uidRouteDisabled)
    }

    func testTheBoardRequestNeverAsksForThePastAndFiltersByDestination() async throws {
        nowDate = dep.addingTimeInterval(-60)                                         // one minute before: dep - 120 s is in the past
        _ = try await matcher.match(leg)
        let call = try XCTUnwrap(provider.boardCalls.first)
        XCTAssertEqual(call.station, "RDG")
        XCTAssertEqual(call.callingAt, "PAD")
        XCTAssertEqual(call.from, nowDate)                                            // max(now, dep - 120 s)
        nowDate = dep.addingTimeInterval(-3600)
        _ = try await matcher.match(leg)
        XCTAssertEqual(provider.boardCalls.last?.from, dep.addingTimeInterval(-120))
    }

    func testOnlyTheThreeClosestCandidatesWithinAMinuteAreVerifiedSoAMatchCostsAtMostFiveCalls() async throws {
        let offsets: [TimeInterval] = [50, -10, 30, 5, 70]
        provider.boardResult = .success(offsets.enumerated().map { row("C\($0.offset)", offset: $0.element) })
        XCTAssertEqual(try await matcher.match(leg), .notFound)
        XCTAssertEqual(provider.detailCalls.filter { $0.hasPrefix("C") }, ["C3", "C1", "C2"])   // deltas 5, 10, 30; 50 is fourth, 70 is outside
        XCTAssertEqual(provider.totalCalls, 5)                                        // UID + board + 3
    }

    func testMaxCandidatesLimitsTheVerifications() async throws {
        provider.boardResult = .success([row("C0", offset: 5), row("C1", offset: 10)])
        _ = try await matcher.match(leg, maxCandidates: 1)
        XCTAssertEqual(provider.detailCalls.filter { $0.hasPrefix("C") }, ["C0"])
    }

    func testAnArrivalMoreThanAMinuteOffRejectsTheCandidate() async throws {
        provider.boardResult = .success([row("D", offset: 0)])
        provider.details["D"] = .success(real("D", arrivalShift: 61))
        XCTAssertEqual(try await matcher.match(leg), .notFound)
        provider.details["D"] = .success(real("D", arrivalShift: 60))
        XCTAssertEqual(try await matcher.match(leg), .matched(real("D", arrivalShift: 60)))
    }

    func testRateLimitingPropagatesFromEitherRoute() async {
        provider.details["W76844:2026-12-23"] = .failure(ProviderError.rateLimited(retryAfter: 30))
        await assertThrows(ProviderError.rateLimited(retryAfter: 30))
        provider.details["W76844:2026-12-23"] = .failure(ProviderError.http(429))
        await assertThrows(ProviderError.http(429))
        provider.details = [:]
        provider.boardResult = .failure(ProviderError.rateLimited(retryAfter: nil))
        await assertThrows(ProviderError.rateLimited(retryAfter: nil))
    }

    func testCancellationPropagates() async {
        provider.details["W76844:2026-12-23"] = .failure(CancellationError())
        do { _ = try await matcher.match(leg); XCTFail("expected cancellation") } catch { XCTAssertTrue(error is CancellationError) }
    }

    func testABoardFailureThatIsNotRateLimitingIsNotFoundNotAnError() async throws {
        provider.boardResult = .failure(ProviderError.network("offline"))
        XCTAssertEqual(try await matcher.match(leg), .notFound)
    }

    func testAnotherDayMakesNoRequests() async throws {
        let tomorrow = TrainLeg(from: leg.from, to: leg.to, departure: dep.addingTimeInterval(86_400), arrival: leg.arrival.addingTimeInterval(86_400),
                                operatorName: "GWR", headsign: "", tripId: "20261224_07:25_gb-national-rail_W76844_1")
        XCTAssertEqual(try await matcher.match(tomorrow), .notToday)
        XCTAssertEqual(provider.totalCalls, 0)
    }

    func testATrainThatHasAlreadyLeftIsNotFoundWithoutRequests() async throws {
        nowDate = dep.addingTimeInterval(61)
        XCTAssertEqual(try await matcher.match(leg), .notFound)
        XCTAssertEqual(provider.totalCalls, 0)
        nowDate = dep.addingTimeInterval(60)                                          // still inside the tolerance: asks
        _ = try await matcher.match(leg)
        XCTAssertGreaterThan(provider.totalCalls, 0)
    }

    func testTodayIsDecidedInLondonNotUtc() async throws {
        // 23:30 UTC on 23 June is 00:30 BST on the 24th.
        let summerDep = PlanFixtures.date("2026-06-23T23:30:00Z")
        let l = TrainLeg(from: "RDG", to: "PAD", departure: summerDep, arrival: summerDep.addingTimeInterval(1500), operatorName: "", headsign: "", tripId: "x")
        nowDate = PlanFixtures.date("2026-06-23T23:00:00Z")          // 00:00 BST on the 24th: same London day
        XCTAssertNotEqual(try await matcher.match(l), .notToday)
        nowDate = PlanFixtures.date("2026-06-23T10:00:00Z")          // still the 23rd in London
        XCTAssertEqual(try await matcher.match(l), .notToday)
    }

    private func assertThrows(_ expected: ProviderError, file: StaticString = #filePath, line: UInt = #line) async {
        do { _ = try await matcher.match(leg); XCTFail("expected \(expected)", file: file, line: line) }
        catch { XCTAssertEqual(error as? ProviderError, expected, file: file, line: line) }
    }
}
```

`ios/Tests/TrainAlarmTests/Planning/LondonTimeTests.swift` (the same rows as the Android `LondonTimeTest`; Foundation's own behaviour in a clock change is **unverified**, so these tests are the proof and the implementation below does not rely on it):

```swift
import XCTest
@testable import TrainAlarm

final class LondonTimeTests: XCTestCase {
    private func utc(_ iso: String) -> Date { PlanFixtures.date(iso) }

    func testWinterIsTheSameWallClock() {
        XCTAssertEqual(LondonTime.date(year: 2026, month: 12, day: 23, hour: 8, minute: 30), utc("2026-12-23T08:30:00Z"))
    }
    func testSummerSubtractsTheBstHour() {
        XCTAssertEqual(LondonTime.date(year: 2026, month: 7, day: 1, hour: 8, minute: 30), utc("2026-07-01T07:30:00Z"))
    }
    func testTheSpringForwardGapMovesForward() {
        // 01:30 on 28 March 2027 does not exist; London skips from 01:00 GMT to 02:00 BST, so it becomes 02:30 BST = 01:30Z.
        XCTAssertEqual(LondonTime.date(year: 2027, month: 3, day: 28, hour: 1, minute: 30), utc("2027-03-28T01:30:00Z"))
    }
    func testTheAutumnOverlapTakesTheFirstOccurrence() {
        // 01:30 on 25 October 2026 happens twice; the first is BST = 00:30Z.
        XCTAssertEqual(LondonTime.date(year: 2026, month: 10, day: 25, hour: 1, minute: 30), utc("2026-10-25T00:30:00Z"))
    }
    func testSameDayUsesTheLondonCalendar() {
        XCTAssertTrue(LondonTime.sameDay(utc("2026-06-23T23:30:00Z"), utc("2026-06-24T10:00:00Z")))     // both the 24th in London
        XCTAssertFalse(LondonTime.sameDay(utc("2026-06-23T22:30:00Z"), utc("2026-06-24T10:00:00Z")))
    }
}
```

- [ ] **Step 3: run, see fail.** iOS command with `-only-testing:TrainAlarmTests/LegMatcherTests -only-testing:TrainAlarmTests/LondonTimeTests`. Expected `cannot find 'LegMatcher' in scope`.

- [ ] **Step 4: implement.** `ios/Sources/TrainAlarm/Planning/LondonTime.swift`:

```swift
import Foundation

/// London wall-clock helpers shared by the matcher, the planner UI and the demo planner.
enum LondonTime {
    static let zone = TimeZone(identifier: "Europe/London")!

    static var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        return calendar
    }

    /// True when both instants fall on the same London calendar day.
    static func sameDay(_ a: Date, _ b: Date) -> Bool { calendar.isDate(a, inSameDayAs: b) }

    /// A London wall-clock time as an instant, with one rule on both platforms (Android: `atZone`): a time that does not
    /// exist (clocks go forward) is read with the offset from before the change, which moves it forward; a time that
    /// happens twice takes the first occurrence. Written with `secondsFromGMT(for:)` on purpose, so the result does not
    /// depend on how `Calendar` treats gaps (unverified); `LondonTimeTests` is the proof.
    static func date(year: Int, month: Int, day: Int, hour: Int, minute: Int) -> Date? {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(identifier: "UTC")!
        guard let wall = utc.date(from: DateComponents(year: year, month: month, day: day, hour: hour, minute: minute)) else { return nil }
        let before = zone.secondsFromGMT(for: wall.addingTimeInterval(-86_400))
        let after = zone.secondsFromGMT(for: wall.addingTimeInterval(86_400))
        let valid = Set([before, after])
            .map { (offset: Int) in (offset, wall.addingTimeInterval(-Double(offset))) }
            .filter { zone.secondsFromGMT(for: $0.1) == $0.0 }
            .map(\.1)
        return valid.min() ?? wall.addingTimeInterval(-Double(before))
    }
}
```

`ios/Sources/TrainAlarm/Planning/LegMatcher.swift`:

```swift
import Foundation

enum LegMatch: Equatable {
    case matched(Service)
    case notToday
    case notFound
}

/// Finds the real RTT service for a planned train. Spec section 3; one instance per session, so `uidRouteDisabled` lives that long.
@MainActor
final class LegMatcher {
    static let tolerance: TimeInterval = 60
    static let lookBack: TimeInterval = 120
    static let candidateCap = 3

    private let provider: TrainDataProvider
    private let directory: StationDirectory
    private let now: () -> Date
    /// Set once the UID route has answered 404: the planner's ids are not RTT's, so stop spending a call on it.
    private(set) var uidRouteDisabled = false

    init(provider: TrainDataProvider, directory: StationDirectory, now: @escaping () -> Date = Date.init) {
        self.provider = provider
        self.directory = directory
        self.now = now
    }

    /// `20261223_07:25_gb-national-rail_W76844_1` becomes `W76844:2026-12-23`.
    nonisolated static func serviceId(fromTripId tripId: String) -> String? {
        let parts = tripId.split(separator: "_", omittingEmptySubsequences: false)
        guard parts.count >= 4, parts[0].count == 8, parts[0].allSatisfy(\.isNumber), !parts[3].isEmpty else { return nil }
        let d = String(parts[0])
        return "\(parts[3]):\(d.prefix(4))-\(d.dropFirst(4).prefix(2))-\(d.suffix(2))"
    }

    func match(_ leg: TrainLeg, maxCandidates: Int = LegMatcher.candidateCap) async throws -> LegMatch {
        let current = now()
        guard LondonTime.sameDay(leg.departure, current) else { return .notToday }
        guard current <= leg.departure.addingTimeInterval(Self.tolerance) else { return .notFound }      // already left
        guard let from = directory.station(crs: leg.from), let to = directory.station(crs: leg.to) else { return .notFound }

        if !uidRouteDisabled, let id = Self.serviceId(fromTripId: leg.tripId) {
            if let service = try await verified(id, leg: leg, isUidRoute: true) { return .matched(service) }
        }

        let timeFrom = max(current, leg.departure.addingTimeInterval(-Self.lookBack))
        let rows: [Service]
        do { rows = try await provider.departureBoard(station: from, from: timeFrom, callingAt: to) }
        catch let error where Self.mustPropagate(error) { throw error }
        catch { return .notFound }

        let candidates = rows
            .compactMap { row -> (Service, TimeInterval)? in
                guard let stop = row.journey.stops.first(where: { $0.station.id == leg.from }), let d = stop.scheduledDeparture else { return nil }
                let delta = abs(d.timeIntervalSince(leg.departure))
                return delta <= Self.tolerance ? (row, delta) : nil
            }
            .sorted { $0.1 < $1.1 }
            .prefix(maxCandidates)
        for (row, _) in candidates {
            if let service = try await verified(row.id, leg: leg, isUidRoute: false) { return .matched(service) }
        }
        return .notFound
    }

    /// One `serviceDetails` call; the service only counts when it leaves `from` and reaches `to` on the plan's times.
    private func verified(_ id: String, leg: TrainLeg, isUidRoute: Bool) async throws -> Service? {
        let service: Service
        do { service = try await provider.serviceDetails(serviceId: id, date: leg.departure) }
        catch let error where Self.mustPropagate(error) { throw error }
        catch {
            if isUidRoute, case ProviderError.http(404) = error { uidRouteDisabled = true }
            return nil
        }
        let stops = service.journey.stops
        guard let fromIndex = stops.firstIndex(where: { $0.station.id == leg.from }),
              let toIndex = stops.firstIndex(where: { $0.station.id == leg.to }), fromIndex < toIndex,
              let dep = stops[fromIndex].scheduledDeparture, let arr = stops[toIndex].scheduledArrival,
              abs(dep.timeIntervalSince(leg.departure)) <= Self.tolerance,
              abs(arr.timeIntervalSince(leg.arrival)) <= Self.tolerance else { return nil }
        return service
    }

    /// Rate limiting and cancellation must reach the caller; every other failure just means "not this route".
    nonisolated static func mustPropagate(_ error: Error) -> Bool {
        if error is CancellationError { return true }
        if case ProviderError.rateLimited = error { return true }
        if case ProviderError.http(429) = error { return true }
        return false
    }
}
```

- [ ] **Step 5: run, see pass.** Same command as Step 3. Expected `** TEST SUCCEEDED **`.

### T5-Android

- [ ] **Step 6: fakes and failing tests.** `android/app/src/test/java/com/trainalarm/app/planning/PlanFakes.kt`. The existing `SessionModelTest` already declares a `ScriptedProvider` and a private `FakePermissions` of its own, so the plan's helpers have different names (`PlanProvider`, `PlanPermissions`) to avoid any clash.

```kotlin
package com.trainalarm.app.planning

import com.trainalarm.app.model.Service
import com.trainalarm.app.model.Station
import com.trainalarm.app.model.Stop
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import com.trainalarm.app.provider.TrainDataProvider
import com.trainalarm.app.tracking.ServiceBuilder
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred

/** A provider whose answers are scripted per call. Counts every call so tests can assert "no request". */
class PlanProvider : TrainDataProvider {
    var boardResult: () -> List<Service> = { emptyList() }
    val details = mutableMapOf<String, () -> Service>()
    /** When set, `serviceDetails` waits on it first (a held-open match). */
    var detailGate: CompletableDeferred<Unit>? = null
    val boardCalls = mutableListOf<Triple<String, Instant, String?>>()
    val detailCalls = mutableListOf<String>()
    val detailDates = mutableListOf<LocalDate>()
    val totalCalls: Int get() = boardCalls.size + detailCalls.size

    override suspend fun searchStations(query: String): List<Station> = emptyList()
    override suspend fun departureBoard(station: Station, from: Instant, callingAt: Station?): List<Service> {
        boardCalls += Triple(station.id, from, callingAt?.id)
        return boardResult()
    }
    override suspend fun serviceDetails(serviceId: String, date: LocalDate): Service {
        detailCalls += serviceId
        detailDates += date
        detailGate?.await()
        return (details[serviceId] ?: { throw ProviderError.Http(404) })()
    }
}

/** A planner that answers from a lambda; records every call. */
class FakePlanner : JourneyPlanner {
    var handler: suspend (PlanQuery, PageToken?) -> PlanPage = { _, _ -> PlanPage(emptyList(), null, null, 0) }
    val calls = mutableListOf<Pair<PlanQuery, PageToken?>>()
    override suspend fun plan(query: PlanQuery, page: PageToken?): PlanPage { calls += query to page; return handler(query, page) }
}

object PlanServices {
    fun service(id: String, directory: StationDirectory, vararg stops: Triple<String, Instant?, Instant?>): Service =
        ServiceBuilder.service(id = id, stops = stops.map { (crs, arr, dep) -> Stop(directory.station(crs)!!, arr, dep, arr, dep) })

    fun forLeg(leg: PlannedLeg.Train, id: String, directory: StationDirectory, shiftSeconds: Long = 0, arrivalShiftSeconds: Long = 0): Service = service(
        id, directory,
        Triple(leg.from, null, leg.departure.plusSeconds(shiftSeconds)),
        Triple(leg.to, leg.arrival.plusSeconds(arrivalShiftSeconds), null)
    )
}
```

(Before writing it, open `android/app/src/test/java/com/trainalarm/app/tracking/ServiceBuilder.kt` and confirm the parameter names of `ServiceBuilder.service(...)` and the `Stop` constructor order; adjust the two calls if they differ. The iOS equivalents were read from the repo: `ServiceBuilder.service(id:stops:)` and `Stop(station:scheduledArrival:scheduledDeparture:estimatedArrival:estimatedDeparture:)`.)

`android/app/src/test/java/com/trainalarm/app/planning/LegMatcherTest.kt`:

```kotlin
package com.trainalarm.app.planning

import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegMatcherTest {
    private val directory = StationDirectory.parse(File("src/main/assets/stations.json").readText(Charsets.UTF_8))
    private val provider = PlanProvider()
    private val dep = Instant.parse("2026-12-23T07:25:00Z")
    private val leg = PlannedLeg.Train("RDG", "PAD", dep, dep.plusSeconds(27 * 60), "GWR", "London Paddington", "20261223_07:25_gb-national-rail_W76844_1")
    private var nowInstant = Instant.parse("2026-12-23T06:00:00Z")
    private val matcher = LegMatcher(provider, directory) { nowInstant }
    private fun real(id: String = "W76844:2026-12-23", shift: Long = 0, arrivalShift: Long = 0) = PlanServices.forLeg(leg, id, directory, shift, arrivalShift)
    private fun row(id: String, offset: Long) = PlanServices.service(id, directory, Triple("RDG", null, dep.plusSeconds(offset)))
    private fun match(l: PlannedLeg.Train = leg, maxCandidates: Int = LegMatcher.CANDIDATE_CAP) = runBlocking { matcher.match(l, maxCandidates) }
    private fun thrown(): Throwable? = try { match(); null } catch (e: Throwable) { e }

    @Test fun theTripIdUidBecomesAServiceId() {
        assertEquals("W76844:2026-12-23", LegMatcher.serviceId("20261223_07:25_gb-national-rail_W76844_1"))
        assertNull(LegMatcher.serviceId("garbage"))
        assertNull(LegMatcher.serviceId("2026122_07:25_x_W1_1"))
    }

    @Test fun theUidRouteMatchesWithOneCallAndNoBoardAndAsksForTheLondonDay() {
        provider.details["W76844:2026-12-23"] = { real() }
        assertEquals(LegMatch.Matched(real()), match())
        assertEquals(listOf("W76844:2026-12-23"), provider.detailCalls)
        assertEquals(listOf(LocalDate.of(2026, 12, 23)), provider.detailDates)
        assertTrue(provider.boardCalls.isEmpty())
    }

    @Test fun aUidServiceThatDoesNotCallAtBothEndsFallsBackToTheBoard() {
        provider.details["W76844:2026-12-23"] = { real(arrivalShift = 600) }
        provider.boardResult = { listOf(row("X1:2026-12-23", 0)) }
        provider.details["X1:2026-12-23"] = { real("X1:2026-12-23") }
        assertEquals(LegMatch.Matched(real("X1:2026-12-23")), match())
        assertEquals(1, provider.boardCalls.size)
    }

    @Test fun aUid404FallsThroughToTheBoardAndDisablesTheUidRouteForTheSession() {
        provider.boardResult = { listOf(row("B1", 30)) }
        provider.details["B1"] = { real("B1", shift = 30) }
        assertEquals(LegMatch.Matched(real("B1", shift = 30)), match())
        assertTrue(matcher.uidRouteDisabled)
        assertEquals(listOf("W76844:2026-12-23", "B1"), provider.detailCalls)
        match()
        assertEquals(listOf("W76844:2026-12-23", "B1", "B1"), provider.detailCalls)      // no second UID call
    }

    @Test fun aNon404UidFailureDoesNotDisableTheUidRoute() {
        provider.details["W76844:2026-12-23"] = { throw ProviderError.Network("offline") }
        match()
        assertFalse(matcher.uidRouteDisabled)
    }

    @Test fun theBoardRequestNeverAsksForThePastAndFiltersByDestination() {
        nowInstant = dep.minusSeconds(60)
        match()
        assertEquals(Triple("RDG", nowInstant, "PAD"), provider.boardCalls.first())
        nowInstant = dep.minusSeconds(3600)
        match()
        assertEquals(dep.minusSeconds(120), provider.boardCalls.last().second)
    }

    @Test fun onlyTheThreeClosestCandidatesWithinAMinuteAreVerifiedSoAMatchCostsAtMostFiveCalls() {
        provider.boardResult = { listOf(50L, -10L, 30L, 5L, 70L).mapIndexed { i, o -> row("C$i", o) } }
        assertEquals(LegMatch.NotFound, match())
        assertEquals(listOf("C3", "C1", "C2"), provider.detailCalls.filter { it.startsWith("C") })
        assertEquals(5, provider.totalCalls)
    }

    @Test fun maxCandidatesLimitsTheVerifications() {
        provider.boardResult = { listOf(row("C0", 5), row("C1", 10)) }
        match(maxCandidates = 1)
        assertEquals(listOf("C0"), provider.detailCalls.filter { it.startsWith("C") })
    }

    @Test fun anArrivalMoreThanAMinuteOffRejectsTheCandidate() {
        provider.boardResult = { listOf(row("D", 0)) }
        provider.details["D"] = { real("D", arrivalShift = 61) }
        assertEquals(LegMatch.NotFound, match())
        provider.details["D"] = { real("D", arrivalShift = 60) }
        assertEquals(LegMatch.Matched(real("D", arrivalShift = 60)), match())
    }

    @Test fun rateLimitingPropagatesFromEitherRoute() {
        provider.details["W76844:2026-12-23"] = { throw ProviderError.RateLimited(30) }
        assertEquals(30L, (thrown() as ProviderError.RateLimited).retryAfterSeconds)
        provider.details["W76844:2026-12-23"] = { throw ProviderError.Http(429) }
        assertEquals(429, (thrown() as ProviderError.Http).code)
        provider.details.clear()
        provider.boardResult = { throw ProviderError.RateLimited(null) }
        assertTrue(thrown() is ProviderError.RateLimited)
    }

    @Test fun cancellationPropagates() {
        provider.details["W76844:2026-12-23"] = { throw CancellationException("x") }
        assertTrue(thrown() is CancellationException)
    }

    @Test fun aBoardFailureThatIsNotRateLimitingIsNotFoundNotAnError() {
        provider.boardResult = { throw ProviderError.Network("offline") }
        assertEquals(LegMatch.NotFound, match())
    }

    @Test fun anotherDayMakesNoRequests() {
        val tomorrow = leg.copy(departure = dep.plusSeconds(86_400), arrival = leg.arrival.plusSeconds(86_400), tripId = "20261224_07:25_gb-national-rail_W76844_1")
        assertEquals(LegMatch.NotToday, match(tomorrow))
        assertEquals(0, provider.totalCalls)
    }

    @Test fun aTrainThatHasAlreadyLeftIsNotFoundWithoutRequests() {
        nowInstant = dep.plusSeconds(61)
        assertEquals(LegMatch.NotFound, match())
        assertEquals(0, provider.totalCalls)
        nowInstant = dep.plusSeconds(60)
        match()
        assertTrue(provider.totalCalls > 0)
    }

    @Test fun todayIsDecidedInLondonNotUtc() {
        val summerDep = Instant.parse("2026-06-23T23:30:00Z")        // 00:30 BST on the 24th
        val l = leg.copy(departure = summerDep, arrival = summerDep.plusSeconds(1500), tripId = "x")
        nowInstant = Instant.parse("2026-06-23T23:00:00Z")
        assertNotEquals(LegMatch.NotToday, match(l))
        nowInstant = Instant.parse("2026-06-23T10:00:00Z")
        assertEquals(LegMatch.NotToday, match(l))
    }
}
```

`android/app/src/test/java/com/trainalarm/app/planning/LondonTimeTest.kt` (the same four rows as iOS, plus the picker rows added in T9):

```kotlin
package com.trainalarm.app.planning

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LondonTimeTest {
    @Test fun winterIsTheSameWallClock() = assertEquals(Instant.parse("2026-12-23T08:30:00Z"), LondonTime.instant(2026, 12, 23, 8, 30))
    @Test fun summerSubtractsTheBstHour() = assertEquals(Instant.parse("2026-07-01T07:30:00Z"), LondonTime.instant(2026, 7, 1, 8, 30))
    @Test fun theSpringForwardGapMovesForward() = assertEquals(Instant.parse("2027-03-28T01:30:00Z"), LondonTime.instant(2027, 3, 28, 1, 30))
    @Test fun theAutumnOverlapTakesTheFirstOccurrence() = assertEquals(Instant.parse("2026-10-25T00:30:00Z"), LondonTime.instant(2026, 10, 25, 1, 30))
    @Test fun sameDayUsesTheLondonCalendar() {
        assertTrue(LondonTime.sameDay(Instant.parse("2026-06-23T23:30:00Z"), Instant.parse("2026-06-24T10:00:00Z")))
        assertFalse(LondonTime.sameDay(Instant.parse("2026-06-23T22:30:00Z"), Instant.parse("2026-06-24T10:00:00Z")))
    }
}
```

- [ ] **Step 7: run, see fail** (`Unresolved reference: LegMatcher`), then implement.

`android/app/src/main/java/com/trainalarm/app/planning/LondonTime.kt`:

```kotlin
package com.trainalarm.app.planning

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** London wall-clock helpers shared by the matcher, the planner UI and the demo planner. */
object LondonTime {
    val zone: ZoneId = ZoneId.of("Europe/London")

    fun dayOf(instant: Instant): LocalDate = instant.atZone(zone).toLocalDate()
    fun sameDay(a: Instant, b: Instant) = dayOf(a) == dayOf(b)

    /** A London wall-clock time as an instant; `atZone` moves a gap time forward and takes the first of an overlap, as on iOS. */
    fun instant(year: Int, month: Int, day: Int, hour: Int, minute: Int): Instant =
        LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant()
}
```

`android/app/src/main/java/com/trainalarm/app/planning/LegMatcher.kt`:

```kotlin
package com.trainalarm.app.planning

import com.trainalarm.app.model.Service
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import com.trainalarm.app.provider.TrainDataProvider
import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlinx.coroutines.CancellationException

sealed class LegMatch {
    data class Matched(val service: Service) : LegMatch()
    data object NotToday : LegMatch()
    data object NotFound : LegMatch()
}

/** Finds the real RTT service for a planned train. Mirrors `LegMatcher.swift`; one instance per session. */
class LegMatcher(
    private val provider: TrainDataProvider,
    private val directory: StationDirectory,
    private val now: () -> Instant = { Instant.now() }
) {
    /** Set once the UID route has answered 404: the planner's ids are not RTT's, so stop spending a call on it. */
    var uidRouteDisabled: Boolean = false
        private set

    suspend fun match(leg: PlannedLeg.Train, maxCandidates: Int = CANDIDATE_CAP): LegMatch {
        val current = now()
        if (!LondonTime.sameDay(leg.departure, current)) return LegMatch.NotToday
        if (current.isAfter(leg.departure.plusSeconds(TOLERANCE_SECONDS))) return LegMatch.NotFound      // already left
        val from = directory.station(leg.from) ?: return LegMatch.NotFound
        val to = directory.station(leg.to) ?: return LegMatch.NotFound

        if (!uidRouteDisabled) {
            serviceId(leg.tripId)?.let { id -> verified(id, leg, isUidRoute = true)?.let { return LegMatch.Matched(it) } }
        }

        val timeFrom = maxOf(current, leg.departure.minusSeconds(LOOK_BACK_SECONDS))
        val rows = try {
            provider.departureBoard(from, timeFrom, to)
        } catch (e: Exception) {
            if (mustPropagate(e)) throw e
            return LegMatch.NotFound
        }
        val candidates = rows.mapNotNull { row ->
            val departure = row.journey.stops.firstOrNull { it.station.id == leg.from }?.scheduledDeparture ?: return@mapNotNull null
            val delta = abs(Duration.between(leg.departure, departure).seconds)
            if (delta <= TOLERANCE_SECONDS) row to delta else null
        }.sortedBy { it.second }.take(maxCandidates)
        for ((row, _) in candidates) verified(row.id, leg, isUidRoute = false)?.let { return LegMatch.Matched(it) }
        return LegMatch.NotFound
    }

    /** One `serviceDetails` call; the service only counts when it leaves `from` and reaches `to` on the plan's times. */
    private suspend fun verified(id: String, leg: PlannedLeg.Train, isUidRoute: Boolean): Service? {
        val service = try {
            provider.serviceDetails(id, LondonTime.dayOf(leg.departure))
        } catch (e: Exception) {
            if (mustPropagate(e)) throw e
            if (isUidRoute && e is ProviderError.Http && e.code == 404) uidRouteDisabled = true
            return null
        }
        val stops = service.journey.stops
        val fromIndex = stops.indexOfFirst { it.station.id == leg.from }
        val toIndex = stops.indexOfFirst { it.station.id == leg.to }
        if (fromIndex < 0 || toIndex <= fromIndex) return null
        val dep = stops[fromIndex].scheduledDeparture ?: return null
        val arr = stops[toIndex].scheduledArrival ?: return null
        return service.takeIf {
            abs(Duration.between(leg.departure, dep).seconds) <= TOLERANCE_SECONDS &&
                abs(Duration.between(leg.arrival, arr).seconds) <= TOLERANCE_SECONDS
        }
    }

    companion object {
        const val TOLERANCE_SECONDS = 60L
        const val LOOK_BACK_SECONDS = 120L
        const val CANDIDATE_CAP = 3

        /** `20261223_07:25_gb-national-rail_W76844_1` becomes `W76844:2026-12-23`. */
        fun serviceId(tripId: String): String? {
            val parts = tripId.split("_")
            if (parts.size < 4 || parts[0].length != 8 || !parts[0].all { it.isDigit() } || parts[3].isEmpty()) return null
            val d = parts[0]
            return "${parts[3]}:${d.substring(0, 4)}-${d.substring(4, 6)}-${d.substring(6, 8)}"
        }

        /** Rate limiting and cancellation must reach the caller; every other failure just means "not this route". */
        fun mustPropagate(e: Throwable): Boolean =
            e is CancellationException || e is ProviderError.RateLimited || (e is ProviderError.Http && e.code == 429)
    }
}
```

(`catch (e: Exception)` also catches `CancellationException`; `mustPropagate` rethrows it, which is why it is listed.)

- [ ] **Step 8: run, see pass.** Android command with `--tests "com.trainalarm.app.planning.LegMatcherTest" --tests "com.trainalarm.app.planning.LondonTimeTest"`. Expected `BUILD SUCCESSFUL`.

- [ ] **Step 9: commit** (run `git status --short` first, per Global Constraints)

```bash
git add ios/Sources/TrainAlarm/Planning/LegMatcher.swift ios/Sources/TrainAlarm/Planning/LondonTime.swift ios/Tests/TrainAlarmTests/Planning/PlanFakes.swift ios/Tests/TrainAlarmTests/Planning/LegMatcherTests.swift ios/Tests/TrainAlarmTests/Planning/LondonTimeTests.swift \
  android/app/src/main/java/com/trainalarm/app/planning/LegMatcher.kt android/app/src/main/java/com/trainalarm/app/planning/LondonTime.kt android/app/src/test/java/com/trainalarm/app/planning/PlanFakes.kt android/app/src/test/java/com/trainalarm/app/planning/LegMatcherTest.kt android/app/src/test/java/com/trainalarm/app/planning/LondonTimeTest.kt
git commit -m "Feature: Match a planned train to its live RTT service on both platforms" -m "UID route first, then a destination-filtered board verified through service details, both ends within 60 seconds, at most five calls; rate limits and cancellation propagate; London time resolution agrees across clock changes." -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## 9. Task T6: `PlanText` and the `SessionModel` plan flow

**Proves:** A6. All planner wording lives in one tested place per platform with identical strings (T6a), and the whole plan flow works against fakes (T6b): search, paging, stale responses, empty and failed results, tracking a leg, the Track cooldown, the two-leg journey with one history entry, the next-train offer that survives `returnHome`, saving, `I'm off`, resume after a kill, Again, and the live-board fallback. The plan query is held separately from the live-board `from`/`to`, so today's board flow is untouched, and the Plan screen never calls `selectFrom`/`selectTo`, so the existing automatic board load (`HomeView.swift:32`, `HomeScreen.kt:52`) is not triggered by planning.

**Files**
- Create `ios/Sources/TrainAlarm/Planning/PlanText.swift`, `ios/Sources/TrainAlarm/App/PlanSession.swift`; modify `ios/Sources/TrainAlarm/App/SessionModel.swift`
- Create `ios/Tests/TrainAlarmTests/Planning/PlanTextTests.swift`, `ios/Tests/TrainAlarmTests/App/SessionModelPlanTests.swift`
- Create `android/app/src/main/java/com/trainalarm/app/planning/PlanText.kt`, `android/app/src/main/java/com/trainalarm/app/PlanSession.kt`; modify `android/app/src/main/java/com/trainalarm/app/SessionModel.kt`
- Create `android/app/src/test/java/com/trainalarm/app/planning/PlanTextTest.kt`, `android/app/src/test/java/com/trainalarm/app/SessionModelPlanTest.kt`

### T6a: `PlanText`

Wording (both platforms, character for character; the tests pin them):

| Function | Output |
|---|---|
| `changesLabel(0)` / `(1)` / `(2)` | `Direct` / `1 change` / `2 changes` |
| `durationLabel(25)` / `(60)` / `(231)` / `(0)` | `25 min` / `1 h` / `3 h 51 min` / `0 min` |
| `operatorsLabel` of `["GWR","Elizabeth line"]`, `["GWR","GWR","LNER"]`, `[]` | `GWR, Elizabeth line` / `GWR, LNER` / empty |
| `changeRowLabel` same station / tube / walk | `5 min to change at Paddington` / `33 min change: Underground to King's Cross` / `10 min change: walk to B` |
| `trackButtonLabel(from:to:)` | `Track Reading to Paddington` |
| `whenLabel` now / depart / arrive (London time, `EEE d MMM HH:mm`, US month names like `TimeText.dateLabel`) | `Leave now` / `Leave Wed 1 Jul 08:00` / `Arrive by Wed 23 Dec 08:00` |
| `emptyMessage(horizonExceeded:)` | `No trains found for this search. Try another time or station.` / `Timetables usually reach about five months ahead. Try an earlier date.` |
| `legNotToday` | `Only trains running today can be tracked.` |
| `legNotFound` | `Could not find this train in live data. Try the live departures.` |
| `legRateLimited` | `Too many requests. Try again in a minute.` |
| `nextTrain(to:at:platform:)` | `Next train to Paddington at 08:34, platform 3` (no platform: `Next train to Paddington at 08:34`) |
| `liveInstead` | `Show live departures instead` |
| `journeySummary` | `Departs 08:02, arrives 08:27, 25 minutes, direct, GWR` |

The month names deliberately follow the existing `TimeText.dateLabel` approach (iOS `Locale(identifier: "en_US_POSIX")`, Android `Locale.US`), not `en_GB`/`Locale.UK`, so both platforms print `Jul` and `Sep` identically.

- [ ] **Step 1 (iOS): failing tests.** `ios/Tests/TrainAlarmTests/Planning/PlanTextTests.swift`:

```swift
import XCTest
@testable import TrainAlarm

final class PlanTextTests: XCTestCase {
    func testLabels() {
        XCTAssertEqual([0, 1, 2].map(PlanText.changesLabel), ["Direct", "1 change", "2 changes"])
        XCTAssertEqual([25, 60, 231, 0].map(PlanText.durationLabel), ["25 min", "1 h", "3 h 51 min", "0 min"])
        XCTAssertEqual(PlanText.operatorsLabel([]), "")
        XCTAssertEqual(PlanText.operatorsLabel(["GWR", "Elizabeth line"]), "GWR, Elizabeth line")
        XCTAssertEqual(PlanText.operatorsLabel(["GWR", "GWR", "LNER"]), "GWR, LNER")          // repeats are shown once
        XCTAssertEqual(PlanText.trackButtonLabel(from: "Reading", to: "Paddington"), "Track Reading to Paddington")
    }
    func testChangeRows() {
        XCTAssertEqual(PlanText.changeRowLabel(ChangeLeg(from: "PAD", to: "PAD", minutes: 5, kind: .sameStation), fromName: "Paddington", toName: "Paddington"), "5 min to change at Paddington")
        XCTAssertEqual(PlanText.changeRowLabel(ChangeLeg(from: "PAD", to: "KGX", minutes: 33, kind: .tube), fromName: "Paddington", toName: "King's Cross"), "33 min change: Underground to King's Cross")
        XCTAssertEqual(PlanText.changeRowLabel(ChangeLeg(from: "A", to: "B", minutes: 10, kind: .walk), fromName: "A", toName: "B"), "10 min change: walk to B")
    }
    func testWhenLabelsAreInLondonTimeWithUsMonthNames() {
        XCTAssertEqual(PlanText.whenLabel(.now), "Leave now")
        XCTAssertEqual(PlanText.whenLabel(.departAt(PlanFixtures.date("2026-07-01T07:00:00Z"))), "Leave Wed 1 Jul 08:00")       // 08:00 BST
        XCTAssertEqual(PlanText.whenLabel(.arriveBy(PlanFixtures.date("2026-12-23T08:00:00Z"))), "Arrive by Wed 23 Dec 08:00")
        XCTAssertEqual(PlanText.whenLabel(.departAt(PlanFixtures.date("2026-09-02T07:00:00Z"))), "Leave Wed 2 Sep 08:00")        // not "Sept"
    }
    func testMessages() {
        XCTAssertEqual(PlanText.emptyMessage(horizonExceeded: false), "No trains found for this search. Try another time or station.")
        XCTAssertEqual(PlanText.emptyMessage(horizonExceeded: true), "Timetables usually reach about five months ahead. Try an earlier date.")
        XCTAssertEqual(PlanText.legNotToday, "Only trains running today can be tracked.")
        XCTAssertEqual(PlanText.legNotFound, "Could not find this train in live data. Try the live departures.")
        XCTAssertEqual(PlanText.legRateLimited, "Too many requests. Try again in a minute.")
        XCTAssertEqual(PlanText.liveInstead, "Show live departures instead")
        let dep = PlanFixtures.date("2026-12-23T08:34:00Z")
        XCTAssertEqual(PlanText.nextTrain(to: "Paddington", at: dep, platform: "3"), "Next train to Paddington at 08:34, platform 3")
        XCTAssertEqual(PlanText.nextTrain(to: "Paddington", at: dep, platform: nil), "Next train to Paddington at 08:34")
    }
    func testHorizonIsDetectedFromTheQueryDate() {
        let now = PlanFixtures.date("2026-12-21T12:00:00Z")
        XCTAssertFalse(PlanText.exceedsHorizon(.departAt(now.addingTimeInterval(139 * 86_400)), now: now))
        XCTAssertTrue(PlanText.exceedsHorizon(.departAt(now.addingTimeInterval(141 * 86_400)), now: now))
        XCTAssertFalse(PlanText.exceedsHorizon(.now, now: now))
    }
    func testJourneySummaryIsSpokenInLondonTime() {
        let dep = PlanFixtures.date("2026-07-01T07:02:00Z")      // 08:02 BST
        XCTAssertEqual(PlanText.journeySummary(PlanFixtures.direct("RDG", "PAD", dep: dep, minutes: 25, id: "x")), "Departs 08:02, arrives 08:27, 25 minutes, direct, GWR")
        XCTAssertEqual(PlanText.journeySummary(PlanFixtures.withChange(dep: dep, id: "y")), "Departs 08:02, arrives 09:55, 113 minutes, 1 change, GWR, Elizabeth line")
    }
}
```

- [ ] **Step 2: run, see fail** (`cannot find 'PlanText' in scope`). iOS command with `-only-testing:TrainAlarmTests/PlanTextTests`.

- [ ] **Step 3: implement.** `ios/Sources/TrainAlarm/Planning/PlanText.swift`:

```swift
import Foundation

/// Every planner string, in one place. Android: `PlanText.kt`, character for character.
enum PlanText {
    static func changesLabel(_ n: Int) -> String { n == 0 ? "Direct" : n == 1 ? "1 change" : "\(n) changes" }

    static func durationLabel(_ minutes: Int) -> String {
        let h = minutes / 60, m = minutes % 60
        if h == 0 { return "\(m) min" }
        return m == 0 ? "\(h) h" : "\(h) h \(m) min"
    }

    /// Distinct operators in order of first appearance.
    static func operatorsLabel(_ names: [String]) -> String {
        var seen: [String] = []
        for n in names where !n.isEmpty && !seen.contains(n) { seen.append(n) }
        return seen.joined(separator: ", ")
    }

    static func changeRowLabel(_ leg: ChangeLeg, fromName: String, toName: String) -> String {
        switch leg.kind {
        case .sameStation: return "\(leg.minutes) min to change at \(fromName)"
        case .tube: return "\(leg.minutes) min change: Underground to \(toName)"
        case .walk: return "\(leg.minutes) min change: walk to \(toName)"
        }
    }

    static func trackButtonLabel(from: String, to: String) -> String { "Track \(from) to \(to)" }

    static func whenLabel(_ when: PlanWhen) -> String {
        switch when {
        case .now: return "Leave now"
        case .departAt(let d): return "Leave \(format(d, "EEE d MMM HH:mm"))"
        case .arriveBy(let d): return "Arrive by \(format(d, "EEE d MMM HH:mm"))"
        }
    }

    /// `HH:mm` in London time.
    static func clock(_ date: Date) -> String { format(date, "HH:mm") }

    /// US month names like `TimeText.dateLabel`, so both platforms print `Jul` and `Sep`.
    private static func format(_ date: Date, _ pattern: String) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = LondonTime.zone
        f.dateFormat = pattern
        return f.string(from: date)
    }

    static func exceedsHorizon(_ when: PlanWhen, now: Date) -> Bool {
        switch when {
        case .now: return false
        case .departAt(let d), .arriveBy(let d): return d.timeIntervalSince(now) > Double(PlanConfig.maxDaysAhead) * 86_400
        }
    }

    static func emptyMessage(horizonExceeded: Bool) -> String {
        horizonExceeded ? "Timetables usually reach about five months ahead. Try an earlier date."
                        : "No trains found for this search. Try another time or station."
    }

    static func nextTrain(to name: String, at departure: Date, platform: String?) -> String {
        "Next train to \(name) at \(clock(departure))" + (platform.map { ", platform \($0)" } ?? "")
    }

    static func journeySummary(_ journey: PlannedJourney) -> String {
        let minutes = Int((journey.arrival.timeIntervalSince(journey.departure) / 60).rounded())
        let operators = operatorsLabel(journey.trainLegs.map(\.operatorName))
        return "Departs \(clock(journey.departure)), arrives \(clock(journey.arrival)), \(minutes) minutes, \(changesLabel(journey.changes).lowercased())"
            + (operators.isEmpty ? "" : ", \(operators)")
    }

    static let legNotToday = "Only trains running today can be tracked."
    static let legNotFound = "Could not find this train in live data. Try the live departures."
    static let legRateLimited = "Too many requests. Try again in a minute."
    static let liveInstead = "Show live departures instead"
}
```

- [ ] **Step 4: run, see pass.** Same command. Expected `** TEST SUCCEEDED **`.

- [ ] **Step 5 (Android): failing tests** `android/app/src/test/java/com/trainalarm/app/planning/PlanTextTest.kt` (same expectations):

```kotlin
package com.trainalarm.app.planning

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanTextTest {
    private fun at(iso: String) = Instant.parse(iso)

    @Test fun labels() {
        assertEquals(listOf("Direct", "1 change", "2 changes"), listOf(0, 1, 2).map(PlanText::changesLabel))
        assertEquals(listOf("25 min", "1 h", "3 h 51 min", "0 min"), listOf(25, 60, 231, 0).map(PlanText::durationLabel))
        assertEquals("", PlanText.operatorsLabel(emptyList()))
        assertEquals("GWR, Elizabeth line", PlanText.operatorsLabel(listOf("GWR", "Elizabeth line")))
        assertEquals("GWR, LNER", PlanText.operatorsLabel(listOf("GWR", "GWR", "LNER")))
        assertEquals("Track Reading to Paddington", PlanText.trackButtonLabel("Reading", "Paddington"))
    }

    @Test fun changeRows() {
        assertEquals("5 min to change at Paddington", PlanText.changeRowLabel(PlannedLeg.Change("PAD", "PAD", 5, ChangeKind.SAME_STATION), "Paddington", "Paddington"))
        assertEquals("33 min change: Underground to King's Cross", PlanText.changeRowLabel(PlannedLeg.Change("PAD", "KGX", 33, ChangeKind.TUBE), "Paddington", "King's Cross"))
        assertEquals("10 min change: walk to B", PlanText.changeRowLabel(PlannedLeg.Change("A", "B", 10, ChangeKind.WALK), "A", "B"))
    }

    @Test fun whenLabelsAreInLondonTimeWithUsMonthNames() {
        assertEquals("Leave now", PlanText.whenLabel(PlanWhen.Now))
        assertEquals("Leave Wed 1 Jul 08:00", PlanText.whenLabel(PlanWhen.DepartAt(at("2026-07-01T07:00:00Z"))))
        assertEquals("Arrive by Wed 23 Dec 08:00", PlanText.whenLabel(PlanWhen.ArriveBy(at("2026-12-23T08:00:00Z"))))
        assertEquals("Leave Wed 2 Sep 08:00", PlanText.whenLabel(PlanWhen.DepartAt(at("2026-09-02T07:00:00Z"))))
    }

    @Test fun messages() {
        assertEquals("No trains found for this search. Try another time or station.", PlanText.emptyMessage(false))
        assertEquals("Timetables usually reach about five months ahead. Try an earlier date.", PlanText.emptyMessage(true))
        assertEquals("Only trains running today can be tracked.", PlanText.LEG_NOT_TODAY)
        assertEquals("Could not find this train in live data. Try the live departures.", PlanText.LEG_NOT_FOUND)
        assertEquals("Too many requests. Try again in a minute.", PlanText.LEG_RATE_LIMITED)
        assertEquals("Show live departures instead", PlanText.LIVE_INSTEAD)
        val dep = at("2026-12-23T08:34:00Z")
        assertEquals("Next train to Paddington at 08:34, platform 3", PlanText.nextTrain("Paddington", dep, "3"))
        assertEquals("Next train to Paddington at 08:34", PlanText.nextTrain("Paddington", dep, null))
    }

    @Test fun horizonIsDetectedFromTheQueryDate() {
        val now = at("2026-12-21T12:00:00Z")
        assertFalse(PlanText.exceedsHorizon(PlanWhen.DepartAt(now.plusSeconds(139 * 86_400L)), now))
        assertTrue(PlanText.exceedsHorizon(PlanWhen.DepartAt(now.plusSeconds(141 * 86_400L)), now))
        assertFalse(PlanText.exceedsHorizon(PlanWhen.Now, now))
    }

    @Test fun journeySummaryIsSpokenInLondonTime() {
        val dep = at("2026-07-01T07:02:00Z")
        assertEquals("Departs 08:02, arrives 08:27, 25 minutes, direct, GWR", PlanText.journeySummary(PlanFixtures.direct(dep = dep, minutes = 25, id = "x")))
        assertEquals("Departs 08:02, arrives 09:55, 113 minutes, 1 change, GWR, Elizabeth line", PlanText.journeySummary(PlanFixtures.withChange(dep = dep, id = "y")))
    }
}
```

- [ ] **Step 6: run, see fail**, then implement `android/app/src/main/java/com/trainalarm/app/planning/PlanText.kt`:

```kotlin
package com.trainalarm.app.planning

import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Every planner string, in one place. iOS: `PlanText.swift`, character for character. */
object PlanText {
    fun changesLabel(n: Int) = if (n == 0) "Direct" else if (n == 1) "1 change" else "$n changes"

    fun durationLabel(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return if (h == 0) "$m min" else if (m == 0) "$h h" else "$h h $m min"
    }

    /** Distinct operators in order of first appearance. */
    fun operatorsLabel(names: List<String>) = names.filter { it.isNotEmpty() }.distinct().joinToString(", ")

    fun changeRowLabel(leg: PlannedLeg.Change, fromName: String, toName: String) = when (leg.kind) {
        ChangeKind.SAME_STATION -> "${leg.minutes} min to change at $fromName"
        ChangeKind.TUBE -> "${leg.minutes} min change: Underground to $toName"
        ChangeKind.WALK -> "${leg.minutes} min change: walk to $toName"
    }

    fun trackButtonLabel(from: String, to: String) = "Track $from to $to"

    fun whenLabel(timing: PlanWhen) = when (timing) {
        PlanWhen.Now -> "Leave now"
        is PlanWhen.DepartAt -> "Leave ${format(timing.at, "EEE d MMM HH:mm")}"
        is PlanWhen.ArriveBy -> "Arrive by ${format(timing.at, "EEE d MMM HH:mm")}"
    }

    /** `HH:mm` in London time. */
    fun clock(at: Instant) = format(at, "HH:mm")

    /** `Locale.US` like `TimeText.dateLabel`, so both platforms print `Jul` and `Sep`. */
    private fun format(at: Instant, pattern: String) = DateTimeFormatter.ofPattern(pattern, Locale.US).withZone(LondonTime.zone).format(at)

    fun exceedsHorizon(timing: PlanWhen, now: Instant): Boolean = when (timing) {
        PlanWhen.Now -> false
        is PlanWhen.DepartAt -> timing.at.epochSecond - now.epochSecond > PlanConfig.MAX_DAYS_AHEAD * 86_400L
        is PlanWhen.ArriveBy -> timing.at.epochSecond - now.epochSecond > PlanConfig.MAX_DAYS_AHEAD * 86_400L
    }

    fun emptyMessage(horizonExceeded: Boolean) =
        if (horizonExceeded) "Timetables usually reach about five months ahead. Try an earlier date."
        else "No trains found for this search. Try another time or station."

    fun nextTrain(name: String, departure: Instant, platform: String?) =
        "Next train to $name at ${clock(departure)}" + (platform?.let { ", platform $it" } ?: "")

    fun journeySummary(journey: PlannedJourney): String {
        val minutes = Math.round((journey.arrival.epochSecond - journey.departure.epochSecond) / 60.0).toInt()
        val operators = operatorsLabel(journey.trainLegs.map { it.operatorName })
        return "Departs ${clock(journey.departure)}, arrives ${clock(journey.arrival)}, $minutes minutes, ${changesLabel(journey.changes).lowercase(Locale.ROOT)}" +
            (if (operators.isEmpty()) "" else ", $operators")
    }

    const val LEG_NOT_TODAY = "Only trains running today can be tracked."
    const val LEG_NOT_FOUND = "Could not find this train in live data. Try the live departures."
    const val LEG_RATE_LIMITED = "Too many requests. Try again in a minute."
    const val LIVE_INSTEAD = "Show live departures instead"
}
```

(Kotlin names assumed from T2: `PlanConfig.MAX_DAYS_AHEAD`, `PlannedJourney.trainLegs/changes/departure/arrival`, `ChangeKind.SAME_STATION/TUBE/WALK`, `PlanWhen.DepartAt(at)`. Before writing, grep `planning/PlanModels.kt` for each and match the real names.)

- [ ] **Step 7: run, see pass**: `--tests "com.trainalarm.app.planning.PlanTextTest"`. Then commit T6a:

```bash
git status --short
git add ios/Sources/TrainAlarm/Planning/PlanText.swift ios/Tests/TrainAlarmTests/Planning/PlanTextTests.swift android/app/src/main/java/com/trainalarm/app/planning/PlanText.kt android/app/src/test/java/com/trainalarm/app/planning/PlanTextTest.kt
git commit -m "Feature: Add the planner wording in one tested place on both platforms" -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

### T6b: the plan flow

#### State and API (identical names on both platforms)

```
PlanState: idle | loading | loaded(journeys, earlier: PageToken?, later: PageToken?) | empty | failed(String) | rateLimited
PlanOffer: { journey, legIndex, from, to, departure, platform: String? }
SessionModel gains:
  planFrom, planTo: Station?     planWhen: PlanWhen (default now)     hasPlanner
  planState, isPagingPlans       selectedJourney: PlannedJourney?
  isMatching, matchMessage       matchBlockedUntil: Date?             followed / followedLegIndex
  saved, recents, history, recentStations      nextOffer: PlanOffer?
  setPlanFrom/To/When, swapPlanStations, canSearchPlans, leavePlanScreen
  searchPlans(), loadMorePlans(earlier:), selectJourney(_:), showLiveDepartures(), again(_ entry:)
  trackLeg(_ journey, legIndex:), canTrackLeg(now:), trackNextOffer(), dismissOffer()
  save(_:), unsave(id:), reloadPlanStores()
```

Rules the tests pin down:
- `canSearchPlans` needs a planner, both stations set, different, and both with coordinates (`hasCoordinate`). `searchPlans` ignores a second call while loading. `planGeneration` bumps on every query change, new search, **and screen exit** (`leavePlanScreen()`, called from the Plan screen's disappear hook); a response from an older generation is dropped. A search is recorded in recents when it returns a page (an empty page counts).
- A planner error that is not a 429 gives `.failed(message)`; a 429 gives `.rateLimited`. The UI offers `showLiveDepartures()`, which copies the plan pair into the live-board pair and loads the board. With no planner at all the Plan tab is today's `HomeView`/`HomeScreen` unchanged.
- `trackLeg` runs only when `phase == .selecting` (not while confirming), not while matching, not while cooling down. It runs the `LegMatcher`; on `.matched(service)` it saves the user's live pair once (`preTrackPair`), sets `from`/`to` to the leg's stations, builds the same `ConfirmState` `choose` builds from the matched service (no second fetch), sets `followed`/`followedLegIndex`, clears `nextOffer`, and moves to `.confirming`. `.notToday` sets `matchMessage` and costs nothing. `.notFound` or a rate limit sets `matchMessage` and starts a cooldown: 20 s, or the `Retry-After` value when larger; `canTrackLeg(now:)` is false until then (the UI disables Track). A failed match never touches `nextOffer`.
- Plan linkage (spec section 3): `alarmScheduled(_:)` is where the `ActiveJourneyRecord` is saved, so that is where `planRef` is added. `start()` saves `PlanProgress(journey, nextLegIndex: journey.nextTrainLegIndex(after: legIndex))` right after `beginTracking`.
- The next-train offer: after a followed leg arrives and a later train leg exists, `nextOffer` is built from the stored progress. **`returnHome()` keeps it.** It is cleared only by `imOff`, `dismissOffer`, a successful `trackLeg`, or expiry (an hour after the next train's departure, which is when the progress store stops returning it). It is rebuilt from `planning.progress` whenever the stores reload (init, `reloadPlanStores`, `backToSelecting`) while the phase is `.selecting` or `.ended(.arrived)` and there is no active record. `trackNextOffer()` works from `.selecting` or `.ended` (it calls `returnHome()` first when ended). The platform is filled best-effort after arrival: UID route plus at most one board candidate, never while cooling down, and a rate limit during it starts the cooldown.
- History: a followed plan writes one `HistoryEntry` when its last train leg arrives (changes = `journey.changes`); a plain journey writes one on arrival with 0 changes; `I'm off` and abandoned plans write nothing.
- `again(_ entry:)` sets the plan pair from the entry's CRS codes and `planWhen = .now`, and invalidates results. `recentStations` is the stations of `recents` in order, without repeats (cap 6), for the blank-search list.
- `returnHome()` clears `followed`, `selectedJourney` and `matchMessage` and restores the pre-track live pair; it does not touch `nextOffer`.

#### Anchors (real files, read before editing)

iOS `ios/Sources/TrainAlarm/App/SessionModel.swift`: `init` at line 57; `search` 75; `selectFrom/To` 82-83; `isEditable` 85 (private); `resetBoard` 87; `loadBoard` 98; `choose` 125; `backToSelecting` 144; `start()` 176; `beginTracking` 205; `resumeIfNeeded` 242; `imOff` 274; `end` 286; `returnHome` 293; the arrival branch of `handle` is `case .arrived:` at about line 352 (it calls `end(.arrived)`); `alarmScheduled(_:)` 380-389 (saves the record); `describe` 515 (private static). Android `android/app/src/main/java/com/trainalarm/app/SessionModel.kt`: `loadBoard` 138; `choose` 168; `backToSelecting` 188; `start`/`begin` 223/232; `beginTracking` 260; `resumeIfNeeded` 327; `imOff` 369; `end` 396; `returnHome` 404; `handle` 476 with `is TrackerEvent.Arrived ->` at about 505; `alarmScheduled` 530; companion `describe(error: ProviderError)` at about 643 (private); `BOARD_COOLDOWN_SECONDS` in the companion at 624.

#### T6-iOS

- [ ] **Step 8: failing tests.** `ios/Tests/TrainAlarmTests/App/SessionModelPlanTests.swift`. Real helpers (read from the repo): `FakeClock(start:)`, `FakeAlarmScheduler`, `FakeLocationSource` from `Tracking/TrackingFakes.swift`; `SessionModelTests.FakePermissions` (nested in the test class, not private: required `.alarm`, optional `.location`, both granted); `ServiceBuilder.time("08:00:00")` (2026-09-13 UTC); `SettingsStore(defaults:)`; `InMemoryActiveJourneyStore`. `ServiceBuilder.happyPath()` is **not** used for the legs: its first stop has no scheduled times. The legs are built explicitly with the happy path's later times (WOK arrival 08:23:00, BSK arrival 08:47:00) and trip ids dated 20260913, which is "today" for the clock at 07:30 UTC. The confirm sheet needs a lead time (the default is nil), so tests call `model.setLead(10)` before `start()`.

```swift
import XCTest
@testable import TrainAlarm

@MainActor
final class SessionModelPlanTests: XCTestCase {
    private var directory: StationDirectory!
    private let provider = PlanProvider()
    private let planner = FakePlanner()
    private var recents: InMemoryRecentSearchStore!
    private var saved: InMemorySavedJourneyStore!
    private var history: InMemoryJourneyHistoryStore!
    private var progress: InMemoryPlanProgressStore!
    private var active: InMemoryActiveJourneyStore!
    private var clock: FakeClock!
    private var suite = ""
    private var model: SessionModel!
    private var journey: PlannedJourney!
    private var legA: TrainLeg!
    private var legB: TrainLeg!

    override func setUpWithError() throws {
        directory = try StationDirectory.load()
        suite = "plan-session-\(UUID().uuidString)"
        legA = TrainLeg(from: "WAT", to: "WOK", departure: ServiceBuilder.time("08:00:00"), arrival: ServiceBuilder.time("08:23:00"),
                        operatorName: "SWR", headsign: "Woking", tripId: "20260913_08:00_gb-national-rail_AAA_1")
        legB = TrainLeg(from: "WOK", to: "BSK", departure: ServiceBuilder.time("08:30:00"), arrival: ServiceBuilder.time("08:47:00"),
                        operatorName: "SWR", headsign: "Basingstoke", tripId: "20260913_08:30_gb-national-rail_BBB_1")
        journey = PlanFixtures.journey(.train(legA), PlanFixtures.change("WOK", 7), .train(legB))
        clock = FakeClock(start: ServiceBuilder.time("07:30:00"))
        recents = InMemoryRecentSearchStore()
        saved = InMemorySavedJourneyStore(now: { self.clock.now() })
        history = InMemoryJourneyHistoryStore()
        progress = InMemoryPlanProgressStore(now: { self.clock.now() })
        active = InMemoryActiveJourneyStore()
        planner.handler = { q, _ in PlanPage(journeys: [self.journey], earlierToken: nil, laterToken: PageToken(cursor: "L", query: q), skipped: 0) }
        provider.details["AAA:2026-09-13"] = .success(PlanServices.service(for: legA, id: "AAA:2026-09-13", directory: directory))
        provider.details["BBB:2026-09-13"] = .success(PlanServices.service(for: legB, id: "BBB:2026-09-13", directory: directory))
        model = makeModel()
    }
    override func tearDown() { UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite) }

    private func makeModel(withPlanner: Bool = true) -> SessionModel {
        SessionModel(provider: provider, scheduler: FakeAlarmScheduler(), directory: directory, location: FakeLocationSource(), clock: clock,
                     permissions: SessionModelTests.FakePermissions(), settings: SettingsStore(defaults: UserDefaults(suiteName: suite)!),
                     activeJourneys: active,
                     planning: PlanningDependencies(planner: withPlanner ? planner : nil, saved: saved, recents: recents, history: history, progress: progress))
    }
    private func pick() { model.setPlanFrom(directory.station(crs: "WAT")); model.setPlanTo(directory.station(crs: "BSK")) }
    private func arrive(_ m: SessionModel? = nil) async { await (m ?? model).handle(.arrived(at: clock.now())) }
    private func startLeg(_ index: Int) async {
        await model.trackLeg(journey, legIndex: index)
        model.setLead(10)
        await model.start()
    }
    private func waitUntil(_ condition: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async {
        for _ in 0..<2000 {
            if condition() { return }
            try? await Task.sleep(nanoseconds: 1_000_000)
        }
        XCTFail("timed out", file: file, line: line)
    }

    func testSearchRecordsRecentsAndShowsTheJourneys() async {
        pick(); await model.searchPlans()
        guard case .loaded(let journeys, _, let later) = model.planState else { return XCTFail("\(model.planState)") }
        XCTAssertEqual(journeys, [journey]); XCTAssertNotNil(later)
        XCTAssertEqual(recents.load(), [StationPair(from: "WAT", to: "BSK")])
        XCTAssertEqual(planner.calls.first?.0.when, .now)
    }

    func testFromEqualToOrAStationWithoutCoordinatesCannotSearch() async {
        model.setPlanFrom(directory.station(crs: "WAT")); model.setPlanTo(directory.station(crs: "WAT"))
        XCTAssertFalse(model.canSearchPlans)
        model.setPlanTo(Station(id: "XXX", name: "Nowhere", latitude: 0, longitude: 0))
        XCTAssertFalse(model.canSearchPlans)
        await model.searchPlans()
        XCTAssertTrue(planner.calls.isEmpty)
    }

    func testAStaleSearchResponseIsDropped() async {
        let gate = AsyncGate()
        planner.handler = { _, _ in await gate.wait(); return PlanPage(journeys: [self.journey], earlierToken: nil, laterToken: nil, skipped: 0) }
        pick()
        let first = Task { await model.searchPlans() }
        await waitUntil { self.model.planState == .loading }
        model.setPlanTo(directory.station(crs: "WOK"))          // changing the query invalidates the in-flight search
        XCTAssertEqual(model.planState, .idle)
        await gate.open(); await first.value
        XCTAssertEqual(model.planState, .idle)
    }

    func testAStalePagingResponseIsDropped() async {
        pick(); await model.searchPlans()
        let gate = AsyncGate()
        planner.handler = { _, _ in await gate.wait(); return PlanPage(journeys: [PlanFixtures.direct()], earlierToken: nil, laterToken: nil, skipped: 0) }
        let paging = Task { await model.loadMorePlans(earlier: false) }
        await waitUntil { self.model.isPagingPlans }
        model.setPlanFrom(directory.station(crs: "RDG"))
        await gate.open(); await paging.value
        XCTAssertEqual(model.planState, .idle)
        XCTAssertFalse(model.isPagingPlans)
    }

    func testLeavingThePlanScreenDropsALateResponse() async {
        let gate = AsyncGate()
        planner.handler = { _, _ in await gate.wait(); return PlanPage(journeys: [self.journey], earlierToken: nil, laterToken: nil, skipped: 0) }
        pick()
        let search = Task { await model.searchPlans() }
        await waitUntil { self.model.planState == .loading }
        model.leavePlanScreen()
        XCTAssertEqual(model.planState, .idle)
        await gate.open(); await search.value
        XCTAssertEqual(model.planState, .idle)
        XCTAssertTrue(recents.load().isEmpty)                    // a dropped search is not recorded
    }

    func testPagingAppendsLaterJourneysWithoutDuplicates() async {
        pick(); await model.searchPlans()
        let next = PlanFixtures.direct("WAT", "BSK", dep: legA.departure.addingTimeInterval(1800), id: "N1")
        planner.handler = { _, _ in PlanPage(journeys: [self.journey, next], earlierToken: nil, laterToken: nil, skipped: 0) }
        await model.loadMorePlans(earlier: false)
        guard case .loaded(let journeys, _, let later) = model.planState else { return XCTFail() }
        XCTAssertEqual(journeys, [journey, next]); XCTAssertNil(later)
        XCTAssertEqual(planner.calls.last?.1?.cursor, "L")
    }

    func testEmptyResultAndFailuresAreStates() async {
        pick()
        planner.handler = { _, _ in PlanPage(journeys: [], earlierToken: nil, laterToken: nil, skipped: 0) }
        await model.searchPlans(); XCTAssertEqual(model.planState, .empty)
        planner.handler = { _, _ in throw ProviderError.network("offline") }
        await model.searchPlans()
        if case .failed(let message) = model.planState { XCTAssertFalse(message.isEmpty) } else { XCTFail("\(model.planState)") }
        planner.handler = { _, _ in throw ProviderError.rateLimited(retryAfter: 5) }
        await model.searchPlans(); XCTAssertEqual(model.planState, .rateLimited)
        planner.handler = { _, _ in throw ProviderError.http(429) }
        await model.searchPlans(); XCTAssertEqual(model.planState, .rateLimited)
    }

    func testAPlannerFailureCanFallBackToTheLiveBoard() async {
        pick()
        planner.handler = { _, _ in throw ProviderError.http(500) }
        await model.searchPlans()
        provider.boardResult = .success([ServiceBuilder.happyPath()])
        await model.showLiveDepartures()
        XCTAssertEqual(model.from?.id, "WAT"); XCTAssertEqual(model.to?.id, "BSK")
        if case .loaded = model.board {} else { XCTFail("\(model.board)") }
    }

    func testTrackLegMatchesAndMovesToConfirmingWithoutASecondFetch() async {
        pick(); await model.searchPlans()
        await model.trackLeg(journey, legIndex: 0)
        XCTAssertEqual(model.phase, .confirming)
        XCTAssertEqual(model.confirm?.service.id, "AAA:2026-09-13")
        XCTAssertEqual(model.from?.id, "WAT"); XCTAssertEqual(model.to?.id, "WOK")
        XCTAssertEqual(provider.detailCalls, ["AAA:2026-09-13"])
        XCTAssertEqual(model.followedLegIndex, 0)
    }

    func testTrackLegIsIgnoredWhileConfirming() async {
        await model.trackLeg(journey, legIndex: 0)
        XCTAssertEqual(model.phase, .confirming)
        await model.trackLeg(journey, legIndex: 2)
        XCTAssertEqual(model.followedLegIndex, 0)
        XCTAssertEqual(provider.detailCalls, ["AAA:2026-09-13"])
    }

    func testTrackLegFailuresKeepThePlanScreenAndSayWhy() async {
        provider.details = [:]; provider.boardResult = .success([])
        await model.trackLeg(journey, legIndex: 0)
        XCTAssertEqual(model.phase, .selecting); XCTAssertEqual(model.matchMessage, PlanText.legNotFound)
        clock.tick(advancing: 21)
        provider.boardResult = .failure(ProviderError.rateLimited(retryAfter: 9))      // the first miss disabled the UID route, so the board answers now
        await model.trackLeg(journey, legIndex: 0)
        XCTAssertEqual(model.matchMessage, PlanText.legRateLimited)
        clock.tick(advancing: 21)
        let tomorrow = PlanFixtures.journey(.train(TrainLeg(from: "WAT", to: "WOK", departure: legA.departure.addingTimeInterval(86_400), arrival: legA.arrival.addingTimeInterval(86_400),
                                                           operatorName: "SWR", headsign: "", tripId: "20260914_08:00_gb-national-rail_ZZZ_1")))
        await model.trackLeg(tomorrow, legIndex: 0)
        XCTAssertEqual(model.matchMessage, PlanText.legNotToday)
        XCTAssertNil(model.matchBlockedUntil)                    // a not-today answer cost nothing, so no cooldown
        XCTAssertFalse(model.isMatching)
    }

    func testAFailedOrRateLimitedMatchCoolsDownForTwentySecondsOrRetryAfter() async {
        provider.details = [:]; provider.boardResult = .success([])
        await model.trackLeg(journey, legIndex: 0)               // notFound
        let calls = provider.totalCalls
        XCTAssertFalse(model.canTrackLeg(now: clock.now()))
        await model.trackLeg(journey, legIndex: 0)               // inside the cooldown: no requests
        XCTAssertEqual(provider.totalCalls, calls)
        clock.tick(advancing: 20)
        XCTAssertTrue(model.canTrackLeg(now: clock.now()))
        provider.boardResult = .failure(ProviderError.rateLimited(retryAfter: 90))     // the UID route is already disabled by the first miss
        await model.trackLeg(journey, legIndex: 0)               // rate limited with Retry-After 90
        clock.tick(advancing: 60)
        XCTAssertFalse(model.canTrackLeg(now: clock.now()))      // 90 s beats the 20 s default
        clock.tick(advancing: 31)
        XCTAssertTrue(model.canTrackLeg(now: clock.now()))
    }

    func testADoubleTapOnTrackLegMatchesOnce() async {
        let gate = AsyncGate()
        provider.detailGate = gate
        let first = Task { await model.trackLeg(journey, legIndex: 0) }
        await waitUntil { self.model.isMatching }
        await model.trackLeg(journey, legIndex: 0)               // ignored
        await gate.open(); await first.value
        XCTAssertEqual(provider.detailCalls, ["AAA:2026-09-13"])
        XCTAssertEqual(model.phase, .confirming)
    }

    func testTheTwoLegFlowWritesOneHistoryEntryAndTheOfferSurvivesReturnHome() async {
        pick(); await model.searchPlans()
        await startLeg(0)
        await waitUntil { self.active.load() != nil }
        XCTAssertEqual(active.load()?.planRef, PlanRef(journeyId: journey.id, legIndex: 0))
        XCTAssertEqual(progress.load(), PlanProgress(journey: journey, nextLegIndex: 2))
        XCTAssertNil(model.nextOffer)                            // still on the first train
        await arrive()
        XCTAssertEqual(model.nextOffer?.legIndex, 2)
        XCTAssertEqual(model.nextOffer?.departure, legB.departure)
        XCTAssertTrue(history.load().isEmpty)                    // the plan is not finished
        model.returnHome()
        XCTAssertEqual(model.nextOffer?.legIndex, 2)             // returnHome keeps the offer
        await model.trackNextOffer()
        XCTAssertEqual(model.phase, .confirming); XCTAssertEqual(model.to?.id, "BSK")
        XCTAssertNil(model.nextOffer)
        model.setLead(10); await model.start()
        XCTAssertEqual(progress.load(), PlanProgress(journey: journey, nextLegIndex: nil))
        await arrive()
        XCTAssertNil(model.nextOffer)
        XCTAssertNil(progress.load())
        XCTAssertEqual(history.load().count, 1)
        XCTAssertEqual(history.load().first?.changes, 1)
        XCTAssertEqual(history.load().first?.from, "WAT"); XCTAssertEqual(history.load().first?.to, "BSK")
    }

    func testTrackNextOfferWorksStraightFromTheEndedScreen() async {
        await startLeg(0); await arrive()
        XCTAssertEqual(model.phase, .ended(.arrived))
        await model.trackNextOffer()                              // no returnHome by the caller
        XCTAssertEqual(model.phase, .confirming)
        XCTAssertEqual(model.confirm?.service.id, "BBB:2026-09-13")
    }

    func testAPlainJourneyArrivalWritesHistoryToo() async {
        model.selectFrom(directory.station(crs: "WAT")); model.selectTo(directory.station(crs: "WOK"))
        let service = PlanServices.service(for: legA, id: "AAA:2026-09-13", directory: directory)
        provider.boardResult = .success([service])
        await model.loadBoard(); await model.choose(service)
        model.setLead(10); await model.start()
        await arrive()
        XCTAssertEqual(history.load().count, 1)
        XCTAssertEqual(history.load().first?.changes, 0)
        XCTAssertNil(model.nextOffer)
    }

    func testSavingTwiceKeepsOneAndUnsaveRemoves() {
        model.save(journey); model.save(journey)
        XCTAssertEqual(model.saved, [journey])
        model.unsave(id: journey.id)
        XCTAssertTrue(model.saved.isEmpty)
    }

    func testImOffClearsTheOfferAndTheProgressAndWritesNoHistory() async {
        await startLeg(0); await arrive()
        XCTAssertNotNil(model.nextOffer)
        await model.imOff()
        XCTAssertNil(model.nextOffer); XCTAssertNil(progress.load())
        model.reloadPlanStores()
        XCTAssertNil(model.nextOffer)                            // and it does not come back
        XCTAssertTrue(history.load().isEmpty)
    }

    func testAKilledAndResumedLegAdvancesThroughThePlanReference() async {
        await startLeg(0)
        await waitUntil { self.active.load() != nil }
        let relaunched = makeModel()                              // same stores, new model: the app was killed
        await relaunched.resumeIfNeeded()
        XCTAssertEqual(relaunched.phase, .tracking)
        XCTAssertEqual(relaunched.followed, journey); XCTAssertEqual(relaunched.followedLegIndex, 0)
        await arrive(relaunched)
        XCTAssertEqual(relaunched.nextOffer?.legIndex, 2)
    }

    func testAnOfferSurvivesAKillAfterArrivalAndExpiresAnHourAfterTheNextDeparture() async {
        await startLeg(0); await arrive()
        let relaunched = makeModel()
        XCTAssertEqual(relaunched.nextOffer?.legIndex, 2)        // rebuilt from the progress store
        clock.tick(advancing: 2 * 3600 + 1)                       // 09:30:01, an hour after the 08:30 departure
        relaunched.reloadPlanStores()
        XCTAssertNil(relaunched.nextOffer)
    }

    func testAFailedMatchOfTheNextTrainKeepsTheOffer() async {
        await startLeg(0); await arrive()
        provider.details["BBB:2026-09-13"] = nil; provider.boardResult = .success([])
        await model.trackNextOffer()
        XCTAssertEqual(model.matchMessage, PlanText.legNotFound)
        XCTAssertEqual(model.nextOffer?.legIndex, 2)
        XCTAssertNotEqual(model.phase, .confirming)
    }

    func testDismissClearsTheOfferForGood() async {
        await startLeg(0); await arrive()
        model.dismissOffer()
        XCTAssertNil(model.nextOffer); XCTAssertNil(progress.load())
        model.reloadPlanStores()
        XCTAssertNil(model.nextOffer)
    }

    func testReturnHomeRestoresTheLivePairAndClearsThePlan() async {
        model.selectFrom(directory.station(crs: "RDG")); model.selectTo(directory.station(crs: "PAD"))
        pick(); await model.searchPlans()
        model.selectJourney(journey)
        await startLeg(0); await arrive()
        model.returnHome()
        XCTAssertEqual(model.from?.id, "RDG"); XCTAssertEqual(model.to?.id, "PAD")
        XCTAssertNil(model.followed); XCTAssertNil(model.selectedJourney); XCTAssertNil(model.matchMessage)
        XCTAssertEqual(model.phase, .selecting)
    }

    func testAgainRefillsThePlanQueryFromAHistoryEntry() {
        let entry = HistoryEntry(from: "RDG", to: "PAD", departure: legA.departure, arrival: legA.arrival, changes: 0, completedAt: legA.arrival)
        model.setPlanWhen(.departAt(legA.departure))
        model.again(entry)
        XCTAssertEqual(model.planFrom?.id, "RDG"); XCTAssertEqual(model.planTo?.id, "PAD")
        XCTAssertEqual(model.planWhen, .now)
        XCTAssertEqual(model.planState, .idle)
        XCTAssertTrue(model.canSearchPlans)
    }

    func testRecentStationsAreDerivedFromRecentsWithoutRepeats() {
        recents.record(StationPair(from: "RDG", to: "PAD")); recents.record(StationPair(from: "WAT", to: "RDG"))
        model.reloadPlanStores()
        XCTAssertEqual(model.recentStations.map(\.id), ["WAT", "RDG", "PAD"])
    }

    func testThePlatformLookupIsBestEffortAndCapped() async {
        var withPlatform = PlanServices.service(for: legB, id: "BBB:2026-09-13", directory: directory)
        withPlatform = ServiceBuilder.replacing(withPlatform, stopAt: 0, with: { var s = withPlatform.journey.stops[0]; s.platform = "3"; return s }())
        provider.details["BBB:2026-09-13"] = .success(withPlatform)
        await startLeg(0); await arrive()
        await waitUntil { self.model.nextOffer?.platform == "3" }
        XCTAssertEqual(provider.detailCalls.filter { $0.hasPrefix("BBB") }.count, 1)
        XCTAssertTrue(provider.boardCalls.isEmpty)               // the UID route answered; no board
    }

    func testARateLimitedPlatformLookupStartsTheCooldownAndLeavesTheOffer() async {
        provider.details["BBB:2026-09-13"] = .failure(ProviderError.rateLimited(retryAfter: nil))
        await startLeg(0); await arrive()
        await waitUntil { self.model.matchBlockedUntil != nil }
        XCTAssertEqual(model.nextOffer?.legIndex, 2); XCTAssertNil(model.nextOffer?.platform)
        let calls = provider.totalCalls
        await model.trackNextOffer()                              // inside the cooldown: nothing is requested
        XCTAssertEqual(provider.totalCalls, calls)
    }

    func testNoPlannerMeansNoPlanFlow() async {
        let plain = makeModel(withPlanner: false)
        XCTAssertFalse(plain.hasPlanner)
        plain.setPlanFrom(directory.station(crs: "WAT")); plain.setPlanTo(directory.station(crs: "BSK"))
        XCTAssertFalse(plain.canSearchPlans)
        await plain.searchPlans()
        XCTAssertEqual(plain.planState, .idle)
        XCTAssertTrue(planner.calls.isEmpty)
    }
}
```

- [ ] **Step 9: run, see fail.** iOS command with `-only-testing:TrainAlarmTests/SessionModelPlanTests`. Expected build errors (`PlanningDependencies`, `planState`, ...).

- [ ] **Step 10: implement.** `ios/Sources/TrainAlarm/App/PlanSession.swift`:

```swift
import Foundation

enum PlanState: Equatable {
    case idle
    case loading
    case loaded(journeys: [PlannedJourney], earlier: PageToken?, later: PageToken?)
    case empty
    case failed(String)
    case rateLimited
}

/// What the "next train" card shows between two legs.
struct PlanOffer: Equatable {
    let journey: PlannedJourney
    let legIndex: Int
    let from: String
    let to: String
    let departure: Date
    var platform: String?
}

/// Everything the plan flow needs besides the provider; a nil `planner` means no plan flow at all.
struct PlanningDependencies {
    var planner: JourneyPlanner?
    var saved: SavedJourneyStoring = InMemorySavedJourneyStore()
    var recents: RecentSearchStoring = InMemoryRecentSearchStore()
    var history: JourneyHistoryStoring = InMemoryJourneyHistoryStore()
    var progress: PlanProgressStoring = InMemoryPlanProgressStore()
}
```

`SessionModel.swift`: add the `planning: PlanningDependencies = PlanningDependencies(planner: nil)` parameter last in `init`; in `init` also `self.planning = planning`, `self.matcher = LegMatcher(provider: provider, directory: directory, now: { clock.now() })`, and as the last line `reloadPlanStores()`. New members (next to the existing ones, `@ObservationIgnored` where marked):

```swift
    // MARK: Plan flow (route search)

    static let matchCooldown: TimeInterval = 20

    private(set) var planFrom: Station?
    private(set) var planTo: Station?
    private(set) var planWhen: PlanWhen = .now
    private(set) var planState: PlanState = .idle
    private(set) var isPagingPlans = false
    private(set) var selectedJourney: PlannedJourney?
    private(set) var isMatching = false
    private(set) var matchMessage: String?
    private(set) var matchBlockedUntil: Date?
    private(set) var followed: PlannedJourney?
    private(set) var followedLegIndex: Int?
    private(set) var nextOffer: PlanOffer?
    private(set) var saved: [PlannedJourney] = []
    private(set) var recents: [StationPair] = []
    private(set) var history: [HistoryEntry] = []
    @ObservationIgnored private var planGeneration = 0
    @ObservationIgnored private var preTrackPair: (Station?, Station?)?
    @ObservationIgnored private let planning: PlanningDependencies
    @ObservationIgnored private let matcher: LegMatcher

    var hasPlanner: Bool { planning.planner != nil }
    var canSearchPlans: Bool {
        guard hasPlanner, !isResuming, let a = planFrom, let b = planTo else { return false }
        return a.id != b.id && a.hasCoordinate && b.hasCoordinate
    }
    /// Stations of the recent searches, newest first, without repeats, for the blank station-search list.
    var recentStations: [Station] {
        var seen = Set<String>(), result: [Station] = []
        for pair in recents { for id in [pair.from, pair.to] where seen.insert(id).inserted { if let s = directory.station(crs: id) { result.append(s) } } }
        return Array(result.prefix(6))
    }
    func canTrackLeg(now: Date) -> Bool { !isMatching && (matchBlockedUntil.map { now >= $0 } ?? true) }

    func setPlanFrom(_ station: Station?) { planFrom = station; invalidatePlans() }
    func setPlanTo(_ station: Station?) { planTo = station; invalidatePlans() }
    func setPlanWhen(_ when: PlanWhen) { planWhen = when; invalidatePlans() }
    func swapPlanStations() { (planFrom, planTo) = (planTo, planFrom); invalidatePlans() }
    /// "Again" on a past journey: the same stations, leaving now.
    func again(_ entry: HistoryEntry) {
        planFrom = directory.station(crs: entry.from); planTo = directory.station(crs: entry.to); planWhen = .now
        invalidatePlans()
    }
    /// Called when the Plan screen disappears: an in-flight search or page must not land on a screen the user left.
    func leavePlanScreen() {
        planGeneration += 1
        isPagingPlans = false
        if planState == .loading { planState = .idle }
    }

    /// A changed query drops any in-flight search or page and clears the results.
    private func invalidatePlans() {
        planGeneration += 1
        planState = .idle
        isPagingPlans = false
        selectedJourney = nil
        matchMessage = nil
    }

    func reloadPlanStores() {
        // Entries naming a station the directory does not know are dropped here: the stores hold CRS codes only.
        saved = planning.saved.load().filter { $0.legs.allSatisfy(knows) }
        recents = planning.recents.load().filter { directory.station(crs: $0.from) != nil && directory.station(crs: $0.to) != nil }
        history = planning.history.load().filter { directory.station(crs: $0.from) != nil && directory.station(crs: $0.to) != nil }
        rebuildOffer()
    }
    private func knows(_ leg: PlannedLeg) -> Bool {
        if case .train(let t) = leg { return directory.station(crs: t.from) != nil && directory.station(crs: t.to) != nil }
        return true
    }

    /// The offer is derived from the progress store, so a kill, a `returnHome` or an expiry cannot lose or resurrect it wrongly.
    private func rebuildOffer() {
        let showable: Bool
        switch phase { case .selecting, .ended(.arrived): showable = true; default: showable = false }
        guard showable else { return }
        guard activeJourneys.load() == nil, let p = planning.progress.load(), let i = p.nextLegIndex,
              i < p.journey.legs.count, case .train(let leg) = p.journey.legs[i] else { nextOffer = nil; return }
        if nextOffer?.journey == p.journey, nextOffer?.legIndex == i { return }
        nextOffer = PlanOffer(journey: p.journey, legIndex: i, from: leg.from, to: leg.to, departure: leg.departure, platform: nil)
    }

    func searchPlans() async {
        guard canSearchPlans, planState != .loading, let planner = planning.planner, let from = planFrom, let to = planTo else { return }
        planGeneration += 1
        let generation = planGeneration
        planState = .loading
        selectedJourney = nil
        do {
            let page = try await planner.plan(PlanQuery(from: from, to: to, when: planWhen), page: nil)
            guard generation == planGeneration else { return }
            planning.recents.record(StationPair(from: from.id, to: to.id))
            reloadPlanStores()
            planState = page.journeys.isEmpty ? .empty : .loaded(journeys: page.journeys, earlier: page.earlierToken, later: page.laterToken)
        } catch is CancellationError {
            if generation == planGeneration { planState = .idle }
        } catch {
            guard generation == planGeneration else { return }
            planState = Self.isRateLimit(error) ? .rateLimited : .failed(Self.describe(error))
        }
    }

    func loadMorePlans(earlier: Bool) async {
        guard let planner = planning.planner, !isPagingPlans, case .loaded(let journeys, let e, let l) = planState,
              let token = earlier ? e : l else { return }
        planGeneration += 1
        let generation = planGeneration
        isPagingPlans = true
        defer { if generation == planGeneration { isPagingPlans = false } }
        do {
            let page = try await planner.plan(token.query, page: token)
            guard generation == planGeneration else { return }
            let known = Set(journeys.map(\.id))
            let added = page.journeys.filter { !known.contains($0.id) }
            planState = .loaded(journeys: earlier ? added + journeys : journeys + added,
                                earlier: earlier ? page.earlierToken : e, later: earlier ? l : page.laterToken)
        } catch {
            // A failed page keeps what is on screen; the button simply works again.
        }
    }

    func selectJourney(_ journey: PlannedJourney?) { selectedJourney = journey; matchMessage = nil }

    /// "Show live departures instead": copies the plan pair into the live-board pair and loads the board.
    func showLiveDepartures() async {
        guard let planFrom, let planTo, isEditable else { return }
        selectFrom(planFrom); selectTo(planTo)
        await loadBoard(force: true)
    }

    func save(_ journey: PlannedJourney) { planning.saved.add(journey); reloadPlanStores() }
    func unsave(id: String) { planning.saved.remove(id: id); reloadPlanStores() }

    /// Matches one planned train and, when found, shows today's confirm sheet for it.
    func trackLeg(_ journey: PlannedJourney, legIndex: Int) async {
        guard hasPlanner, phase == .selecting, !isResuming, canTrackLeg(now: clock.now()),
              journey.legs.indices.contains(legIndex), case .train(let leg) = journey.legs[legIndex] else { return }
        isMatching = true
        matchMessage = nil
        defer { isMatching = false }
        do {
            switch try await matcher.match(leg) {
            case .notToday: matchMessage = PlanText.legNotToday
            case .notFound: matchMessage = PlanText.legNotFound; coolDown(retryAfter: nil)
            case .matched(let service):
                guard phase == .selecting, let from = directory.station(crs: leg.from), let to = directory.station(crs: leg.to) else { return }
                if preTrackPair == nil { preTrackPair = (self.from, self.to) }
                self.from = from; self.to = to
                resetBoard()
                confirm = ConfirmState(service: service, arrival: Self.arrival(of: service, from: from.id, to: to.id), leadMinutes: settings.defaultLeadMinutes)
                blockedPermission = nil; permissionWarnings = []
                followed = journey; followedLegIndex = legIndex
                nextOffer = nil
                phase = .confirming
            }
        } catch is CancellationError {
        } catch {
            if Self.isRateLimit(error) { matchMessage = PlanText.legRateLimited; coolDown(retryAfter: Self.retryAfter(error)) }
            else { matchMessage = PlanText.legNotFound; coolDown(retryAfter: nil) }
        }
    }

    private func coolDown(retryAfter: TimeInterval?) {
        matchBlockedUntil = clock.now().addingTimeInterval(max(Self.matchCooldown, retryAfter ?? 0))
    }

    /// Tracks the next train of the followed plan. Works from the plan screen or straight from the ended screen.
    func trackNextOffer() async {
        guard let offer = nextOffer else { return }
        if case .ended = phase { returnHome() }          // returnHome keeps the offer
        await trackLeg(offer.journey, legIndex: offer.legIndex)
    }
    func dismissOffer() { nextOffer = nil; planning.progress.clear() }

    private static func isRateLimit(_ error: Error) -> Bool {
        if case ProviderError.rateLimited = error { return true }
        if case ProviderError.http(429) = error { return true }
        return false
    }
    private static func retryAfter(_ error: Error) -> TimeInterval? {
        if case ProviderError.rateLimited(let seconds) = error { return seconds }
        return nil
    }

    /// Called from the arrival branch of `handle`, right after `end(.arrived)`.
    private func didArrive() {
        let now = clock.now()
        if let journey = followed, let index = followedLegIndex {
            if journey.nextTrainLegIndex(after: index) == nil {
                planning.history.add(HistoryEntry(from: journey.from, to: journey.to, departure: journey.departure, arrival: journey.arrival,
                                                  changes: journey.changes, completedAt: now))
                planning.progress.clear()
            }
        } else if let from, let to, let times = lastTrackedTimes {
            planning.history.add(HistoryEntry(from: from.id, to: to.id, departure: times.0, arrival: times.1, changes: 0, completedAt: now))
        }
        reloadPlanStores()                              // rebuilds the offer from the progress store
        if nextOffer != nil { Task { await fillOfferPlatform() } }
    }

    /// Best effort: the next train's platform once RTT has one. UID route plus at most one board candidate; skipped while
    /// cooling down; a rate limit starts the cooldown. Any other failure leaves the card without a platform.
    private func fillOfferPlatform() async {
        guard let offer = nextOffer, case .train(let leg) = offer.journey.legs[offer.legIndex], canTrackLeg(now: clock.now()) else { return }
        do {
            guard case .matched(let service) = try await matcher.match(leg, maxCandidates: 1), nextOffer?.legIndex == offer.legIndex else { return }
            nextOffer?.platform = service.journey.stops.first { $0.station.id == leg.from }?.platform
        } catch {
            if Self.isRateLimit(error) { coolDown(retryAfter: Self.retryAfter(error)) }
        }
    }
```

Wire-ins to the existing methods (each a small edit at the anchors above):
- `beginTracking` (205): add `lastTrackedTimes = (destinationStop... )` is not needed: set `lastTrackedTimes = (service.journey.stops.first { $0.station.id == from.id }?.scheduledDeparture ?? clock.now(), Self.arrival(of: service, from: from.id, to: to.id) ?? clock.now())` and declare `@ObservationIgnored private var lastTrackedTimes: (Date, Date)?`.
- `start()` (176): right after `beginTracking(...)` add `if let j = followed, let i = followedLegIndex { planning.progress.save(PlanProgress(journey: j, nextLegIndex: j.nextTrainLegIndex(after: i))) }`.
- `alarmScheduled(_:)` (380-389): add the argument `planRef: followed.flatMap { j in followedLegIndex.map { PlanRef(journeyId: j.id, legIndex: $0) } }` to the `ActiveJourneyRecord(...)` call.
- the arrival branch of `handle` (about 352-358): after `end(.arrived)` add `didArrive()`.
- `resumeIfNeeded()` (242): after the confirm state is rebuilt and before `beginTracking`, `if let ref = record.planRef, let p = planning.progress.load(), p.journey.id == ref.journeyId { followed = p.journey; followedLegIndex = ref.legIndex }`.
- `imOff()` (274): before `end(.imOff)`: `nextOffer = nil; planning.progress.clear()`.
- `backToSelecting()` (144): at the end `rebuildOffer()` (a cancelled confirm brings the offer back).
- `returnHome()` (293): add `followed = nil; followedLegIndex = nil; selectedJourney = nil; matchMessage = nil; if let pair = preTrackPair { from = pair.0; to = pair.1; preTrackPair = nil }` and call `rebuildOffer()` at the end (it keeps `nextOffer`).
- `Self.describe` (515) is `private static`, usable from the new members as written.

- [ ] **Step 11: run, see pass.** Same command as Step 9, then the existing board-flow suites `-only-testing:TrainAlarmTests/SessionModelTests -only-testing:TrainAlarmTests/SessionModelResumeTests -only-testing:TrainAlarmTests/SessionModelNearestTests -only-testing:TrainAlarmTests/ActiveJourneyStoreTests`. Expected `** TEST SUCCEEDED **` for both.

#### T6-Android

- [ ] **Step 12: failing tests.** `android/app/src/test/java/com/trainalarm/app/SessionModelPlanTest.kt`. Real helpers: `FakeClock(start: Instant)` with `tick(advanceSeconds)`, `FakeAlarmScheduler`, `FakeLocationSource` (package `com.trainalarm.app.tracking`), `ServiceBuilder.time`, `SettingsStore(KeyValues)`, `InMemoryActiveJourneyStore`. The existing `FakePermissions` in `SessionModelTest` is `private`, so this file declares its own `PlanPermissions` (same shape: alarm required, location optional, both granted). The harness gives the model a child scope that is cancelled at the end of each test, so the tracker's sleeping coroutine cannot keep `runBlocking` alive.

```kotlin
package com.trainalarm.app

import com.trainalarm.app.model.Station
import com.trainalarm.app.planning.*
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import com.trainalarm.app.tracking.FakeAlarmScheduler
import com.trainalarm.app.tracking.FakeClock
import com.trainalarm.app.tracking.FakeLocationSource
import com.trainalarm.app.tracking.InMemoryActiveJourneyStore
import com.trainalarm.app.tracking.PlanRef
import com.trainalarm.app.tracking.ServiceBuilder
import com.trainalarm.app.tracking.TrackerEvent
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionModelPlanTest {
    private class PlanPermissions : PermissionsGateway {
        override var requiredKinds = listOf(PermissionKind.ALARM)
        override var optionalKinds = listOf(PermissionKind.LOCATION)
        override val settingsOnlyKinds = listOf(PermissionKind.BACKGROUND_LOCATION)
        override fun status(kind: PermissionKind) = PermissionStatus.GRANTED
        override suspend fun request(kind: PermissionKind) = PermissionStatus.GRANTED
    }

    private class H(parent: CoroutineScope) {
        val job: Job = SupervisorJob(parent.coroutineContext[Job])
        val scope = CoroutineScope(parent.coroutineContext + job)
        val directory = StationDirectory.parse(File("src/main/assets/stations.json").readText(Charsets.UTF_8))
        val provider = PlanProvider()
        val planner = FakePlanner()
        val recents = InMemoryRecentSearchStore()
        val history = InMemoryJourneyHistoryStore()
        val clock = FakeClock(ServiceBuilder.time("07:30:00"))
        val saved = InMemorySavedJourneyStore(now = { clock.now() })
        val progress = InMemoryPlanProgressStore(now = { clock.now() })
        val active = InMemoryActiveJourneyStore()
        val legA = PlannedLeg.Train("WAT", "WOK", ServiceBuilder.time("08:00:00"), ServiceBuilder.time("08:23:00"), "SWR", "Woking", "20260913_08:00_gb-national-rail_AAA_1")
        val legB = PlannedLeg.Train("WOK", "BSK", ServiceBuilder.time("08:30:00"), ServiceBuilder.time("08:47:00"), "SWR", "Basingstoke", "20260913_08:30_gb-national-rail_BBB_1")
        val journey = PlanFixtures.journey(legA, PlanFixtures.change("WOK", 7), legB)
        val model = makeModel()

        init {
            planner.handler = { q, _ -> PlanPage(listOf(journey), null, PageToken("L", q), 0) }
            provider.details["AAA:2026-09-13"] = { PlanServices.forLeg(legA, "AAA:2026-09-13", directory) }
            provider.details["BBB:2026-09-13"] = { PlanServices.forLeg(legB, "BBB:2026-09-13", directory) }
        }

        fun makeModel(withPlanner: Boolean = true) = SessionModel(
            provider, FakeAlarmScheduler(), directory, FakeLocationSource(), clock, PlanPermissions(), SettingsStore(PlanFixtures.MemoryKeyValues()), scope,
            activeJourneys = active,
            planning = PlanningDependencies(if (withPlanner) planner else null, saved, recents, history, progress)
        )
        fun pick(m: SessionModel = model) { m.setPlanFrom(directory.station("WAT")); m.setPlanTo(directory.station("BSK")) }
        suspend fun arrive(m: SessionModel = model) = m.handle(TrackerEvent.Arrived(clock.now()))
        suspend fun startLeg(index: Int) { model.trackLeg(journey, index); model.setLead(10); model.start() }
        suspend fun waitUntil(condition: () -> Boolean) = withTimeout(2_000) { while (!condition()) yield() }
    }

    private fun run(block: suspend H.() -> Unit) = runBlocking<Unit> {
        val h = H(this)
        try { h.block() } finally { h.job.cancelAndJoin() }
    }

    @Test fun searchRecordsRecentsAndShowsTheJourneys() = run {
        pick(); model.searchPlans()
        val state = model.planState as PlanState.Loaded
        assertEquals(listOf(journey), state.journeys)
        assertNotNull(state.later)
        assertEquals(listOf(StationPair("WAT", "BSK")), recents.load())
        assertEquals(PlanWhen.Now, planner.calls.first().first.timing)
    }

    @Test fun fromEqualToOrAStationWithoutCoordinatesCannotSearch() = run {
        model.setPlanFrom(directory.station("WAT")); model.setPlanTo(directory.station("WAT"))
        assertFalse(model.canSearchPlans)
        model.setPlanTo(Station("XXX", "Nowhere", 0.0, 0.0))
        assertFalse(model.canSearchPlans)
        model.searchPlans()
        assertTrue(planner.calls.isEmpty())
    }

    @Test fun aStaleSearchResponseIsDropped() = run {
        val gate = CompletableDeferred<Unit>()
        planner.handler = { _, _ -> gate.await(); PlanPage(listOf(journey), null, null, 0) }
        pick()
        val first = scope.launch { model.searchPlans() }
        waitUntil { model.planState == PlanState.Loading }
        model.setPlanTo(directory.station("WOK"))
        assertEquals(PlanState.Idle, model.planState)
        gate.complete(Unit); first.join()
        assertEquals(PlanState.Idle, model.planState)
    }

    @Test fun aStalePagingResponseIsDropped() = run {
        pick(); model.searchPlans()
        val gate = CompletableDeferred<Unit>()
        planner.handler = { _, _ -> gate.await(); PlanPage(listOf(PlanFixtures.direct()), null, null, 0) }
        val paging = scope.launch { model.loadMorePlans(earlier = false) }
        waitUntil { model.isPagingPlans }
        model.setPlanFrom(directory.station("RDG"))
        gate.complete(Unit); paging.join()
        assertEquals(PlanState.Idle, model.planState)
        assertFalse(model.isPagingPlans)
    }

    @Test fun leavingThePlanScreenDropsALateResponse() = run {
        val gate = CompletableDeferred<Unit>()
        planner.handler = { _, _ -> gate.await(); PlanPage(listOf(journey), null, null, 0) }
        pick()
        val search = scope.launch { model.searchPlans() }
        waitUntil { model.planState == PlanState.Loading }
        model.leavePlanScreen()
        assertEquals(PlanState.Idle, model.planState)
        gate.complete(Unit); search.join()
        assertEquals(PlanState.Idle, model.planState)
        assertTrue(recents.load().isEmpty())
    }

    @Test fun pagingAppendsLaterJourneysWithoutDuplicates() = run {
        pick(); model.searchPlans()
        val next = PlanFixtures.direct("WAT", "BSK", legA.departure.plusSeconds(1800), 30, "N1")
        planner.handler = { _, _ -> PlanPage(listOf(journey, next), null, null, 0) }
        model.loadMorePlans(earlier = false)
        val state = model.planState as PlanState.Loaded
        assertEquals(listOf(journey, next), state.journeys)
        assertNull(state.later)
        assertEquals("L", planner.calls.last().second?.cursor)
    }

    @Test fun emptyResultAndFailuresAreStates() = run {
        pick()
        planner.handler = { _, _ -> PlanPage(emptyList(), null, null, 0) }
        model.searchPlans(); assertEquals(PlanState.Empty, model.planState)
        planner.handler = { _, _ -> throw ProviderError.Network("offline") }
        model.searchPlans(); assertTrue(model.planState is PlanState.Failed)
        planner.handler = { _, _ -> throw ProviderError.RateLimited(5) }
        model.searchPlans(); assertEquals(PlanState.RateLimited, model.planState)
        planner.handler = { _, _ -> throw ProviderError.Http(429) }
        model.searchPlans(); assertEquals(PlanState.RateLimited, model.planState)
    }

    @Test fun aPlannerFailureCanFallBackToTheLiveBoard() = run {
        pick()
        planner.handler = { _, _ -> throw ProviderError.Http(500) }
        model.searchPlans()
        provider.boardResult = { listOf(PlanServices.forLeg(legA, "AAA:2026-09-13", directory)) }
        model.showLiveDepartures()
        assertEquals("WAT", model.from?.id); assertEquals("BSK", model.to?.id)
        assertTrue(model.board is BoardState.Loaded)
    }

    @Test fun trackLegMatchesAndMovesToConfirmingWithoutASecondFetch() = run {
        pick(); model.searchPlans()
        model.trackLeg(journey, 0)
        assertEquals(SessionPhase.Confirming, model.phase)
        assertEquals("AAA:2026-09-13", model.confirm?.service?.id)
        assertEquals("WAT", model.from?.id); assertEquals("WOK", model.to?.id)
        assertEquals(listOf("AAA:2026-09-13"), provider.detailCalls)
        assertEquals(0, model.followedLegIndex)
    }

    @Test fun trackLegIsIgnoredWhileConfirming() = run {
        model.trackLeg(journey, 0)
        model.trackLeg(journey, 2)
        assertEquals(0, model.followedLegIndex)
        assertEquals(listOf("AAA:2026-09-13"), provider.detailCalls)
    }

    @Test fun trackLegFailuresKeepThePlanScreenAndSayWhy() = run {
        provider.details.clear(); provider.boardResult = { emptyList() }
        model.trackLeg(journey, 0)
        assertEquals(SessionPhase.Selecting, model.phase); assertEquals(PlanText.LEG_NOT_FOUND, model.matchMessage)
        clock.tick(21.0)
        provider.boardResult = { throw ProviderError.RateLimited(9) }      // the first miss disabled the UID route, so the board answers now
        model.trackLeg(journey, 0)
        assertEquals(PlanText.LEG_RATE_LIMITED, model.matchMessage)
        clock.tick(21.0)
        val tomorrow = PlanFixtures.journey(legA.copy(departure = legA.departure.plusSeconds(86_400), arrival = legA.arrival.plusSeconds(86_400), tripId = "20260914_08:00_gb-national-rail_ZZZ_1"))
        model.trackLeg(tomorrow, 0)
        assertEquals(PlanText.LEG_NOT_TODAY, model.matchMessage)
        assertNull(model.matchBlockedUntil)
        assertFalse(model.isMatching)
    }

    @Test fun aFailedOrRateLimitedMatchCoolsDownForTwentySecondsOrRetryAfter() = run {
        provider.details.clear(); provider.boardResult = { emptyList() }
        model.trackLeg(journey, 0)
        val calls = provider.totalCalls
        assertFalse(model.canTrackLeg(clock.now()))
        model.trackLeg(journey, 0)
        assertEquals(calls, provider.totalCalls)
        clock.tick(20.0)
        assertTrue(model.canTrackLeg(clock.now()))
        provider.boardResult = { throw ProviderError.RateLimited(90) }     // the UID route is already disabled by the first miss
        model.trackLeg(journey, 0)
        clock.tick(60.0)
        assertFalse(model.canTrackLeg(clock.now()))
        clock.tick(31.0)
        assertTrue(model.canTrackLeg(clock.now()))
    }

    @Test fun aDoubleTapOnTrackLegMatchesOnce() = run {
        val gate = CompletableDeferred<Unit>()
        provider.detailGate = gate
        val first = scope.launch { model.trackLeg(journey, 0) }
        waitUntil { model.isMatching }
        model.trackLeg(journey, 0)                   // ignored
        gate.complete(Unit); first.join()
        assertEquals(listOf("AAA:2026-09-13"), provider.detailCalls)
        assertEquals(SessionPhase.Confirming, model.phase)
    }

    @Test fun theTwoLegFlowWritesOneHistoryEntryAndTheOfferSurvivesReturnHome() = run {
        pick(); model.searchPlans()
        startLeg(0)
        waitUntil { active.load() != null }
        assertEquals(PlanRef(journey.id, 0), active.load()?.planRef)
        assertEquals(PlanProgress(journey, 2), progress.load())
        assertNull(model.nextOffer)
        arrive()
        assertEquals(2, model.nextOffer?.legIndex)
        assertEquals(legB.departure, model.nextOffer?.departure)
        assertTrue(history.load().isEmpty())
        model.returnHome()
        assertEquals(2, model.nextOffer?.legIndex)
        model.trackNextOffer()
        assertEquals(SessionPhase.Confirming, model.phase); assertEquals("BSK", model.to?.id)
        assertNull(model.nextOffer)
        model.setLead(10); model.start()
        assertEquals(PlanProgress(journey, null), progress.load())
        arrive()
        assertNull(model.nextOffer); assertNull(progress.load())
        assertEquals(1, history.load().size)
        assertEquals(1, history.load().first().changes)
        assertEquals("WAT", history.load().first().from); assertEquals("BSK", history.load().first().to)
    }

    @Test fun trackNextOfferWorksStraightFromTheEndedScreen() = run {
        startLeg(0); arrive()
        assertEquals(SessionPhase.Ended(EndReason.ARRIVED), model.phase)
        model.trackNextOffer()
        assertEquals(SessionPhase.Confirming, model.phase)
        assertEquals("BBB:2026-09-13", model.confirm?.service?.id)
    }

    @Test fun aPlainJourneyArrivalWritesHistoryToo() = run {
        model.selectFrom(directory.station("WAT")); model.selectTo(directory.station("WOK"))
        val service = PlanServices.forLeg(legA, "AAA:2026-09-13", directory)
        provider.boardResult = { listOf(service) }
        model.loadBoard(); model.choose(service)
        model.setLead(10); model.start()
        arrive()
        assertEquals(1, history.load().size)
        assertEquals(0, history.load().first().changes)
        assertNull(model.nextOffer)
    }

    @Test fun savingTwiceKeepsOneAndUnsaveRemoves() = run {
        model.save(journey); model.save(journey)
        assertEquals(listOf(journey), model.saved)
        model.unsave(journey.id)
        assertTrue(model.saved.isEmpty())
    }

    @Test fun imOffClearsTheOfferAndTheProgressAndWritesNoHistory() = run {
        startLeg(0); arrive()
        assertNotNull(model.nextOffer)
        model.imOff()
        assertNull(model.nextOffer); assertNull(progress.load())
        model.reloadPlanStores()
        assertNull(model.nextOffer)
        assertTrue(history.load().isEmpty())
    }

    @Test fun aKilledAndResumedLegAdvancesThroughThePlanReference() = run {
        startLeg(0)
        waitUntil { active.load() != null }
        val relaunched = makeModel()
        relaunched.resumeIfNeeded()
        assertEquals(SessionPhase.Tracking, relaunched.phase)
        assertEquals(journey, relaunched.followed); assertEquals(0, relaunched.followedLegIndex)
        arrive(relaunched)
        assertEquals(2, relaunched.nextOffer?.legIndex)
    }

    @Test fun anOfferSurvivesAKillAfterArrivalAndExpiresAnHourAfterTheNextDeparture() = run {
        startLeg(0); arrive()
        val relaunched = makeModel()
        assertEquals(2, relaunched.nextOffer?.legIndex)
        clock.tick(2 * 3600.0 + 1)
        relaunched.reloadPlanStores()
        assertNull(relaunched.nextOffer)
    }

    @Test fun aFailedMatchOfTheNextTrainKeepsTheOffer() = run {
        startLeg(0); arrive()
        provider.details.remove("BBB:2026-09-13"); provider.boardResult = { emptyList() }
        model.trackNextOffer()
        assertEquals(PlanText.LEG_NOT_FOUND, model.matchMessage)
        assertEquals(2, model.nextOffer?.legIndex)
        assertTrue(model.phase != SessionPhase.Confirming)
    }

    @Test fun dismissClearsTheOfferForGood() = run {
        startLeg(0); arrive()
        model.dismissOffer()
        assertNull(model.nextOffer); assertNull(progress.load())
        model.reloadPlanStores()
        assertNull(model.nextOffer)
    }

    @Test fun returnHomeRestoresTheLivePairAndClearsThePlan() = run {
        model.selectFrom(directory.station("RDG")); model.selectTo(directory.station("PAD"))
        pick(); model.searchPlans()
        model.selectJourney(journey)
        startLeg(0); arrive()
        model.returnHome()
        assertEquals("RDG", model.from?.id); assertEquals("PAD", model.to?.id)
        assertNull(model.followed); assertNull(model.selectedJourney); assertNull(model.matchMessage)
        assertEquals(SessionPhase.Selecting, model.phase)
    }

    @Test fun againRefillsThePlanQueryFromAHistoryEntry() = run {
        val entry = HistoryEntry("RDG", "PAD", legA.departure, legA.arrival, 0, legA.arrival)
        model.setPlanWhen(PlanWhen.DepartAt(legA.departure))
        model.again(entry)
        assertEquals("RDG", model.planFrom?.id); assertEquals("PAD", model.planTo?.id)
        assertEquals(PlanWhen.Now, model.planWhen)
        assertEquals(PlanState.Idle, model.planState)
        assertTrue(model.canSearchPlans)
    }

    @Test fun recentStationsAreDerivedFromRecentsWithoutRepeats() = run {
        recents.record(StationPair("RDG", "PAD")); recents.record(StationPair("WAT", "RDG"))
        model.reloadPlanStores()
        assertEquals(listOf("WAT", "RDG", "PAD"), model.recentStations.map { it.id })
    }

    @Test fun thePlatformLookupIsBestEffortAndCapped() = run {
        provider.details["BBB:2026-09-13"] = {
            val s = PlanServices.forLeg(legB, "BBB:2026-09-13", directory)
            s.copy(journey = s.journey.copy(stops = s.journey.stops.mapIndexed { i, st -> if (i == 0) st.copy(platform = "3") else st }))
        }
        startLeg(0); arrive()
        waitUntil { model.nextOffer?.platform == "3" }
        assertEquals(1, provider.detailCalls.count { it.startsWith("BBB") })
        assertTrue(provider.boardCalls.isEmpty())
    }

    @Test fun aRateLimitedPlatformLookupStartsTheCooldownAndLeavesTheOffer() = run {
        provider.details["BBB:2026-09-13"] = { throw ProviderError.RateLimited(null) }
        startLeg(0); arrive()
        waitUntil { model.matchBlockedUntil != null }
        assertEquals(2, model.nextOffer?.legIndex); assertNull(model.nextOffer?.platform)
        val calls = provider.totalCalls
        model.trackNextOffer()
        assertEquals(calls, provider.totalCalls)
    }

    @Test fun noPlannerMeansNoPlanFlow() = run {
        val plain = makeModel(withPlanner = false)
        assertFalse(plain.hasPlanner)
        plain.setPlanFrom(directory.station("WAT")); plain.setPlanTo(directory.station("BSK"))
        assertFalse(plain.canSearchPlans)
        plain.searchPlans()
        assertEquals(PlanState.Idle, plain.planState)
        assertTrue(planner.calls.isEmpty())
    }
}
```

Names to confirm against the repo before pasting (each is used above from existing code or from T2/T4): `Journey` and `Service` are data classes with `copy` (`model/Service.kt`, `model/Journey.kt`); `SessionPhase.Ended(EndReason.ARRIVED)` equality; `PlanRef` lives in `tracking/ActiveJourneyStore.kt` (T4); `PermissionsGateway`, `PermissionKind`, `PermissionStatus` are in `com.trainalarm.app` (imports are resolved by the same package for `SessionModelTest`; add explicit imports if the file is in another package). If `Journey` is not a data class, build the platform stop with `ServiceBuilder.service(stops = ...)` instead of `copy`.

- [ ] **Step 13: run, see fail** (`Unresolved reference: PlanningDependencies`).

- [ ] **Step 14: implement.** `android/app/src/main/java/com/trainalarm/app/PlanSession.kt` mirrors the Swift file:

```kotlin
package com.trainalarm.app

import com.trainalarm.app.planning.*
import java.time.Instant

sealed class PlanState {
    data object Idle : PlanState()
    data object Loading : PlanState()
    data class Loaded(val journeys: List<PlannedJourney>, val earlier: PageToken?, val later: PageToken?) : PlanState()
    data object Empty : PlanState()
    data class Failed(val message: String) : PlanState()
    data object RateLimited : PlanState()
}

/** What the "next train" card shows between two legs. */
data class PlanOffer(val journey: PlannedJourney, val legIndex: Int, val from: String, val to: String, val departure: Instant, val platform: String? = null)

class PlanningDependencies(
    val planner: JourneyPlanner? = null,
    val saved: SavedJourneyStoring = InMemorySavedJourneyStore(),
    val recents: RecentSearchStoring = InMemoryRecentSearchStore(),
    val history: JourneyHistoryStoring = InMemoryJourneyHistoryStore(),
    val progress: PlanProgressStoring = InMemoryPlanProgressStore()
)
```

`SessionModel.kt`: add `private val planning: PlanningDependencies = PlanningDependencies()` as the last constructor parameter; a `private val matcher = LegMatcher(provider, directory) { clock.now() }` property; call `reloadPlanStores()` in an `init { }` block at the end of the property list. New members, same rules as Swift, as Compose state (`var planFrom: Station? by mutableStateOf(null)` with `private set`, and so on for `planWhen`, `planState`, `isPagingPlans`, `selectedJourney`, `isMatching`, `matchMessage`, `matchBlockedUntil`, `followed`, `followedLegIndex`, `nextOffer`, `saved`, `recents`, `history`). Helpers the executor should paste, after confirming the real names in `SessionModel.kt` (companion `describe(error: ProviderError)` at about line 643 is private to the companion and takes a `ProviderError`):

```kotlin
    private fun isRateLimit(e: Throwable) = e is ProviderError.RateLimited || (e is ProviderError.Http && e.code == 429)
    private fun retryAfterSeconds(e: Throwable): Long? = (e as? ProviderError.RateLimited)?.retryAfterSeconds
    private fun describeAny(e: Throwable): String = (e as? ProviderError)?.let { describe(it) } ?: "Something went wrong loading trains. Try again."

    private fun coolDown(retryAfter: Long?) {
        matchBlockedUntil = clock.now().plusSeconds(maxOf(MATCH_COOLDOWN_SECONDS, retryAfter ?: 0L))
    }
    fun canTrackLeg(now: Instant): Boolean = !isMatching && (matchBlockedUntil?.let { !now.isBefore(it) } ?: true)
```

with `const val MATCH_COOLDOWN_SECONDS = 20L` in the companion next to `BOARD_COOLDOWN_SECONDS`. The two suspend functions that differ from Swift:

```kotlin
    suspend fun searchPlans() {
        val planner = planning.planner ?: return
        val from = planFrom; val to = planTo
        if (!canSearchPlans || planState == PlanState.Loading || from == null || to == null) return
        planGeneration += 1
        val generation = planGeneration
        planState = PlanState.Loading
        selectedJourney = null
        try {
            val page = planner.plan(PlanQuery(from, to, planWhen), null)
            if (generation != planGeneration) return
            planning.recents.record(StationPair(from.id, to.id))
            reloadPlanStores()
            planState = if (page.journeys.isEmpty()) PlanState.Empty else PlanState.Loaded(page.journeys, page.earlierToken, page.laterToken)
        } catch (e: CancellationException) {
            if (generation == planGeneration) planState = PlanState.Idle
            throw e
        } catch (e: Exception) {
            if (generation != planGeneration) return
            planState = if (isRateLimit(e)) PlanState.RateLimited else PlanState.Failed(describeAny(e))
        }
    }

    suspend fun trackLeg(journey: PlannedJourney, legIndex: Int) {
        val leg = journey.legs.getOrNull(legIndex) as? PlannedLeg.Train ?: return
        if (!hasPlanner || phase != SessionPhase.Selecting || isResuming || !canTrackLeg(clock.now())) return
        isMatching = true
        matchMessage = null
        try {
            when (val result = matcher.match(leg)) {
                LegMatch.NotToday -> matchMessage = PlanText.LEG_NOT_TODAY
                LegMatch.NotFound -> { matchMessage = PlanText.LEG_NOT_FOUND; coolDown(null) }
                is LegMatch.Matched -> {
                    val f = directory.station(leg.from)
                    val t = directory.station(leg.to)
                    if (phase != SessionPhase.Selecting || f == null || t == null) return
                    if (preTrackPair == null) preTrackPair = from to to
                    from = f; to = t
                    resetBoard()
                    confirm = ConfirmState(result.service, arrival(result.service, f.id, t.id), settings.defaultLeadMinutes.value)
                    blockedPermission = null; permissionWarnings = emptyList()
                    followed = journey; followedLegIndex = legIndex
                    nextOffer = null
                    phase = SessionPhase.Confirming
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isRateLimit(e)) { matchMessage = PlanText.LEG_RATE_LIMITED; coolDown(retryAfterSeconds(e)) }
            else { matchMessage = PlanText.LEG_NOT_FOUND; coolDown(null) }
        } finally {
            isMatching = false
        }
    }
```

(`from to to` inside the model: the property `to` shadows the infix function name only when used as an identifier; write `Pair(from, to)` instead.) The rest (`setPlanFrom/To/When`, `swapPlanStations`, `again`, `leavePlanScreen`, `invalidatePlans`, `loadMorePlans`, `rebuildOffer`, `trackNextOffer`, `dismissOffer`, `didArrive`, `fillOfferPlatform` launched with `scope.launch`, `recentStations`, `save`, `unsave`, `showLiveDepartures`) is a line-for-line port of the Swift bodies above. The wire-ins sit at the Android anchors: `begin()` (232) after `beginTracking(...)` saves the progress; `alarmScheduled` (530) passes `planRef = followed?.let { j -> followedLegIndex?.let { PlanRef(j.id, it) } }` as the new last argument of `ActiveJourneyRecord(...)`; the `is TrackerEvent.Arrived ->` branch (about 505) calls `didArrive()` after `end(EndReason.ARRIVED)`; `resumeIfNeeded` (327) restores `followed` from `record.planRef` plus `planning.progress.load()` before `beginTracking`; `imOff` (369) clears the offer and progress before `end(EndReason.IM_OFF)`; `backToSelecting` (188) and `returnHome` (404) as in the Swift list. Test seam: none in production code (the stale and double-tap tests use `PlanProvider.detailGate` and the planner handler).

- [ ] **Step 15: run, see pass.** Android command with `--tests "com.trainalarm.app.SessionModelPlanTest" --tests "com.trainalarm.app.SessionModelTest" --tests "com.trainalarm.app.tracking.ActiveJourneyStoreTest"`. Expected `BUILD SUCCESSFUL`.

- [ ] **Step 16: commit**

```bash
git status --short
git add ios/Sources/TrainAlarm/App/PlanSession.swift ios/Sources/TrainAlarm/App/SessionModel.swift ios/Tests/TrainAlarmTests/App/SessionModelPlanTests.swift \
  android/app/src/main/java/com/trainalarm/app/PlanSession.kt android/app/src/main/java/com/trainalarm/app/SessionModel.kt android/app/src/test/java/com/trainalarm/app/SessionModelPlanTest.kt
git commit -m "Feature: Add the plan flow to the session model on both platforms" -m "Search with stale-response protection, paging, leg tracking through the matcher with a request cooldown, a next-train offer that survives returnHome and a kill, history and Again; the live-board pair is untouched." -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## 10. Task T7: planner factory, `DemoPlanner`, demo scenarios, `AppEnvironment` wiring, Credits

**Proves:** the resolver result becomes the right planner (or none); the demo planner returns believable canned journeys and does not exist in a Release build; the new demo scenarios build real model states for screenshots while the 14 old scenarios keep a nil planner (so their screenshots and behaviour stay as they are); the credits name Transitous and National Rail Enquiries and state what the planner receives.

**Files**
- Modify `ios/Sources/TrainAlarm/Planning/PlannerEndpoint.swift` (factory), create `ios/Sources/TrainAlarm/App/Demo/DemoPlanner.swift`; modify `ios/Sources/TrainAlarm/App/AppEnvironment.swift`, `Credits.swift`, `App/Demo/Scenario.swift`
- Create `ios/Tests/TrainAlarmTests/Planning/PlannerFactoryTests.swift`, `DemoPlannerTests.swift`; modify `ios/Tests/TrainAlarmTests/App/CreditsTests.swift`, `ScenarioTests.swift`
- Modify `android/app/src/main/java/com/trainalarm/app/planning/PlannerEndpoint.kt` (factory), `AppEnvironment.kt`, `Credits.kt`; create `android/app/src/debug/java/com/trainalarm/app/demo/DemoPlanner.kt`; modify `android/app/src/debug/java/com/trainalarm/app/demo/DemoEntry.kt`, `Scenario.kt`
- Create `android/app/src/test/java/com/trainalarm/app/planning/PlannerFactoryTest.kt`, `android/app/src/testDebug/java/com/trainalarm/app/demo/DemoPlannerTest.kt`; modify `android/app/src/test/java/com/trainalarm/app/CreditsTest.kt`, `android/app/src/testDebug/java/com/trainalarm/app/demo/ScenarioTest.kt`

Demo scenarios (one name list for both platforms; all use a demo planner; every other scenario keeps `planner: nil`):

| Scenario | State it builds | Screen it feeds |
|---|---|---|
| `plan` | pair KGX to EDB set, seeded Recent searches, one saved (Upcoming) journey, two Past journeys | Plan home (the Upcoming, Recent and Past lists are all on this screen) |
| `plan-results` | the pair searched, five demo journeys | results list |
| `plan-detail` | search done, the first change journey selected | journey detail |
| `plan-empty` | planner mode empty, searched | empty state |
| `plan-error` | planner mode failing, searched | failure state with the live-departures fallback |
| `plan-next` | progress stored with a next train leg (no active journey) | next-train card on the Plan tab |

(The coordinator's `plan-upcoming` and `plan-past` are not separate scenarios: Upcoming and Past are sections of `plan`. The A7 screenshot claim is limited accordingly.)

### T7-iOS

- [ ] **Step 1: failing tests.** `ios/Tests/TrainAlarmTests/Planning/PlannerFactoryTests.swift`:

```swift
import XCTest
@testable import TrainAlarm

@MainActor
final class PlannerFactoryTests: XCTestCase {
    func testTheResolverResultBecomesThePlanner() throws {
        let directory = try StationDirectory.load()
        let url = URL(string: "https://planner.example.com/api/v6")!
        XCTAssertTrue(PlannerEndpoint.custom(baseURL: url).makePlanner(directory: directory, userAgent: "ua") is MotisPlanner)
        XCTAssertNil(PlannerEndpoint.unavailable.makePlanner(directory: directory, userAgent: "ua"))
        #if DEBUG
        XCTAssertTrue(PlannerEndpoint.publicServer(baseURL: url).makePlanner(directory: directory, userAgent: "ua") is MotisPlanner)
        XCTAssertTrue(PlannerEndpoint.demo.makePlanner(directory: directory, userAgent: "ua") is DemoPlanner)
        #endif
    }
}
```

`ios/Tests/TrainAlarmTests/Planning/DemoPlannerTests.swift`:

```swift
#if DEBUG
import XCTest
@testable import TrainAlarm

final class DemoPlannerTests: XCTestCase {
    private let nowDate = PlanFixtures.date("2026-12-23T08:00:00Z")

    func testItReturnsFiveJourneysFromTheQueryTimeAndPages() async throws {
        let directory = try StationDirectory.load()
        let planner = DemoPlanner(directory: directory, now: { self.nowDate })
        let q = PlanQuery(from: directory.station(crs: "KGX")!, to: directory.station(crs: "EDB")!, when: .now)
        let page = try await planner.plan(q, page: nil)
        XCTAssertEqual(page.journeys.count, 5)
        XCTAssertTrue(page.journeys.allSatisfy { $0.from == "KGX" && $0.to == "EDB" && $0.departure > nowDate })
        XCTAssertEqual(page.journeys.map(\.departure), page.journeys.map(\.departure).sorted())
        XCTAssertTrue(page.journeys.contains { $0.changes == 1 })        // at least one journey with a change, for the UI
        XCTAssertTrue(page.journeys.contains { $0.changes == 0 })
        let later = try await planner.plan(q, page: try XCTUnwrap(page.laterToken))
        XCTAssertGreaterThan(try XCTUnwrap(later.journeys.first).departure, try XCTUnwrap(page.journeys.last).departure)
    }
    func testTheEmptyAndFailingModes() async throws {
        let directory = try StationDirectory.load()
        let q = PlanQuery(from: directory.station(crs: "KGX")!, to: directory.station(crs: "EDB")!, when: .now)
        let empty = try await DemoPlanner(directory: directory, mode: .empty).plan(q, page: nil)
        XCTAssertTrue(empty.journeys.isEmpty)
        do { _ = try await DemoPlanner(directory: directory, mode: .failing).plan(q, page: nil); XCTFail("expected a failure") }
        catch { XCTAssertEqual(error as? ProviderError, .network("demo planner failure")) }
    }
}
#endif
```

Add to `CreditsTests.swift` (follow its existing style):

```swift
    func testJourneyPlanCredits() {
        XCTAssertEqual(Credits.plannerText, "Journey plans: Transitous (MOTIS)")
        XCTAssertEqual(Credits.plannerURL.absoluteString, "https://transitous.org/sources")
        XCTAssertEqual(Credits.nreText, "Powered by National Rail Enquiries")
        XCTAssertEqual(Credits.plannerPrivacyText, "Journey searches send the two stations and the time to the journey planner; nothing else.")
        XCTAssertTrue(Credits.plannerAccessibilityLabel.hasSuffix("Opens the website."))
    }
```

Add to `ScenarioTests.swift` (inside its `#if DEBUG` class, same helpers as the existing tests; read the existing `make(for:)` first and give it a `planning:` argument): the six new arguments parse (`Scenario.from(arguments: ["-scenario", "plan-results"])`), `usesPlanner` is true for exactly those six and false for the 14 old ones, and one end-to-end test per planning state:

```swift
    func testPlanResultsScenarioLeavesFiveJourneysAndNoActiveJourney() async throws {
        let (model, directory, planning) = try makePlanning(.planResults)
        await Scenario.planResults.apply(to: model, settings: settings, directory: directory, now: Date(), planning: planning)
        guard case .loaded(let journeys, _, _) = model.planState else { return XCTFail("\(model.planState)") }
        XCTAssertEqual(journeys.count, 5)
        XCTAssertEqual(model.phase, .selecting)
    }
    func testPlanNextScenarioShowsTheOffer() async throws {
        let (model, directory, planning) = try makePlanning(.planNext)
        await Scenario.planNext.apply(to: model, settings: settings, directory: directory, now: Date(), planning: planning)
        XCTAssertNotNil(model.nextOffer)
    }
    func testPlanEmptyAndPlanErrorScenarios() async throws {
        let (m1, d1, p1) = try makePlanning(.planEmpty)
        await Scenario.planEmpty.apply(to: m1, settings: settings, directory: d1, now: Date(), planning: p1)
        XCTAssertEqual(m1.planState, .empty)
        let (m2, d2, p2) = try makePlanning(.planError)
        await Scenario.planError.apply(to: m2, settings: settings, directory: d2, now: Date(), planning: p2)
        if case .failed = m2.planState {} else { XCTFail("\(m2.planState)") }
    }
```

with `makePlanning(_ scenario:)` building `DemoPlanning.make(directory:clock:scenario:)` (below) and a `SessionModel` that takes it as `planning:`. Old scenarios keep calling `apply(to:settings:directory:now:)` (the new `planning:` parameter defaults to `PlanningDependencies(planner: nil)`), so the existing tests compile unchanged.

- [ ] **Step 2: run, see fail.** iOS command with `-only-testing:TrainAlarmTests/PlannerFactoryTests -only-testing:TrainAlarmTests/DemoPlannerTests -only-testing:TrainAlarmTests/CreditsTests -only-testing:TrainAlarmTests/ScenarioTests`. Expected missing-symbol errors.

- [ ] **Step 3: implement.** Factory, appended to `PlannerEndpoint.swift`:

```swift
extension PlannerEndpoint {
    /// The planner this endpoint stands for; nil when there is none. The only place the three cases become objects.
    @MainActor
    func makePlanner(directory: StationDirectory, userAgent: String) -> JourneyPlanner? {
        switch self {
        case .custom(let url): return MotisPlanner(baseURL: url, directory: directory, userAgent: userAgent)
        case .unavailable: return nil
        #if DEBUG
        case .publicServer(let url): return MotisPlanner(baseURL: url, directory: directory, userAgent: userAgent)
        case .demo: return DemoPlanner(directory: directory)
        #endif
        }
    }
}
```

`ios/Sources/TrainAlarm/App/Demo/DemoPlanner.swift`:

```swift
#if DEBUG
import Foundation

/// Canned journeys for demo mode and screenshots. Debug builds only; a Release build does not contain this type.
/// Departures are every 30 minutes from the query time; every second journey changes at Peterborough.
struct DemoPlanner: JourneyPlanner {
    enum Mode { case normal, empty, failing }

    let directory: StationDirectory
    var mode: Mode = .normal
    var now: () -> Date = Date.init
    static let changeStation = "PBO"

    func plan(_ query: PlanQuery, page: PageToken?) async throws -> PlanPage {
        switch mode {
        case .failing: throw ProviderError.network("demo planner failure")
        case .empty: return PlanPage(journeys: [], earlierToken: nil, laterToken: nil, skipped: 0)
        case .normal: break
        }
        let effective = page?.query ?? MotisPlanner.resolved(query, now: now())
        let base: Date
        switch effective.when {
        case .now: base = now()
        case .departAt(let d): base = d
        case .arriveBy(let d): base = d.addingTimeInterval(-4 * 3600)
        }
        let offset = page.flatMap { Int($0.cursor.split(separator: ":").last ?? "") } ?? 0
        let journeys = (offset..<(offset + PlanConfig.pageSize)).map { i in
            journey(effective, depart: base.addingTimeInterval(Double(i + 1) * 30 * 60), index: i)
        }
        return PlanPage(journeys: journeys, earlierToken: nil, laterToken: PageToken(cursor: "LATER:\(offset + PlanConfig.pageSize)", query: effective), skipped: 0)
    }

    /// A direct journey, or one with a change at `changeStation` when both ends differ from it.
    func journey(_ q: PlanQuery, depart: Date, index: Int) -> PlannedJourney {
        let id = "demo\(index)"
        if index % 2 == 0 || q.from.id == Self.changeStation || q.to.id == Self.changeStation {
            let leg = TrainLeg(from: q.from.id, to: q.to.id, departure: depart, arrival: depart.addingTimeInterval(263 * 60), operatorName: "LNER", headsign: q.to.name, tripId: id)
            return PlannedJourney(legs: [.train(leg)])!
        }
        let a = TrainLeg(from: q.from.id, to: Self.changeStation, departure: depart, arrival: depart.addingTimeInterval(55 * 60), operatorName: "LNER", headsign: "Peterborough", tripId: id + "a")
        let b = TrainLeg(from: Self.changeStation, to: q.to.id, departure: depart.addingTimeInterval(67 * 60), arrival: depart.addingTimeInterval(290 * 60), operatorName: "LNER", headsign: q.to.name, tripId: id + "b")
        return PlannedJourney(legs: [.train(a), .change(ChangeLeg(from: Self.changeStation, to: Self.changeStation, minutes: 12, kind: .sameStation)), .train(b)])!
    }
}

/// The in-memory stores a demo run starts with, so the Plan screens have something to show.
enum DemoPlanning {
    @MainActor
    static func make(directory: StationDirectory, now: @escaping () -> Date, scenario: Scenario?) -> PlanningDependencies {
        let mode: DemoPlanner.Mode = scenario == .planEmpty ? .empty : scenario == .planError ? .failing : .normal
        let planner = DemoPlanner(directory: directory, mode: mode, now: now)
        let recents = InMemoryRecentSearchStore([StationPair(from: "KGX", to: "PBO"), StationPair(from: "KGX", to: "EDB")])
        let day: TimeInterval = 86_400
        let leg = TrainLeg(from: "KGX", to: "EDB", departure: now().addingTimeInterval(day + 1800), arrival: now().addingTimeInterval(day + 1800 + 263 * 60),
                           operatorName: "LNER", headsign: "Edinburgh", tripId: "demo-saved")
        let saved = InMemorySavedJourneyStore([PlannedJourney(legs: [.train(leg)])!], now: now)
        let past = [
            HistoryEntry(from: "KGX", to: "EDB", departure: now().addingTimeInterval(-3 * day), arrival: now().addingTimeInterval(-3 * day + 263 * 60), changes: 0, completedAt: now().addingTimeInterval(-3 * day + 270 * 60)),
            HistoryEntry(from: "KGX", to: "PBO", departure: now().addingTimeInterval(-9 * day), arrival: now().addingTimeInterval(-9 * day + 55 * 60), changes: 0, completedAt: now().addingTimeInterval(-9 * day + 60 * 60)),
        ]
        return PlanningDependencies(planner: planner, saved: saved, recents: recents, history: InMemoryJourneyHistoryStore(past),
                                    progress: InMemoryPlanProgressStore(now: now))
    }
}
#endif
```

(`InMemoryJourneyHistoryStore(_ items:)` takes the list newest first, as written above.)

`Scenario.swift`: add the six cases (`plan, planResults = "plan-results", planDetail = "plan-detail", planEmpty = "plan-empty", planError = "plan-error", planNext = "plan-next"`), the property, and an early branch **before** the existing `guard self != .home ...` (which runs a KGX to EDB board flow for everything else):

```swift
    var usesPlanner: Bool {
        switch self { case .plan, .planResults, .planDetail, .planEmpty, .planError, .planNext: return true; default: return false }
    }

    @MainActor
    func apply(to model: SessionModel, settings: SettingsStore, directory: StationDirectory, now: Date,
               planning: PlanningDependencies = PlanningDependencies(planner: nil)) async {
        if self == .settings { settings.setDefaultLeadMinutes(Self.settingsLead) }
        if usesPlanner { await applyPlan(to: model, directory: directory, planning: planning); return }
        guard self != .home, self != .settings, ...       // the existing body, unchanged from here
    }

    @MainActor
    private func applyPlan(to model: SessionModel, directory: StationDirectory, planning: PlanningDependencies) async {
        model.setPlanFrom(directory.station(crs: "KGX")); model.setPlanTo(directory.station(crs: "EDB"))
        switch self {
        case .planResults, .planEmpty, .planError: await model.searchPlans()
        case .planDetail:
            await model.searchPlans()
            if case .loaded(let journeys, _, _) = model.planState { model.selectJourney(journeys.first { $0.changes == 1 } ?? journeys.first) }
        case .planNext:
            await model.searchPlans()
            if case .loaded(let journeys, _, _) = model.planState, let j = journeys.first(where: { $0.changes == 1 }), let next = j.nextTrainLegIndex(after: 0) {
                planning.progress.save(PlanProgress(journey: j, nextLegIndex: next))
                model.reloadPlanStores()
            }
        default: break
        }
    }
```

`AppEnvironment.swift`, demo branch (inside `#if DEBUG`): build `let planning = DemoPlanning.make(directory: directory, now: demoClock.now, scenario: scenario)`, then `planning: (scenario?.usesPlanner ?? true) ? planning : PlanningDependencies(planner: nil)` in the `SessionModel(...)` call (so `-demo` with no scenario gets the planner, old named scenarios do not), and pass `planning` into `s.apply(to:settings:directory:now:planning:)`. Real branch:

```swift
        let plannerEndpoint = PlannerEndpoint.resolve(baseURL: PlannerEndpoint.buildBaseURL, isDebug: isDebug, demo: false)
        let planner = plannerEndpoint.makePlanner(
            directory: directory, userAgent: PlannerEndpoint.userAgent(version: PlannerEndpoint.appVersion, contact: PlannerEndpoint.buildContact))
```

and `planning: PlanningDependencies(planner: planner, saved: UserDefaultsSavedJourneyStore(), recents: UserDefaultsRecentSearchStore(), history: UserDefaultsJourneyHistoryStore(), progress: UserDefaultsPlanProgressStore())` in the `SessionModel(...)` call. `isDebug` is the same flag `RttEndpoint.resolve` is called with a few lines above in that function.

`Credits.swift` additions:

```swift
    static let plannerText = "Journey plans: Transitous (MOTIS)"
    static let plannerURL = URL(string: "https://transitous.org/sources")!
    static let plannerAccessibilityLabel = "\(plannerText). Opens the website."
    static let nreText = "Powered by National Rail Enquiries"
    static let plannerPrivacyText = "Journey searches send the two stations and the time to the journey planner; nothing else."
```

`SettingsView.swift` (About section, lines 36-46): after the map credit and before the version line, `if model.hasPlanner { Link(Credits.plannerText, destination: Credits.plannerURL).font(.footnote).underline().foregroundStyle(c.text).accessibilityLabel(Credits.plannerAccessibilityLabel); Text(Credits.nreText).font(.footnote).foregroundStyle(c.text); Text(Credits.plannerPrivacyText).font(.footnote).foregroundStyle(c.muted) }` (the credit shows whenever a planner exists in this build; `model` is already a property of `SettingsView`).

- [ ] **Step 4: run, see pass.** Same command as Step 2. Expected `** TEST SUCCEEDED **`. Then the iOS Release build (section 2) must still say `** BUILD SUCCEEDED **`, which proves nothing outside `#if DEBUG` names `DemoPlanner`, `DemoPlanning`, `.demo` or `.publicServer`; and the strings check from T3 Step 8b.

### T7-Android

- [ ] **Step 5: failing tests.**

`android/app/src/test/java/com/trainalarm/app/planning/PlannerFactoryTest.kt`:

```kotlin
package com.trainalarm.app.planning

import com.trainalarm.app.provider.StationDirectory
import java.io.File
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerFactoryTest {
    private val directory = StationDirectory.parse(File("src/main/assets/stations.json").readText(Charsets.UTF_8))

    @Test fun theResolverResultBecomesThePlanner() {
        assertTrue(PlannerEndpoint.Custom("https://planner.example.com/api/v6").makePlanner(directory, "ua") is MotisPlanner)
        assertTrue(PlannerEndpoint.Public("https://planner.example.com/api/v6").makePlanner(directory, "ua") is MotisPlanner)
        assertNull(PlannerEndpoint.Unavailable.makePlanner(directory, "ua"))
    }
}
```

`android/app/src/testDebug/java/com/trainalarm/app/demo/DemoPlannerTest.kt` mirrors the iOS tests (five journeys from the query time, ascending, at least one with `changes == 1` and one direct, the next page starts later, `Mode.EMPTY` returns no journeys, `Mode.FAILING` throws `ProviderError.Network`), plus the scenario tests (`PLAN_RESULTS` leaves five journeys and phase `Selecting`; `PLAN_NEXT` leaves a `nextOffer`; `PLAN_EMPTY` gives `PlanState.Empty`; `PLAN_ERROR` gives `PlanState.Failed`) added to the existing `ScenarioTest.kt` using its own harness, plus: the 14 old scenarios have `usesPlanner == false`. `CreditsTest.kt` gets the five assertions with `Credits.PLANNER_TEXT`, `PLANNER_URL`, `PLANNER_LABEL`, `NRE_TEXT`, `PLANNER_PRIVACY_TEXT` and the iOS strings.

- [ ] **Step 6: run, see fail**: `--tests "com.trainalarm.app.planning.PlannerFactoryTest" --tests "com.trainalarm.app.CreditsTest"` and the Debug-only `--tests "com.trainalarm.app.demo.DemoPlannerTest" --tests "com.trainalarm.app.demo.ScenarioTest"`.

- [ ] **Step 7: implement.** Factory, appended to `planning/PlannerEndpoint.kt`:

```kotlin
/** The planner this endpoint stands for; null when there is none. */
fun PlannerEndpoint.makePlanner(directory: StationDirectory, userAgent: String): JourneyPlanner? = when (this) {
    is PlannerEndpoint.Custom -> MotisPlanner(baseUrl, directory, userAgent)
    is PlannerEndpoint.Public -> MotisPlanner(baseUrl, directory, userAgent)
    PlannerEndpoint.Unavailable -> null
}
```

`android/app/src/debug/java/com/trainalarm/app/demo/DemoPlanner.kt` (debug source set only, so a release build does not contain it):

```kotlin
package com.trainalarm.app.demo

import com.trainalarm.app.PlanningDependencies
import com.trainalarm.app.planning.*
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import java.time.Instant

/** Canned journeys for demo mode and screenshots. Departures every 30 minutes; every second journey changes at Peterborough. */
class DemoPlanner(
    private val directory: StationDirectory,
    private val mode: Mode = Mode.NORMAL,
    private val now: () -> Instant = { Instant.now() }
) : JourneyPlanner {
    enum class Mode { NORMAL, EMPTY, FAILING }

    override suspend fun plan(query: PlanQuery, page: PageToken?): PlanPage {
        when (mode) {
            Mode.FAILING -> throw ProviderError.Network("demo planner failure")
            Mode.EMPTY -> return PlanPage(emptyList(), null, null, 0)
            Mode.NORMAL -> Unit
        }
        val effective = page?.query ?: MotisPlanner.resolved(query, now())
        val base = when (val t = effective.timing) {
            PlanWhen.Now -> now()
            is PlanWhen.DepartAt -> t.at
            is PlanWhen.ArriveBy -> t.at.minusSeconds(4 * 3600L)
        }
        val offset = page?.cursor?.substringAfterLast(':')?.toIntOrNull() ?: 0
        val journeys = (offset until offset + PlanConfig.PAGE_SIZE).map { i -> journey(effective, base.plusSeconds((i + 1) * 30 * 60L), i) }
        return PlanPage(journeys, null, PageToken("LATER:${offset + PlanConfig.PAGE_SIZE}", effective), 0)
    }

    private fun journey(q: PlanQuery, depart: Instant, index: Int): PlannedJourney {
        val id = "demo$index"
        if (index % 2 == 0 || q.from.id == CHANGE || q.to.id == CHANGE) {
            return PlannedJourney(listOf(PlannedLeg.Train(q.from.id, q.to.id, depart, depart.plusSeconds(263 * 60L), "LNER", q.to.name, id)))
        }
        val a = PlannedLeg.Train(q.from.id, CHANGE, depart, depart.plusSeconds(55 * 60L), "LNER", "Peterborough", id + "a")
        val b = PlannedLeg.Train(CHANGE, q.to.id, depart.plusSeconds(67 * 60L), depart.plusSeconds(290 * 60L), "LNER", q.to.name, id + "b")
        return PlannedJourney(listOf(a, PlannedLeg.Change(CHANGE, CHANGE, 12, ChangeKind.SAME_STATION), b))
    }

    companion object { const val CHANGE = "PBO" }
}

/** The in-memory stores a demo run starts with, so the Plan screens have something to show. */
object DemoPlanning {
    fun make(directory: StationDirectory, now: () -> Instant, scenario: Scenario?): PlanningDependencies {
        val mode = when (scenario) { Scenario.PLAN_EMPTY -> DemoPlanner.Mode.EMPTY; Scenario.PLAN_ERROR -> DemoPlanner.Mode.FAILING; else -> DemoPlanner.Mode.NORMAL }
        val day = 86_400L
        val leg = PlannedLeg.Train("KGX", "EDB", now().plusSeconds(day + 1800), now().plusSeconds(day + 1800 + 263 * 60), "LNER", "Edinburgh", "demo-saved")
        return PlanningDependencies(
            planner = DemoPlanner(directory, mode, now),
            saved = InMemorySavedJourneyStore(listOf(PlannedJourney(listOf(leg))), now),
            recents = InMemoryRecentSearchStore(listOf(StationPair("KGX", "PBO"), StationPair("KGX", "EDB"))),
            history = InMemoryJourneyHistoryStore(listOf(
                HistoryEntry("KGX", "EDB", now().minusSeconds(3 * day), now().minusSeconds(3 * day - 263 * 60), 0, now().minusSeconds(3 * day - 270 * 60)),
                HistoryEntry("KGX", "PBO", now().minusSeconds(9 * day), now().minusSeconds(9 * day - 55 * 60), 0, now().minusSeconds(9 * day - 60 * 60))
            )),
            progress = InMemoryPlanProgressStore(null, now)
        )
    }
}
```

`Scenario.kt` (debug): add `PLAN("plan"), PLAN_RESULTS("plan-results"), PLAN_DETAIL("plan-detail"), PLAN_EMPTY("plan-empty"), PLAN_ERROR("plan-error"), PLAN_NEXT("plan-next")`, `val usesPlanner: Boolean get() = this in setOf(PLAN, PLAN_RESULTS, PLAN_DETAIL, PLAN_EMPTY, PLAN_ERROR, PLAN_NEXT)`, change `apply` to `suspend fun apply(model, settings, directory, now, planning: PlanningDependencies = PlanningDependencies())` with the same early branch before the existing `if (this == HOME || this == SETTINGS) return` (read `apply` at line 35 first: it runs the KGX to EDB board flow for every other scenario), and the same `applyPlan` as iOS (`model.setPlanFrom(directory.station("KGX"))`, `searchPlans()`, `selectJourney(...)`, for `PLAN_NEXT` `planning.progress.save(PlanProgress(j, j.nextTrainLegIndex(0)))` then `model.reloadPlanStores()`).

`DemoEntry.kt` (debug; today it builds `SessionModel(provider, scheduler, directory, location, clock, permissions, settings, scope)` with no planning argument): create `val planning = DemoPlanning.make(directory, { clock.now() }, scenario)` and pass `planning = if (scenario?.usesPlanner ?: true) planning else PlanningDependencies()` into the `SessionModel(...)` call; the returned `DemoSetup` lambda becomes `{ scenario?.apply(model, settings, directory, Instant.now(), planning) }`. The release `DemoEntry` (which returns null) is unchanged, and `DemoPlanner`/`DemoPlanning` do not exist in the release source set.

`AppEnvironment.kt` (real branch, before `val model = SessionModel(...)`):

```kotlin
            val plannerEndpoint = PlannerEndpoint.resolve(BuildConfig.PLANNER_BASE_URL, BuildConfig.DEBUG, PlannerEntry.publicBaseUrl)
            val userAgent = PlannerEndpoint.userAgent(BuildConfig.VERSION_NAME, RttEndpoint.parseBuildValue(BuildConfig.PLANNER_CONTACT, "\$(PLANNER_CONTACT)"))
            val planner = plannerEndpoint.makePlanner(directory, userAgent)
```

and add `planning = PlanningDependencies(planner, KeyValuesSavedJourneyStore(keyValues), KeyValuesRecentSearchStore(keyValues), KeyValuesJourneyHistoryStore(keyValues), KeyValuesPlanProgressStore(keyValues))` to the `SessionModel(...)` call.

`Credits.kt`: `PLANNER_TEXT`, `PLANNER_URL`, `PLANNER_LABEL`, `NRE_TEXT`, `PLANNER_PRIVACY_TEXT` with the iOS strings. `SettingsScreen.kt` (About section, lines 169-171): after the map credit line, `if (model.hasPlanner) { CreditLink(Credits.PLANNER_TEXT, Credits.PLANNER_URL, Credits.PLANNER_LABEL); Text(Credits.NRE_TEXT, fontSize = 13.sp, color = c.text); Text(Credits.PLANNER_PRIVACY_TEXT, fontSize = 13.sp, color = c.muted) }` (check the screen's parameter name for the model first).

- [ ] **Step 8: run, see pass.** Android command with the Step 6 classes, then `./gradlew cleanTestReleaseUnitTest testReleaseUnitTest assembleRelease lint --offline` (proves the release source set builds without `DemoPlanner`) and the strings check from T3 Step 8b. Expected `BUILD SUCCESSFUL`; then `./gradlew --stop`.

- [ ] **Step 9: commit**

```bash
git status --short
git add ios/Sources/TrainAlarm ios/Tests/TrainAlarmTests/Planning ios/Tests/TrainAlarmTests/App/CreditsTests.swift ios/Tests/TrainAlarmTests/App/ScenarioTests.swift \
  android/app/src/main android/app/src/debug android/app/src/test android/app/src/testDebug
git commit -m "Feature: Add the planner factory, the debug-only demo planner, demo scenarios, wiring and credits" -m "The resolver result becomes the planner in one place; Release contains no demo planner or public server address; the old demo scenarios keep no planner." -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## 11. Task T8: iOS UI

**Proves:** A8 on iOS. With a planner, the Plan tab shows the new Plan screen (From/To pickers with predictive and recent stations, When control, results with Earlier/Later, journey detail with Track buttons and Save, Upcoming/Recent/Past lists with Again, the next-train card on the Plan tab and on the ended screen); with no planner the Plan tab is exactly today's `HomeView`. Verified by build, the model tests of T6 (which carry all behaviour), and screenshots (T11). No new navigation state: `AppTab` already has `.plan`, `.journey`, `.settings` (`Navigation.swift` line 4), and **`Navigation.swift` and `NavigationTests` are not touched**.

**Files**
- Create `ios/Sources/TrainAlarm/App/UI/PlanHomeView.swift`, `PlanResultsView.swift`, `JourneyDetailView.swift`, `PlanListsView.swift`, `NextTrainCard.swift`
- Modify `ios/Sources/TrainAlarm/App/UI/StationSearchSheet.swift` (an `onPick` closure and recent stations), `HomeView.swift` (pass `onPick`; make `BoardSection` non-private), `ios/Sources/TrainAlarm/App/RootView.swift` (the `.plan` branch, lines about 53-58), `TrackingView.swift` (`EndedView`, about line 136), `SettingsView.swift` (credits, done in T7)
- Modify `ios/Sources/TrainAlarm/App/SessionModel.swift` (`stationName(_:)`), `ios/Tests/TrainAlarmTests/App/SessionModelPlanTests.swift` (one test)

Read first (real files): `HomeView.swift` (its `stationField`, `BoardSection`, the `.sheet` for `StationSearchSheet`, the `.sheet` that presents `ConfirmSheet` while `model.phase == .confirming`, and the line-32 `.task(id:)` that loads the board whenever `model.from`/`model.to` change), `StationSearchSheet.swift`, `Components.swift`, `RootView.swift`, `TrackingView.swift`. Reuse their tokens (`@Environment(\.colors) c`: `c.bg`, `c.surface`, `c.head`, `c.text`, `c.muted`, `c.accent`), `BigButton(title:style:isEnabled:action:)` (styles seen: `.ghost`), `StateCardView(card:)` with `StateCard(tone:title:detail:)` (tones `.info`, `.warn`, `.error`, `.plain`) and `Pill`. Do not add colours or fonts; a token that does not exist is reported in the final report, not invented.

**Key rule: the Plan screen never calls `model.selectFrom`/`selectTo`.** It uses `setPlanFrom`/`setPlanTo` only, so the `.task(id:)` board load of `HomeView` is not triggered by planning. The live board appears only when the user taps "Live departures" (`model.showLiveDepartures()`), which is the one place the plan pair is copied into the board pair; the Plan screen then embeds `BoardSection` (made `internal` by removing `private` in `HomeView.swift:81`; it already takes `@Bindable var model: SessionModel`) below the buttons whenever `model.board != .idle`.

- [ ] **Step 1: failing test** for the helper the views need, appended to `SessionModelPlanTests`:

```swift
    func testStationNameFallsBackToTheCode() {
        XCTAssertEqual(model.stationName("WAT"), directory.station(crs: "WAT")?.name)
        XCTAssertEqual(model.stationName("ZZZ"), "ZZZ")
    }
```

and one for the recent-search tap:

```swift
    func testUsePairFillsTheStationsAndKeepsTheTime() {
        model.setPlanWhen(.departAt(legA.departure))
        model.usePair(StationPair(from: "RDG", to: "PAD"))
        XCTAssertEqual(model.planFrom?.id, "RDG"); XCTAssertEqual(model.planTo?.id, "PAD")
        XCTAssertEqual(model.planWhen, .departAt(legA.departure))
    }
```

Implement in `SessionModel.swift`: `func stationName(_ crs: String) -> String { directory.station(crs: crs)?.name ?? crs }` and `func usePair(_ pair: StationPair) { planFrom = directory.station(crs: pair.from); planTo = directory.station(crs: pair.to); invalidatePlans() }`. Run `-only-testing:TrainAlarmTests/SessionModelPlanTests`; expected failure first (`value of type 'SessionModel' has no member 'stationName'`), then success.

- [ ] **Step 2: `StationSearchSheet`.** New signature `StationSearchSheet(model:title:prompt:onPick:)`. `HomeView` passes `onPick: { station in field == .from ? model.selectFrom(station) : model.selectTo(station) }` with the same title and prompt strings as today ("From"/"To", "Where are you now?"/"Where are you going?"), so its behaviour is unchanged. Blank query: instead of the "Type a station name" overlay, list `model.recentStations` under a "Recent" header when there are any (the overlay stays when there are none). Each row shows the name and the CRS in the muted colour (`Text(station.id)`), which is the spec's "CRS code shown". The list is already ranked and capped at 12 by T1.

```swift
struct StationSearchSheet: View {
    @Bindable var model: SessionModel
    let title: String
    let prompt: String
    let onPick: (Station) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.colors) private var c
    @State private var query = ""

    var body: some View {
        let results = query.isEmpty ? model.recentStations : model.search(query)
        NavigationStack {
            List {
                if query.isEmpty && !results.isEmpty { Text("Recent").font(.footnote.bold()).foregroundStyle(c.muted).listRowBackground(c.bg) }
                ForEach(results) { station in
                    Button { onPick(station); dismiss() } label: {
                        HStack { Text(station.name); Spacer(); Text(station.id).font(.footnote.monospaced()).foregroundStyle(c.muted) }
                    }
                    .foregroundStyle(c.head)
                    .listRowBackground(c.surface)
                    .accessibilityLabel("\(station.name), \(station.id)")
                }
            }
            .scrollContentBackground(.hidden)
            .background(c.bg)
            .searchable(text: $query, prompt: prompt)
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .overlay {
                if query.isEmpty && results.isEmpty { Text("Type a station name").foregroundStyle(c.muted) }
                else if !query.isEmpty && results.isEmpty { Text("No station called that").foregroundStyle(c.muted) }
            }
        }
        .presentationBackground(c.bg)
    }
}
```

- [ ] **Step 3: `PlanHomeView`** (the screen the `.plan` tab shows when `model.hasPlanner`):

```swift
import SwiftUI

struct PlanHomeView: View {
    @Bindable var model: SessionModel
    let isDemo: Bool
    @Environment(\.colors) private var c
    @State private var picking: Field?
    @State private var showWhenSheet = false
    enum Field: Identifiable { case from, to; var id: Self { self } }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack { Text("Plan").font(.title2.bold()).foregroundStyle(c.head); if isDemo { Pill(text: "Demo data") } }
                if let offer = model.nextOffer { NextTrainCard(model: model, offer: offer) }
                if let journey = model.selectedJourney {
                    JourneyDetailView(model: model, journey: journey)
                } else {
                    searchCard
                    if model.planState != .idle { PlanResultsView(model: model) } else { PlanListsView(model: model) }
                    liveDepartures
                }
            }
            .padding(18)
        }
        .background(c.bg.ignoresSafeArea())
        .onAppear { model.reloadPlanStores() }
        .onDisappear { model.leavePlanScreen() }
        .sheet(item: $picking) { field in
            StationSearchSheet(model: model, title: field == .from ? "From" : "To",
                               prompt: field == .from ? "Where are you now?" : "Where are you going?") { station in
                if field == .from { model.setPlanFrom(station) } else { model.setPlanTo(station) }
            }
        }
        .sheet(isPresented: $showWhenSheet) { WhenSheet(model: model) }
        .sheet(isPresented: Binding(get: { model.phase == .confirming }, set: { if !$0 { model.backToSelecting() } })) {
            ConfirmSheet(model: model)
        }
    }

    private var searchCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            stationRow("From", model.planFrom) { picking = .from }
            stationRow("To", model.planTo) { picking = .to }
            HStack {
                Button { model.swapPlanStations() } label: { Label("Swap", systemImage: "arrow.up.arrow.down") }
                    .accessibilityLabel("Swap From and To")
                Spacer()
                Button(PlanText.whenLabel(model.planWhen)) { showWhenSheet = true }
            }
            .font(.footnote).foregroundStyle(c.text)
            BigButton(title: "Search", isEnabled: model.canSearchPlans) { Task { await model.searchPlans() } }
        }
        .padding(16)
        .background(c.surface, in: RoundedRectangle(cornerRadius: 18))
    }

    private func stationRow(_ title: String, _ station: Station?, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack { Text(title).foregroundStyle(c.muted); Spacer(); Text(station?.name ?? "Choose a station").foregroundStyle(c.head) }
        }
        .accessibilityLabel("\(title), \(station?.name ?? "not chosen")")
    }

    @ViewBuilder private var liveDepartures: some View {
        if model.planFrom != nil && model.planTo != nil {
            BigButton(title: "Live departures", style: .ghost) { Task { await model.showLiveDepartures() } }
        }
        if model.board != .idle { BoardSection(model: model) }
    }
}

/// Now, Leave at, Arrive by. The date picker is bounded by `PlanConfig.maxDaysAhead` and shows London time.
private struct WhenSheet: View {
    @Bindable var model: SessionModel
    @Environment(\.dismiss) private var dismiss
    @State private var mode = 0
    @State private var date = Date()

    var body: some View {
        NavigationStack {
            Form {
                Picker("When", selection: $mode) { Text("Now").tag(0); Text("Leave at").tag(1); Text("Arrive by").tag(2) }.pickerStyle(.segmented)
                if mode != 0 {
                    DatePicker("Date and time", selection: $date, in: Date()...Date().addingTimeInterval(Double(PlanConfig.maxDaysAhead) * 86_400),
                               displayedComponents: [.date, .hourAndMinute])
                        .environment(\.timeZone, LondonTime.zone)
                }
            }
            .navigationTitle("When").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { apply(); dismiss() } } }
        }
        .presentationDetents([.medium])
        .onAppear {
            switch model.planWhen { case .now: mode = 0; case .departAt(let d): mode = 1; date = d; case .arriveBy(let d): mode = 2; date = d }
        }
    }
    private func apply() { model.setPlanWhen(mode == 0 ? .now : mode == 1 ? .departAt(date) : .arriveBy(date)) }
}
```

(Check the real `Pill` and `BigButton` initialiser labels in `Components.swift` and adjust the two call sites; the structure does not change.)

- [ ] **Step 4: results, detail, lists, card.** `PlanResultsView`: `switch model.planState`: `.loading` gives a `ProgressView`; `.loaded(journeys, earlier, later)` gives an "Earlier" ghost button (when `earlier != nil`, disabled while `model.isPagingPlans`), one `Button { model.selectJourney(j) }` row per journey (`Text(PlanText.clock(j.departure))` to `PlanText.clock(j.arrival)` in a monospaced-digit font, the duration, `PlanText.changesLabel(j.changes)`, `PlanText.operatorsLabel(j.trainLegs.map(\.operatorName))`, one combined `.accessibilityElement(children: .ignore)` with `.accessibilityLabel(PlanText.journeySummary(j))`) and a "Later" button; `.empty` gives a `StateCardView(card: StateCard(tone: .plain, title: "No journeys", detail: PlanText.emptyMessage(horizonExceeded: PlanText.exceedsHorizon(model.planWhen, now: Date()))))`; `.failed(let text)` and `.rateLimited` give a `.error`/`.warn` card plus `BigButton(title: PlanText.liveInstead, style: .ghost) { Task { await model.showLiveDepartures() } }`. `JourneyDetailView`: a "Back" button (`model.selectJourney(nil)`), one block per leg (train: times, `model.stationName(from)` to `model.stationName(to)`, operator, `Towards <headsign>`, and `BigButton(title: PlanText.trackButtonLabel(from:to:))` that calls `Task { await model.trackLeg(journey, legIndex: i) }`; change: `PlanText.changeRowLabel(leg, fromName:, toName:)`), `model.matchMessage` as an inline `StateCardView`, and a Save/Saved toggle (`model.saved.contains { $0.id == journey.id }`, then `model.save`/`model.unsave`). The Track button is disabled and shows the day (`TimeText.dateLabel(for:now:)`) with the `legNotToday` caption when `!LondonTime.sameDay(leg.departure, Date())`, and is disabled while cooling down; wrap the button block in `TimelineView(.periodic(from: .now, by: 1)) { ctx in ... model.canTrackLeg(now: ctx.date) ... }` so it re-enables itself. `PlanListsView`: sections "Upcoming" (`model.saved`, tap selects the journey, swipe or a "Remove" button calls `unsave`), "Recent searches" (`model.recents`, tap calls `model.usePair(pair)`, labels use `model.stationName`; `usePair` is added in Step 1), "Past journeys" (`model.history`, newest first, each with date label, `from` to `to`, and an **Again** button calling `model.again(entry)`). `NextTrainCard(model:offer:)`:

```swift
struct NextTrainCard: View {
    let model: SessionModel
    let offer: PlanOffer
    @Environment(\.colors) private var c

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            VStack(alignment: .leading, spacing: 8) {
                StateCardView(card: StateCard(tone: .info, title: "Next train",
                                              detail: PlanText.nextTrain(to: model.stationName(offer.to), at: offer.departure, platform: offer.platform)))
                if let message = model.matchMessage { Text(message).font(.footnote).foregroundStyle(c.text) }
                BigButton(title: "Track next train", isEnabled: model.canTrackLeg(now: context.date)) { Task { await model.trackNextOffer() } }
                BigButton(title: "Dismiss", style: .ghost) { model.dismissOffer() }
            }
        }
    }
}
```

- [ ] **Step 5: wire the screens.** `RootView.swift` `.plan` branch:

```swift
        case .plan:
            if environment.model.phase.hasActiveJourney {
                JourneyRunningView { environment.navigation.select(.journey) }
            } else if environment.model.hasPlanner {
                PlanHomeView(model: environment.model, isDemo: environment.isDemo)
            } else {
                HomeView(model: environment.model, liveDataSetUp: environment.liveDataSetUp, isDemo: environment.isDemo)
            }
```

`EndedView` (`TrackingView.swift` about line 136): above the "Back to start" button add `if reason == .arrived, let offer = model.nextOffer { NextTrainCard(model: model, offer: offer) }`; the card's Track button works from the ended screen because `trackNextOffer()` calls `returnHome()` itself and the offer survives it.

- [ ] **Step 6: build and test.** `xcodegen generate` then the full iOS unit run (`xcodebuild test ... -scheme TrainAlarm -destination "platform=iOS Simulator,name=iPhone 17"`). Expected `** TEST SUCCEEDED **`, and the iOS Release build command from section 2 still `** BUILD SUCCEEDED **`.

- [ ] **Step 7: commit**

```bash
git status --short
git add ios/Sources/TrainAlarm/App ios/Tests/TrainAlarmTests
git commit -m "Feature: Add the Plan screen, results, journey detail and next-train card on iOS" -m "Built on the SessionModel plan flow; the Plan tab shows today's Home when no planner exists, and the Plan screen never touches the live-board pair." -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## 12. Task T9: Android UI

**Proves:** A8 on Android, with the pickers and the UTC-midnight trap handled. Verified by unit tests of the pure conversion and the selectable-day bound, the model tests, build and lint, and (T11) a screenshot **only if an emulator runs**; otherwise Android UI is "not seen". `Navigation.kt` is **not changed** (`AppTab` already has `PLAN`, `JOURNEY`, `SETTINGS`); the Plan tab content is chosen in `RootScreen.kt` (the `AppTab.PLAN ->` branch at lines about 54-56).

**Files**
- Create `android/app/src/main/java/com/trainalarm/app/ui/PlanHomeScreen.kt`, `PlanResultsScreen.kt`, `JourneyDetailScreen.kt`, `PlanListsScreen.kt`, `NextTrainCard.kt`
- Modify `ui/StationSearchSheet.kt` (`onPick`, recents, remove `results.take(30)`), `ui/HomeScreen.kt` (pass `onPick`; make `BoardSection` non-private), `ui/RootScreen.kt`, `ui/TrackingScreen.kt` (`EndedScreen`), `ui/SettingsScreen.kt` (credits, done in T7)
- Modify `android/app/src/main/java/com/trainalarm/app/planning/LondonTime.kt` (`pickerInstant`, `isSelectablePickerDay`), `android/app/src/main/java/com/trainalarm/app/SessionModel.kt` (`stationName`)
- Create `android/app/src/test/java/com/trainalarm/app/planning/LondonTimePickerTest.kt`; modify `SessionModelPlanTest.kt` (one test)

The trap: Material 3 `DatePicker` returns `selectedDateMillis` as UTC midnight of the chosen day. Used directly as an instant it puts the chosen day at 00:00 UTC (01:00 BST). The conversion takes the UTC calendar date, adds the `TimePicker` hour and minute, and reads that wall-clock time in London.

- [ ] **Step 1: failing tests.** `LondonTimePickerTest.kt`:

```kotlin
package com.trainalarm.app.planning

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LondonTimePickerTest {
    private fun millis(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun winterIsTheSameWallClock() =
        assertEquals(Instant.parse("2026-12-23T08:30:00Z"), LondonTime.pickerInstant(millis("2026-12-23T00:00:00Z"), 8, 30))
    @Test fun summerSubtractsTheBstHour() =
        assertEquals(Instant.parse("2026-07-01T07:30:00Z"), LondonTime.pickerInstant(millis("2026-07-01T00:00:00Z"), 8, 30))
    @Test fun theSpringForwardGapMovesForward() =
        assertEquals(Instant.parse("2027-03-28T01:30:00Z"), LondonTime.pickerInstant(millis("2027-03-28T00:00:00Z"), 1, 30))
    @Test fun theAutumnOverlapTakesTheFirstOccurrence() =
        assertEquals(Instant.parse("2026-10-25T00:30:00Z"), LondonTime.pickerInstant(millis("2026-10-25T00:00:00Z"), 1, 30))
    @Test fun lateEveningStaysOnTheChosenDay() =
        assertEquals(Instant.parse("2026-07-01T22:45:00Z"), LondonTime.pickerInstant(millis("2026-07-01T00:00:00Z"), 23, 45))

    @Test fun onlyDaysFromTodayToTheHorizonAreSelectable() {
        val today = LocalDate.of(2026, 12, 21)
        fun selectable(day: LocalDate) = LondonTime.isSelectablePickerDay(day.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(), today)
        assertFalse(selectable(today.minusDays(1)))
        assertTrue(selectable(today))
        assertTrue(selectable(today.plusDays(PlanConfig.MAX_DAYS_AHEAD.toLong())))
        assertFalse(selectable(today.plusDays(PlanConfig.MAX_DAYS_AHEAD + 1L)))
    }
}
```

Append to `SessionModelPlanTest` the Android twins of the iOS `stationName` and `usePair` tests (`fun usePair(pair: StationPair)` is added to the Android model the same way): `assertEquals(directory.station("WAT")?.name, model.stationName("WAT")); assertEquals("ZZZ", model.stationName("ZZZ"))`.

- [ ] **Step 2: run, see fail** (`--tests "com.trainalarm.app.planning.LondonTimePickerTest" --tests "com.trainalarm.app.SessionModelPlanTest"`; `Unresolved reference: pickerInstant`).

- [ ] **Step 3: implement.** Add to `LondonTime`:

```kotlin
    /** The date picker's UTC-midnight millis plus a time picker's hour and minute, read as London wall-clock time. */
    fun pickerInstant(dateMillisUtc: Long, hour: Int, minute: Int): Instant {
        val date = Instant.ofEpochMilli(dateMillisUtc).atZone(java.time.ZoneOffset.UTC).toLocalDate()
        return LocalDateTime.of(date, java.time.LocalTime.of(hour, minute)).atZone(zone).toInstant()
    }

    /** Whether the picker's UTC-midnight day is today (London) or up to `PlanConfig.MAX_DAYS_AHEAD` days after it. */
    fun isSelectablePickerDay(dateMillisUtc: Long, today: LocalDate): Boolean {
        val day = Instant.ofEpochMilli(dateMillisUtc).atZone(java.time.ZoneOffset.UTC).toLocalDate()
        return !day.isBefore(today) && !day.isAfter(today.plusDays(PlanConfig.MAX_DAYS_AHEAD.toLong()))
    }
```

and `fun stationName(crs: String): String = directory.station(crs)?.name ?: crs` on `SessionModel`. The Gap case reads: 01:30 on 28 March 2027 does not exist; `atZone` moves it to 02:30 BST, which is 01:30Z, the value the iOS `LondonTimeTests` also pins.

- [ ] **Step 4: run, see pass.**

- [ ] **Step 5: the screens.** Same structure and rules as T8, in Compose: `PlanHomeScreen(model, isDemo)` (title row, `NextTrainCard` when `model.nextOffer != null`, the search card or `JourneyDetailScreen` when `model.selectedJourney != null`, `PlanResultsScreen` or `PlanListsScreen`, the "Live departures" button and `BoardSection(model)` when `model.board !is BoardState.Idle`), `DisposableEffect(Unit) { model.reloadPlanStores(); onDispose { model.leavePlanScreen() } }`, the existing confirm sheet presented while `model.phase == SessionPhase.Confirming` (copy from `HomeScreen`). It uses `model.setPlanFrom/To`, never `selectFrom/To`, so `HomeScreen.kt:52`'s `LaunchedEffect(model.from?.id, model.to?.id) { model.loadBoard() }` is not triggered. `StationSearchSheet(model, title, prompt, onPick, onDismiss)`: the blank-query branch lists `model.recentStations` under a "Recent" label, rows show the name and the CRS, and `items(results.take(30)...)` becomes `items(results, ...)`. When picker (file-level `@OptIn(ExperimentalMaterial3Api::class)`; the repo's Material3 is 1.3.0 from BOM 2024.09.02, which has `DatePickerDialog`, `rememberDatePickerState(selectableDates = ...)`, `TimePicker` and `rememberTimePickerState(is24Hour = true)`; there is no material3 `TimePickerDialog` in 1.3.0, so the time picker is wrapped in an `AlertDialog`):

```kotlin
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WhenDialogs(model: SessionModel, showDate: Boolean, showTime: Boolean, onDate: (Boolean) -> Unit, onTime: (Boolean) -> Unit, arriveBy: Boolean) {
    val today = LondonTime.dayOf(Instant.now())
    val dateState = rememberDatePickerState(selectableDates = object : SelectableDates {
        override fun isSelectableDate(utcTimeMillis: Long) = LondonTime.isSelectablePickerDay(utcTimeMillis, today)
    })
    val timeState = rememberTimePickerState(is24Hour = true)
    if (showDate) DatePickerDialog(onDismissRequest = { onDate(false) },
        confirmButton = { TextButton(onClick = { onDate(false); onTime(true) }, enabled = dateState.selectedDateMillis != null) { Text("Next") } }) { DatePicker(dateState) }
    if (showTime) AlertDialog(onDismissRequest = { onTime(false) }, text = { TimePicker(timeState) },
        confirmButton = {
            TextButton(onClick = {
                val millis = dateState.selectedDateMillis ?: return@TextButton
                val at = LondonTime.pickerInstant(millis, timeState.hour, timeState.minute)
                model.setPlanWhen(if (arriveBy) PlanWhen.ArriveBy(at) else PlanWhen.DepartAt(at))
                onTime(false)
            }) { Text("Done") }
        })
}
```

Cooldown re-enable: `var now by remember { mutableStateOf(Instant.now()) }; LaunchedEffect(Unit) { while (true) { delay(1000); now = Instant.now() } }` and `enabled = model.canTrackLeg(now)` on each Track button and the offer's Track button. Semantics: `Modifier.semantics(mergeDescendants = true) { contentDescription = PlanText.journeySummary(journey) }` on each result row. `RootScreen.kt`:

```kotlin
                            AppTab.PLAN ->
                                if (phase.hasActiveJourney) JourneyRunningScreen { navigation.select(AppTab.JOURNEY) }
                                else if (environment.model.hasPlanner) PlanHomeScreen(environment.model, environment.isDemo)
                                else HomeScreen(environment.model, environment.liveDataSetUp, environment.isDemo)
```

`EndedScreen` (`TrackingScreen.kt`, about line 156) shows `NextTrainCard(model, offer)` above the "Back to start" button when `reason == EndReason.ARRIVED && model.nextOffer != null`.

- [ ] **Step 6: build, test, lint.** `./gradlew cleanTestDebugUnitTest testDebugUnitTest cleanTestReleaseUnitTest testReleaseUnitTest lint assembleDebug assembleRelease --offline`, expected `BUILD SUCCESSFUL`; then `./gradlew --stop`.

- [ ] **Step 7: commit**

```bash
git status --short
git add android/app/src
git commit -m "Feature: Add the Plan screen, results, journey detail and next-train card on Android" -m "Material 3 pickers converted from UTC midnight to London time; the Plan tab shows today's Home when no planner exists." -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## 13. Task T10: docs, and Task T11: screenshots and final verification

### T10: docs (the plan's final documentation task)

**Files to modify or create** (read each first; change only what is stale or new):
- `README.md` (feature list and the config section: the planner, `PLANNER_BASE_URL`/`planner.baseUrl`, no secrets).
- Stale `.ai/` docs: `.ai/architecture.md` (the `planning` layer, `StationRanker` in `Providers/`), `.ai/testing-guide.md` (new test counts after the final run, the Release-only checks, the fixture `--check`), and any other `.ai/*.md` a grep for "Stage 4b", "route search", "planner" or "search(" finds stale.
- `docs/spec.md` (the 4b row and a pointer to the route-search design; section 8 must say what is verified and what is not).
- `docs/release-prep.md` (Release has no planner until a self-hosted `PLANNER_BASE_URL` is set; how to set it on each platform; the Release string check).
- `docs/store-prep.md` (the privacy policy draft, App Privacy and Data Safety answers: the planner receives two stations' coordinates, a date and a time, never the device position; Transitous and NRE credit).
- `docs/needs-xavier.md` (written permission or a self-hosted server for the public Transitous terms; the `PLANNER_CONTACT` value for the User-Agent; the decision to self-host).
- `docs/known-minors.md` (anything found while building).
- New `docs/device-test-route-search.md` (a phone run sheet, every row marked NOT RUN: search and results, track a leg, the 20 s cooldown after a failed match, next-train card on the ended screen and on the Plan tab, kill and resume mid-plan, a UID-route result against live RTT, Android UI).
- `docs/route-search-data-sources.md` (mark the decision as implemented), `ios/CLAUDE.md` and `android/CLAUDE.md` (the planner config lines only).
- `CHANGELOG.md`: **only if it exists**; it does not exist in the repo today, so do not create it.

- [ ] **Step 1:** edit each file; every claim about behaviour names what verified it (a test name, a build, or "NOT seen on a device").
- [ ] **Step 2:** `git diff --stat` shows only the files above; read the diff once.
- [ ] **Step 3: commit**

```bash
git status --short
git add README.md .ai docs ios/CLAUDE.md android/CLAUDE.md
git commit -m "Docs: Record route search in the README, architecture, testing guide, release and store notes" -m "States what was verified and what still needs a phone run or Xavier's decision; adds the device run sheet." -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

### T11: screenshots and final verification

**Files:** modify `tools/screenshots/ios.sh` and `tools/screenshots/android.sh` (add the six new scenario names to the default `SCENARIOS` list and update the header comments: "all 14 scenarios" becomes "all 20", the iOS image count and the Android count); new `docs/ui-screenshots/ios/plan-light.png`, `plan-dark.png`, `plan-results-*.png`, `plan-detail-*.png`, `plan-empty-*.png`, `plan-error-*.png`, `plan-next-*.png` (12 files, committed like the existing ones). No existing PNG is rewritten.

- [ ] **Step 1: iOS screenshots, new scenarios only.** The script takes a subset through `SCENARIOS` (its header documents this), so the 30 existing PNGs are not touched:

```bash
SCENARIOS="plan plan-results plan-detail plan-empty plan-error plan-next" tools/screenshots/ios.sh
git status --short docs/ui-screenshots
```

Expected: exactly twelve new untracked `plan*-light.png`/`-dark.png` files and no modified existing PNG. The script already builds into a temp dir (`BUILD="$(mktemp -d)"`), not into the repo. Open each PNG with the Read tool. Acceptance: `plan` shows the From/To card, a Recent searches list, one Upcoming journey and two Past journeys with Again; `plan-results` five rows with times, duration, changes and operator; `plan-detail` a change journey with two Track buttons and a change row; `plan-empty` the empty card; `plan-error` the failure card with "Show live departures instead"; `plan-next` the next-train card above the form; no text cut off in either theme; and (compare with the committed PNGs) the old `home`, `board`, `confirm` and `tracking` screens look unchanged, which they must because their scenarios keep a nil planner.
- [ ] **Step 2: Android screenshots.** Check `emulator -list-avds` and `adb devices`. If an emulator is available run `SCENARIOS="plan plan-results plan-detail plan-empty plan-error plan-next" tools/screenshots/android.sh` (the script has **never been run**; expect to fix it) and read the PNGs as above. If none runs, write "Android UI: not seen" in `docs/known-minors.md` and in the final report; do not claim it.
- [ ] **Step 3: the full local gate.** One platform at a time, never in parallel (commands as dry-run in section 14):

```bash
# Python tools
python3 -m unittest discover -s tools/proxy -p "test_*.py"
python3 -I tools/map/sync_styles.py --check
python3 -I -m unittest discover -s tools/map -p "test_*.py"
python3 -m unittest discover -s tools/stations -p "test_*.py"
tools/fixtures/sync_planner.sh --check
# iOS (regenerate first; one full run; then the Release build; then the string check)
cd ios && xcodegen generate && xcodebuild test -scheme TrainAlarm -destination "platform=iOS Simulator,name=iPhone 17" && cd ..
# Android (clean tasks so the run is fresh; Release unit tests only run through the Release tasks; then stop the daemon)
find android/app/build -name "* [0-9]*" -prune -exec rm -rf {} +
cd android && ./gradlew cleanTestDebugUnitTest testDebugUnitTest cleanTestReleaseUnitTest testReleaseUnitTest lint assembleDebug assembleRelease --offline; ./gradlew --stop; cd ..
```

plus the iOS Release build command from section 2 and the two `strings ... | grep -c "api.transitous.org"` checks from T3 Step 8b (expect `0` for both). Expected: every command succeeds; copy the totals ("Executed N tests, with 0 failures") into the PR description, not into a file.
- [ ] **Step 4: the manual live gate (not part of CI, network).** `python3 -I tools/planner/probe.py check` is run by Xavier or by the coordinator when allowed; a failure means the MOTIS response shape drifted and `tools/fixtures/planner` must be refreshed through the probe, then `tools/fixtures/sync_planner.sh` and the T2 tests re-run.
- [ ] **Step 5: commit the script and screenshot changes**

```bash
git status --short
git add tools/screenshots/ios.sh tools/screenshots/android.sh docs/ui-screenshots/ios/plan*.png
git commit -m "Chore: Add the route-search scenarios to the screenshot scripts and commit their iOS images" -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

- [ ] **Step 6: stop.** Constraints (a) and (b) in section 2 apply: do not present the finishing-branch options menu and do not push. Report to the coordinator, who runs Step 12 of `gl-starting-a-feature` (verify) and Step 13 (delete spec and plan, squash, push, open the PR).

---

## 14. Dry-run results (2026-12-21, real repo, nothing tracked was changed)

| Command | Result |
|---|---|
| `cd ios && xcodegen generate` | OK (creates the gitignored `TrainAlarm.xcodeproj`) |
| `xcodebuild test -scheme TrainAlarm -destination "platform=iOS Simulator,name=iPhone 17" -only-testing:TrainAlarmTests/TimeTextTests` | `Executed 9 tests, with 0 failures`, `** TEST SUCCEEDED **`, about 75 s |
| iOS Release build (`-configuration Release -sdk iphonesimulator -derivedDataPath <scratchpad>/dd-release CODE_SIGNING_ALLOWED=NO build`) | `** BUILD SUCCEEDED **` |
| `./gradlew cleanTestDebugUnitTest testDebugUnitTest --tests "com.trainalarm.app.TimeTextTest" --offline` | `BUILD SUCCESSFUL`, about 15 s |
| `./gradlew cleanTestReleaseUnitTest testReleaseUnitTest --tests "com.trainalarm.app.TimeTextTest" lint assembleDebug assembleRelease --offline` | `BUILD SUCCESSFUL`; then `./gradlew --stop` |
| `python3 -m unittest discover -s tools/proxy -p "test_*.py"` | 98 tests OK |
| `python3 -I tools/map/sync_styles.py --check` | OK |
| `python3 -I -m unittest discover -s tools/map -p "test_*.py"` | OK |
| `python3 -m unittest discover -s tools/stations -p "test_*.py"` | OK |
| `strings <scratchpad>/dd-release/.../TrainAlarm.app/TrainAlarm | grep -c "api.transitous.org"` (the T3 Step 8b check, run on the pre-change Release build to prove the command works) | `0` |
| `unzip` of `classes*.dex` from `android/app/build/outputs/apk/release/app-release-unsigned.apk` into the scratchpad, then `strings | grep -c "api.transitous.org"` (same purpose) | `0` |
| `python3 -I tools/planner/probe.py check` | NOT RUN (network; a manual gate) |
| Android emulator availability | NOT CHECKED |

The spec and `tools/planner/probe.py` were updated by the coordinator after this dry run (positive rail-mode list; match budget); no command in this plan depends on that change except `probe.py check`, which was not run.

Problems met: stray iCloud duplicates (`* 2*`) inside `android/app/build` made the first Gradle attempt unreliable; deleting only those with `find app/build -name "* [0-9]*" -prune -exec rm -rf {} +` fixed it (the folder is untracked and gitignored). Plain `--tests` on the plain `test` task fails; use `testDebugUnitTest`/`testReleaseUnitTest` with the clean tasks, as above. The ranker and mapper expectations in T1 and T2 were generated by Python prototypes run over `data/stations.json` and the seven fixtures (0 skipped itineraries), not typed from memory.

---

## 15. Open questions found while planning

1. **Resolved in the spec, kept here for the record.** Spec A4's original "one board call" could not verify the arrival, because RTT board rows carry only the boarding stop (`RttMapper.serviceSummary`). The plan and the updated spec agree: UID details, one board, up to 3 verifying `serviceDetails`, at most 5 RTT calls (typically 2 to 3), a 20 s Track cooldown after a failed or rate-limited match (longer with `Retry-After`), and the UID route skipped for the session after a 404.
2. The rail-leg rule is now a positive mode list in the spec and in `tools/planner/probe.py` (RAIL, HIGHSPEED_RAIL, LONG_DISTANCE, NIGHT_RAIL, REGIONAL_FAST_RAIL, REGIONAL_RAIL, SUBURBAN, plus `stopCode` on both ends). Only LONG_DISTANCE and REGIONAL_RAIL appear in the recorded fixtures; the others are unverified offline because the MOTIS OpenAPI file is not in the repo.
3. `ios/CLAUDE.md` and `android/CLAUDE.md` do not contain the "never build inside the repo directory" rule. It lives in `docs/fast-track-resume.md` (line 20), `docs/field-test.md` and `docs/release-prep.md`. The plan follows it anyway.
4. The next-train card's platform needs an RTT lookup after the previous leg arrives. It is best effort, capped (UID route plus one board candidate), skipped while cooling down, and a rate limit during it starts the cooldown.
5. Ranking ties go to the shorter name, so the old search test that expects `["Cross Gates","Gerrards Cross","Waltham Cross"]` becomes `["Cross Gates","Waltham Cross","Gerrards Cross"]` (T1, both platforms).
6. Platform asymmetry in compile-out. iOS: the `.publicServer` and `.demo` cases, `publicBaseURL`, `DemoPlanner` and `DemoPlanning` are inside `#if DEBUG`, so they are not in a Release binary. Android: the public URL string lives only in the debug `PlannerEntry`; `DemoPlanner` and `DemoPlanning` live only in the debug source set; the `PlannerEndpoint.Public` and `makePlanner` code exists in every build but holds no address. The `strings | grep api.transitous.org` check (T3 Step 8b, T11) is the proof on both. The Android resolver therefore has an extra `publicBaseUrl` parameter and no `Demo` case.
7. Both fallbacks are implemented: a failed search offers "Show live departures instead" (`showLiveDepartures()`), and with no planner at all there is no Plan screen and the Plan tab is today's Home.
8. Naming: the query's time field is `when` in Swift and `timing` in Kotlin (`when` is a Kotlin keyword).
9. Release has no planner until `PLANNER_BASE_URL` / `planner.baseUrl` names a server Xavier controls or has written permission for (Transitous terms). The User-Agent contact stays blank until Xavier supplies one. Both are listed for `docs/needs-xavier.md`.
10. Leg matching is verified with **built service rows** (`PlanServices`), not through the real `RttMapper` fixtures, and whether a planner trip UID equals an RTT identity can only be proven against live RTT (device sheet row).
11. Foundation's own gap and overlap handling in `Calendar` is unverified; `LondonTime.date` is written with `secondsFromGMT(for:)` so it does not depend on it, and `LondonTimeTests` (same four rows as Android) is the proof.
12. HTTP timeouts differ: iOS `MotisPlanner` 20 s, Android `HttpUrlConnectionTransport` 10 s (its existing default, not changed).
13. T8 and T9 give full structure, the main views in code (iOS `PlanHomeView`, `WhenSheet`, `NextTrainCard`, `StationSearchSheet`; Android `WhenDialogs`, the resolver, `RootScreen` branch) and rules for the rest, but the secondary views (results rows, detail, lists) are described rather than pasted because they depend on tokens and component initialisers that must be read at implementation time (`Pill`, `BigButton` labels). Any token that does not exist is reported, not invented.
14. Some Kotlin names in T6 and T7 come from T2 and T4 and must be grepped before pasting: `PlanConfig.MAX_DAYS_AHEAD` / `PAGE_SIZE`, `ChangeKind.SAME_STATION/TUBE/WALK`, `PlannedJourney.changes/trainLegs/nextTrainLegIndex`, and whether `Journey` and `Service` are data classes with `copy` (the T6 platform test uses `copy`). The plan names each place.
15. The coordinator-supplied `plan-upcoming` and `plan-past` screenshots are folded into `plan` (Upcoming, Recent and Past are sections of one screen), so the screenshot claim is six scenarios, not eight.
