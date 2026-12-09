# Fast-track: where we stopped (2026-12-09) and how to resume

## State
- Integration branch `prototype/fast-track` (pushed). Stage 5 is merged into it (PR #17, `0857227`), CI green. `main` is untouched. The final PR `prototype/fast-track` -> `main` is NOT opened yet; when the work is finished, open ONE PR and leave it unmerged for Xavier.
- Stage 5 is built and unit-tested on both platforms (iOS full suite exit 0; Android debug 458, release 443, lint OK). It is NOT device-verified: see `docs/device-test-stage5.md` (no check has been run).
- Records: `docs/fast-track-log.md` (append-only, newest last), `docs/needs-xavier.md` (human-only steps).

## Blocked on one decision from Xavier
The read-only RTT probe for idea B1 (what a past `timeFrom` returns for his token) needs a script that reads `ios/Config/Secrets.xcconfig` without printing it. The auto-mode classifier denied even a key-presence check on that file. Do not retry or work around it. Either Xavier allows that script (a Bash permission rule) or runs the probe himself and sends the result. Until then, do B2, C, D, E, which do not need it.

## Remaining backlog (handoff order)
- B1 already-running trains (needs the probe; also check what the tracker does when the train has already passed the boarding stop).
- B2 more visual journey: leaning to a richer route strip with a clearly labelled interpolated position (RTT gives per-stop times, not train position); no map library.
- C Stage 6 prep: Realtime Trains credit with link in the app (both platforms); local token proxy with tests (do NOT deploy); release build config (release builds call the proxy); TestFlight and Play internal-testing prep docs.
- D Stage 7 prep: store listing text, AlarmKit review notes, Android exact-alarm declaration text, privacy policy draft.
- E housekeeping: review findings in PR #14 to #16 descriptions; keep `docs/spec.md`, README and `.ai/` true.

## Working rules that still apply
- Mandate (Xavier, for this push only): act as Xavier on product and process decisions; use the `gl-starting-a-feature` workflow with its audits (Sonnet spec audit, plan dry-run and audit, per-task reviews, whole-branch review, own fresh verification); self-merge (squash) PRs only into `prototype/fast-track`; stage branches `feature/...` or `bugfix/...` off it; no worktree (EnterWorktree bases on the default branch); never push to or merge into `main`, `dev` or `master`; never force push; helper agents are Sonnet only (never Opus or Haiku); no token ever printed, logged or committed; never open `ios/Config/Secrets.xcconfig` or `android/local.properties`; no invented RTT shapes; no legacy `api.rtt.io`; no Darwin; no shared cross-platform layer; no claims of device behaviour from simulator, emulator or unit tests; no accounts, deploys or spending; do not delete the untracked `docs/ux-reference/* 2.jpeg` files.
- Machine: one platform build at a time; remove iCloud duplicates before Gradle (`find android/app/build -name "* [0-9]*" -prune -exec rm -rf {} +`); never build inside the repo; force fresh Gradle tests with the `clean...` tasks; `./gradlew --stop` when idle.
- Stop only for: credentials or accounts needed, irreversible or outside-repo actions, a security-sensitive action, the same check failing three times, or a plan so broken every path is a guess. Everything else: rule, log, continue.

## Starting prompt (paste into a new window)

> Continue the TrainAlarm fast-track prototype push in `/Users/Xavier/Desktop/personal_projects/TrainAlarm`. Read `docs/fast-track-resume.md` first, then the last entries of `docs/fast-track-log.md`, `docs/needs-xavier.md`, `CLAUDE.md`, `docs/spec.md` §8 and the memory index. Check out `prototype/fast-track` (it is pushed; `git pull --ff-only`), confirm `git status` is clean apart from the untracked `docs/ux-reference/* 2.jpeg` files, and confirm `gh auth status`. The standing mandate from the original handoff still applies to this push (you act as Xavier, audits stay, self-merge only into `prototype/fast-track`, never touch `main`, Sonnet helpers only). Stage 5 is merged and device-pending. Do not touch the token file; the RTT probe (idea B1) is blocked until I allow it or run it myself, so start with B2 (richer route strip, no map library), then C, D, E, appending to the log after each piece. When everything reachable is built, open ONE final PR `prototype/fast-track` -> `main`, leave it unmerged, and send me the summary: what is verified and how, what is NOT verified, the needs-Xavier list, every ruling, and the PR link.
