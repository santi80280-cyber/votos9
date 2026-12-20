# Laboratorio 2: estrategias publicadas para OPCIONES BINARIAS, reglas tal cual las fuentes.
import pandas as pd, numpy as np, math
from scipy.stats import norm
g=pd.read_pickle('../d25b/g.pkl'); g=g[g.precio>0].copy()
g['seg5']=((g.epoch_ms.diff()>3000)|(g.activo!=g.activo.shift())).cumsum()
g['seg60']=((g.epoch_ms.diff()>90000)|(g.activo!=g.activo.shift())).cumsum()
TEST_DAYS={'10-21','10-24','10-25'}; PAY=0.93; BE=1/(1+PAY)
def ema(s,n): return s.ewm(span=n,adjust=False).mean()
def rsi(c,n=14):
    d=c.diff(); u=d.clip(lower=0).ewm(alpha=1/n,adjust=False).mean(); v=(-d.clip(upper=0)).ewm(alpha=1/n,adjust=False).mean()
    return 100-100/(1+u/v.replace(0,np.nan))
def cross_up(a,b): return (a>b)&(a.shift()<=b.shift())
def cross_dn(a,b): return (a<b)&(a.shift()>=b.shift())
def signals(o,C):
    c,h,l,op=o.close,o.high,o.low,o.open
    S={}
    m20=c.rolling(20).mean(); sd=c.rolling(20).std(ddof=0)
    # 1 QuantConnect (Jamie Waters): cierre fuera de BB(20, 2.6) -> operar en contra, 60 s
    S['1_BB20_2.6_contra']=np.where(c>m20+2.6*sd,-1,np.where(c<m20-2.6*sd,1,0))
    # 2 Tradingpedia: sale de BB(20,2) y vuelve a entrar -> en contra (+ filtro ADX<20 en variante)
    up_out=(c.shift()>m20.shift()+2*sd.shift())&(c<=m20+2*sd); dn_out=(c.shift()<m20.shift()-2*sd.shift())&(c>=m20-2*sd)
    S['2_BB20_reentrada_contra']=np.where(up_out,-1,np.where(dn_out,1,0))
    tr=pd.concat([h-l,(h-c.shift()).abs(),(l-c.shift()).abs()],axis=1).max(axis=1)
    def adx(n):
        upm=h.diff(); dnm=-l.diff()
        pdm=np.where((upm>dnm)&(upm>0),upm,0.0); ndm=np.where((dnm>upm)&(dnm>0),dnm,0.0)
        atr=tr.ewm(alpha=1/n,adjust=False).mean()
        pdi=100*pd.Series(pdm,index=c.index).ewm(alpha=1/n,adjust=False).mean()/atr; ndi=100*pd.Series(ndm,index=c.index).ewm(alpha=1/n,adjust=False).mean()/atr
        dx=100*(pdi-ndi).abs()/(pdi+ndi).replace(0,np.nan); return dx.ewm(alpha=1/n,adjust=False).mean()
    a14=adx(14); a20=adx(20)
    S['2b_BB20_reentrada_ADX<20']=np.where(a14<20,S['2_BB20_reentrada_contra'],0)
    # 3 Kolková & Lenertová (2016): BB 3 desviaciones + filtro MACD -> en contra
    macd=ema(c,12)-ema(c,26); hist=macd-ema(macd,9)
    S['3_BB3sd_MACD_contra']=np.where((c>m20+3*sd)&(hist<hist.shift()),-1,np.where((c<m20-3*sd)&(hist>hist.shift()),1,0))
    S['3b_BB2sd_contra']=np.where(c>m20+2*sd,-1,np.where(c<m20-2*sd,1,0))
    # 4 IQ Option blog: RSI(14) cerca de 85/15 + cruce del Centro de Gravedad (10)
    r14=rsi(c,14)
    w=np.arange(1,11)
    cg=c.rolling(10).apply(lambda x: -np.dot(w,x[::-1])/x.sum(),raw=True); cgs=cg.shift()
    S['4_RSI85-15_CoG']=np.where((r14<20)&cross_up(cg,cgs),1,np.where((r14>80)&cross_dn(cg,cgs),-1,0))
    # 5 IQ Option blog: canales tranquilos ADX(20)<30 + RSI 30/70 -> en contra
    S['5_ADX20<30_RSI30-70']=np.where((a20<30)&(r14<=30),1,np.where((a20<30)&(r14>=70),-1,0))
    # 6 IQ Option blog: Vortex(14) + TSI(25,13,13) cruzan en la misma dirección (ventana 3 velas)
    vmp=(h-l.shift()).abs().rolling(14).sum(); vmm=(l-h.shift()).abs().rolling(14).sum(); trs=tr.rolling(14).sum()
    vip,vim=vmp/trs,vmm/trs
    mtm=c.diff(); tsi=100*ema(ema(mtm,25),13)/ema(ema(mtm.abs(),25),13); tss=ema(tsi,13)
    vu=cross_up(vip,vim).rolling(3).max()>0; vd=cross_dn(vip,vim).rolling(3).max()>0
    tu=cross_up(tsi,tss).rolling(3).max()>0; td=cross_dn(tsi,tss).rolling(3).max()>0
    S['6_Vortex_TSI']=np.where(vu&tu&(cross_up(vip,vim)|cross_up(tsi,tss)),1,np.where(vd&td&(cross_dn(vip,vim)|cross_dn(tsi,tss)),-1,0))
    # 7 TradingView "Binary Options Pro Helper": cruce EMA 7/21 + RSI<30/>70 + doble suelo/techo (últimas 3 velas)
    e7,e21=ema(c,7),ema(c,21); atr14=tr.ewm(alpha=1/14,adjust=False).mean()
    lowmin=l.rolling(10).min(); dbl_b=((l.rolling(3).min()-l.shift(3).rolling(7).min()).abs()<0.2*atr14)
    dbl_t=((h.rolling(3).max()-h.shift(3).rolling(7).max()).abs()<0.2*atr14)
    xu=cross_up(e7,e21).rolling(3).max()>0; xd=cross_dn(e7,e21).rolling(3).max()>0
    S['7_EMA7-21_RSI_doble']=np.where(xu&(r14.rolling(3).min()<30)&dbl_b,1,np.where(xd&(r14.rolling(3).max()>70)&dbl_t,-1,0))
    # 8 TradingView "[SMT] Binary Option 1 Minute": filtro EMA de (MA rápida − MA lenta) cruza cero (supuesto 5/13, filtro 3)
    diff=c.rolling(5).mean()-c.rolling(13).mean(); flt=ema(diff,3)
    S['8_SMT_MA_cruce']=np.where((flt>0)&(flt.shift()<=0),1,np.where((flt<0)&(flt.shift()>=0),-1,0))
    # 9 Tradingpedia doble estocástico (9,3,3) y (21,9,9) cruzando en zona 20/80
    def stoch(n,k,d):
        kk=((c-l.rolling(n).min())/(h.rolling(n).max()-l.rolling(n).min())*100).rolling(k).mean(); return kk,kk.rolling(d).mean()
    k1,d1=stoch(9,3,3); k2,d2=stoch(21,9,9)
    c1u=cross_up(k1,d1).rolling(3).max()>0; c2u=cross_up(k2,d2).rolling(3).max()>0
    c1d=cross_dn(k1,d1).rolling(3).max()>0; c2d=cross_dn(k2,d2).rolling(3).max()>0
    S['9_doble_estocastico']=np.where(c1u&c2u&(k1.rolling(3).min()<=20)&(k2.rolling(3).min()<=20),1,np.where(c1d&c2d&(k1.rolling(3).max()>=80)&(k2.rolling(3).max()>=80),-1,0))
    # 10 Heikin-Ashi continuación (daytrading.com; usado en el hilo de ProRealCode): 3 velas HA del mismo color sin mecha contraria
    hac=(op+h+l+c)/4; vals=np.empty(len(hac)); oc=((op+c)/2).to_numpy(); hv=hac.to_numpy()
    for i in range(len(vals)): vals[i]=oc[i] if i==0 else (vals[i-1]+hv[i-1])/2
    hao=pd.Series(vals,index=c.index); hah=pd.concat([h,hao,hac],axis=1).max(axis=1); hal=pd.concat([l,hao,hac],axis=1).min(axis=1)
    bull=(hac>hao)&((np.minimum(hao,hac)-hal)<=1e-12*0+0.05*(hah-hal)); bear=(hac<hao)&((hah-np.maximum(hao,hac))<=0.05*(hah-hal))
    S['10_HeikinAshi_3_continuacion']=np.where(bull.rolling(3).sum()==3,1,np.where(bear.rolling(3).sum()==3,-1,0))
    # 11 MHI 1 (bots catalogadores IQ Option): minoría de colores de las 3 últimas velas M1 del cuadrante anterior, entrada en la 1.ª vela del cuadrante (sin gale)
    if C==60:
        col=np.sign(c-op)
        mins=pd.Series(c.index.minute,index=c.index)
        # señal en el cierre de la vela que termina el cuadrante (minuto %5 == 4) => entra en la 1.ª vela del siguiente
        s3=col.rolling(3).sum()
        mhi=np.where((mins%5==4)&(col.rolling(3).apply(lambda x: (x!=0).all(),raw=True)==1), -np.sign(s3), 0)
        S['11_MHI1_minoria']=mhi
    return {k:pd.Series(v,index=c.index).fillna(0).astype(int) for k,v in S.items()}
