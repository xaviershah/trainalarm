# Home, navigation and route map: design

> **Status 2026-12-16: approved.** Xavier gave a fast-track mandate on 2026-12-16 (act as him on the dev side, finish everything, then bring the app to release standard). Under it the three open product choices below take the recommended option. Revised earlier after a Sonnet audit (16 findings applied).

Branch `feature/home-and-map`, base `prototype/fast-track`. Both platforms, native. This is the first of two features asked for on 2026-12-13;
the second (route search with changes) is a separate spec.

## Why

After the first real phone run Xavier called the app rubbish: no map, no real navigation, weak home. The original mockup
(`docs/ui-mockup/trainalarm-ui-direction.html`) has a map under the tracking sheet; Stage 4 deferred it ("Stage 4b") and an overnight ruling
replaced it with a timeline. This feature builds the map and a proper navigation shell.

## Verified facts (checked against the code 2026-12-15 unless dated otherwise)

- The home screen **already shows the live board inline** under From and To (`HomeView` > `BoardSection`, screenshot `docs/ui-screenshots/ios/board-light.png`):
  dot-matrix time, operator, "towards", and a status pill. The mockup's only extra is the platform number. A board row reads its data from `service.journey.stops[0]` (`HomeView.swift:133`).
- Real RTT data carries platform per location as `locationMetadata.platform` with `planned`, optionally `forecast` and `actual`.
  In `ios/Tests/TrainAlarmTests/Fixtures/gb-nr-live-board.json` the 8 rows are: planned and forecast (7 rows, e.g. `{"planned":"9","forecast":"9"}`, one of them `"0"`/`"0"`) and planned `"0R"` with actual `"0"` (1 row). There is **no** row with only `planned` and **no** row without a platform, so those cases need a new small fixture. Platform `"0"` is a valid value ("Plat 0"). `downloads/RTT.GH.API-spec` (line 326) lists planned and actual, so `forecast` is a real-data field not in the schema excerpt; handle it, do not rely on it.
- `Stop` has no platform field today (`Models/Stop.swift`). The mapper builds each `Stop` from the location's `temporalData` only (`RttProvider.swift` `makeStop`), so `locationMetadata` must be passed down to it.
- **Live stops already carry real coordinates.** The app wraps its provider in `DirectoryBackedProvider` (`AppEnvironment.swift:49` and `:88`; Android `AppEnvironment.kt:116`), which resolves each station by CRS code from NaPTAN (`data/stations.json`, 2,626 stations; 11 Elizabeth line codes absent). Raw provider output has latitude 0 and longitude 0 (`RttProvider.swift:185`, `DemoProvider.swift:77`), and a station missing from the directory stays 0,0 (`Station.hasCoordinate` is false). So `RouteMapModel` reads `stop.station` and needs no separate coordinate lookup.
- **Trap:** iOS `DirectoryBackedProvider.resolved` rebuilds every `Stop` and `Service` by hand listing each field, so a new `Stop` field would be silently dropped on iOS. Android uses `copy(...)` and keeps it. Both need a test that the platform survives the wrapper.
- Navigation today is a gear button that opens Settings as a sheet (`RootView.swift`: `showingSettings`, `opensSettings`); phases switch the whole screen (`SessionPhase`), including a full-screen swap on `.ringing`. Android Settings has its own `BackHandler` and close control (`SettingsScreen.kt:68`).
- `RouteTimeline` (pure, `App/RouteTimeline.swift`) gives `rows` from boarding to destination (PASS stops left out, except the boarding and destination rows), each with a stable `index`, and an estimated `Position`: `beforeBoarding(onItsWay:)`, `atStop(Row)`, `between(from:to:fraction:)`, `arrived`. `SessionModel.liveStops` holds the latest stops, including PASS stops. `RouteTimelineText.notice(display)` (`RouteTimelineText.swift`) returns non-nil for cancelled, feed lost or destination dropped, and the timeline then shows that text instead of the position marker.
- Station ids can repeat on a looping route, which is why rows carry an `index`.
- OpenFreeMap: public vector tiles, no key, no registration; TileJSON at `https://tiles.openfreemap.org/planet`; OpenMapTiles layers; glyphs at `https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf`; its terms say "as-is", no warranty. MapLibre Android is `org.maplibre.gl:android-sdk` (11.11.0 on Maven Central); MapLibre iOS ships as a Swift package (7.1.0). **Not verified:** that MapLibre 11.11.0 builds with this project's AGP 8.6 and compileSdk 35, and no iOS `Package.resolved` is committed. The plan's first task proves each builds and renders, before anything else depends on it.
- Decision (Xavier, 2026-12-13): MapLibre on both platforms with one custom style in the mockup's palette on OpenFreeMap tiles; bottom tab bar; Plan, Journey, Settings.

