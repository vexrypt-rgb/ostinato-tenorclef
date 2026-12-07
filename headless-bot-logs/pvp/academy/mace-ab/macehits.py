#!/usr/bin/env python3
"""Mace fights: every drop in the target's health+absorption, sized and classed by what we did (dive smash, ground hit),
plus our own eats, totem pops and the fight's length. args: fights root, since, until"""
import gzip, os, sys, re, collections
root, since, until = sys.argv[1], float(sys.argv[2]), float(sys.argv[3])
drops = collections.Counter(); size = collections.defaultdict(list); fights = 0; ticks = 0
eats = 0; attacks = collections.Counter(); smash_cd = []; tgeat = 0; fall_at_hit = []
for d in os.listdir(root):
    for f in os.listdir(os.path.join(root, d)):
        p = os.path.join(root, d, f); m = os.path.getmtime(p)
        if not f.startswith("fight-") or m < since or m > until: continue
        try:
            lines = gzip.open(p, "rt", errors="replace").read().split("\n")
        except Exception: continue
        if not any(l.startswith("#me ") and "mace" in l for l in lines[:3]): continue
        if not any(l.startswith("#end") for l in lines): continue
        fights += 1
        rows = []
        for l in lines:
            if not l[:1].isdigit(): 
                if l.startswith("@") and " item " in l and ">golden_apple" not in l: pass
                continue
            pp = l.split("|")
            try: rows.append((int(pp[0]), pp[1].split(","), pp[2].split(","), pp))
            except Exception: pass
        ticks += len(rows)
        prev = None
        for i, (t, me, tg, pp) in enumerate(rows):
            dec = re.search(r"dec=([a-z+-]+)", pp[5] if len(pp) > 5 else "")
            ev = pp[-1]
            if "A" in ev.replace("O:", ""):
                air = me[10] == "0"; vy = float(me[4])
                attacks[("dive" if air and vy < -0.3 else "air" if air else "ground", me[11])] += 1
                if air and vy < -0.3 and me[11] == "mace":
                    cd = re.search(r"cd=([\d.]+)", l if False else "|".join(pp))
                    if cd: smash_cd.append(float(cd.group(1)))
            hp = float(tg[8]) + float(tg[9])
            if prev is not None and hp < prev - 0.5:
                # what did we do in the last 3 ticks
                kind = "other"
                for j in range(max(0, i - 3), i + 1):
                    t2, me2, tg2, pp2 = rows[j]
                    if "A" in pp2[-1].replace("O:", ""):
                        air = me2[10] == "0"; vy = float(me2[4])
                        kind = ("dive-" if air and vy < -0.3 else "air-" if air else "ground-") + me2[11]
                size[kind].append(prev - hp)
            prev = hp
for k, v in sorted(size.items(), key=lambda kv: -sum(kv[1])):
    v.sort(); n = len(v)
    print(f"{k:24s} drops={n:5d} total={sum(v):7.0f} per-fight={sum(v)/fights:5.1f} median={v[n//2]:5.1f} p90={v[int(n*.9)]:5.1f} max={v[-1]:5.1f}")
print("fights", fights, "minutes/fight", ticks / fights / 1200)
print("attacks per fight", {k: round(c / fights, 1) for k, c in attacks.most_common(8)})
if smash_cd:
    smash_cd.sort(); n = len(smash_cd)
    print("charge at dive mace attacks: n", n, "median", smash_cd[n // 2], ">0.9:", sum(c > 0.9 for c in smash_cd) / n)
