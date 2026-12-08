#!/usr/bin/env python3
"""Mace dives onto a raised shield, from PvpRecorder v2 fight logs (combat theory B6, gap G-MACE-1).

For every swing made in the air with an axe in hand while the foe's flags on the tick before read B (blocking):
which side of the foe it came from, whether the shield was down within N ticks (foe flag B gone), and what came
next: a mace swing (and its damage) or a landing with no swing. Usage: breach.py <fights root> [--since EPOCH] [--until EPOCH] (by log file time)
"""
import argparse, collections, glob, gzip, math, os, re, statistics, sys
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "../../../../ostinato/tools/academy"))
import fightlog

ap = argparse.ArgumentParser(); ap.add_argument("root"); ap.add_argument("--since", type=float, default=0); ap.add_argument("--until", type=float, default=float("inf"))
a = ap.parse_args()
out = collections.Counter(); down = collections.Counter(); side = collections.Counter(); follow = collections.Counter(); dmg = []; logs = 0
for p in glob.glob(os.path.join(a.root, "*", "fight-*.log.gz")):
    if not a.since <= os.path.getmtime(p) < a.until: continue
    try:
        with gzip.open(p, "rt", errors="replace") as fh: L = [l.rstrip("\n") for l in fh]
    except Exception: continue
    if not any(l.startswith("#me ") and "xmace" in l for l in L[:5]): continue
    logs += 1
    tl = [t for t in (l.split("|") for l in L if l[:1].isdigit()) if len(t) >= 8]
    E = [(fightlog.ent(t[1]), fightlog.ent(t[2]), t[7].replace("O:", ""), t) for t in tl]
    for i in range(1, len(E)):
        me, foe, ev, t = E[i]; pf = E[i - 1][1]
        if not me or not pf or "A" not in ev or "axe" not in me["item"] or me["ground"] or "B" not in pf["flags"]: continue
        out["breach swings"] += 1
        yaw = float(E[i - 1][3][2].split(",")[6])
        d = ((me["x"] - pf["x"]) * -math.sin(math.radians(yaw)) + (me["z"] - pf["z"]) * math.cos(math.radians(yaw))) / (math.hypot(me["x"] - pf["x"], me["z"] - pf["z"]) or 1)
        side["in front of" if d > 0.1 else "behind" if d < -0.1 else "beside"] += 1
        for n in (3, 6):
            if any(E[k][1] and "B" not in E[k][1]["flags"] for k in range(i + 1, min(len(E), i + 1 + n))):
                down["shield seen down within %d ticks" % n] += 1
        nxt = "nothing in 15 ticks"
        for k in range(i + 1, min(len(E), i + 15)):
            m2, f2, e2, _ = E[k]
            if m2 and "A" in e2:
                nxt = "next swing: " + m2["item"]
                if m2["item"] == "mace":
                    dmg.append(sum(float(x) for x in re.findall(r"H([\d.]+)", e2)))
                    # what the foe did next: a killing blow ends the log before any H, a totem pop resets its health
                    after = "nothing seen"
                    for j in range(k, min(len(E), k + 4)):
                        fj, fp = E[j][1], E[j - 1][1]
                        if "H" in E[j][2]:
                            after = "damage"
                            dmg[-1] = sum(float(x) for x in re.findall(r"H([\d.]+)", E[j][2]))
                            break
                        if fj and fp and fp["hp"] <= 2 and fj["abs"] > fp["abs"] + 3: after = "totem pop"; break
                    else:
                        if k + 4 > len(E): after = "log ended (death)"
                    follow[after] += 1
                break
            if m2 and m2["ground"] and k > i + 1:
                nxt = "landed with no swing"; break
        out[nxt] += 1
print("mace logs", logs)
for k, v in out.most_common(): print("%5d %s" % (v, k))
for k, v in sorted(side.items()): print("%5d from %s the shield" % (v, k))
for k, v in sorted(down.items()): print("%5d %s" % (v, k))
if dmg: print("follow-up mace swings: %d, mean damage %.2f (median %.2f of those that landed); within 3 ticks after: %s" % (len(dmg), statistics.mean(dmg), statistics.median([x for x in dmg if x > 0] or [0]), ", ".join("%d %s" % (v, k) for k, v in follow.most_common())))
