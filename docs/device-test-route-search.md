# Device test: route search (Plan tab)

Spec: the route-search design spec (first commit of the route-search PR; removed from the tree on merge). Data source: `docs/route-search-data-sources.md`.

**Every row below is NOT RUN.** The feature is built and unit-tested on both platforms, the live planner probe passed
(`python3 -I tools/planner/probe.py check`, 2026-12-21), and the iOS Plan screens were seen in the simulator in dark mode with demo data.
Nothing has been run on a phone, nothing against live RTT, and no Android screen has ever been seen running. A simulator or emulator
result is not a pass. Every "you should see" line is the intended behaviour, not a result.

How to use: use a debug build with your RTT token and no `PLANNER_BASE_URL` (the public Transitous server; `docs/release-prep.md`), on a real
phone. For each row record Pass or Fail and what you saw. The first live leg match (S3) decides whether the matcher needs rework.

| # | What to do | What you should see | Needs | Outcome (date, build, what you saw) |
|---|---|---|---|---|
| S1 | Search and results (Plan tab): type "kings cr" as From and "edinburgh" as To, leave Now, Search. | Station names rank sensibly with the CRS code shown; five journeys appear with times, duration, changes and operator; Earlier and Later page through the day. | Needs the debug build with no `PLANNER_BASE_URL` (public Transitous server) or a self-hosted one. | NOT RUN. [ ] Pass [ ] Fail: |
| S2 | Change journey detail: open a result with one change. | Two train legs and a change row (station and minutes); a Track button on each train leg; Save for later. | - | NOT RUN. [ ] Pass [ ] Fail: |
| S3 | Track a leg today: Track the first train leg of a journey leaving today. | The leg is matched to a live RTT service (this is the first live leg match), then confirm, alarm and tracking behave as for a normal journey. Write down which route matched if the field log says (trip UID or board). | Needs the RTT token in the debug build. | NOT RUN. [ ] Pass [ ] Fail: |
| S4 | UID-route result against live RTT: after S3, note whether the planner trip UID found the RTT service or the board fallback did. | Either is acceptable; record which. If neither matches a real, running train, that is a FAIL and the matcher needs rework. | Unverified assumption: a planner trip UID may not equal an RTT service identity. | NOT RUN. [ ] Pass [ ] Fail: |
| S5 | Tomorrow's leg is disabled: open a journey that leaves tomorrow. | Track is disabled and the leg shows its date with "Only trains running today can be tracked." | - | NOT RUN. [ ] Pass [ ] Fail: |
| S6 | 20 s cooldown after a failed match: make a match fail (airplane mode, or a leg with no running service), then tap Track again at once, then after 20 s. | The first tap shows a failure; Track is disabled for 20 s (or the Retry-After if longer); after that it works again. | - | NOT RUN. [ ] Pass [ ] Fail: |
| S7 | Next-train card: finish leg 1 of a journey with a change (arrival or I'm off at the change station), look at the Ended screen, then the Plan tab. | Both show the next-train card ("Track next train") for leg 2; I'm off before arrival clears it. Past journeys gains an entry only after an arrival. | - | NOT RUN. [ ] Pass [ ] Fail: |
| S8 | Kill and resume mid-plan: track leg 1, force-quit the app, reopen before the alarm time. | The tracking resumes (as in Stage 5) and, after arrival, the plan still offers leg 2. | - | NOT RUN. [ ] Pass [ ] Fail: |
| S9 | Saved, Recent and Past: Save for later a journey; search another pair; use Again on a past journey. | Upcoming lists the saved journey soonest first and drops it after its departure; Recent shows the last pairs; Again refills From, To and When. | - | NOT RUN. [ ] Pass [ ] Fail: |
| S10 | Planner failure fallback: airplane mode on, Search. | An error card with "Show live departures instead"; the live board still works. | - | NOT RUN. [ ] Pass [ ] Fail: |
| S11 | BST day (any date on or after 2027-03-28; search a day in BST and one in GMT). | Times show London local time (a 06:02Z departure shows as 07:02 in BST). Unit-proven only so far. | Needs a date on or after 2027-03-28. | NOT RUN. [ ] Pass [ ] Fail: |
| S12 | iOS Dynamic Type and VoiceOver: largest accessibility size, then VoiceOver through search, results and detail; also light mode. | No cut-off text, 44 pt tap targets, sensible labels ("Track X to Y"). The simulator showed dark mode and one XXXL pass only. | iPhone. | NOT RUN. [ ] Pass [ ] Fail: |
| A1 | Android UI: open the Plan tab, search, results, detail, Save for later. | Same as S1, S2, S9. Nothing on Android has ever been seen running. | Android phone or emulator. | NOT RUN. [ ] Pass [ ] Fail: |
| A2 | Android DatePicker and TimePicker: tap When, choose Leave at, pick a date and a time; try a past time. | The date picker stops at about 140 days ahead and before today; a past time on today is moved to now; the chosen time shows in the When field. | Android phone. | NOT RUN. [ ] Pass [ ] Fail: |
| A3 | Android font scale 1.3 and above, and TalkBack through the Plan screens. | Option rows, stop rows and Swap/When stack without cut-off; Back/Again/Remove are announced as buttons; system Back from journey detail returns to results. | Android phone. | NOT RUN. [ ] Pass [ ] Fail: |

Notes to write down: the phone and OS version, the build (debug, token or not), the date and time of the run, whether the public server answered, and a
screenshot of anything that looked wrong. A redacted field log (Settings, debug builds) helps for S3, S4, S6 and S8.
