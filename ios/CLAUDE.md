# TrainAlarm — iOS conventions

Swift, SwiftUI. Project defined via `project.yml` (XcodeGen) — the
`.xcodeproj` is generated, not committed. If you add/remove/move a source
file, XcodeGen picks it up automatically on next `xcodegen generate` since
sources are folder-referenced — no manual project-file editing needed.

## Commands
- Regenerate project: `xcodegen generate` (from `ios/`)
- Build/test: via Xcode, or `xcodebuild -scheme TrainAlarm test` once the
  project is generated (needs a Mac with Xcode 26; see `.ai/testing-guide.md`
  for the full command and simulator choice).

## Conventions
- One folder per architectural layer (`Models`, `Providers`, `Tracking`,
  `Alarm`, `App`) — matches the stages in ../docs/spec.md §8.
- `TrainDataProvider` is a protocol in `Providers/`; the RTT implementation
  is a separate type conforming to it — call sites depend on the protocol,
  never the concrete RTT type, per the provider-boundary decision in
  docs/spec.md §2.
- Don't add an entitlement key to `TrainAlarm.entitlements` without reading
  it directly off Apple's current AlarmKit documentation first — the
  placeholder there is deliberately empty, not an oversight.

## Journey planner config
- `PLANNER_BASE_URL` and `PLANNER_CONTACT` come from `ios/Config/Planner.xcconfig` (gitignored; copy `Planner.xcconfig.example`; write `https:/$()/host` because `//` starts an xcconfig comment). No secrets.
- A **Debug build with no `PLANNER_BASE_URL` queries the public Transitous server on every user search** (about 720 plan requests a day shared across all users; open-source and non-commercial terms, best effort). The `User-Agent` carries the app name, version and `PLANNER_CONTACT`, which is blank until Xavier supplies one.
- A **Release build without a valid https `PLANNER_BASE_URL` ships the planner off**: the Plan tab behaves as before. `-demo` uses `DemoPlanner` (Debug only).
- Planning code lives in `Sources/TrainAlarm/Planning/`; the planner is chosen only in the composition root (`PlannerEndpoint`).
