# Live data and location field test — design

Status: draft for review. Branch `feature/live-field-test`, base `main` (ebfba5c).
Source of truth for the product is `docs/spec.md`; this spec adds one piece of Stage 4's
unfinished work ("not run against live RTT data") and clears the way for Stage 5.

## 1. Goal

Make the real iOS app track a real train end to end against live RTT data and the phone's
real GPS, with the app in the foreground, and leave evidence of how it behaved. Fix what
the live data breaks. Stage 5 (background tracking) builds on this and is out of scope.

## 2. What was verified, and what was not

Verified on 2026-12-07 with the developer's own RTT token, read-only, 4 data requests
(saved outside the repo; sanitised copies become fixtures, §5.4):

| # | Fact | How |
|---|---|---|
| V1 | The portal token is a **long-life refresh token**. `GET /api/get_access_token` with it as the bearer returns `{token, entitlements, validUntil}`: HTTP 200, about 20 minutes of life, `entitlements: []`, and `validUntil` **with an offset** (`2026-12-07T14:53:27+00:00`). The exchange did not reduce the remaining rate-limit counts. The exchange response was not saved; the exchange fixture (§4.4) is re-captured. | live call; `downloads/RTT.GH.API-spec` lines 12-27, 1644-1670 |
| V2 | `GET /gb-nr/location?code=KGX&timeFrom=<ISO>` with the access token returns 200, 24 services. | live call |
| V3 | The board's `scheduleMetadata.uniqueIdentity` is `gb-nr:G77010:2026-12-07`. `GET /gb-nr/service?uniqueIdentity=gb-nr:G77010:2026-12-07` returns **400** ("compiled entity has more than 3 parts"). The same call with `G77010:2026-12-07` returns 200 with 10 locations. The `/gb-nr/service` example in the schema is `L01525:2025-10-26` (line 1189); the generic `/rtt/service` example is prefixed `gb-nr:L01525:2025-10-26` (line 935), which is how the client came to send the prefixed form. | live calls |
| V4 | Live timestamps carry **no timezone**: 58 of 58 service timestamps and 168 of 170 board timestamps look like `2026-12-07T14:32:00`. The only timestamps with an offset are the echoed query bounds (`+00:00`). All current fixtures use `Z`. | regex over the saved responses; `ios/Tests/TrainAlarmTests/Fixtures` |
| V5 | The API's own schema says that without an offset "the local timezone of the queried location is assumed" (spec lines 828, 841, 1053, 1066). | `downloads/RTT.GH.API-spec` |
| V6 | Rate limits on this token: 10/min, 100/hour, 1,000/day, 10,000/week; every data response carries `X-RateLimit-Limit-*` and `X-RateLimit-Remaining-*` (the exchange response showed none); 429 carries `Retry-After` (per the schema, not seen live). Namespaces: GB (Network Rail) only. | portal screenshot, response headers, spec |
| V7 | Board `origin[]` and `destination[]` entries carry only `description` and `longCodes`: **no `shortCodes`, no `namespace`**. Service `locations[].location.shortCodes` is present on all 10 stops. A board row at a terminating station has only `arrival`; at an origin only `departure`. `realtimeEstimate` appears in neither saved file. | saved responses; `RttProvider.swift:106-108` |

Not verified:

- **U1.** That offset-less times mean Europe/London local time on a British Summer Time
  date. It is indistinguishable from UTC in December. The spec text says "local timezone of
  the queried location", which for GB is Europe/London. Test with a fixture around the
  clock change; confirm against a live summer response when one is available.
- **U2.** Whether the mapper parses today's live responses. It reads times with
  `ISO8601DateFormatter`, which needs an offset, so it is expected to return nil for every
  live time. Task 1 of the plan runs the real mapper on the real files and stops and
  reports before any fix is written.
- **U3.** Whether the empty entitlements hide any field the mapper requires (for
  example detailed-mode only fields). Same task and gate as U2.
- **U4.** Whether the refresh token ever expires or is revoked. Nothing in the JWT claims
  suggests so.
