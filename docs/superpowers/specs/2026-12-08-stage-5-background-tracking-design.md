# Stage 5: background tracking and rate-limit hardening (spec)

Branch `feature/stage-5-background`, off `prototype/fast-track`. Both platforms.

## Goal

Tracking and alarm rescheduling keep working with the app in the background or the
phone locked, and resume if the app is killed. The poll loop also honours `Retry-After`
and slows down when the destination is far away, so one journey stays well inside RTT's
100 requests an hour.

**Ships when (acceptance):** on both platforms the new logic is unit-tested with the
existing fakes; both suites, lint and CI are green; `docs/device-test-stage5.md` gives
Xavier exact steps. **Device behaviour is not claimed**: iOS background execution and
relaunch, and everything Android, stay "built, unproven" until a phone runs the checklist.

## Grounded facts (research 2026-12-08, Apple and Android documentation)

Confirmed:
- iOS: a When-In-Use app gets background location with `UIBackgroundModes: location`
  (already in `project.yml`) plus a `CLBackgroundActivitySession` that is started in the
  foreground and held in a property (WWDC23 10180). The session shows the blue indicator.
- iOS: significant-change monitoring relaunches a terminated app and needs Always
  authorization; the app must restart location services at once on relaunch
  (`UIApplication.LaunchOptionsKey.location` marks a location launch).
- iOS: Always can be requested after When-In-Use (`requestAlwaysAuthorization`, one upgrade
  prompt, may be deferred by the system) (WWDC19 705).
- Android: a foreground service needs `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION`,
  `android:foregroundServiceType="location"` and, at start, FINE or COARSE location granted.
  `location` has no timeout (only `dataSync`/`mediaProcessing` do). A `location` service
  created from the background throws unless `ACCESS_BACKGROUND_LOCATION` is held.
- Android: `setAlarmClock` alarms fire normally in Doze and survive the Task Manager "Stop"
  button; the stop button kills the whole app (poll loop and GPS stop, no callback).
- Android 11+: background location is granted on a system settings page, not in a dialog.
- `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` needs no permission; the direct request
  intent needs `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` and Play restricts it. We use the settings one.

NOT confirmed (device-test items, never claimed as working):
1. iOS: that a Swift `Task.sleep` + `URLSession` loop keeps running while backgrounded
   with an active background session. Apple says Core Location does not keep an app alive
   "when it has nothing to deliver"; GPS fixes arrive about every second, so we expect it to run.
2. iOS: relaunch after a force-quit from the app switcher on iOS 26 (Apple sources conflict).
3. iOS: the exact `CLLocationManager` property combination (`allowsBackgroundLocationUpdates`,
   `pausesLocationUpdatesAutomatically = false`, `showsBackgroundLocationIndicator`). We set all three.
4. Android: whether a system `START_STICKY` restart may create the location service from the background.
5. Android: what a swipe from recents does on a given phone (OEM variation).
6. Android: whether the user can dismiss the service notification.
7. AlarmKit alarms surviving termination (verified on the iPhone 2026-11-12 for force-quit; keep).
8. iOS: creating `CLBackgroundActivitySession` from a background relaunch.
Every item gets one line with a pass/fail definition in `docs/device-test-stage5.md`. Android
screens and the new Settings rows have no screenshots (Android has never been seen); `CLBackgroundActivitySession`
compiles in the simulator but does nothing there, so CI green says nothing about it.

## Design

### Shared (identical on both platforms, matching layers)

**Persisted active journey** (`ActiveJourneyStore`, in `Tracking/` / `tracking/`): a small
record `{serviceId, boardingId, destinationId, leadMinutes, alarmAt, eta, savedAt}`, saved
when a journey starts and updated when the alarm time or ETA changes, cleared on "I'm off",
arrival, or expiry. iOS stores JSON in `UserDefaults`; Android in `SharedPreferences`; both
behind a protocol/interface with an in-memory fake for tests. No token or location is stored.

