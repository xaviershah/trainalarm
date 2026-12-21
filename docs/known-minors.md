# Known minors (accepted, not fixed)

Small review findings that were accepted on purpose, collected so they are not lost in PR descriptions. None blocks a beta. Each says where
it came from; the fast-track items are also in `docs/fast-track-log.md`.

## From PR #14 (live RTT fixes and field log)
- Android `FileProvider` path scope for sharing the field log (debug only, `exported=false`, only the log file is ever shared).
- No test for the 10 s token-exchange timeout.
- No leap-day row in the shared time table.
- A few comment and formatting nits.

## From PR #15 (location-off notice)
- The new notice card has not been looked at on a device or simulator (it reuses `StateCardView`; only unit tests ran). Android never seen running.

## From Stage 5 (PR #17)
- iOS `Retry-After` overflow test missing; a few weak race tests; the timeout task is not cancelled early; the notification icon is a placeholder;
  the tap `PendingIntent` may stack `MainActivity`; `start()` writes the journey record through the first accepted schedule, so an older record from
  a failed resume can survive until the next clear; an iOS "nearest" lookup during a resume that then fails can leave plain GPS running (foreground only).

## From the route timeline (PR #18)
- The cancelled demo shows "3 stops left" under "Train cancelled" (demo overlays a cancel on a running train).
- "Not left yet" and "on its way" labels do not say "(estimated)".
- Dimmed timeline rows may have low contrast; the marker icon may overflow at accessibility text sizes.
- The screenshot script hits the location dialog on a simulator that has not been granted location (grant it first).

## Seen in the project review (2026-12-10)
- On the tracking screen the footer sentence ("Your alarm is set either way...") sits under the pinned "I'm off" button until the user scrolls, so the screenshot shows it cut off. Not a bug in the text; a layout nicety (add bottom padding or a safe-area spacer).
- `docs/ux-reference/` holds other designers' images (and iCloud "* 2.jpeg" duplicates). The README already says to remove them before the repo is public; do it before any store or open-source step.

- Android `allowBackup="true"`: with Google backup on, the stored journey record and settings would be restored on a new phone (a stale record could trigger a resume attempt; the resume rules never re-ring a past alarm). Consider `allowBackup="false"` or backup rules; needs an Android build to verify, so not changed here. The privacy policy says data stays on the phone; a backup to the user's own Google account is the exception to mention if kept.

## From the proxy and release config (PR #20)
- Out-of-range ports are accepted by both URL parsers and fail at connect time.
- iOS may decode a %-encoded host that Android rejects (debug override only).
- `javaStringLiteral` has no test; the iOS Release "no token" check is a manual `plutil` step.

## From the home and map work (tab bar, platform number, route map)
- Never run on a device; Android never seen running. The checklist is `docs/device-test-map.md`.
- The map takes about 28 percent of the height (170 to 260 pt on iOS), so on a small phone the timeline is only a sliver under it. Check on a small phone and shrink the map if so.
- The Home header "TRAINALARM / WHERE TO?" overflows at the largest Dynamic Type (pre-existing). On iOS the tab bar's Dynamic Type is capped.
- The new "No journey running" and "Journey in progress" cards have no screenshot or demo scenario.
- `tools/map/sync_styles.py` prints a raw traceback if a canonical style file is missing. The style tests (iOS and Android) are structural only (layer ids and order, filters, some colours); they do not render anything.
- The Android map has no `-map-tiles` flag (the spec asks for it on iOS only) and is unverified at runtime: insets, the layout-retry refit, the failure listener timing.
- Android edge-to-edge relies on one `statusBars` inset on `RootScreen`; the activity does not call `enableEdgeToEdge`. A later change to that could double the inset.
- Stray "X 2.dex" duplicate files under `android/app/build` (macOS sync artefacts on the Desktop folder) break the dex merge; delete them and rebuild.
- The Settings map credit and the iOS broken-tiles screenshot have only been seen in the simulator. Real tiles have never been seen.
- MapLibre ornaments (attribution and info) may be reachable by VoiceOver on iOS; the map view itself is hidden from it.

## From route search (Plan tab)
Deferred in review, all accepted. Nothing here has run on a phone; Android UI never seen running (no emulator on the build machine: verified by build and unit tests only).
- Station ranking: Swift and Kotlin letter/digit and lowercase rules differ for non-ASCII queries (names are ASCII; no diacritic folding); the Android named-cases check is weak if a station is missing (the exact table test covers it).
- Mapper: no mutation tests for a missing trip id, an unparsable time, a 0-minute boundary or a non-train leg mid-itinerary; Swift and Kotlin differ on odd JSON input (real data is all `Z` strings); a journey with no train legs is nil on iOS and throws on Android.
- Planner client: the iOS timeout test asserts only `.network`; Android's timeout rests on the existing 10 s transport.
- Stores: the plan-progress expiry uses `<=` and is untested at the exact edge; no tests for corrupt progress data or the in-memory doubles; Android decoding is more lenient than iOS; `expiresAt` indexes the legs unchecked (callers check `isConsistent`).
- Leg matcher: a cancelled service with scheduled times would match (no cancelled check); iOS does not record the service date; the planner UID date and the leg's London day can differ across midnight; an iOS URLSession cancellation may surface as `ProviderError.network`, so it can be treated as not found. The UID route against live RTT is unverified (the board route is the assumed one).
- Session model (iOS): the in-flight platform fill test depends on MainActor ordering; no test for a second arrival bumping the generation; a Track tap during the cooldown is ignored (the screens show it disabled); `loadMorePlans` swallows errors; `SessionModel.swift` grew by about 230 dense lines (consider a `SessionModel+Plan.swift`); `platformFillTask` is not Debug-gated (read-only handle).
- Session model (Android): a rebuilt offer after `resetBoard` has no platform until the next reload.
- Wiring: the tab-landing tests build the model with no planner; iOS `PlannerEndpoint.demo` is reachable only through `resolve(demo: true)`; demo data has no BST test (relative dates); non-plan scenarios get no planner on purpose.
- iOS screens: mixed clock sources (TimelineView date vs the model clock); duplication with the Home station field, chip and confirm sheet; the whole detail list sits inside a 1 s TimelineView; Track availability tests lack the not-today vs cooldown precedence, London midnight and BST edges and `blockedUntil == now`; no test that the Plan flow never calls `selectFrom`/`selectTo`; the journey detail title and the "When" picker label are literals (should use PlanText); option rows lost their two-line operator limit; hero and journey titles are capped at xxxLarge; minute truncation may leave a time up to 59 s in the past; nearest-station tests sit in `SessionModelNearestTests`.
- Android screens: one 1 s ticker per train block; the nearest chip is duplicated; the Track caption is not linked for TalkBack; `PlanText` tests compare literal to literal; no Compose UI tests; the past-time clamp has a midnight-crossing edge; no UI test for back or rotation; Back from a results list leaves the app (the model has no public clear-results action).
- Android UI: **not seen** (no emulator). The `android.sh` screenshot script has never been run.

## Needs a device before anyone can say more
- Everything about background tracking, the alarm on a store build, and the timeline on a real ride (`docs/device-test-stage5.md`).

## Next after home and map
- Route search with changes is built (see above and the route-search design spec (first commit of the route-search PR; removed from the tree on merge)); it needs the device run in `docs/device-test-route-search.md` and Xavier's planner decisions in `docs/needs-xavier.md`.
