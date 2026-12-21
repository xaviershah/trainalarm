# TrainAlarm — technical spec (extract for coding sessions)

This is the condensed, code-relevant extract of the full product spec.
The full spec (competitive research, UX flow detail, visual references)
lives in the published artifact — ask Xavier for the link if it's not
already in context.

## 1. Core loop

1. User selects a journey: origin, destination, and the specific service
   from a live departure board (manual selection only in v1 — no
   auto-detection of the boarded train yet).
2. App tracks the journey: polls live data + GPS.
3. Alarm fires at a configurable lead time before arrival, escalating in
   urgency, with an always-visible "I'm off" dismiss.

## 2. Data model (shared concept, implemented per platform)

- `Station` — id, name, coordinates, country, provider-specific code(s).
- `Stop` — a station within a journey, with scheduled + live estimated
  arrival/departure.
- `Journey` — origin, destination, ordered list of `Stop`s.
- `Service` — a specific train run on a specific day (operator, service
  ID, its `Journey`).
- `TrainDataProvider` interface — station lookup, live departure boards,
  a service's full stop timetable, live running/delay info. All tracking/
  ETA/alarm logic depends only on this interface, never on a raw API
  response shape directly.

## 3. UK provider (v1) — RttProvider implemented

The legacy RTT pull API at `api.rtt.io` is being decommissioned
**30 September 2026** and was never built against. `RttProvider` targets
RTT's next-generation bearer-token API instead, whose real OpenAPI spec
Xavier retrieved directly (JS-rendered Swagger docs, so it couldn't be
fetched by URL) and which is now checked into
`downloads/RTT.GH.API-spec` at the repo root for reference. Requires a
paid subscription via api-portal.rtt.io (no free tier found as of this
research pass) — accepted as the v1 cost.

**Verified facts this implementation relies on** (see the spec file for
the full schema):
- Base URL `https://data.rtt.io`, bearer-token auth (`Authorization:
  Bearer <token>`). The token you are given is a long-life **refresh**
  token: `GET /api/get_access_token` returns an access token valid for about
  20 minutes (verified 2026-12-07), and the app exchanges it.
- `/gb-nr/location?code=<CRS>&timeFrom=<ISO8601>` — a departure board:
  one `NetworkRailLocationLineUpObject` per service, with *only that
  station's* temporal data, not the full calling pattern.
- `/gb-nr/service?uniqueIdentity=<id>` — full stop-by-stop detail via
  `service.locations[]`, each with `location` (station identity) and
  `temporalData.{arrival,departure}` (each an `IndividualTemporalData`:
  `scheduleAdvertised`, `realtimeForecast`, `realtimeEstimate`,
  `realtimeActual`, `isCancelled`).
- No free-text station search endpoint — resolution from a name a user
  types to a CRS/TIPLOC code needs a static station dataset. It is now
  built: `data/stations.json` (2,626 Great Britain stations from NaPTAN
  under OGL v3.0, see `data/STATIONS-SOURCE.md`), loaded by
  `StationDirectory` on both platforms. The app's station picker
  searches `StationDirectory` directly (Stage 4); `RttProvider.searchStations`
  still deliberately throws rather than guess at an endpoint that doesn't exist.
- `GeographicLocation` has no coordinates — GPS lat/lon comes from that
  same station dataset (`StationDirectory`), not from RTT.
- `uniqueIdentity` is `gb-nr:<identity>:<date>` on a board, but
  `/gb-nr/service` takes `<identity>:<date>` (the `gb-nr:` prefix is dropped).
- Live times carry no UTC offset and are read as Europe/London local time.
  This can only be proven on a British Summer Time date (see the Stage 6 gates).
- Board `origin` / `destination` entries carry no `shortCodes`.
- Rate limits: 10 a minute, 100 an hour, 1,000 a day, 10,000 a week, reported
  in `X-RateLimit-*` headers, with `Retry-After` on a 429.

