# TrainAlarm — Android conventions

Kotlin, Jetpack Compose, Gradle Kotlin DSL (`.kts`). Package root:
`com.trainalarm.app`.

## Commands
- Build: `./gradlew assembleDebug` (from `android/`)
- Unit tests: `./gradlew test`
- Lint: `./gradlew lint`

## Conventions
- One package per architectural layer (`model`, `provider`, `tracking`,
  `alarm`, and UI directly under `app`) — matches the stages in
  ../docs/spec.md §8, don't reorganise without updating that doc too.
- `fieldlog` holds the debug-only field log (iOS keeps the same code in `App/`); release builds never create one.
- `TrainDataProvider` is an interface in `provider/`; the RTT
  implementation is a separate class implementing it — keep call sites
  depending on the interface, never the concrete RTT type, per the
  provider-boundary decision in docs/spec.md §2.
- Background-location and exact-alarm permission requests are real,
  user-facing runtime flows (not manifest-only) — see AndroidManifest.xml
  comments and docs/spec.md §5 before touching alarm code.

## Journey planner config
- Gradle properties `-Pplanner.baseUrl=<https url>` and `-Pplanner.contact=<email or url>` (BuildConfig `PLANNER_BASE_URL`, `PLANNER_CONTACT`; empty by default). No secrets.
- A **debug build with no `planner.baseUrl` queries the public Transitous server on every user search** (about 720 plan requests a day shared across all users; open-source and non-commercial terms, best effort). The `User-Agent` carries the app name, version and `planner.contact`, which is blank until Xavier supplies one.
- A **release build without a valid https `planner.baseUrl` ships the planner off**: the Plan tab behaves as before. The demo planner is debug only.
- Planning code lives in the `planning` package; the planner is chosen only in the composition root (`PlannerEndpoint`).
