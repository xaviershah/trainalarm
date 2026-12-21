#!/bin/bash
# Copies the recorded planner fixtures (tools/fixtures/planner/) into each platform's test resources.
# `--check` copies nothing and fails if a copy differs from the recording. The tests also compare the copies.
set -euo pipefail
cd "$(dirname "$0")/../.."
SRC=tools/fixtures/planner
DESTS="ios/Tests/TrainAlarmTests/Fixtures android/app/src/test/resources/fixtures"
sync() {   # sync <source file> <destination name>
  for dest in $DESTS; do
    if [ "${MODE:-copy}" = "check" ]; then
      cmp -s "$1" "$dest/$2" || { echo "stale or missing: $dest/$2"; exit 1; }
    else
      cp -f "$1" "$dest/$2"
    fi
  done
}
[ "${1:-}" = "--check" ] && MODE=check
for f in "$SRC"/motis-plan-*.json; do sync "$f" "$(basename "$f")"; done
sync "$SRC/manifest.json" "motis-plan-manifest.json"
echo "planner fixtures OK (${MODE:-copy})"
