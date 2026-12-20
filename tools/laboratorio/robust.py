import pandas as pd, numpy as np, math
exec(open('run.py').read().split("hours={False")[0])
def wil(k,n,z=1.96):
    if n==0: return "-"
    c=(k+z*z/2)/(n+z*z);d=z*math.sqrt(k*(n-k)/n+z*z/4)/(n+z*z);return f"{c-d:.2f}–{c+d:.2f}"
def ev(sig,E,mask):
    a=simulate(sig,E,mask); return a
print("== Vecindad (seguir): acierto búsqueda | prueba sellada")
for fam in ['ruptura20','racha3','racha4','racha5']:
    for C in (5,10,15):
        R=rules(C); line=f"{fam:10s} vela {C:2d}s:"
        for E in (30,60,120):
            a=ev(R[fam],E,~D.test.values); b=ev(R[fam],E,D.test.values)
            line+=f" | {E:3d}s {a.mean():.2f}(n{len(a)}) {b.mean():.2f}(n{len(b)})"
        print(line)
R=rules(5)
brk=R['ruptura20']; rk=R['racha4']
both=(brk!=0)&(rk!=0); print("\nsolapamiento: ruptura y racha4 a la vez en",both.sum(),"de",(brk!=0).sum(),"rupturas; misma dirección:",(brk[both]==rk[both]).mean().round(2))
comb=np.where(brk!=0,brk,rk)
for nm,s in [('ruptura20',brk),('racha4',rk),('ruptura20 o racha4',comb)]:
    print(f"\n== {nm} · vela 5 s · venc 60 s")
    for lab,m in [('búsqueda',~D.test.values),('sellada',D.test.values)]:
        a=ev(s,60,m); print(f"  {lab}: {a.mean():.3f} n={len(a)} IC {wil(a.sum(),len(a))}")
    for (d,act),x in D[D.test].groupby(['day','act']):
        m=D.index.isin(x.index); a=ev(s,60,m)
        if len(a)>=8: print(f"    {d} {act}: {a.mean():.2f} n={len(a)}")
    for act,x in D[~D.test].groupby('act'):
        m=D.index.isin(x.index); a=ev(s,60,m)
        if len(a)>=8: print(f"    búsqueda {act}: {a.mean():.2f} n={len(a)}")
