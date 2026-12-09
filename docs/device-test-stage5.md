# Device test: Stage 5 background tracking (iPhone, then Android)

Spec: `docs/superpowers/specs/2026-12-08-stage-5-background-tracking-design.md` and `docs/spec.md` §8 Stage 5.

**No check in this document has been run.** Stage 5 is built and unit-tested on both platforms, device-pending, NOT DONE.
Nothing below is a result: every "expected" line is a prediction from Apple and Android documentation, listed as unconfirmed.
A simulator or emulator result is not a pass for any of these.

## What the app logs, and what it does not

The field log (debug builds) records `http`, `poll ok` / `poll failed`, `event ...`, `alarm schedule` / `alarm cancel`, `fix ...` and
`token exchange ...` lines, each with a timestamp. It has **no** line for "resumed after kill", "significant-change relaunch", "background
session created" or "service restarted". So for the relaunch checks the evidence is: the screen you see on opening the app, the gaps and
restarts of `poll` lines, and the OS (blue indicator, notification, whether the alarm rings). Write down what you see as you go.

## Which check covers which unconfirmed item

| Spec item | Check |
|---|---|
| 1 iOS loop keeps running in the background | I1 |
| 2 iOS relaunch after force-quit | I5 |
| 3 iOS CLLocationManager property combination | I1, I2 |
| 4 Android START_STICKY restart from the background | A6 |
| 5 Android swipe from recents | A5 |
| 6 Android notification dismissable | A7 |
| 7 AlarmKit survives termination | I9 (verified 2026-11-12), I4 |
| 8 iOS CLBackgroundActivitySession from a background relaunch | I5 (indicator and polling after a relaunch), I4 |

## Before you go (iPhone)

Same as `docs/field-test.md` ("Before you go"): `ios/Config/Secrets.xcconfig` holds your RTT refresh token (never commit it, never send it);
phone plugged in, Developer Mode on, free-account profile trusted. Build and install a debug build the same way:

- `cd ios && xcodegen generate`, then
  `xcodebuild -scheme TrainAlarm -configuration Debug -destination "id=<xctrace UDID>" -allowProvisioningUpdates DEVELOPMENT_TEAM=<your team id> PRODUCT_BUNDLE_IDENTIFIER=<your free-account bundle id> build`
- install: `xcrun devicectl device install app --device <devicectl id> "$(ls -d ~/Library/Developer/Xcode/DerivedData/TrainAlarm-*/Build/Products/Debug-iphoneos/TrainAlarm.app)"` (newest folder if several).
- Do not add `-derivedDataPath build` (the iCloud-synced Desktop breaks code signing). Use the `xctrace` id for `xcodebuild` and the `devicectl` id for install and launch; the ids stay on the command line only.
- Pull the field log: `xcrun devicectl device copy from --device <devicectl id> --domain-type appDataContainer --domain-identifier <your free-account bundle id> --source Documents/field-log.txt --destination ./field-log.txt`
  (or Settings > Developer alarm harness > Share field log).
- Run one session at a time: the budget is 100 RTT requests an hour. Do not also browse the RTT portal.
- Use **Settings > Test alarm in 10 seconds** or the debug demo only where a check says "demo". Everything else uses live RTT and a real train
  (one departing in the next hour with a stop at least 40 minutes away, so the slower cadence shows). Charge the phone, keep Low Power Mode off.
- Mark the clock times you do things (lock, unlock, kill). You will compare them with the log timestamps.

## iPhone checks

### I1. Polling continues with the phone locked (spec item 1; also item 3)
Steps: start tracking a real train with a lead of 5 minutes. Confirm the blue location indicator/pill shows (see I2). Press the side button to
lock the phone. Leave it locked for at least 10 minutes (longer is better), then unlock and open the app. Pull the field log.
Capture: the log lines from lock to unlock; a screenshot of the tracking screen after unlock.
PASS: `poll ok` lines keep arriving through the whole locked period at the expected cadence (see I7), no gap longer than twice that cadence,
and no `poll failed kind=network` caused by suspension. FAIL: polls stop shortly after locking and resume only on unlock (the app was
suspended: a `Task.sleep` and `URLSession` loop is not kept alive by the background session alone). Send back: the log and the lock/unlock times.

### I2. Blue background-location indicator (items 3 and 8)
Steps: start tracking, then press Home (or swipe up to the Home Screen) with the app still running.
Capture: a screenshot of the status bar showing the blue pill or blue clock area, and the same on the locked screen if shown.
PASS: the blue indicator appears after leaving the app and goes away after "I'm off". FAIL: no indicator while tracking in the background.
Note that the indicator does not by itself prove polling continues (that is I1).