## Scope

1. **Navigation shell:** a bottom tab bar with **Plan**, **Journey**, **Settings**; the home gear, the Settings sheet and its close control are removed.
2. **Plan tab** (the current home): unchanged flow, plus the platform number on each board row.
3. **Journey tab:** the tracking screen with a map in the top part and the existing sheet content (hero, alarm card, notices, timeline) below.
4. **Settings tab:** the existing Settings screen, as a tab not a sheet; adds the map credit.

Not in scope: route search with changes; track geometry; offline maps; auto-following the train; a user location dot (see decisions); saved or recent journeys; a changed alarm sheet.

## Design

### Navigation rules (both platforms)
- Tabs: Plan, Journey, Settings. Plan is the default.
- **The selected tab is model state, not a pure function of the phase.** A small reducer owns it: `select(tab)` from the user, and `phaseChanged(phase)` from the session. It lives outside the views (in the model that `RootView` holds), because `RootView` swaps the whole hierarchy on `.ringing`, which would reset view-local state. Android uses the same model state or `rememberSaveable` hoisted above the swap.
- `phaseChanged` auto-selects **Journey** on entering `.tracking`, `.ringing` or `.ended` (start, resume after a kill, ringing, arrival) and **Plan** on `returnHome`. It **does not pull the user off Settings**: if the user is on Settings when the phase changes, the tab stays Settings. Leaving Settings goes to the tab the user presses; nothing is remembered.
- **Plan while a journey exists** (`.tracking`, `.ringing`, `.ended`): the Plan tab shows a "Journey in progress" card with a button to the Journey tab instead of the picker and board, so no board request runs during tracking.
- With no journey (`.selecting`, `.confirming`) the Journey tab shows a plain "No journey running" card and a button to the Plan tab. With `liveDataSetUp` false the Plan tab shows what it shows today.
- The alarm sheet (`ConfirmSheet`) stays a sheet over Plan. The ringing screen stays full screen (no tab bar) so nothing competes with the alarm; the ended screen shows the tab bar.
- **Demo and settings scenarios map to tabs:** `opensSettings` selects Settings; every scenario that tracks selects Journey; a real resumed journey (`resumeJourneyIfReal`) selects Journey and wins over a scenario default of Plan. Each scenario gets a tab assertion in `ScenarioTests` (iOS) and `ScenarioTest` (Android).
- Android back: back from Journey or Settings goes to Plan; back on Plan exits as today. The Settings screen's own `BackHandler` and close control are removed. The in-Settings Developer subscreen keeps its back to Settings.
- The tab bar sits below the pinned "I'm off" control, not over it (checked in screenshots).

### Platform number on board rows
- New optional `platform` on **`Stop`** (RTT gives it per location, and the row reads `stops[0]`), mapped as `actual ?? forecast ?? planned`, trimmed. Absent, empty or whitespace-only is nil; **platform "0" is valid, so test for nil, never for truthiness.** The row shows nothing when nil.
- `makeStop` receives the location's `locationMetadata`; `RttMapper` passes it from both `/gb-nr/location` entries and `/gb-nr/service` locations.
- `DirectoryBackedProvider` must carry it: iOS `resolved` adds the field; Android keeps it through `copy`. A survival test on **both** platforms.
- Displayed as "Plat 4" on the row, under the operator line. Same string on both platforms.
- Tests: the real board fixture (planned+forecast, and `0R` planned with `0` actual giving "0"), plus a small new fixture for planned-only, no `locationMetadata`, an empty string and whitespace.

