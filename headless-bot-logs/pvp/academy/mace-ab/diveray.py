#!/usr/bin/env python3
"""Dive mace swings: does the logged look, from the logged eye, hit the target's box (0.6 x 1.8) within 3? args: root since until"""
import gzip, os, sys, math, collections
root, since, until = sys.argv[1], float(sys.argv[2]), float(sys.argv[3])
def ray(eye, yaw, pitch, box, rng=3.0):
    y, p = math.radians(yaw), math.radians(pitch)
    d = (-math.sin(y) * math.cos(p), -math.sin(p), math.cos(y) * math.cos(p))
    tmin, tmax = 0.0, rng
    for i in range(3):
        if abs(d[i]) < 1e-9:
            if eye[i] < box[0][i] or eye[i] > box[1][i]: return False
        else:
            a, b = (box[0][i] - eye[i]) / d[i], (box[1][i] - eye[i]) / d[i]
            if a > b: a, b = b, a
            tmin, tmax = max(tmin, a), min(tmax, b)
            if tmin > tmax: return False
    return True
c = collections.Counter()
for dd in os.listdir(root):
    for f in os.listdir(os.path.join(root, dd)):
        p = os.path.join(root, dd, f); m = os.path.getmtime(p)
        if not f.startswith("fight-") or m < since or m > until: continue
        try: lines = gzip.open(p, "rt", errors="replace").read().split("\n")
        except Exception: continue
        if not any(l.startswith("#me ") and "mace" in l for l in lines[:3]) or not any(l.startswith("#end") for l in lines): continue
        rows = [l.split("|") for l in lines if l[:1].isdigit()]
        for i, pp in enumerate(rows):
            me = pp[1].split(","); tg = pp[2].split(",")
            if "A" not in pp[-1].replace("O:", "") or me[11] != "mace" or me[10] != "0" or float(me[4]) >= -0.3: continue
            x, y, z, vx, vy, vz, yaw, pitch = map(float, me[:8]); tx, ty, tz = map(float, tg[:3])
            eye = (x, y + 1.62, z)
            box = ((tx - 0.3, ty, tz - 0.3), (tx + 0.3, ty + 1.8, tz + 0.3))
            now = ray(eye, yaw, pitch, box)
            # the eye one tick on (what the lead aims from)
            nxt = ray((x + vx, y + vy + 1.62, z + vz), yaw, pitch, box)
            hp0 = float(tg[8]) + float(tg[9]); landed = False
            for j in range(i, min(len(rows), i + 4)):
                t2 = rows[j][2].split(",")
                if hp0 - (float(t2[8]) + float(t2[9])) > 0.5: landed = True
            blk = "B" in tg[12] if len(tg) > 12 else False
            c[("ray-now-hits" if now else "ray-now-MISSES", "landed" if landed else "no-damage", "tgBlocking" if blk else "")] += 1
for k, v in sorted(c.items(), key=lambda kv: -kv[1]): print(k, v)