rows=[]
for C,segcol,lim in ((5,'seg5',3),(60,'seg60',90)):
  for s,x in g.groupby(segcol):
    if len(x)<900: continue
    t=pd.to_datetime(x.epoch_ms.values,unit='ms'); p=pd.Series(x.precio.values,index=t)
    p=p[~p.index.duplicated()].resample('1s').last().ffill(limit=lim); p.index=p.index.astype('datetime64[ns]')
    opn=pd.Series(x.op_abierta.astype(str).values,index=t); opn=opn[~opn.index.duplicated()]; opn.index=opn.index.astype('datetime64[ns]')
    opn=opn.reindex(p.index,method='ffill')
    if True:
        o=p.resample(f'{C}s').ohlc().dropna()
        if len(o)<40: continue
        S=signals(o,C)
        close_t=o.index+pd.Timedelta(seconds=C)
        for name,sig in S.items():
            for E in ((60,) if C==5 else (60,120,180,300)):
                for ti,v in zip(close_t[sig.values!=0],sig.values[sig.values!=0]):
                    pe=p.get(ti); px=p.get(ti+pd.Timedelta(seconds=E))
                    if pe is None or px is None or np.isnan(pe) or np.isnan(px) or px==pe: continue
                    if opn.get(ti)=='1' or opn.get(ti+pd.Timedelta(seconds=E))=='1': continue
                    rows.append(dict(seg=f'{C}-{s}',act=str(x.activo.iloc[0]),t=ti,vela=C,venc=E,estrategia=name,win=int(np.sign(px-pe)==v)))
