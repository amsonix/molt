#!/usr/bin/env python3
"""可验证性量化：对比 molt 开/关两个 APK 的 DEX，输出可反驳的混淆强度指标。

用法: obfuscation-metrics.py <baseline.apk> <obfuscated.apk> [--json out.json]

指标（都可反向断言：关掉 molt 后应回到基线值）：
  dex_bytes           所有 classes*.dex 解压后字节数
  dex_sha256          DEX 拼接的哈希（确定性证明：同输入两次构建应相同）
  string_count        DEX string_ids 数量（近似：可打印 ASCII 串计数）
  visible_plain       visible-ish 明文数（含 "MainActivity"/"onCreate" 等 Android 常见名）
  shannon_entropy     DEX 字节的 Shannon 熵（越高越接近随机）
  byte_diff_ratio     两个 DEX 的字节差异率（0=完全相同，1=完全不同）

注意：这是构建期产物级指标，不替代真机逆向难度证明；它回答"关掉功能产物是否回到基线"
以及"多项指标发生了多大变化"，呼应 ROADMAP 的反向断言准入标准。
"""
import argparse
import hashlib
import json
import math
import re
import sys
import zipfile
from collections import Counter

PRINTABLE = re.compile(rb"[\x20-\x7e]{4,}")
ANDROID_MARKS = (
    b"MainActivity", b"onCreate", b"android.", b"com.example", b"BuildConfig",
    b"R$", b"onCreateView", b"onClick", b"Application",
)


def dex_bytes(apk):
    out = []
    with zipfile.ZipFile(apk) as z:
        for n in sorted(z.namelist()):
            if re.fullmatch(r"classes\d*\.dex", n):
                out.append(z.read(n))
    if not out:
        raise SystemExit(f"no classes*.dex in {apk}")
    return b"".join(out)


def metrics(data):
    ent = 0.0
    if data:
        counts = Counter(data)
        n = len(data)
        ent = -sum((c / n) * math.log2(c / n) for c in counts.values())
    strings = PRINTABLE.findall(data)
    visible = sum(1 for s in strings if any(m in s for m in ANDROID_MARKS))
    return {
        "bytes": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
        "ascii_strings": len(strings),
        "visible_android_names": visible,
        "shannon_entropy": round(ent, 4),
    }


def diff_ratio(a, b):
    n = min(len(a), len(b))
    if n == 0:
        return 1.0 if len(a) != len(b) else 0.0
    differing = sum(1 for i in range(n) if a[i] != b[i])
    differing += abs(len(a) - len(b))
    return round(differing / max(len(a), len(b)), 4)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("baseline")
    ap.add_argument("obfuscated")
    ap.add_argument("--json")
    args = ap.parse_args()

    base = dex_bytes(args.baseline)
    obf = dex_bytes(args.obfuscated)
    mb, mo = metrics(base), metrics(obf)
    report = {
        "baseline": mb,
        "obfuscated": mo,
        "delta": {
            "byte_diff_ratio": diff_ratio(base, obf),
            "entropy_delta": round(mo["shannon_entropy"] - mb["shannon_entropy"], 4),
            "visible_names_removed": mb["visible_android_names"] - mo["visible_android_names"],
        },
        "caveat": "构建期产物级指标，不替代真机逆向难度证明",
    }
    print(json.dumps(report, indent=2, ensure_ascii=False))
    if args.json:
        with open(args.json, "w", encoding="utf-8") as f:
            json.dump(report, f, indent=2, ensure_ascii=False)


if __name__ == "__main__":
    main()