**Resume** (`SessionModel.resumeIfNeeded()`): only when the phase is `selecting` and a record
exists. Rules, in order:
1. Record older than `eta + 1 hour` (or, with no eta, `alarmAt + 1 hour`): clear it, stay home.
2. `alarmAt <= now`: the alarm has already rung or fired; clear the record, stay home. (This
   prevents a re-ring after a kill: the alarm was delivered by the OS.)
3. Otherwise fetch `serviceDetails(serviceId, now)` to get a fresh snapshot, look up the two
   stations in `StationDirectory`, rebuild the plan with `leadMinutes`, start location if
   permitted (no prompts), set phase `tracking`, start the tracker **seeded with the saved
   alarm time**: `JourneyMonitor.start(snapshot:now:resumedFire:)` sets
   `state.scheduledFire = record.alarmAt`, so an unchanged ETA makes no scheduler call (the
   armed OS alarm is left alone, avoiding an AlarmKit schedule from a background launch) and a
   moved ETA reschedules by the normal 60 s rule.
4. If the fetch or lookup fails: keep the record, stay home, show nothing (a later launch retries).
   A 429 or network failure must not delete the record.

**Retry-After and cadence** (`provider/`, `tracking/`):
- A 429 from RTT becomes `ProviderError.rateLimited(retryAfter: TimeInterval?)` (new case; the
  seconds form of `Retry-After`, absent or unparseable gives nil; HTTP-date is ignored). Other
  statuses stay `http(code)`. The tracker maps it to `FailureKind.http(429)` so events and UI are unchanged.
- Pure `PollCadence`: base interval is the configured poll interval (60 s). Time until the
  alarm fire time: more than 60 min gives 180 s; 20 to 60 min gives 90 s; under 20 min the base.
  After a rate-limited poll the wait is `max(retryAfter ?? 0, backoff)`, where backoff starts at
  the cadence interval, doubles on each consecutive 429, and caps at 600 s; any success resets it.
  A tick never polls earlier than that wait.
- Worst case one hour at the base interval is about 60 requests; the cadence only lowers it.
- Board loading catches `rateLimited` the same way as `http(429)` today.
- The driver samples one fix per tick and the monitor filters fixes by `maxFixAge`, so
  the monitor's fix window must cover the slowest cadence: new `TrackerConfig.monitorMaxFixAge = 540 s`
  (3 x 180 s), used only by `JourneyMonitor`. `maxFixAge` is unchanged (the Nearest lookup and the field log read it).
  Test: two fixes 180 s apart both survive in the monitor.
- `TrackerConfig.pollInterval` stays the base. `PollCadence.interval(base:, fireAt:, now:)`
  gives each tick's wait from `state.scheduledFire` (nil or in the past gives the base). The
  driver (`JourneyTracker`), not the monitor, owns `Retry-After` and the consecutive-429 counter;
  it treats `.http(429)` and `.rateLimited` the same. `retryAfter` is capped at 900 s.
- The 429 from the token exchange (`AccessTokenSource`, both platforms) is parsed the same
  way and mapped to `rateLimited`. Exhaustive switches to update: iOS `JourneyTracker`
  `failureKind`, `FieldLogFormat.providerError`, `AccessTokenSource`; Android `JourneyTracker`
  `failureKind`, `AccessTokenSource.failureKind`, `FieldLogFormat`, `SessionModel.describe`; the board catches `.http(429)` in both `SessionModel`s.
  A 401 retry counts as two requests. Budget: about 60 tracking requests plus 10 to 20 other
  calls an hour, under 100.

**UI copy:** remove "Keep the app open for live updates." Until the device checklist passes the
copy must not over-claim. With location allowed: "Your alarm is set either way. Live updates
should continue if you leave the app." With location off: "Location is off, so live updates pause
when you leave the app. Your alarm is still set." Both from the existing `locationOff` field; no
new state. Copy is revisited after the device test.