Production migration target once the RTT integration is proven out:
National Rail's Darwin feed via the National Rail Data Portal (free
in principle, registration is a slower form-based approval process) —
confirm hands-on before relying on it.

## 4. Live-change handling (must be built, not bolted on later)

- **Delay**: destination ETA shifts → recompute alarm fire time → reschedule
  the notification, but only on a meaningful shift (60s or more, measured
  against the currently scheduled time), to avoid churn.
- **Calling-pattern change**: re-check the *whole* stop sequence each poll,
  not just the destination's time. If the destination drops out of the
  calling pattern (diversion/early termination/cancellation), that's a
  distinct, urgent alert — not a delay, and not silence.
- **Feed outage**: fall back to last-known trajectory + GPS-derived pace;
  keep retrying the live poll on schedule.

Poll interval: 60s base while a journey is active; 90s when the alarm is 20 to 60 minutes away and 180s when it is more than 60 minutes away (`PollCadence`, Stage 5). After a 429 the next poll waits at least `Retry-After`, with a doubling backoff capped at 600s.

## 5. Alarm delivery

- **iOS**: AlarmKit (iOS 26+) — lets third-party apps fire alarms that
  bypass Silent/Focus mode, same standing as the built-in Clock app. Do
  *not* build against the old Critical Alerts entitlement path — Apple's
  manual review restricts that to health/safety/security apps and a train
  alarm would likely be rejected. Needs `NSAlarmKitUsageDescription` in
  Info.plist; no entitlement was required for the device build (iPhone 12 Pro,
  iOS 26.6.1, free Apple ID).
- **Android**: exact alarms are gated by default since Android 14
  (`SCHEDULE_EXACT_ALARM` needs explicit user grant via
  `ACTION_REQUEST_SCHEDULE_EXACT_ALARM`, or use `USE_EXACT_ALARM` which is
  pre-granted but restricted by Play policy to alarm-clock/calendar
  category apps). A background location service needs
  `FOREGROUND_SERVICE_LOCATION` + `ACCESS_BACKGROUND_LOCATION`. Battery-
  optimisation allowlisting is the standard extra step for reliability.
  Implementation: `AlarmManager.setAlarmClock` (needs `SCHEDULE_EXACT_ALARM`,
  checked with `canScheduleExactAlarms()`), a `mediaPlayback` foreground
  service started from the alarm receiver, and a full-screen-intent
  notification (`USE_FULL_SCREEN_INTENT`; `systemExempted` is the recorded
  fallback type). Not yet verified on a device.
- **Not built (found in the 2026-12-10 project review):** a separate timetable-based
  local notification as a fallback. What exists instead is the alarm itself: it is
  registered with the OS (AlarmKit, `AlarmManager.setAlarmClock`) when tracking
  starts and is moved as live times change, so if the app is killed it still rings
  at the last accepted time (verified on iOS after a force-quit, Stage 3). It will
  not move for later delays while the app is dead. Decide whether a second,
  independent notification is worth building; until then no text may promise one.

## 6. Decided

- **Name**: TrainAlarm.
- **Platform**: native. Separate Swift/SwiftUI (iOS) and Kotlin/Jetpack
  Compose (Android) codebases — no React Native / Flutter. Rationale:
  almost none of the hard part (AlarmKit, Android's exact-alarm/foreground-
  service permission model) is shareable code either way, and React
  Native's leading background-location library needs a paid Android
  licence for release builds.

## 7. Open (not yet decided)

- Minimum iOS version acceptability, given AlarmKit requires iOS 26.
- Monetisation model, if any.
- RTT token distribution: RTT's terms forbid a token inside a distributed app, so builds with a token are
  for the developer's own devices only. A small backend proxy that holds the token is needed before any beta.
  A reference proxy now exists (`tools/proxy`, not deployed); see the Stage 6 gates and `docs/release-prep.md`.
- Multi-leg/connection journeys, auto-detection of boarded train, and a
  second country's data provider are all explicitly deferred (v2/v3).

