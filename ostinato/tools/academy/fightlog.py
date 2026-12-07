#!/usr/bin/env python3
"""Per-fight signals from PvpRecorder v2 logs (fight-*.log.gz), and per-kit summaries.

A tick line is  n|me|foe|dist|cd=<charge>|dec=<token>|<state>|<events>  where me and foe are
  x,y,z,vx,vy,vz,yaw,pitch,hp,abs,ground,item,flags   (flags: B blocking, U using, S swinging, P sprinting, F falling >1.5,
  W in water, N on fire)
and events are A (we swung), D<amt> (we lost health+absorption), H<amt> (the foe did), X (the foe's hurt flash began),
O:<item> (our offhand changed). Lines starting @ are notes (item swaps, use+/use- with the item, jmp, spr+/-, ...).

What a swing is, read from the line the swing was made on and the line before it:
  charge   cd on the line before the A (cd on the A line itself is the reset value)
  crit     charge >= 0.86 (26.3 needs scale(0.5) > 0.9, which is 0.86 at scale(0) for a sword), not on the ground,
           falling (vy < 0), not sprinting       [approximation from logged state]
  sprint   charge >= 0.86 and sprinting on the line before
  landed   an X on the A line or within the next 2 lines
Totem pop: health jumps up from <= 2 to >= 1 with absorption appearing, or the offhand loses a totem (O: event)
while health was <= 4. Heals: use+ golden_apple notes, splash_potion selections, 'pot' decisions.

Usage:
  fightlog.py summary <root> [--since EPOCH] [--until EPOCH] [--json OUT]    per-kit table
  fightlog.py fights  <root> [--since EPOCH] [--kit KIT] [--jsonl OUT]       one line per fight
  --no-pair  keep each log's own result; by default a "lost" whose other side logged "win" reads as "death"
"""
import argparse
import collections
import gzip
import json
import math
import os
import re
import statistics
import sys

# 26.3 Player.attack: crit and sprint knockback need getAttackStrengthScale(0.5f) > 0.9f. The log has the scale at 0
# (half a tick earlier), so for a sword (12.5 ticks) the logged threshold is 0.9 - 0.5/12.5 = 0.86.
CRIT_CHARGE = 0.86
DEC_RE = re.compile(r"dec=([^|]*)")


def kit_of(me_line):
    """The academy kit name, guessed from the '#me' gear line (the log has no kit name)."""
    g = me_line
    has = lambda s: s in g
    if has("end_crystal") or has("respawn_anchor"):
        tot = sum(int(m) for m in re.findall(r"=(\d+)xtotem_of_undying", g))
        return "crystal"  # lt/ht share the bot's play; totem count is not in the hotbar line reliably
    if has("mace"):
        return "ranked:mace"
    if has("splash_potion") and has("netherite"):
        return "ranked:nethpot"
    if has("splash_potion"):
        return "ranked:pot"
    if has("netherite_axe") and has("shield"):
        return "ranked:smp"
    if has("lava_bucket") or has("cobweb"):
        return "uhc"
    if has("diamond_axe") and not has("diamond_sword"):
        return "axe"
    if has("diamond_sword") and not has("axe"):
        return "sword"
    return "other"


def ent(s):
    p = s.split(",")
    if len(p) < 13:
        return None
    try:
        return {"x": float(p[0]), "y": float(p[1]), "z": float(p[2]), "vx": float(p[3]), "vy": float(p[4]),
                "vz": float(p[5]), "hp": float(p[8]), "abs": float(p[9]), "ground": p[10] == "1", "item": p[11],
                "flags": p[12]}
    except ValueError:
        return None