### `RouteMapModel` (pure, unit-tested, one per platform, no map SDK types)
Inputs: `liveStops`, boarding id, destination id, `now`, and the tracking display state (so it can apply `RouteTimelineText.notice`). It uses its own `Coordinate` type (latitude, longitude), never an SDK type. Stations come from `stop.station` (already resolved). Output:
- `line`: coordinates for every stop from boarding to destination **including PASS stops** (they shape the line), in order, skipping stops with no coordinate (the line continues across the gap). Coordinates of exactly (0, 0) count as missing.
- `stops`: one entry per `RouteTimeline` row that has a coordinate: coordinate, state (`passed`, `atStop`, `next`, `upcoming`), `isDestination`. Entries are keyed by `Row.index`, **never by CRS**, because ids repeat on a loop. The stop range comes from `RouteTimeline` (exposed, or parity-tested) so the map and timeline cannot disagree.
- `train`: the estimated marker, from `RouteTimeline.position`:
  - **nil when `RouteTimelineText.notice(display)` is non-nil** (cancelled, feed lost, destination dropped): the same rule the timeline applies, so the map never shows a marker the timeline hides.
  - `atStop` gives that stop's coordinate; `arrived` gives the destination.
  - `between(from, to, fraction)` is placed **along the drawn polyline** (the same `line`, PASS stops included), not on the straight chord between the two rows; a nil fraction gives the middle of that stretch. If either bracketing station has no coordinate the marker is nil.
  - `beforeBoarding`: see decisions (default proposed: marker at the boarding stop when `onItsWay`, none otherwise).
  - Its label stays "estimated"; the nil-fraction wording is "between X and Y (estimated)".
- `bounds`: the south-west and north-east corners of `line`, padded 10 percent, with a **minimum span** so two identical or nearly identical coordinates still give a sane zoom; nil if fewer than two coordinates.
- `routeChanged` (the stop list changes shape): keep drawing the last good route until a new valid one arrives.
- Returns nil when `RouteTimeline.make` returns nil.

Rules: the model never mutates or reads the clock itself; it contains no SDK types, so it is tested without a map.

