# What could come after route search

Planning only; nothing here is built or specced. Written 2026-12-21 while the route-search stage was in progress. Each
option has a draft "ships when" line, because every stage needs one (spec §8). Effort is rough: S = a day or less of
agent work, M = a feature branch like home-and-map, L = more than one branch.

## Recommended order

1. **Device verification pass** (option 1). Nothing in Stages 3, 4, 5, the map or route search has run on a phone with a
   real alarm, and every later option builds on those. It is Xavier-only, so it should be booked early.
2. **Auto-advance across changes** (option 2). Finishes the Trainline-style promise: one plan, alarms at every change.
3. **Live options** (option 3). Delays and "connection at risk" on the results list.
4. **Hosting and closed beta** (option 4). Required before anyone else can use the app.
5. Then pick from the rest by what the beta users ask for.

## The options

| # | Option | Why it matters | Effort | Depends on | Main risk |
|---|---|---|---|---|---|
| 1 | **Device verification and fixes**: run `docs/device-test-stage5.md`, `docs/device-test-map.md` and the route-search checklist on an iPhone, then an Android phone; fix what breaks | The alarm is the product, and it is unproven off the simulator. Android has never been seen running | M, mostly Xavier's time | A real Android phone | Findings could reshape Stage 3 or 5 |
| 2 | **Auto-advance across changes**: after a leg arrives, the app starts matching and tracking the next leg by itself; a distinct "change here, platform N" alarm; live platform for the connecting train | Without it, a rider asleep after leg 1 still has to tap. This is what makes changes feel solved | M to L (tracker lifecycle, resume record, alarm wording) | Route search, a device pass of leg tracking | Alarm edge cases on both OSs; per-leg RTT budget |
| 3 | **Live options**: overlay RTT delays and cancellations on the planned options; warn when a connection is at risk; re-plan from the next station | Schedule-only options can be wrong on the day. Closes the biggest gap in the search | M | Route search | RTT quota (10 a minute): needs batching and caching |
| 4 | **Hosting and closed beta**: deploy the RTT proxy and a self-hosted MOTIS planner behind TLS; per-user quota or app attestation; TestFlight and Play internal testing | The only way another person can use the app; also removes the public-server terms problem | L, needs Xavier's accounts and spend | Decisions in `docs/route-search-data-sources.md` | Cost, RTT commercial terms, capacity of 1 to 5 concurrent riders |
| 5 | **Release readiness**: Dynamic Type overflow on Home, `PrivacyInfo.xcprivacy`, Android size (ABI splits or AAB, +52 MB from the map), reviewer demo path, bundle id owned elsewhere, store text | Needed for any store submission | M | Option 4 for the reviewer path | Store review outcomes cannot be predicted |
| 6 | **Live Activity and lock-screen presence**: iOS Live Activity and Dynamic Island showing next stop and ETA; Android ongoing notification with progress | What riders actually look at while travelling; strong differentiator | M per platform | Device pass | ActivityKit and foreground-service limits; battery |
| 7 | **Offline timetable and a second notification**: bundle or download the timetable so planning works with no signal, and schedule an independent local notification at the planned arrival (spec §5 notes this fallback was never built) | Resilience when the feed or the network is down; gives a real second net behind the alarm | L (a router on both platforms, daily data refresh, data licence) | Registration for Network Rail or Darwin timetable files (hands-on) | Data size and freshness |
| 8 | **Commute presets and smarter alarms**: home and work stations, "same as yesterday" one-tap start, lead time that learns from the walk from the station, optional "wake me only if delayed" | Most users repeat a journey; one tap beats a search | M | Route search (history already stored) | Over-clever defaults that ring too early or late |
| 9 | **Share my ETA**: a link or message with the live arrival for a friend or a pick-up | Frequently asked of rail apps | S to M | Hosting (option 4) for a link; a plain text share works without it | Privacy of live position |
| 10 | **Darwin migration**: move live data from RTT to National Rail Darwin | Scale and licence cost | L | Registration confirmed hands-on | Slow approval; shape differences behind `TrainDataProvider` |
| 11 | **Accessibility and localisation pass**: VoiceOver and TalkBack labels, larger text, Welsh and Gaelic station names | Quality and reach | S to M | None | None |

## Draft "ships when" lines

- **1:** the three checklists have a written PASS or FAIL per check from a real iPhone and a real Android phone, with
  the pulled field logs; every FAIL is a ticket or a fix.
- **2:** on a two-change journey on a real phone, the alarm rings before each change and the next train is tracked with
  no taps between legs; killing the app during leg 2 resumes tracking.
- **3:** a delayed or cancelled leg changes its row on the results list within one refresh, and a connection that is
  now impossible says so and offers the next one.
- **4:** a Release build on a clean phone, with no token in it, completes a journey through the deployed proxy and
  planner; capacity and quota decisions are written down.
- **5:** both stores' pre-submission checks pass for the same build; no placeholder text remains in the listing.
- **6:** the Live Activity (iOS) and ongoing notification (Android) update from the tracker with the app backgrounded,
  seen on a real phone.
- **7:** with the phone in aeroplane mode, a saved journey still plans and the fallback notification fires at the
  planned arrival.
- **8:** a repeat journey starts in two taps from a cold launch.
- **9:** the recipient sees a correct live ETA that stops when the journey ends.
- **10:** the same journey tracked on Darwin and on RTT gives ETAs within one minute for a week of runs.
- **11:** both platforms pass their accessibility audits on every screen.

## Ideas already on the list

"More visual live journey" and "show already-running trains" (user ideas, 2026-12-07) fold into options 3 and 2.
The latter still waits on the RTT probe about a past `timeFrom`.