def parse(path):
    f = {"file": os.path.basename(path), "bot": os.path.basename(os.path.dirname(path)), "kit": "?", "result": None,
         "ticks": 0, "dealt": 0.0, "taken": 0.0, "swings": 0, "landed": 0, "crits": 0, "sprints": 0, "charges": [],
         "first_dmg": None, "first_dmg_tick": None, "pops": 0, "foe_pops": 0, "apples": 0, "pots": 0, "dec": collections.Counter(), "eff_logged": False, "strength_ticks": 0,
         "trade_hp": [], "time_low": 0, "dists": [], "mtime": os.path.getmtime(path)}
    prev = None
    strength = False
    pending = []  # swing tick indexes waiting for an X
    lines = []
    try:
        with gzip.open(path, "rt", errors="replace") as fh:
            for line in fh:
                lines.append(line.rstrip("\n"))
    except (EOFError, OSError):
        pass  # still being written, or cut short
    for line in lines:
        if line.startswith("#me "):
            f["kit"] = kit_of(line)
        elif line.startswith("#end"):
            m = re.search(r"result=(\S+)", line)
            f["result"] = m.group(1) if m else None
        elif line.startswith("@"):
            if " eff " in line:  # our own effects, when they change (PvpRecorder since 93161a6)
                f["eff_logged"] = True
                strength = " strength:" in line + " "
            if " use+ golden_apple" in line or " use+ enchanted_golden_apple" in line:
                f["apples"] += 1
        elif line[:1].isdigit():
            parts = line.split("|")
            if len(parts) < 8:
                continue
            me, foe = ent(parts[1]), ent(parts[2])
            if me is None or foe is None:
                continue
            try:
                dist = float(parts[3])
                cd = float(parts[4][3:])
            except ValueError:
                continue
            tick = int(parts[0])
            f["ticks"] = tick
            dm = DEC_RE.search(line)
            dec = dm.group(1) if dm else "-"
            f["dec"][dec] += 1
            if strength:
                f["strength_ticks"] += 1
            if dec == "pot":
                f["pots"] += 1
            ev = parts[7]
            f["dists"].append(dist)
            if me["hp"] + me["abs"] <= 6:
                f["time_low"] += 1
            for m in re.finditer(r"D([\d.]+)", ev):
                f["taken"] += float(m.group(1))
                if f["first_dmg"] is None:
                    f["first_dmg"], f["first_dmg_tick"] = "foe", tick
            for m in re.finditer(r"H([\d.]+)", ev):
                f["dealt"] += float(m.group(1))
                if f["first_dmg"] is None:
                    f["first_dmg"], f["first_dmg_tick"] = "me", tick
            if "X" in ev.replace("O:", ""):
                if pending:
                    f["landed"] += 1
                    pending = []
            pending = [t for t in pending if tick - t <= 2]
            if prev is not None:
                if prev["me"]["hp"] <= 2 and me["hp"] >= 1 and me["abs"] > prev["me"]["abs"] + 3:
                    f["pops"] += 1
                if prev["foe"]["hp"] <= 2 and foe["hp"] >= 1 and foe["abs"] > prev["foe"]["abs"] + 3:
                    f["foe_pops"] += 1
            if "A" in ev.replace("O:", "") and prev is not None:
                ch = prev["cd"]
                f["swings"] += 1
                f["charges"].append(ch)
                pm = prev["me"]
                if ch >= CRIT_CHARGE and not pm["ground"] and pm["vy"] < 0 and "P" not in pm["flags"]:
                    f["crits"] += 1
                if ch >= CRIT_CHARGE and "P" in pm["flags"]:
                    f["sprints"] += 1
                pending.append(tick)
                if "X" in ev.replace("O:", ""):
                    f["landed"] += 1
                    pending = []
            prev = {"me": me, "foe": foe, "cd": cd}
    f["dec"] = dict(f["dec"])
    ch = f.pop("charges")
    f["mean_charge"] = sum(ch) / len(ch) if ch else None
    f["full_share"] = sum(1 for c in ch if c >= CRIT_CHARGE) / len(ch) if ch else None
    d = f.pop("dists")
    f["mean_dist"] = sum(d) / len(d) if d else None
    return f


def wilson(k, n, z=1.96):
    if n == 0:
        return (0.0, 1.0)
    p = k / n
    den = 1 + z * z / n
    c = p + z * z / (2 * n)
    r = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n))
    return ((c - r) / den, (c + r) / den)


def walk(root, since, until):
    for d, _, files in os.walk(root):
        if "dataset" in d.split(os.sep):
            continue
        for name in files:
            if name.startswith("fight-") and name.endswith(".log.gz"):
                p = os.path.join(d, name)
                m = os.path.getmtime(p)
                if since <= m <= until:
                    yield p


NAME_RE = re.compile(r"^fight-(\d{8})-(\d{6})-([A-Za-z0-9_]+)-\d+-([A-Za-z0-9_]+)\.log\.gz$")


