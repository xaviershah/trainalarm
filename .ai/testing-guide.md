# Testing guide

Rule: nothing is done without something that checks it — a test, a build or
(for UI) a screenshot.

## iOS

| | |
|---|---|
| Framework | XCTest |
| Location | `ios/Tests/TrainAlarmTests/<Layer>/` (e.g. `Model/`, `Provider/`) |
| File naming | `<TypeUnderTest>Tests.swift` (e.g. `StopTests.swift`) |
| Test naming | `test<Behaviour>` (e.g. `testBestArrivalPrefersLiveEstimateOverSchedule`) |
| Fixtures | `ios/Tests/TrainAlarmTests/Fixtures/*.json`, loaded via `Bundle(for:)` with subdirectory `Fixtures` |

Run it (needs full Xcode 26; CI runs the same tests on every push/PR that touches `ios/`). CI selects Xcode 26.3 explicitly, because the macos-15 runner's default Xcode (16.4) has no iOS 26 SDK:
```bash
cd ios
xcodegen generate
xcodebuild test -scheme TrainAlarm -destination "platform=iOS Simulator,name=<an installed iPhone>"
```
List installed simulators with `xcrun simctl list devices available iPhone` (the name varies by Xcode version; CI picks one automatically).

## Android

| | |
|---|---|
| Framework | JUnit 4 (JVM unit tests); `org.json` test dependency makes JSON parsing work off-device |
| Location | `android/app/src/test/java/com/trainalarm/app/<layer>/` |
| File naming | `<TypeUnderTest>Test.kt` (e.g. `StopTest.kt`) |
| Fixtures | `android/app/src/test/resources/fixtures/*.json` |

Run it:
```bash
cd android
./gradlew test          # unit tests
./gradlew lint
```

## Station tools (Python)

```bash
python3 -m unittest discover -s tools/stations -p "test_*.py" -v
```

## RTT proxy (Python)

Standard library only; fake upstream server and fake clock, no network, no real token (`tools/proxy/`).
CI runs it via `.github/workflows/proxy.yml`.

```bash
python3 -m unittest discover -s tools/proxy -p "test_*.py" -v
```

## Journey planner (route search)

