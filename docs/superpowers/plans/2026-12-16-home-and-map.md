# Home, navigation and route map Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a bottom tab bar (Plan, Journey, Settings), a platform number on board rows, and a MapLibre route map with an estimated train marker on the Journey tab, on iOS and Android.

**Architecture:** Pure, unit-tested logic first (tab reducer, platform mapping, `RouteMapModel`), then thin per-platform views. The map model contains no SDK types. Map styles are canonical JSON in `data/map/`, copied into each app and checked by a script in CI. Everything important is drawn locally, so missing tiles never break the screen.

**Tech Stack:** Swift 5 / SwiftUI / XCTest / XcodeGen; Kotlin / Compose / JUnit 4; MapLibre Native (iOS Swift package, Android `org.maplibre.gl:android-sdk`); Python 3 stdlib for `tools/map/`.

**Spec:** `docs/superpowers/specs/2026-12-13-home-and-map-design.md` (read it first; the plan argues from it).

## Global Constraints

- Native only. No shared cross-platform layer. Every feature is built on **both** platforms, matching layer for layer.
- Do not invent RTT shapes: platform is `locationMetadata.platform` with `planned`, `forecast`, `actual` as in `ios/Tests/TrainAlarmTests/Fixtures/gb-nr-live-board.json`. Coordinates come only from `data/stations.json` through `StationDirectory`.
- Do not claim map look or performance on Android, on a real phone or on a real journey. A simulator screenshot is not an alarm or background-behaviour pass.
- Do not push during implementation. Every task commits locally only; the controller pushes after the squash. Commit messages: `<Type>: <Short description>` plus the trailer `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.
- Never open `ios/Config/Secrets.xcconfig` or `android/local.properties`. Never print, log or commit a token.
- One platform build at a time. Never use `-derivedDataPath` inside the repo. Temporary files go in the scratchpad `/private/tmp/claude-501/s/814365367417/scratchpad`, never `/tmp`.
- iOS: `cd /Users/Xavier/Desktop/personal_projects/TrainAlarm/ios && xcodegen generate && xcodebuild test -scheme TrainAlarm -destination "platform=iOS Simulator,name=<name>"`; get `<name>` from `xcrun simctl list devices available iPhone`. Android: `cd /Users/Xavier/Desktop/personal_projects/TrainAlarm/android && ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew test lint --offline` (drop `--offline` only in Task 1, where a first online sync is needed).
- Tests: iOS `ios/Tests/TrainAlarmTests/<Layer>/<Type>Tests.swift`, `test<Behaviour>`; Android `android/app/src/test/java/com/trainalarm/app/...`, `<Type>Test.kt`. Fixtures are the same files on both platforms.
- Route line colour: the palette `accent` (`#F36509`) on the dark map; `#201D1C` (palette `bg` dark) with a light halo on the light map. Map ground colours are dark `#1B2626`, light `#AFBDB6`. Both pairs are added to the palette contrast tests (spec, "Map style"). Style fonts: `Noto Sans Regular` and `Noto Sans Bold` only. Tile source URL: `https://tiles.openfreemap.org/planet`, never a dated path.
- When `superpowers:subagent-driven-development` finishes and invokes `superpowers:finishing-a-development-branch`, let it run its verification steps but do not present its options menu; stop and hand back to the controller (gl-starting-a-feature Step 12 and 13).
- Helper agents: Sonnet only.

## Review Focus

1. Looped route where one station id appears twice: map stops and the marker are keyed by row index, never CRS (Task 5).
2. Platform `"0"` and `"0R"`: a valid "Plat 0"; empty or whitespace gives no platform; never test truthiness (Task 2).
3. Theme change while the Journey tab is open: the style reloads and every layer and source is re-added (Tasks 7, 8).
4. User is on Settings when the journey starts or ends: stays on Settings; the pressed tab wins afterwards (Task 3).
5. The map cannot start or tiles are unreachable: the Journey tab still shows today's tracking content and nothing crashes (Tasks 7, 8).
6. Cancelled, feed lost or destination dropped: no train marker, same rule as the timeline (Task 5).

---

## Task overview

| # | Task | Files (main) | Proves |
|---|---|---|---|
| 1 | MapLibre dependency gate | `ios/project.yml`, `android/app/build.gradle.kts` | Both build with the SDK; size recorded |
| 2 | Platform number | `Stop`, mapper, `DirectoryBackedProvider`, `HomeView`/`HomeScreen`, fixtures | Value maps, survives the wrapper, shows on rows |
| 3 | Tab reducer | `Navigation.swift` / `Navigation.kt` | Rules in unit tests |
| 4 | Tab shell, iOS | `RootView`, `HomeView`, `SettingsView`, scenarios | Build, tests, screenshots |
| 5 | Tab shell, Android | `RootScreen`, `HomeScreen`, `SettingsScreen` | Build, tests, lint |
| 6 | `RouteTimeline` stop indices + `RouteMapModel` | `RouteTimeline`, `RouteMapModel` both platforms | Pure model tests |
| 7 | Map styles, sync script, CI | `data/map/`, `tools/map/`, workflow | Style tests, `--check` |
| 8 | Map view, iOS | `RouteMapView.swift`, `TrackingView` | Build, tests, screenshots |
| 9 | Map view, Android | `RouteMapView.kt`, `TrackingScreen` | Build, tests, lint |
| 10 | Docs and device checklist | `docs/`, `.ai/`, READMEs | Docs match the code |

### Task 1: MapLibre dependency gate (stop and report if it fails)

**Files:**
- Modify: `ios/project.yml` (add the package and the target dependency)
- Modify: `android/app/build.gradle.kts` (add the dependency)
- Create (temporary, replaced in Tasks 8 and 9): `ios/Sources/TrainAlarm/App/UI/MapProbe.swift`, `android/app/src/main/java/com/trainalarm/app/ui/MapProbe.kt`

**Interfaces:** Produces: both apps resolve and link MapLibre; the pinned versions are recorded for the PR description.

