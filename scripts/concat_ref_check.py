#!/usr/bin/env python3
"""Check that every `$$molt_concat_*` call in a built artifact resolves.

R8 can inline a caller into another class and then drop the private synthetic
concat helper, leaving the inlined copy with a dangling reference. At runtime
that is a NoSuchMethodError (it crashed the member-points page), and nothing at
build time reports it.

Usage:
    scripts/concat_ref_check.py --apk <path.apk> [--dexdump <path>]
    scripts/concat_ref_check.py --dex-dir <dir> [--dexdump <path>]
    scripts/concat_ref_check.py --self-test

Exit codes: 0 = all calls resolve, 1 = dangling reference found, 2 = bad usage,
3 = dexdump not available (skip).
"""

from __future__ import annotations

import argparse
import glob
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

CALL_RE = re.compile(r"L([^;]+);\.(\$\$molt_concat_[^:(]+):")
NAME_RE = re.compile(r"\s+name\s+: '(\$\$molt_concat_[^']+)'")
CLASS_RE = re.compile(r"Class descriptor\s+: 'L([^;]+);'")


def parse(dump: str) -> tuple[set[tuple[str, str]], list[tuple[str, str]]]:
    defined: set[tuple[str, str]] = set()
    called: list[tuple[str, str]] = []
    current = None
    for line in dump.splitlines():
        match = CLASS_RE.search(line)
        if match:
            current = match.group(1)
            continue
        match = NAME_RE.search(line)
        if match and current:
            defined.add((current, match.group(1)))
        if "invoke-" in line and "molt_concat" in line:
            match = CALL_RE.search(line)
            if match:
                called.append((match.group(1), match.group(2)))
    return defined, called


def dangling(dump: str) -> list[tuple[str, str]]:
    defined, called = parse(dump)
    return [call for call in called if call not in defined]


def find_dexdump(explicit: str | None) -> str | None:
    if explicit:
        return explicit if os.path.isfile(explicit) else None
    for base in (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT")):
        if not base:
            continue
        candidates = sorted(glob.glob(os.path.join(base, "build-tools", "*", "dexdump")))
        if candidates:
            return candidates[-1]
    return shutil.which("dexdump")


def dex_files(apk: str | None, dex_dir: str | None) -> list[str]:
    if dex_dir:
        return sorted(glob.glob(os.path.join(dex_dir, "classes*.dex")))
    assert apk is not None
    target = tempfile.mkdtemp(prefix="molt-concat-")
    with zipfile.ZipFile(apk) as archive:
        for name in archive.namelist():
            if name.startswith("classes") and name.endswith(".dex"):
                archive.extract(name, target)
    return sorted(glob.glob(os.path.join(target, "classes*.dex")))


def dump(dexdump: str, dex: str) -> str:
    # dexdump 会把 dex 里的原始字节串打印出来，不保证是合法 UTF-8。
    result = subprocess.run([dexdump, "-d", dex], capture_output=True)
    return result.stdout.decode("utf-8", "replace")


SELF_TEST_WITH_DEFINITION = """
Class descriptor  : 'Lqa;'
  Direct methods    -
      name          : '$$molt_concat_ab_0'
      type          : '(Ljava/lang/String;)Ljava/lang/String;'
Class descriptor  : 'Lqb;'
      name          : 'm'
      type          : '()V'
b0004: 7120 0000 0000                         |0004: invoke-static {v0}, Lqa;.$$molt_concat_ab_0:(Ljava/lang/String;)Ljava/lang/String; // method@0000
"""

SELF_TEST_DANGLING = """
Class descriptor  : 'Lqc;'
      name          : 'm'
      type          : '()V'
c0004: 7120 0000 0000                         |0004: invoke-static {v0}, Lqc;.$$molt_concat_ab_0:(Ljava/lang/String;)Ljava/lang/String; // method@0000
"""


def self_test() -> int:
    assert dangling(SELF_TEST_WITH_DEFINITION) == [], dangling(SELF_TEST_WITH_DEFINITION)
    assert dangling(SELF_TEST_DANGLING) == [("qc", "$$molt_concat_ab_0")], dangling(SELF_TEST_DANGLING)
    print("concat reference check self-test: ok")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk")
    parser.add_argument("--dex-dir")
    parser.add_argument("--dexdump")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()

    if args.self_test:
        return self_test()
    if not args.apk and not args.dex_dir:
        parser.print_help()
        return 2
    dexdump = find_dexdump(args.dexdump)
    if not dexdump:
        print("dexdump not found; skipping concat reference check", file=sys.stderr)
        return 3
    total_calls = 0
    problems: list[tuple[str, str, str]] = []
    for dex in dex_files(args.apk, args.dex_dir):
        defined, called = parse(dump(dexdump, dex))
        total_calls += len(called)
        problems += [(os.path.basename(dex), owner, name) for owner, name in called if (owner, name) not in defined]
    print(f"concat helpers: {total_calls} call sites scanned, {len(problems)} dangling")
    for dex, owner, name in problems[:10]:
        print(f"  {dex}: L{owner};.{name}")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