- **Shared fixtures:** `tools/fixtures/planner/*.json` plus `manifest.json` are real MOTIS 2 responses recorded by `tools/planner/probe.py`. `tools/fixtures/sync_planner.sh` copies them into both test trees; `tools/fixtures/sync_planner.sh --check` copies nothing and fails if a copy differs (run it before each commit that touches them; both platforms' tests also compare the copies).
- **Live probe (manual, network, not in CI):** `python3 -I tools/planner/probe.py check` queries the public Transitous server and checks the response shape. Last run 2026-12-21 (final gate): PASS, 99 PASS lines, 0 failed (the count varies with how many itineraries the live server returns; the first run showed 85). A failure means the MOTIS shape drifted: refresh the fixtures through the probe, sync, and re-run the mapper tests. It sends no token and no device position.
- **Mapper, planner client, stores, leg matcher, plan text, session model** are unit-tested on both platforms with the shared fixtures, hand-written fakes and in-memory stores (`MotisMapperTests`/`MotisMapperTest`, `MotisPlannerTests`, `PlanStoresTests`, `LegMatcherTests`, `PlanTextTests`, `SessionModelPlanTests` and their Kotlin twins). `LegMatcher` is tested against recorded RTT fixtures and built rows only: no live RTT call has been made.
- **Release-only checks (manual, local; CI does not build Release):** iOS: build Release for the simulator with `CODE_SIGNING_ALLOWED=NO` into a derived-data folder outside the repo, then `strings <TrainAlarm binary> | grep -c "api.transitous.org"` and the same for `DemoPlanner` must both print `0`. Android: `./gradlew assembleRelease --offline`, unzip the release APK and grep the dex files for `api.transitous.org` and `DemoPlanner`: 0 hits. The Android Release unit tests only run through `cleanTestReleaseUnitTest testReleaseUnitTest`.
- **Counts (local runs, these drift):** iOS 745 tests, 0 failures (final gate run, T11). Android debug 778 and release 748, 0 failures, summed from the result XML of the latest local run of the final gate run (T11). Quote them again from a fresh run before relying on them.
- **Not covered by any test:** the live RTT match, a planner trip UID equalling an RTT service identity, and every Plan screen on a phone or an Android emulator (`docs/device-test-route-search.md`).

## Shared rules

- Fixtures are the **same files on both platforms** (`gb-nr-*.json`), built
  from RTT's real schema. If you add one, add it to both.
- Test against the `TrainDataProvider` contract and the model types. Tracking
  and ETA logic (Stage 2) is tested with fixtures only, without UI or network.
- `stations.json` is bundled on both platforms; each platform's `StationDirectory`
  tests assert the bundled copy equals `data/stations.json`.
- CI runs both suites on every push/PR that touches that platform. Android CI also runs `gradle lint`; a lint error fails the check, warnings do not.
- **Alarm delivery needs a real device**, not a simulator or emulator.
  It passes when the alarm fires while the phone is locked and silenced.
- **Provider network tests** use no mocking library: iOS passes an ephemeral
  `URLSession` whose `protocolClasses` is a `URLProtocol` stub
  (`StubURLProtocol`) to `RttProvider`; Android passes a fake `HttpTransport`.
- **Live fixtures** (`gb-nr-live-*.json`, `rtt-local-times.json`) come from real RTT responses (read-only captures),
  also on both platforms. The scripted transports queue several replies and record the requests: iOS
  `StubURLProtocol.script` / `.requests` / `.delay`, Android `ScriptedTransport`.
- **The field test is manual, on a real phone** (`docs/field-test.md`). A simulator result is not a pass.
- **Tracker tests** use hand-written fakes only: `FakeClock`, `FakeProvider`,
  `FakeAlarmScheduler`, `FakeLocationSource`, with `ServiceBuilder` scripting poll
  sequences (from the shared fixtures or built to match them). The pure
  `JourneyMonitor` is tested through `MonitorHarness`; `JourneyTracker` through the fakes,
  synchronising on `FakeClock.waitForSleepCount` / `awaitSleepCount`. Android uses
  `runBlocking` and no `kotlinx-coroutines-test`; iOS uses an `AsyncStream` and a
  continuation-based fake clock. The iOS and Android test lists are the same, except the Android-only throwing-`cancel()` tests.
- **Stage 5 fakes.** `FakeClock.sleepDurations` records every sleep, so cadence and backoff are asserted as exact waits; `FakeProvider`
  can throw `rateLimited`. The active-journey store has an in-memory fake (and a throwing one) on both platforms; iOS `FakeLocationControl`
  and the `LocationManaging` fake check the Core Location configuration (`CoreLocationSourceConfigTests`); Android's no-op `BackgroundHost` fake
  records start/update/stop, and `ManifestTest` parses `AndroidManifest.xml` for the `location` service, `exported="false"` and the permissions.
  The service itself, background execution and relaunch are not unit-testable: they are checked only by `docs/device-test-stage5.md`, which has not been run.
- **Test counts at the proxy merge (PR #20):** iOS 544 tests, Android 560 debug / 541 release, proxy 98 (Python 3.11, 3.12, 3.13 in CI), 0 failures. Re-run to confirm; these drift.
- **UI is checked by unit tests on the model plus screenshots.** `SessionModel` is tested with the same
  hand-written fakes as the tracker. `tools/screenshots/ios.sh` opens every demo scenario in both
  themes and saves the PNGs to `docs/ui-screenshots/ios/`; look at them against `docs/ui-mockup/`.
  `tools/screenshots/android.sh` does the same on a running emulator but has never been run, so the
  Android screens have not been seen. A screenshot is never a pass for alarm delivery.
- **Screenshots:** `tools/screenshots/ios.sh` retakes the demo scenarios (20 exist since route search, including `plan`, `plan-results`, `plan-detail`, `plan-empty`, `plan-error`, `plan-next`) in both themes; set `SCENARIOS="confirm settings"` to retake only some, so the other PNGs stay untouched (the clock text inside the images changes on every run). The Android script takes the same filter and has never been run (no emulator).
- **Demo mode** (debug builds, no RTT token) runs the whole flow on scripted trains; scenario tests in
  `android/app/src/testDebug/.../demo/ScenarioTest.kt` and `ios/Tests/TrainAlarmTests/App/ScenarioTests.swift` pin each named scenario.
- In a fresh git worktree `android/local.properties` is absent (it is
  gitignored), so run Gradle with the SDK path set:
  `ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew test --offline`.

## TBD

- Instrumented/UI tests (`androidTest`, XCUITest) — none: Stage 4 checks the UI with model unit tests and
  screenshots. Revisit if UI regressions start to bite.
- Code coverage target.
