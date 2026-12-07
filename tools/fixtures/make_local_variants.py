"""Write offset-less copies (every trailing Z removed from a timestamp) of two existing synthetic fixtures, to both platforms.
Usage: python3 -I tools/fixtures/make_local_variants.py <ios fixtures dir> <android fixtures dir>"""
import os
import re
import sys

sources = ("gb-nr-service-cancelled", "gb-nr-service-destination-dropped")
ios_dir, android_dir = sys.argv[1:3]
stamp = re.compile(r"(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?)Z")
for name in sources:
    local = stamp.sub(r"\1", open(os.path.join(ios_dir, name + ".json")).read())
    for folder in (ios_dir, android_dir):
        with open(os.path.join(folder, name + "-local.json"), "w") as f:
            f.write(local)
