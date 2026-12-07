#!/usr/bin/env python3
"""Dive mace attacks: the health drop that followed (0 if none in 3 ticks), bucketed by our charge and fall. args: root since until"""
import gzip, os, sys, re, collections
root, since, until = sys.argv[1], float(sys.argv[2]), float(sys.argv[3])
b = collections.defaultdict(list); falls = []; air = []
for d in os.listdir(root):
    for f in os.listdir(os.path.join(root, d)):
        p = os.path.join(root, d, f); m = os.path.getmtime(p)
        if not f.startswith("fight-") or m < since or m > until: continue
        try: lines = gzip.open(p, "rt", errors="replace").read().split("\n")
        except Exception: continue
        if not any(l.startswith("#me ") and "mace" in l for l in lines[:3]) or not any(l.startswith("#end") for l in lines): continue
        rows = []
        for l in lines:
            if l[:1].isdigit():
                pp = l.split("|")
                try: rows.append((int(pp[0]), pp[1].split(","), pp[2].split(","), pp, l))
                except Exception: pass
        start = None
        for i, (t, me, tg, pp, l) in enumerate(rows):
            if me[10] == "1": start = None
            elif start is None: start = (t, float(me[1]))
            if "A" not in pp[-1].replace("O:", "") or me[11] != "mace" or me[10] != "0" or float(me[4]) >= -0.3: continue
            cd = float(re.search(r"cd=([\d.]+)", l).group(1))
            hp0 = float(tg[8]) + float(tg[9]); drop = 0.0
            for j in range(i + 1, min(len(rows), i + 4)):
                h = float(rows[j][2][8]) + float(rows[j][2][9]); drop = max(drop, hp0 - h)
            apex = max(float(r[1][1]) for r in rows[max(0, i - 40):i + 1])
            fall = apex - float(me[1])
            if start: air.append(t - start[0])
            k = ("cd>=0.9" if cd >= 0.9 else "cd 0.7-0.9" if cd >= 0.7 else "cd 0.5-0.7" if cd >= 0.5 else "cd<0.5") + (" fall>=5" if fall >= 5 else " fall<5")
            b[k].append(drop); falls.append(fall)
for k in sorted(b):
    v = b[k]; hit = [x for x in v if x > 0.5]
    print(f"{k:22s} n={len(v):5d} landed={len(hit)/len(v):.2f} mean-landed={sum(hit)/max(1,len(hit)):5.1f}")
falls.sort(); air.sort()
print("fall at swing: median", round(falls[len(falls)//2], 1), "p90", round(falls[int(len(falls)*.9)], 1))
print("air ticks at swing: median", air[len(air)//2], "p10", air[len(air)//10], "p90", air[int(len(air)*.9)])
