#!/usr/bin/env python3
"""Aggregate DEX flatten attempt/success/skip/failure buckets from Molt build logs.

The plugin logs one line per rewritten DEX:

    molt: DEX flatten 尝试=... 成功=... 分区派发=... 跳过={...} 失败={...}

Skip/failure bucket names may contain commas (for example
``exception:IllegalArgumentException:Invalid register: v16. Must be between v0 and v15, inclusive.``),
so the parser matches ``name=count`` pairs by their trailing delimiter instead of splitting on commas.

Usage:
    scripts/flatten_report.py build.log [another.log ...]
    scripts/flatten_report.py --json build.log
    scripts/flatten_report.py --top 20 build.log
    scripts/flatten_report.py --self-test

Exit codes: 0 = parsed at least one line, 1 = no flatten line found, 2 = bad usage.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from collections import Counter

LINE_RE = re.compile(
    r"DEX flatten 尝试=(\d+) 成功=(\d+) 分区派发=(\d+) 跳过=\{(.*?)\} 失败=\{(.*?)\}"
)
PAIR_RE = re.compile(r"(?:, )?([^=]+?)=(\d+)(?=, |$)")


def parse_pairs(body: str) -> Counter:
    pairs = Counter()
    for name, count in PAIR_RE.findall(body):
        pairs[name.strip()] += int(count)
    return pairs


def aggregate(text: str) -> dict:
    attempted = success = partitioned = 0
    skipped: Counter = Counter()
    failed: Counter = Counter()
    lines = 0
    for match in LINE_RE.finditer(text):
        lines += 1
        attempted += int(match.group(1))
        success += int(match.group(2))
        partitioned += int(match.group(3))
        skipped += parse_pairs(match.group(4))
        failed += parse_pairs(match.group(5))
    bucket_total = sum(skipped.values()) + sum(failed.values())
    return {
        "lines": lines,
        "attempted": attempted,
        "success": success,
        "partitioned": partitioned,
        "skipped": dict(skipped),
        "failed": dict(failed),
        "bucketTotal": bucket_total,
        # success + skip + fail should equal attempted; a mismatch means the parser or the
        # log format lost a bucket, so the report must not be trusted silently.
        "consistent": success + bucket_total == attempted,
    }


def print_report(data: dict, top: int) -> None:
    print(f"flatten lines: {data['lines']}")
    print(f"attempted: {data['attempted']}  success: {data['success']}  partitioned: {data['partitioned']}")
    if data["attempted"]:
        print(f"success ratio: {data['success'] / data['attempted'] * 100:.2f}%")
    state = "consistent" if data["consistent"] else "MISMATCH"
    print(f"success + skipped + failed = {data['success'] + data['bucketTotal']} vs attempted "
          f"{data['attempted']} ({state})")
    for title, key in (("skipped", "skipped"), ("failed", "failed")):
        buckets = sorted(data[key].items(), key=lambda kv: (-kv[1], kv[0]))
        total = sum(count for _, count in buckets)
        print(f"\n{title} (total {total}, {len(buckets)} buckets):")
        for name, count in buckets[:top]:
            print(f"  {count:>8}  {name}")
        if len(buckets) > top:
            print(f"  ... {len(buckets) - top} more buckets")


SELF_TEST_LOG = """
molt: DEX flatten 尝试=10 成功=4 分区派发=2 跳过={single-block=3, type-conflict:family-mix=2} 失败={exception:IllegalArgumentException:Invalid register: v16. Must be between v0 and v15, inclusive.=1}
molt: DEX flatten 尝试=5 成功=1 分区派发=0 跳过={single-block=1} 失败={too-many-blocks=3}
not a flatten line
"""


def self_test() -> int:
    data = aggregate(SELF_TEST_LOG)
    assert data["lines"] == 2, data
    assert data["attempted"] == 15, data
    assert data["success"] == 5, data
    assert data["partitioned"] == 2, data
    assert data["skipped"]["single-block"] == 4, data
    assert data["skipped"]["type-conflict:family-mix"] == 2, data
    assert data["failed"]["too-many-blocks"] == 3, data
    assert data["bucketTotal"] == 10, data
    assert data["consistent"] is True, data
    assert data["failed"][
        "exception:IllegalArgumentException:Invalid register: v16. Must be between v0 and v15, inclusive."
    ] == 1, data
    assert aggregate("no flatten here")["lines"] == 0
    print("flatten_report self-test: OK")
    return 0


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("logs", nargs="*", help="build log files (default: stdin)")
    parser.add_argument("--json", action="store_true", help="emit machine-readable JSON")
    parser.add_argument("--top", type=int, default=15, help="buckets to print per section (default 15)")
    parser.add_argument("--self-test", action="store_true", help="run the embedded parser checks")
    args = parser.parse_args(argv)

    if args.self_test:
        return self_test()

    if args.logs:
        chunks = []
        for path in args.logs:
            try:
                with open(path, encoding="utf-8", errors="replace") as stream:
                    chunks.append(stream.read())
            except OSError as error:
                print(f"cannot read {path}: {error}", file=sys.stderr)
                return 2
        text = "\n".join(chunks)
    else:
        text = sys.stdin.read()

    data = aggregate(text)
    if data["lines"] == 0:
        print("no DEX flatten line found", file=sys.stderr)
        return 1
    if args.json:
        print(json.dumps(data, ensure_ascii=False, indent=2, sort_keys=True))
    else:
        print_report(data, args.top)
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
