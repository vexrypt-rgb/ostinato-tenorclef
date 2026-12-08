#!/usr/bin/env python3
"""Score an academy A/B: plans with "sideTraits" record, per match, which traits each side fought with.

For every cell of a run, each decided 1v1 match between a side with trait set A and a side with set B counts one win
for whichever won. Prints, per cell (and in total) per pair of trait sets: wins of the first set, decided matches,
the win rate with its 95% Wilson interval, a two-sided exact binomial p-value against 0.5, timeouts, and the median
fight length. "-" is the side with no traits (the default fight).

With --fights DIR (the fleet's ostinato.pvp.logdir), each side of each match is also matched to its own fight log
(the log of that bot against that foe, opened within 5 s of the match's start) and the logs are summed by trait set:
swings, crit share, landed share, damage dealt per 100 ticks, share of ticks eating, golden apples per fight and, for
logs that carry effect notes, the share of ticks with Strength.

Usage: abtest.py <run dir> [<run dir> ...] [--json OUT] [--fights DIR]
"""
import argparse
import collections
import glob
import json
import math
import os
import statistics
import sys
import datetime
import re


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


LOG_RE = re.compile(r"^fight-(\d{8})-(\d{6})-([A-Za-z0-9_]+)-\d+-([A-Za-z0-9_]+)\.log\.gz$")


def side_logs(rows, fights_dir):
    """{trait set: summed log stats} for the 1v1 matches in rows."""
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import fightlog
    index = {}
    out = collections.defaultdict(lambda: collections.Counter())
    for r in rows:
        tr = r.get("traits")
        if not tr or len(tr) != 2 or len(r.get("sides", [])) != 2:
            continue
        start = (r["endMs"] - r["fightMs"]) / 1000
        for t in range(2):
            me, foe = r["sides"][t][0], r["sides"][1 - t][0]
            if me not in index:
                index[me] = []
                for f in glob.glob(os.path.join(fights_dir, me, "fight-*.log.gz")):
                    m = LOG_RE.match(os.path.basename(f))
                    if m:
                        ts = datetime.datetime.strptime(m.group(1) + m.group(2), "%Y%m%d%H%M%S").replace(
                            tzinfo=datetime.timezone.utc).timestamp()
                        index[me].append((ts, m.group(4), f))
            c = [f for ts, fo, f in index[me] if fo == foe and abs(ts - start) <= 5]
            s = out[tr[t] or "-"]
            if len(c) != 1:
                s["unmatched"] += 1
                continue
            g = fightlog.parse(c[0])
            s["logs"] += 1
            for k in ("ticks", "swings", "crits", "landed", "apples", "strength_ticks"):
                s[k] += g[k]
            s["dealt"] += g["dealt"]
            s["eat_ticks"] += sum(v for k, v in g["dec"].items() if k.split("@")[0].split("|")[0] == "eat")
            if g["eff_logged"]:
                s["eff_ticks"] += g["ticks"]
    return out


def log_line(label, trait, s):
    n, t, sw = max(1, s["logs"]), max(1, s["ticks"]), max(1, s["swings"])
    eff = "%.3f" % (s["strength_ticks"] / s["eff_ticks"]) if s["eff_ticks"] else "n/a"
    return ("%-44s %s: %d logs (%d unmatched), %.2f swings/100t, crit %.3f, landed %.3f, dealt %.2f/100t, "
            "eating %.3f of ticks, %.1f apples/fight, strength %s of ticks") % (
        label, trait, s["logs"], s["unmatched"], 100 * s["swings"] / t, s["crits"] / sw, s["landed"] / sw,
        100 * s["dealt"] / t, s["eat_ticks"] / t, s["apples"] / n, eff)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("runs", nargs="+")
    ap.add_argument("--json")
    ap.add_argument("--fights")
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
            if a.fights:
                for trait, ls in sorted(side_logs(rows, a.fights).items()):
                    print(log_line(cell, trait, ls))
                    report.setdefault(cell, {})["logs " + trait] = dict(ls)
    for pair, s in total.items():
        print(line("ALL", pair, s))
        report.setdefault("ALL", {})[" vs ".join(pair)] = {k: v for k, v in s.items() if k != "ms"}
    if a.json:
        json.dump(report, open(a.json, "w"), indent=1)


if __name__ == "__main__":
    main()
