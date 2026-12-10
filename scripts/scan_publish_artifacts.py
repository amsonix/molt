#!/usr/bin/env python3
"""Scan publish artifacts for sensitive identifiers before they reach a registry.

Why this exists: Maven Central releases are **permanent**. A source comment that
contains a real client's application id ships inside `*-sources.jar` and cannot
be retracted afterwards. This gate fails the build instead.

Pattern sources, in order (all are unioned):

  1. Built-in structural rules (below) — always on. They catch leak *shapes*
     (absolute home paths, private IPv4, secret-looking literals) without
     hardcoding anybody's identifiers.
  2. `MOLT_SENSITIVE_PATTERNS` env var — newline-separated regexes, meant for CI
     secrets (never commit these).
  3. `--patterns FILE` — a local, git-ignored file with the same format.

Nothing sensitive is stored in the repository: the repo only knows the *shape*
rules. Real identifiers must be injected through (2) or (3).

Usage:
    scan-publish-artifacts.py [--patterns FILE] [--require-patterns] \\
        [--scan-messages] TARGET...

TARGET may be a .jar/.aar/.apk/.aab/.zip (scanned entry by entry), a .class file,
or a directory (scanned recursively for the above).

Exit codes: 0 clean, 1 findings, 2 usage/setup error.
"""

from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
import zipfile

# Structural rules only — never put a real project identifier here.
# Keep them narrow: a gate that cries wolf gets disabled.
# CI runner homes (`/home/runner`, `/Users/runner`) are public and carry no
# information — excluding them keeps the gate from crying wolf, which is how
# gates get disabled.
BUILTIN_PATTERNS: list[tuple[str, str]] = [
    (r"/Users/(?!runner/)[A-Za-z0-9._-]+/", "absolute macOS home path"),
    (r"/home/(?!runner/)[A-Za-z0-9._-]+/", "absolute Linux home path"),
    (r"\b10\.\d{1,3}\.\d{1,3}\.\d{1,3}\b", "private IPv4 (10/8)"),
    (r"\b192\.168\.\d{1,3}\.\d{1,3}\b", "private IPv4 (192.168/16)"),
    (r"\b172\.(?:1[6-9]|2\d|3[01])\.\d{1,3}\.\d{1,3}\b", "private IPv4 (172.16/12)"),
    (r"\bAKIA[0-9A-Z]{16}\b", "AWS access key id"),
    (r"\bgh[pousr]_[A-Za-z0-9]{30,}\b", "GitHub token"),
    (r"\bxox[baprs]-[A-Za-z0-9-]{10,}", "Slack token"),
]

# Text-ish entries are decoded for readable excerpts; binary entries are matched
# on raw bytes so a UTF-16/latin1 constant still hits.
MAX_EXCERPT = 160


def load_patterns(explicit_file: str | None, require: bool) -> tuple[list[tuple[str, str]], list[str]]:
    """Return (compiled_rules, sources). Rules are (regex, label) pairs."""
    rules: list[tuple[str, str]] = list(BUILTIN_PATTERNS)
    sources = ["builtin"]

    raw_lines: list[str] = []
    env = os.environ.get("MOLT_SENSITIVE_PATTERNS", "")
    if env.strip():
        raw_lines.extend(env.splitlines())
        sources.append("MOLT_SENSITIVE_PATTERNS")

    if explicit_file:
        if not os.path.isfile(explicit_file):
            print(f"error: patterns file not found: {explicit_file}", file=sys.stderr)
            sys.exit(2)
        with open(explicit_file, encoding="utf-8") as fh:
            raw_lines.extend(fh.read().splitlines())
        sources.append(explicit_file)

    injected = 0
    for line in raw_lines:
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        try:
            re.compile(line)
        except re.error as exc:
            print(f"error: invalid pattern {line!r}: {exc}", file=sys.stderr)
            sys.exit(2)
        rules.append((line, "injected"))
        injected += 1

    if injected == 0:
        msg = (
            "warning: no injected patterns configured "
            "(set MOLT_SENSITIVE_PATTERNS or pass --patterns FILE).\n"
            "         Only structural rules are active — a real project identifier "
            "would NOT be caught."
        )
        if require:
            print("error: --require-patterns was given but " + msg, file=sys.stderr)
            sys.exit(2)
        print(msg, file=sys.stderr)

    return rules, sources


def decode_for_excerpt(data: bytes) -> str | None:
    """Best-effort text view; None when the entry looks binary."""
    if data.count(b"\x00") > len(data) // 10:
        return None
    for enc in ("utf-8", "latin-1"):
        try:
            return data.decode(enc)
        except UnicodeDecodeError:
            continue
    return None


