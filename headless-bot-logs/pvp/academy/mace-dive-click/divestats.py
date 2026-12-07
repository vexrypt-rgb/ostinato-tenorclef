import sys,gzip,glob,collections
files=sys.argv[1:]
res=collections.Counter()
ex=[]
for fn in files:
    try:
        L=[l for l in gzip.open(fn,'rt',errors='replace').read().split('\n') if l[:1].isdigit()]
    except Exception: continue
    rows=[]
    for l in L:
        p=l.split('|')
        if len(p)<8: continue
        try:
            t=int(p[0]); me=p[1].split(','); tg=p[2].split(',')
        except Exception: continue
        rows.append((t,me,tg,p))
    for i,(t,me,tg,p) in enumerate(rows):
        ev=p[-1]
        if 'A' not in ev.replace('O:',''): continue
        air=me[10]=='0'; vy=float(me[4])
        kind='dive' if air and vy< -0.3 else ('air' if air else 'ground')
        scr='scr=' in l if False else ('scr=' in '|'.join(p))
        hand=me[11]
        reg=any(('X' in r[3][-1] or 'H' in r[3][-1]) for r in rows[i:i+4])
        res[(kind,hand,scr,reg)]+=1
        if kind=='dive' and not reg and len(ex)<5: ex.append((fn,t))
for k in sorted(res): print(k,res[k])
for e in ex: print(e)