## 8. Stages

At a glance (details per stage below; "device-pending" means unit-tested but never run on a phone):

| Stage | What | State |
|---|---|---|
| 0 | Repo scaffold | Done |
| 1 | Journey model, RTT provider, station data | Done |
| 2 | Tracking, ETA, live-change logic | Done |
| 3 | Alarm delivery | iOS verified on a device; Android device test pending, NOT done |
| 4 | UI build | Built; iOS seen in the simulator, Android never seen |
| 4b | Map screen, tab bar, platform number | Built on both platforms; verified by unit tests and iOS simulator screenshots; not verified on a device, Android never seen running (`docs/device-test-map.md`) |
| 4c | Route search with changes (Plan tab) | Built on both platforms; verified by unit tests, the live planner probe, Release string checks and iOS simulator screenshots (demo data); not verified on a device, against live RTT, or on Android at all (`docs/device-test-route-search.md`) |
| 5 | Background hardening | Built, device-pending, NOT done |
| 6 | Closed beta gates | All open: proxy not deployed, RTT agreement, BST capture, device runs |
| 7 | Store submission | Drafts only (`docs/store-prep.md`); nothing submitted |

0. Repo scaffold (this stage).
1. Journey model & UK provider (RTT) — DONE. `Station`/`Stop`/`Journey`/
   `Service` model, `TrainDataProvider` interface, and a concrete
   `RttProvider` (departure board + full service lookup) on both
   platforms, unit-tested against fixtures built from RTT's real verified
   schema (§3), including the departure board (no real captured RTT
   responses are in the repo yet). A pre-Stage-2 audit added a typed
   `ProviderError` (network / http / malformed / notImplemented) shared by
   both platforms, per-activity cancellation, `displayAs` and `hasArrived`
   on `Stop`, 10s Android timeouts, and HTTP 204 handling (an empty
   departure board). The station dataset is now built (`data/stations.json`,
   2,626 GB stations from NaPTAN under OGL v3.0, with `StationDirectory`
   on both platforms for CRS lookup, name search and coordinates). The picker
   searches the directory (Stage 4), Settings shows the OGL attribution, and
   `RttProvider.searchStations` stays unwired. Known gaps: 11 Elizabeth
   line codes (e.g. PDX, FDX) have no NaPTAN coordinates and are absent;
   names are NaPTAN's (e.g. "Edinburgh", not "Edinburgh Waverley").
2. Tracking, ETA & live-change logic — DONE. Ships when: on both platforms a
   `JourneyTracker` driven by fixture-based fakes (provider, clock, location
   source, alarm scheduler) produces the expected events and scheduler calls
   for delay, drop-out, cancellation, outage with and without GPS, recovery,
   flapping, the past-fire clamp, scheduler refusal and arrival, including the
   60s reschedule threshold; all unit-tested, no UI. The pure `JourneyMonitor`
   holds the logic; `JourneyTracker` is the poll loop and event stream.
   The real `AlarmScheduler` implementations arrived in Stage 3. The real clock, GPS plumbing and app wiring arrived in Stage 4. Background execution is built in Stage 5 (device-pending). On Android a blocking `HttpURLConnection` read cannot be
   interrupted, so `stop()` can lag by up to the 10s timeout. Once an alarm's
   scheduled time has passed, a later slip never re-arms it. Tracking ends
   itself only on arrival: while the destination is lost or cancelled or the
   feed is down, the caller ends it with `stop()`.
