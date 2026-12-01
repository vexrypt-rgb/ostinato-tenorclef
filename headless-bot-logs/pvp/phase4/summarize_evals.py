#!/usr/bin/env python3
"""Per-evaluation summary of the Phase 4 live runs: the arena's final modelEval line and each side's stage mix (share of
ticks per stage, and per veto) read from the dataset manifests, split by run on the eval.out timestamps (eval4-6 and
eval7-9 shared one fleet, so one fights directory). Writes eval-summary.json. Run from headless-bot-logs/pvp/phase4."""
import collections, glob, json, os
runs = [("eval1", "eval1/fights"), ("eval2", "eval2/fights"), ("eval3", "eval3/fights"),
        ("eval4", "eval4/fights"), ("eval5", "eval4/fights"), ("eval6", "eval4/fights"),
        ("eval7", "eval7/fights"), ("eval8", "eval7/fights"), ("eval9", "eval7/fights")]
ends = {r: os.path.getmtime(r + "/eval.out") for r, _ in runs}
out = {}
for i, (r, fdir) in enumerate(runs):
    start = ends[runs[i - 1][0]] if i and runs[i - 1][1] == fdir else 0
    lines = open(r + "/eval.out").read().splitlines()
    final = json.loads(lines[-1].split(" ", 3)[3]) if len(lines) > 1 else None
    mix, n, res = collections.defaultdict(collections.Counter), collections.Counter(), collections.defaultdict(collections.Counter)
    for f in glob.glob(fdir + "/**/*.manifest.json", recursive=True):
        t = os.path.getmtime(f)
        if not (start < t <= ends[r]):
            continue
        m = json.load(open(f))
        g = m.get("model") or "heuristic"
        n[g] += 1
        res[g][m.get("result")] += 1
        for k, v in m["stages"].items():
            mix[g][k] += v
    sides = {}
    for g in mix:
        ticks = sum(v for k, v in mix[g].items() if not k.startswith("veto"))
        sides[g] = {"fights": n[g], "results": dict(res[g]), "ticks": ticks,
                    "share": {k: round(v / ticks, 4) for k, v in sorted(mix[g].items())}}
    out[r] = {"modelEval": final, "sides": sides}
    print(r, final and "%d-%d %.3f" % (final["modelWins"], final["modelLosses"], final["rate"]), {g: s["fights"] for g, s in sides.items()})
json.dump(out, open("eval-summary.json", "w"), indent=1)
