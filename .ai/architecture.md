# Architecture

Source of truth: `docs/spec.md`. This file is the short version.

## Folder structure

```
TrainAlarm/
├── ios/                 Native iOS app (Swift/SwiftUI), XcodeGen project
│   ├── Sources/TrainAlarm/{App,Models,Providers,Tracking,Alarm,Planning}/
│   └── Tests/TrainAlarmTests/{Model,Provider,Tracking,Fixtures}/
├── android/             Native Android app (Kotlin/Compose)
│   └── app/src/{main,test}/java/com/trainalarm/app/{model,provider,tracking,alarm,planning}/
├── data/                stations.json (UK station dataset, NaPTAN) + STATIONS-SOURCE.md; map/ (the two map styles)
├── tools/stations/      Python generator + sync scripts for stations.json (build-time only)
├── tools/map/           Python stdlib style sync + check for the map styles in data/map/
├── tools/proxy/         Python stdlib RTT token proxy (reference, not deployed)
├── tools/planner/       probe.py: manual live check of the MOTIS planner response (network, not in CI)
├── tools/fixtures/      shared recorded responses; planner/ + sync_planner.sh [--check] copy them into both test trees
├── docs/spec.md         Product + technical spec, stage plan (§8)
├── downloads/RTT.GH.API-spec   Real RTT API schema — read before touching the parser
└── .github/workflows/   ios.yml, android.yml (CI)
```

## Where new code goes

One folder/package per architectural layer, identical on both platforms:

| Layer | iOS | Android | Stage |
|---|---|---|---|
| Data model (`Station`, `Stop`, `Service`, `Journey`) | `Models/` | `model/` | 1 (done) |
| Rail data (`TrainDataProvider` + `RttProvider`, which gets its bearer token from an `AccessTokenSource`, or runs with no auth against an injected base URL in proxy mode) | `Providers/` | `provider/` | 1 (done) |
| Station directory (`StationDirectory`: CRS lookup, name search, which calls `StationRanker`) | `Providers/` | `provider/` | done |
| Station ranking (`StationRanker`, pure: CRS, prefix, word prefixes, substring, one-edit fuzzy; max 12) | `Providers/StationRanker.swift` | `provider/StationRanker.kt` | route search |
| Journey planning (see the table below) | `Planning/` | `planning/` | route search |
| Tracking, ETA, live-change logic | `Tracking/` | `tracking/` | 2 (done) |
| Alarm delivery (`AlarmKitScheduler` / `ExactAlarmScheduler` behind `AlarmScheduler`; Android device test pending) | `Alarm/` | `alarm/` | 3 |
| UI: screens, `SessionModel`, theme, composition root (`AppEnvironment`), debug-only `FieldLog` and its decorators (Android: `fieldlog/`) | `App/`, `App/UI/`, `App/Theme/` | package root, `ui/`, `theme/` | 4 (done) |

Stage 5 types (built, unit-tested, device-pending), same layer on both platforms:

| Type | iOS | Android |
|---|---|---|
| `PollCadence` (pure: base, 90/180 s when far, 429 backoff) | `Tracking/PollCadence.swift` | `tracking/PollCadence.kt` |
| `ActiveJourneyStore` (persisted record: UserDefaults / SharedPreferences) | `Tracking/ActiveJourneyStore.swift` | `tracking/ActiveJourneyStore.kt` |
| `SessionModel.resumeIfNeeded()` (called from the root view / `MainActivity` and the service restart) | `App/SessionModel.swift`, `App/AppEnvironment.swift` | `SessionModel.kt`, `AppEnvironment.kt` |
| `LocationManaging` seam, background session, significant change | `Tracking/CoreLocationSource.swift` | not applicable |
| `BackgroundHost` and `TrackingService` (foreground `location` service) | not applicable | `BackgroundHost.kt`, `tracking/TrackingService.kt`, `BatteryOptimisation.kt` |
| `ProviderError.rateLimited(retryAfter:)` | `Providers/` | `provider/` |
| `PermissionKind.backgroundLocation` (settings-only: in neither required nor optional kinds) | `SystemPermissions`, `SettingsView` | `SystemPermissions.kt`, `SettingsScreen.kt` |

