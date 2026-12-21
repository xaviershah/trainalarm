#!/bin/bash
# Captures every demo scenario on the iOS simulator, in both themes, into docs/ui-screenshots/ios/.
# Usage: tools/screenshots/ios.sh ["iPhone 17"]
# Optional: SCENARIOS="confirm settings" tools/screenshots/ios.sh   (a subset; default: all 20 scenarios, plus the tracking-broken-tiles shot, so 21 images per mode)
# Every launch passes `-map-tiles off` (no network tiles, so the map is plain ground with the route drawn on it and the
# images are deterministic). If "tracking" is in SCENARIOS, one extra shot with `-map-tiles broken` (tiles that can never
# load) is taken as tracking-broken-tiles-<mode>.png.
# Shots go to a temp dir first and are copied in, because simctl cannot overwrite existing files in some sandboxes.
set -euo pipefail
cd "$(dirname "$0")/../.."

DEVICE="${1:-iPhone 17}"
BUNDLE="com.trainalarm.app"
OUT="docs/ui-screenshots/ios"
SCENARIOS="${SCENARIOS:-home board confirm tracking tracking-late tracking-at-stop tracking-long cancelled dropped feed-lost alarm-not-set ringing ended settings plan plan-results plan-detail plan-empty plan-error plan-next}"
BUILD="$(mktemp -d)"
SHOTS="$(mktemp -d)"
trap 'rm -rf "$BUILD" "$SHOTS"; xcrun simctl status_bar "$DEVICE" clear 2>/dev/null || true' EXIT

mkdir -p "$OUT"
(cd ios && xcodegen generate > /dev/null)
xcrun simctl boot "$DEVICE" 2>/dev/null || true
xcrun simctl bootstatus "$DEVICE" -b > /dev/null
xcodebuild build -project ios/TrainAlarm.xcodeproj -scheme TrainAlarm \
  -destination "platform=iOS Simulator,name=$DEVICE" -derivedDataPath "$BUILD" -quiet
APP="$(find "$BUILD" -name TrainAlarm.app -type d | head -1)"
xcrun simctl install "$DEVICE" "$APP"
# A fixed status bar, so two runs of this script produce comparable images.
xcrun simctl status_bar "$DEVICE" override --time 9:41 --batteryState charged --batteryLevel 100 --cellularBars 4 --wifiBars 3

shoot() {   # shoot <name> <mode> <launch arguments...>
  local name="$1" mode="$2"; shift 2
  xcrun simctl terminate "$DEVICE" "$BUNDLE" 2>/dev/null || true
  xcrun simctl launch "$DEVICE" "$BUNDLE" "$@" > /dev/null
  sleep 4
  local file="$SHOTS/$name-$mode.png"
  xcrun simctl io "$DEVICE" screenshot "$file" 2> /dev/null
  sips -Z 1300 "$file" > /dev/null   # half size keeps the repo small
  cp -f "$file" "$OUT/$name-$mode.png"
}

for mode in dark light; do
  xcrun simctl ui "$DEVICE" appearance "$mode"
  for scenario in $SCENARIOS; do
    shoot "$scenario" "$mode" -scenario "$scenario" -map-tiles off
  done
  case " $SCENARIOS " in
    *" tracking "*) shoot tracking-broken-tiles "$mode" -scenario tracking -map-tiles broken ;;
  esac
done
xcrun simctl terminate "$DEVICE" "$BUNDLE" 2>/dev/null || true
echo "Wrote $(ls "$OUT" | wc -l | tr -d ' ') screenshots to $OUT"
