"""Copy data/map/*.json into each app bundle; --check fails if a copy is out of date."""
import argparse
import shutil
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SOURCE_DIR = REPO / "data" / "map"
NAMES = ["trainalarm-dark.json", "trainalarm-light.json"]
TARGET_DIRS = [
    REPO / "ios" / "Sources" / "TrainAlarm" / "Resources" / "Map",
    REPO / "android" / "app" / "src" / "main" / "assets" / "map",
]


def pairs(source_dir=SOURCE_DIR, target_dirs=TARGET_DIRS, names=NAMES):
    return [(source_dir / n, d / n) for d in target_dirs for n in names]


def sync(source_dir=SOURCE_DIR, target_dirs=TARGET_DIRS, names=NAMES):
    for source, target in pairs(source_dir, target_dirs, names):
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, target)


def check(source_dir=SOURCE_DIR, target_dirs=TARGET_DIRS, names=NAMES):
    """Return the targets that are missing or differ from the source."""
    return [t for s, t in pairs(source_dir, target_dirs, names)
            if not t.exists() or t.read_bytes() != s.read_bytes()]


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--check", action="store_true", help="exit 1 if any bundled copy is stale")
    args = ap.parse_args(argv)
    if args.check:
        stale = check()
        for t in stale:
            print(f"out of date: {t.relative_to(REPO)}", file=sys.stderr)
        return 1 if stale else 0
    sync()
    for _, t in pairs():
        print(f"synced {t.relative_to(REPO)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
