#!/usr/bin/env python3
"""Crystal mirror fight logs with the explosives branch note: branch share of all ticks, explosion-like target drops,
swings at crystals, results. args: log files"""
import gzip, sys, re, collections
br = collections.Counter(); rows = 0; ex = []; res = collections.Counter(); hits = 0; fights = 0
for p in sys.argv[1:]:
    L = gzip.open(p, 'rt', errors='replace').read().split('\n')
    end = [l for l in L if l.startswith('#end')]
    if not end: continue
    fights += 1; res[re.search(r'result=(\S+)', end[0]).group(1)] += 1
    R = [l.split('|') for l in L if l[:1].isdigit()]
    for i, r in enumerate(R):
        rows += 1
        d = re.search(r'dec=([^|]*)', '|'.join(r)).group(1)
        d = re.sub(r'\+foot[^@]*', '', d)
        b = re.findall(r'@[a-zA-Z~]+(?:-[a-z]+)?', d)
        for x in b or ['(none: ' + d.split('@')[0] + ')' if 'crystal' in d else '(not crystal)']: br[x] += 1
        if '@hit' in d and d.count('@hit~') == 0 and 'A' in r[-1].replace('O:', ''): hits += 1
        h = re.search(r'H([\d.]+)', r[-1])
        if h and not any('A' in R[j][-1].replace('O:', '') for j in range(max(0, i-2), i+1)): ex.append(float(h.group(1)))
mins = rows / 1200
print(f"fight logs {fights}, minutes {mins:.1f}, results {dict(res)}")
print(f"explosion-like target drops {len(ex)} ({len(ex)/mins:.1f}/min, {sum(ex)/mins:.1f} hp/min)")
for k, v in br.most_common(14): print(f"  {k:28s} {v*100/rows:5.1f}% of ticks")
