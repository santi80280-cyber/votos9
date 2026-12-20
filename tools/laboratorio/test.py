import pandas as pd, numpy as np, math
exec(open('run.py').read().split("hours={False")[0])   # reutiliza reglas y simulador
T=pd.read_pickle('train.pkl')
def wil(k,n,z=1.96):
    c=(k+z*z/2)/(n+z*z);d=z*math.sqrt(k*(n-k)/n+z*z/4)/(n+z*z);return f"{c-d:.2f}–{c+d:.2f}"
# Candidatas fijadas antes de mirar la prueba: 10 mejores por z con n>=100 y 10 mejores en general
cand=pd.concat([T[T.n>=100].head(10),T.head(10)]).drop_duplicates(['vela','venc','regla','modo','vol'])
cache={}
out=[]
for _,r in cand.iterrows():
    C=int(r.vela)
    if C not in cache: cache[C]=(rules(C),volreg(C)[0])
    R,vr=cache[C]; s0=R[r.regla]; sig=s0 if r.modo=='seguir' else -s0
    m=np.ones(len(D),bool) if r.vol=='todas' else (vr==r.vol)
    te=simulate(sig,int(r.venc),m&D.test.values)
    k=int(te.sum()); n=len(te)
    out.append(dict(estrategia=f"{r.regla} {r.modo} · vela {C}s · venc {int(r.venc)}s · vol {r.vol}",busq_n=int(r.n),busq_acierto=round(r.acierto,3),
                    prueba_n=n,prueba_acierto=round(k/n,3) if n else None,ic=wil(k,n) if n else "",ev_prueba=round((k/n)*PAY-(1-k/n),3) if n else None))
O=pd.DataFrame(out); print(O.to_string(index=False))
print("\nPromedio en prueba (ponderado):",round(sum(O.prueba_acierto*O.prueba_n)/O.prueba_n.sum(),3),"n",O.prueba_n.sum(),"· equilibrio",round(BE,3))
O.to_csv('prueba_sellada.csv',index=False)
