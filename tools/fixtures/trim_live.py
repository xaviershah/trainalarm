"""Trim saved live RTT responses to a small fixture by DELETION ONLY (no value is edited).
Usage: python3 -I tools/fixtures/trim_live.py <board.json> <service.json> <out_dir>"""
import json, sys, os

board_path, service_path, out_dir = sys.argv[1:4]
board = json.load(open(board_path))
board["services"] = board["services"][::3]         # every third service (8 of 24), untouched: keeps the spread of times
service = json.load(open(service_path))
# keep the first stop, the middle stop and the last stop of the full service, untouched
locs = service["service"]["locations"]
service["service"]["locations"] = [locs[0], locs[len(locs) // 2], locs[-1]]
os.makedirs(out_dir, exist_ok=True)
for name, doc in (("gb-nr-live-board.json", board), ("gb-nr-live-service.json", service)):
    with open(os.path.join(out_dir, name), "w") as f:
        json.dump(doc, f, indent=2, ensure_ascii=False)
        f.write("\n")
