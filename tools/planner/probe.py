#!/usr/bin/env python3
"""Live probe and fixture recorder for the journey planner API (MOTIS 2, as served by Transitous).

    python3 -I tools/planner/probe.py check     # live contract check, prints PASS/FAIL per case
    python3 -I tools/planner/probe.py record    # also writes trimmed fixtures to tools/fixtures/planner/

Standard library only. Sends no token and no personal data: only station coordinates (from data/stations.json),
a date and a time. About 10 requests per run, so it stays far inside the host's fair-use limit. Set
PLANNER_BASE to test another MOTIS server (for example a self-hosted one).
Stations are chosen by CRS code and their coordinates come from data/stations.json, never invented.
"""
import json, os, sys, time, urllib.error, urllib.parse, urllib.request
from datetime import datetime, timedelta, timezone

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BASE = os.environ.get("PLANNER_BASE", "https://api.transitous.org/api/v6")
UA = os.environ.get("PLANNER_UA", "TrainAlarm-probe/0.1")
OUT = os.path.join(ROOT, "tools", "fixtures", "planner")
STATIONS = {s["crs"]: s for s in json.load(open(os.path.join(ROOT, "data", "stations.json")))}
FAILS = []


def ll(crs):
    s = STATIONS[crs]
    return f'{s["lat"]},{s["lon"]}'


def plan(params):
    q = {"transitModes": "RAIL", "maxPreTransitTime": "60", "maxPostTransitTime": "60", "detailedTransfers": "false", **params}
    url = BASE + "/plan?" + urllib.parse.urlencode(q)
    try:
        with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": UA}), timeout=45) as r:
            code, body = r.status, r.read()
    except urllib.error.HTTPError as e:
        code, body = e.code, e.read()
    time.sleep(1.0)
    try:
        return code, json.loads(body)
    except ValueError:
        return code, None


def trim(js):
    """Drop what the app never reads (geometry, debug) so fixtures stay small and diffable."""
    js = json.loads(json.dumps(js))
    js.pop("debugOutput", None)
    if "itineraries" in js:
        js["itineraries"] = js["itineraries"][:5]
    for it in js.get("itineraries", []):
        for leg in it["legs"]:
            leg.pop("legGeometry", None)
            leg.pop("alternatives", None)
    return js


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (" - " + detail if detail else ""))
    if not ok:
        FAILS.append(name)


def rail(leg):
    return leg["mode"] in ("HIGHSPEED_RAIL", "LONG_DISTANCE", "NIGHT_RAIL", "REGIONAL_RAIL", "REGIONAL_FAST_RAIL", "SUBURBAN", "RAIL")


def parse(t):
    return datetime.fromisoformat(t.replace("Z", "+00:00"))


def shape(js, from_crs, to_crs, label):
    its = js.get("itineraries", [])
    check(label + ": has itineraries", len(its) > 0, f"{len(its)}")
    for it in its:
        legs = it["legs"]
        rails = [l for l in legs if rail(l)]
        check(label + ": rail legs carry CRS codes", all(l["from"].get("stopCode") and l["to"].get("stopCode") for l in rails))
        check(label + ": rail legs carry tripId, headsign, operator", all(l.get("tripId") and l.get("headsign") and l.get("agencyName") for l in rails))
        check(label + ": ends where asked", rails[0]["from"]["stopCode"] == from_crs and rails[-1]["to"]["stopCode"] == to_crs, f'{rails[0]["from"]["stopCode"]}->{rails[-1]["to"]["stopCode"]}')
        check(label + ": legs are in time order", all(parse(a["endTime"]) <= parse(b["startTime"]) for a, b in zip(legs, legs[1:])))
    return its