**New settings-only permission kind** `backgroundLocation` (Always on iOS;
`ACCESS_BACKGROUND_LOCATION` on Android). It is in NEITHER `requiredKinds` NOR `optionalKinds`
(`start()` requests every optional kind, so it must not be there). The gateway gets a third
property `settingsOnlyKinds`; `settingsPermissionKinds = required + optional + settingsOnly`.
It is requested only from a new Settings row "Keep tracking when the app is closed". Every
exhaustive switch on `PermissionKind` is updated (iOS `SystemPermissions`, `SettingsView`,
`DemoPermissions`, fakes; Android `AndroidPermissionPlatform`, Settings screen, fakes). Test:
`start()` never calls `request(.backgroundLocation)`.

**Resume safety.** A `resumeGeneration` (same pattern as `boardGeneration`) is bumped by
`start()`, `returnHome()` and `resumeIfNeeded()`; after the awaited fetch the result is dropped
if the generation moved or the phase is no longer `selecting`. A second call while one is in
flight does nothing (`isResuming`); picking stations, `choose` and `start` are ignored while
resuming. iOS calls it from a `Task` in the root view (`AppEnvironment.make()` is synchronous),
never in demo mode; Android from `MainActivity.onCreate` and the service restart, the second
being a no-op. Tests: resume racing `start()`, double resume gives one tracker, `returnHome`
during resume, resume with a null-delegate prompter makes no prompt.

**Record lifecycle.** Written in the `alarmScheduled` callback (only after the scheduler
accepts), carrying the accepted `fireAt`, and at `start()` (overwrite). Cleared when the phase
becomes `ended`, on `imOff` (even if `tracker.stop()` throws), and by resume rules 1 to 2.
`savedAt` is dropped. Stored as one JSON string (the Android `KeyValues` has string and int
only). Corrupt data reads as no record. All stored values are epoch instants, so time zones and
a midnight-crossing journey are safe (the service id embeds its date). Accepted limit: after the
alarm has rung, a kill and relaunch does not resume tracking.

**Resume failure cases (all keep the record and stay home):** fetch failure, 429, stations
missing from the directory. If the train no longer calls at the destination the tracker emits
`destinationLost` as usual. Whenever resume finds no usable record, it calls
`LocationControl.stop()` so no stale background registration lingers (see iOS).

### iOS

- `LocationControl` gets `startJourneyTracking()` (the new behaviour) next to the existing
  `start()`/`stop()`, which stay the plain foreground GPS used by the "Nearest" lookup (no blue
  indicator for a one-off lookup). `startJourneyTracking()` sets `allowsBackgroundLocationUpdates
  = true`, `pausesLocationUpdatesAutomatically = false`, `showsBackgroundLocationIndicator = true`,
  creates and holds a `CLBackgroundActivitySession`, and, if Always is granted, starts significant-change
  monitoring. `stop()` stops the updates, invalidates the session and stops significant-change
  monitoring (idempotent). `CoreLocationSource` takes a small `LocationManaging` seam so the
  configuration is unit-tested. `SessionModel.start()` and resume call `startJourneyTracking()`.
  Creating the session on a background (significant-change) relaunch is unconfirmed (item 8).
- `SystemPermissions`: `.backgroundLocation`: `authorizedAlways` is granted; `authorizedWhenInUse`
  is `notDetermined` until a persisted `askedAlways` flag is set, then `denied` (iOS shows the
  upgrade prompt only once). `request` returns the current status at once unless When-In-Use is
  granted and `askedAlways` is false; otherwise it sets the flag, calls `requestAlwaysAuthorization()`
  and awaits the next authorization change on its own continuation, with a 15 s timeout that
  returns the current status.
- App launch: a `.task` on `RootView` calls `session.resumeIfNeeded()` (real mode only). Whether a
  scene-less significant-change relaunch reaches it is unconfirmed (device-test item).
- Persisted-record updates come from `SessionModel` (alarm scheduled, eta changed).

### Android