Route timeline types (unit-tested, iOS seen in the simulator, Android never seen), same layer on both platforms:

| Type | iOS | Android |
|---|---|---|
| `RouteTimeline` (pure: rows, passed/next state, estimated position; replaces `RouteProgress`) | `App/RouteTimeline.swift` | `RouteTimeline.kt` |
| `RouteTimelineText` (pure: header, row labels, "Times as of") | `App/RouteTimelineText.swift` | `RouteTimelineText.kt` |
| `StopsReportingProvider` (wrapper that hands the latest stops to `SessionModel`, no extra calls) | `App/StopsReportingProvider.swift` | `StopsReportingProvider.kt` |

RTT endpoint choice (pure, unit-tested; the composition root is the only place config becomes a provider), same layer on both platforms:

| Type | iOS | Android |
|---|---|---|
| `RttEndpoint` (`direct(token)` / `proxy(baseURL)` / `unavailable`; `resolve` table, `validatedBaseURL`, debug override, `liveDataSetUp`, demo gate) | `App/RttEndpoint.swift` | `RttEndpoint.kt` (package root, beside `RttToken.kt`) |
| `RttProvider` base URL and no-auth mode (proxy: no `Authorization`, no token exchange, no 401 retry) | `Providers/RttProvider.swift` (`init(proxyBaseUrl:...)`) | `provider/RttProvider.kt` (`RttProvider.proxy`) |

Tab bar, platform number and route map (unit-tested; iOS seen in the simulator with tiles off or broken, Android never seen running), same layer on both platforms:

| Type | iOS | Android |
|---|---|---|
| Navigation (`AppTab` Plan / Journey / Settings, `TabState` reducer, `NavigationModel` held by `AppEnvironment`; the phase picks the tab, never pulls the user off Settings) | `App/Navigation.swift`, `App/UI/AppTabBar.swift`, `App/RootView.swift` | `Navigation.kt`, `ui/AppTabBar.kt`, `ui/RootScreen.kt` (also the Back handler and the status-bar inset) |
| "Journey in progress" (Plan tab) and "No journey running" (Journey tab) | `App/UI/JourneyRunningView.swift`, `App/UI/NoJourneyView.swift` | `ui/NoJourneyScreen.kt` (both cards) |
| `RouteMapModel` (pure: line, stops, estimated train point, bounds, derived from `RouteTimeline`; no map SDK types) | `App/RouteMapModel.swift` | `RouteMapModel.kt` |
| `MapUpdatePolicy` (pure: what to redraw each tick) | `App/MapUpdatePolicy.swift` | `MapUpdatePolicy.kt` |
| Map view (MapLibre) | `App/UI/RouteMapView.swift` | `ui/RouteMapView.kt` |
| `MapStyleLoader` (finds the bundled style; iOS debug `-map-tiles off` / `broken`) | `App/MapStyleLoader.swift` | `MapStyleLoader.kt` (no tile flag) |
| Map styles (copied from `data/map/` by `tools/map/sync_styles.py`) | `Resources/Map/` | `app/src/main/assets/map/` |
| `Stop.platform` (actual, then forecast, then planned) | `Models/Stop.swift`, `Providers/RttProvider.swift` | `model/Stop.kt`, `provider/RttProvider.kt` |

Planning layer (route search; unit-tested on both platforms, iOS Plan screens seen in the simulator with demo data, Android never seen running, nothing on a device). Kept apart from `Providers/` because it is timetable data, not live train data:

