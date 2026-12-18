#!/usr/bin/env python3
"""Fixed swipe measurement script for schedule week paging.

Runs N rounds of [3 right-swipes then 3 left-swipes] (or reversed depending on naming)
against the debug app on emulator-5580, collects gfxinfo frame stats, and reports
JSON summary: frames, janky %, P50/P90/P95/P99 frame duration, UI-thread (SyncQueued -
PerformTraversalsStart) median/P95.

Usage: measure_swipe.py <label> <rounds> <out.json>
"""
import json
import re
import subprocess
import sys
import time

ADB = ["adb", "-s", "emulator-5580"]
PKG = "com.hehe.mingda.debug"
# Swipes start in grid area (y=1300), well below header row.
RIGHT_TO_LEFT = ("900", "1300", "150", "1300")   # finger moves left => next week
LEFT_TO_RIGHT = ("150", "1300", "900", "1300")   # finger moves right => previous week
SWIPE_MS = "220"
SETTLE_S = 0.75  # settle spring after swipe


def sh(*args):
    return subprocess.run(ADB + ["shell", *args], capture_output=True, text=True).stdout


def swipe(direction):
    x1, y1, x2, y2 = direction
    sh("input", "swipe", x1, y1, x2, y2, SWIPE_MS)


def parse_gfx(text):
    def num(pattern):
        m = re.search(pattern, text)
        return float(m.group(1)) if m else None

    out = {
        "total_frames": int(num(r"Total frames rendered: (\d+)") or 0),
        "janky_frames": int(num(r"Janky frames: (\d+)") or 0),
        "janky_pct": float(num(r"Janky frames: \d+ \(([\d.]+)%\)") or 0),
        "p50_ms": num(r"50th percentile: ([\d.]+)ms"),
        "p90_ms": num(r"90th percentile: ([\d.]+)ms"),
        "p95_ms": num(r"95th percentile: ([\d.]+)ms"),
        "p99_ms": num(r"99th percentile: ([\d.]+)ms"),
        "ui_thread_ms": [],
        "total_ms": [],
    }
    in_data = False
    header = None
    for line in text.splitlines():
        if line.strip() == "---PROFILEDATA---":
            in_data = not in_data
            header = None
            continue
        if not in_data:
            continue
        parts = line.rstrip(",").split(",")
        if header is None:
            header = parts
            continue
        if len(parts) <= header.index("SyncQueued"):
            continue
        try:
            idx = {k: i for i, k in enumerate(header)}
            sync_queued = int(parts[idx["SyncQueued"]])
            traverse = int(parts[idx["PerformTraversalsStart"]])
            completed = int(parts[idx["FrameCompleted"]])
            intended = int(parts[idx["IntendedVsync"]])
            if traverse > 0 and completed > traverse:
                out["ui_thread_ms"].append((sync_queued - traverse) / 1e6)
                out["total_ms"].append((completed - intended) / 1e6)
        except (ValueError, KeyError):
            pass
    return out


def percentile(values, p):
    if not values:
        return None
    s = sorted(values)
    k = max(0, min(len(s) - 1, int(round((len(s) - 1) * p / 100.0))))
    return round(s[k], 2)


def main():
    label, rounds, out_path = sys.argv[1], int(sys.argv[2]), sys.argv[3]
    # make sure app is resumed and idle-settled on schedule tab
    sh("dumpsys", "gfxinfo", PKG, "reset")
    time.sleep(0.2)
    for r in range(rounds):
        for _ in range(3):
            swipe(RIGHT_TO_LEFT)
            time.sleep(SETTLE_S)
        for _ in range(3):
            swipe(LEFT_TO_RIGHT)
            time.sleep(SETTLE_S)
        time.sleep(0.4)
    # wait for last settle frame
    time.sleep(1.0)
    raw = sh("dumpsys", "gfxinfo", PKG, "framestats")
    parsed = parse_gfx(raw)
    ui = parsed["ui_thread_ms"]
    summary = {
        "label": label,
        "rounds": rounds,
        "swipes_per_round": 6,
        "total_frames": parsed["total_frames"],
        "janky_frames": parsed["janky_frames"],
        "janky_pct": parsed["janky_pct"],
        "p50_ms": parsed["p50_ms"],
        "p90_ms": parsed["p90_ms"],
        "p95_ms": parsed["p95_ms"],
        "p99_ms": parsed["p99_ms"],
        "ui_thread_median_ms": percentile(ui, 50),
        "ui_thread_p95_ms": percentile(ui, 95),
        "ui_thread_samples": len(ui),
        "frame_samples": len(parsed["total_ms"]),
    }
    with open(out_path, "w") as f:
        json.dump(summary, f, indent=2)
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    main()
