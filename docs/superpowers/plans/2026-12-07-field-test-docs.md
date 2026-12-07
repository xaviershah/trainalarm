# Field-test docs corrections: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Make `docs/field-test.md`, `docs/spec.md`, `README.md` and `.ai/tech-stack.md` true after the 2026-12-07 field run on the iPhone.

**Architecture:** Docs only. Exact text replacements, no code, no builds.

**Spec:** none (lightweight path). Source: what the field test showed. The app polls every **60 s**, not 45 s (`SessionModel.pollInterval = 60` on both platforms; `TrackerConfig`'s 45 s is an unused default), so about 60 requests an hour, not 80. The `-derivedDataPath build` flag in the build line puts the build inside the iCloud-synced repo and code signing fails. `devicectl` needs `--` before an app argument. A stationary airplane-mode run gives `lastKnownTrajectory`, never `gpsPace`. The "Location is off" card replaces the old confirm-sheet warning, which could never be seen (PR #15, merged separately).

## Global Constraints

- Docs only: change no code and no other file than the four named. Keep each file's style.
- No team id, no personal bundle id, no token and no personal path in any doc: use the placeholders `<your team id>`, `<your free-account bundle id>`, `<xctrace UDID>`, `<devicectl id>` as the existing text does.
- Do not claim anything the field run did not show: the GPS-pace estimate and any British Summer Time date are NOT yet seen; Android was never seen running.
- Never read `Secrets.xcconfig` or `local.properties`; no network. Commit locally only, no push: `<Type>: <Short description>` with the trailer `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`; stage only the four files; run `git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"` first: must print 0. Sonnet only. The checkout has untracked iCloud duplicate images under `docs/ux-reference/`: never `git add -A`.

## Review Focus

1. Every changed number and command is true against the code (poll interval 60 s; the `--` separator; the DerivedData path).
2. Nothing now says the field run is pending, and nothing claims more than was seen.
3. No identifier or secret was added.

---

### Task 1: Apply the corrections

**Files:** Modify `docs/field-test.md`, `docs/spec.md`, `README.md`, `.ai/tech-stack.md`

- [ ] **Step 1: `docs/field-test.md`.** Read the file, then make these replacements (each `old` text appears exactly once):

1. Rate-limit bullet. Old: `One tracking session is about 80 requests an hour: run one session at a time and do not also browse the RTT API portal.` New: `One tracking session polls once a minute, about 60 requests an hour, plus a few for browsing stations: run one session at a time and do not also browse the RTT API portal.`

2. Build bullet. Replace everything from `- Build and install a **debug** build on the phone:` down to and including the line `  Those two ids stay on the command line only.` with:

```
- Build and install a **debug** build on the phone: `cd ios && xcodegen generate`, then
  `xcodebuild -scheme TrainAlarm -configuration Debug -destination "id=<xctrace UDID>" -allowProvisioningUpdates DEVELOPMENT_TEAM=<your team id> PRODUCT_BUNDLE_IDENTIFIER=<your free-account bundle id> build`
  and install the built app with `xcrun devicectl device install app --device <devicectl id> "$(ls -d ~/Library/Developer/Xcode/DerivedData/TrainAlarm-*/Build/Products/Debug-iphoneos/TrainAlarm.app)"` (if you have several `TrainAlarm-*` folders there, pass the newest one's path).
  Those two ids stay on the command line only.
- **Do not add `-derivedDataPath build`.** The repo lives in the iCloud-synced `~/Desktop`, which stamps files with extended attributes, and code signing then fails with "resource fork, Finder information, or similar detritus not allowed". The default DerivedData folder under `~/Library` is not synced.
- `xcrun xctrace list devices` may show the phone as Offline while `xcrun devicectl list devices` shows it as `available (paired)`. The build still works: use the `xctrace` id for `xcodebuild`, and the `devicectl` id for install and launch.
```

3. Run A step 3. Old: `Watch at least 10 polls (about 8 minutes).` New: `Watch at least 10 polls (the app polls once a minute, so about 10 minutes).`

4. After the Run A step 4 line (`4. Open Settings, then Developer alarm harness, and tap Share field log; send it to yourself.`) add a new line:

```
   Or pull the log straight off the phone: `xcrun devicectl device copy from --device <devicectl id> --domain-type appDataContainer --domain-identifier <your free-account bundle id> --source Documents/field-log.txt --destination ./field-log.txt`.
```

5. Run B. Replace the whole paragraph under `## Run B: forced 401 recovery (pass criterion 2)` with:

```
Launch with the argument `-trainalarm-expire-access-token` (Xcode scheme > Arguments, or `xcrun devicectl device process launch --device <devicectl id> --terminate-existing <your free-account bundle id> -- -trainalarm-expire-access-token`; the `--` is required, otherwise `devicectl` reads the argument as one of its own options). The first data call (loading the departure board) goes out with an invalid token. Nothing should look different on screen. Start tracking as in Run A. The log must show, as its first lines, one `http path=/gb-nr/location status=401`, one `token exchange ok`, a `status=200` retry in the same second, and then normal polls. A 401 carries no rate-limit headers and uses none of your quota.
```

6. Run C. Replace the whole paragraph under `## Run C: no data (pass criterion 5, GPS)` with:

```
Keep the app open on screen the whole time: leaving it pauses polling (background tracking is Stage 5). During a tracking session turn on airplane mode for at least 3 polls (about 3 minutes), then turn it off. The screen shows a "No live data" card and an "Estimated arrival" card. The log should show `event feedLost`, `event etaEstimated ...`, and then `event feedRecovered` on the first poll after airplane mode is off, with `rescheduled=false` (the alarm does not move). Standing still you will see `source=lastKnownTrajectory`. `source=gpsPace` appears only when you are moving towards the destination at about walking pace (1 m/s) or faster with 2 or more good fixes (a walk, a bus or a train): that part needs a test while moving.
```

7. Run D. Replace the whole paragraph under `## Run D: location denied` with:

```
In the iOS Settings app open TrainAlarm > Location and choose **Never** (set it back to "While Using" afterwards). Start tracking any train. The tracking screen must show a "Location is off" card ("There is no GPS backup if live data drops. Turn it on in Settings."), tracking must still work from train data, and the log shows `fix none` on every poll. If the live feed also drops, the "No live data" card says "Using the timetable only." (Changing the permission during a session is not picked up until the next session: that is a known gap, not a failure of this test.)
```

8. Table row. Old: `` `ok` every 45 s, with `` New: `` `ok` about once a minute, with ``.

9. Pass criterion 5. Replace the line starting `5. Location denied:` with:

```
5. Location denied: the "Location is off" card is shown while tracking and the log shows `fix none`. Airplane mode: `feedLost`, an estimate and `feedRecovered` are logged. The `gpsPace` estimate needs you moving (see Run C).
```

- [ ] **Step 2: `docs/spec.md`.** Read lines ~181-200, then:

1. In Stage 4 replace `the foreground field run on a phone (` + "`docs/field-test.md`" + `) is **pending**, it has not been run; Android unseen.` with:

```
the foreground field run on an iPhone against live RTT data (`docs/field-test.md`) was done on 2026-12-07 and passed: a normal journey (13 clean polls, the live ETA matched another source, the alarm rang at the logged time), one forced live 401 recovered by one token exchange and one retry, losing the data feed (airplane mode) fell back to a last-known estimate and recovered, tracking with location off kept working from train data (the user was not told: fixed by the "Location is off" card), and every lead-time minute 1 to 30 was selectable. Not yet seen: the GPS-pace estimate (it needs the user moving) and any British Summer Time date. Android unseen.
```

2. In Stage 4 "Not done:" sentence replace `the foreground field run against live RTT data on a phone (pending), alarm delivery` with `the GPS-pace estimate while moving, alarm delivery`.

3. Stage 6 gate. Old: `(a session is about 80 requests an hour against a 100 an hour limit)` New: `(a session polls once a minute, about 60 requests an hour, against a 100 an hour limit)`.

- [ ] **Step 3: `README.md`.** In the Status paragraph replace `but the\nforeground field run on a phone (` + "`docs/field-test.md`" + `) is pending, no alarm delivery was\nchecked by Stage 4, and the map is Stage 4b.` (it spans three lines in the file; match across the line breaks, keeping the file's line wrapping style) with:

```
and the
foreground field run on an iPhone against live RTT data (`docs/field-test.md`) passed on
2026-12-07 except the GPS-pace estimate, which needs the user moving. No alarm delivery was
checked by Stage 4, and the map is Stage 4b.
```

- [ ] **Step 4: `.ai/tech-stack.md`.** Old: `A tracking session is about 80 requests an hour.` New: `A tracking session polls once a minute, about 60 requests an hour.`

- [ ] **Step 5: Verify.**
  - `grep -n -E "45 s|about 80|80 requests|80 an hour|derivedDataPath build|pending" docs/field-test.md docs/spec.md README.md .ai/tech-stack.md`: the only allowed hits are the sentence in `docs/field-test.md` that says NOT to add `-derivedDataPath build`, and the unrelated Stage 3 "pending" about the Android device test in `docs/spec.md` and `README.md`. Report every hit.
  - `grep -n "pollInterval" ios/Sources/TrainAlarm/App/SessionModel.swift android/app/src/main/java/com/trainalarm/app/SessionModel.kt` shows 60 (iOS `static let pollInterval: TimeInterval = 60`; Android `POLL_INTERVAL_SECONDS`): report the Android value too.
  - `git diff --stat` shows exactly the four files. Grep the diff for each of the strings `456N`, `trainalarm.spike`, `@gmail` and `eyJ`: each must print 0 (`git diff | grep -c "<string>"`).

- [ ] **Step 6: Commit.**

```bash
git add docs/field-test.md docs/spec.md README.md .ai/tech-stack.md
git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"   # must print 0
git commit -m "Docs: Correct the field-test checklist and record the live run" -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```