- **U5.** The response shape of a 401 from a data endpoint, and the real shape of a
  cancelled or delayed service. No such live sample exists yet.

## 3. Constraints that shape the design

- RTT forbids a token inside a distributed app (spec lines 19-20 of the schema; `docs/spec.md` §7).
  The token handling here is for **debug builds on the developer's own devices only**,
  as today (`ios/Config/Secrets.xcconfig`, `android/local.properties`). A release build
  contains no token and no field log. A backend proxy is a later stage (Stage 6).
- Do not invent RTT response shapes: every parser change is checked against the real
  files from §2 and `downloads/RTT.GH.API-spec`.
- Build every feature on both platforms in the matching layer. iOS is the platform that
  is run live. Android is unit-tested only, and every report says it is unseen.
- 100 requests an hour is tight. The tracker polls every 45 s (about 80 an hour), so
  one session nearly uses the allowance, and with board requests and exchanges the limit
  caps a session at roughly 75 minutes. The app never retries in a tight loop. A 429 is
  surfaced as `ProviderError.http(429)`; the tracker keeps its 45 s cadence, treats it as
  a feed outage and falls back (existing behaviour). The provider records `Retry-After`
  and the remaining counts for the field log only. Honouring `Retry-After` in the tracker
  and adapting the cadence are deferred to Stage 5 and must land before any beta.

## 4. Design

Approach: fix the known breakages first, then add a field log, then run the field test.

### 4.0 Transport that exposes headers (first task; prerequisite for 4.1 and 4.5)

Today neither transport can show response headers or script a multi-step exchange:
Android `HttpResult(status, body)` has no headers (`HttpTransport.kt:10`); iOS `getJSON`
discards the `HTTPURLResponse` (`RttProvider.swift:59-96`); `StubURLProtocol` has one
static `reply` and `headerFields: nil` (`RttProviderTests.swift:11,22`). Add response
headers to `HttpResult` and to the iOS result path, and turn the iOS stub into a
per-path queue (and the Android fake likewise) that can script "exchange, data call, 401,
exchange, data call" and return headers. Existing tests keep passing.

### 4.1 Token exchange (`Providers/` / `provider/`)

A new `AccessTokenSource` (protocol, with a real implementation and a fake for tests)
returns a currently valid access token.

- It is built from the stored refresh token. It calls `/api/get_access_token`, caches
  `token` and `validUntil`, and refreshes when fewer than 60 s remain. Expiry is
  `min(validUntil, now + 19 min)`; an unparseable `validUntil` means 15 min. The 401
  retry is the backstop. `validUntil` has an offset (V1) and is parsed as such.
- Concurrent callers share one in-flight exchange. The exchange runs as its own
  unstructured `Task` (iOS) / independent `Deferred` (Android), so cancelling one caller
  (for example `tracker.stop()`) does not cancel it for the others. A cancelled caller
  still gets `CancellationError` / `CancellationException`, never a wrapped error.
- `RttProvider` takes an `AccessTokenSource` instead of a raw token string. On a 401 from a
  data endpoint it discards the cached token, exchanges once and retries the request once;
  a second 401 becomes `ProviderError.http(401)`.
- An exchange that returns 401, 403 or 429 is not retried and maps to
  `ProviderError.http(code)`; a 200 with a missing or empty `token` maps to `malformed`;
  a network failure maps to `network`.
- `RttToken` still reads the build-time value; the composition root now treats it as the
  refresh token. The exchange does not count against, or run inside, the poll cadence.
  Neither the refresh token nor the access token is ever logged.
- The exchange response is parsed against the real file from V1 (re-captured, §4.4).

### 4.2 Service identity (`RttProvider` / `RttMapper`)

`serviceDetails` removes exactly one leading `gb-nr:` and sends the remainder
(`G77010:2026-12-07`); any other value is sent unchanged. `Service.id` stays as the board
returned it (`gb-nr:...`), because the tracker and UI already key on it and the full
service response returns the prefixed id too (V3; `JourneyTracker.swift:75`). The API also
accepts `identity` plus `departureDate` (schema lines 1192-1210); string surgery is the
simpler route and is kept.

