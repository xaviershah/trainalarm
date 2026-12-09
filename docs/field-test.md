# Field test: live data and location (iOS, foreground)

Spec: `docs/spec.md` §8 Stage 4 (live check). Android is compiled and unit-tested only and is not part of this test.

## Before you go
- `ios/Config/Secrets.xcconfig` holds your RTT **refresh** token (`RTT_ACCESS_TOKEN = …`). Never commit it.
- Rate limits are 10/min, 100/hour, 1,000/day. One tracking session polls once a minute, about 60 requests an hour, plus a few for browsing stations: run one session at a time and do not also browse the RTT API portal.
- Phone: unlocked, plugged in, Developer Mode on, the free-account profile trusted (it expires after 7 days).
- Build and install a **debug** build on the phone: `cd ios && xcodegen generate`, then
  `xcodebuild -scheme TrainAlarm -configuration Debug -destination "id=<xctrace UDID>" -allowProvisioningUpdates DEVELOPMENT_TEAM=<your team id> PRODUCT_BUNDLE_IDENTIFIER=<your free-account bundle id> build`
  and install the built app with `xcrun devicectl device install app --device <devicectl id> "$(ls -d ~/Library/Developer/Xcode/DerivedData/TrainAlarm-*/Build/Products/Debug-iphoneos/TrainAlarm.app)"` (if you have several `TrainAlarm-*` folders there, pass the newest one's path).
  Those two ids stay on the command line only.
- **Do not add `-derivedDataPath build`.** The repo lives in the iCloud-synced `~/Desktop`, which stamps files with extended attributes, and code signing then fails with "resource fork, Finder information, or similar detritus not allowed". The default DerivedData folder under `~/Library` is not synced.
- `xcrun xctrace list devices` may show the phone as Offline while `xcrun devicectl list devices` shows it as `available (paired)`. The build still works: use the `xctrace` id for `xcodebuild`, and the `devicectl` id for install and launch.

## Run A: the normal journey (pass criteria 1, 3, 4, 6)
1. Open the app. Pick a real origin and destination and a real train departing in the next hour.
2. At Confirm, set a lead time and start tracking. Keep the app open and in the foreground.
3. Watch at least 10 polls (the app polls once a minute, so about 10 minutes). Compare the ETA with the RTT website or the station board.
4. Open Settings, then Developer alarm harness, and tap Share field log; send it to yourself.
   Or pull the log straight off the phone: `xcrun devicectl device copy from --device <devicectl id> --domain-type appDataContainer --domain-identifier <your free-account bundle id> --source Documents/field-log.txt --destination ./field-log.txt`.

## Run B: forced 401 recovery (pass criterion 2)
Launch with the argument `-trainalarm-expire-access-token` (Xcode scheme > Arguments, or `xcrun devicectl device process launch --device <devicectl id> --terminate-existing <your free-account bundle id> -- -trainalarm-expire-access-token`; the `--` is required, otherwise `devicectl` reads the argument as one of its own options). The first data call (loading the departure board) goes out with an invalid token. Nothing should look different on screen. Start tracking as in Run A. The log must show, as its first lines, one `http path=/gb-nr/location status=401`, one `token exchange ok`, a `status=200` retry in the same second, and then normal polls. A 401 carries no rate-limit headers and uses none of your quota.

## Run C: no data (pass criterion 5, GPS)
Keep the app open on screen the whole time: leaving it pauses polling (background tracking is Stage 5). During a tracking session turn on airplane mode for at least 3 polls (about 3 minutes), then turn it off. The screen shows a "No live data" card and an "Estimated arrival" card. The log should show `event feedLost`, `event etaEstimated ...`, and then `event feedRecovered` on the first poll after airplane mode is off, with `rescheduled=false` (the alarm does not move). Standing still you will see `source=lastKnownTrajectory`. `source=gpsPace` appears only when you are moving towards the destination at about walking pace (1 m/s) or faster with 2 or more good fixes (a walk, a bus or a train): that part needs a test while moving.

## Run D: location denied
In the iOS Settings app open TrainAlarm > Location and choose **Never** (set it back to "While Using" afterwards). Start tracking any train. The tracking screen must show a "Location is off" card ("There is no GPS backup if live data drops. Turn it on in Settings."), tracking must still work from train data, and the log shows `fix none` on every poll. If the live feed also drops, the "No live data" card says "Using the timetable only." (Changing the permission during a session is not picked up until the next session: that is a known gap, not a failure of this test.)

## Run E: lead-time ruler
Settings > Alert time: drag the ruler across 1 to 30 and check each minute is selectable.

## What to look for in the log
| Line | Healthy | Wrong |
|---|---|---|
| `http path=… status=` | 200 or 204, `rl-hour` falling by about 1 per request | any 400, repeated 401, any 429 |
| `poll ok …` / `poll failed …` | `ok` about once a minute, with `dest= eta= sched= delay=` once a board named the destination | a run of `failed` |
| `event etaChanged` | new ETA and `fireAt` = ETA minus your lead time | `fireAt` not matching |
| `alarm schedule fireAt=` | matches the latest `fireAt` | `schedule-failed` |
| `fix accuracy=… usable=` | `usable=true` with GPS on | always `none` with GPS on |
| `tz-suspect` | never | present: stop and report (the timezone rule may be wrong) |

The log keeps the newest 500 lines (about two hours of tracking). `fix` lines also appear when the app reads your position to find the nearest station, not only during tracking. A `fix accuracy=invalid ... usable=false` line means Core Location reported no valid fix.

## Pass criteria
1. Real origin, destination and train give an ETA, delay and route timeline from live data.
2. One live 401 recovery (Run B), then 10 clean polls with no 400 and no further 401.
3. The `rl-hour` drop equals the number of `http` lines, and projected hourly use is under 100.
4. The ETA is within 2 minutes of another source, and the log shows it came from live data (`poll ok … eta=` and `etaChanged`, not `etaEstimated`).
5. Location denied: the "Location is off" card is shown while tracking and the log shows `fix none`. Airplane mode: `feedLost`, an estimate and `feedRecovered` are logged. The `gpsPace` estimate needs you moving (see Run C).
6. The alarm fire time equals the logged ETA minus the lead time (delivery itself was proven in Stage 3).
7. The ruler works (Run E).
8. Route timeline on a real ride: "Train is between A and B (estimated)" matches where the train really is; PASS stops (no stop) and cancelled calls look right (not counted as stops left); a long calling pattern collapses sensibly ("N stops passed" / "N more stops"); the destination row matches the hero ETA.

This test proves the GMT case only: a live board and service capture on a British Summer Time date is a release gate (`docs/spec.md` Stage 6).