### I3. Always upgrade prompt from Settings (spec: iOS `requestAlwaysAuthorization`)
Steps: with location set to "While Using", open Settings in the app and tap the row "Keep tracking when the app is closed".
Capture: a screenshot of the iOS prompt (or of the row if no prompt shows) and of the row afterwards; then the iOS Settings > TrainAlarm > Location value.
PASS: the system "Change to Always Allow" style prompt appears once, choosing Always Allow turns the row to granted, and iOS Settings shows Always.
Also tap the row a second time after answering: it must not crash or hang (the system shows the prompt only once; the row should just show the current state).
FAIL: no prompt, a hang for more than 15 seconds, or the row not updating after you answer. The system may defer the prompt: if so, say so and
retry after using the app in the background for a while. Also confirm starting a journey never shows this prompt by itself.

### I4. Swipe-up kill, then relaunch (resume; items 1, 2 and 8)
Steps: with Always granted (I3) and a journey tracking whose alarm is at least 20 minutes away, note the alarm time shown. Swipe the app away from the
app switcher. Wait 3 minutes. Open the app from the Home Screen.
Capture: a screenshot of the first screen after opening; the field log from before the kill to 5 minutes after; the time the alarm rang or did not.
PASS: the app opens already on the tracking screen for the same train and alarm time (resume), `poll ok` lines restart within a minute, and the
single OS alarm rings once at the logged time (no second ring after you dismiss it). FAIL: it opens on the home screen with a journey still
pending (resume not working), or the alarm rings twice, or never rings. Send back all of that plus whether a "background session created" is
visible (blue indicator) after the relaunch.
Repeat once with Always **not** granted (When-In-Use only) and note any difference.

### I5. Force-quit relaunch via significant change (spec item 2) - expected unproven
Steps: with Always granted and a journey tracking, force-quit the app, put the phone in a pocket and move: significant change needs a real change of
cell tower or about 500 m, so take a walk or a ride. Do not open the app. After at least 10 minutes check, without opening the app, whether the
blue indicator returns and whether the log is still growing (pull it; pulling with `devicectl` does not launch the app).
Capture: the log, a note of where and when you moved, whether the indicator reappeared. Also record: if the app was relaunched without opening it, was the blue location indicator still on after the alarm time? (Significant-change monitoring stays registered until resume runs.)
PASS: the log shows `poll ok` lines after the force-quit with no user launch. FAIL: no new lines until you open the app. **A FAIL is an expected,
acceptable outcome**: Apple's sources conflict about relaunch after a force-quit, and the spec records it as unproven. Record what happens either way;
the app copy stays cautious.

### I6. Alarm rings at the logged time after a long background (Stage 5 and Stage 3 together)
Steps: during I1 keep going until the alarm time. Keep the phone locked and silent.
Capture: the log's last `alarm schedule fireAt=...` line, and the clock time the alarm rang (a photo or a note).
PASS: the alarm rings within a few seconds of the last logged `fireAt`, and a single dismissal stops it. FAIL: late, missing or doubled.

### I7. Slower cadence far from the destination (unit-tested only)
Steps: in the I1 journey, read the log for the first stretch of the journey.
PASS: while more than 60 minutes remain before the alarm time the gaps between `poll ok` lines are about 180 s, from 60 down to 20 minutes about 90 s,
and under 20 minutes about 60 s; the `rl-hour` value falls accordingly (about 20 requests an hour when far, 40 when mid, 60 near).
FAIL: constant 60 s gaps far away, or gaps longer than these. Send back: five consecutive timestamps from each band.

### I8. A 429, if one happens (cannot be provoked on demand)
Do not try to cause one. If any `http path=... status=429` line appears in a log you pull, send it. Look for: `retry-after=<n>` on that line; the next
`poll`/`http` line at least `n` seconds later (or at least the backoff, which starts at the cadence interval, doubles on each consecutive 429
and caps at 600 s); the app showing the "No live data" card while the alarm stays set; and polling returning to normal after the first success.
PASS: the next request comes no earlier than `Retry-After`, gaps grow on repeats, and one success resets them. FAIL: a retry sooner than `Retry-After`,
a tight loop of 429s, or the alarm cancelled. If no 429 occurs, this check stays "not exercised".

### I9. Stage 3 note (spec item 7)
Alarm survival after termination was verified on this iPhone on 2026-11-12 (force-quit). Do not re-run unless I4 shows the alarm missing.

## Android (run the day an Android phone exists)

