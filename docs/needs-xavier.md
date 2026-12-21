# Needs Xavier

Human-only steps. Each item says what to do and what to send back.

## Stage 5 (background tracking)

Built and unit-tested on both platforms; nothing has run on a phone.

- Run `docs/device-test-stage5.md` on the iPhone (checks I1 to I9; start with I1, I2, I3 and I4). Send back: PASS/FAIL per check, the pulled
  `field-log.txt` (no token in it), screenshots (blue indicator, the Always prompt, the screen after relaunch), your lock/kill/unlock times.
- When an Android phone exists, run the Android section (A0 to A7), including the Stage 3 alarm checklist, which had no written checklist until now.
  Send back the same, plus the phone model and Android version.
- Decisions that need a human: wording of the "Keep tracking when the app is closed" copy once results are in; whether to keep the best-effort
  `ACCESS_BACKGROUND_LOCATION` Android row. Play treats that permission as restricted and will want a declaration and video: that, and AlarmKit
  review, belong to Stage 7 (mentioned only).

## Route search (planner)

Built on both platforms; nothing run on a phone (`docs/device-test-route-search.md`, every row NOT RUN). Decisions only Xavier can take:

- Decide: is TrainAlarm open source and non-commercial, or commercial? The public Transitous server's terms allow only the first; it decides whether the public server can ever be used outside development.
- Decide how to get a legal planner for a shipped app: self-host MOTIS (the GB timetable, roughly a small server; the planned RTT proxy host could carry it), ask Transitous for written permission, or wait for the official National Rail journey planner (RTJP). Send back: the choice, and the https base URL if self-hosted.
- Supply `PLANNER_CONTACT` (an email or URL) for the `User-Agent`: blank today, never invented. iOS `ios/Config/Planner.xcconfig`; Android `-Pplanner.contact=`.
- Set `PLANNER_BASE_URL` for Release builds (iOS `Planner.xcconfig`, Android `-Pplanner.baseUrl=`); without it a Release build ships with the planner off.
- Confirm the privacy wording: "Journey searches send the coordinates of the two stations, the date and the time to the journey planner. Your own location is never sent." Also the store answers in `docs/store-prep.md`.
- Merge order: PR #25 (home and map) first, then the route-search PR, then PR #23 to main is your call.
- Run `docs/device-test-route-search.md` on the iPhone and, when one exists, an Android phone. Optionally run `python3 -I tools/planner/probe.py check` again before relying on the planner.

## RTT proxy and closed beta (see `docs/release-prep.md`)

The reference proxy and the apps' proxy mode are built and unit-tested; nothing is deployed and no real RTT call has gone through the proxy.

- Hosting for the proxy, a domain name and TLS (a TLS-terminating reverse proxy with connection limits in front of `tools/proxy`). Send back: the https base URL.
- The RTT commercial agreement and written authorisation for a proxy that uses a refresh token for beta users (still open).
- Decide per-user quota or app attestation (today one token's 10/min and 100/h quota is shared by all users). Rough capacity is 1 to 5 concurrent riders (see `docs/release-prep.md`, Capacity): ask RTT for a higher limit in the agreement before inviting beta testers.
- A real-device run of a Release build against a deployed proxy (iPhone; Android phone when one exists). Send back: PASS/FAIL, what the app showed, any 429.
- Apple Developer and Google Play developer accounts, signing/team setup, and the TestFlight and Play internal-testing uploads.

## Store submission (see `docs/store-prep.md`, drafts only)

- Fill the bracketed placeholders: legal or trading name, postal address, support and privacy emails, URLs for the policy and a support page; log retention once hosting is chosen.
- Check the name TrainAlarm is free in both stores; take real screenshots; record the Android background-location / exact-alarm video on a real device.
- Decide the Apple reviewer path: a Release build has no demo mode, so the deployed proxy must be up during review (or ask for a reviewer demo).
- Decide `SCHEDULE_EXACT_ALARM` vs `USE_EXACT_ALARM`, and keep or drop the `ACCESS_BACKGROUND_LOCATION` row.
- Ask for a small task to add an iOS privacy manifest (`PrivacyInfo.xcprivacy`: UserDefaults reason, no tracking): the iOS app has none yet. Then enter the privacy answers in both consoles.
- Have the privacy policy read by someone who can confirm the UK GDPR wording; it is a draft from the code, not legal advice.

## Already known

- Delete remote branches `bugfix/location-off-notice` and `bugfix/field-test-docs`.
  Send back: nothing.
- Decide about the untracked iCloud duplicates `docs/ux-reference/* 2.jpeg`
  (never deleted by Claude).
- Real-device tests (iOS background tracking, Android anything): checklists will
  be added here as each stage lands.
- British Summer Time capture: not possible before 2027-03-28.
- RTT commercial agreement and fixture terms; Apple and Google accounts;
  TestFlight and Play uploads; store submission; deploying the proxy.

## Open decision from the overnight pause (2026-12-09)

- Allow Claude to run one read-only RTT call through a script that reads the token file itself and never prints it (the permission classifier blocked reading the token file). Or run the probe yourself and send back the result. It tells us what a `timeFrom` in the past returns for your token (idea: show already-running trains). Either way: nothing to send now.
- Remote branches to delete when you like: `bugfix/location-off-notice`, `bugfix/field-test-docs`, `feature/stage-5-background`.
