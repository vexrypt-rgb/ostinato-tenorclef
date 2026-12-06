import gzip,math,sys
def rows(f,col):
    out={}
    for line in gzip.open(f,'rt'):
        if line[0] in '#@': continue
        c=line.split('|')
        if len(c)<4: continue
        out[int(c[0])]=tuple(map(float,c[col].split(',')[:3]))
    return out
view=rows(sys.argv[1],2); own=rows(sys.argv[2],1)
moving=[t for t in own if t-1 in own and math.dist(own[t],own[t-1])>0.1]
for off in range(-3,6):
    e=sorted(math.dist(view[t+off],own[t]) for t in moving if t+off in view)
    if e: print('view lags own by',off,'n',len(e),'median %.3f p90 %.3f'%(e[len(e)//2],e[int(len(e)*.9)]))