def excerpt(text: str, start: int, end: int) -> str:
    lo = max(0, start - 40)
    hi = min(len(text), end + 40)
    snippet = text[lo:hi].replace("\n", " ").replace("\r", " ")
    return snippet[:MAX_EXCERPT]


def scan_bytes(name: str, data: bytes, rules, findings: list[tuple[str, str, str, str]]):
    text = decode_for_excerpt(data)
    for pattern, label in rules:
        try:
            if text is not None:
                m = re.search(pattern, text)
                if m:
                    findings.append((name, label, pattern, excerpt(text, m.start(), m.end())))
                    continue
            # Fall back to raw bytes: catches UTF-16 and other encodings.
            m = re.search(pattern.encode("utf-8", "ignore"), data)
            if m:
                findings.append((name, label, pattern, "<binary match>"))
        except Exception:  # noqa: BLE001 - a bad rule must not crash the gate
            continue


def iter_targets(target: str):
    """Yield (display_name, bytes) for every scannable entry under `target`."""
    if os.path.isdir(target):
        for root, _dirs, files in os.walk(target):
            for f in sorted(files):
                if f.endswith((".jar", ".aar", ".apk", ".aab", ".zip", ".class")):
                    yield from iter_targets(os.path.join(root, f))
        return

    if not os.path.isfile(target):
        print(f"warning: target not found, skipping: {target}", file=sys.stderr)
        return

    if target.endswith((".jar", ".aar", ".apk", ".aab", ".zip")):
        try:
            with zipfile.ZipFile(target) as zf:
                for info in zf.infolist():
                    if info.is_dir():
                        continue
                    try:
                        data = zf.read(info)
                    except Exception:  # noqa: BLE001
                        continue
                    yield f"{os.path.basename(target)}!{info.filename}", data
        except zipfile.BadZipFile:
            print(f"warning: not a zip, skipping: {target}", file=sys.stderr)
        return

    with open(target, "rb") as fh:
        yield os.path.basename(target), fh.read()


def scan_commit_messages(rules, findings: list[tuple[str, str, str, str]]):
    """Commit messages are published too — an explicit 'I scrubbed X' is a signpost."""
    try:
        out = subprocess.run(
            ["git", "log", "--all", "--format=%H%x00%B%x00"],
            capture_output=True, text=True, check=False, timeout=120,
        ).stdout
    except Exception:  # noqa: BLE001
        return
    for chunk in out.split("\x00"):
        text = chunk.strip()
        if not text or re.fullmatch(r"[0-9a-f]{40}", text):
            continue
        for pattern, label in rules:
            try:
                m = re.search(pattern, text)
            except re.error:
                continue
            if m:
                findings.append(("git commit message", label, pattern, excerpt(text, m.start(), m.end())))


def main() -> int:
    ap = argparse.ArgumentParser(add_help=True)
    ap.add_argument("targets", nargs="+", help="jars / directories / class files to scan")
    ap.add_argument("--patterns", help="file with one regex per line (git-ignored)")
    ap.add_argument("--require-patterns", action="store_true",
                    help="fail unless at least one injected pattern is configured")
    ap.add_argument("--scan-messages", action="store_true",
                    help="also scan git commit messages")
    args = ap.parse_args()

    rules, sources = load_patterns(args.patterns, args.require_patterns)
    print(f"molt-sensitive-scan: {len(rules)} rules from {', '.join(sources)}")

    findings: list[tuple[str, str, str, str]] = []
    scanned = 0
    for target in args.targets:
        for name, data in iter_targets(target):
            scanned += 1
            scan_bytes(name, data, rules, findings)
            if len(findings) >= 50:
                break

    if args.scan_messages:
        scan_commit_messages(rules, findings)

    if not findings:
        print(f"molt-sensitive-scan: clean ({scanned} entries scanned)")
        return 0

    print(f"\nmolt-sensitive-scan: {len(findings)} finding(s)\n", file=sys.stderr)
    for name, label, pattern, snip in findings:
        print(f"  ✗ {name}", file=sys.stderr)
        print(f"      rule    : {label}", file=sys.stderr)
        print(f"      pattern : {pattern}", file=sys.stderr)
        print(f"      context : {snip}", file=sys.stderr)
    print(
        "\nThese artifacts would be published **permanently**. Remove the identifier, "
        "then re-run. If the match is a false positive, narrow the rule.",
        file=sys.stderr,
    )
    return 1


if __name__ == "__main__":
    sys.exit(main())
