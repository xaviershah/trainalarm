# TrainAlarm

An alarm that knows which train you're on — and wakes you before your stop,
not somewhere near it. Tracks the specific UK rail service you board, blends
live delay data with GPS, and fires a loud, Do-Not-Disturb-overriding alarm
a configurable number of minutes before arrival.

Full product spec, competitive research, and the staged build plan live in
[`docs/spec.md`](docs/spec.md) (source of truth — this README is just the
front door).

## Repo layout

- `ios/` — native iOS app (Swift, SwiftUI, AlarmKit). See `ios/README.md`.
- `android/` — native Android app (Kotlin, Jetpack Compose). See `android/README.md`.
- `data/` — station dataset (`stations.json`) and its source note.
- `tools/stations/` — Python scripts that generate and sync the dataset.
- `tools/map/` — syncs the map styles in `data/map/` into both apps (Python standard library, tests).
- `tools/proxy/` — reference RTT token proxy (Python standard library, tests, not deployed). See `tools/proxy/README.md`.
- `tools/planner/` — `probe.py`, the manual live check of the journey planner's response shape (network, not in CI); `tools/fixtures/planner/` holds the recorded responses and `tools/fixtures/sync_planner.sh [--check]` copies them into both apps' tests.
- `docs/` — spec, architecture notes, release and store prep, known minors, per-stage plans, the UI mockup (`ui-mockup/`), screenshots
  (`ui-screenshots/`) and `ux-reference/` (other designers' inspiration images, kept for private
  reference: remove them before the repo is made public).

No code is shared between `ios/` and `android/` — only the `TrainDataProvider`
contract and the overall architecture, documented in `docs/spec.md`, are
shared. Each platform is a fully separate native codebase.

## Status

Stages 1-2 done (journey model, UK provider, station data; tracking, ETA and
live-change logic). Stage 3 (alarm delivery spike, real device only): iOS
verified on a real iPhone, Android built and unit-tested, Android device test
pending, so not yet done. Stage 4 (UI build): both platforms have the core
screens (home, confirm, tracking, ringing, ended, settings) and a debug demo
mode that needs no RTT token. The iOS screens were seen in the simulator and
have screenshots in `docs/ui-screenshots/ios/`. The Android screens compiled and
passed unit tests and lint but have never been seen on an emulator or device, so
there are no Android screenshots yet. The token exchange, service identity and time
parsing were checked against real RTT responses (read-only) and are fixture-tested, and the
foreground field run on an iPhone against live RTT data (`docs/field-test.md`) passed on
2026-12-07 except the GPS-pace estimate, which needs the user moving. No alarm delivery was
checked by Stage 4. Stage 5 (background tracking: resume after the app is killed, `Retry-After` and a slower poll cadence, an Always-location setting, an Android foreground service) is built and unit-tested on both platforms but device-pending and NOT DONE: nothing about it has run on a phone yet. The checklist is `docs/device-test-stage5.md`.
On the `prototype/fast-track` branch, after Stage 5: the tracking screen has a live route timeline (stop-by-stop times and a labelled estimated position), Settings credits Realtime Trains with links, and Release builds can use the token proxy through a build setting (`docs/release-prep.md`; nothing deployed, no real call through the proxy yet). Store texts and a privacy policy are drafted in `docs/store-prep.md` (nothing submitted). None of it has run on a real device beyond the earlier iOS field run, and Android has never been seen running.
Stage 4b (home and map): both platforms have a bottom tab bar (Plan, Journey, Settings), the platform number on board rows and a route map at the top of the Journey tab (MapLibre, OpenFreeMap tiles). The Journey tab's map also shows an estimated train marker. Built and unit-tested on both platforms; the iOS screens were seen in the simulator with tiles off or broken only (screenshots, no device). Not seen on a device, with real tiles, or on Android at all. The checklist is `docs/device-test-map.md`.
Route search (Plan tab, branch `feature/route-search`, stacked on the home-and-map work): Plan tab search with predictive station names (`StationRanker`), journeys with changes from a timetable planner (MOTIS 2, the engine behind Transitous), journey detail, Save for later, Recent searches, Past journeys, and Track a train leg through the existing RTT flow (a leg is matched to a live RTT service first). Design: the route-search design spec (first commit of the route-search PR; removed from the tree on merge); data source: `docs/route-search-data-sources.md`. Verified: mapper, planner client, stores, leg matcher and session-model unit tests on both platforms, the live probe (`tools/planner/probe.py check`), Release builds with no public server address and no demo planner in the binary, and iOS Plan screens in the simulator with demo data. NOT verified: live RTT leg matching, anything on a phone, any Android screen running, VoiceOver and light mode on iOS. The run sheet is `docs/device-test-route-search.md`.
See `docs/spec.md` §8 for the full stage list.

