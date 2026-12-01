import json,gzip,glob,numpy as np,struct,sys
b=open('headless-bot-logs/pvp/phase4/model/gate.bin','rb').read(); p=8
def i32():
    global p; v=struct.unpack('>i',b[p:p+4])[0]; p+=4; return v
def utf():
    global p; n=struct.unpack('>H',b[p:p+2])[0]; s=b[p+2:p+2+n].decode(); p+=2+n; return s
def f32(n):
    global p; v=np.frombuffer(b[p:p+4*n],'>f4').astype(np.float32); p+=4*n; return v
i32(); utf(); k=i32(); st=[utf() for _ in range(k)]; thr=f32(1)[0]; n=i32(); mean=f32(n); scale=f32(n); L=i32(); W=[];B=[]
for _ in range(L):
    a,c=i32(),i32(); W.append(f32(a*c).reshape(c,a)); B.append(f32(c))
def probs(X):
    a=(X-mean)/scale
    for l in range(L):
        a=a@W[l].T+B[l]; a=np.maximum(a,0) if l<L-1 else a
    a=a-a.max(1,keepdims=True); e=np.exp(a); return e/e.sum(1,keepdims=True)
groups={}
for f in glob.glob('headless-bot-logs/pvp/phase4/'+sys.argv[1]+'/**/fight-*.jsonl.gz',recursive=True):
    L2=gzip.open(f,'rt').read().splitlines(); man=json.loads(L2[0])
    g=(man.get('model') or 'heuristic')
    X,S=groups.setdefault(g,([],[]))
    for l in L2[1:-1]:
        r=json.loads(l); X.append(r['f']); S.append(r['stage'])
for g,(X,S) in sorted(groups.items()):
    X=np.array(X,np.float32); S=np.array(S,dtype=object); P=probs(X)
    print(g,'rows',len(S))
    for s in st:
        m=S==s
        if m.sum(): print('  %-8s %7d  p<0.0004 %.3f  p<0.02 %.3f'%(s,m.sum(),(P[m,st.index(s)]<0.0004).mean(),(P[m,st.index(s)]<0.02).mean()))
print('--- onset ticks (stage differs from the previous tick: where the gate decides)')
for g in sorted(groups):
    pass
for f_group in sys.argv[2].split(','):
    X=[];S=[]
    for f in glob.glob('headless-bot-logs/pvp/phase4/'+sys.argv[1]+'/**/fight-*.jsonl.gz',recursive=True):
        L2=gzip.open(f,'rt').read().splitlines(); man=json.loads(L2[0])
        if (man.get('model') or 'heuristic')!=f_group: continue
        prev=None
        for l in L2[1:-1]:
            r=json.loads(l)
            if r['stage'] is not None and r['stage']!=prev: X.append(r['f']); S.append(r['stage'])
            prev=r['stage']
    X=np.array(X,np.float32); S=np.array(S,dtype=object); P=probs(X)
    print(f_group,'onsets',len(S))
    for s in st:
        m=S==s
        if m.sum(): print('  %-8s %6d  p<0.0004 %.3f  p<0.02 %.3f'%(s,m.sum(),(P[m,st.index(s)]<0.0004).mean(),(P[m,st.index(s)]<0.02).mean()))