### 4.3 Times without an offset (`RttMapper`)

`parseTime` accepts three forms: with `Z`, with an offset, and with no offset. The last
is read as local time in the `Europe/London` timezone (U1), and only as whole seconds
(`yyyy-MM-dd'T'HH:mm:ss`): a fraction or a missing seconds field is nil on both platforms,
while times with `Z` or an offset keep accepting fractions. Both platforms must give identical instants, pinned by one shared table of
input and expected UTC in the tests, covering:

- a winter date (`2026-12-07T14:32:00` is 14:32Z) and a summer date
  (`2026-07-01T14:32:00` is 13:32Z);
- a time inside the skipped hour (`2027-03-28T01:30:00`) shifts forward by the gap, to
  01:30Z; both platforms already agree on this;
- a time inside the repeated hour (`2026-10-25T01:30:00`) resolves to the **first**
  occurrence, 00:30Z. Java's `atZone` does this; the obvious iOS implementation (a
  `DateFormatter` or `ISO8601DateFormatter` with the London zone) returns 01:30Z, the
  second occurrence, so iOS must resolve the overlap explicitly (checked 2026-12-07 with
  a throwaway Swift snippet). Known limit: a service crossing 01:00-02:00 on the October
  change night is ambiguous by nature and may be read an hour off;
- a service that runs past midnight; a malformed string, which stays nil.

**Runtime self-check.** The board echoes `query.timeFrom` and `query.timeTo` with an
offset (V4). When mapping a board of 3 or more services, if fewer than half of the first
stops' times fall inside that window (10 minutes of slack each side), the field log gets
a `tz-suspect` line. It changes no behaviour. Checked on the real 2026-12-07 board: all 24
times are inside; shifted an hour earlier, 5 of 24 are inside; an hour later, 3 of 24. (A
"most are outside" rule would have missed a one-hour shift: only 12 of 24 are outside.)

### 4.4 Real fixtures

The saved board and service responses become shared fixtures, byte-identical on both
platforms (`gb-nr-live-board.json`, `gb-nr-live-service.json`), plus one for the
access-token exchange, which is written by hand in the real shape observed on 2026-12-07
(the V1 response was not saved, and a re-capture would spend a rate-limited request) with
the token value replaced by a placeholder. Trimming is by deletion only (every third
service of the board, so its times keep their spread; three stops of the service); no
value is edited, so a reviewer can see nothing was invented. Provider and mapper tests assert real dates, stops, delays and CRS codes
on them, so the offset-less shape can never regress unseen.

The existing synthetic fixtures are richer than real RTT data (E1 below): they put
`shortCodes` on `origin[]`/`destination[]` and use `Z` on every timestamp. They stay for
the logic tests; one or two (cancelled, destination dropped) get offset-less variants,
because no live sample of those cases exists (U5). **Open item:** check that RTT's
terms allow committing a trimmed live response as a fixture, and whether the repo will
be public, before the first push of the fixtures.

**Known divergence, asserted not hidden.** On live data a board row's `origin` and
`destination` have no `shortCodes`, so `RttMapper.station(from:)` returns the
description as the id (`RttProvider.swift:106-108`), and `Journey.destinationStop`
would be nil. The tracker is unaffected (it keys on stop `shortCodes` from the service
response, `JourneyMonitor.swift:108-111`). The live-fixture tests assert this
behaviour, a comment on `Journey.destinationStop` records it, and no CRS is invented
from `longCodes`.

### 4.5 Field log (debug builds only)

A `FieldLog` records, per tracker poll and per notable event: time, endpoint (path
only), HTTP status, the four remaining-rate-limit counts, ETA and delay for the
destination, the position-fix accuracy and age and whether it was used, every alarm
schedule/reschedule/cancel with its fire time, and every `ProviderError`. It never
records a token, a full URL with query, or a position.

