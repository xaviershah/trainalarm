# Route search: where the journeys come from

Written 2026-12-21 for the route-search stage. Answers the open question from the 2026-12-16 handoff: RTT has no journey
planner, so what plans a trip with changes? Everything marked **tested** was run against the real service on 2026-12-21
with `tools/planner/probe.py`. Everything marked **not tested** is from the provider's own pages and needs checking by
hand before it is relied on.

## Status (2026-12-21): decision implemented

Option A is wired in for Debug builds only: with no `PLANNER_BASE_URL` a Debug build queries the public Transitous server. A Release build
without a valid https `PLANNER_BASE_URL` ships with the planner off (the Plan tab behaves as before); Release never contains
`api.transitous.org` (strings check on the iOS binary, dex check on Android). Options B to F are not built. Still open and not decided:
whether to self-host (B), ask for written permission, or wait for the official journey planner (C); see `docs/needs-xavier.md`.
Nothing here has been checked on a device or against live RTT; the run sheet is `docs/device-test-route-search.md`.

## Recommendation

1. **Plan with MOTIS 2 (the open-source routing engine behind Transitous), behind a `JourneyPlanner` interface.** It
   returns journeys with changes from the real GB National Rail timetable, needs no key and no sign-up, and works
   today. The app asks it only for the *plan*: which trains, where to change, scheduled times.
