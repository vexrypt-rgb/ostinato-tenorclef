#!/usr/bin/env python3
"""Replay CombatExplosives.worth() (crystal, size 12) on the logged positions of dec=crystal ticks, flat ground,
full exposure, crystal kit armour (20 explosion EPF, armour 20, toughness 12). args: fights-root difficulty"""
import gzip, os, sys, math, collections
root, diffname = sys.argv[1], sys.argv[2]
def blast(feet, at, size=12):
    d = math.dist(feet, at) / size
    if d > 1: return 0
    raw = ((1-d)**2 + (1-d)) / 2 * 7 * size + 1
    raw = {'easy': min(raw/2+1, raw), 'normal': raw, 'hard': raw*1.5}[diffname]
    g = min(max(20 - raw/5, 4), 20); x = raw * (1 - g/25)
    return x * (1 - 20/25)
def worth(me, tg, at, myHp, tgHp, totem=True):
    dmg, self = blast(tg, at), blast(me, at)
    if self >= myHp - (0 if totem else 2) and dmg < tgHp: return 0
    if dmg < 3 or dmg < self * (0.8 if tgHp <= 10 else 1): return 0
    kills = dmg >= tgHp + 1
    if not kills and self > (3 if totem else 4): return 0
    return max(0, dmg - self*1.4)
n = 0; ok = 0; why = collections.Counter(); dists = []
for d in os.listdir(root):
    for f in os.listdir(os.path.join(root, d)):
        p = os.path.join(root, d, f)
        if not f.startswith('fight-'): continue
        try: L = gzip.open(p, 'rt', errors='replace').read().split('\n')
        except Exception: continue
        if 'end_crystal' not in L[1] or 'end_crystal' not in L[2]: continue
        for l in L:
            if not l[:1].isdigit() or '|dec=crystal' not in l: continue
            r = l.split('|'); m = r[1].split(','); t = r[2].split(',')
            me = tuple(map(float, m[:3])); tg = tuple(map(float, t[:3]))
            myHp = float(m[8]) + float(m[9]); tgHp = float(t[8]) + float(t[9])
            n += 1; dists.append(math.dist(me[::2], tg[::2]))
            eye = (me[0], me[1]+1.62, me[2]); fy = math.floor(tg[1]) - 1
            best = 0; bestDmg = 0; bestSelf = 99
            for dx in range(-3, 4):
                for dz in range(-3, 4):
                    bx, bz = math.floor(tg[0])+dx, math.floor(tg[2])+dz
                    if math.dist(eye, (bx+.5, fy+.5, bz+.5)) > 4.5: continue
                    at = (bx+.5, fy+1, bz+.5)
                    # the crystal's block must be free of both players
                    if any(abs(q[0]-(bx+.5)) < 0.8 and abs(q[2]-(bz+.5)) < 0.8 for q in (me, tg)): continue
                    w = worth(me, tg, at, myHp, tgHp)
                    if w > best: best = w
                    dm, sf = blast(tg, at), blast(me, at)
                    if dm - sf > bestDmg - bestSelf: bestDmg, bestSelf = dm, sf
            if best > 0: ok += 1
            else: why['best spot dmg %.0f-%.0f self %.0f-%.0f' % (math.floor(bestDmg), math.floor(bestDmg)+1, math.floor(bestSelf), math.floor(bestSelf)+1)] += 1
dists.sort()
print(f"{diffname}: crystal ticks {n}, ticks with any base worth>0: {ok} ({ok*100/max(n,1):.1f}%)")
print(f"  player distance on crystal ticks: median {dists[len(dists)//2]:.2f}, p90 {dists[int(len(dists)*.9)]:.2f}")
for k, v in why.most_common(6): print(f"  rejected, {k}: {v*100/n:.1f}%")
