# Field test: live data and location (iOS, foreground)

Spec: `docs/spec.md` §8 Stage 4 (live check). Android is compiled and unit-tested only and is not part of this test.

## Before you go
- `ios/Config/Secrets.xcconfig` holds your RTT **refresh** token (`RTT_ACCESS_TOKEN = …`). Never commit it.
- Rate limits are 10/min, 100/hour, 1,000/day. One tracking session is about 80 requests an hour: run one session at a time and do not also browse the RTT API portal.
- Phone: unlocked, plugged in, Developer Mode on, the free-account profile trusted (it expires after 7 days).
- Build and install a **debug** build on the phone: `cd ios && xcodegen generate`, then
  `xcodebuild -scheme TrainAlarm -configuration Debug -destination "id=<xctrace UDID>" -allowProvisioningUpdates -derivedDataPath build DEVELOPMENT_TEAM=<your team id> PRODUCT_BUNDLE_IDENTIFIER=<your free-account bundle id> build`
  and install with `xcrun devicectl device install app --device <devicectl id> build/Build/Products/Debug-iphoneos/TrainAlarm.app` (from `ios/`, so the full path is `ios/build/Build/Products/Debug-iphoneos/TrainAlarm.app`).
  Those two ids stay on the command line only.

## Run A: the normal journey (pass criteria 1, 3, 4, 6)
1. Open the app. Pick a real origin and destination and a real train departing in the next hour.
2. At Confirm, set a lead time and start tracking. Keep the app open and in the foreground.
3. Watch at least 10 polls (about 8 minutes). Compare the ETA with the RTT website or the station board.
4. Open Settings, then Developer alarm harness, and tap Share field log; send it to yourself.

## Run B: forced 401 recovery (pass criterion 2)
Launch with the argument `-trainalarm-expire-access-token` (Xcode scheme > Arguments, or `xcrun devicectl device process launch --device <id> <bundle id> -trainalarm-expire-access-token`). Start tracking as in Run A. The log must show one `http path=/gb-nr/... status=401`, one `token exchange ok`, and then normal polls.

## Run C: no data (pass criterion 5, GPS)
During a tracking session turn on airplane mode for at least 3 polls (about 2 minutes), then turn it off. The log should show `event feedLost`, then (with 2 or more good fixes) `event etaEstimated ... source=gpsPace`, then `event feedRecovered`.

## Run D: location denied
If you already allowed location, denying it again needs a fresh install: use Settings > General > Transfer or Reset > Reset Location & Privacy, or delete and reinstall the app. Then deny location at the Confirm step. The confirm sheet must warn "Location is off. Live tracking will rely on train data only." and tracking must still work. (Changing the permission during a session is not picked up until the next session: that is a known gap, not a failure of this test.)

## Run E: lead-time ruler
Settings > Alert time: drag the ruler across 1 to 30 and check each minute is selectable.

## What to look for in the log
| Line | Healthy | Wrong |
|---|---|---|
| `http path=… status=` | 200 or 204, `rl-hour` falling by about 1 per request | any 400, repeated 401, any 429 |
| `poll ok …` / `poll failed …` | `ok` every 45 s, with `dest= eta= sched= delay=` once a board named the destination | a run of `failed` |
| `event etaChanged` | new ETA and `fireAt` = ETA minus your lead time | `fireAt` not matching |
| `alarm schedule fireAt=` | matches the latest `fireAt` | `schedule-failed` |
| `fix accuracy=… usable=` | `usable=true` with GPS on | always `none` with GPS on |
| `tz-suspect` | never | present: stop and report (the timezone rule may be wrong) |

The log keeps the newest 500 lines (about two hours of tracking). `fix` lines also appear when the app reads your position to find the nearest station, not only during tracking. A `fix accuracy=invalid ... usable=false` line means Core Location reported no valid fix.

## Pass criteria
1. Real origin, destination and train give an ETA, delay and route strip from live data.
2. One live 401 recovery (Run B), then 10 clean polls with no 400 and no further 401.
3. The `rl-hour` drop equals the number of `http` lines, and projected hourly use is under 100.
4. The ETA is within 2 minutes of another source, and the log shows it came from live data (`poll ok … eta=` and `etaChanged`, not `etaEstimated`).
5. Location denied: warning shown and tracking works. Airplane mode: `gpsPace` estimate logged and compared with the next live ETA.
6. The alarm fire time equals the logged ETA minus the lead time (delivery itself was proven in Stage 3).
7. The ruler works (Run E).

This test proves the GMT case only: a live board and service capture on a British Summer Time date is a release gate (`docs/spec.md` Stage 6).