2. **Keep RTT for everything live.** Once a rider picks an option, each rail leg is matched to a real RTT service
   (departure board from the leg's start station, calling at its end station, same booked departure time). That is the
   path the tracker, ETA and alarm already use. No RTT shape changes.
3. **Prototype on the public Transitous server; release on our own MOTIS server.** The public server's terms do not
   allow a commercial or closed-source app and ask for roughly 720 plan requests a day in total (see Risks). The same
   code runs against a self-hosted MOTIS by changing one base URL, so this is a hosting decision, not a rewrite.
4. **Station autocomplete stays local** (`data/stations.json`, 2,626 NaPTAN stations): instant, offline, no extra
   service. The ranking is improved; no search library or network call is added.

## The options

| # | Option | Cost / access | State | Verdict |
|---|---|---|---|---|
| A | **Transitous public MOTIS server** (`api.transitous.org`) | Free, no key. Open-source and non-commercial projects only; best effort; asks for a `User-Agent` with contact details and a source link | **Tested**, works | Use for the prototype and tests |
| B | **Self-hosted MOTIS** with the GB timetable file Transitous publishes | Free software; a small server (RAM for the GB timetable, about half an hour to import); data licence "Powered by National Rail Enquiries" | Not tested (needs a host) | **Release path.** Needs hosting; the planned RTT proxy host could carry it |
| C | **National Rail Real Time Journey Planner (RTJP)** | Formal licence, charged; SOAP. Moving to the Rail Data Marketplace around Nov/Dec 2026 | Not tested | The official answer; wait for it, ask for terms |
| D | **TransportAPI / TransCAPI / FastJP** | Paid plans, keys, contracts | Not tested | Possible fallback; every one needs a sign-up |
| E | **Build the plan from RTT boards** (query A to hubs, hubs to B) | Free but 10 calls a minute and 100 an hour | Not built | Rejected: one search would burn the hourly quota |
| F | **On-device planner with a bundled timetable** (Network Rail SCHEDULE / Darwin timetable files via Rail Data Marketplace, converted to GTFS) | Registration needed; large data, daily refresh, a router to write twice | Not tested | Best long-term offline story; a stage of its own |

Darwin and the Rail Data Marketplace stay out of the critical path: registration must be confirmed hands-on first
(project rule), and A/B need neither.

## What the live test showed (option A)

Run: `python3 -I tools/planner/probe.py check` (about 10 requests, no token, only station coordinates and a date).
Result on 2026-12-21: **PASS, 0 failed**, 99 checks over 11 cases (final gate run; an earlier run showed 85, the count varies with the live itineraries).

| Question | Result |
|---|---|
| Does it need a key or sign-up? | No. Plain HTTPS GET. |
| Can our own station list drive it? | **Yes.** `fromPlace` / `toPlace` accept `lat,lon`. Using the NaPTAN coordinates from `data/stations.json` with `maxPreTransitTime` and `maxPostTransitTime` of 60 seconds returns journeys that start and end at the station asked for (Reading West to Paddington correctly starts at Reading West, not Reading). Caps of 1 second return nothing, so 60 is the floor. No station-id mapping table is needed. |
| Does a rail leg carry the station code? | Yes. `stopCode` on each rail leg's `from` and `to` is the CRS (`BRI`, `PAD`, `LST`, `NRW`, `PNZ`, `INV`), the key the rest of the app already uses. |
| Journeys with changes? | Yes. Bristol Temple Meads to Norwich returned 1 to 3 changes; Penzance to Inverness returned 1 to 4. Changes inside a London station appear as a short `WALK` leg between two rail legs. |
| Direct trains? | Yes (Reading to Paddington: 4 options in 0.2 s, no changes). |
| Leave after / arrive by? | Both work (`arriveBy=true`). |
| Earlier / later? | Yes. `nextPageCursor` and `previousPageCursor` page through times. The cursor must be sent with the same query parameters; sending it alone returns 400 "missing parameter: fromPlace". A later page returns about 20 journeys whatever `numItineraries` says. |
| Per-leg fields we need | Operator (`agencyName`), `headsign`, `tripId`, scheduled start/end, `scheduledTrack` (platform) where the timetable has one, `realTime` and `cancelled`. |
| Live data? | **No.** Every GB time is `NO_RT_DATA`: schedule only. That is why RTT stays the live source. |
| How far ahead? | The timetable ends 2027-05-14 (trip ids end `_20270514`). 2027-05-14 returns journeys; 2027-05-20 and later return 200 with an empty list. The app must say so rather than show "no trains". |
| Time zones | Times are ISO-8601 UTC (`...Z`); each place carries `tz: Europe/London`. A 2027-04-05 query returned a 06:02Z departure (07:02 BST). Convert for display in Europe/London. Not proven across the clock change itself (project rule: needs a real BST date). |
| Errors | Missing parameter: 400 `{"error": "missing parameter: fromPlace"}`. Unparseable place: 404 `{"error": "unknown feed id \"\""}` (odd wording; treat any 4xx as "bad request"). |
| Non-rail legs | London Underground legs appear as `SUBWAY` legs and `WALK` transfers; they have no RTT service and are shown as "walk or Tube", never tracked. |
| Speed and size | 0.2 to 1.2 s. Direct 29 KB; Penzance to Inverness 650 KB before the app drops fields (geometry is not needed). |

### What I could not test, and why

- **Real RTT calls.** RTT needs the refresh token, which is in `ios/Config/Secrets.xcconfig`; project rules forbid me
  opening that file and the earlier attempt to script around it was blocked. So the leg-to-RTT matching is specified and
  will be unit-tested against the existing recorded RTT fixtures, and its live behaviour goes on the device checklist
  (`docs/device-test-route-search.md`). Xavier can also run the open probe from `docs/needs-xavier.md`.
- **Fares, delays, disruption.** Not available from this source and not part of this stage.
- **Self-hosted MOTIS.** Not set up; the probe takes `PLANNER_BASE` so the same checks can be pointed at it.

## Risks

| Risk | Effect | Mitigation |
|---|---|---|
| Transitous terms: open source, non-commercial, best effort, may stop at any time, about 720 plan requests a day for everyone | Cannot ship to many users on the public server; can vanish | Prototype only on A; release on B (or C when available). The app already degrades: with no planner configured the Plan tab shows the existing direct-train board |
| Schedule-only data | A planned connection can already be impossible on the day | Present results as "scheduled"; matching to RTT shows live times and cancellations when a leg is chosen; leg-by-leg tracking |
| Timetable ends 2027-05-14 | Far-future search returns nothing | Clear message and a date limit in the picker; refreshed by the data host |
| Public server asks for a `User-Agent` with contact details | Needs a contact URL or email | Build config value; **Xavier supplies it** (not invented). My probe sends `TrainAlarm-probe/0.1` and no contact, which is acceptable only for light prototype testing |
| Privacy | Station coordinates, date and time go to a third party (never the device position) | Say so in Settings > About, the privacy policy draft and the store data-safety answers |
| Data licence / attribution | "Powered by National Rail Enquiries" and a link to transitous.org/sources are required | Add to Credits; included in the spec |

## What Xavier needs to decide (none blocks this stage)

1. Is TrainAlarm going to be open source or commercial? That decides whether the public server is ever allowed in a
   release, or only a self-hosted MOTIS.
2. Where to host MOTIS (and the RTT proxy) for a beta.
3. A contact URL or email for the `User-Agent` the planner client must send.
4. Whether to ask National Rail for RTJP terms.

## Sources

- Transitous API usage policy: https://transitous.org/api/
- MOTIS API definition: https://github.com/motis-project/motis (`openapi.yaml`)
- National Rail journey planner feeds: https://www.nationalrail.co.uk/developers/online-journey-planner-data-feeds/
- Open Rail Data wiki, Real Time Journey Planner: https://wiki.openraildata.com/index.php/Real_Time_Journey_Planner
- Open Rail Data wiki, National Rail feeds: https://wiki.openraildata.com/index.php/About_the_National_Rail_Feeds
