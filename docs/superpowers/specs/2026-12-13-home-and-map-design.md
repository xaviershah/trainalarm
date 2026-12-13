# Home, navigation and route map: design

> **DRAFT, audit fixes NOT yet applied.** A Sonnet audit found a wrong 'verified fact' and about 15 should-fix items. They are listed in `docs/home-and-map-resume.md`. Do not plan from this file until they are applied and Xavier has reviewed it.

Branch `feature/home-and-map`, base `prototype/fast-track`. Both platforms, native. This is the first of two features asked for on 2026-12-13;
the second (route search with changes) is a separate spec.

## Why

After the first real phone run Xavier called the app rubbish: no map, no real navigation, weak home. The original mockup
(`docs/ui-mockup/trainalarm-ui-direction.html`) has a map under the tracking sheet; Stage 4 deferred it ("Stage 4b") and an overnight ruling
replaced it with a timeline. This feature builds the map and a proper navigation shell.

## Verified facts (checked 2026-12-13)

- The home screen **already shows the live board inline** under From and To (`HomeView` > `BoardSection`, screenshot `docs/ui-screenshots/ios/board-light.png`):
  dot-matrix time, operator, "towards", and a status pill. The mockup's only extra is the platform number.
- Real RTT data carries platform as `locationMetadata.platform` with `planned`, optionally `forecast` and `actual`
  (`ios/Tests/TrainAlarmTests/Fixtures/gb-nr-live-board.json`: `{"planned":"9","forecast":"9"}`, `{"planned":"0R","actual":"0"}`; the schema in `downloads/RTT.GH.API-spec` line 326 lists planned and actual, so `forecast` is a real-data field to handle). Our models have no platform field today.
- **Stops built from RTT or the demo carry latitude 0 and longitude 0** (`RttProvider.swift:185`, `DemoProvider.swift:77`). Real coordinates exist only in `StationDirectory` (NaPTAN, `data/stations.json`, 2,626 stations; 11 Elizabeth line codes absent). The map must look every stop up there by CRS code.
- Navigation today is a gear button that opens Settings as a sheet; phases switch the whole screen (`RootView.swift`, `SessionPhase`).
- `RouteTimeline` (pure) already gives rows boarding to destination and an estimated `Position` (`beforeBoarding`, `atStop`, `between(from,to,fraction?)`, `arrived`); `SessionModel.liveStops` holds the latest stops (all stops, including PASS).
- OpenFreeMap: public vector tiles, no key, no registration; TileJSON at `https://tiles.openfreemap.org/planet`; OpenMapTiles layers; glyphs at `https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf`; its terms say "as-is", no warranty. MapLibre Android is `org.maplibre.gl:android-sdk` (11.11.0 on Maven Central); MapLibre iOS ships as a Swift package (7.1.0). Neither has been built into this project yet: the plan's first task proves each builds and renders a tile.
- Decision (Xavier, 2026-12-13): MapLibre on both platforms with one custom style in the mockup's palette on OpenFreeMap tiles; bottom tab bar; Plan, Journey, Settings.

## Scope

1. **Navigation shell:** a bottom tab bar with **Plan**, **Journey**, **Settings**; the home gear is removed.
2. **Plan tab** (the current home): unchanged flow, plus the platform number on each board row.
3. **Journey tab:** the tracking screen with a map in the top part and the existing sheet content (hero, alarm card, notices, timeline) below.
4. **Settings tab:** the existing Settings screen, as a tab not a sheet; adds the map credit.

Not in scope: route search with changes; track geometry; offline maps; auto-following the train; saved or recent journeys; a changed alarm sheet.

## Design

### Navigation rules (both platforms)
- Tabs: Plan, Journey, Settings. Plan is the default.
- While a journey is `.tracking`, `.ringing` or `.ended`, the app shows the Journey tab and selects it automatically (start, resume after a kill, ringing, arrival). The user can switch to Plan or Settings and back; a journey keeps running.
- With no journey (`.selecting`, `.confirming`) the Journey tab shows a plain "No journey running" card and a button to the Plan tab.
- The alarm sheet (`ConfirmSheet`) stays a sheet over Plan. The ringing screen stays full screen (no tab bar) so nothing competes with the alarm; the ended screen shows the tab bar.
- Demo scenarios (`-scenario` / `scenario` extra) must still open the named screen directly.

### Platform number on board rows
- New optional `platform` on `Service` (the type the board rows show), mapped as `actual ?? forecast ?? planned`, trimmed; absent, empty or whitespace is nil and the row shows no platform.
- Displayed as "Plat 4" on the row, under the operator line. Same string on both platforms. The mapper change is fixture-tested against the real board fixture, including a row with only `planned`, a row with `actual` that differs from `planned` ("0R" planned, "0" actual), and one with no platform.