R=pd.DataFrame(rows).sort_values('t')
R['day']=(R.t-pd.Timedelta(hours=5)).dt.strftime('%m-%d'); R['test']=R.day.isin(TEST_DAYS)
# una operación a la vez por estrategia/configuración
keep=[]
for key,x in R.groupby(['estrategia','vela','venc']):
    nxt=pd.Timestamp(0); E=key[2]
    for i,r in x.iterrows():
        if r.t<nxt: continue
        keep.append(i); nxt=r.t+pd.Timedelta(seconds=E+3)
R=R.loc[keep]; R.to_pickle('lab2.pkl')
def wil(k,n,z=1.96):
    if n==0: return "-"
    c=(k+z*z/2)/(n+z*z);d=z*math.sqrt(k*(n-k)/n+z*z/4)/(n+z*z);return f"{c-d:.2f}–{c+d:.2f}"
out=[]
for key,x in R.groupby(['estrategia','vela','venc']):
    n=len(x); k=x.win.sum(); z=(k/n-BE)/math.sqrt(BE*(1-BE)/n) if n else 0
    xt=x[x.test]
    out.append(dict(estrategia=key[0],vela=key[1],venc=key[2],n=n,acierto=round(k/n,3),ic=wil(k,n),ev=round(k/n*PAY-(1-k/n),3),z=round(z,2),
                    sellada=f"{xt.win.mean():.2f} (n{len(xt)})" if len(xt) else "-"))
O=pd.DataFrame(out).sort_values(['estrategia','vela','venc'])
zb=norm.isf(0.05/len(O)); print("configuraciones:",len(O)," listón Bonferroni z >",round(zb,2)," equilibrio",round(BE,3))
print(O.to_string(index=False)); O.to_csv('lab2_resultados.csv',index=False)
