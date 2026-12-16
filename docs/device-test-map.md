# Device test: tab bar, platform number and route map (iPhone, then Android)

Spec: `docs/superpowers/specs/2026-12-13-home-and-map-design.md`. Stage 4b rows in `docs/spec.md` §8.

**No check in this document has been run.** The feature is built and unit-tested on both platforms, and the iOS screens were seen in the
simulator with tiles switched off (`-map-tiles off`) or broken (`-map-tiles broken`). Nothing has been seen on a real phone, nothing on an
Android emulator or phone, and the map has not been seen with real tiles. Every "you should see" line is the intended behaviour, not a
result. A simulator or emulator result is not a pass.

How to use: do each item on the iPhone and on the Android phone, tick Pass or Fail per platform and write what you saw. Use a real
tracked journey (a debug build with your RTT token, or the demo scenarios where an item says so). The map needs a network for tiles.

| # | What to do | What you should see | iPhone | Android |
|---|---|---|---|---|
| 1 | Track a journey; open the Journey tab. | The map sits at the top of the Journey tab, under the status bar and above the state cards and the route timeline. | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |
| 2 | Compare the route line and the stop dots with the real line (or another map app). | The line follows the stations in order from your boarding station to the destination; the dots sit on the stations. The line is straight between stations (it is not the track). | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |
| 3 | Watch the train marker over a few minutes while moving. | The marker is plausible against where the train is, and the text on the timeline under the map says the position is an estimate ("(estimated)"). | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |
| 4 | Switch the theme (Settings: dark, light, system) and go back to Journey. | The map redraws in the matching style, with the route, stops and marker still drawn. The camera (pan and zoom you set) stays where it was; it does not jump back to the full route. | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |
| 5 | Turn on airplane mode while on the Journey tab (iOS simulator rehearsal: launch with `-map-tiles broken`). | The route line, stops and marker stay drawn without background tiles, on plain ground. (If the style itself cannot load, the map hides and the timeline stays.) | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |
| 6 | Rotate to landscape on the Journey tab. | iOS: the map is hidden. Android: see item 14. | [ ] Pass [ ] Fail | see 14 |
| 7 | Tab bar while tracking: look at the bar, then switch between Plan, Journey and Settings. | The bar shows Plan, Journey, Settings. Tracking opens on Journey. Plan shows "Journey in progress" with a way back to Journey. Opening Settings is not undone when the journey state changes. | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |
| 8 | Tab bar while ringing (a short test alarm, or the demo `ringing` scenario). | The ringing screen is full screen with no tab bar. | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |
| 9 | Tab bar after the journey ends (I'm off, or arrival). | The tab bar is back; Journey shows the ended screen. After you start a new plan and no journey runs, Journey shows "No journey running". | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |
| 10 | Settings, About. | A line crediting the map data: "Map data (c) OpenStreetMap contributors, (c) OpenMapTiles, tiles by OpenFreeMap", next to the Realtime Trains credit. | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |
| 11 | Android only: press the system Back button on Journey, then on Settings. | Back goes to Plan. Back on Plan leaves the app as before. Back while ringing does not change the tab. | n/a | [ ] Pass [ ] Fail |
| 12 | Android only: status-bar inset. Open Plan, Journey and Settings. | The content, the map and the Recentre button start below the status bar, not under it. | n/a | [ ] Pass [ ] Fail |
| 13 | Platform numbers on the board (Plan, after choosing from and to). | Each train row shows "Plat N" where RTT gives a platform (a platform "0" is shown as "Plat 0"); no text where there is none. | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |
| 14 | Android only: rotate to landscape on Journey. | The map is hidden and the content scrolls. | n/a | [ ] Pass [ ] Fail |
| 15 | Find the map attribution / info control. | The MapLibre attribution control is reachable and opens (iOS: the info button on the map; Android: the map's attribution control). | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |
| 16 | Screen reader on (VoiceOver / TalkBack), Journey tab. | The map itself is skipped (the timeline is the description of the same data); the Recentre button is announced as "Recentre map". | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |
| 17 | Pan the map away, then press Recentre. | The camera returns to the whole route. | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |
| 18 | Small phone (iPhone SE size, or a small Android): open Journey while tracking. | The state cards and timeline are usable under the map. Write down how much of the timeline shows above the fold; if it is only a sliver, note that the map should be smaller. | [ ] Pass [ ] Fail | [ ] Pass [ ] Fail |

Notes to write down: the phone and OS version, whether tiles loaded, how long the map took to appear, and anything that looked wrong
(a screenshot helps).
