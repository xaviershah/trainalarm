# Stage 5 implementation plan: background tracking and rate-limit hardening

Spec: `docs/superpowers/specs/2026-12-08-stage-5-background-tracking-design.md` (read it first; it is
the contract, including the "Resume safety", "Record lifecycle" and audit rulings).
Branch `feature/stage-5-background`. Execution: subagent-driven, Sonnet only.

| # | Task | iOS files | Android files | What it proves |
|---|------|-----------|---------------|----------------|
| 1 | `rateLimited` + `Retry-After` | ProviderError, RttProvider, AccessTokenSource, JourneyTracker, FieldLogFormat, SessionModel | same layers | 429 carries seconds, switches compile, board still shows rate limited |
| 2 | `PollCadence`, backoff, `maxFixAge` | Tracking/PollCadence, JourneyTracker, TrackerConfig, test fakes | same | cadence boundaries, backoff, sleep durations |
| 3 | `ActiveJourneyStore` | Tracking/ActiveJourneyStore | tracking/ActiveJourneyStore | round trip, corrupt data |
| 4a | `resumedFire` seed, record writes | JourneyMonitor, SessionModel | same | record lifecycle, no reschedule on resume |
| 4b | `resumeIfNeeded` + wiring | SessionModel, RootView | SessionModel, MainActivity | resume rules, races, no re-ring |
| 5 | Permission kind `backgroundLocation` | Permissions, SystemPermissions, SettingsView, Demo | same | never requested at Start, iOS ask-once |
| 6 | UI copy and Settings rows | TrackingView, SettingsView | TrackingScreen, SettingsScreen | footer text, rows |
| 7a | iOS background location | CoreLocationSource, LocationManaging seam, LocationControl | - | configuration set, stop is idempotent |
| 7b | Android service | - | TrackingService, BackgroundHost, manifest, AppEnvironment | fake host calls, manifest test |
| 8 | Docs | spec.md §8, README, .ai/*, docs/device-test-stage5.md, stale comments | | checklist has one line per unproven item |

## Global constraints

- Both platforms in every task, same names and layers (`.ai/architecture.md`). Build iOS and Android per task.
- TDD: write the failing test, see it fail for the right reason, implement, see it pass. Hand-written fakes only
  (`.ai/testing-guide.md`); no mocking library.
- Never print, log or commit a token. Do not open `ios/Config/Secrets.xcconfig` or `android/local.properties`.
  Do not call the RTT API (all tests use fakes and fixtures). Do not invent RTT response shapes.
- iCloud: before any Gradle run `find android/app/build -name "* [0-9]*" -prune -exec rm -rf {} +`; never build into
  the repo (no `-derivedDataPath build`). Run one platform build at a time; `./gradlew --stop` afterwards. A Gradle
  `UP-TO-DATE` test task is not evidence: use `cleanTestDebugUnitTest testDebugUnitTest`.
- Commands: iOS `cd ios && xcodegen generate && xcodebuild test -scheme TrainAlarm -destination "platform=iOS Simulator,name=iPhone 17 Pro" -quiet`
  (focused: add `-only-testing:TrainAlarmTests/<Class>`). Android `cd android && ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew --offline :app:testDebugUnitTest --tests '<pattern>'`;
  full: `:app:cleanTestDebugUnitTest :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug`.
- Focused test classes: iOS `RttProviderTests`, `AccessTokenSourceTests`, `TrackerConfigTests`, `SessionModelTests`, `SessionModelSettingsTests`,
  `JourneyMonitorTests`, `ScenarioTests`, `FieldLogTests`; Android the same names with `Test`.
- Baselines (iOS baseline re-run passed 2026-12-08): iOS 363 tests, Android debug 365, release 350. Report new counts per task.
- Commit per task, locally only, staging explicit paths (`git add <paths>`, never `-A`); commit format per `.ai/git.md`
  with trailer `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.
- Do not push during implementation. Every task commits locally only and every platform is verified locally.
- Do not claim device behaviour. A unit test of a seam is not proof the OS behaves; say "unit-tested".
- When `superpowers:subagent-driven-development` finishes and invokes `superpowers:finishing-a-development-branch`,
  do not present its options menu; the controller squashes, deletes spec and plan, pushes the branch and opens a PR
  into `prototype/fast-track`.
- Final task also updates `README.md` and stale `.ai/` docs (no CHANGELOG exists).

## Task 1: `rateLimited` and `Retry-After`

Tests first (both platforms, same list):
- `RttProvider`: 429 with `Retry-After: 30` throws `rateLimited(30)`; no header gives `nil`; `"abc"`/HTTP-date give `nil`;
  500 stays `http(500)`; 401-then-retry unchanged.
- `AccessTokenSource`: 429 on the exchange gives `rateLimited(retryAfter)`. iOS: `performExchange` calls `session.data(for:)`
  directly; read `Retry-After` from `http.allHeaderFields` with a small shared static parser also used by `RttProvider`
  (tests in `AccessTokenSourceTests`). Android: `HttpResult.headers` already exists (lowercase keys); no transport change.
- `JourneyTracker` maps `rateLimited` to `FailureKind.http(429)` (events unchanged). `SessionModel` board shows `.rateLimited`
  for `rateLimited` as it does today for `http(429)`.
Implement: new `ProviderError.rateLimited(retryAfter: TimeInterval?)` (Kotlin: `class RateLimited(val retryAfterSeconds: Long?)`);
update every exhaustive switch (iOS: `JourneyTracker.failureKind`, `FieldLogFormat.providerError`, `AccessTokenSource`;
Android: `JourneyTracker.failureKind`, `provider/AccessTokenSource.kt` `failureKind`, `fieldlog/FieldLogFormat.kt`, `SessionModel.describe`,
and the board catch sites in `SessionModel.kt` around lines 127 to 153). Let the compiler find any other. Cap the stored value at 900 s.
Verify: focused tests, then both full builds compile. Commit `Feature: Carry Retry-After on rate-limited responses`.

## Task 2: `PollCadence`, backoff and `maxFixAge`

Tests first: `PollCadence` (pure): >60 min to `scheduledFire` gives 180 s; exactly 60 min gives 90 s; 20 to 60 min gives 90 s;
exactly 20 min and under gives the base; nil or past gives the base. Backoff: first 429 waits `max(retryAfter ?? 0, interval)`,
then doubles per consecutive 429, caps 600 s, resets on a success; `retryAfter` 900 is honoured, never exceeded.
Tracker tests with `FakeClock.sleepDurations` (add it to both fakes) and `FakeProvider` able to throw `rateLimited`: the next
sleep after a 429 is the backoff; after success the cadence; the alarm is not rescheduled by a 429.
`TrackerConfig.maxFixAge` is NOT changed (the Nearest lookup in `SessionModel` and the field-log decorator read it). Add
`TrackerConfig.monitorMaxFixAge = 540` (3 x the slowest 180 s cadence) and make only `JourneyMonitor` use it (both fix filters);
test two fixes 180 s apart both survive in the monitor, and that `maxFixAge` is unchanged (`TrackerConfigTests`).
Implement `PollCadence` in `Tracking/`/`tracking/`; `JourneyTracker` computes each wait (it reads `state.scheduledFire`)
and owns the 429 counter. Verify: full tracker test classes on both platforms. Commit `Feature: Slow the poll cadence and back off on 429`.

## Task 3: `ActiveJourneyStore`

Record `{serviceId, boardingId, destinationId, leadMinutes, alarmAt, eta}` (epoch-second `Double`/`Long`; `eta` optional).
Protocol/interface `ActiveJourneyStoring` with `load() -> Record?`, `save`, `clear`; real stores: iOS `UserDefaults` JSON;
Android `KeyValues` string (JSON via `org.json`); in-memory fakes in tests. Tests: round trip with and without eta, clear,
overwrite, corrupt data returns nil. Commit `Feature: Persist the active journey`.

## Task 4a: `resumedFire` seed and record writes

New `SessionModel` init parameters (`activeJourneys` here; `BackgroundHost` in 7b) are DEFAULTED (in-memory or no-op) so
existing construction sites (`SessionModelTests`, `ScenarioTests`, Android `SessionModelTest`/`ScenarioTest`, `AppEnvironment`)
keep compiling. Tests first: `JourneyMonitor.start(snapshot:now:resumedFire:)` via `MonitorHarness` (unchanged ETA gives zero
`schedule` actions, a shifted ETA one); the record is saved only in the `alarmScheduled` callback (a refused schedule keeps the
old record), overwritten at `start()`, cleared on `imOff` (also when stop throws), on `arrived`, and whenever phase becomes
`ended`. Commit `Feature: Save the active journey and seed the monitor on resume`.

## Task 4b: `resumeIfNeeded` and its wiring

Tests first on `SessionModel` with the fakes. `resumeIfNeeded`: happy path (phase tracking, one tracker, location started,
no prompts, null-delegate prompter on Android); expired record (`eta + 1h`; with nil eta `alarmAt + 1h`); `alarmAt <= now`;
fetch failure / 429 / missing stations keep the record and stay home; unchanged ETA gives zero `schedule` calls, a shifted ETA
one (end to end through the model); resume racing `start()`; double
resume gives one tracker; `returnHome` during resume; resume ignored when phase is not `selecting`; no usable record calls
`LocationControl.stop()`; an eta after midnight; demo mode never resumes.
Implement per the spec's "Resume safety" and "Record lifecycle". iOS: the call lives in a `.task` on `RootView` (not in demo mode; it may re-run, which `isResuming` absorbs; whether a
scene-less significant-change relaunch reaches it is a device-test item). Android: call from `MainActivity.onCreate` (real mode). Commit `Feature: Resume an active journey after the app was killed`.

## Task 5: permission kind `backgroundLocation`

Tests first: fake gateway: `start()` never calls `request(.backgroundLocation)`; `settingsPermissionKinds` includes it last;
iOS `SystemPermissions` status mapping through a small seam (authorizedAlways granted; whenInUse is notDetermined until `askedAlways`
is set then denied; request returns at once when already asked or When-In-Use not granted; the 15 s timeout returns the current
status). Android: `ACCESS_BACKGROUND_LOCATION` granted/denied/notDetermined via the existing platform fake. Update all exhaustive
switches and fakes (spec list). Commit `Feature: Add a settings-only background location permission`.

## Task 6: UI copy and Settings rows

Tests: the footer string for location on and off is a pure function tested on both platforms; Settings rows exist for
`backgroundLocation` (iOS and Android) and battery (Android only; status via a fake `BatteryOptimisation` seam). Remove
"Keep the app open for live updates." from both tracking screens. Keep the look consistent with existing components
(`Components.swift`/`Components.kt`). iOS: retake affected screenshots with `tools/screenshots/ios.sh` (`SCENARIOS="tracking settings"`; needs a booted
simulator, so not while tests run) and view them; the Android script has never been run (no emulator), so Android has no screenshots. Commit `Feature: Tell the truth about background tracking in the UI`.

## Task 7a: iOS background location

`LocationControl` is declared in `ios/Sources/TrainAlarm/App/Permissions.swift`; adding `startJourneyTracking()` means updating
that file, `CoreLocationSource`, and the existing `FakeLocationControl` in `SessionModelNearestTests.swift` and any other conformer
(or give the protocol an extension default of `start()`). Android's `LocationControl` (Permissions.kt) is deliberately unchanged:
its foreground service, not the location control, provides background execution.

Tests first with a fake `LocationManaging`: `startJourneyTracking()` sets the three properties, creates one session, starts
significant-change only when Always is granted; `stop()` stops updates, invalidates the session, stops significant-change, and is
safe twice; plain `start()` (Nearest) sets none of the background properties. `SessionModel.start()` and resume call
`startJourneyTracking()`; `useNearestStation` keeps `start()`. Verify iOS Debug and Release builds compile. Commit
`Feature: Keep location updates alive in the background on iOS`.

## Task 7b: Android foreground service

Split in two commits if large: (i) the `BackgroundHost` seam and the `SessionModel` calls with tests (a defaulted no-op
parameter); (ii) the real service, manifest and manifest test. Tests first: `BackgroundHost` fake records `start`/`update`/`stop`; `SessionModel` starts it only when location is granted, updates
its text on ETA changes, stops it on `imOff`, `arrived`, and failed resume; a manifest test (read `File("src/main/AndroidManifest.xml")` relative to the module dir; assert on the NEW service by name,
not the existing `AlarmService`) asserts the
`<service>` with `foregroundServiceType="location"`, `exported="false"`, and the two permissions. Implement `TrackingService`
(notification channel "Journey tracking", ongoing notification with an "I'm off" action and a tap action; `START_STICKY`;
`stopWithTask` false; try/catch around `startForeground`; null-intent restart calls resume via `AppEnvironment.get(...)`; `stopSelf()` when
resume finds nothing), the real `BackgroundHost`, manifest entry and updated comment, KDoc fix in `AppEnvironment`. Verify
`assembleDebug assembleRelease lintDebug` and the unit suites. Commit `Feature: Add the Android tracking foreground service`.

## Task 8: docs

`docs/device-test-stage5.md` (like `docs/field-test.md`): one numbered line per unconfirmed item (spec items 1 to 8) with exact steps, the
log lines or observations to capture and a pass/fail definition, for the iPhone and for a future Android phone; how to pull the field log.
`docs/spec.md` §8 Stage 5 status ("built, unit-tested, device-pending; not DONE"; move the Retry-After gate note), README, `.ai/architecture.md`
(new types), `.ai/tech-stack.md` (cadence: 60 s base, 90/180 s when far), `.ai/testing-guide.md`, the stale "Stage 5" comment in `AppEnvironment.kt` (the manifest comment is fixed in 7b). Add the Stage 5 steps to `docs/needs-xavier.md`. Commit `Docs: Document Stage 5 and its device checklist`.