- Seams. Decision made while planning: no sink is added inside `JourneyTracker` or
  `RttProvider`; the log is fed at the existing injected seams, which leaves the tracker's
  initialiser and its large test surface alone. `RttProvider` takes two optional callbacks:
  `onResponse` (path, status and the `X-RateLimit-Remaining-*` / `Retry-After` headers,
  needs 4.0) and `onNote` (the `tz-suspect` line). A provider decorator logs each poll and
  board call by outcome kind; once a board request has named a destination (its `callingAt`)
  every poll line also carries that destination's live and timetable arrival and the delay,
  so the ETA is logged on every poll and not only when it changes. A location decorator logs
  each fix's accuracy, age and usability (never the position), a scheduler decorator logs
  every alarm call (the pattern `ReportingScheduler` already uses, `SessionModel.swift:298`),
  and `SessionModel` reports every tracker event through an optional `onTrackerEvent`. The
  token source reports each exchange outcome through its own `onEvent`. All of it lives in
  the App layer, the composition layer, so the Providers/Tracking boundary is untouched.
- Build gating: debug builds only. iOS builds it in the debug composition root, as the
  demo mode is. Android uses the `src/debug` / `src/release` source sets (like
  `DemoEntry`), not a runtime flag, with a no-op in release.
- Storage: append-through to a text file, rotated at 500 lines, so a crash or a kill
  keeps the evidence. iOS writes to the app's documents folder. Android writes to
  `filesDir` and shares through a `FileProvider` (debug manifest only). The Settings
  screen (debug builds only) has "Share field log" via the system share sheet.
- The log is the evidence for the field test; tests assert its lines on fake input.
- For the live 401-recovery check (§6, item 2) a debug launch argument
  (`-trainalarm-expire-access-token` on iOS) makes the first cached access token invalid.
  It is compiled out of release builds.

### 4.6 Field checklist

`docs/field-test.md` (kept in the repo) is the walk-through the developer follows on the
phone: build, install, pick a station and a train, watch two polls, go into airplane mode
for at least 3 polls, cancel mid-way, then share the log. It lists what to check and what
"wrong" looks like. Location is checked at the confirm step only: denied location shows
the confirm sheet's warning (`ConfirmSheet.swift:34`), and a permission change during a
session is not picked up until the next session (`SessionModel.swift:175` starts location
once). Fixing that is a finding, not part of this change.

## 5. Out of scope

- Background tracking, Always location permission, Android foreground service (Stage 5).
- A backend proxy, a commercial agreement with RTT, credit to RTT in a public app, and
  sharing one token among users (Stage 6 and before).
- Android device checks (no phone) and Stage 3's Android device test.
- The Android emulator.
- The map screen (Stage 4b).

## 6. Testing and acceptance

Unit tests (both platforms, no network):

- Transport (4.0): headers are returned and the scripted stub/fake plays a multi-step flow.
- `AccessTokenSource`: first call exchanges; a cached token is reused; refresh when under
  60 s remain; concurrent callers share one exchange; cancelling one caller does not
  cancel the exchange for the others; an exchange returning 401, 403 or 429 is not
  retried and maps to `http(code)`; a 200 with a missing or empty `token` maps to
  `malformed`; an unparseable `validUntil` means 15 min.
- `RttProvider` with the scripted transport: the exchange then the data call carry the
  right bearers; a 401 triggers exactly one re-exchange and one retry; a second 401 throws
  `http(401)`; 429 is surfaced as `http(429)`, not retried, and its `Retry-After` and
  remaining counts reach the sink.
- Identity: `serviceDetails("gb-nr:G77010:2026-12-07")` requests `G77010:2026-12-07`; an
  unprefixed or differently prefixed identity is sent unchanged.
- Times: the shared §4.3 table (identical expected UTC on both platforms); the live
  fixtures map to non-nil dates; the `tz-suspect` check fires on a board shifted by an hour.
- End to end: live fixture, `RttMapper`, `JourneyMonitor`: the KGX arrival ETA is 14:39
  (forecast) against 14:32 scheduled, `hasArrived` is false, and the origin stop has no
  arrival. Offset-less variants of the cancelled and destination-dropped fixtures.