Needs a physical Android 14+ phone (not an emulator), USB debugging on, `adb devices` showing it. Nothing here has been run, and the Android
screens have never been seen on any device. Build and install a debug build (the token goes in `android/local.properties`, never printed):
`cd android && ./gradlew assembleDebug` then `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Pull the log:
`adb exec-out run-as com.trainalarm.app cat files/field-log.txt > field-log.txt`. Watch live: `adb logcat -s TrackingService:V AlarmService:V`.

### A0. Stage 3 alarm checklist (no Android alarm checklist existed in the repo, so it is written here)
Spec §5 and §8 Stage 3: success is an alarm that fires locked and silent at a scheduled time.
1. Grant nothing at first. Open Settings > Test alarm in 10 seconds with "Alarms & reminders" (exact alarm) permission off. PASS: the app says the alarm could not be set and offers the system exact-alarm screen; no alarm is scheduled. FAIL: it claims success or crashes.
2. Grant the exact-alarm permission (system screen), return, tap Test alarm in 10 seconds, lock the phone, set it to silent/Do Not Disturb. PASS: within seconds of the ten seconds it rings with the screen on and sound, with a full-screen alarm and a stop button. FAIL: no ring, a silent ring, or a ring only after unlocking.
3. Deny notifications (system Settings > Apps > TrainAlarm > Notifications off) and repeat. PASS: the alarm still rings (sound) even if the notification is hidden, or the app shows the documented "alarm not set" state if it cannot. Record which.
4. Deny the full-screen-intent permission where the phone allows it (Android 14+ special access) and repeat with the phone locked. PASS: a heads-up notification with sound appears instead (spec §5 fallback). Record what you see.
5. Schedule a test alarm, then swipe the app from recents. PASS: it still rings. Then repeat and use Task Manager "Stop" if available: record the result (spec expects the exact alarm to survive Stop).
6. Cancel check: schedule, then cancel (or "I'm off"); PASS: nothing rings.
Capture: screenshots at each step and the time rung versus scheduled. Send back PASS/FAIL per number.

### A1. Foreground service notification and "I'm off"
Steps: grant location (While using), start a journey. Pull down the shade.
PASS: an ongoing notification "TrainAlarm is tracking your journey to <station>, alarm at <time>" appears in the channel "Journey tracking", with an "I'm off" action; tapping the body opens the app on the tracking screen. Tapping "I'm off" ends the journey, removes the notification, and `alarm cancel` is in the log; no alarm rings afterwards. FAIL: no notification, wrong text, or an alarm still rings after I'm off. With notification permission denied the service should still run (visible in Task Manager).

### A2. Background location Settings row (spec item 4 context)
Steps: Settings > "Keep tracking when the app is closed".
PASS: the row text explains it; Fix opens the system permission screen (API 30+ opens the settings page); after the first tap the row may read Off until the app resumes; a second tap opens App info; choosing "Allow all the time" turns the row to granted. FAIL: no screen, a crash, or the row not updating on return. Note: starting a journey must never request this by itself.

### A3. Battery row
PASS: the row shows Restricted/Unrestricted correctly against system Settings > Apps > TrainAlarm > Battery, and tapping opens the system battery-optimisation list without a crash (the app only guards the intent; a phone with no handler must not crash). FAIL: wrong state or crash.

### A4. Screen-off tracking (item 4 is separate)
Steps: start a real journey, turn the screen off for 10+ minutes in your pocket. Pull the log.
PASS: `poll ok` lines continue at the cadence of I7 with the screen off, and the alarm rings at the logged time. FAIL: polling stops after the screen turns off or Doze starts. Repeat once with battery optimisation restricted versus unrestricted and say which differed.

### A5. Task Manager "Stop" and swipe from recents (item 5)
Steps: (a) tracking running, swipe the app from recents; (b) restart a journey, open the system Task Manager / "Active apps" and Stop it.
PASS (a): the notification stays and polls continue (the service is `stopWithTask=false`). Record the phone model and Android version either way: OEMs differ. PASS (b): polling stops (expected, the Stop button kills the app) but the scheduled alarm still rings at the logged time. FAIL: the alarm does not ring after Stop.

### A6. START_STICKY restart from the background (item 4)
Steps: with a journey tracking and the app in the background, kill the process without Stop: `adb shell am kill com.trainalarm.app` (only works for a backgrounded app). Wait 2 minutes. Pull the log and `adb logcat -d -s TrackingService`.
PASS: the service comes back, the notification returns and `poll ok` lines restart. FAIL: no restart, or logcat shows `ForegroundServiceStartNotAllowedException` (or similar); the app logs that failure and `stopSelf()`s rather than crashing. A FAIL is acceptable and informative: the safety net is the exact alarm plus reopening the app (which resumes). Record with and without "Allow all the time" location.

### A7. Notification dismissability (item 6)
Steps: swipe the tracking notification away.
PASS or FAIL are both recorded: say whether it could be dismissed on this Android version and whether polling continued after dismissal.

## What to send back
For each numbered check: PASS, FAIL or "not exercised", the relevant log lines (timestamps and status codes only; the log holds no token, query string or position), your screenshots, the phone model and OS version, and your lock/kill/unlock times. Never send `Secrets.xcconfig`, `local.properties` or a token.
