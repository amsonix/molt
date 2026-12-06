#!/usr/bin/env python3
"""从 `dexdump -d` 输出统计每个方法的指令数、分支数与基本块数（CFG 节点）。

只依赖 dexdump 的文本输出，不引入反编译器的结构还原差异：
- 基本块 = 方法入口 + 分支目标 + 分支/返回/抛出之后的下一条指令
- `packed-switch` / `sparse-switch` 的 case 目标在 payload 里，暂不计入（样本中极少）
输出 JSON：{"totals": {...}, "methods": [{"method": ..., "insns": ..., "blocks": ..., "branches": ...}]}
"""
import json
import re
import sys

CLASS_RE = re.compile(r"^\s{2}Class descriptor\s+:\s+'(.+)'")
NAME_RE = re.compile(r"^\s{6}name\s+:\s+'(.+)'")
TYPE_RE = re.compile(r"^\s{6}type\s+:\s+'(.+)'")
INSN_RE = re.compile(r"^([0-9a-f]{4,}):")
CODE_RE = re.compile(r"\|\s*([0-9a-f]+):\s+([a-z][a-z0-9/-]*)")
BRANCH_RE = re.compile(r"^(if-|goto)")
TERMINATOR_RE = re.compile(r"^(return|throw)")
TARGET_RE = re.compile(r"\b([0-9a-f]{4,})\b")


def parse(lines):
    methods = []
    class_desc = ""
    name = None
    rtype = None
    current = None

    def flush():
        nonlocal current
        if current and current["insns"]:
            methods.append(current)
        current = None

    for raw_line in lines:
        line = raw_line.decode('utf-8', errors='replace')
        m = CLASS_RE.match(line)
        if m:
            class_desc = m.group(1)
            name = rtype = None
            flush()
            continue
        m = NAME_RE.match(line)
        if m:
            flush()
            name = m.group(1)
            rtype = None
            continue
        m = TYPE_RE.match(line)
        if m:
            rtype = m.group(1)
            if name is not None:
                current = {
                    "method": f"{class_desc}->{name}{rtype}",
                    "insns": [],
                }
            continue
        if current is None:
            continue
        m = INSN_RE.match(line)
        if not m:
            continue
        cm = CODE_RE.search(line)
        if not cm:
            continue
        addr, opcode = cm.group(1), cm.group(2)
        operand = line.split(opcode, 1)[1] if opcode in line else ""
        operand = operand.split("//", 1)[0]
        current["insns"].append((addr, opcode, operand))

    flush()
    return methods


def count_method(insns):
    addrs = [a for a, _, _ in insns]
    addr_set = set(addrs)
    leaders = {addrs[0]}
    branches = 0
    for i, (addr, opcode, operand) in enumerate(insns):
        is_branch = bool(BRANCH_RE.match(opcode))
        is_term = bool(TERMINATOR_RE.match(opcode))
        if is_branch:
            branches += 1
            targets = [t for t in TARGET_RE.findall(operand) if t in addr_set]
            if targets:
                leaders.add(targets[-1])
        if (is_branch or is_term) and i + 1 < len(insns):
            leaders.add(insns[i + 1][0])
    return len(insns), len(leaders), branches


def main():
    methods = []
    for m in parse(sys.stdin.buffer):
        insns, blocks, branches = count_method(m["insns"])
        methods.append(
            {
                "method": m["method"],
                "insns": insns,
                "blocks": blocks,
                "branches": branches,
            }
        )
    totals = {
        "methods": len(methods),
        "insns": sum(m["insns"] for m in methods),
        "blocks": sum(m["blocks"] for m in methods),
        "branches": sum(m["branches"] for m in methods),
    }
    json.dump({"totals": totals, "methods": methods}, sys.stdout)


if __name__ == "__main__":
    main()
