import tempfile
import unittest
from pathlib import Path

import sync_styles as ss

NAMES = ["a.json", "b.json"]


class SyncTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        self.source = root / "data" / "map"
        self.source.mkdir(parents=True)
        for n in NAMES:
            (self.source / n).write_text('{"version": 8}\n')
        self.dirs = [root / "ios" / "Map", root / "android" / "map"]
        self.targets = [d / n for d in self.dirs for n in NAMES]

    def test_sync_copies_bytes_and_creates_folders(self):
        ss.sync(self.source, self.dirs, NAMES)
        for t in self.targets:
            self.assertEqual(t.read_bytes(), (self.source / t.name).read_bytes())

    def test_check_is_empty_after_sync(self):
        ss.sync(self.source, self.dirs, NAMES)
        self.assertEqual(ss.check(self.source, self.dirs, NAMES), [])

    def test_check_reports_missing_and_stale_copies(self):
        ss.sync(self.source, self.dirs, NAMES)
        self.targets[0].write_text("stale")
        self.targets[3].unlink()
        self.assertEqual(ss.check(self.source, self.dirs, NAMES), [self.targets[0], self.targets[3]])

    def test_real_canonical_styles_exist_and_are_valid_json(self):
        import json
        for n in ss.NAMES:
            self.assertEqual(json.loads((ss.SOURCE_DIR / n).read_text())["version"], 8)


if __name__ == "__main__":
    unittest.main()
