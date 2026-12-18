#!/usr/bin/env python3
"""Artifact size budget for the sample APK (coverage/size CI gate, size half).

Reads the APK size and the sum of uncompressed classes*.dex sizes, compares them with
scripts/artifact-budget.json, and fails when a metric grows past the tolerance.

Usage:
    scripts/artifact_budget.py --apk <path> [--check|--update]
    scripts/artifact_budget.py --self-test

The baseline is intentionally a checked-in file: updating it is a visible review step.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import zipfile

BASELINE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "artifact-budget.json")
TOLERANCE_PERCENT = 3.0


def measure(apk: str) -> dict:
    apk_bytes = os.path.getsize(apk)
    dex_bytes = 0
    with zipfile.ZipFile(apk) as archive:
        for info in archive.infolist():
            name = info.filename
            if name.startswith("classes") and name.endswith(".dex"):
                dex_bytes += info.file_size
    return {"apkBytes": apk_bytes, "dexBytes": dex_bytes}


def compare(current: dict, baseline: dict, tolerance: float = TOLERANCE_PERCENT) -> list:
    problems = []
    for key, label in (("apkBytes", "APK"), ("dexBytes", "DEX")):
        base = baseline.get(key)
        now = current.get(key, 0)
        if not base:
            problems.append(f"{label}: missing baseline")
            continue
        limit = int(base * (1 + tolerance / 100.0))
        if now > limit:
            problems.append(
                f"{label}: {now} B > baseline {base} B + {tolerance:.1f}% (limit {limit} B)"
            )
    return problems


def self_test() -> int:
    baseline = {"apkBytes": 1000, "dexBytes": 500}
    assert compare({"apkBytes": 1030, "dexBytes": 515}, baseline) == []
    assert len(compare({"apkBytes": 1031, "dexBytes": 515}, baseline)) == 1
    assert len(compare({"apkBytes": 1000, "dexBytes": 516}, baseline)) == 1
    assert len(compare({"apkBytes": 2000, "dexBytes": 1000}, baseline)) == 2
    print("artifact_budget self-test: OK")
    return 0


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--apk")
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--update", action="store_true")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args(argv)

    if args.self_test:
        return self_test()
    if not args.apk or not os.path.isfile(args.apk):
        print("missing --apk <file>", file=sys.stderr)
        return 2

    current = measure(args.apk)
    if args.update:
        with open(BASELINE, "w", encoding="utf-8") as stream:
            json.dump(current, stream, indent=2, sort_keys=True)
            stream.write("\n")
        print(f"artifact budget updated: {current}")
        return 0

    try:
        with open(BASELINE, encoding="utf-8") as stream:
            baseline = json.load(stream)
    except OSError as error:
        print(f"cannot read baseline: {error}", file=sys.stderr)
        return 2

    problems = compare(current, baseline)
    if problems:
        for problem in problems:
            print(f"SIZE BUDGET FAILED: {problem}", file=sys.stderr)
        print("update deliberately with --update and review the diff", file=sys.stderr)
        return 1
    print(
        f"size budget ok: APK {current['apkBytes']} B (baseline {baseline['apkBytes']}), "
        f"DEX {current['dexBytes']} B (baseline {baseline['dexBytes']})"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
