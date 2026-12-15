#!/usr/bin/env python3
"""R4 / D1 的测量工具：如果放弃字符串池去重（随机化密文），体积要涨多少？

输入是加密任务写下的清单（`plaintext-digests.txt`），其中 `cnt:<digest>:<次数>:<长度>`
记录了每个明文被加密了几次。同明文每多一次出现，随机化后就会多一个字符串池条目：

    额外条目 = 总出现次数 - 去重后的明文数

体积估算（每个额外条目）：
    string_data_item ≈ MUTF-8(密文) + uleb 长度
    密文 = 明文长度 + 4 个 nonce char；密文字符是任意 16-bit，均摊约 3 字节/char
    string_ids_item = 4 字节
所以估算 ≈ 3*(len+4) + 6（低值按 2 字节/char 兜底：2*(len+4)+6）

用法：
    python3 scripts/dedup-cost.py <plaintext-digests.txt> [--json] [--keep-high N]

`--keep-high N`：只让出现次数 < N 的明文随机化（高频串保留确定性以省体积）。
"""

import argparse
import json
import sys
from collections import defaultdict


def parse(path):
    distinct = set()
    counts = {}
    for raw in open(path, encoding="utf-8"):
        line = raw.strip()
        if not line:
            continue
        if line.startswith("cnt:"):
            _, digest, n, length = line.split(":")
            counts[digest] = (int(n), int(length))
        elif line.startswith("sv:") or line.startswith("cv:"):
            continue  # 通道标记，不参与 R4 统计
        elif len(line) == 64:
            distinct.add(line)
    return distinct, counts


def estimate(length, occurrences):
    """返回 (low, high) 字节估算；occurrences 是额外条目数。"""
    low = occurrences * (2 * (length + 4) + 6)
    high = occurrences * (3 * (length + 4) + 6)
    return low, high


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("manifest")
    ap.add_argument("--json", action="store_true")
    ap.add_argument("--keep-high", type=int, default=0,
                    help="出现次数 >= N 的明文保留确定性（不随机化）")
    ap.add_argument("--top", type=int, default=10)
    args = ap.parse_args()

    distinct, counts = parse(args.manifest)
    if not counts:
        print("清单里没有 cnt: 行——请用包含 R4 计数的构建产物（12-15 之后）。", file=sys.stderr)
        return 2

    total_sites = sum(n for n, _ in counts.values())
    dup_events = total_sites - len(counts)
    randomized = {d: (n, l) for d, (n, l) in counts.items() if n < args.keep_high or args.keep_high <= 0}
    extra = sum(n - 1 for n, _ in randomized.values())
    low, high = 0, 0
    for n, length in randomized.values():
        lo, hi = estimate(length, n - 1)
        low += lo
        high += hi

    top = sorted(counts.items(), key=lambda kv: -kv[1][0])[: args.top]
    out = {
        "distinct_strings": len(counts),
        "occurrences": total_sites,
        "duplicate_entries_if_all_randomized": dup_events,
        "randomized_strings": len(randomized),
        "extra_pool_entries": extra,
        "estimated_extra_bytes_low": low,
        "estimated_extra_bytes_high": high,
        "keep_high": args.keep_high,
        "top": [{"digest": d[:16], "count": n, "length": l} for d, (n, l) in top],
    }
    if args.json:
        print(json.dumps(out, ensure_ascii=False, indent=2))
        return 0

    print(f"去重后明文数   : {len(counts)}")
    print(f"加密出现次数   : {total_sites}")
    print(f"重复次数       : {dup_events}（若全部随机化，多出的字符串池条目）")
    if args.keep_high:
        print(f"保留确定性阈值 : count >= {args.keep_high}（{len(counts) - len(randomized)} 条保留）")
        print(f"实际多出条目   : {extra}")
    print(f"体积估算增幅   : {low}–{high} 字节 "
          f"（={(low / 1024):.1f}–{(high / 1024):.1f} KB，密文字符按 2–3 字节/char 估）")
    print("出问题最多的串 :")
    for d, (n, length) in top:
        print(f"  {d[:16]}…  ×{n}  len={length}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