def pair_results(fights):
    """Logs written before the recorder took the server's death count (run 8 and earlier) end most deaths as "lost",
    the stop's reason. A fleet fight has a log on each side, named fight-<date>-<time>-<me>-<n>-<foe>: where one side
    says "win" and the other, opened within 2 s, says "lost", the other side died. Sets "result_logged" to what the file
    said. Returns how many results were changed."""
    import datetime
    by = collections.defaultdict(list)
    for f in fights:
        m = NAME_RE.match(f["file"])
        if m:
            t = datetime.datetime.strptime(m.group(1) + m.group(2), "%Y%m%d%H%M%S").timestamp()
            by[(m.group(3), m.group(4))].append((t, f))
    changed = 0
    for (me, foe), mine in by.items():
        theirs = by.get((foe, me), [])
        for t, f in mine:
            if f["result"] != "lost":
                continue
            near = [g for t2, g in theirs if abs(t2 - t) <= 2]
            if len(near) == 1 and near[0]["result"] == "win":
                f["result_logged"] = f["result"]
                f["result"] = "death"
                changed += 1
    return changed


def summary(fights):
    by = collections.defaultdict(list)
    for f in fights:
        by[f["kit"]].append(f)
    out = {}
    for kit, fs in sorted(by.items()):
        n = len(fs)
        res = collections.Counter(f["result"] for f in fs)
        sw = sum(f["swings"] for f in fs)
        dec = collections.Counter()
        for f in fs:
            dec.update(f["dec"])
        tot = sum(dec.values()) or 1
        fd = [f for f in fs if f["first_dmg"] is not None and f["result"] in ("win", "death")]
        fd_win = sum(1 for f in fd if (f["first_dmg"] == "me") == (f["result"] == "win"))
        out[kit] = {
            "fights": n, "results": dict(res),
            "median_ticks": statistics.median([f["ticks"] for f in fs]) if fs else 0,
            "swings_per_fight": sw / n, "landed_rate": sum(f["landed"] for f in fs) / sw if sw else None,
            "crit_share": sum(f["crits"] for f in fs) / sw if sw else None,
            "sprint_share": sum(f["sprints"] for f in fs) / sw if sw else None,
            "full_charge_share": statistics.mean([f["full_share"] for f in fs if f["full_share"] is not None]) if any(f["full_share"] is not None for f in fs) else None,
            "dealt_per_fight": sum(f["dealt"] for f in fs) / n, "taken_per_fight": sum(f["taken"] for f in fs) / n,
            "pops_per_fight": sum(f["pops"] for f in fs) / n, "apples_per_fight": sum(f["apples"] for f in fs) / n,
            "pot_ticks_per_fight": sum(f["pots"] for f in fs) / n,
            "first_damage_wins": [fd_win, len(fd), wilson(fd_win, len(fd))],
            "dec_share": {k: round(v / tot, 4) for k, v in dec.most_common(12)},
        }
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["summary", "fights"])
    ap.add_argument("root")
    ap.add_argument("--since", type=float, default=0)
    ap.add_argument("--until", type=float, default=1e18)
    ap.add_argument("--kit")
    ap.add_argument("--json")
    ap.add_argument("--jsonl")
    ap.add_argument("--no-pair", action="store_true", help="keep each log's own result (see pair_results)")
    a = ap.parse_args()
    fights = [parse(p) for p in walk(a.root, a.since, a.until)]
    fights = [f for f in fights if f["ticks"] > 0]
    if not a.no_pair:
        n = pair_results(fights)
        if n:
            print("(%d results read as a death from the other side's win: see pair_results)" % n, file=sys.stderr)
    fights = [f for f in fights if a.kit is None or f["kit"] == a.kit]
    if a.cmd == "fights":
        out = open(a.jsonl, "w") if a.jsonl else sys.stdout
        for f in fights:
            out.write(json.dumps(f) + "\n")
        return
    s = summary(fights)
    if a.json:
        json.dump(s, open(a.json, "w"), indent=1)
    for kit, k in s.items():
        fw = k["first_damage_wins"]
        fmt = lambda v: "-" if v is None else "%.2f" % v
        print("%-15s n=%4d res=%s ticks~%d swings=%.1f landed=%s crit=%s sprint=%s full=%s dealt=%.1f taken=%.1f pops=%.2f apples=%.2f first-dmg-wins=%d/%d (%.2f-%.2f)" % (
            kit, k["fights"], k["results"], k["median_ticks"], k["swings_per_fight"], fmt(k["landed_rate"]),
            fmt(k["crit_share"]), fmt(k["sprint_share"]), fmt(k["full_charge_share"]), k["dealt_per_fight"],
            k["taken_per_fight"], k["pops_per_fight"], k["apples_per_fight"], fw[0], fw[1], fw[2][0], fw[2][1]))
        print("    dec: " + ", ".join("%s %.1f%%" % (d, v * 100) for d, v in k["dec_share"].items()))


if __name__ == "__main__":
    main()
