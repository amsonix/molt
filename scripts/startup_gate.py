#!/usr/bin/env python3
"""Cold-start gate for a device build.

Measures the launcher activity's cold start with `adb shell am start -W` and compares the
median `TotalTime` against a checked-in baseline, failing on a regression above the
tolerance (the 1.8.0 acceptance bar is 5%).

Usage:
    scripts/startup_gate.py --package <pkg> [--serial <adb-serial>] [--runs 3]
                            [--baseline scripts/startup-baseline.json] [--check|--update]
    scripts/startup_gate.py --self-test

Exit codes: 0 = within tolerance (or baseline written), 1 = regression, 2 = bad usage,
3 = device/measurement error, 4 = no baseline yet.
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import statistics
import subprocess
import sys

BASELINE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "startup-baseline.json")
TOLERANCE_PERCENT = 5.0


def parse_total_time(output: str) -> int | None:
    for line in output.splitlines():
        stripped = line.strip()
        if stripped.startswith("TotalTime:"):
            try:
                return int(stripped.split(":", 1)[1].strip())
            except ValueError:
                return None
    return None


def median_start(times: list[int]) -> float:
    return float(statistics.median(times))


def compare(current_ms: float, baseline_ms: float, tolerance: float = TOLERANCE_PERCENT) -> list[str]:
    if not baseline_ms:
        return ["baseline: missing"]
    limit = baseline_ms * (1 + tolerance / 100.0)
    if current_ms > limit:
        return [
            f"cold start {current_ms:.0f} ms > baseline {baseline_ms:.0f} ms + {tolerance:.1f}% "
            f"(limit {limit:.0f} ms)"
        ]
    return []


def load_baseline(path: str, package: str) -> float | None:
    try:
        with open(path, encoding="utf-8") as handle:
            data = json.load(handle)
    except (OSError, ValueError):
        return None
    entry = data.get(package)
    if isinstance(entry, dict):
        value = entry.get("coldStartMs")
        return float(value) if value else None
    return None


def save_baseline(path: str, package: str, cold_start_ms: float) -> None:
    data = {}
    if os.path.exists(path):
        try:
            with open(path, encoding="utf-8") as handle:
                data = json.load(handle)
        except (OSError, ValueError):
            data = {}
    data[package] = {"coldStartMs": int(round(cold_start_ms))}
    with open(path, "w", encoding="utf-8") as handle:
        json.dump(data, handle, indent=2, sort_keys=True)
        handle.write("\n")


def find_adb() -> str | None:
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if sdk:
        candidate = os.path.join(sdk, "platform-tools", "adb")
        if os.path.isfile(candidate):
            return candidate
    return shutil.which("adb")


def run_adb(adb: str, serial: str | None, args: list[str]) -> subprocess.CompletedProcess:
    command = [adb] + (["-s", serial] if serial else []) + args
    return subprocess.run(command, capture_output=True, text=True)


def measure(adb: str, serial: str | None, package: str, runs: int) -> list[int]:
    resolved = run_adb(adb, serial, ["shell", "cmd", "package", "resolve-activity", "--brief", package])
    activity = resolved.stdout.strip().splitlines()[-1].strip() if resolved.stdout.strip() else ""
    if "/" not in activity:
        raise SystemExit(f"could not resolve launcher activity for {package}: {resolved.stdout.strip()}")
    times: list[int] = []
    # Warm-up launch: right after install the first start may report no TotalTime
    # (dexopt/first-run work) and would otherwise pollute the median.
    run_adb(adb, serial, ["shell", "am", "force-stop", package])
    run_adb(adb, serial, ["shell", "am", "start", "-W", "-n", activity])
    for _ in range(runs):
        run_adb(adb, serial, ["shell", "am", "force-stop", package])
        started = run_adb(adb, serial, ["shell", "am", "start", "-W", "-n", activity])
        total = parse_total_time(started.stdout + started.stderr)
        if total is None:
            # One retry: am start -W omits TotalTime when the process was not torn down.
            run_adb(adb, serial, ["shell", "am", "force-stop", package])
            started = run_adb(adb, serial, ["shell", "am", "start", "-W", "-n", activity])
            total = parse_total_time(started.stdout + started.stderr)
        if total is None:
            raise SystemExit(f"could not parse TotalTime from: {started.stdout}{started.stderr}")
        times.append(total)
    return times


def self_test() -> int:
    output = "Starting: Intent { cmp=a/b }\nStatus: ok\nTotalTime: 342\nWaitTime: 360\n"
    assert parse_total_time(output) == 342
    assert parse_total_time("no timing here") is None
    assert median_start([100, 300, 200]) == 200.0
    assert compare(104, 100) == []
    assert compare(106, 100)
    assert compare(100, 0)
    print("startup gate self-test: ok")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--package")
    parser.add_argument("--serial")
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--baseline", default=BASELINE)
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--update", action="store_true")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()

    if args.self_test:
        return self_test()
    if not args.package or args.runs < 1:
        parser.print_help()
        return 2

    adb = find_adb()
    if not adb:
        print("adb not found", file=sys.stderr)
        return 3
    times = measure(adb, args.serial, args.package, args.runs)
    cold = median_start(times)
    print(f"{args.package}: runs={times} median={cold:.0f} ms")

    if args.update:
        save_baseline(args.baseline, args.package, cold)
        print(f"baseline written to {args.baseline}")
        return 0

    baseline = load_baseline(args.baseline, args.package)
    if baseline is None:
        print(f"no baseline for {args.package} in {args.baseline}; run with --update", file=sys.stderr)
        return 4
    problems = compare(cold, baseline)
    for problem in problems:
        print(problem, file=sys.stderr)
    if problems:
        return 1
    print(f"cold start within {TOLERANCE_PERCENT:.1f}% of baseline")
    return 0


if __name__ == "__main__":
    sys.exit(main())
