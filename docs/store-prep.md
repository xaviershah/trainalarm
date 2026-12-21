# Store prep (Stage 7): draft texts

Drafts for Xavier to review and submit. Nothing here has been submitted, and nothing has been tested on a store build. Text in
**[BRACKETS]** is a placeholder only Xavier can fill (legal name, address, contact). Do not publish a draft with a bracket left in it.

Facts below come from the code on `prototype/fast-track` (manifest, `project.yml`, `docs/spec.md` §5, `docs/release-prep.md`). Anything that
depends on a phone is marked UNPROVEN: no alarm or background behaviour has been run on a store build, and Android has never run on a device.

## 1. Store listing

**Name:** TrainAlarm (check it is free in both stores before you commit to it).
**Subtitle / short description (30 / 80 characters):**
- iOS subtitle: `Wake up before your stop`
- Play short description: `Falls asleep on trains? TrainAlarm wakes you a few minutes before your stop.`

**Full description (both stores):**

> Sleep on the train. TrainAlarm wakes you before your stop.
>
> Pick your train, your boarding station and where you get off. TrainAlarm follows the live running of the train and sounds an alarm a
> number of minutes before you arrive. You choose how many minutes, from 1 to 30.
>
> - Live times: delays and cancellations update while you ride, and the alarm moves with them.
> - A route timeline shows each stop, where the train is estimated to be, and what is coming next.
> - The alarm is a real alarm: on iPhone it uses the system alarm, so it can sound when the phone is silent or locked. On Android it is
>   an exact alarm with a full-screen alert.
> - Once tracking starts the alarm is registered with your phone, so it can still ring if the app is closed (it will not move for later delays while the app is not running).
> - No account, no sign-up, no adverts, no analytics.
>
> Great Britain trains only for now. Train times: Realtime Trains.
>
> TrainAlarm is a helper, not a guarantee. Do not rely on it as your only way to get off at the right stop.

Rules for the final text (every claim above was checked against the code on 2026-12-10; a "platform changes" claim and a "back-up alert" claim were removed because neither exists): keep the last line (an honest limit; it also protects against a "guaranteed" claim a reviewer may object to). Do
not add a claim that has not been run on a device (for example "works with the phone locked all night"). Keep the Realtime Trains credit.

**Category:** Travel (primary), Utilities (secondary, iOS). **Age rating:** none of the sensitive categories apply; expect 4+ / Everyone.
**Keywords (iOS, 100 characters):** `train,alarm,commute,stop,sleep,railway,UK,rail,wake,journey`
**Support contact / marketing URL / privacy policy URL:** **[SUPPORT EMAIL]**, **[URL OF A SUPPORT PAGE]**, **[URL OF THE PRIVACY POLICY IN §5]**.
**Screenshots:** none made for the store. Existing UI references are in `docs/ux-reference` and `docs/ui-screenshots`; they were taken in the demo
mode, so re-take them from a build that is allowed to show a store screenshot (store rules say screenshots must show the real app).

## 2. Apple: AlarmKit review notes

Paste into App Review Information > Notes. Reviewer-facing, plain.

> TrainAlarm wakes a train passenger before their stop. It uses AlarmKit (iOS 26) to schedule one alarm per journey, the same kind of
> alarm as the Clock app, so the passenger is woken even when the phone is on Silent or locked. The app does not use Critical Alerts.
>
> How to see it: open the app, pick a boarding station, a train and a destination station, and start tracking. The alarm is scheduled when
> tracking starts and its time moves if the train is delayed. [A REVIEWER CAN ONLY SEE THIS WITH LIVE DATA: SEE THE GAP BELOW.] Authorisation is requested the first time an
> alarm is scheduled; the usage string is "TrainAlarm sounds an alarm before your stop, even when your phone is silent or locked."
>
> Location: "While Using" is requested to follow the passenger along the route. "Always" is offered as an optional upgrade so tracking
> continues with the phone locked; the app works without it. The only background mode is `location`.
>
> No account is needed. No location is sent to any server: the app only asks the train-times service for departure boards and a train's
> calling points. The live train-times service must be running while the build is under review [CONFIRM THE PROXY IS UP BEFORE SUBMITTING].

