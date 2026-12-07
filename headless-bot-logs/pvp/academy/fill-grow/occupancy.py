#!/usr/bin/env python3
"""occupancy.py RUNDIR... : mean fights in progress per 15-minute bucket (UTC), from every cell's results.jsonl
(interval = endMs - fightMs .. endMs). Filler cells (f*) are counted separately."""
import json, os, sys, time, collections
B = 15 * 60 * 1000
plan, fill = collections.Counter(), collections.Counter()
for run in sys.argv[1:]:
    cells = os.path.join(run, 'cells')
    for c in sorted(os.listdir(cells)):
        p = os.path.join(cells, c, 'results.jsonl')
        if not os.path.exists(p): continue
        acc = fill if c.startswith('f') else plan
        for l in open(p):
            j = json.loads(l)
            if 'endMs' not in j or 'fightMs' not in j: continue
            e = j['endMs']; s = e - j['fightMs']
            while s < e:
                b = s // B; n = min(e, (b + 1) * B)
                acc[b] += n - s; s = n
for b in sorted(set(plan) | set(fill)):
    print(time.strftime('%m-%d %H:%M', time.gmtime(b * B / 1000)), f"plan {plan[b]/B:5.1f}  fill {fill[b]/B:5.1f}  total {(plan[b]+fill[b])/B:5.1f}")