3. Alarm delivery spike — highest risk, real-device test only, both
   platforms, success = alarm fires locked+silent at a scheduled time.
   **Status: iOS verified on device, Android built and unit-tested, device test
   pending. Not DONE.** `AlarmKitScheduler` (iOS) and `ExactAlarmScheduler` plus
   a foreground service (Android) are built and unit-tested, with debug-only
   harnesses. iOS verified on a real iPhone 12 Pro, iOS 26.6.1, on 2026-11-12:
   a 60 s alarm fired with the phone locked, the silent switch on silent and a
   Focus mode on; a cancelled alarm did not fire; the alarm still fired after
   the app was force-quit; denied authorization made `schedule` throw; 0 s and
   past times fired at once; scheduling twice left one alarm; cancelling while
   ringing stopped it. Ships when: on a physical Android 14+ phone the same
   holds, plus the exact-alarm, notification and full-screen-intent denied
   paths behave as in §5. A simulator or emulator result is not a pass. Also
   fixed: the Android tracker `cancel()` is guarded, and `start()` after
   `stop()` is a no-op on both platforms.
4. UI build — built; checked in demo mode and on the iOS simulator. The token exchange, service identity and time parsing were checked against real RTT responses on 2026-12-07 (read-only) and are fixture-tested on both platforms; the foreground field run on an iPhone against live RTT data (`docs/field-test.md`) was done on 2026-12-07 and passed: a normal journey (13 clean polls, the live ETA matched another source, the alarm rang at the logged time), one forced live 401 recovered by one token exchange and one retry, losing the data feed (airplane mode) fell back to a last-known estimate and recovered, tracking with location off kept working from train data (the user was not told: fixed by the "Location is off" card), and every lead-time minute 1 to 30 was selectable. Not yet seen: the GPS-pace estimate (it needs the user moving) and any British Summer Time date. Android unseen. Core screens on both
   platforms (home with nearest station, confirm, tracking with a live route timeline (a header, then one row per stop with live times and an estimated train position), ringing, ended, settings) in a
   dark and a light theme (orange `#F36509`, near-black `#201D1C`, teal `#015D67`; Anton and Doto fonts), a
   debug demo mode needing no token, and screenshots in `docs/ui-screenshots/`. The Android screens compiled,
   passed tests and lint, but were never seen (no emulator), so there are no Android screenshots yet. Not done:
   the GPS-pace estimate while moving, alarm delivery (the iOS ring signal, the AlarmKit button text and
   tint and the Settings test alarm are unit-tested but not checked on a device), and background tracking (built in Stage 5, device-pending). The lead-time ruler picks any whole minute from 1 to 30 (a follow-up to Stage 4): the iOS ruler and its four screenshots were seen in the simulator; the Android ruler was compiled and unit-tested only, never seen.
4b. Home, tab bar and route map — own spec (`docs/superpowers/specs/2026-12-13-home-and-map-design.md`). Built on both platforms:
   a bottom tab bar (Plan, Journey, Settings; hidden while the alarm rings), the platform number on board rows ("Plat N"), and a
   route map at the top of the Journey tab: the line, the stops and an estimated train marker drawn with MapLibre (iOS 7.1.0, Android
   12.3.1) over OpenFreeMap vector tiles, in a dark and a light style kept in `data/map/`, with the map credit in Settings. The
   route timeline stays under the map as the accessible description. Verified by unit tests on both platforms and iOS simulator
   screenshots (tiles off or broken only). Not verified: a device, real tiles, any Android runtime (the Android map was never seen
   running), the accuracy of the estimated position. The checklist is `docs/device-test-map.md`.