## Running the app

- **Demo (debug builds, no token needed):** a debug build without an RTT token opens in
  demo mode with scripted trains from King's Cross to Edinburgh. iOS also takes
  `-scenario <name>` and Android the `scenario` intent extra, to open one screen directly
  (`home`, `board`, `confirm`, `tracking`, `tracking-late`, `tracking-at-stop`, `tracking-long`, `cancelled`, `dropped`,
  `feed-lost`, `alarm-not-set`, `ringing`, `ended`, `settings`, and the route-search ones `plan`, `plan-results`, `plan-detail`,
  `plan-empty`, `plan-error`, `plan-next`: 20 in all; they use a canned planner, no network).
- **With an RTT token (your own devices only):** iOS: copy `ios/Config/Secrets.xcconfig.example`
  to `ios/Config/Secrets.xcconfig` and paste the token. Android: add
  `rtt.accessToken=<token>` to `android/local.properties`. The value is the long-life **refresh**
  token (debug builds, your own devices only); the app exchanges it for a short-lived access token.
  Both files are gitignored. Debug builds also keep a redacted field log, shared from the developer
  alarm harness in Settings; the manual phone tests are `docs/field-test.md` (foreground) and `docs/device-test-stage5.md` (background, not yet run). Only debug
  builds read the token (release builds never contain one), because RTT's terms forbid shipping a
  token inside a distributed app. Release builds talk to a proxy instead (`tools/proxy`, `docs/release-prep.md`), which is not deployed yet.
- **Journey planner (no secret):** iOS: copy `ios/Config/Planner.xcconfig.example` to `ios/Config/Planner.xcconfig` (gitignored) and set
  `PLANNER_BASE_URL` (and `PLANNER_CONTACT`). Android: Gradle properties `-Pplanner.baseUrl=...` and `-Pplanner.contact=...`. A **Debug build with no
  `PLANNER_BASE_URL` queries the public Transitous server on every search** (open-source and non-commercial terms, best effort, about 720 plan requests
  a day shared by all users; the `User-Agent` must carry the app name, version and a contact from `PLANNER_CONTACT`, which is blank until Xavier supplies one).
  A **Release build without a valid https `PLANNER_BASE_URL` ships with the planner off** (the Plan tab behaves as before). Details: `docs/release-prep.md`.
- **Faster demo:** add `-demo-speed 60` (iOS launch argument) or `--ei demoSpeed 60` (Android intent
  extra) to run the demo clock 60 times faster, so the alarm and the arrival happen within minutes.
- **Screenshots:** `tools/screenshots/ios.sh` regenerates `docs/ui-screenshots/ios/`.
  `tools/screenshots/android.sh` (needs a running emulator) is committed but has never been run.

## Station data

`data/stations.json` lists 2,626 Great Britain rail stations (`crs`, `name`,
`lat`, `lon`), generated from NaPTAN (Department for Transport) under the Open
Government Licence v3.0. Attribution wording and the exact source are in
[`data/STATIONS-SOURCE.md`](data/STATIONS-SOURCE.md); the attribution is
shown on the Settings screen. Names are NaPTAN's, and 11 Elizabeth line
codes with no NaPTAN coordinates are absent.

To regenerate, follow the "Regenerating" steps in `data/STATIONS-SOURCE.md`
(download the NaPTAN rail XML, run `tools/stations/generate_stations.py`, then
`tools/stations/sync_stations.py` to copy it into both app bundles). Tests:
`python3 -m unittest discover -s tools/stations -p "test_*.py" -v`.