def main():
    mode = sys.argv[1] if len(sys.argv) > 1 else "check"
    day = (datetime.now(timezone.utc) + timedelta(days=2)).strftime("%Y-%m-%d")
    far = (datetime.now(timezone.utc) + timedelta(days=200)).strftime("%Y-%m-%d")
    rec = {}
    queries = {}
    cases = [
        ("direct", "RDG", "PAD", {"time": day + "T08:00:00Z", "numItineraries": "4"}),
        ("changes", "BRI", "NRW", {"time": day + "T08:00:00Z", "numItineraries": "4"}),
        ("long", "PNZ", "INV", {"time": day + "T08:00:00Z", "numItineraries": "4"}),
        ("arrive_by", "RDG", "PAD", {"time": day + "T10:00:00Z", "arriveBy": "true", "numItineraries": "3"}),
        # Fixed date after the clock change (2027-03-28 01:00 UTC): 06:00Z is 07:00 BST. Proves the app's UTC to London conversion.
        ("bst", "RDG", "PAD", {"time": "2027-03-29T06:00:00Z", "numItineraries": "3"}),
    ]
    for name, a, b, extra in cases:
        code, js = plan({"fromPlace": ll(a), "toPlace": ll(b), **extra})
        check(name + ": HTTP 200", code == 200, str(code))
        if code == 200 and js:
            shape(js, a, b, name)
            rec[name] = trim(js)
            queries[name] = {"from": a, "to": b, **extra}
    if "direct" in rec:
        nxt = rec["direct"].get("nextPageCursor")
        check("paging: cursors present", bool(nxt and rec["direct"].get("previousPageCursor")))
        if nxt:
            code, js = plan({"fromPlace": ll("RDG"), "toPlace": ll("PAD"), "time": day + "T08:00:00Z", "numItineraries": "4", "pageCursor": nxt})
            ok = code == 200 and js and js["itineraries"] and parse(js["itineraries"][0]["startTime"]) > parse(rec["direct"]["itineraries"][-1]["startTime"])
            check("paging: next page starts later", bool(ok))
            if ok:
                rec["direct_next"] = trim(js)
                queries["direct_next"] = {"from": "RDG", "to": "PAD", "time": day + "T08:00:00Z", "numItineraries": "4", "pageCursor": nxt}
    code, js = plan({"fromPlace": ll("RDG"), "toPlace": ll("PAD"), "time": far + "T08:00:00Z", "numItineraries": "2"})
    check("beyond timetable horizon: 200 with no itineraries", code == 200 and js is not None and js.get("itineraries") == [], f"{code} {far}")
    if js is not None:
        rec["beyond_horizon"] = trim(js)
        queries["beyond_horizon"] = {"from": "RDG", "to": "PAD", "time": far + "T08:00:00Z", "numItineraries": "2"}
    code, js = plan({"fromPlace": "nonsense", "toPlace": ll("PAD"), "time": day + "T08:00:00Z"})
    check("bad place: HTTP error status", code >= 400, str(code))
    code, js = plan({"toPlace": ll("PAD"), "time": day + "T08:00:00Z"})
    check("missing fromPlace: HTTP 400", code == 400, str(code))
    if mode == "record":
        os.makedirs(OUT, exist_ok=True)
        for k, v in rec.items():
            with open(os.path.join(OUT, f"motis-plan-{k.replace('_', '-')}.json"), "w") as f:
                json.dump(v, f, indent=1, sort_keys=True)
        fixed = {"maxPreTransitTime": "60", "maxPostTransitTime": "60", "transitModes": "RAIL", "detailedTransfers": "false"}
        with open(os.path.join(OUT, "manifest.json"), "w") as f:
            json.dump({"baseUrl": BASE, "fixedParams": fixed,
                       "note": "from/to are CRS codes; the request uses their lat,lon from data/stations.json",
                       "files": {f"motis-plan-{k.replace('_', '-')}.json": q for k, q in queries.items()}}, f, indent=1, sort_keys=True)
        print(f"wrote {len(rec)} fixtures to {os.path.relpath(OUT, ROOT)}")
    print("RESULT:", "FAIL" if FAILS else "PASS", f"({len(FAILS)} failed)")
    sys.exit(1 if FAILS else 0)


main()
