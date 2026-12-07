#!/usr/bin/env python3
"""Per crystal log: own health floor, damage taken, golden apples, decision mix. args: logs"""
import gzip, sys, re, collections
dec = collections.Counter(); rows = 0
for p in sys.argv[1:]:
    L = gzip.open(p, 'rt', errors='replace').read().split('\n')
    R = [l.split('|') for l in L if l[:1].isdigit()]
    lo = 99; taken = 0; eats = 0; pops = 0; prevoff = None
    for i, r in enumerate(R):
        rows += 1
        m = r[1].split(','); lo = min(lo, float(m[8]) + float(m[9]))
        d = re.search(r'D([\d.]+)', r[-1]); taken += float(d.group(1)) if d else 0
        if m[11] == 'golden_apple' and i and R[i-1][1].split(',')[11] != 'golden_apple': eats += 1
        dd = re.search(r'dec=([a-z]+)', '|'.join(r)); dec[dd.group(1) if dd else '?'] += 1
    print(f"{p.split('/')[-1][:40]} ticks {len(R)} lowest {lo:5.2f} taken {taken:6.1f} gapples {eats}")
print(", ".join(f"{k} {v*100/rows:.1f}%" for k, v in dec.most_common(8)))
