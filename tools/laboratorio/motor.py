import pandas as pd, numpy as np, math
exec(open('run.py').read().split("hours={False")[0])
def wil(k,n,z=1.96):
    if n==0: return "-"
    c=(k+z*z/2)/(n+z*z);d=z*math.sqrt(k*(n-k)/n+z*z/4)/(n+z*z);return f"{c-d:.2f}–{c+d:.2f}"
pm=D.p_motor.values; ok=~np.isnan(pm)
sig=np.where(ok, np.where(pm>=0.5,1,-1),0)
strong=np.where(ok&(np.abs(pm-0.5)>=0.1), sig,0)
emit=np.where(D.estado.isin(['up','down']).values, np.where(D.estado.values=='up',1,-1),0)
print("== Motor actual de la app (lo que calculaba en ese segundo), siguiendo su dirección")
for nm,s in [('dirección del motor',sig),('motor con probabilidad ≥60 %',strong),('dictamen emitido (up/down)',emit)]:
    line=f"{nm:30s}"
    for E in ES:
        a=simulate(s,E,np.ones(len(D),bool)); line+=f" | {E}s {a.mean():.3f} n{len(a)}"
    print(line)
print("\n== Mercado por hora del día (% que sube en 60 s, todas las observaciones)")
f=D.fut60; m=f.notna()&(f!=0)
hh=D[m].groupby('hour').apply(lambda x: f"{(x.fut60>0).mean():.2f}(n{len(x)})")
print(hh.to_dict())
print("\n== Momentum 5 s (racha4 o ruptura20, seguir) por franja horaria, todos los días")
R=rules(5); comb=np.where(R['ruptura20']!=0,R['ruptura20'],R['racha4'])
for lab,hs in [('00-06',range(0,6)),('06-12',range(6,12)),('12-18',range(12,18)),('18-24',range(18,24))]:
    a=simulate(comb,60,D.hour.isin(list(hs)).values); print(f"  {lab}: {a.mean():.2f} n={len(a)} IC {wil(a.sum(),len(a))}")
a=simulate(comb,60,np.ones(len(D),bool)); print(f"  total: {a.mean():.3f} n={len(a)} IC {wil(a.sum(),len(a))} · ops/h ≈ {len(a)/(len(D)*5/3600):.1f}")
