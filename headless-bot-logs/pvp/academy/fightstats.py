#!/usr/bin/env python3
"""Per-kit fight summary from fight logs newer than a timestamp: decisions, damage, pops, end lines."""
import gzip, os, sys, re, collections, time
root, since = sys.argv[1], float(sys.argv[2])
until = float(sys.argv[3]) if len(sys.argv) > 3 else 1e18
by = collections.defaultdict(lambda: {"n": 0, "dec": collections.Counter(), "dealt": 0.0, "taken": 0.0, "res": collections.Counter(), "pops": 0, "ticks": 0})
for d in os.listdir(root):
    for f in os.listdir(os.path.join(root, d)):
        p = os.path.join(root, d, f)
        m = os.path.getmtime(p)
        if not f.startswith("fight-") or m < since or m > until: continue
        kit = "?"
        st = None
        try:
          with gzip.open(p, "rt", errors="replace") as fh:
            for line in fh:
                if line.startswith("#me "):
                    kit = "mace" if "mace" in line else "crystal" if "end_crystal" in line else "other"
                    st = by[kit]; st["n"] += 1
                elif line.startswith("#end"):
                    mm = re.search(r"result=(\S+)", line); st["res"][mm.group(1) if mm else "?"] += 1
                    for k in ("dealt", "taken"):
                        mm = re.search(k + r"=([\d.]+)", line)
                        if mm: st[k] += float(mm.group(1))
                elif line.startswith("@"):
                    if " pop" in line or "totem" in line and "pop" in line: st["pops"] += 1
                elif st is not None and line[:1].isdigit():
                    mm = re.search(r"\|dec=([a-z_+-]+)", line)
                    st["ticks"] += 1
                    if mm: st["dec"][mm.group(1)] += 1
        except EOFError:
            pass  # still being written
for kit, st in sorted(by.items()):
    n = max(1, st["n"])
    print(f"{kit}: logs={st['n']} res={dict(st['res'])} dealt/log={st['dealt']/n:.1f} taken/log={st['taken']/n:.1f} pops={st['pops']} ticks={st['ticks']}")
    tot = sum(st["dec"].values()) or 1
    print("   dec: " + ", ".join(f"{k} {v*100/tot:.1f}%" for k, v in st["dec"].most_common(14)))
