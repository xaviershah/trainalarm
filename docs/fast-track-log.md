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