- `BackgroundHost.start` is called only when location is granted (a `location` foreground service
  without it throws on Android 14+); otherwise no service runs and the footer says updates pause.
  `startForegroundService` and `startForeground` are wrapped in try/catch (as `AlarmService` does);
  on failure log and `stopSelf()`. The service gets the environment through `AppEnvironment.get(...)`
  (real mode only, never demo). If resume then clears the record, the service calls `stopSelf()`.
  The "I'm off" action runs `SessionModel.imOff()` in the environment scope. The battery row
  guards the intent with `resolveActivity`. `ACCESS_BACKGROUND_LOCATION` is NOT needed for a service started
  from the foreground; it only matters for the unconfirmed background restart, so the Settings row
  is worded as best-effort (and is a Play restricted permission, flagged for Stage 7).
- A manifest test parses `AndroidManifest.xml` for the `<service>` with `foregroundServiceType="location"`,
  `exported="false"` and the two permissions.
- `TrackingService` (`tracking/`): foreground service, `foregroundServiceType="location"`,
  notification channel "Journey tracking", ongoing notification "TrainAlarm is tracking your
  journey to <station>, alarm at <time>" with an "I'm off" action and a tap action that opens
  the app. `START_STICKY`, `stopWithTask` false. Started by `SessionModel` (through a
  `BackgroundHost` interface with `start(text)`, `update(text)`, `stop()`; a no-op fake in tests)
  while an activity is visible. On a null-intent restart it calls
  `AppEnvironment.resumeIfNeeded()`, catching and logging any exception (item 4 above); if
  that fails, the notification-less state is harmless: the exact alarm still fires, and opening
  the app resumes (`MainActivity.onCreate` calls `resumeIfNeeded()` too).
- Manifest: the existing `FOREGROUND_SERVICE_LOCATION` and `ACCESS_BACKGROUND_LOCATION` stay;
  add the `<service>` entry; update the stale comment.
- Settings rows: "Keep tracking when the app is closed" (background location, opens the
  system permission screen on API 30+ after a rationale), and "Battery" row showing
  `isIgnoringBatteryOptimizations` and opening `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`.
- `PlatformLocationSource` unchanged (the foreground service keeps its updates alive).
- Notification permission denied: the service still runs (it shows in the Task Manager).

## Decisions and rulings (autonomous push)

- Always is optional and only requested from Settings: it is the only route to relaunch on iOS and
  to background-started services on Android, but a refusal must not break the first-use flow.
- Resume never re-rings (rule 2) because a duplicate ring after the user already dismissed the
  OS alarm is worse than losing a late resume.
- Android restart is best-effort; the safety net is the exact alarm plus app reopen, as spec §5 says.
- No `BGTaskScheduler` or push wake-ups: out of scope for a prototype and unneeded with location.

## Tests (every item both platforms, same list)

- `FakeClock` gains `sleepDurations`; `FakeProvider` can throw `rateLimited`.
- `PollCadence`: far / mid / near boundaries (exactly 60 and 20 minutes), backoff doubling,
  cap, reset on success, `Retry-After` larger than backoff, nil `Retry-After`.
- `RttProvider`: 429 with `Retry-After: 30` throws `rateLimited(30)`; without header, `nil`;
  junk and HTTP-date, `nil`; 500 stays `http(500)`.
- `JourneyTracker`: after a 429 the next sleep equals the backoff; after success, the cadence;
  event `feedLost(.http(429))` unchanged.
- `ActiveJourneyStore`: round trip, clear, overwrite.
- `SessionModel`: resume happy path; expired record; alarm already passed; fetch failure keeps
  record; record cleared by imOff and arrival; record updated on eta change; resume ignored
  when not `selecting`; no permission prompts during resume.
- Permissions: the `backgroundLocation` kind is optional, never blocks Start, and is not
  requested at Start (fake gateway).
- UI model: footer text for location on and off.
- iOS: `CoreLocationSource` configuration is checked through a small `LocationManaging`
  seam (properties set, session created on start, invalidated on stop). Android: a fake
  `BackgroundHost` records start/update/stop calls from `SessionModel`; service intent
  wiring is compile-checked and lint-checked, not run.

## Out of scope

Map, already-running trains, proxy, store submission. Background push or `BGTaskScheduler`.
GPS-based "you have arrived" detection.
