# TrainAlarm — Android

Kotlin + Jetpack Compose, native (no cross-platform framework — see
docs/spec.md §6 for why).

## Opening this project

1. Open Android Studio (Ladybird or later) → Open → select this `android/`
   folder.
2. Let Android Studio sync Gradle. The wrapper JAR isn't committed (binary,
   fetched by Android Studio on first sync) — if `./gradlew` complains
   about a missing wrapper before that, run `gradle wrapper` once with a
   local Gradle install, or just let Android Studio's sync handle it.
3. Run on a real device for anything about alarms or background location —
   exact alarms and background location don't behave reliably on the emulator.
   The Stage 3 Android alarm checklist is still to be run on a physical phone.

## Structure

- `app/src/main/java/com/trainalarm/app/model/` — Stage 1
- `app/src/main/java/com/trainalarm/app/provider/` — Stage 1
- `app/src/main/java/com/trainalarm/app/tracking/` — Stage 2
- `app/src/main/java/com/trainalarm/app/alarm/` — Stage 3 (built and unit-tested; device test pending)
- `app/src/main/assets/map/` — map styles, copied from `data/map/` by `tools/map/sync_styles.py` (do not edit here). MapLibre `android-sdk:12.3.1` is pinned (13.x needs Kotlin 2.2).
- `MainActivity.kt` and `app/src/main/java/com/trainalarm/app/ui/` — Stage 4 UI, the tab bar and route map (Stage 4b), demo mode, composition (`AppEnvironment`), the live route timeline and the RTT endpoint resolver.

## Minimum SDK

`minSdk = 29` (Android 10) — chosen because `ACCESS_BACKGROUND_LOCATION`
as a distinct runtime permission starts there; below it, background
location ships bundled with the foreground permission, which changes the
permission-request flow (Stage 5). Revisit if this floor turns out to be
excluding too many real users.
