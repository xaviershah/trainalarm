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
