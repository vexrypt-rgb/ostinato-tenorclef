#!/usr/bin/env python3
"""Score an academy A/B: plans with "sideTraits" record, per match, which traits each side fought with.

For every cell of a run, each decided 1v1 match between a side with trait set A and a side with set B counts one win
for whichever won. Prints, per cell (and in total) per pair of trait sets: wins of the first set, decided matches,
the win rate with its 95% Wilson interval, a two-sided exact binomial p-value against 0.5, timeouts, and the median
fight length. "-" is the side with no traits (the default fight).

Usage: abtest.py <run dir> [<run dir> ...] [--json OUT]
"""
import argparse
import collections
import glob
import json
import math
import os
import statistics


def wilson(k, n, z=1.96):
    if n == 0:
        return (0.0, 1.0)
    p = k / n
    den = 1 + z * z / n
    c = p + z * z / (2 * n)
    r = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n))
    return ((c - r) / den, (c + r) / den)


def binom_p(k, n):
    """Two-sided exact binomial test against p = 0.5."""
    if n == 0:
        return 1.0
    pk = [math.comb(n, i) / 2 ** n for i in range(n + 1)]
    obs = pk[k]
    return min(1.0, sum(p for p in pk if p <= obs * (1 + 1e-9)))


def score(rows):
    """rows: match lines with "traits". Returns {(a, b): stats} with a < b, a's wins counted."""
    out = {}
    for r in rows:
        tr = r.get("traits")
        if not tr or len(tr) != 2:
            continue
        names = [t or "-" for t in tr]
        if names[0] == names[1]:
            continue
        a, b = sorted(names)
        s = out.setdefault((a, b), {"wins": 0, "decided": 0, "timeouts": 0, "ms": []})
        if r.get("result") == "decided" and r.get("winner", -1) in (0, 1):
            s["decided"] += 1
            if names[r["winner"]] == a:
                s["wins"] += 1
            s["ms"].append(r.get("fightMs", 0))
        elif r.get("result") == "timeout":
            s["timeouts"] += 1
    return out


def line(label, pair, s):
    a, b = pair
    lo, hi = wilson(s["wins"], s["decided"])
    med = statistics.median(s["ms"]) / 1000 if s["ms"] else float("nan")
    return "%-44s %s vs %s: %d of %d decided (%.3f, 95%% %.3f-%.3f, p=%.3g), %d timeouts, median %.1f s" % (
        label, a, b, s["wins"], s["decided"], s["wins"] / s["decided"] if s["decided"] else float("nan"), lo, hi,
        binom_p(s["wins"], s["decided"]), s["timeouts"], med)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("runs", nargs="+")
    ap.add_argument("--json")
    a = ap.parse_args()
    total = collections.defaultdict(lambda: {"wins": 0, "decided": 0, "timeouts": 0, "ms": []})
    report = {}
    for run in a.runs:
        for f in sorted(glob.glob(os.path.join(run, "cells", "*", "results.jsonl"))):
            cell = os.path.basename(os.path.dirname(f))
            rows = [json.loads(l) for l in open(f) if l.strip()]
            for pair, s in score(rows).items():
                print(line(cell, pair, s))
                report.setdefault(cell, {})[" vs ".join(pair)] = {k: v for k, v in s.items() if k != "ms"}
                t = total[pair]
                for k in ("wins", "decided", "timeouts"):
                    t[k] += s[k]
                t["ms"] += s["ms"]
    for pair, s in total.items():
        print(line("ALL", pair, s))
        report.setdefault("ALL", {})[" vs ".join(pair)] = {k: v for k, v in s.items() if k != "ms"}
    if a.json:
        json.dump(report, open(a.json, "w"), indent=1)


if __name__ == "__main__":
    main()
