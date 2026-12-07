# Model vs bot by round. Usage: rounds.py <stages per round> <part dir>...
# With a stride other than 33 (run 9: 33 Easy stages, then a Normal and a Hard block), only each round's first 33 stages count.
import json,sys,collections,math
def wilson(k,n,z=1.96):
    if n==0: return (0,0)
    p=k/n; d=1+z*z/n; c=(p+z*z/(2*n))/d; h=z*math.sqrt(p*(1-p)/n+z*z/(4*n*n))/d; return c-h,c+h
stride=int(sys.argv[1]); parts=sys.argv[2:]
R=collections.defaultdict(lambda:[0,0,0]); K=collections.defaultdict(lambda:[0,0,0]); seen={}
for p in parts:
    st=json.load(open(p+'/plan.json'))['stages']
    for l in open(p+'/matrix.jsonl'):
        r=json.loads(l)
        if r.get('mode')!='eval' or r.get('state')!='done' or r.get('filler'): continue
        s=st[r['index']]; assert s['mode']=='eval'
        k=s['_stage']
        if k in seen: continue
        if stride!=33 and k%stride>=33: continue  # Normal/Hard blocks: kept apart
        seen[k]=1; e=r['modelEval']; rd=k//stride
        for a in (R[rd],K[(rd,s['kits'])]): a[0]+=e['modelWins'];a[1]+=e['modelLosses'];a[2]+=e['draws']
tot=[0,0,0]
for rd in sorted(R):
    w,l,d=R[rd]; lo,hi=wilson(w,w+l); print('round',rd+1,'%d-%d-%d'%(w,l,d),'rate %.3f (95%% %.3f-%.3f)'%(w/(w+l),lo,hi))
    tot=[a+b for a,b in zip(tot,R[rd])]
w,l,d=tot; lo,hi=wilson(w,w+l); print('all','%d-%d-%d'%tuple(tot),'rate %.3f (95%% %.3f-%.3f)'%(w/(w+l),lo,hi))
print('stages scored',len(seen))
kk=collections.defaultdict(lambda:[0,0,0])
for (rd,kit),v in K.items(): kk[kit]=[a+b for a,b in zip(kk[kit],v)]
for kit,v in sorted(kk.items()): print(' ',kit,'%d-%d-%d'%tuple(v))
