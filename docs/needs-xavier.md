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
