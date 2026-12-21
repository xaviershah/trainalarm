# Release preparation: RTT proxy and closed beta

Status: the reference proxy and both apps' proxy mode are built and unit-tested. Nothing is deployed, nothing has been uploaded to
TestFlight or Play, and no real RTT call has gone through the proxy. No Stage 6 gate is closed (`docs/spec.md` §8).

## 1. Run the proxy locally

Python 3, standard library only. Full detail: `tools/proxy/README.md`.

```bash
export RTT_REFRESH_TOKEN='<your refresh token>'   # required; never commit it or paste it anywhere
python3 tools/proxy/proxy.py                      # listens on 127.0.0.1:8787
```

Optional environment variables (defaults): `PORT` (8787), `BIND` (127.0.0.1; `0.0.0.0` and `::` need `ALLOW_PUBLIC_BIND=1`),
`UPSTREAM_BASE` (https://data.rtt.io), `RATE_PER_IP_PER_MIN` (10), `RATE_GLOBAL_PER_MIN` (10), `CACHE_SECONDS` (8, `0` disables),
`TRUST_FORWARDED_FOR` (off; set `1` only with exactly one trusted proxy in front). The proxy has no TLS: for anything but a local check,
put a TLS-terminating reverse proxy with connection limits in front of it.

### Smoke test without a real token

```bash
python3 -m unittest discover -s tools/proxy -p "test_*.py" -v
```

This runs 98 tests against a fake upstream server and a fake clock: no network, no token. It proves the proxy's own behaviour: path
allowlist, GET only, query allowlist, header handling, token caching and one retry on a 401, rate buckets, cache, size and time limits,
and that no token reaches a response or a log line. It does not prove anything about the real RTT service.

A real run (needs your token, on your machine only): start the proxy as above, then
`curl 'http://127.0.0.1:8787/gb-nr/location?code=gb-nr:KGX'`. That would be the first real call through the proxy. It has not been done.

## 2. Point a Release build at a proxy

The base URL is public config, not a secret. Release never reads an RTT token. With no URL set, a Release build says live data is not set up.

**iOS.** Copy `ios/Config/Proxy.xcconfig.example` to `ios/Config/Proxy.xcconfig` (gitignored) and set the URL. In an xcconfig `//` starts a
comment, so write the scheme with an empty `$()` between the slashes:

```
RTT_PROXY_BASE_URL = https:/$()/your-proxy.example.com
```

**Android.** Pass the Gradle property: `./gradlew assembleRelease -Prtt.proxyBaseUrl=https://your-proxy.example.com` (from `android/`).
`assembleRelease` gives an unsigned APK because no `signingConfigs` exist yet; that is expected.

Release accepts only `https`. Debug also accepts `http` for `localhost`, `127.0.0.1` and `[::1]` (Android debug also `10.0.2.2`).

### Debug override

- iOS (Debug builds only): launch argument `-trainalarm-proxy-url <url>`.
- Android (debug builds only): intent extra `trainalarm_proxy_url`, e.g. `adb shell am start -n <package>/<activity> --es trainalarm_proxy_url http://10.0.2.2:8787`.

Resolution in Debug: a valid override wins, else a token (direct to RTT), else a valid build-setting URL, else demo mode. Tested through
`RttEndpointTests.swift` and `RttEndpointTest.kt`.

## 3. Local-only Release verification

iOS (derived data outside the repo):

```bash
cd ios && xcodegen generate && xcodebuild -project TrainAlarm.xcodeproj -scheme TrainAlarm -configuration Release \
  -sdk iphonesimulator -derivedDataPath <temp dir outside the repo> CODE_SIGNING_ALLOWED=NO build
plutil -extract RTTAccessToken raw <derived>/Build/Products/Release-iphonesimulator/TrainAlarm.app/Info.plist   # empty or absent
plutil -extract RTTProxyBaseURL raw <derived>/Build/Products/Release-iphonesimulator/TrainAlarm.app/Info.plist  # your URL, or empty
```

Android:

```bash
cd android && ./gradlew assembleRelease -Prtt.proxyBaseUrl=https://proxy.test.example/v1
cat app/build/generated/source/buildConfig/release/com/trainalarm/app/BuildConfig.java   # RTT_ACCESS_TOKEN "" ; RTT_PROXY_BASE_URL set
```

The merged release manifest has no `networkSecurityConfig`; the debug one does (loopback hosts only). These checks are manual commands,
not automated tests.

## How the app picks its data source

Both apps decide once at launch, using `RttEndpoint.resolve(token, proxyBaseUrl, isDebug, debugProxyOverride)`, which returns `direct(token)`, `proxy(baseUrl)` or `unavailable` (iOS `RttEndpoint.swift`, Android `RttEndpoint.kt`; the rules are identical and unit-tested on both).

| isDebug | debug override | proxyBaseUrl (build config) | token | result |
|---|---|---|---|---|
| any | none | none | none | unavailable |
| debug | valid override | any | any | proxy(override) |
| debug | none/invalid | any | token | direct(token) |
| debug | none | valid | none | proxy(build url) |
| release | ignored | valid https | any (never read) | proxy(url) |
| release | ignored | none/invalid | any (never read) | unavailable |
| release | ignored | valid http (any host) | any | unavailable |
| debug | none | valid http loopback | none | proxy(url) |
| debug | invalid | http non-loopback | none | unavailable |

"Valid" means: parsed by the platform URL parser, host component non-empty, scheme https, or (debug only) http with host exactly `localhost`, `127.0.0.1`, `[::1]` or (Android debug only) `10.0.2.2`; no userinfo, no query or fragment; trailing slash stripped. The literal unexpanded placeholder (`$(RTT_PROXY_BASE_URL)`) and `https:` are invalid. `127.0.0.1.evil.com` and `http://localhost@evil.com` are rejected. A release build never reads a token, even if a value exists.

Debug override, so the proxy path can be exercised by hand: on iOS the launch argument `-trainalarm-proxy-url <url>`; on Android the debug-only `buildConfigField` `RTT_PROXY_BASE_URL` from `local.properties` or the Gradle property `rtt.proxyBaseUrl` (release reads the Gradle property only, never `local.properties`).

## 3b. The journey planner in Release builds

The planner (route search on the Plan tab) is a second, separate network dependency. Its base URL is public config, not a secret.

- A **Release build without a valid https `PLANNER_BASE_URL` ships the planner OFF**: the Plan tab behaves as before (live direct trains), and Settings shows no planner credit.
- A **Debug build with no `PLANNER_BASE_URL` queries the public Transitous server (`api.transitous.org`) on every user search.** Its terms: open-source and non-commercial projects only, best effort, about 720 plan requests a day shared across all users, and a `User-Agent` with the app name, version and a contact. The contact comes from `PLANNER_CONTACT`, which is blank until Xavier supplies one. So the public server is for development only and never for a shipped app.
- **iOS:** copy `ios/Config/Planner.xcconfig.example` to `ios/Config/Planner.xcconfig` (gitignored): `PLANNER_BASE_URL = https:/$()/your-motis.example.com/api/v6` (the `$()` stops xcconfig reading `//` as a comment; the base includes the API version) and `PLANNER_CONTACT`.
- **Android:** `./gradlew assembleRelease -Pplanner.baseUrl=https://your-motis.example.com/api/v6 -Pplanner.contact=<email or url>` (from `android/`).
- Release accepts only https; Debug also accepts loopback (Android debug also `10.0.2.2`). Resolution is tested by `PlannerEndpointTests` / `PlannerEndpointTest`; the Release and Debug entry points by `PlannerEntryReleaseTest` / `PlannerEntryDebugTest` on Android.
- **Release string check (manual, local, last run on the Release builds of the route-search branch, both 0):** iOS: build Release for the simulator as in section 3, then `strings <derived>/Build/Products/Release-iphonesimulator/TrainAlarm.app/TrainAlarm | grep -c "api.transitous.org"` and again for `DemoPlanner`. Android: unzip the release APK and grep both dex files for the same two strings.
- A self-hosted MOTIS has never been set up or probed; `tools/planner/probe.py` takes `PLANNER_BASE` so the same checks can be pointed at it. The public server's timetable ends 2027-05-14.

## 4. TestFlight and Play internal testing: checklist

Steps marked "Xavier:" only Xavier can do. None has been done.

Both stores
- Xavier: deploy the proxy behind TLS on a domain, and confirm the RTT commercial agreement and that RTT allows a proxy to use the refresh token for beta users.
- Xavier: decide per-user quota or app attestation (today all users share one token's 10/min and 100/h).
- **Capacity (estimate, not measured):** the app does one `/service` request per poll: 60 an hour at the 60 s base cadence, about 30 at 90 s, about 20 at 180 s (spec §4). RTT's 100 an hour per token therefore covers roughly 1 to 2 riders near their stop and perhaps 4 to 5 far from it; the 1,000 a day covers roughly 15 rider-hours. The proxy's 8 s cache helps only when riders share a train. The proxy enforces per-minute buckets only; the hourly and daily limits are RTT's own 429s, passed through so the apps back off. So a "closed beta" of more than a handful of people needs a higher limit from RTT (part of the commercial agreement) before it is worth starting.
- Xavier: run a Release build on a real device against the deployed proxy before uploading.
- Privacy answers (to be entered by Xavier): location while using the app and in the background (to track the journey and ring before the stop); no accounts; no analytics SDKs;
  what goes to RTT or the proxy: no device position is sent. The only query parameters the apps send are `code`, `timeFrom` and `filterTo` on /gb-nr/location and `uniqueIdentity` on /gb-nr/service (iOS RttProvider.swift, Android RttProvider.kt; the proxy's per-path allowlist in tools/proxy/proxy.py rejects anything else). Station codes, the time window and the train identity are sent, and they reveal the intended journey. The proxy host sees the client IP address. The proxy's own log records the path only, but a reverse proxy in front of it may log query strings.
  Xavier: disclose the journey data (stations, time window, train) in the store privacy answers.
- Xavier: pick tester groups and testers; write the store listing basics (name TrainAlarm, short description, screenshots, support contact, privacy policy URL).

iOS (TestFlight)
- Xavier: Apple Developer Program account, a development team, signing set up for bundle id `com.trainalarm.app` (`ios/project.yml` has no team set).
- Xavier: set the version and build number (`ios/project.yml` sets no version or build number, so they are Xcode defaults and placeholders).
- Xavier: archive with the Release configuration and `Proxy.xcconfig` pointing at the deployed proxy, upload, add to a TestFlight group.

Android (Play internal testing)
- Xavier: Google Play developer account, an upload key and `signingConfigs` (none exist), app created with application id `com.trainalarm.app`.
- Versions: `versionCode = 1` and `versionName = "0.1"` in `android/app/build.gradle.kts` are placeholders; raise `versionCode` for every upload.
- Xavier: complete the Play declarations (data safety form, exact alarm, full-screen intent, background location with a justification and video: see `docs/needs-xavier.md`), then build a signed bundle with `-Prtt.proxyBaseUrl`, upload to the internal track.

## Size and versions (map libraries)

- MapLibre Native: iOS 7.1.0, Android `android-sdk` 12.3.1. Android is pinned below the newest release because 13.8.0 needs Kotlin 2.2 and
  the project compiles with Kotlin 2.0.20; do not bump Kotlin or Compose for this.
- Size cost, measured in Task 1 of the home-and-map plan: iOS simulator Release `.app` 5.1 MB to 21.6 MB; Android all-ABI release APK
  18.77 MB to 71.15 MB (+52 MB). Release prep should consider ABI splits or an app bundle (AAB) for Android.
- CI never builds Release on either platform, so the Release builds made for this feature were local checks only.

## 5. Verified / Not verified

| Verified | How |
|---|---|
| Proxy behaviour against a fake upstream | 98 unit tests, local runs on Python 3.11 and 3.12, CI job `proxy.yml` on 3.11, 3.12 and 3.13 |
| Endpoint resolver and no-auth provider, iOS | `RttEndpointTests`, `RttProviderProxyTests`; full suite 544 tests, 0 failures |
| Endpoint resolver and no-auth provider, Android | `RttEndpointTest`, `RttProviderProxyTest`; debug 560, release 541 tests, 0 failures; `lintDebug`, `assembleDebug`, `assembleRelease` OK |
| iOS Release has no token and takes the proxy URL | `plutil` on a Release simulator build, with and without a temporary `Proxy.xcconfig` |
| Android Release has no token and takes the proxy URL | generated `BuildConfig`; merged manifests (debug has networkSecurityConfig, release none) |
| Planner: Release has no `api.transitous.org` and no `DemoPlanner` | `strings` on the iOS Release binary and a dex check of the Android release APK, both 0 hits |
| iOS cleartext http to localhost and 127.0.0.1 | iPhone 17 Pro simulator, hosted test, no ATS keys: both returned 200 (simulator only) |

| Not verified | Why it matters |
|---|---|
| Any deployed proxy | none exists |
| A real RTT call through the proxy | whether a refresh token used by a proxy keeps its entitlements is unknown |
| A real 429 and its headers through the proxy | only simulated in tests |
| Real device behaviour of a Release build (iOS or Android) | Android has never run on a device; iOS Release has not run against a proxy |
| Android cleartext to the emulator host | config built, not run on an emulator |
| TestFlight or Play upload and review | no accounts or signing yet |
| Whether RTT's terms allow this before the commercial agreement | agreement is open |
| Any self-hosted planner (`PLANNER_BASE_URL` in a Release build), and any Release run with the planner on | none exists; Release has only been built and string-checked with the planner off |
| Live RTT leg matching and a planner trip UID matching an RTT identity | never run against live RTT (`docs/device-test-route-search.md`) |