| Type | iOS | Android |
|---|---|---|
| `PlanQuery`, `PlannedJourney`, `PlannedLeg` (train / change), `PlanPage`, `JourneyPlanner` protocol, `PlanConfig` | `Planning/PlanModels.swift` | `planning/PlanModels.kt` |
| `MotisMapper` (pure: MOTIS 2 `/plan` JSON to journeys) and `MotisPlanner` (HTTP client, errors map to the existing `ProviderError`) | `Planning/MotisMapper.swift`, `MotisPlanner.swift` | `planning/MotisMapper.kt`, `MotisPlanner.kt` |
| `PlannerEndpoint` (`custom` / `unavailable`, Debug only `publicServer` and `demo`; `User-Agent`; the only place config becomes a planner) | `Planning/PlannerEndpoint.swift` | `planning/PlannerEndpoint.kt` (+ `debug/` and `release/` `PlannerEntry.kt`) |
| `DemoPlanner` (Debug only, canned journeys for `-demo` scenarios) | `App/Demo/DemoPlanner.swift` | `src/debug/.../demo/DemoPlanner.kt` |
| `LegMatcher` (a train leg to a live RTT `Service` through `TrainDataProvider`; UID route unverified, board route assumed) and `LondonTime` | `Planning/LegMatcher.swift`, `LondonTime.swift` | `planning/LegMatcher.kt`, `LondonTime.kt` |
| Saved, recent, history and plan-progress stores (one JSON value each) | `Planning/PlanStores.swift` | `planning/PlanStores.kt` |
| `PlanText` (all plan wording, pure) | `Planning/PlanText.swift` | `planning/PlanText.kt` |
| Plan flow state in `SessionModel` (search, results, detail, `trackLeg`, next-leg offer) | `App/PlanSession.swift`, `SessionModel.swift` | `PlanSession.kt`, `SessionModel.kt` |

A new feature is built on **both** platforms, in the matching layer.

## Key decisions

- **Native only, no shared code.** Separate Swift and Kotlin codebases; only the
  data model and `TrainDataProvider` contract are shared *in spec* (spec §6).
  No React Native/Flutter/KMP layer.
- **Provider boundary.** Tracking, ETA and alarm code depend only on the
  `TrainDataProvider` protocol/interface and model types — never on
  `RttProvider` or raw API JSON.
- **UK data source v1:** Realtime Trains bearer-token API. Release builds reach it only through the RTT proxy (base URL from build
  config, no token in the app); debug builds may use a token directly or a proxy URL. Darwin/NRDP is the
  later migration target (TBD — registration unverified).
- **Alarms:** iOS via AlarmKit (iOS 26+); Android via foreground service +
  exact-alarm permission. Highest-risk area; needs real-device testing.
- **Spec-first stages.** Each stage in spec §8 has a written plan before code;
  its "ships when" line is the acceptance criterion.
- **State management.** One `SessionModel` per platform (iOS `@MainActor @Observable`;
  Android Compose `mutableStateOf` with private setters). It owns the one `JourneyTracker`,
  collects its events once and exposes display state; it holds no tracking logic. Screens
  read it and call its methods. Phases: selecting, confirming, tracking, ringing, ended.
- **Dependency injection.** Constructor injection and one composition root per platform
  (`AppEnvironment`), which builds the real app or, in debug builds only, the demo app.
  No DI framework.
- **Field log.** The debug-only `FieldLog` is fed at injected seams (decorators around the provider, the tracker events,
  location fixes and the alarm scheduler), so no tracking or provider logic knows about it. Release builds never create one.
- **Station search** runs on `StationDirectory` (ranked by `StationRanker`) through `DirectoryBackedProvider`, which
  also gives RTT's stations their real coordinates. `RttProvider.searchStations` stays unwired.
- **Route search.** RTT has no journey planner, so a timetable planner (MOTIS 2) plans the journey and RTT stays the only live source: a chosen
  train leg is matched to an RTT service and then goes through the unchanged confirm, alarm and tracking flow, one leg at a time. UI and session code
  know only `JourneyPlanner`; the concrete planner appears only in the composition roots. Debug builds with no configured URL use the public
  Transitous server (its terms forbid a shipped app); Release ships the planner off unless a https `PLANNER_BASE_URL` is set.
  Design: the route-search design spec (first commit of the route-search PR; removed from the tree on merge); data source: `docs/route-search-data-sources.md`.

- **Background tracking (Stage 5).** The record of the active journey is saved when the alarm is scheduled and cleared on "I'm off",
  arrival or expiry. On launch `resumeIfNeeded()` rebuilds the tracker seeded with the saved alarm time, and never when the alarm time has
  passed (so no double ring). The driver (`JourneyTracker`) owns `Retry-After` and backoff; the pure `JourneyMonitor` does not. No device
  behaviour is confirmed yet (`docs/device-test-stage5.md`).

## TBD

- Minimum iOS version acceptability (spec §7).