- Live-fixture divergence (V7): station id equals the description on board rows; service
  stops resolve to CRS.
- `FieldLog`: lines for each event kind on fake input; a token and a query string are never
  present; rotation at 500 lines keeps the newest; lines survive a simulated restart.
- Existing suites stay green. Counts at `main` (ebfba5c): iOS 294 `func test…`, Android
  295 `@Test`; the plan states the new totals.

Field test (iOS, real phone, real data, app in the foreground) — **passes when** all hold:

1. From the phone, the developer picks a real origin and destination and a real train,
   starts tracking, and sees an ETA, a delay and the route strip populated from live data.
2. **One live 401 recovery:** launched with the expire-access-token argument (§4.5), the
   log shows exactly one exchange and one retry, then at least 10 consecutive polls (about
   8 minutes) with no 400 and no further 401.
3. The `Remaining-Hour` drop equals the number of requests in the log, and the projected
   hourly use, including board calls, is under 100.
4. The ETA shown matches the train's real running to within 2 minutes against another
   source (the RTT website or the station board), checked by the developer, and the log
   shows the ETA came from live data, not the timetable fallback.
5. With location denied at the confirm step, the confirm sheet shows its warning and
   tracking still works from train data. With airplane mode on for at least 3 polls, the
   log shows a GPS-based estimate (`gpsPace`; it is used only in the outage fallback,
   `JourneyMonitor.swift:208-225`, and needs at least 2 fixes within 200 m) and the
   difference from the next live ETA is reported. Fixes with accuracy appear in the log.
6. The alarm is set for the right time for the lead time chosen: the logged fire time
   equals the logged ETA minus the lead time (the Stage 3 harness stays the proof of
   delivery; this test checks the scheduled time only).
7. The developer drags the new 1-30 lead-time ruler in the same session (an open item
   from the lead-time change, not a requirement of this feature).

**This test proves the GMT case only.** The offset-less rule (U1) is indistinguishable
from UTC today. A live BST board and service capture is a **release gate** (added to
`docs/spec.md` Stage 6), with the `tz-suspect` check as the interim guard. A simulator
result is not a pass for items 1-7. Android is compiled and unit-tested only and is
reported as unseen.

## 7. Docs to update

`docs/spec.md` §3 (verified facts: token exchange, identity, offset-less times, rate
limits) and §8 Stage 4 line; `README.md` token instructions (refresh token, exchange);
`.ai/tech-stack.md` (secrets, logging); `.ai/architecture.md` (`AccessTokenSource`,
`FieldLog`); `.ai/testing-guide.md` (live fixtures, scripted transport); the Providers and
Tracking READMEs; `ios/CLAUDE.md`, `android/CLAUDE.md` and the Android README if their
commands or conventions change; `docs/spec.md` Stage 6 (BST release gate, rate-limit
cadence).

## 8. Risks

- The offset-less time rule (U1) is only provable on a summer date; a one-hour error would
  fire alarms an hour wrong in summer. Mitigation: shared table, `tz-suspect` check, BST
  release gate.
- Android is unit-tested only. `timeFrom` on Android is `Instant.toString()`, which can carry
  fractional seconds, while iOS truncates to whole seconds (`RttProvider.kt:57`,
  `RttProvider.swift:34`); both are made whole seconds for parity (RTT's handling of
  fractions is unverified).
- Known small gaps found by the audit and not fixed here: `display.rateLimited` reflects only
  the first failure of an outage (`JourneyMonitor.swift:177-181`, `SessionModel.swift:252`).
- The rate limit is shared across everything using the token, including the developer's
  own portal use.
- A 20-minute access token plus a 45 s poll means about one exchange per 26 polls; the
  exchange must not count against the poll cadence.
- Field-test findings that are not parser bugs (for example a wrong ETA from the
  tracker logic) are logged as findings and, if small, fixed here; larger ones become
  their own change.
