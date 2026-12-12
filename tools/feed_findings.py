"""Counts what is unusual or wrong in a position feed (NDJSON, optionally gzipped).

    python tools/feed_findings.py path/to/feed.ndjson.gz

Read-only and independent of the backend: it re-states the rules in plain Python so its counts
can be compared with what the system accepted and rejected (README, Data findings). It makes no
network calls.
"""
import collections
import gzip
import json
import math
import re
import sys
from datetime import datetime, timezone

ASSET_ID = re.compile(r"^[A-Z0-9][A-Z0-9-]{2,31}$")
ISO = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?(Z|[+-]\d{2}:\d{2})$")
REQUIRED = ("reportId", "assetId", "observedAt", "lat", "lon")
KNOWN = set(REQUIRED) | {"kind", "speedKn", "headingDeg", "source"}
NOW = datetime.now(timezone.utc)


def parse_time(value):
    if not isinstance(value, str) or not ISO.match(value):
        return None
    try:
        return datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None


def distance_nm(a, b):
    """Great-circle distance in nautical miles."""
    lat1, lon1, lat2, lon2 = map(math.radians, (a[0], a[1], b[0], b[1]))
    h = math.sin((lat2 - lat1) / 2) ** 2 + math.cos(lat1) * math.cos(lat2) * math.sin((lon2 - lon1) / 2) ** 2
    return 2 * 3440.065 * math.asin(min(1.0, math.sqrt(h)))


def main(path):
    opener = gzip.open if path.endswith(".gz") else open
    c = collections.Counter()
    examples = collections.defaultdict(list)
    first_by_id = {}
    by_asset_time = collections.defaultdict(set)
    current = {}           # assetId -> (observedAt, reportId) of the newest so far, in file order
    points = collections.defaultdict(list)
    sources = collections.Counter()

    def note(kind, sample):
        c[kind] += 1
        if len(examples[kind]) < 3:
            examples[kind].append(sample[:90])

    with opener(path, "rt", encoding="utf-8", errors="replace") as f:
        for raw in f:
            c["lines"] += 1
            line = raw.rstrip("\n")
            try:
                obj = json.loads(line)
            except ValueError:
                note("rejected: not valid JSON (e.g. truncated)", line)
                continue
            if not isinstance(obj, dict):
                note("rejected: JSON but not an object", line)
                continue
            missing = [k for k in REQUIRED if obj.get(k) in (None, "")]
            if missing:
                note("rejected: required field missing", line)
                continue
            lat, lon = obj["lat"], obj["lon"]
            if not all(isinstance(v, (int, float)) and not isinstance(v, bool) for v in (lat, lon)):
                note("rejected: coordinate not a number", line)
                continue
            if not (-90 <= lat <= 90 and -180 <= lon <= 180):
                note("rejected: coordinate out of range", line)
                continue
            t = parse_time(obj["observedAt"])
            if t is None:
                note("rejected: observedAt not an ISO-8601 instant", line)
                continue
            if (t - NOW).total_seconds() > 300:
                note("rejected: observedAt in the future", line)
                continue
            if not isinstance(obj["assetId"], str) or not ASSET_ID.match(obj["assetId"]):
                note("rejected: assetId not allowed", line)
                continue

            rid, asset = obj["reportId"], obj["assetId"]
            if rid in first_by_id:
                note("duplicate reportId", rid)
                if first_by_id[rid] != (asset, obj["observedAt"], lat, lon):
                    note("duplicate reportId with different content", line)
                continue
            first_by_id[rid] = (asset, obj["observedAt"], lat, lon)
            c["accepted"] += 1

            # Accepted but notable.
            if not obj["observedAt"].endswith("Z"):
                note("accepted: observedAt with an offset (stored as UTC)", obj["observedAt"])
            if t.year < 2000:
                note("accepted: observedAt before 2000 (late, never current)", obj["observedAt"])
            if lat == 0 and lon == 0:
                note("accepted: position (0, 0)", line)
            heading, speed = obj.get("headingDeg"), obj.get("speedKn")
            if isinstance(heading, (int, float)) and not 0 <= heading < 360:
                note("accepted: headingDeg outside 0..<360 (normalised)", str(heading))
            if isinstance(speed, (int, float)) and speed < 0:
                note("accepted: negative speedKn (stored as sent)", str(speed))
            if set(obj) - KNOWN:
                note("accepted: unknown extra fields (ignored)", ",".join(sorted(set(obj) - KNOWN)))
            src = obj.get("source")
            sources[src.split("-")[0] if isinstance(src, str) else "(none)"] += 1
            key = (asset, t)
            if by_asset_time[key]:
                note("accepted: same asset and observedAt, another reportId (tie-break)", f"{asset} {t}")
            by_asset_time[key].add(rid)
            newest = current.get(asset)
            if newest is not None and (t, rid) < newest:
                c["accepted: late (older than the asset's newest so far)"] += 1
            else:
                current[asset] = (t, rid)
            points[asset].append((t, lat, lon))

    for asset, pts in points.items():
        pts.sort()
        for (t1, la1, lo1), (t2, la2, lo2) in zip(pts, pts[1:]):
            hours = (t2 - t1).total_seconds() / 3600
            if hours > 0 and distance_nm((la1, lo1), (la2, lo2)) / hours > 1000:
                c["accepted: jump faster than 1,000 kn between consecutive reports"] += 1

    c["assets"] = len(current)
    for k in sorted(c, key=lambda k: (not k.startswith(("lines", "accepted", "assets")), k)):
        print(f"{c[k]:>9,}  {k}")
        for e in examples.get(k, []):
            print(f"{'':>11}e.g. {e}")
    print("source prefixes:", dict(sources.most_common()))


if __name__ == "__main__":
    main(sys.argv[1])
