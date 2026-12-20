import pandas as pd, numpy as np, math
def wil(k,n,z=1.96):
    if n==0: return ""
    c=(k+z*z/2)/(n+z*z);d=z*math.sqrt(k*(n-k)/n+z*z/4)/(n+z*z);return f"[{c-d:.2f}-{c+d:.2f}]"
I=pd.read_pickle('ind.pkl').sort_values('ms')
I['day']=(pd.to_datetime(I.ms,unit='ms')-pd.Timedelta(hours=5)).dt.strftime('%d')
M=I[I.fut.notna()&(I.fut!=0)].copy(); M['upf']=(M.fut>0).astype(int)
print("== MERCADO: % de veces que el precio SUBE 60 s después (n efectivo ≈ n/6)")
def zone(df,name,mask):
    x=df[mask]; n=len(x); k=x.upf.sum(); neff=max(1,n//6)
    print(f"{name:40s} n={n:5d} sube={k/n:.3f} CI~{wil(round(k/n*neff),neff)} por día:", " ".join(f"{d}:{y.upf.mean():.2f}" for d,y in x.groupby('day') if len(y)>=40))
zone(M,"todas",M.rsi>0)
for nm,ms in [("RSI>70",M.rsi>70),("RSI<30",M.rsi<30),("Estoc %K>85",M.k>85),("Estoc %K<15",M.k<15),("Bollinger pb>1",M.pb>1),("Bollinger pb<-1",M.pb<-1),("Ext>2 ATR",M.ext>2),("Ext<-2 ATR",M.ext<-2),
   ("%K>85 y RSI>65",(M.k>85)&(M.rsi>65)),("%K<15 y RSI<35",(M.k<15)&(M.rsi<35))]: zone(M,nm,ms)

# ----- app signals
h=pd.read_csv('hist.csv',engine='python',on_bad_lines='skip')
h=h[h.resultado.isin(['acierto','fallo'])].copy()
h['real']=(h.tocada=='si')&(h.fuente_resultado=='olymp')
h=h[h.real | h.aprendizaje.astype(str).str.startswith('si') | (h.aprendizaje.isna()&(h.tocada!='si'))]
h['epoch_ms']=h.epoch_ms.astype('int64'); h=h.sort_values('epoch_ms')
J=pd.merge_asof(h,I[['ms','rsi','k','pb','ext','tr5','trend','rsl','seg']].sort_values('ms'),left_on='epoch_ms',right_on='ms',direction='backward',tolerance=6000)
J=J[J.rsi.notna()].copy(); J['win']=(J.resultado=='acierto').astype(int); J['s']=np.where(J.direccion=='SUBE',1,-1)
print("\n== SEÑALES DE LA APP unidas a indicadores:",len(J),"(reales",J.real.sum(),")")
def rep(name,x):
    print(f"{name:52s} n={len(x):5d} acierto={x.win.mean() if len(x) else 0:.3f} {wil(x.win.sum(),len(x))}   reales: {x[x.real].win.mean() if x.real.sum() else float('nan'):.2f} n={x.real.sum()}")
rep("todas",J)
ob=(J.rsi>70)|(J.k>85)|(J.pb>1); os_=(J.rsi<30)|(J.k<15)|(J.pb<-1)
J['zona']=np.where(ob&~os_,'sobrecompra',np.where(os_&~ob,'sobreventa','normal'))
for z in ['normal','sobrecompra','sobreventa']:
    x=J[J.zona==z]; rep(f"zona {z}",x)
    if z!='normal':
        cont = (x.s==1) if z=='sobrecompra' else (x.s==-1)
        rep(f"   a favor del extremo (sigue: {'SUBE' if z=='sobrecompra' else 'BAJA'})",x[cont]); rep(f"   contra el extremo (giro: {'BAJA' if z=='sobrecompra' else 'SUBE'})",x[~cont])
print()
for nm,ms in [("RSI>70",J.rsi>70),("RSI<30",J.rsi<30),("%K>85",J.k>85),("%K<15",J.k<15),("pb>1",J.pb>1),("pb<-1",J.pb<-1)]:
    x=J[ms]; upz=nm in("RSI>70","%K>85","pb>1")
    cont=(x.s==1) if upz else (x.s==-1)
    rep(f"{nm} siguiendo",x[cont]); rep(f"{nm} girando",x[~cont])
J.to_pickle('J.pkl')
