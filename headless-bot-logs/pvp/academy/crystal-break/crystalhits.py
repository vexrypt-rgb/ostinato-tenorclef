#!/usr/bin/env python3
"""Crystal mirror fights: target health drops by source (our sword hit or not), sizes, our min health, eats. args: root since until"""
import gzip, os, sys, re, collections
root, since, until = sys.argv[1], float(sys.argv[2]), float(sys.argv[3])
size = collections.defaultdict(list); fights = 0; ticks = 0; dec = collections.Counter(); minhp = []; eats = 0; res = collections.Counter()
for d in os.listdir(root):
    for f in os.listdir(os.path.join(root, d)):
        p = os.path.join(root, d, f); m = os.path.getmtime(p)
        if not f.startswith("fight-") or m < since or m > until: continue
        try: lines = gzip.open(p, "rt", errors="replace").read().split("\n")
        except Exception: continue
        head = lines[:3]
        if not any(l.startswith("#me ") and "end_crystal" in l for l in head): continue
        # a mirror: the target shows crystal-kit items too (its header lists only what it holds and its hotbar slot 0, so a
        # mirror whose target starts on the sword is left out; cross-kit fights against the crystal kit are what this excludes)
        if not any(l.startswith("#tg ") and "netherite_chestplate" in l and "totem" in l and "end_crystal" in l for l in head): continue
        end = [l for l in lines if l.startswith("#end")]
        if not end: continue
        res[re.search(r"result=(\S+)", end[0]).group(1)] += 1
        fights += 1
        rows = [l.split("|") for l in lines if l[:1].isdigit()]
        ticks += len(rows); lo = 99
        for i, pp in enumerate(rows):
            me = pp[1].split(","); dm = re.search(r"dec=([a-z+-]+)", "|".join(pp)); dec[dm.group(1) if dm else "?"] += 1
            lo = min(lo, float(me[8]) + float(me[9]))
            if me[11] == "golden_apple" and (i == 0 or rows[i-1][1].split(",")[11] != "golden_apple"): eats += 1
            h = re.search(r"H([\d.]+)", pp[-1])
            if not h: continue
            near = any("A" in rows[j][-1].replace("O:", "") for j in range(max(0, i - 2), i + 1))
            size["sword" if near else "no-swing (explosion etc.)"].append(float(h.group(1)))
        minhp.append(lo)
for k, v in size.items():
    v.sort(); n = len(v)
    print(f"{k:26s} drops={n:5d} per-fight={sum(v)/fights:6.1f} median={v[n//2]:5.2f} p90={v[int(n*.9)]:5.2f} max={v[-1]:5.2f} count>=6: {sum(x>=6 for x in v)}")
minhp.sort()
print("fight logs", fights, "results", dict(res), "minutes", round(ticks / fights / 1200, 2), "golden apples/log", round(eats / fights, 1))
print("lowest own health in the fight: median", minhp[len(minhp)//2], "p10", minhp[len(minhp)//10])
t = sum(dec.values()); print("dec:", ", ".join(f"{k} {v*100/t:.1f}%" for k, v in dec.most_common(10)))
