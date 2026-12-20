# Laboratorio: prepara puntos de decisión cada 5 s con indicadores en velas de 5/10/15/30/60 s y resultados a 30/60/120/300 s.
import pandas as pd, numpy as np
g=pd.read_pickle('../d25b/g.pkl')
g=g[g.precio>0].copy()
g['seg']=((g.epoch_ms.diff()>3000)|(g.activo!=g.activo.shift())).cumsum()
TEST_DAYS={'10-21','10-24','10-25'}
CS=[5,10,15,30,60]; ES=[30,60,120,300]
out=[]
for s,x in g.groupby('seg'):
    if len(x)<600: continue
    act=str(x.activo.iloc[0]); act='Compound Index' if act.startswith('Compound') else ('desconocido' if act.startswith('precio') else act)
    t=pd.to_datetime(x.epoch_ms.values,unit='ms')
    p=pd.Series(x.precio.values,index=t)
    p=p[~p.index.duplicated()].resample('1s').last().ffill(limit=3); p.index=p.index.astype('datetime64[ns]')
    sec=p.index
    ps=p.values
    # puntos de decisión: múltiplos de 5 s
    D=pd.DataFrame(index=sec[(sec.second%5==0)].astype('datetime64[ns]'))
    D['price']=p.reindex(D.index).values
    for E in ES:
        D[f'fut{E}']=p.reindex(D.index+pd.Timedelta(seconds=E)).values-D.price.values
    # app motor (recorded p_sube at that second)
    rec=x.set_index(t)[['p_sube','estado','op_abierta','vela_s']]
    rec=rec[~rec.index.duplicated()]; rec.index=rec.index.astype('datetime64[ns]')
    r2=rec.reindex(D.index,method='ffill',tolerance=pd.Timedelta(seconds=2))
    D['p_motor']=pd.to_numeric(r2.p_sube,errors='coerce'); D['estado']=r2.estado.astype(str); D['op']=r2.op_abierta.astype(str)
    D['vela_app']=pd.to_numeric(r2.vela_s,errors='coerce')
    for C in CS:
        o=p.resample(f'{C}s').ohlc().dropna()
        if len(o)<40: continue
        c=o.close; h=o.high; l=o.low; op_=o.open
        F=pd.DataFrame(index=o.index+pd.Timedelta(seconds=C))   # hora de cierre de la vela
        tr=pd.concat([h-l,(h-c.shift()).abs(),(l-c.shift()).abs()],axis=1).max(axis=1)
        atr=tr.ewm(alpha=1/14,adjust=False).mean()
        F['atr']=atr.values
        for L in (1,2,3,6,12): F[f'ret{L}']=((c-c.shift(L))/atr).values
        F['ema']=((c.ewm(span=5,adjust=False).mean()-c.ewm(span=13,adjust=False).mean())/atr).values
        d=c.diff(); up=d.clip(lower=0).ewm(alpha=1/14,adjust=False).mean(); dn=(-d.clip(upper=0)).ewm(alpha=1/14,adjust=False).mean()
        F['rsi']=(100-100/(1+up/dn.replace(0,np.nan))).values
        hh=h.rolling(14).max(); ll=l.rolling(14).min(); F['k']=((c-ll)/(hh-ll)*100).values
        m=c.rolling(20).mean(); sd=c.rolling(20).std(ddof=0); F['pb']=((c-m)/(2*sd)).values
        macd=c.ewm(span=12,adjust=False).mean()-c.ewm(span=26,adjust=False).mean(); hist=macd-macd.ewm(span=9,adjust=False).mean()
        F['macd']=(hist/atr).values; F['macdx']=np.sign(hist).diff().values/2
        body=c-op_; pb_=c.shift(); po=op_.shift()
        eng=np.where((body>0)&(po>pb_)&(c>=po)&(op_<=pb_),1,np.where((body<0)&(po<pb_)&(c<=po)&(op_>=pb_),-1,0))
        F['engulf']=eng
        rng=(h-l).replace(0,np.nan); upw=h-np.maximum(op_,c); low=np.minimum(op_,c)-l
        F['pin']=np.where((body.abs()<0.35*rng)&(low>1.8*body.abs())&(low>upw),1,np.where((body.abs()<0.35*rng)&(upw>1.8*body.abs())&(upw>low),-1,0))
        col=np.sign(body).values; st=np.zeros(len(col))
        for i in range(1,len(col)): st[i]=st[i-1]+col[i] if (col[i]!=0 and np.sign(st[i-1])==col[i]) else col[i]
        F['streak']=st
        F['brk']=np.where(c>h.shift().rolling(20).max(),1,np.where(c<l.shift().rolling(20).min(),-1,0))
        F.columns=[f'{k}_{C}' for k in F.columns]
        L_=D.reset_index().rename(columns={'index':'ts'}).sort_values('ts'); L_['ts']=L_.ts.astype('datetime64[ns]')
        R_=F.reset_index().rename(columns={'index':'tc'}).sort_values('tc'); R_['tc']=R_.tc.astype('datetime64[ns]')
        D=pd.merge_asof(L_,R_,left_on='ts',right_on='tc',direction='backward',tolerance=pd.Timedelta(seconds=C*2)).drop(columns='tc').set_index('ts')
    D['seg']=s; D['act']=act
    loc=D.index-pd.Timedelta(hours=5); D['day']=loc.strftime('%m-%d'); D['hour']=loc.hour
    D['test']=D.day.isin(TEST_DAYS)
    out.append(D)
D=pd.concat(out); D=D[D.price.notna()]
D.to_pickle('D.pkl'); print(D.shape, D.test.mean().round(3), D.groupby('test').size().to_dict())
