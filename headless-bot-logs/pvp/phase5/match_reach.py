import sys,math,gzip,os,re,datetime
run=sys.argv[1]
def sec(hms): h,m,s=map(int,hms.split(':')); return h*3600+m*60+s
att={}
for bot in os.listdir(run+'/fights'):
    for f in sorted(os.listdir(run+'/fights/'+bot)):
        t0=sec(f.split('-')[2][:2]+':'+f.split('-')[2][2:4]+':'+f.split('-')[2][4:6])
        for line in gzip.open(run+'/fights/'+bot+'/'+f,'rt'):
            if line[0] in '#@': continue
            c=line.rstrip('\n').split('|')
            if len(c)<8 or 'A' not in c[-1]: continue
            m=c[1].split(','); t=c[2].split(',')
            mx,my,mz=map(float,m[:3]); tx,ty,tz=map(float,t[:3])
            ey=my+1.62
            cx=min(max(mx,tx-.3),tx+.3); cy=min(max(ey,ty),ty+1.8); cz=min(max(mz,tz-.3),tz+.3)
            d=math.dist((mx,ey,mz),(cx,cy,cz))
            tv=math.hypot(float(t[3]),float(t[5])); mv=math.hypot(float(m[3]),float(m[5]))
            att.setdefault(bot,[]).append((t0+int(c[0])/20,d,f,int(c[0]),tv,mv,m[12],t[12]))
near=far=0
for line in open(run+'/server.log'):
    r=re.search(r'\[(\d\d:\d\d:\d\d) INFO\]: Grim \? (\S+) failed Reach \(x\d+\) ([\d.]+)',line)
    if not r: continue
    ts=sec(r.group(1)); bot=r.group(2); g=float(r.group(3))
    c=[a for a in att.get(bot,[]) if ts-1.5<=a[0]<=ts+1.0]
    best=max((a[1] for a in c),default=None)
    if best is not None and best>=2.6: far+=1
    else: near+=1
    print(r.group(1),bot,'grim %.3f'%g,'cands',' '.join('%.2f(tv%.2f mv%.2f %s/%s)'%(a[1],a[4],a[5],a[6],a[7]) for a in c))
print('flags with a >=2.6 attack nearby',far,'without',near)
