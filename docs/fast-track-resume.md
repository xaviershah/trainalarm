# Fast-track: where we stopped (2026-12-10) and how to resume

## State
- Integration branch `prototype/fast-track` (pushed, head d4936cd). Merged into it, all with green CI: Stage 5 background hardening (#17), B2 live route timeline (#18), C1 Realtime Trains credit link (#19), C2 token proxy + release config (#20). `main` is untouched. The final PR `prototype/fast-track` -> `main` is NOT opened yet; open ONE when the work is finished and leave it unmerged for Xavier.
- Nothing here is device-verified: Stage 5 background behaviour, the timeline on a real ride, Android visuals, and a deployed proxy are all unproven (see `docs/device-test-stage5.md` and `docs/needs-xavier.md`).
- Records: `docs/fast-track-log.md` (append-only, newest last; last entry is this pause), `docs/needs-xavier.md`, `docs/release-prep.md`.

## Blocked on one decision from Xavier
The read-only RTT probe for idea B1 (what a past `timeFrom` returns for his token) needs a script that reads `ios/Config/Secrets.xcconfig` without printing it. The auto-mode classifier denied even a key-presence check on that file. Do not retry or work around it. Either Xavier allows that script (a Bash permission rule) or runs the probe himself and sends the result. Until then, do B2, C, D, E, which do not need it.

## Remaining backlog
- B1 already-running trains: still blocked (see above).
- D Stage 7 prep, docs only: store listing text, AlarmKit review notes, Android exact-alarm declaration text, privacy policy draft. Facts to use: no device position is sent to RTT or the proxy (code, timeFrom, filterTo, uniqueIdentity only); the app credits Realtime Trains in Settings > About; see `docs/release-prep.md`. Do not invent a company name, address or contact: leave clearly marked placeholders and add them to needs-xavier.
- E housekeeping: review findings in the PR #14 to #16 descriptions; Android device checklist (A0 in `docs/device-test-stage5.md` exists); keep `docs/spec.md`, README and `.ai/` true.
- Then: open the ONE final PR `prototype/fast-track` -> `main`, unmerged, and send the final summary.
- Lessons from C2 to keep: verify on the CI's Python (3.12) as well as 3.11 (`/usr/local/bin/python3.12` exists locally); a CI job cancelled at exactly 15 minutes is a runner flake: re-run the failed job once.

## Working rules that still apply
- Mandate (Xavier, for this push only): act as Xavier on product and process decisions; use the `gl-starting-a-feature` workflow with its audits (Sonnet spec audit, plan dry-run and audit, per-task reviews, whole-branch review, own fresh verification); self-merge (squash) PRs only into `prototype/fast-track`; stage branches `feature/...` or `bugfix/...` off it; no worktree (EnterWorktree bases on the default branch); never push to or merge into `main`, `dev` or `master`; never force push; helper agents are Sonnet only (never Opus or Haiku); no token ever printed, logged or committed; never open `ios/Config/Secrets.xcconfig` or `android/local.properties`; no invented RTT shapes; no legacy `api.rtt.io`; no Darwin; no shared cross-platform layer; no claims of device behaviour from simulator, emulator or unit tests; no accounts, deploys or spending; do not delete the untracked `docs/ux-reference/* 2.jpeg` files.
- Machine: one platform build at a time; remove iCloud duplicates before Gradle (`find android/app/build -name "* [0-9]*" -prune -exec rm -rf {} +`); never build inside the repo; force fresh Gradle tests with the `clean...` tasks; `./gradlew --stop` when idle.
- Stop only for: credentials or accounts needed, irreversible or outside-repo actions, a security-sensitive action, the same check failing three times, or a plan so broken every path is a guess. Everything else: rule, log, continue.

## Starting prompt (paste into a new window)

> Continue the TrainAlarm fast-track prototype push in `/Users/Xavier/Desktop/personal_projects/TrainAlarm`. Read `docs/fast-track-resume.md` first, then the last entries of `docs/fast-track-log.md`, `docs/needs-xavier.md`, `CLAUDE.md`, `docs/spec.md` §8 and the memory index. Check out `prototype/fast-track` (it is pushed; `git pull --ff-only`), confirm `git status` is clean apart from the untracked `docs/ux-reference/* 2.jpeg` files, and confirm `gh auth status`. The standing mandate from the original handoff still applies to this push (you act as Xavier, audits stay, self-merge only into `prototype/fast-track`, never touch `main`, Sonnet helpers only). Stage 5, B2, C1 and C2 are merged and device-pending. Do not touch the token file; the RTT probe (idea B1) is blocked until I allow it or run it myself, so start with D (docs only), then E, appending to the log after each piece. When everything reachable is built, open ONE final PR `prototype/fast-track` -> `main`, leave it unmerged, and send me the summary: what is verified and how, what is NOT verified, the needs-Xavier list, every ruling, and the PR link.