4c. Route search with changes (Plan tab) — own spec (the route-search design spec (first commit of the route-search PR; removed from the tree on merge); data source and live test in `docs/route-search-data-sources.md`). Built on both platforms: predictive station search (`StationRanker`), a planning layer (`JourneyPlanner`, `MotisPlanner`, `MotisMapper`) that returns timetable journeys with changes from MOTIS 2 (Transitous), journey detail, Save for later, Recent searches, Past journeys, and Track a train leg: the leg is matched to a live RTT service (`LegMatcher`) and then follows the unchanged confirm, alarm and tracking flow, one leg at a time. RTT stays the only live source; the planner is schedule-only. The public Transitous server is used by Debug builds only; Release ships the planner off unless a https `PLANNER_BASE_URL` is set. Ships when: the checks in the design's section 2 pass.
   Verified: mapper, planner client, stores, leg matcher, plan wording and session-model unit tests on both platforms; the live probe `tools/planner/probe.py check` (PASS, 99 checks, 11 cases, final gate run) against the public server; the shared fixtures and `tools/fixtures/sync_planner.sh --check`; Release builds on both platforms contain no `api.transitous.org` and no `DemoPlanner`; the iOS Plan screens in the simulator in dark mode with demo data, plus one accessibility-XXXL pass.
   Not verified: leg matching against live RTT; whether a planner trip UID equals an RTT service identity (the board route is the assumed fallback); any real device run (alarm delivery, Track flow, kill and resume); any Android screen running (no emulator on the build machine: Android UI is verified by build and unit tests only); light mode and VoiceOver on iOS; British Summer Time behaviour on a device (the conversion is unit-proven only); a self-hosted planner; the public server's timetable ends 2027-05-14. Open decisions for Xavier are in `docs/needs-xavier.md`.
5. Background-reliability hardening — dedicated stage; this is the #1
   failure mode across every competitor found in research.
   **Status: built and unit-tested on both platforms, device-pending. NOT DONE.**
   Built (the design spec was deleted after the merge, as the workflow requires; this entry is the record): a persisted active
   journey and `SessionModel.resumeIfNeeded()` (resume after the app is killed, never re-ringing an alarm that
   has passed); `Retry-After` parsing, `PollCadence` (60 s base, 90 s / 180 s when far) and 429 backoff; a
   settings-only `backgroundLocation` permission (Always on iOS, `ACCESS_BACKGROUND_LOCATION` on Android);
   iOS `CLBackgroundActivitySession`, background updates and significant-change monitoring; an Android
   `location` foreground service with an "I'm off" action, a battery-settings row and truthful footer copy.
   Ships when: the checks in `docs/device-test-stage5.md` pass on a real iPhone and a real Android 14+ phone.
   Unproven (no check has been run): a Swift sleep and `URLSession` loop staying alive while backgrounded on
   iOS; relaunch after a force-quit and creating the background session from a relaunch on iOS 26; the iOS
   `CLLocationManager` property combination; the Android `START_STICKY` restart from the background, swipe
   from recents (OEM variation), whether the service notification can be dismissed; and the behaviour of a real
   429. Android has never been seen on a device, so all Android Stage 5 UI and the Stage 3 alarm tests are
   still pending. CI green says nothing about device behaviour.
6. Closed beta (TestFlight / Play internal testing). Release gates, all open:
   - a live capture of a board and a service on a British Summer Time date (the 2026-12-07 captures are GMT, so the offset-less local-time rule is not yet proven against BST);
   - `Retry-After` and the slower cadence are built and unit-tested in Stage 5 (60 s base, 90/180 s when far, 429 backoff); how a real 429 behaves on a device is unproven, so the gate stays open until a log shows one handled or a beta run stays under 100 requests an hour;
   - a backend proxy, so no RTT token ships in the app: a reference proxy is built (`tools/proxy`, Python standard library, 98 unit tests,
     CI job `proxy.yml`) and both apps can use it in Release through a build setting (iOS `RTT_PROXY_BASE_URL`, Android `-Prtt.proxyBaseUrl`;
     Release never reads a token). Gate still open: the proxy is NOT deployed, per-user quota and app attestation are open, no real RTT call
     has gone through it, and the RTT commercial agreement is open (`docs/release-prep.md`);
   - the commercial agreement with Realtime Trains (still open); the credit in the app now exists (Settings > About: "Train times: Realtime Trains" and "Realtime Trains terms", both tappable links), and the agreement may still ask for other wording;
   - a check of the fixture terms (the live-derived fixtures are checked into the repo).
7. Store submission (AlarmKit review on iOS; exact-alarm category
   qualification on Android).