### `RouteMapModel` (pure, unit-tested, one per platform)
Inputs: `liveStops`, boarding id, destination id, `now`, a coordinate lookup (CRS id to latitude and longitude, from `StationDirectory`; nil when absent). Output:
- `line`: coordinates for every stop from boarding to destination **including PASS stops** (they shape the line), in order, skipping stops with no coordinate (the line continues across the gap).
- `stops`: one entry per `RouteTimeline` row that has a coordinate: coordinate, state (`passed`, `atStop`, `next`, `upcoming`), `isDestination`.
- `train`: the estimated marker, derived from `RouteTimeline.position`: `beforeBoarding` and `atStop` give the boarding or stop coordinate; `between(from,to,fraction)` gives the straight-line point at `fraction` between the two stations' coordinates (nil fraction gives the midpoint); `arrived` gives the destination. If a needed coordinate is missing the marker is nil.
- `bounds`: the south-west and north-east corners of `line`, padded 10 percent; nil if fewer than two coordinates.
- Returns nil when `RouteTimeline.make` returns nil (the route cannot be drawn, matching the timeline's own "dropped" handling).

Rules: the marker is always labelled an estimate in text (the existing timeline header already says it); coordinates of exactly (0, 0) are treated as missing; the model never mutates or reads the clock itself.

### Map view (thin, per platform)
- iOS: a `UIViewRepresentable` over `MLNMapView`; Android: an `AndroidView` over MapLibre `MapView`. Both show: the route as one GeoJSON line layer (halo plus line), stop dots from a GeoJSON source styled by state, the train marker from a GeoJSON point, and the user's location dot only if location permission is granted. Layers and sources are added at runtime, so they do not depend on tiles.
- Camera fits `bounds` when the route first appears or the route changes; a recentre button refits. Pan and zoom allowed, rotation and tilt off. No auto-follow.
- The tab shows the map for the whole journey; the sheet below it scrolls, the map does not.
- The attribution control stays on (MapLibre's default). Settings gets a credits line: "Map data © OpenStreetMap contributors, © OpenMapTiles, tiles by OpenFreeMap".

### Map style
- One style JSON per platform (identical content), dark and light variants chosen from the app theme. Palette from the mockup variables (dark: ground `#1B2626`, block `#24393A`, road `#CFC3B6`, water `#0F4650`; light: ground `#AFBDB6`, block `#BFCBC5`, road `#E4DCD2`, water `#86A5A6`). Layers use the OpenMapTiles schema from `https://tiles.openfreemap.org/planet`: background, landcover, landuse, park, water, waterway, building, transportation, place labels. Glyphs from OpenFreeMap's font server; no sprite.
- A test per platform loads the style JSON, requires valid JSON, the `planet` source URL, a `glyphs` URL and every layer's source-layer to be in the OpenMapTiles list above. A check that the two platforms' files are byte-identical is a script in `tools/` run in CI (`cmp` on the two files).

### Failure behaviour
- Tiles unreachable or slow: the plain background colour shows, with the route line, stop dots and train marker; the screen is fully usable.
- The map itself cannot start (style failed to parse, no GL support): the map area is hidden and the Journey tab shows exactly today's tracking screen. A one-line notice is not needed: the timeline already carries the same information.
- No coordinates for the route (fewer than two): no map area; today's tracking screen.
- No network at all: tracking already handles this (feed lost card); the map shows what it has.

## Acceptance criteria ("ships when")

On both platforms, from unit tests and builds:
1. `RouteMapModel` returns the expected `line`, `stops`, `train`, `bounds` and nil cases for fixtures covering: normal route, a PASS stop shaping the line, a stop missing from the directory, destination dropped, `between` with and without a fraction, `beforeBoarding`, `arrived`, a zero-coordinate stop, and two stations at the same coordinate.
2. The navigation rules above hold (a unit-tested pure function for the selected tab from the session phase and the user's choice).
3. The platform string is mapped as specified from the real board fixture.
4. Both style files pass the style test, and CI proves they are identical.
5. Both apps build in Debug and Release; both CI workflows pass.
6. iOS: simulator screenshots of Plan, Journey (several demo scenarios) and Settings are looked at before the PR is opened.
7. **Not claimed:** how the map looks or performs on Android, on a real phone, or on a real journey. A device checklist for the map is added to `docs/device-test-stage5.md` for Xavier to run.

## Risks and open items

- New third-party dependency on each platform; first sync needs network. If the sandbox blocks a download, stop and report.
- Tile availability is outside our control (OpenFreeMap "as-is"); mitigated by drawing everything important locally.
- Size: MapLibre native libraries add several MB to each app; measured in the plan's first task and reported.
- The line is straight segments between stops; it will cut corners. The spec keeps that visible in the docs and the UI never calls it track position.
- Accessibility: the map is decorative to a screen reader (hidden from accessibility); the timeline stays the accessible description of the same data.
- The style is a first version: label density and colours will likely need a pass after Xavier looks at it on a phone.