Gaps to settle before submitting:
- **There is no demo mode in a Release build** (`DemoProvider` is "Debug builds only"; with no proxy URL a Release build resolves to "unavailable", not demo). So a reviewer can only exercise the app if the proxy is deployed and reachable. Xavier decides: keep the proxy up through review, or add a reviewer-visible demo in a later task (not built). Do not describe a demo in the note unless one ships.
- AlarmKit has been run on one device only in an earlier stage (iPhone 12 Pro, iOS 26.6.1, free Apple ID, no entitlement needed). Not run on a store/TestFlight build. UNPROVEN.
- **Privacy manifest missing:** the iOS target has no `PrivacyInfo.xcprivacy`. The app uses `UserDefaults` (a "required reason" API), and Apple expects the manifest to declare it (reason `CA92.1`, app's own preferences) and the data types collected (precise location, not linked to identity, not used for tracking: [CONFIRM WITH THE PRIVACY ANSWERS BELOW]). Adding the file is a small code change, not done here. See `docs/needs-xavier.md`.
- Minimum iOS 26 limits the audience; the decision is open (spec §7).

## 3. Google Play: exact-alarm declaration

Play restricts `USE_EXACT_ALARM`. The app declares `SCHEDULE_EXACT_ALARM` (user-granted in Settings), not `USE_EXACT_ALARM`, so the
core-functionality declaration form is not required for `USE_EXACT_ALARM`. If Xavier later switches to `USE_EXACT_ALARM`, use this text.

**Permission:** `USE_EXACT_ALARM` (only if switched). **Core functionality:** alarm clock.
> TrainAlarm is an alarm app. The user creates a journey and an alarm that must ring at an exact time shortly before their train stop. A late or batched alarm would make the user miss their stop, so the alarm is scheduled with `AlarmManager.setAlarmClock` and shown with a full-screen alert and a foreground media-playback service. The alarm is created only by the user's own action; it is not used for background sync, ads or marketing.

**Other declarations the app will need** (manifest in `android/app/src/main/AndroidManifest.xml`):

| Permission | Why (text for the Play form) | Status |
|---|---|---|
| `SCHEDULE_EXACT_ALARM` | The user's wake-up alarm must ring at an exact time. | User grants it in Settings (app prompts). |
| `USE_FULL_SCREEN_INTENT` | Shows the alarm over the lock screen like a clock app. | Play may require a declaration: it is limited to alarm and calling apps. Treat as needed. |
| `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Plays the alarm sound until the user stops it. | Declare the foreground service types. |
| `FOREGROUND_SERVICE_LOCATION` | Follows the journey while the screen is off. | Declare; needs a video that shows the feature (see below). |
| `ACCESS_BACKGROUND_LOCATION` | Keeps tracking when the app is closed, to wake the user at the right moment. | Restricted: Play wants a declaration and a short video. The row is best-effort; Xavier decides whether to keep it (see needs-xavier). |
| `POST_NOTIFICATIONS` | The ongoing tracking notice and the back-up alert. | Runtime prompt. |

Background-location declaration text (draft):
> The app tracks a train journey the user started and rings an alarm shortly before their stop. When the phone is in a pocket or bag the screen is off and the app is not in the foreground, so location access in the background is needed to know the train is nearly at the stop. Tracking only runs while a journey is active, shows a persistent notification, and stops at the end of the journey. The user can use the app without this permission; the timetable-based back-up alert is then used.

Video: a short screen recording showing starting a journey, the permission prompt and the persistent notice, and the alarm. **Xavier records it;
it needs a real device. UNPROVEN: background restart, battery and exact-alarm delivery have not been run on an Android device.**

## 4. Data safety (Play) and App Privacy (Apple): answers

| Question | Answer |
|---|---|
| Account or sign-up | None. |
| Location | Precise location is used on the device to follow the journey. It is **not** sent to the developer, the proxy or the train-data service. |
| Data sent off the device | Station codes, a time window and a train identity go to the train-times service (through the proxy in release builds). This reveals the intended journey. The proxy host also sees the device's IP address. |
| Data stored on the device | The active journey (station ids, alarm time, estimated arrival; no location, no token) and settings (theme, default lead minutes). |
| Analytics, advertising, crash SDKs | None. |
| Sold or shared for ads | No. |
| Deletion | Removing the app removes everything; there is no server-side user data. |

**Route search addition (DRAFT, needs Xavier's confirmation; applies only if a build ships with the planner on):**

| Question | Answer |
|---|---|
| Data sent off the device by journey search | The coordinates of the two chosen stations (from the bundled station list, not the phone), the date and the time of the search go to the journey planner. The device's own location is never sent. The planner host also sees the device's IP address. |
| Data stored on the device | Saved journeys, recent searches (last 8 station pairs), past journeys (last 50) and the progress of a journey with changes. No location. |
| Credits to show | "Journey plans: Transitous (MOTIS)" (link to transitous.org/sources) and "Powered by National Rail Enquiries", plus the in-app privacy line "Journey searches send the coordinates of the two stations, the date and the time to the journey planner. Your own location is never sent." (all in Settings > About, only when the planner is on). |

The station coordinates, date and time reveal an intended journey, like the train-times query above: treat them the same way in the App Privacy labels. **Xavier decides the labels and the wording.**

Apple App Privacy: declare Location > Precise Location only if it leaves the device; it does not, so "Data Not Collected" may apply to location.
The journey query is the part to review: stations and time window sent to a server could count as "Other User Content / Usage Data". **Xavier
decides the exact labels**; these are my reading of the code, not legal advice, and a reverse proxy in front of the proxy may log query strings
(see `docs/release-prep.md`).

## 5. Privacy policy (draft)

Host this at a public URL and put the URL in both stores. Replace every bracket.

> # TrainAlarm Privacy Policy
> Last updated: **[DATE]**
>
> **Who we are.** TrainAlarm is made by **[LEGAL NAME OR TRADING NAME]**, **[POSTAL ADDRESS]**. Contact: **[PRIVACY EMAIL]**.
>
> **What the app does.** TrainAlarm follows a train you choose and sounds an alarm shortly before your stop.
>
> **Your location.** With your permission the app reads your phone's location while you have a journey active, to follow your progress and
> decide when to wake you. Your location stays on your phone. We do not receive it and do not send it to anyone. You can refuse location
> access, or allow it only while the app is open; the app still works with a timetable-based back-up alert, with less accurate timing.
>
> **What leaves your phone.** To get live train times the app sends the station codes, a time window and a train identifier to our
> train-times service, which passes the request to Realtime Trains. These details can show which journey you intend to make. Our server
> sees your device's IP address when you connect. We do not link this to a name, an account or an advertising identifier. **[STATE HOW LONG
> SERVER LOGS ARE KEPT, AND BY WHOM, ONCE HOSTING IS CHOSEN]**
>
> **What stays on your phone.** The journey in progress (stations, alarm time, estimated arrival) so it can resume after the app restarts,
> and your settings (theme, default minutes before the stop). Deleting the app deletes them.
>
> **What we do not do.** No account, no advertising, no analytics or tracking software, no sale of data.
>
> **Notifications and alarms.** The app asks to show notifications and to schedule alarms so it can wake you.
>
> **Train data.** Train times are provided by Realtime Trains (realtimetrains.co.uk) under its terms.
>
> **Journey search.** **[DRAFT, only if the planner ships: confirm the wording]** When you search for a journey, the app sends the coordinates of the two stations, the date and the time to a journey planner (**[HOSTING: WHO RUNS IT]**). Your own location is never sent. Journey plans use Transitous (MOTIS) and timetable data "Powered by National Rail Enquiries". Saved journeys, recent searches and past journeys stay on your phone.
>
> **Children.** The app is not aimed at children and collects no personal data from anyone.
>
> **Your rights.** **[UK GDPR RIGHTS AND HOW TO CONTACT YOU: confirm with a legal source before publishing]**
>
> **Changes.** If this policy changes we will update the date above.

Points the policy depends on, to re-check at submission:
- The "we do not receive your location" claim is true of the code today (query allowlist in `tools/proxy/proxy.py` and the two RttProvider files). Re-read those before each release.
- Server log retention and hosting location are unknown until the proxy is deployed.
- This is a draft written from the code, not legal advice.

## 6. Still needed from Xavier (also in `docs/needs-xavier.md`)

- Legal name or trading name, postal address, support and privacy emails, a URL to host the policy and a support page.
- Confirm the app name is free in both stores.
- Decide the reviewer path for Apple (no demo in Release; the live proxy must be up), and whether `USE_EXACT_ALARM` or `SCHEDULE_EXACT_ALARM` stays.
- Decide about `ACCESS_BACKGROUND_LOCATION` (declaration + video, or drop the row).
- Record the Android declaration video on a real device; take real store screenshots.
- Confirm or change the route-search privacy answers and the journey-search paragraph in section 5 (drafts), and the Transitous and National Rail credits.
- Add a privacy manifest to the iOS app (small change; ask for it as the next task) and enter the privacy answers in both consoles.