- [ ] **Step 1: Find the real latest stable versions (do not trust the spec's numbers)**

```bash
git ls-remote --tags https://github.com/maplibre/maplibre-gl-native-distribution | sed 's|.*refs/tags/||' | grep -E '^[0-9]+\.[0-9]+\.[0-9]+$' | sort -V | tail -5
curl -s https://repo1.maven.org/maven2/org/maplibre/gl/android-sdk/maven-metadata.xml | grep -E '<version>' | tail -15
```
Pick the newest plain stable release on each platform (skip `-pre`, `-globe` and other suffixed tags unless there is no plain release; the dry run on 2026-12-16 saw iOS `7.1.0` as the newest plain tag and Android metadata whose `latest` was a `-globe` build, so read the full version list). Write both versions to `/private/tmp/claude-501/s/814365367417/scratchpad/home-map-task1.txt`.

- [ ] **Step 2: Measure the current size baseline**

```bash
cd /Users/Xavier/Desktop/personal_projects/TrainAlarm/ios && xcodegen generate
xcodebuild build -scheme TrainAlarm -configuration Release -destination "generic/platform=iOS Simulator" -derivedDataPath /private/tmp/claude-501/s/814365367417/scratchpad/dd-task1-before | tail -3
du -sk /private/tmp/claude-501/s/814365367417/scratchpad/dd-task1-before/Build/Products/Release-iphonesimulator/TrainAlarm.app
```
(Android: `cd /Users/Xavier/Desktop/personal_projects/TrainAlarm/android && ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew assembleRelease --offline`, then `ls -l app/build/outputs/apk/release/`; the release APK holds every ABI, so say so with the number.) The iOS number is a simulator Release `.app`, not a shipped IPA; say so. Record the numbers in the scratch file.

- [ ] **Step 3: Add the dependencies**

iOS `project.yml`: add a top-level `packages:` map entry `MapLibre` with `url: https://github.com/maplibre/maplibre-gl-native-distribution` and `exactVersion: <the version from Step 1>`, and under the `TrainAlarm` target `dependencies: - package: MapLibre` (product name `MapLibre`; confirm it against the package's `Package.swift`). Android: `implementation("org.maplibre.gl:android-sdk:<version from Step 1>")`.

- [ ] **Step 4: Add the probe files so the link is proven**

```swift
// ios/Sources/TrainAlarm/App/UI/MapProbe.swift (temporary; deleted in Task 8)
import MapLibre
enum MapProbe { static let viewType: AnyClass = MLNMapView.self }
```
```kotlin
// android/app/src/main/java/com/trainalarm/app/ui/MapProbe.kt (temporary; deleted in Task 9)
package com.trainalarm.app.ui
import org.maplibre.android.maps.MapView
object MapProbe { val viewClass: Class<*> = MapView::class.java }
```

- [ ] **Step 5: Build both (one at a time) and run the existing test suites**

iOS: `xcodegen generate` then the Global Constraints test command. Android (online, first sync): `cd /Users/Xavier/Desktop/personal_projects/TrainAlarm/android && ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew test assembleDebug assembleRelease` (no `--offline`). Then re-run once with `--offline` to prove the cache is enough.
Expected: all existing tests pass; builds succeed. **If a dependency cannot be downloaded, or AGP 8.6 / compileSdk 35 rejects the Android SDK, STOP and report; do not work around it.**

- [ ] **Step 6: Record the size increase (iOS `du -sk` after, Android release APK size after) in the scratch file; commit**

```bash
git add ios/project.yml android/app/build.gradle.kts ios/Sources android/app/src
git commit -m "Chore: Add MapLibre to both apps behind a link-only probe"
```
(Add the `Co-Authored-By` trailer. Report the versions and sizes to the controller.)

---

### Task 2: Platform number on board rows (both platforms)

**Files:**
- Modify: `ios/Sources/TrainAlarm/Models/Stop.swift`; `android/app/src/main/java/com/trainalarm/app/model/Stop.kt`
- Modify: `ios/Sources/TrainAlarm/Providers/RttProvider.swift` (`RttMapper`: `makeStop` at ~266, `stop(from:)` ~283, `serviceSummary` ~295); `android/.../provider/RttProvider.kt` (`makeStop` ~238, callers ~265 and ~276)
- Modify: `ios/Sources/TrainAlarm/Providers/DirectoryBackedProvider.swift` (`resolved`)
- Modify: `ios/Sources/TrainAlarm/App/UI/HomeView.swift` (`BoardRow`, ~129); `android/.../ui/HomeScreen.kt` (`BoardRow`, ~151)
- Modify: `ios/Sources/TrainAlarm/App/Demo/DemoProvider.swift` (~76, the `Stop(...)` call) and `android/app/src/debug/java/com/trainalarm/app/demo/DemoProvider.kt` (~71): give each demo train's first stop a platform (`demo-1` "4", `demo-2` "0", `demo-3` none) so the board screenshot shows a row with a platform, with "0" and without
- Test: `ios/Tests/TrainAlarmTests/Provider/RttMapperTests.swift`, `.../DirectoryBackedProviderTests.swift`, `ScenarioTests.swift`; `android/app/src/test/java/com/trainalarm/app/provider/RttMapperTest.kt`, `DirectoryBackedProviderTest.kt`

**Interfaces:**
- Produces: `Stop.platform: String?` (Swift `var platform: String? = nil` added AFTER `hasArrived`; Kotlin `val platform: String? = null` added last, so every existing initializer still compiles); `RttMapper.platform(_ metadata: [String: Any]?) -> String?` (Kotlin `RttMapper.platform(metadata: JSONObject?): String?`).

- [ ] **Step 1: Write the failing mapper tests (iOS shown; mirror in Kotlin with `JSONObject`)**

```swift
func testPlatformPrefersActualThenForecastThenPlanned() {
    XCTAssertEqual(RttMapper.platform(["platform": ["planned": "0R", "actual": "0"]]), "0")
    XCTAssertEqual(RttMapper.platform(["platform": ["planned": "9", "forecast": "10"]]), "10")
    XCTAssertEqual(RttMapper.platform(["platform": ["planned": "4"]]), "4")
    XCTAssertEqual(RttMapper.platform(["platform": ["planned": " 4B "]]), "4B")
}

func testPlatformIsNilWhenAbsentEmptyOrBlank() {
    XCTAssertNil(RttMapper.platform(nil))
    XCTAssertNil(RttMapper.platform([:]))
    XCTAssertNil(RttMapper.platform(["platform": [:]]))
    XCTAssertNil(RttMapper.platform(["platform": ["planned": ""]]))
    XCTAssertNil(RttMapper.platform(["platform": ["planned": "   ", "forecast": ""]]))
    // an empty actual falls through to the next value
    XCTAssertEqual(RttMapper.platform(["platform": ["actual": "", "planned": "7"]]), "7")
}

func testPlatformZeroIsAValidPlatform() {
    XCTAssertEqual(RttMapper.platform(["platform": ["planned": "0"]]), "0")
}
```
Deviation from the spec's "small new fixture": the edge cases (planned-only, no `locationMetadata`, empty, whitespace) are built as in-code dictionaries/`JSONObject`s, because they are tiny; say so in the commit body. Add a real-fixture test beside `testLiveBoardMapsToRealDates` (copy how it loads `gb-nr-live-board`): the board has 8 rows (7 with `planned`+`forecast`, of which one is `0`/`0`, and one with `planned` `0R` and `actual` `0`); every row's `journey.stops[0].platform` is non-nil and the platforms, in order, are `["9", "0", "9", "9", "0", "8", "9", "9"]`. Add a second test where a board entry has no `locationMetadata` (build the dictionary in code) and `serviceSummary` returns `stops[0].platform == nil`.

- [ ] **Step 2: Run to verify failure** (iOS: the Global Constraints test command with `-only-testing:TrainAlarmTests/RttMapperTests`; Android: `./gradlew test --offline --tests '*RttMapperTest'`). Expected: FAIL (no `platform`).

- [ ] **Step 3: Implement**

```swift
// Stop.swift: add after hasArrived
    /// The platform shown for this train at this stop (RTT `locationMetadata.platform`); nil when none.
    var platform: String? = nil

// RttMapper
static func platform(_ metadata: [String: Any]?) -> String? {
    guard let platforms = metadata?["platform"] as? [String: Any] else { return nil }
    for key in ["actual", "forecast", "planned"] {
        if let value = (platforms[key] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty { return value }
    }
    return nil
}
```
Change `makeStop(station:temporal:)` to `makeStop(station:temporal:metadata:)` and set `platform: platform(metadata)`; `stop(from:)` passes `serviceLocation["locationMetadata"] as? [String: Any]`, `serviceSummary` passes `lineUp["locationMetadata"] as? [String: Any]`. Kotlin: same, using `optJSONObject("locationMetadata")` and `optString`/`isNull` handling (a JSON `null` must give null, see `JsonNullTest.kt`).

- [ ] **Step 4: Write the failing wrapper-survival test, then fix `resolved`**

iOS test in `DirectoryBackedProviderTests`: a fake base provider returns a `Service` whose first stop has `platform: "5"`; after `departureBoard` through `DirectoryBackedProvider`, `stops[0].platform == "5"`. Fix: add `platform: stop.platform` to the `Stop(...)` call in `resolved`. Android: the same test (the `copy` already keeps it; the test pins that).

- [ ] **Step 5: Show it on the row.** Under the operator `Text` add `if let platform = stop.platform { Text("Plat \(platform)").font(.caption).foregroundStyle(c.muted) }` (Android: the same in `BoardRow`, `fontSize = 12.sp`, `color = c.muted`). Check the row still fits at the largest Dynamic Type / font scale.

- [ ] **Step 5b: Demo data.** Add the platforms to both `DemoProvider`s and a scenario test (`testDemoBoardPlatforms`: the three demo trains' first stops have platform `"4"`, `"0"`, nil). Android: this test belongs in `android/app/src/testDebug/java/com/trainalarm/app/demo/ScenarioTest.kt` (the debug source set).
- [ ] **Step 6: Run the full suites (iOS, then Android) and commit** (`Feature: Show the platform number on board rows`).

---

### Task 3: Tab reducer (both platforms, pure)

**Files:**
- Create: `ios/Sources/TrainAlarm/App/Navigation.swift`; `android/app/src/main/java/com/trainalarm/app/Navigation.kt`
- Modify: `ios/Sources/TrainAlarm/App/AppEnvironment.swift` (add `let navigation = NavigationModel()`); `android/.../AppEnvironment.kt` (add `val navigation = NavigationModel()`)
- Test: `ios/Tests/TrainAlarmTests/App/NavigationTests.swift`; `android/app/src/test/java/com/trainalarm/app/NavigationTest.kt`

**Interfaces:**
- Produces: `enum AppTab { plan, journey, settings }`; `struct TabState { selected; select(_:); phaseChanged(_:) }`; `@Observable NavigationModel { tabs, select, phaseChanged, launched(phase:opensSettings:) }`; `extension SessionPhase { var hasActiveJourney: Bool }` (true for tracking, ringing, ended) (Kotlin: `enum class AppTab { PLAN, JOURNEY, SETTINGS }`, `data class TabState`, `class NavigationModel` with `var tabs by mutableStateOf(TabState())`).
- Consumes: `SessionPhase` (`.selecting, .confirming, .tracking, .ringing, .ended(EndReason)`; Kotlin `SessionPhase.Selecting/Confirming/Tracking/Ringing/Ended`).

- [ ] **Step 1: Write the failing tests (iOS; mirror in Kotlin)**

```swift
import XCTest
@testable import TrainAlarm

final class NavigationTests: XCTestCase {
    func testStartsOnPlan() { XCTAssertEqual(TabState().selected, .plan) }

    func testTrackingSelectsJourney() {
        var t = TabState(); t.phaseChanged(.tracking)
        XCTAssertEqual(t.selected, .journey)
    }
    func testRingingAndEndedSelectJourney() {
        var t = TabState(); t.phaseChanged(.ringing); XCTAssertEqual(t.selected, .journey)
        t = TabState(); t.phaseChanged(.ended(.arrived)); XCTAssertEqual(t.selected, .journey)
        t = TabState(); t.phaseChanged(.ended(.imOff)); XCTAssertEqual(t.selected, .journey)
    }
    func testAJourneyStartingDoesNotPullTheUserOffSettings() {
        var t = TabState(); t.select(.settings); t.phaseChanged(.tracking)
        XCTAssertEqual(t.selected, .settings)
    }
    func testLeavingSettingsGoesToThePressedTab() {
        var t = TabState(); t.select(.settings); t.phaseChanged(.tracking)
        t.select(.plan); XCTAssertEqual(t.selected, .plan)
        t.select(.settings); t.select(.journey); XCTAssertEqual(t.selected, .journey)
    }
    func testReturningHomeFromJourneyGoesToPlan() {
        var t = TabState(); t.phaseChanged(.tracking); t.phaseChanged(.ended(.arrived)); t.phaseChanged(.selecting)
        XCTAssertEqual(t.selected, .plan)
    }
    func testNoJourneyPhasesLeavePlanAndSettingsAlone() {
        var t = TabState(); t.select(.settings); t.phaseChanged(.selecting); t.phaseChanged(.confirming)
        XCTAssertEqual(t.selected, .settings)
        t.select(.plan); t.phaseChanged(.confirming); XCTAssertEqual(t.selected, .plan)
    }
    func testUserCanSwitchToPlanWhileTracking() {
        var t = TabState(); t.phaseChanged(.tracking); t.select(.plan)
        XCTAssertEqual(t.selected, .plan)
    }
    func testOnlyTrackingRingingAndEndedHaveAnActiveJourney() {
        XCTAssertFalse(SessionPhase.selecting.hasActiveJourney)
        XCTAssertFalse(SessionPhase.confirming.hasActiveJourney)
        XCTAssertTrue(SessionPhase.tracking.hasActiveJourney)
        XCTAssertTrue(SessionPhase.ringing.hasActiveJourney)
        XCTAssertTrue(SessionPhase.ended(.arrived).hasActiveJourney)
    }
    @MainActor func testLaunchedOnATrackingPhaseGoesToJourneyWithoutSettingsRequested() {
        let n = NavigationModel(); n.launched(phase: .tracking, opensSettings: false)
        XCTAssertEqual(n.tabs.selected, .journey)
    }
    @MainActor func testLaunchedWithOpensSettingsEndsOnSettings() {
        let n = NavigationModel(); n.launched(phase: .selecting, opensSettings: true)
        XCTAssertEqual(n.tabs.selected, .settings)
    }
}
```

- [ ] **Step 2: Run to verify failure** (`-only-testing:TrainAlarmTests/NavigationTests`; Android `--tests '*NavigationTest'`). Expected: FAIL (types missing).

- [ ] **Step 3: Implement**

```swift
// Navigation.swift
import Foundation
import Observation

enum AppTab: Equatable { case plan, journey, settings }

/// The selected tab as a small reducer. The session phase can auto-select Journey, but never pulls the user off Settings.
struct TabState: Equatable {
    private(set) var selected: AppTab = .plan

    mutating func select(_ tab: AppTab) { selected = tab }

    mutating func phaseChanged(_ phase: SessionPhase) {
        switch phase {
        case .tracking, .ringing, .ended:
            if selected != .settings { selected = .journey }
        case .selecting, .confirming:
            if selected == .journey { selected = .plan }
        }
    }
}

/// Held by `AppEnvironment`, which lives for the whole app, so the selection survives `RootView` swapping screens.
@MainActor @Observable
final class NavigationModel {
    private(set) var tabs = TabState()
    func select(_ tab: AppTab) { tabs.select(tab) }
    func phaseChanged(_ phase: SessionPhase) { tabs.phaseChanged(phase) }

    /// The launch wiring, one call so it is testable: the phase decides first (a resumed journey or a tracking scenario
    /// lands on Journey), then a scenario that opens Settings wins.
    func launched(phase: SessionPhase, opensSettings: Bool) {
        tabs.phaseChanged(phase)
        if opensSettings { tabs.select(.settings) }
    }
}

extension SessionPhase {
    /// True while a journey exists (tracking, ringing or just ended). The Plan tab then shows "Journey in progress".
    var hasActiveJourney: Bool {
        switch self { case .tracking, .ringing, .ended: return true; case .selecting, .confirming: return false }
    }
}
```
Kotlin: the same logic as `data class TabState(val selected: AppTab = AppTab.PLAN)` with `fun select(tab: AppTab) = copy(selected = tab)` and `fun phaseChanged(phase: SessionPhase): TabState` (a `when` over `Tracking, Ringing, is Ended` and `Selecting, Confirming`), `val SessionPhase.hasActiveJourney: Boolean` as an extension property, and `class NavigationModel { var tabs by mutableStateOf(TabState()); private set; fun select(tab: AppTab) { tabs = tabs.select(tab) }; fun phaseChanged(phase: SessionPhase) { tabs = tabs.phaseChanged(phase) }; fun launched(phase: SessionPhase, opensSettings: Boolean) { phaseChanged(phase); if (opensSettings) select(AppTab.SETTINGS) } }`. Put the Kotlin `AppEnvironment` property in the class **body** (`val navigation = NavigationModel()`), not the private positional constructor (`AppEnvironment.kt:53-61`); on iOS a `let navigation = NavigationModel()` in the struct body is excluded from the memberwise init, so existing call sites compile. The Kotlin tests mirror the iOS ones (including the three new ones).

- [ ] **Step 4: Run to verify pass; commit** (`Feature: Add the tab reducer`).

---
### Task 4: Tab shell, iOS

**Files:**
- Create: `ios/Sources/TrainAlarm/App/UI/AppTabBar.swift`, `.../UI/NoJourneyView.swift`, `.../UI/JourneyRunningView.swift`
- Modify: `ios/Sources/TrainAlarm/App/RootView.swift`, `.../UI/HomeView.swift` (remove the `openSettings` parameter and the gear button, lines ~7 and ~23), `.../UI/SettingsView.swift` (remove the `Done` button and `dismiss`), `.../Navigation.swift` (add `AppTab.title`, `AppTab.systemImage`)
- Test: `ios/Tests/TrainAlarmTests/App/NavigationTests.swift`, `ios/Tests/TrainAlarmTests/App/ScenarioTests.swift`

**Interfaces:**
- Consumes: `NavigationModel` (`select`, `phaseChanged`, `launched`), `SessionPhase.hasActiveJourney` (Task 3); `AppEnvironment.navigation`; `Scenario.opensSettings`.
- Produces: `AppTabBar(selected: AppTab, onSelect: (AppTab) -> Void)`; `NoJourneyView(onGoToPlan: () -> Void)`; `JourneyRunningView(onGoToJourney: () -> Void)`.

- [ ] **Step 1: Write the failing tests**

In `NavigationTests`:
```swift
func testTabLabelsAndIconsAreFixed() {
    XCTAssertEqual([AppTab.plan, .journey, .settings].map(\.title), ["Plan", "Journey", "Settings"])
    XCTAssertEqual([AppTab.plan, .journey, .settings].map(\.systemImage), ["magnifyingglass", "map", "gearshape"])
}
```
In `ScenarioTests` (the class is already `@MainActor`; use its `run(_:)` helper). The expectations are written out, not recomputed, and the test fails if a new scenario has no expectation:
```swift
func testEveryScenarioLandsOnItsTab() async throws {
    let expected: [Scenario: AppTab] = [
        .home: .plan, .board: .plan, .confirm: .plan,
        .tracking: .journey, .trackingLate: .journey, .trackingAtStop: .journey, .trackingLong: .journey,
        .cancelled: .journey, .dropped: .journey, .feedLost: .journey, .alarmNotSet: .journey,
        .ringing: .journey, .ended: .journey, .settings: .settings,
    ]
    XCTAssertEqual(Set(expected.keys), Set(Scenario.allCases), "give every scenario a tab")
    for scenario in Scenario.allCases {
        let (model, _) = try await run(scenario)
        let navigation = NavigationModel()
        navigation.launched(phase: model.phase, opensSettings: scenario.opensSettings)
        XCTAssertEqual(navigation.tabs.selected, expected[scenario], "scenario \(scenario.rawValue)")
    }
}
```

- [ ] **Step 2: Run to verify failure** (`-only-testing:TrainAlarmTests/NavigationTests -only-testing:TrainAlarmTests/ScenarioTests`). Expected: FAIL (`title` missing).

- [ ] **Step 3: Implement the view layer**

`Navigation.swift`: add `extension AppTab { var title: String {...}; var systemImage: String {...} }` with the values in the test. `AppTabBar`: a bottom bar with a hairline top border in `c.surface2`, three equal buttons (SF Symbol above the title, `.font(.caption2)`), the selected item in `c.head` on a `c.surface` rounded background, others in `c.muted`; each button `accessibilityLabel(title)` with `.accessibilityAddTraits(selected ? .isSelected : [])`; at least 44 pt high. `NoJourneyView`: a `c.surface` card with Anton title "No journey running", a `.footnote` line "Pick a train on the Plan tab to start tracking.", and `BigButton(title: "Go to Plan", style: .ghost, action: onGoToPlan)`. `JourneyRunningView`: the same card style, title "Journey in progress", line "Open the Journey tab to see it or to stop tracking.", `BigButton(title: "Go to Journey", style: .ghost, action: onGoToJourney)`. It replaces the picker and board on the Plan tab while a journey exists, so no board request runs during tracking (the board `.task` in `HomeView` is not on screen).

`RootView` becomes (keep the existing alarm-ring task and `scenePhase` handler exactly as they are):
```swift
struct RootView: View {
    let environment: AppEnvironment
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        ThemedRoot(settings: environment.settings) {
            Group {
                if case .ringing = environment.model.phase {
                    RingingView(model: environment.model)          // full screen, no tab bar
                } else {
                    TabShell(environment: environment)
                }
            }
            .task {
                await environment.applyScenario?()
                environment.navigation.launched(phase: environment.model.phase, opensSettings: environment.opensSettings)
            }
            .task {
                await environment.resumeJourneyIfReal()
                environment.navigation.phaseChanged(environment.model.phase)
            }
            .task {
                // Real builds only: the demo alarm scheduler never rings.
                guard !environment.isDemo else { return }
                for await _ in AlarmRingSignal.stream() { environment.model.alarmRang() }
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active { environment.model.appBecameActive(now: Date()) }
            }
            .onChange(of: environment.model.phase) { _, phase in environment.navigation.phaseChanged(phase) }
        }
    }
}

private struct TabShell: View {
    let environment: AppEnvironment
    @Environment(\.colors) private var c          // \.colors is set inside ThemedRoot, so this lives in a child view

    var body: some View {
        VStack(spacing: 0) {
            content
            AppTabBar(selected: environment.navigation.tabs.selected) { environment.navigation.select($0) }
        }
        .background(c.bg.ignoresSafeArea())
    }

    @ViewBuilder private var content: some View {
        switch environment.navigation.tabs.selected {
        case .plan:
            if environment.model.phase.hasActiveJourney {
                JourneyRunningView { environment.navigation.select(.journey) }
            } else {
                HomeView(model: environment.model, liveDataSetUp: environment.liveDataSetUp, isDemo: environment.isDemo)
            }
        case .journey:
            switch environment.model.phase {
            case .tracking: TrackingView(model: environment.model)
            case .ended(let reason): EndedView(model: environment.model, reason: reason)
            default: NoJourneyView { environment.navigation.select(.plan) }
            }
        case .settings:
            SettingsView(model: environment.model, settings: environment.settings)
        }
    }
}
```
Remove `showingSettings` and the `.sheet`. `ConfirmSheet` stays a sheet inside `HomeView`.

- [ ] **Step 4: Run the full iOS suite.** Expected: PASS.
- [ ] **Step 5: Look at it.** Run `SCENARIOS="home board confirm tracking tracking-long ended settings" tools/screenshots/ios.sh` (the script builds outside the repo; it overwrites tracked PNGs in `docs/ui-screenshots/ios/`, which is intended: commit the new ones you have looked at) and open the PNGs. Fix visible defects: clipped text, the tab bar overlapping the pinned "I'm off" button, the board hidden behind the bar, contrast, and that the `board` shot shows "Plat 4", "Plat 0" and a row without a platform. Do not commit screenshots you have not looked at.
- [ ] **Step 6: Commit** (`Feature: Add the tab bar and Plan, Journey and Settings tabs on iOS`).

---

### Task 5: Tab shell, Android

**Files:**
- Create: `android/app/src/main/java/com/trainalarm/app/ui/AppTabBar.kt`, `.../ui/NoJourneyScreen.kt`, `.../ui/JourneyRunningScreen.kt`
- Modify: `.../ui/RootScreen.kt`, `.../ui/HomeScreen.kt` (remove the gear and its callback), `.../ui/SettingsScreen.kt` (remove the close control and the `onClose` parameter; change line 68 to `BackHandler(enabled = showingDev) { showingDev = false }` so an always-enabled inner handler cannot swallow back before the tab-level one), `.../Navigation.kt` (add `AppTab.title`)
- Test: pure tests in `android/app/src/test/java/com/trainalarm/app/NavigationTest.kt`; the every-scenario test in `android/app/src/testDebug/java/com/trainalarm/app/demo/ScenarioTest.kt` (extend that class and reuse its private `run(scope, scenario)` helper). `Scenario` and `opensSettings` exist only in the debug source set (`android/app/src/debug/java/com/trainalarm/app/demo/Scenario.kt`), so a test in `src/test` cannot see them.

**Interfaces:** Consumes the Task 3 Kotlin types and `AppEnvironment.navigation`. Produces `AppTabBar(selected, onSelect)`, `NoJourneyScreen(onGoToPlan)`, `JourneyRunningScreen(onGoToJourney)`.

- [ ] **Step 1: Write failing tests** mirroring Task 4: `AppTab.title` values `listOf("Plan", "Journey", "Settings")` in `NavigationTest`; in `ScenarioTest`, the same written-out per-scenario expectations as the iOS test (same scenario names, see `Scenario.kt`), a check that every `Scenario` has an expectation, and `NavigationModel().launched(model.phase, scenario.opensSettings)` per scenario.
- [ ] **Step 2: Run to verify failure** (`./gradlew test --offline --tests '*NavigationTest' --tests '*ScenarioTest'`).
- [ ] **Step 3: Implement.** `RootScreen`: Ringing renders `RingingScreen` full screen (callbacks unchanged). Otherwise a `Column` with the tab content (weight 1) above `AppTabBar`, built on material3 `NavigationBar` / `NavigationBarItem` coloured from `LocalColors` (selected indicator `c.surface`, selected content `c.head`, unselected `c.muted`). Icons only from `androidx.compose.material.icons` core (`Icons.Default.Search`, `Icons.Default.Place` if it exists in core else `Icons.Default.Info`, `Icons.Default.Settings`); do **not** add `material-icons-extended`. Content: Plan shows `JourneyRunningScreen { environment.navigation.select(AppTab.JOURNEY) }` when `phase.hasActiveJourney`, else `HomeScreen(model, liveDataSetUp, isDemo)`; Journey is a `when` on the phase (`Tracking` shows `TrackingScreen`, `is Ended` shows `EndedScreen`, else `NoJourneyScreen { environment.navigation.select(AppTab.PLAN) }`); Settings shows `SettingsScreen(model, settings)`. Effects: `LaunchedEffect(Unit) { environment.applyScenario?.invoke(); environment.navigation.launched(environment.model.phase, environment.opensSettings) }`, and `LaunchedEffect(environment.model.phase) { environment.navigation.phaseChanged(environment.model.phase) }`. `BackHandler(enabled = tab != AppTab.PLAN)` selects Plan; Plan exits as today.
- [ ] **Step 4: Run `./gradlew test lint --offline` and `assembleDebug`.** Expected: PASS, lint clean.
- [ ] **Step 5: Commit** (`Feature: Add the tab bar and Plan, Journey and Settings tabs on Android`). Do not claim how it looks; an emulator screenshot is not a pass.

---

### Task 6: `RouteTimeline` stop indices and `RouteMapModel` (both platforms, pure)

**Files:**
- Modify: `ios/Sources/TrainAlarm/App/RouteTimeline.swift`; `android/app/src/main/java/com/trainalarm/app/RouteTimeline.kt`
- Create: `ios/Sources/TrainAlarm/App/RouteMapModel.swift`; `android/app/src/main/java/com/trainalarm/app/RouteMapModel.kt`
- Test: `ios/Tests/TrainAlarmTests/App/RouteMapModelTests.swift`, additions to `RouteTimelineTests.swift`; `android/app/src/test/java/com/trainalarm/app/RouteMapModelTest.kt`, additions to `RouteTimelineTest.kt`

**Interfaces:**
- Consumes: `RouteTimeline.make(stops:from:to:now:)`, `RouteTimeline.Position/Row/RowState`, `RouteTimelineText.notice(_ display: TrackingDisplay) -> String?`, `Stop`, `Station.hasCoordinate`-style rule (a station is positioned unless latitude and longitude are both exactly 0).
- `Coordinate` **already exists** (iOS `ios/Sources/TrainAlarm/Tracking/Geo.swift:3`; Kotlin `com.trainalarm.app.tracking.Coordinate`, `android/.../tracking/Geo.kt:9`). Reuse it; do not redeclare it (Kotlin: `import com.trainalarm.app.tracking.Coordinate`).
- Produces:
```swift
struct CoordinateBounds: Equatable { let southWest: Coordinate; let northEast: Coordinate }
struct MapStop: Equatable { let index: Int; let coordinate: Coordinate; let state: RouteTimeline.RowState; let isDestination: Bool }
struct RouteMap: Equatable { let line: [Coordinate]; let stops: [MapStop]; let train: Coordinate?; let bounds: CoordinateBounds? }
enum RouteMapModel {
    static func make(stops: [Stop], from fromId: String, to toId: String, now: Date, display: TrackingDisplay) -> RouteMap?
}
// RouteTimeline gains: let stopIndices: [Int]   // index into the input `stops` for each row, same order as rows
```
(Kotlin: the same names; `data class`; `Instant` for `now`. Kotlin test helper, because `ServiceBuilder.stop` builds stations at 0.0/0.0: `private fun stop(id: String, lat: Double, lon: Double, arr: String? = null, dep: String? = null, arrived: Boolean = false, display: StopDisplay? = StopDisplay.CALL) = Stop(Station(id, id, lat, lon), arr?.let(ServiceBuilder::time), dep?.let(ServiceBuilder::time), null, null, displayAs = display, hasArrived = arrived)` with `ServiceBuilder` from `com.trainalarm.app.tracking`.)

- [ ] **Step 1: Failing `RouteTimeline` tests.** `stopIndices` for `[A(dep), B(PASS), C(call), D(arr)]` made from A to D equals `[0, 2, 3]` (PASS skipped), and `stopIndices.count == rows.count`. Run; FAIL.
- [ ] **Step 2: Implement `stopIndices`.** In `RouteTimeline.make` the local `kept` array already holds the source indices; add `stopIndices: kept` to the stored property and to the final `RouteTimeline(rows:position:)` call (give the memberwise init the new field). Run; PASS.
- [ ] **Step 3: Write the failing `RouteMapModelTests`** (iOS code below; write the Kotlin tests with the same names, numbers and assertions in `RouteMapModelTest.kt`, using `Instant`s and the Kotlin test helpers that `RouteTimelineTest.kt` uses):
```swift
import XCTest
@testable import TrainAlarm

final class RouteMapModelTests: XCTestCase {
    private func stop(_ id: String, _ lat: Double, _ lon: Double, arr: String? = nil, dep: String? = nil,
                      arrived: Bool = false, display: StopDisplay? = .call) -> Stop {
        Stop(station: Station(id: id, name: id, latitude: lat, longitude: lon),
             scheduledArrival: arr.map(ServiceBuilder.time), scheduledDeparture: dep.map(ServiceBuilder.time),
             estimatedArrival: nil, estimatedDeparture: nil, displayAs: display, hasArrived: arrived)
    }

    private func make(_ stops: [Stop], now: String, from: String? = nil, to: String? = nil,
                      display: TrackingDisplay = TrackingDisplay()) -> RouteMap? {
        RouteMapModel.make(stops: stops, from: from ?? stops.first!.station.id, to: to ?? stops.last!.station.id,
                           now: ServiceBuilder.time(now), display: display)
    }

    /// A(51,-1) -> B(51,0) -> C PASS (52,0) -> D(52,1). B departs 08:11, D arrives 08:30. B has been reached.
    private var passRoute: [Stop] {
        [stop("A", 51, -1, dep: "08:00:00"), stop("B", 51, 0, arr: "08:10:00", dep: "08:11:00", arrived: true),
         stop("C", 52, 0, display: .pass), stop("D", 52, 1, arr: "08:30:00")]
    }

    private func c(_ lat: Double, _ lon: Double) -> Coordinate { Coordinate(latitude: lat, longitude: lon) }

    func testLineIncludesPassStopsButStopsListSkipsThem() throws {
        let map = try XCTUnwrap(make(passRoute, now: "08:15:45"))
        XCTAssertEqual(map.line, [c(51, -1), c(51, 0), c(52, 0), c(52, 1)])
        XCTAssertEqual(map.stops.map(\.index), [0, 1, 2])
        XCTAssertEqual(map.stops.map(\.coordinate), [c(51, -1), c(51, 0), c(52, 1)])
        XCTAssertEqual(map.stops.map(\.isDestination), [false, false, true])
        XCTAssertEqual(map.stops.map(\.state), [.passed, .passed, .next])
    }

    func testAStopWithoutCoordinatesIsSkippedAndTheLineContinues() throws {
        var stops = passRoute
        stops[1] = stop("B", 0, 0, arr: "08:10:00", dep: "08:11:00", arrived: true)
        let map = try XCTUnwrap(make(stops, now: "08:15:45"))
        XCTAssertEqual(map.line, [c(51, -1), c(52, 0), c(52, 1)])
        XCTAssertEqual(map.stops.map(\.index), [0, 2])
        XCTAssertNil(map.train)   // the train is between B and D and B has no coordinate
    }

    func testTrainBetweenStopsIsPlacedAlongThePolylineNotTheChord() throws {
        // fraction 0.25 of B->D; the path B->C->D is 1.0 + 0.6157 long (cos 52 deg), so 0.25 is 0.4039 along B->C.
        let train = try XCTUnwrap(make(passRoute, now: "08:15:45")?.train)
        XCTAssertEqual(train.latitude, 51.4039, accuracy: 0.001)
        XCTAssertEqual(train.longitude, 0, accuracy: 0.001)   // a chord point would be (51.25, 0.25)
    }

    func testNilFractionPlacesTheTrainAtTheMiddleOfTheStretch() throws {
        var stops = passRoute
        stops[3] = stop("D", 52, 1)   // no times at D: the fraction is nil
        let train = try XCTUnwrap(make(stops, now: "08:12:00")?.train)
        XCTAssertEqual(train.latitude, 51.8079, accuracy: 0.001)   // half of 1.6157 is 0.8079 along B->C
        XCTAssertEqual(train.longitude, 0, accuracy: 0.001)
    }

    func testNoTrainWhenCancelledFeedLostOrDestinationDropped() throws {
        for tweak in [{ (d: inout TrackingDisplay) in d.cancelled = true },
                      { (d: inout TrackingDisplay) in d.feedLost = true },
                      { (d: inout TrackingDisplay) in d.destinationDropped = true }] {
            var display = TrackingDisplay(); tweak(&display)
            let map = try XCTUnwrap(make(passRoute, now: "08:15:45", display: display))
            XCTAssertNil(map.train)
            XCTAssertEqual(map.line.count, 4)
        }
    }

    func testBeforeBoardingPlacesTheTrainAtBoardingOnlyWhenItIsOnItsWay() throws {
        let route = [stop("X", 50, -2, dep: "07:50:00", arrived: true), stop("A", 51, -1, arr: "08:00:00", dep: "08:01:00"),
                     stop("B", 51, 0, arr: "08:10:00", dep: "08:11:00"), stop("D", 52, 1, arr: "08:30:00")]
        let onItsWay = try XCTUnwrap(make(route, now: "07:55:00", from: "A", to: "D"))
        XCTAssertEqual(onItsWay.train, c(51, -1))
        var notYet = route; notYet[0] = stop("X", 50, -2, dep: "07:50:00")
        XCTAssertNil(try XCTUnwrap(make(notYet, now: "07:55:00", from: "A", to: "D")).train)
    }

    func testArrivedPlacesTheTrainAtTheDestination() throws {
        var stops = passRoute; stops[3] = stop("D", 52, 1, arr: "08:30:00", arrived: true)
        XCTAssertEqual(try XCTUnwrap(make(stops, now: "08:31:00")).train, c(52, 1))
    }

    func testAtStopPlacesTheTrainAtThatStop() throws {
        XCTAssertEqual(try XCTUnwrap(make(passRoute, now: "08:10:30")).train, c(51, 0))
    }

    func testRepeatedStationIdOnALoopKeepsBothStopsByRowIndex() throws {
        let loop = [stop("A", 51, -1, dep: "08:00:00"), stop("B", 51, 0, arr: "08:10:00", dep: "08:11:00"),
                    stop("C", 52, 0, arr: "08:20:00", dep: "08:21:00"), stop("B", 51, 0, arr: "08:30:00", dep: "08:31:00"),
                    stop("D", 52, 1, arr: "08:40:00")]
        let map = try XCTUnwrap(make(loop, now: "07:00:00"))
        XCTAssertEqual(map.stops.map(\.index), [0, 1, 2, 3, 4])
        XCTAssertEqual(map.stops.filter { $0.coordinate == c(51, 0) }.count, 2)
    }

    func testBoundsArePaddedTenPercent() throws {
        let b = try XCTUnwrap(make(passRoute, now: "08:15:45")?.bounds)
        XCTAssertEqual(b.southWest.latitude, 50.9, accuracy: 1e-9); XCTAssertEqual(b.northEast.latitude, 52.1, accuracy: 1e-9)
        XCTAssertEqual(b.southWest.longitude, -1.2, accuracy: 1e-9); XCTAssertEqual(b.northEast.longitude, 1.2, accuracy: 1e-9)
    }

    func testBoundsHaveAMinimumSpanForTwoNearlyIdenticalPoints() throws {
        let stops = [stop("A", 51.0, 0.0, dep: "08:00:00"), stop("D", 51.0001, 0.0001, arr: "08:10:00")]
        let b = try XCTUnwrap(make(stops, now: "07:59:00")?.bounds)
        XCTAssertGreaterThanOrEqual(b.northEast.latitude - b.southWest.latitude, 0.005)
        XCTAssertGreaterThanOrEqual(b.northEast.longitude - b.southWest.longitude, 0.005)
    }

    func testBoundsAreNilWithFewerThanTwoCoordinates() throws {
        let stops = [stop("A", 51, -1, dep: "08:00:00"), stop("B", 0, 0, arr: "08:10:00", dep: "08:11:00"), stop("D", 0, 0, arr: "08:30:00")]
        let map = try XCTUnwrap(make(stops, now: "07:59:00"))
        XCTAssertEqual(map.line, [c(51, -1)])
        XCTAssertNil(map.bounds)
    }

    func testAtStopOrArrivedOnAStationWithoutACoordinateGivesNoTrain() throws {
        var stops = passRoute
        stops[1] = stop("B", 0, 0, arr: "08:10:00", dep: "08:11:00", arrived: true)
        XCTAssertNil(try XCTUnwrap(make(stops, now: "08:10:30")).train)             // atStop B
        stops = passRoute; stops[3] = stop("D", 0, 0, arr: "08:30:00", arrived: true)
        XCTAssertNil(try XCTUnwrap(make(stops, now: "08:31:00")).train)             // arrived at D
    }

    private func at(_ iso: String) -> Date { ISO8601DateFormatter().date(from: iso)! }
    private func dated(_ id: String, _ lat: Double, _ lon: Double, arr: String? = nil, dep: String? = nil, arrived: Bool = false) -> Stop {
        Stop(station: Station(id: id, name: id, latitude: lat, longitude: lon), scheduledArrival: arr.map(at), scheduledDeparture: dep.map(at),
             estimatedArrival: nil, estimatedDeparture: nil, displayAs: .call, hasArrived: arrived)
    }

    func testARouteAcrossMidnightPlacesTheTrainByElapsedTime() throws {
        // B leaves 23:55, D arrives 00:20 next day; at 00:07:30 the train is exactly halfway: longitude 0.5.
        let stops = [dated("A", 51, -1, dep: "2026-09-13T23:50:00Z"),
                     dated("B", 51, 0, arr: "2026-09-13T23:54:00Z", dep: "2026-09-13T23:55:00Z", arrived: true),
                     dated("D", 51, 1, arr: "2026-09-14T00:20:00Z")]
        let train = try XCTUnwrap(RouteMapModel.make(stops: stops, from: "A", to: "D", now: at("2026-09-14T00:07:30Z"), display: TrackingDisplay())?.train)
        XCTAssertEqual(train.latitude, 51, accuracy: 0.001); XCTAssertEqual(train.longitude, 0.5, accuracy: 0.001)
    }

    func testARouteAcrossTheAutumnClockChangeUsesRealInstants() throws {
        // UK clocks go back at 01:00 UTC on 2026-10-25. B leaves 00:50Z, D arrives 01:30Z; at 01:10Z the train is halfway.
        let stops = [dated("A", 51, -1, dep: "2026-10-25T00:40:00Z"),
                     dated("B", 51, 0, arr: "2026-10-25T00:49:00Z", dep: "2026-10-25T00:50:00Z", arrived: true),
                     dated("D", 51, 1, arr: "2026-10-25T01:30:00Z")]
        let train = try XCTUnwrap(RouteMapModel.make(stops: stops, from: "A", to: "D", now: at("2026-10-25T01:10:00Z"), display: TrackingDisplay())?.train)
        XCTAssertEqual(train.longitude, 0.5, accuracy: 0.001)
    }

    func testTwoStationsAtTheSameCoordinateGiveTheMinimumSpan() throws {
        let stops = [stop("A", 51, 0, dep: "08:00:00"), stop("D", 51, 0, arr: "08:10:00")]
        let b = try XCTUnwrap(make(stops, now: "07:59:00")?.bounds)
        XCTAssertGreaterThanOrEqual(b.northEast.latitude - b.southWest.latitude, 0.005)
        XCTAssertGreaterThanOrEqual(b.northEast.longitude - b.southWest.longitude, 0.005)
    }

    func testNilWhenTheTimelineCannotBeMade() {
        XCTAssertNil(make(passRoute, now: "08:15:45", from: "D", to: "A"))
    }
}
```
- [ ] **Step 4: Run; verify FAIL.**
- [ ] **Step 5: Implement `RouteMapModel.make`.**
  1. `guard let timeline = RouteTimeline.make(...)`, else `nil`.
  2. `positioned(station)`: latitude or longitude is not 0.
  3. `vertices`: for `i` in `timeline.stopIndices.first!...timeline.stopIndices.last!` (this walks **every** stop, PASS included) where `positioned(stops[i].station)`, append `(stopIndex: i, coordinate)`. `line = vertices.map(\.coordinate)`.
  4. `stops`: for each timeline row with a positioned station, `MapStop(index: row.index, coordinate:, state: row.state, isDestination: row.isDestination)`.
  5. `train`: nil if `RouteTimelineText.notice(display) != nil`. Else switch on `timeline.position`: `.arrived` gives the destination row's coordinate; `.atStop(row)` gives that row's coordinate; `.beforeBoarding(let onItsWay)` gives the first row's coordinate if `onItsWay` and positioned, else nil; `.between(from, to, fraction)`: take the vertices whose `stopIndex` lies in `timeline.stopIndices[from.index]...timeline.stopIndices[to.index]`; require both end stops to be positioned (else nil); return `pointAlong(path, fraction ?? 0.5)`.
  6. `pointAlong(path, fraction)`: segment lengths use an equirectangular approximation (`dx = (lon2 - lon1) * cos(meanLat)`, `dy = lat2 - lat1`, `hypot`); walk to `fraction * total`; a zero total returns the first point.
  7. `bounds`: nil if `line.count < 2`; min/max of lat and lon, padded by 10 percent of the span on each side, each span at least 0.005 degrees (enforce the minimum around the centre first, then pad).
- [ ] **Step 6: Run to verify PASS on both platforms (one at a time) and commit** (`Feature: Add RouteMapModel and the timeline's stop indices`).

---
### Task 7: Map styles, sync script, style tests, contrast tests, CI

**Files:**
- Create: `data/map/trainalarm-dark.json`, `data/map/trainalarm-light.json` (canonical)
- Create: `tools/map/sync_styles.py`, `tools/map/test_sync_styles.py`; `.github/workflows/map.yml`
- Create (copies written by the script): `ios/Sources/TrainAlarm/Resources/Map/trainalarm-dark.json`, `.../trainalarm-light.json`; `android/app/src/main/assets/map/trainalarm-dark.json`, `.../trainalarm-light.json`
- Test: `ios/Tests/TrainAlarmTests/App/MapStyleTests.swift`; `android/app/src/test/java/com/trainalarm/app/MapStyleTest.kt`; additions to `ios/Tests/TrainAlarmTests/App/PaletteContrastTests.swift` and the Android palette contrast test under `android/app/src/test/java/com/trainalarm/app/theme/`

**Interfaces:** Produces the four bundled style files (resource names `trainalarm-dark` and `trainalarm-light`, extension `json`); `python3 tools/map/sync_styles.py` (writes the copies) and `python3 tools/map/sync_styles.py --check` (exit 1 and a message if any copy differs from `data/map/`). Model the script and its tests on `tools/stations/sync_stations.py` and `test_sync_stations.py`, and the workflow on `.github/workflows/stations.yml` (path-filter on `data/map/**`, `tools/map/**`, both bundled folders, and the workflow itself).

- [ ] **Step 1: Write the failing style tests (iOS shown; mirror in Kotlin reading `File("src/main/assets/map/<name>.json")`, which resolves from the Gradle module directory)**

```swift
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
```
Contrast tests (add to `PaletteContrastTests` and the Android equivalent, using the existing `Contrast.ratio`): `Contrast.ratio(Palette.dark.accent, 0x1B2626) >= 3.0` (route line on the dark map) and `Contrast.ratio(0x201D1C, 0xAFBDB6) >= 3.0` (route line on the light map).

Note for iOS: `Sources/TrainAlarm` is a plain group source in `project.yml`, so files under `Resources/Map/` are copied **flat** into the app bundle (like `stations.json`); the folder exists only in the repo. Look them up by name with no `subdirectory`.

- [ ] **Step 2: Run to verify failure** (resource files missing).

- [ ] **Step 3: Write the two canonical styles.** MapLibre style spec version 8; source `openmaptiles` (`type: vector`, `url: https://tiles.openfreemap.org/planet`); `glyphs` as in the test; no `sprite`. Colours per theme: ground / block / road / water = dark `#1B2626 / #24393A / #CFC3B6 / #0F4650`, light `#AFBDB6 / #BFCBC5 / #E4DCD2 / #86A5A6`; label text dark `#CFC3B6`, light `#201D1C`, label halo the ground colour. Layers, in this order:

| id | type | source-layer | filter | paint / layout |
|---|---|---|---|---|
| `background` | background | none | none | `background-color` = ground |
| `landcover` | fill | `landcover` | none | `fill-color` = block, `fill-opacity` 0.6 |
| `landuse` | fill | `landuse` | none | block, 0.5 |
| `park` | fill | `park` | none | block, 0.8 |
| `water` | fill | `water` | none | `fill-color` = water |
| `waterway` | line | `waterway` | none | `line-color` = water, `line-width` 1 |
| `building` | fill | `building` | none | block, `minzoom` 14 |
| `road-minor` | line | `transportation` | `class` in `service, minor, tertiary` | road, opacity 0.5, width 0.8 (zoom 10) to 1.8 (zoom 16) |
| `road-major` | line | `transportation` | `class` in `primary, secondary, trunk, motorway` | road, width 1 (zoom 6) to 3 (zoom 16) |
| `rail` | line | `transportation` | `class` = `rail` | road, opacity 0.7, `line-dasharray` [2, 2] |
| `boundary` | line | `boundary` | none | road, opacity 0.3, `line-dasharray` [3, 2] |
| `transportation-name` | symbol | `transportation_name` | none | `text-field` `{name}`, `text-font` `["Noto Sans Regular"]`, size 10, `minzoom` 13 |
| `water-name` | symbol | `water_name` | none | `text-field` `{name}`, font Regular, size 10 |
| `place` | symbol | `place` | `class` in `city, town, village` | `text-field` `{name}`, `text-font` `["Noto Sans Bold"]`, size 12 |

- [ ] **Step 4: Write the sync script and its Python tests** (`--check` passes when all copies match; fails and names the file when one differs or is missing; running without `--check` rewrites the copies). Run `python3 tools/map/sync_styles.py` to create the four copies, then `python3 -m unittest discover -s tools/map -p "test_*.py" -v`.
- [ ] **Step 5: Add `.github/workflows/map.yml`** (runs the unit tests and `sync_styles.py --check`; path-filtered as above).
- [ ] **Step 6: Run the iOS suite, then Android tests + lint, to verify PASS. Commit** (`Feature: Add the map styles, the sync check and the style tests`).

---

### Task 8: Map view on the Journey tab, iOS

**Files:**
- Create: `ios/Sources/TrainAlarm/App/UI/RouteMapView.swift`, `ios/Sources/TrainAlarm/App/MapUpdatePolicy.swift`, `ios/Sources/TrainAlarm/App/MapStyleLoader.swift`
- Modify: `ios/Sources/TrainAlarm/App/UI/TrackingView.swift`, `ios/Sources/TrainAlarm/App/Credits.swift`, `ios/Sources/TrainAlarm/App/UI/SettingsView.swift` (credits line), `tools/screenshots/ios.sh` (pass `-map-tiles off`)
- Delete: `ios/Sources/TrainAlarm/App/UI/MapProbe.swift`
- Test: `ios/Tests/TrainAlarmTests/App/MapUpdatePolicyTests.swift`, `.../MapStyleLoaderTests.swift`, `.../CreditsTests.swift`

**Interfaces:**
- Consumes: `RouteMap`, `Coordinate`, `CoordinateBounds`, `MapStop`, `RouteMapModel.make` (Task 6); the bundled styles (Task 7); `AppColors`.
- Produces:
```swift
struct MapUpdatePolicy: Equatable {        // pure throttle: line and stops only on change; train at most every 5 s
    mutating func shouldReplaceRoute(_ map: RouteMap) -> Bool     // true when line or stops differ from the last accepted route
    mutating func shouldMoveTrain(_ train: Coordinate?, at now: Date) -> Bool   // true on the first call, on nil/non-nil change, or 5 s after the last accepted move
    mutating func shouldRefit(_ bounds: CoordinateBounds?) -> Bool   // true only when the bounds differ from the last fitted bounds
}
enum MapStyleLoader {
    static func styleURL(dark: Bool, arguments: [String]) throws -> URL   // bundled style by flat name (no subdirectory); DEBUG argument `-map-tiles off` returns a temp copy without the vector source and its layers; `-map-tiles broken` returns a temp copy whose vector source url is an unreachable address
}
struct RouteMapView: UIViewRepresentable { let map: RouteMap; let isDark: Bool; let onFailure: () -> Void }
```

- [ ] **Step 1: Failing tests.** `MapUpdatePolicyTests`: `shouldReplaceRoute` is true for the first route, false for an identical one, true when a stop's state changes; `shouldMoveTrain` is true first, false 3 s later, true 5 s later, true when it goes nil, and does not move on an unchanged coordinate; `shouldRefit` is true first, false for identical bounds, true for new bounds. `MapStyleLoaderTests`: `styleURL(dark: true, arguments: [])` points at `trainalarm-dark.json`; with `["-map-tiles", "off"]` (DEBUG only) the JSON has no `openmaptiles` source and no layer with a `source-layer`, but still has the background layer; with `["-map-tiles", "broken"]` the source and layers remain and the source `url` differs from the real one. `CreditsTests`: add `Credits.mapText` (and `mapAccessibilityLabel`) and test the exact string `Map data © OpenStreetMap contributors, © OpenMapTiles, tiles by OpenFreeMap`; `Credits` is an enum of static constants, not a list. Render it in `SettingsView` next to the `Link(Credits.siteText ...)` block (~44-49).
- [ ] **Step 2: Run to verify failure.**
- [ ] **Step 3: Implement.**
  - `RouteMapView` makes an `MLNMapView` with `allowsRotating = false`, `allowsTilting = false`, `isAccessibilityElement = false` (the timeline is the accessible description), default attribution on, `styleURL` from `MapStyleLoader`. The Coordinator is the delegate: in `mapView(_:didFinishLoading:)` it (re)creates the sources `route-line`, `route-stops`, `train` and the layers `route-halo` (line, width 7, colour = ground at 0.9), `route-line` (width 4; colour palette `accent` on dark, `#201D1C` on light), `route-stops` (circle by `state`: passed muted, next/atStop route colour with a halo, upcoming ring, destination larger), `train-marker` (circle radius 9 plus a 2 px ring, distinguishable by size and ring, not colour alone). It does this on **every** style load, so a theme change (new `styleURL`) restores everything. It calls `onFailure` **only if the style never finished loading** (a style JSON or load error before `didFinishLoading`), never for errors after it: route layers use no glyphs, so the route, stops and marker must still show when tiles, TileJSON or glyphs fail (airplane mode). `updateUIView` asks `MapUpdatePolicy` and only then replaces the line and stop source shapes, moves the train, or calls `setVisibleCoordinateBounds(_:edgePadding:animated:)`; it never adds or removes layers per tick. A recentre control is an overlay button labelled "Recentre map" (44 x 44 pt minimum) that refits.
  - `TrackingView`: build `RouteMapModel.make(stops: model.liveStops, from:, to:, now:, display:)` inside the existing `TimelineView`. Layout becomes `VStack(spacing: 0) { mapArea; ScrollView { existing content } }` with `mapArea` a fixed-height block (about 38 percent of the height, 220 pt minimum) shown only when the model is non-nil, `bounds != nil`, `@State mapFailed == false` and `verticalSizeClass != .compact` (hidden in landscape). `mapFailed = true` from `onFailure`. With the map hidden, the screen is exactly today's screen. The "I'm off" inset stays.
  - Credits: add the credit line to `Credits.swift` and render it in `SettingsView` where the existing credits are shown.
  - Delete `MapProbe.swift`; run `xcodegen generate`.
- [ ] **Step 4: Run the full iOS suite; build Debug and Release** (`xcodebuild build -configuration Release -scheme TrainAlarm -destination "generic/platform=iOS Simulator"`). Expected: PASS and both builds succeed. No test creates an `MLNMapView`.
- [ ] **Step 5: Look at it.** Run `SCENARIOS="tracking tracking-at-stop tracking-long tracking-late cancelled feed-lost ended settings" tools/screenshots/ios.sh` (the script passes `-map-tiles off`), then launch `tracking` once by hand with `xcrun simctl launch ... -scenario tracking -map-tiles broken` and screenshot it (expect plain ground with route, stops and marker, not a hidden map). Open the dark and light PNGs, and fix what you see: line and dots against the ground, marker visibility, map height against the hero card, labels clipped by the tab bar, cancelled and feed-lost showing no marker, Settings showing the credit. Report what you saw.
Marker label: there is no separate on-map caption. The estimate wording is the timeline text under the map (`RouteTimelineText.positionLabel`, which already says "(estimated)" between and at stops); the spec says so.
- [ ] **Step 6: Commit** (`Feature: Add the route map to the Journey tab on iOS`).

---

### Task 9: Map view on the Journey tab, Android

**Files:**
- Create: `android/app/src/main/java/com/trainalarm/app/ui/RouteMapView.kt`, `.../MapUpdatePolicy.kt`, `.../MapStyleLoader.kt`
- Modify: `.../ui/TrackingScreen.kt`, `.../Credits.kt`, `.../ui/SettingsScreen.kt` (credits line)
- Delete: `android/app/src/main/java/com/trainalarm/app/ui/MapProbe.kt`
- Test: `android/app/src/test/java/com/trainalarm/app/MapUpdatePolicyTest.kt`, `MapStyleLoaderTest.kt` (JSON handling only, no SDK), `CreditsTest.kt`

**Interfaces:** Mirrors Task 8 with the same names (`MapUpdatePolicy` with `shouldReplaceRoute`, `shouldMoveTrain(train, now: Instant)`, `shouldRefit`; `MapStyleLoader.styleJson(context-free reader: (String) -> String, dark: Boolean): String` so it is testable on the JVM).  There is no Android equivalent of the iOS `-map-tiles` flag (the spec requires a tile-less flag only for the iOS screenshots).

- [ ] **Step 1: Failing tests** with the same cases as Task 8 (`MapUpdatePolicyTest`, `MapStyleLoaderTest` reading `src/main/assets/map/*.json` from disk, `CreditsTest` for `Credits.MAP_TEXT`, the exact string above).
- [ ] **Step 2: Run to verify failure** (`./gradlew test --offline --tests '*MapUpdatePolicyTest' --tests '*MapStyleLoaderTest' --tests '*CreditsTest'`).
- [ ] **Step 3: Implement.** `RouteMapView`: `AndroidView` over `org.maplibre.android.maps.MapView`; call `MapLibre.getInstance(context)` before creating the view, inside a `try/catch` that reports failure; forward the lifecycle with a `DisposableEffect` on `LocalLifecycleOwner` (`onCreate(null)`, `onStart`, `onResume`, `onPause`, `onStop`, `onDestroy`); `getMapAsync` then `setStyle(Style.Builder().fromJson(json))`; report failure only if the style never loads (as on iOS; offline tile errors must not hide the route; unverified on Android until a device run); in the style-loaded callback (called again after any theme change) create `GeoJsonSource`s `route-line`, `route-stops`, `train` and the layers matching Task 8 (`LineLayer` halo and line, `CircleLayer` stops, `CircleLayer` train with a ring); gestures: rotate and tilt disabled, zoom and scroll on; attribution left on; `importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO`. Recentre as an overlay `Button` labelled "Recentre map", 44 dp minimum. `TrackingScreen`: a fixed map block above the scrolling column, shown only when the route map is non-null, `bounds != null`, no failure was reported, and the available height allows it (`LocalConfiguration.current.screenHeightDp >= 480`; the landscape rule in the spec's decision 3 is iOS only, Android just needs room). With the map hidden, the screen is exactly today's. Delete `MapProbe.kt`.
- [ ] **Step 4: Run `./gradlew test lint --offline`, `assembleDebug` and `assembleRelease`.** Expected: PASS, lint clean, both assemble. **Do not claim how it looks on a device or emulator.**
- [ ] **Step 5: Commit** (`Feature: Add the route map to the Journey tab on Android`).

---

### Task 10: Docs, device checklist, final checks

**Files:**
- Create: `docs/device-test-map.md`
- Modify: `docs/spec.md` (the 4b rows and §8 status table), `.ai/architecture.md`, `.ai/tech-stack.md`, `README.md`, `ios/README.md`, `android/README.md`, `docs/known-minors.md` (any accepted minor found during the build), `CHANGELOG.md` only if it exists
- Test: the doc claims are checked against the code with `grep`; no code test

- [ ] **Step 1:** Write `docs/device-test-map.md`: a numbered checklist for Xavier on a real phone (Android and iOS): map appears under the tab on a tracked journey; route line and stops line up with the real line; the train marker is plausible and the timeline text under the map says it is an estimate; theme switch redraws the map; airplane mode keeps the route, stops and marker without tiles (the iOS debug flag `-map-tiles broken` rehearses this in the simulator); rotate to landscape (iOS hides the map); tab bar behaviour while tracking, ringing and ended; credits line in Settings; back button on Android. Each item has "what you should see" and a pass/fail box. State plainly that none of this has been verified on a device.
- [ ] **Step 2:** Update `docs/spec.md` §8 (Stage 4b rows now built, with "ships when" met by tests and iOS simulator screenshots only), `.ai/architecture.md` (Navigation, `RouteMapModel`, map views, styles in `data/map/`), `.ai/tech-stack.md` (MapLibre, OpenFreeMap, the version pins from Task 1), the three READMEs, and note any accepted minors.
- [ ] **Step 3:** Run every check once more, one platform at a time: iOS full tests; Android `./gradlew test lint --offline`; `python3 -m unittest discover -s tools/map -p "test_*.py"`; `python3 tools/map/sync_styles.py --check`; Debug and Release builds on both platforms.
- [ ] **Step 4: Commit** (`Docs: Update the docs for the tab bar, the platform number and the route map`). Hand back to the controller; do not push, squash or open a PR.
