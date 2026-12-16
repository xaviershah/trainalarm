# Fast-track log

Append-only, newest last. Covers the prototype push on `prototype/fast-track`
(Stage 5 onwards). Each entry: date, what, why, decisions and rulings, audits
(verdict, findings, action), test numbers, what is still unproven.

## 2026-12-08: Start

- Branch `prototype/fast-track` created from `main` at `5b1febc`.
- Mandate: Xavier gave autonomy for this push only (see handoff prompt). Audits
  stay; no push or merge to `main`; one final PR left unmerged.
- Toolchain: simulator "iPhone 17 Pro" present; Gradle offline works with
  `ANDROID_HOME=$HOME/Library/Android/sdk`; `gh` logged in as xaviershah;
  superpowers plugin 6.4.1 (matches the skill's compatibility check).
- Removed two iCloud duplicate build folders (`app/build/reports/tests/*/classes 2`),
  untracked build output, so Gradle runs clean. The `docs/ux-reference/* 2.jpeg`
  files are untouched.
- Unproven so far: everything listed in the handoff (GPS, BST, Android on device,
  background behaviour).

## 2026-12-08: Stage 5 spec

- Research (Sonnet, Apple and Android docs) confirmed: CLBackgroundActivitySession + location mode for
  When-In-Use background; significant-change relaunch needs Always; Android `location` FGS has no timeout,
  needs location granted, setAlarmClock survives Doze and Task Manager Stop. NOT confirmed (device-test
  items): iOS timer/network loop while backgrounded, iOS force-quit relaunch, Android START_STICKY restart of
  a location FGS, swipe-from-recents, notification dismissability. Apple's modern doc pages are
  JS-rendered, so Apple facts come from WWDC transcripts and the archived guide.
- Ruling: no worktree for stage branches (EnterWorktree bases on the default branch, not the
  integration branch; iCloud and token copies add cost). Work is on `feature/stage-5-background`.
- Spec audit (Sonnet): verdict on track, 3 blockers, 8 should-fix. All accepted and verified against code
  where checkable: Always permission must not be an optional kind (`start()` requests every optional
  kind); iOS Always request needs an asked-once flag and its own continuation; Android location FGS only
  with location granted; resume race guard; seed the monitor on resume instead of rescheduling;
  stop significant-change when no record; `maxFixAge` must cover the slowest cadence; `rateLimited`
  ripple through exhaustive switches; test fakes need `sleepDurations`. Nice-to-haves applied: copy softened
  until a device passes. Not applied: HTTP-date `Retry-After` (RTT spec says seconds).

## 2026-12-08: Stage 5 plan

- Dry-run: iOS baseline `xcodebuild test` on "iPhone 17 Pro" passes (exit 0, ran from `ios/` after `xcodegen generate`); Gradle offline works. Plan commands match.
- Plan audit (Sonnet): no blockers, 6 should-fix, all accepted: missed Android switches (`AccessTokenSource.failureKind`, `FieldLogFormat`); iOS token source reads `http.allHeaderFields` (no transport type); `maxFixAge` left alone, new `monitorMaxFixAge` (the Nearest lookup also reads it); task 4 split into 4a/4b with defaulted init parameters; `LocationControl` fake update named; resume wiring settled (RootView `.task`).

## 2026-12-08: Stage 5 implemented (PR into prototype/fast-track)

Built on both platforms, unit-tested only. NOT DONE: device-pending (`docs/device-test-stage5.md`).
- What: `ProviderError.rateLimited` with `Retry-After` (seconds, cap 900); `PollCadence` (base 60 s; 90 s from 60 to 20 min before the alarm; 180 s beyond 60 min; exponential backoff on 429 capped at 600 s); `monitorMaxFixAge` 540 s; `ActiveJourneyStore` and `resumeIfNeeded` (expiry, no re-ring, race guards, monitor seeded with the saved alarm time); settings-only `backgroundLocation` permission; honest footer copy; iOS `startJourneyTracking` (background session, significant-change with Always); Android `TrackingService` (foreground, type location), `BackgroundHost`, battery and background-location rows, manifest test.
- Process: 9 implementer dispatches, a task review each, 3 fix rounds, final whole-branch review (Sonnet, ruling: no Opus), one final fix wave plus a scoped re-review. All audits ran.
- Rulings: no worktree; boundary at exactly 20 min gives 90 s (spec over plan text); tasks 3+4a, 5+6, 7a+7b dispatched together; no separate review for docs-only Task 8 (covered by the final review); the Android background-location row's text is its rationale (no dialog); final reviewer on Sonnet.
- Accepted minors (all logged in the SDD ledger, now deleted with the workspace): iOS Retry-After overflow test missing, a few weak race tests, timeout task not cancelled early, notification icon placeholder, tap PendingIntent may stack MainActivity, `start()` writes the record via the first accepted schedule rather than directly (an older record from a failed resume can survive until rule 2 clears it), iOS Nearest lookup during a resume that then fails can leave plain GPS running (foreground only).
- Fresh verification by me on the final tree: iOS full suite exit 0 (xcodebuild, iPhone 17 Pro simulator; count not read), Android debug 458 and release 443 tests, 0 failures, lintDebug OK.
- UNPROVEN (device): iOS timer and network loop while backgrounded; force-quit relaunch; background-session creation on a relaunch; Always upgrade prompt; Android restart of a location foreground service from the background, swipe from recents, notification dismissal, background-location settings flow, battery row. Android has never been seen running.

## 2026-12-09: Paused overnight (Xavier asked for a stopping point)

- State: Stage 5 merged into `prototype/fast-track` as PR #17 (`0857227`), CI green on iOS and Android. `main` untouched. Final PR `prototype/fast-track` -> `main` NOT opened yet (work not finished).
- Blocked, not worked around: the read-only RTT probe for idea B1 (what a past `timeFrom` returns). My first step, a check that `ios/Config/Secrets.xcconfig` holds the token key, was denied by the auto-mode permission classifier. I did not retry or take another route to the file. To continue, Xavier either allows a script that reads the token file without printing it, or runs the probe himself.
- Remaining backlog, in the handoff's order: B1 (needs the probe above), B2 (visual journey: map vs richer strip; my leaning is a richer route strip with a clearly labelled interpolated position, no map library), C (Realtime Trains credit with link; local token proxy with tests, not deployed; release build config; TestFlight and Play prep docs), D (store texts, privacy policy draft), E (Android device checklist for Stage 3 exists as A0 in `docs/device-test-stage5.md`; PR #14 to #16 findings review; keep spec/README current).
- Leftover remote branch `feature/stage-5-background` (merged); not deleted, left for Xavier like the two earlier ones.

## 2026-12-09: B2 live route timeline spec

- Ruling: B2 is a vertical stop timeline with live per-stop times and a labelled estimated position, no map library (RTT gives no train position; a map needs a library and attribution; Stage 4b stays).
- Spec audit (Sonnet): on the right track, no earlier-work blockers; 12 should-fix, 3 nice, all accepted: row state derived from one monotonic frontier (not per row); defined times for first/last/arrival-only/departure-only stops; `Stop.bestDeparture` added; `RouteProgress` and the strip deleted (it counted PASS and cancelled stops as stops to go, a real bug); `between` arithmetic guarded (zero length, nil times); position computed from the full list ("on its way" when boarding mid-route); refresh callback guarded by a tracker token and keeps the last good timeline; `liveStops` on `SessionModel`, not `TrackingDisplay`; timeline vs hero ETA reconciled while the feed is lost; duplicate-station rule; a "Ships when" line; demo data gets `hasArrived` and a long-route scenario. Not applied: a `hasDeparted` flag (ruled out of scope).
- B2 plan audit (Sonnet): no blockers, 6 should-fix, 4 nice, all accepted: demo data cannot show an at-stop row (every stop had arrival = departure) so a `tracking-at-stop` scenario and a dwell were added (a spec addition), plus the `tracking-long` plumbing and the hard-coded scenario counts; the cancelled-strike cannot appear in the cancelled demo scenario so it is unit-tested only (not claimed in screenshots); "no extra calls" test gets a defined baseline and a call counter; old `RouteProgress` tests are deleted not rewritten; `ServiceBuilder` needs departure parameters; `A = -1` rule; tasks 3 and 4 split.

## 2026-12-09: B2 live route timeline implemented (device-pending)

- Built on both platforms: `Stop.bestDeparture`, pure `RouteTimeline` (+ `RouteTimelineText`), `liveStops` on `SessionModel` fed by a `StopsReportingProvider` (zero extra requests; token-guarded), a vertical timeline view replacing the route strip (`RouteProgress`, `RouteStripView`, `ProgressTrack` deleted), demo dwell + `tracking-at-stop` + `tracking-long` scenarios (spec additions), docs.
- Verified: iOS full suite exit 0; Android 522 debug / 503 release tests, 0 failures, lint and release build OK; iOS simulator screenshots of the tracking family looked at. NOT verified: how it looks on Android; a real ride (position accuracy, PASS rows and cancelled calls in live data).
- Ruling: after viewing screenshots the notice cards (cancelled, dropped, feed lost) were moved above the timeline on both platforms, since the taller timeline pushed them below the fold.
- Known minors accepted: cancelled demo shows "3 stops left" under "Train cancelled" (demo overlays a cancel event on a running train); "Not left yet" / "on its way" labels have no "(estimated)"; dimmed rows may be low contrast; marker icon may overflow at accessibility sizes; the screenshot script hits the location dialog on an undecided simulator (workaround: grant location first).
- B2 merged into prototype/fast-track as PR #18 (dc3ddb2) after green CI. One iOS CI run was cancelled at 15 minutes (runner, the same commit had passed on the push run); re-ran the job once, passed. Next: C (Stage 6 prep).

## 2026-12-09: C1 credit link merged; C2 proxy spec audited

- C1: Settings > About credits Realtime Trains with two tappable links (site, terms) on both platforms; merged as PR #19 after green CI. Unit-tested and built only: the iOS settings screenshot cuts off before About so the links were NOT seen; Android never seen; the commercial agreement is still open.
- C2 (token proxy + release config) spec audited by Sonnet: 1 blocker (my "no workflow scope" claim was stale: `gh auth status` shows `workflow`, so a proxy CI job is added), 8 should-fix, all accepted: per-path exact allowlist and query allowlist, redirect/token-leak guard, response-header allowlist, global + per-IP buckets and a short cache (a per-IP bucket alone does not protect RTT's 10/min), injectable clock and ephemeral ports, `//` comment trap in xcconfig, Release-only proxy needs a debug override, loopback-http debug-only (release requires https), `liveDataSetUp` must follow the resolved endpoint, local-only Release verification commands, one shared resolver table for both platforms.
- C2 plan audit (Sonnet): no blockers, 5 should-fix, 6 nice, all accepted: Release build needs -sdk iphonesimulator + CODE_SIGNING_ALLOWED=NO; iOS Debug needs the Proxy.xcconfig include too; RttProvider new params last with defaults (0 test edits); architecture.md owner; demo gating must follow the resolved endpoint; T2/T3 split in two.

## 2026-12-09: C2 RTT token proxy and release config implemented (device-pending, not deployed)

- Built: `tools/proxy` (Python stdlib reference proxy: exact path + per-path query allowlists, token exchange with single flight and compare-and-clear 401 retry, header allowlist, global + per-IP buckets, short cache, hardening; 98 tests, CI job `proxy.yml`), and on both platforms `RttEndpoint` (one resolver table), `RttProvider` base URL + no-auth mode, composition, `liveDataSetUp` and demo gating from the resolved endpoint, Release build config (`RTT_PROXY_BASE_URL`; iOS `Release.xcconfig` + `Proxy.xcconfig.example`; Android `-Prtt.proxyBaseUrl`), debug override (iOS `-trainalarm-proxy-url`, Android intent extra), debug-only cleartext config on Android. `docs/release-prep.md` covers running the proxy, pointing a Release build at it and a TestFlight / Play internal-testing checklist.
- Verified: proxy 98 tests (CI too); iOS full suite exit 0 plus a Release build; Android debug 560 / release 541, lint, assembleRelease; local plutil checks (Release token empty, proxy URL as configured), generated release BuildConfig (token empty), merged manifests (debug has networkSecurityConfig, release none); iOS simulator allows http localhost with no ATS key. Security review and re-review of the proxy found and fixed: `///` path bypass, a Content-Length 500, truncated upstream bodies served as 200, unbounded cache memory, a slow-drip upstream, a `BIND=0` guard bypass.
- NOT verified: any deployed proxy; a real RTT call through the proxy (refresh-token entitlements, real 429 headers); real device behaviour; TestFlight / Play upload; whether RTT's terms allow this before the commercial agreement (still open); Android cleartext to the emulator host.
- Ruling: no device position is sent to RTT or the proxy (code, timeFrom, filterTo, uniqueIdentity only); documented in release-prep for Xavier's store privacy answers.
- Known minors accepted: out-of-range ports accepted by both URL parsers (fail at connect); iOS may decode a %-encoded host that Android rejects (debug only, harmless); javaStringLiteral untested; the iOS Release token check is a manual plutil step.

## 2026-12-09: C2 merged (PR #20, d4936cd); two CI-only findings

- Python 3.12 finding: my first "98 tests pass" evidence came from Python 3.11 only. On the CI runner (3.12) 50 tests failed with 502: after a non-keep-alive upstream reply `http.client` closes the socket, and `sock.settimeout()` on it raises EBADF. Fixed (check `resp.isclosed()` first). The proxy CI job now runs a 3.11 / 3.12 / 3.13 matrix.
- Flaky test: the server logs after it sends the reply, so tests that read the log straight after a response sometimes saw no line (one CI failure on 3.12). Tests now poll with a bounded wait (`wait_logs`); 12 of 12 local runs pass on 3.11 and 3.12.
- iOS CI was cancelled at 15 minutes again on one run of a commit that passed on its other run; re-ran the failed job once, passed. Runner flake, not code.
- Merged after every check was green on the final commit (ac2eecd): iOS, Android, proxy 3.11 / 3.12 / 3.13.

## 2026-12-10: Paused for the evening (Xavier asked for a stopping point)

- State: A (Stage 5), B2 (timeline, #18), C1 (credit link, #19) and C2 (proxy + release config, #20) are merged into `prototype/fast-track` (head d4936cd). `main` untouched. Final PR `prototype/fast-track` -> `main` NOT opened (D and E not done).
- Still blocked, not worked around: B1 (the read-only RTT probe needs Xavier's decision; see `docs/needs-xavier.md`).
- Next: D (store listing text, AlarmKit review notes, Android exact-alarm declaration text, privacy policy draft; docs only), then E (housekeeping), then the final PR and summary. Details and the starting prompt are in `docs/fast-track-resume.md`.

## 2026-12-10: D store prep drafted (docs only)

- Added `docs/store-prep.md`: listing text, Apple AlarmKit review notes, Play exact-alarm / full-screen / foreground-service / background-location declarations, data-safety and App Privacy answers, privacy policy draft. All company details are marked placeholders (nothing invented). Nothing submitted.
- Findings while writing it (recorded, not fixed here): the iOS target has no privacy manifest (`PrivacyInfo.xcprivacy`) though it uses UserDefaults; a Release build has no demo mode, so an Apple reviewer needs the deployed proxy to see anything (my first draft wrongly described a demo button: caught by checking `DemoProvider`, which is Debug only).
- Ruling: the app declares `SCHEDULE_EXACT_ALARM`, so no `USE_EXACT_ALARM` core-functionality form is claimed; the alternative text is kept in the doc for Xavier.
- Not verified: every statement about store rules is from memory of the policies, not rechecked against the live consoles; no device behaviour.

## 2026-12-10: E housekeeping (docs only)

- README status, layout and the "token needs a proxy" sentence brought up to date; stale proxy test counts (96) corrected to 98 in `docs/spec.md` and `docs/release-prep.md`; new `docs/known-minors.md` collects the accepted minors from PR #14, #15, #17, #18 and #20 (PR #16 had none beyond what is in its description). The Android device checklist already exists (A0 to A7 in `docs/device-test-stage5.md`).
- Ruling: no new code in E. Nothing here was verified by a build; these are docs, checked by re-reading against the code.

## 2026-12-10: Final PR opened

- PR #23 `prototype/fast-track` -> `main`, left UNMERGED for Xavier. Backlog state: A, B2, C1, C2, D, E done; B1 blocked on the RTT probe.

## 2026-12-10: Project review (manager, engineer, customer views), docs-only fixes

- Manager view: fixed dangling references to the deleted Stage 5 design spec (spec.md, device-test-stage5.md); stale test counts in `.ai/testing-guide.md`; stale "placeholder view" lines in the iOS and Android READMEs; added an at-a-glance stage table at the top of spec §8.
- Engineer view: provider boundary holds (concrete `RttProvider` only in the two composition roots); no secret-looking strings in tracked files; secrets files gitignored. **Real finding:** spec §5 promised a timetable-based fallback notification that was never built (the OS-registered alarm is the only net); the spec now says so, and my own store listing draft had repeated the claim, so it was removed along with a "platform changes" claim that is also not in the code.
- Client/customer view: walked the iOS screenshots as a first-time user (home, confirm, tracking, ringing). Flow reads clearly. The tracking footer sentence sits under the pinned button until scrolled (minor, in known-minors).
- Capacity finding: RTT's 100 requests an hour per token covers roughly 1 to 5 concurrent riders (one `/service` request per poll). Written into `docs/release-prep.md` and needs-xavier: ask RTT for a higher limit before a beta.
- Not changed (needs a build or a decision): Android `allowBackup`, a second fallback notification, whether to build the map.

## 2026-12-16: Home and map built (feature/home-and-map, PR into `prototype/fast-track`)

- Built under Xavier's mandate to fast-track: a bottom tab bar (Plan, Journey, Settings), the platform number on board rows, and a MapLibre route map with an estimated train marker on the Journey tab (OpenFreeMap tiles, two bundled styles in `data/map/` with a sync check and CI). Full workflow: spec and plan audited by Sonnet, ten tasks built subagent-driven with a task review each, fix rounds on iOS (map size, controls, update handling) and Android (update lambda never re-running, status-bar inset), and a final whole-branch review (merge-ready, no blockers).
- Checks, run fresh by me: iOS 603 tests, Android 619 unit tests plus lint, Python 4, style sync check, Debug and Release builds on both platforms. CI never builds Release; those two builds were local.
- Verified by tests and iOS simulator screenshots (tiles off or broken) only. NOT verified: the map on a device, with real tiles, or anything on Android at runtime; alarm behaviour. Checklist: `docs/device-test-map.md`.
- Rulings I made (they can be reversed): Android MapLibre pinned at 12.3.1 because 13.8.0 needs Kotlin 2.2 (project is on 2.0.20); map block 28 percent of height (170 to 260) instead of the spec's 38 percent so the timeline is not pushed off screen; Android status-bar inset added once at the root because nothing handled edge-to-edge; no `-map-tiles` flag on Android; the final reviewer ran on Sonnet.
- Size cost: iOS simulator Release `.app` 5.1 MB to 21.6 MB; Android all-ABI release APK 18.77 MB to 71.15 MB. Consider ABI splits or an AAB at release.
- Next: route search with changes (needs a timetable data-source decision and its own spec), then the release-readiness pass.