### Map view (thin, per platform)
- iOS: a `UIViewRepresentable` over `MLNMapView`; Android: an `AndroidView` over MapLibre `MapView` (call `MapLibre.getInstance` before use and forward the lifecycle). Both show: the route as one GeoJSON line layer (halo plus line), stop dots from a GeoJSON source styled by state, and the train marker from a GeoJSON point. No user location dot in v1 (see decisions).
- **Updates:** layers and sources are created once per style load and **re-added on every style load** (a theme change reloads the style). Per tick, only source data is replaced, never layers created or destroyed. The line and stop sources are rewritten only when the stops or the route change; the marker at most every 5 seconds.
- Camera fits `bounds` when the route first appears or the route changes, not on every update; a recentre button (labelled, 44 pt minimum target) refits. Pan and zoom allowed, rotation and tilt off. No auto-follow.
- The marker is distinguishable by shape and size as well as colour.
- The tab shows the map for the whole journey; the sheet below it scrolls, the map does not.
- iOS landscape: see decisions.
- The attribution control stays on (MapLibre's default). Settings gets a credits line: "Map data © OpenStreetMap contributors, © OpenMapTiles, tiles by OpenFreeMap" (added through `Credits.swift` and `Credits.kt`, covered by `CreditsTests`).

### Map style
- Two style JSON files (dark and light), chosen from the app theme. **Canonical copies live in `data/map/`;** each platform bundles copies of both, so four bundled files. `tools/map/sync_styles.py --check` (modelled on `tools/stations/sync_stations.py`) proves every copy matches the canonical one, and a workflow path-filtered on all copies runs it in CI.
- Palette from the mockup variables (dark: ground `#1B2626`, block `#24393A`, road `#CFC3B6`, water `#0F4650`; light: ground `#AFBDB6`, block `#BFCBC5`, road `#E4DCD2`, water `#86A5A6`).
- Source layers must be real OpenMapTiles layers: `landcover, landuse, park, water, waterway, building, transportation, transportation_name, place, water_name, boundary` (the background layer has no source layer). Fonts: only `Noto Sans Regular` and `Noto Sans Bold`, which the OpenFreeMap font server hosts. The source uses the TileJSON `url` (`https://tiles.openfreemap.org/planet`), **never a dated tiles path**. Glyphs from OpenFreeMap's font server; no sprite.
- **Route colours per theme:** the orange route line passes contrast on the dark map only. The light map uses `#201D1C` (or the teal) with a light halo. Both pairs are added to `PaletteContrastTests` (and the Android equivalent).
- A test per platform loads each style JSON and requires valid JSON, the `planet` source URL, a `glyphs` URL, an allowed font in every `text-font`, and every layer's source-layer in the list above.

### Failure behaviour
- Tiles unreachable or slow: the plain background colour shows, with the route line, stop dots and train marker; the screen is fully usable.
- The map itself cannot start (style failed to parse, no GL support): the map area is hidden and the Journey tab shows exactly today's tracking screen. No notice is needed: the timeline already carries the same information.
- No coordinates for the route (fewer than two): no map area; today's tracking screen.
- No network at all: tracking already handles this (feed lost card); the map shows what it has, with no train marker (the notice rule above).

## Acceptance criteria ("ships when")

On both platforms, from unit tests, builds and lint:
1. `RouteMapModel` returns the expected `line`, `stops`, `train`, `bounds` and nil cases for fixtures covering: normal route, a PASS stop shaping the line, a stop missing from the directory, destination dropped, cancelled and feed lost (no marker), `between` with and without a fraction placed along the polyline, `beforeBoarding`, `arrived`, a zero-coordinate stop, a looped route (repeated station id), two stations at the same coordinate, and a midnight and an autumn clock-change fixture.
2. The navigation reducer holds the rules above (selected tab from phase changes and user choices, including not pulling the user off Settings), with a tab assertion for every demo scenario.
3. The platform string is mapped as specified from the real board fixture and the new small fixture, and survives `DirectoryBackedProvider` on both platforms.
4. Both style sets pass the style tests, `sync_styles.py --check` passes in CI, and the route-colour contrast tests pass.
5. Both apps build in Debug and Release, lint is clean, and both CI workflows pass. The dependency size increase is measured and reported. No unit test creates a real map view (`MLNMapView`, MapLibre `MapView`).
6. iOS: simulator screenshots of Plan, Journey (several demo scenarios, including `tracking-long`, in light and dark) and Settings are looked at before the PR is opened. Screenshots use a tile-less launch flag so they are deterministic.
7. **Not claimed:** how the map looks or performs on Android, on a real phone, or on a real journey. A new `docs/device-test-map.md` checklist (not the Stage 5 document) is for Xavier to run.

## Docs to update in the plan's last task
`docs/spec.md` (the 4b rows), `.ai/architecture.md`, `.ai/tech-stack.md`, `README.md`, the iOS and Android README lines, and the new `docs/device-test-map.md`.

## Decisions (taken 2026-12-16 under the fast-track mandate; Xavier can reverse any of them)
1. **Train marker before boarding:** marker at the boarding stop when `onItsWay`; none otherwise. The estimate wording is the timeline text under the map; there is no separate on-map caption.
2. **User location dot:** left out of v1.
3. **iOS landscape:** the map is hidden in landscape; the rest of the Journey tab stays.
4. **Android first sync** after adding MapLibre needs network; later builds can go back to `--offline`.
5. **Still open from earlier** and not part of this feature: a second fallback notification, and Android `allowBackup`.

## Risks and open items

- New third-party dependency on each platform; first sync needs network. The MapLibre iOS version is pinned in `project.yml` (no `Package.resolved` is committed today). If the sandbox blocks a download, stop and report.
- Tile availability is outside our control (OpenFreeMap "as-is"); mitigated by drawing everything important locally.
- Size: MapLibre native libraries add several MB to each app; measured in the plan's first task and reported.
- The line is straight segments between stops; it will cut corners. The docs say so and the UI never calls it track position.
- Accessibility: the map is decorative to a screen reader (hidden from accessibility); the timeline stays the accessible description of the same data.
- The style is a first version: label density and colours will likely need a pass after Xavier looks at it on a phone.
