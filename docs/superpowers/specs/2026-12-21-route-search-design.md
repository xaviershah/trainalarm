# Route search with changes (Plan tab): design

Branch `feature/route-search`, stacked on `feature/home-and-map` (PR #25, unmerged). Both platforms.
Data-source research and the live API test are in `docs/route-search-data-sources.md` (read it first).
Product reference: the clickable "Trainline-style route search with changes" canvas Xavier liked on 2026-12-13, and
`docs/ui-mockup/`. Decisions below were taken as Xavier under the 2026-12-21 mandate ("complete as if it were me, no
interruptions"); each is reversible and is listed again in the final summary.

## 1. What it does

Today the Plan tab picks two stations and shows live **direct** trains between them. This stage makes it behave like
Trainline's search:

1. **Predictive station search.** Typing "kings cr", "rdg", "birm new" or even "readng" lists the right stations,
   best match first, with the CRS code shown. Empty search shows recent stations first.
2. **Route options with changes.** From, To and **When** (Now, Leave at, Arrive by; date and time) return a list of
   journeys: departure and arrival times, duration, number of changes, operators, each change station. Earlier and
   later buttons page through the day.
3. **Journey detail.** Legs in order: train legs (time, stations, operator, "towards") and change rows (station,
   minutes to change). Actions: **Track this train** on a train leg, **Save for later**.
4. **Track a leg with the existing machinery.** A chosen train leg is matched to a real RTT service and goes through the
   existing confirm, alarm and tracking flow, unchanged. A journey with changes is tracked one leg at a time: the alarm
   for leg 1 rings before the change station; afterwards the Plan tab offers the next leg.
5. **Future journeys.** "Save for later" puts a journey in **Upcoming** (soonest first). Past departures drop out.
6. **Previous journeys.** Every tracked journey that ends in "arrived" is kept in **Past journeys** (last 50), each with
   an "Again" action that refills the search. Recent searches (last 8 station pairs) sit above them.

Out of scope (see section 9): fares or tickets, live delays in the *options* list, auto-advance between legs, the
journey-change notifications, an on-device planner, Darwin.

## 2. Ships when (acceptance)

Everything here needs a test, a build or a screenshot, per project rules.

| # | Criterion | Verified by |
|---|---|---|
| A1 | Station ranking: CRS exact match first; name prefix; every query word a prefix of some name word ("kings cr" gives London Kings Cross); substring; one-edit fuzzy for queries of 4 or more letters; ties broken by shorter name, then CRS; at most 12 results on both platforms (the Android sheet's `take(30)` goes); blank gives none. Same results on both platforms for the cases in section 5.1 | Unit tests on both platforms against the real `stations.json` |
| A2 | `MotisMapper` turns the six recorded fixtures in `tools/fixtures/planner/` into the same journeys on both platforms (counts, times, CRS, operators, change minutes, paging cursors, empty result); the British Summer Time fixture maps 06:02Z to 07:02 London; an unknown mode and a rail leg with no `stopCode` skip the itinerary and count it | Unit tests with the shared fixtures; an identical expectations table (written from the files) in both test suites. First itinerary of the direct fixture: departs 08:02, arrives 08:27 (not the itinerary's 08:01 to 08:28); first of the long fixture: change at Paddington to Kings Cross of 33 minutes, 2 changes (not the itinerary's `transfers: 3`) |
| A3 | `MotisPlanner` builds the right request (coordinates from the directory, 60 s walk caps, rail only, `arriveBy`, cursor requests repeat the full query, `User-Agent`), and maps 4xx, 5xx, timeouts and malformed JSON to the existing `ProviderError` cases (network, http, malformed; no new error type), and an empty result to an empty page. Each fixture is paired with its query through `tools/fixtures/planner/manifest.json` | Unit tests with a fake HTTP client |
| A4 | `LegMatcher` tries the trip-UID route, then the board route (below); accepts a service only if both its departure at `leg.from` and its arrival at `leg.to` match the leg within 60 s; returns `notFound` rather than a wrong train; never sends a past `timeFrom` | Unit tests with the existing recorded RTT board and service fixtures plus built rows, including `now` after the leg's departure |
| A5 | Saved journeys, recent searches, history and plan progress survive a relaunch, keep their caps, ordering, dedupe and eviction rules (section 5.3), ignore corrupt or unknown-version data, and drop past departures | Unit tests on every store |
| A6 | The session flow works end to end: search, results, detail, track leg 1 (matched), arrive (history entry written), next-leg offer, track leg 2; also a failed match, an empty result, a rate-limited board, a planner outage that falls back to the existing live board, a late plan or page response after the query changed (dropped), a double tap on Track (ignored), From equal to To (Search disabled), saving the same journey twice (one entry), I'm off during a plan (offer cleared, no history), and a killed and resumed leg that still advances the plan | `SessionModel` tests on both platforms |
| A7 | The screens show what the flow produces: results, detail with a change, empty and error states, Upcoming, Past, autocomplete | All wording and formatting (option row text, "N changes", change labels, horizon message, date labels) lives in a pure `PlanText` type tested on both platforms, as `RouteTimelineText` is. iOS simulator screenshots with the demo planner; Android screenshots from an emulator if one can be started on this machine, otherwise "not seen running" is stated |
| A8 | The planner contract still holds against the real service | `python3 -I tools/planner/probe.py check` passes at the end of the stage. A manual gate: it calls a public server, so it is not in CI, and `tools/planner` is otherwise unguarded |
| A9 | Debug and Release builds on both platforms; full existing test suites still green | Local builds and tests (CI does not build Release) |

**Not verified by this stage** (stated, not hidden): leg matching against live RTT (including whether a planner trip UID equals an RTT identity, and what a past or future `timeFrom` returns), anything on a device, an Android
runtime, behaviour across the clock change on a device (the conversion itself is unit-tested), the self-hosted planner, and Android screens if no emulator runs.

## 3. Architecture

New layer **planning**, identical on both platforms (iOS `Planning/`, Android `planning/`), kept apart from `Providers/`
because it is not live train data.

| Type | Role |
|---|---|
| `PlanQuery` (`from`, `to`, `When`: `.now`, `.departAt(Date)`, `.arriveBy(Date)`) | The question |
| `PlannedJourney`, `PlannedLeg` (`train(from, to, departure, arrival, operator, headsign, tripId)`, `change(station, minutes, kind: walk or tube)`) | The answer. Value types, `Codable`, no map or UI types |
| `PlanPage` (`journeys`, `earlierToken`, `laterToken`) | One page of results; tokens are opaque strings (the server cursor plus the query) |
| `JourneyPlanner` (protocol: `plan(query, page: PageToken?)`) | The only thing UI and session code know about planning, as `TrainDataProvider` is for live data |
| `MotisPlanner` + `MotisMapper` (pure) | The MOTIS 2 `/plan` client and its JSON mapping. Built from the real response, not from memory: fixtures in `tools/fixtures/planner/` |
| `PlannerEndpoint` (`public(baseURL)` / `custom(baseURL)` / `unavailable`; `User-Agent` text) | Config to a planner, resolved only in the composition root, mirroring `RttEndpoint` |
| `DemoPlanner` (Debug only) | Canned journeys so screenshots and demo mode work with no network |
| `LegMatcher` | Turns a train leg into an RTT `Service` via `TrainDataProvider.departureBoard(station, from, callingAt)` |
| `SavedJourneyStore`, `RecentSearchStore`, `JourneyHistoryStore`, `PlanProgressStore` | Small stores: one JSON value each in `UserDefaults` / `SharedPreferences`, plus in-memory doubles, as `ActiveJourneyStore` |
| `StationRanker` (pure) | Ranking for predictive search; `StationDirectory.search` calls it |

`SessionModel` gains the plan flow (it already owns picking, board, confirm): search state, results, selected journey,
`trackLeg(_:)`, next-leg offer. It still holds no tracking logic, and the `JourneyTracker` is untouched.

Rules that stay: tracking, ETA and alarm code depend only on `TrainDataProvider` and the models; the concrete planner
appears only in the two composition roots; no shared cross-platform code (the shared contract is the fixtures and the
expectations tables in tests); `RttProvider` is not changed (no new RTT shapes); stations come only from `stations.json`.

### Plan state and concurrency

Plan query state (`PlanQuery`, results, selected journey) is separate from `SessionModel.from` and `to`, which stay the
live-board pair. `trackLeg(_:)` sets `from`/`to` to the leg's stations only inside the track action, and `returnHome()`
restores the user's own pair, so tracking leg 2 never overwrites a London to Norwich search. The live board no longer
loads on every field change in the planner flow; it loads on the explicit "Live departures" action, so a leg match
costs one RTT call, not two. When the planner is unavailable, today's automatic board load is unchanged.
`planGeneration` bumps on any query change, new search and screen exit; a late plan or Earlier/Later response for an
old generation is dropped. `trackLeg` is ignored while matching (`isMatching`) or when `phase != .selecting`. Saving is
idempotent (same first departure and trip ids).

### Request and mapping (all verified live, see the write-up)

- `GET {base}/plan`, base `https://api.transitous.org/api/v6` (the version is part of the base), with `fromPlace` and
  `toPlace` as `lat,lon` taken from `StationDirectory`, `transitModes=RAIL`, `maxPreTransitTime=60`,
  `maxPostTransitTime=60`, `detailedTransfers=false`, `time` (UTC, `...Z`), `arriveBy`, `numItineraries`. Earlier/later:
  the same query plus `pageCursor`. Cursors are opaque strings (recorded: `LATER|1798013880`); a page token is the
  cursor with the query it belongs to.
- **A rail leg** is a leg whose mode is one of HIGHSPEED_RAIL, LONG_DISTANCE, NIGHT_RAIL, REGIONAL_RAIL, REGIONAL_FAST_RAIL,
  SUBURBAN or RAIL (MOTIS's own definition of its rail family, minus SUBWAY, which its `RAIL` filter also returns) and
  which has `stopCode` on both ends (the rule in `tools/planner/probe.py`). Only LONG_DISTANCE and REGIONAL_RAIL appear in the
  recorded fixtures; the others are from the API definition and unproven. Every other leg is a connector. Rail legs use `stopCode` as CRS
  (resolved only through `directory.station(crs:)`), `agencyName`, `headsign`, `tripId` and the **scheduled** start and end.
- Journey departure is the first rail leg's scheduled start, arrival the last rail leg's scheduled end, duration their
  difference, changes the rail legs minus one. The itinerary's own `startTime`, `endTime`, `duration` and `transfers`
  are ignored (they include the 60 s walks and count the Tube as a transfer). An itinerary whose first rail leg does
  not start at the query's From, or whose last does not end at its To, is rejected.
- All connector legs between two consecutive rail legs collapse into one `change(fromStation, toStation, minutes,
  kind)`: minutes are the next rail leg's departure minus the previous one's arrival; kind is `tube` if any SUBWAY leg
  is present, else `walk` if the stations differ, else `sameStation`. The long fixture's first itinerary changes from
  Paddington to Kings Cross in 33 minutes over three connector legs. Leading and trailing connectors are dropped.
- An itinerary with an unknown mode, a rail leg missing `stopCode`, or a CRS not in the directory is skipped and counted, not shown half-made.
- Planner platforms are ignored (not shown): they are timetable guesses; the confirm sheet already shows RTT's platform.
- Time is shown in Europe/London, with a date label on any leg whose London date differs from the first (reusing
  `TimeText.dateLabel`). The When picker is read in Europe/London on both platforms (Android's date picker returns UTC
  midnight, so it is converted explicitly) and converted to UTC with a London calendar: a time in the skipped spring
  hour moves forward, one in the repeated autumn hour takes the first occurrence (the rule `RttProvider` already uses).
  Pure conversion tests cover both cases. Journeys past midnight are normal.

### Planner configuration and compliance

- `PlannerEndpoint.resolve(baseURL, isDebug, demo)` is pure and unit-tested: demo gives `DemoPlanner`; a valid https
  URL (or loopback in Debug) gives `custom`; Debug with no URL gives `public`; Release with no URL, or any invalid URL,
  gives `unavailable`. The `public` case and `DemoPlanner` are compiled out of Release (as `DemoProvider` is), so "no
  unapproved third-party call ships" is a build fact with a test. With `unavailable` the Plan tab keeps today's
  live-board behaviour.
- Config plumbing, both platforms: the RTT base-URL validator is generalised to take its placeholder as a parameter
  (it hard-codes `$(RTT_PROXY_BASE_URL)` today), and `PLANNER_BASE_URL` / `PLANNER_CONTACT` follow the same path as the
  proxy URL (iOS xcconfig with the `$()` trick for `//`, Info.plist key; Android Gradle property and `BuildConfig` field).
- `User-Agent: TrainAlarm/<version> (<PLANNER_CONTACT>)`. The contact is **not invented**: it is blank until Xavier
  supplies one, and the public server's terms (open-source, non-commercial, contact details) are listed in
  `docs/needs-xavier.md` as a release blocker.
- Credits (Settings > About) gain "Journey plans: Transitous (MOTIS)" with a link to transitous.org/sources and
  "Powered by National Rail Enquiries".
- Privacy: the planner receives station coordinates, a date and a time; never the device position. Settings > About,
  `docs/store-prep.md` (privacy policy draft, App Privacy and Data Safety answers) and `docs/release-prep.md` say so.

### Matching a leg to RTT

`LegMatcher.match(leg)` returns a `Service` or `notFound`, in two steps, and accepts a service only when both its
booked departure at `leg.from` and its arrival at `leg.to` equal the leg's scheduled times within 60 s (that, not an
operator name, is the tie-break: planner names such as "GWR" and RTT names such as "Great Western Railway" do not
match by text).

1. **Trip UID (candidate, unverified).** The planner `tripId` contains the timetable UID and date, for example
   `20261223_07:25_gb-national-rail_W76844_20261214_20270514`, the same shape as RTT's `gb-nr:G77010:2026-12-07`.
   Try `serviceDetails("W76844:2026-12-23")`. Whether the identities are equal can only be proven against live RTT, so
   a failure falls through silently and the device checklist records the result.
2. **Board.** Board at `leg.from` with `timeFrom = max(now, scheduled departure - 2 min)` (no past `timeFrom`, whose
   behaviour is unknown), `callingAt: leg.to`; candidates are the rows departing within 60 s of the leg. A train that
   has already left is `notFound`. A match costs at most 5 RTT calls (UID details, one board, up to 3 verifying
   details; typically 2 to 3). RTT budget is 10 a minute and 100 an hour, so Track has a 20 s cooldown after a failed or
   rate-limited match, honours `Retry-After`, and skips the UID route for the session once it has 404'd.

"Today" is the London date. Only legs departing today are matched in this stage (a future-dated call is unverified), so
"Track this train" is disabled with the date shown until the day of travel.

### After a leg arrives

`ActiveJourneyRecord` gains an optional plan reference `{journeyId, legIndex}` (decode-compatible default nil, both
platforms), so a killed and resumed leg still knows its plan. `PlanProgressStore` keeps `{journey, nextLegIndex}` while a
plan is followed; it expires an hour after the next leg's departure. On `arrived` with a later train leg left, a "Next
train" card (time, change minutes left, platform once RTT has it) with **Track next train** and **Dismiss** appears on the
ended screen (the first thing the rider sees at the change station) and on the Plan tab. `I'm off` and Dismiss clear it;
`arrived` on the last leg clears it and writes the history entry. If the change is so short that leg 1's lead-time alarm
would ring after arrival, the confirm sheet's existing `ringsStraightAway` handling applies unchanged. Not
auto-advance (section 9).

## 4. UI (Plan tab; both platforms)

- **Plan home:** From and To fields (swap button), When row, Search button; below them Upcoming, Recent searches, Past
  journeys. The existing "Use my nearest station" chip stays. Search is disabled until both stations are chosen and differ; first run shows no Recent or Past sections; a station without coordinates cannot be searched (none exist in the directory today, the guard is cheap). When the planner is unavailable the When row and Search
  button are hidden and today's live board shows, as now.
- **Station search sheet:** ranked results, name plus CRS in small type; empty query shows Recent stations.
- **Results:** option rows (departure, arrival, duration, "Direct" or "N changes", operator names), "Scheduled times"
  label, Earlier / Later, a clear message for no results and for dates past the timetable end (an empty page for a date well ahead shows "Timetables usually reach about five
  months ahead"; the date picker's upper limit is a config value, not a literal; Earlier/Later are hidden on an empty
  page, since the server still returns cursors), error and retry states.
- **Journey detail:** legs and change rows as in the section 1 list; buttons Track this train (per train leg) and Save
  for later (becomes Saved).
- Existing look: Anton display type, dot-matrix times, the current colour tokens and components; no new design language.
  The live direct-train board remains available under results as "Live departures" for the same pair when When is Now.

## 5. Tests and data

### 5.1 Station ranking cases (both platforms)

`rdg` gives Reading first; `kings cr` gives London Kings Cross first; `st pancras` gives London St Pancras International before its "LL" platform entry; two stations named "Highbury & Islington" come out in CRS order (HHY, HII) because the names tie, identically on both platforms; `birm new` gives Birmingham New Street first;
`readng` (one letter missing) includes Reading; `edinb` gives Edinburgh before Edinburgh Park; `pad` gives London
Paddington first (CRS exact); `wat` gives London Waterloo within the first three; blank and whitespace give none;
results never exceed 12 and are the same on both platforms.

### 5.2 Fixtures

`tools/fixtures/planner/` (recorded 2026-12-21, trimmed, 580 KB): direct, changes, long, arrive-by, direct-next,
beyond-horizon. Copied into each platform's test resources by the plan's tasks (a script step, as the other fixtures).
Expected values are written from the files, not from memory.

### 5.3 Stores

All stores keep CRS codes and epoch seconds only (names are resolved from the directory; entries with an unknown CRS are
dropped), carry a schema version, and load corrupt or unknown-version data as empty.

- **Saved (Upcoming):** cap 20, evicting the latest-departing; dedupe on first departure plus trip ids; an entry is
  dropped (on load and on display) 15 minutes after its first departure.
- **Recent searches:** cap 8, dedupe by pair, latest to the front.
- **History:** cap 50, newest first; **one entry per followed plan** (a journey with changes is one row, written when
  its last leg arrives); "Again" refills the plan's origin and destination. A plan abandoned part-way writes nothing.
- **Plan progress:** one record, expiry as in section 3.

## 6. Decisions taken (reversible)

1. MOTIS 2 as the planner, public server for Debug only, behind `JourneyPlanner`; self-hosting or the official RTJP
   is a later swap of the endpoint. (Reason: only option that works today without a sign-up.)
2. Autocomplete is local with a better ranking, not a network search or a new library (2,626 stations; offline; no
   privacy cost). MOTIS geocode was tested and not used. "kings x" does not match "Kings Cross" under the rule; "kings cr" does.
3. Track one leg at a time with a Next-train offer, not auto-advance (auto-advance changes the tracker lifecycle and
   resume logic; proposed as the next stage).
4. Planner platforms are not displayed.
5. Future journeys are saved and shown but can only be tracked on the day.
6. Release builds ship with the planner off until hosting and terms are decided.

## 7. Risks

Public server terms and availability (mitigated by the interface and the off-by-default Release); schedule-only
options may not match the day's reality (matching and "Scheduled times" label); the RTT match is unproven live; the
timetable horizon (message); a plan with 4 or more changes on a long route is a large payload (fields dropped at parse).

## 8. Platform notes

Kotlin side uses the project's existing HTTP approach for `RttProvider` and its existing test fakes; Swift side uses
`URLSession` behind the same fake seam as `RttProvider`. Android date and time pickers use the Material 3 components
in the project's Compose BOM (2024.09.02); the plan confirms the picker APIs before relying on them.

## 9. Not in this stage (options for later: `docs/next-stage-options.md`)

Auto-advance across changes with a "change here" alarm; live delays on the options list; self-hosted planner and
deploy; tickets and fares; map on the results; returning journeys; widgets and Live Activities.
