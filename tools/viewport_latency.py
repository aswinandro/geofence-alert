"""Measures GET /api/v1/assets (the map viewport query) as a client sees it.

    OPERATOR_PASSWORD=... python tools/viewport_latency.py [--base-url http://localhost:8080]
        [--username op01] [--requests 2000] [--concurrency 4]

It reads every current position once, then builds viewports that match 1,000, 500 and 100
assets (windows of consecutive longitudes, one of them across the 180° meridian when assets
are there), asks for them in random order and prints p50 / p95 / p99 / max per size. Only the
standard library; no external calls (the base URL is the only host contacted).
"""
import argparse
import json
import os
import random
import statistics
import threading
import time
import urllib.request


def request(base, path, token=None, body=None):
    req = urllib.request.Request(base + path, method="POST" if body else "GET")
    req.add_header("Accept", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    if body:
        req.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(req, json.dumps(body).encode() if body else None, timeout=30) as r:
        return json.loads(r.read())


def boxes_for(assets, size):
    """Viewports holding `size` assets: consecutive longitudes (0..360, so windows may cross 180)."""
    lons = sorted(((a["lon"] + 360) % 360, a["lat"]) for a in assets)
    out = []
    step = max(1, len(lons) // 8)
    for start in range(0, len(lons) - size + 1, step):
        window = lons[start:start + size]
        lo, hi = window[0][0], window[-1][0]
        min_lat = min(p[1] for p in window) - 0.001
        max_lat = max(p[1] for p in window) + 0.001
        to180 = lambda x: x - 360 if x > 180 else x
        out.append(f"{to180(lo) - 1e-6:.6f},{min_lat:.6f},{to180(hi) + 1e-6:.6f},{max_lat:.6f}")
    return out


def pct(values, p):
    values = sorted(values)
    return values[min(len(values) - 1, int(round(p / 100 * len(values) + 0.5)) - 1)]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base-url", default="http://localhost:8080")
    ap.add_argument("--username", default="op01")
    ap.add_argument("--requests", type=int, default=2000)
    ap.add_argument("--concurrency", type=int, default=4)
    args = ap.parse_args()
    password = os.environ.get("OPERATOR_PASSWORD")
    if not password:
        raise SystemExit("set OPERATOR_PASSWORD")
    token = request(args.base_url, "/api/v1/auth/login", body={"username": args.username, "password": password})["accessToken"]
    assets = request(args.base_url, "/api/v1/assets?bbox=-180,-90,180,90&limit=5000", token)["items"]
    print(f"{len(assets)} assets with a position")

    plan = []
    for size in (1000, 500, 100):
        if len(assets) >= size:
            boxes = boxes_for(assets, size)
            plan += [(size, b) for b in boxes]
    work = [random.choice(plan) for _ in range(args.requests)]
    timings = {size: [] for size, _ in plan}
    matched = {size: [] for size, _ in plan}
    failures = []
    lock = threading.Lock()

    def run(chunk):
        for size, bbox in chunk:
            t0 = time.perf_counter()
            try:
                body = request(args.base_url, f"/api/v1/assets?bbox={bbox}&limit=1000", token)
            except Exception as e:  # counted, never hidden
                with lock:
                    failures.append(repr(e))
                continue
            ms = (time.perf_counter() - t0) * 1000
            with lock:
                timings[size].append(ms)
                matched[size].append(len(body["items"]))

    # warm-up, not counted
    for size, bbox in plan[:10]:
        request(args.base_url, f"/api/v1/assets?bbox={bbox}&limit=1000", token)
    threads = [threading.Thread(target=run, args=(work[i::args.concurrency],)) for i in range(args.concurrency)]
    t0 = time.perf_counter()
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    elapsed = time.perf_counter() - t0

    print(f"{args.requests} requests, {args.concurrency} concurrent, {elapsed:.1f} s, {len(failures)} failed")
    print(f"{'assets in box':>14} {'requests':>9} {'p50 ms':>8} {'p95 ms':>8} {'p99 ms':>8} {'max ms':>8}")
    for size in sorted(timings, reverse=True):
        t = timings[size]
        if t:
            print(f"{statistics.median(matched[size]):>14.0f} {len(t):>9} {statistics.median(t):>8.1f} "
                  f"{pct(t, 95):>8.1f} {pct(t, 99):>8.1f} {max(t):>8.1f}")
    for f in failures[:5]:
        print("  FAIL", f)


if __name__ == "__main__":
    main()
