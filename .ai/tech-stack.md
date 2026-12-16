# Tech stack

## iOS

| | |
|---|---|
| Language | Swift (`SWIFT_VERSION` 5.0 in `project.yml`) |
| UI | SwiftUI |
| Deployment target | iOS 26.0 (required by AlarmKit) |
| Project | XcodeGen (`ios/project.yml`); `.xcodeproj` is generated, not committed |
| Alarms | AlarmKit; `NSAlarmKitUsageDescription` in Info.plist, no entitlement key added |
| Location | Core Location, background `location` mode, `CLBackgroundActivitySession`, significant-change monitoring (Always); device behaviour unconfirmed |
| Map | MapLibre Native iOS 7.1.0 (Swift package `maplibre-gl-native-distribution`, `exactVersion` in `project.yml`); OpenFreeMap vector tiles; styles `Resources/Map/trainalarm-{dark,light}.json` |
| Networking/JSON | `URLSession` + `JSONSerialization` (no third-party HTTP/JSON deps) |
| Concurrency | `async`/`await` |
| UI state | `@Observable` `SessionModel`; settings in `UserDefaults` |
| Fonts | Anton and Doto (SIL OFL 1.1), bundled in `Sources/TrainAlarm/Resources/Fonts`; the Doto runtime name is `Doto-Black_Bold` |
| Secrets | Optional gitignored `ios/Config/Secrets.xcconfig`, applied to the Debug configuration only and read through Info.plist (`RTTAccessToken`); the value is the long-life RTT **refresh** token |

## Android

| | |
|---|---|
| Language | Kotlin 2.0.20, JVM target 17 |
| UI | Jetpack Compose (BOM 2024.09.02), Material 3 |
| SDK | minSdk 29, target/compileSdk 35 |
| Build | Gradle 8.9, AGP 8.6.0, Kotlin DSL (`.kts`) |
| Alarms | `setAlarmClock` + `SCHEDULE_EXACT_ALARM`, `mediaPlayback` foreground service, `USE_FULL_SCREEN_INTENT` |
| Map | MapLibre Native Android `org.maplibre.gl:android-sdk:12.3.1`; OpenFreeMap vector tiles; styles `assets/map/trainalarm-{dark,light}.json` |
| Networking/JSON | `org.json` (platform), no third-party HTTP client |
| Concurrency | Kotlin coroutines 1.9.0 |
| Background tracking | `TrackingService` foreground service (`foregroundServiceType="location"`, `START_STICKY`), `FOREGROUND_SERVICE_LOCATION`; device behaviour unconfirmed |
| UI state | Compose state in `SessionModel`; settings in `SharedPreferences` |
| Fonts | Anton and Doto (variable font at weight 700, SIL OFL 1.1) in `res/font` |
| Secrets | Optional `rtt.accessToken` in gitignored `local.properties`, as `BuildConfig.RTT_ACCESS_TOKEN` in the `debug` build type only (`release` is empty); the value is the long-life RTT **refresh** token |

## Map

- Source styles are `data/map/trainalarm-{dark,light}.json`. `python3 -I tools/map/sync_styles.py` copies them into the two app bundles and
  `--check` fails if a copy is stale; tests: `python3 -I -m unittest discover -s tools/map -p "test_*.py"`.
- Tiles and fonts come from `tiles.openfreemap.org` (no key). Credit: OpenStreetMap contributors, OpenMapTiles, OpenFreeMap (Settings and the map's own attribution control).
- Android is pinned to MapLibre 12.3.1 because 13.8.0 needs Kotlin 2.2 and the project compiles with Kotlin 2.0.20; do not bump Kotlin or
  Compose for the map. Size cost: see "Size and versions" in `docs/release-prep.md`.

## Tooling

- Python 3, standard library only, for `tools/stations/` (build-time only, not bundled in the apps) and `tools/proxy/` (the RTT token proxy,
  run on a server, not bundled in the apps; CI: `.github/workflows/proxy.yml`).

## External services

- **RTT token proxy** (`tools/proxy`, reference implementation, not deployed): holds the refresh token, forwards only `GET /gb-nr/location` and `/gb-nr/service`.
- **Realtime Trains API** (bearer token). Schema: `downloads/RTT.GH.API-spec`.
  The legacy `api.rtt.io` shuts down 30 Sep 2026; don't use it.
- **RTT token handling.** The token is build-time config for the developer's own devices only, and only debug builds read it. RTT's
  terms forbid shipping it inside a distributed app, so a backend proxy is needed before any beta. A reference proxy exists
  (`tools/proxy`, not deployed). Release builds read only the proxy base URL (iOS `RTT_PROXY_BASE_URL` in the gitignored
  `Proxy.xcconfig`, Info.plist key `RTTProxyBaseURL`; Android Gradle property `rtt.proxyBaseUrl`) and never a token. Debug builds can also
  take a proxy URL from the same setting or override it (iOS `-trainalarm-proxy-url`, Android intent extra `trainalarm_proxy_url`); `http` is
  accepted only for loopback hosts in debug. See `docs/release-prep.md`.
  Demo mode (debug builds) needs no token. Demo code is not in release builds.
- **RTT token exchange.** The configured token is a refresh token. `GET /api/get_access_token` returns an access token valid
  for about 20 minutes; the provider asks an `AccessTokenSource` for it and, on a 401, invalidates it and retries once.
- **RTT rate limits:** 10 a minute, 100 an hour, 1,000 a day, 10,000 a week (`X-RateLimit-*` headers, `Retry-After` on a 429).
  A tracking session polls every 60 s near the alarm, every 90 s from 60 to 20 minutes before it and every 180 s when more than 60 minutes remain (`PollCadence`), at most about 60 requests an hour. After a 429 it waits at least `Retry-After`, then a backoff that doubles up to 600 s. Unit-tested; a real 429 is unobserved.
- CI: GitHub Actions (`macos-15` for iOS, `ubuntu-latest` + JDK 17 for Android).

## Error handling

- Provider methods are `async throws` (iOS) / `suspend` (Android).
- Both platforms: a typed `ProviderError` — `network`, `http(code)`,
  `malformed(reason)`, `notImplemented`. Mappers throw `malformed` on a
  missing required field or an empty `locations` array; they don't return
  partial data. Cancellation is never wrapped (`CancellationError` /
  `CancellationException` propagate). HTTP 204 from the departure board is an
  empty list, not an error.
- Android requests have 10s connect and read timeouts; `HttpTransport` is
  injectable so the provider can be tested without a network.
- Live-change handling (cancellations, dropped stops, delays) is modelled as
  data, not as errors (spec §4).

## Logging

`os.Logger` (iOS, category `alarm`) and `android.util.Log` (Android alarm code).
The Android tracker reports a failed alarm cancel through an injectable
`onAlarmError` callback, which the Stage 4 composition root wires to `Log.e`.
A failed alarm schedule is not logged: it surfaces as the "alarm not set" state
in the app (`TrackingDisplay.alarmNotSet`).

Debug builds also keep a `FieldLog` for the field test (`docs/field-test.md`): append-through, newest 500 lines,
redacted, and it records no token, query string or position. Release builds never create one.

## TBD

- Deploying the RTT proxy (hosting, TLS, per-user quota or attestation), before any beta.
- Swift 6 language mode.
- Monetisation / analytics SDKs (none planned).
