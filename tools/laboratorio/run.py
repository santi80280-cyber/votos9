import pandas as pd, numpy as np, math, itertools
D=pd.read_pickle('D.pkl').sort_index()
PAY=0.93; BE=1/(1+PAY)
CS=[5,10,15,30,60]; ES=[30,60,120,300]
tsec=(D.index.astype('int64')//10**9).values
def rules(C):
    g=lambda k: D[f'{k}_{C}'].values
    R={}
    for L in (1,2,3,6,12): R[f'impulso{L}']=np.sign(g(f'ret{L}'))
    R['tendencia_ema']=np.sign(g('ema'))
    rsi,k,pb=g('rsi'),g('k'),g('pb')
    R['rsi_extremo70']=np.where(rsi>70,1,np.where(rsi<30,-1,0))   # +1 = el precio está arriba (sobrecompra)
    R['rsi_extremo80']=np.where(rsi>80,1,np.where(rsi<20,-1,0))
    R['estoc_extremo85']=np.where(k>85,1,np.where(k<15,-1,0))
    R['estoc_extremo95']=np.where(k>95,1,np.where(k<5,-1,0))
    R['bollinger_fuera']=np.where(pb>1,1,np.where(pb<-1,-1,0))
    R['macd_signo']=np.sign(g('macd')); R['macd_cruce']=np.nan_to_num(g('macdx'))
    R['envolvente']=g('engulf'); R['pin_bar']=g('pin')
    st=g('streak')
    for n in (3,4,5): R[f'racha{n}']=np.where(st>=n,1,np.where(st<=-n,-1,0))
    R['ruptura20']=g('brk')
    R['tendencia_y_retroceso']=np.where((g('ema')>0)&(rsi<45),1,np.where((g('ema')<0)&(rsi>55),-1,0))   # comprar caídas en tendencia
    return {k:np.nan_to_num(v).astype(int) for k,v in R.items()}
# volatilidad relativa (terciles definidos solo con días de búsqueda)
def volreg(C):
    a=D[f'atr_{C}']/D.price
    q=a[~D.test].quantile([1/3,2/3]).values
    return np.where(a<q[0],'baja',np.where(a<q[1],'media','alta')), q
def simulate(sig, E, mask):
    """Opera de a una: tras entrar, espera el vencimiento + 3 s. Devuelve resultados (1/0) y horas."""
    fut=D[f'fut{E}'].values
    idx=np.where((sig!=0)&mask&~np.isnan(fut)&(fut!=0)&(D.op.values!='1'))[0]
    res=[]; nxt=-1; seg=D.seg.values
    for i in idx:
        if tsec[i]<nxt: continue
        res.append(int(np.sign(fut[i])==sig[i])); nxt=tsec[i]+E+3
    return np.array(res)
hours={False:(~D.test).sum()*5/3600, True:D.test.sum()*5/3600}
rows=[]
for C in CS:
    R=rules(C); vr,_=volreg(C)
    for (name,s0),E,mode,vf in itertools.product(R.items(),ES,('seguir','contra'),('todas','baja','media','alta')):
        sig=s0 if mode=='seguir' else -s0
        m=np.ones(len(D),bool) if vf=='todas' else (vr==vf)
        tr=simulate(sig,E,m&~D.test.values)
        n=len(tr)
        if n<60: continue
        w=tr.mean(); z=(w-BE)/math.sqrt(BE*(1-BE)/n)
        rows.append(dict(vela=C,venc=E,regla=name,modo=mode,vol=vf,n=n,acierto=w,ev=w*PAY-(1-w),z=z,ops_h=n/hours[False]))
T=pd.DataFrame(rows).sort_values('z',ascending=False)
T.to_pickle('train.pkl')
print("combinaciones evaluadas:",len(T))
from scipy.stats import norm
zb=norm.isf(0.05/len(T)); print("listón con corrección (Bonferroni 5 %): z >",round(zb,2))
print("superan listón:",(T.z>zb).sum(), " con acierto>BE:", (T.acierto>BE).mean().round(3))
print(T.head(25).round(3).to_string(index=False))
# distribución de z vs lo esperable por azar
print("z: media",T.z.mean().round(2),"pct z>2:",(T.z>2).mean().round(3),"(azar≈0.023, aunque las combinaciones se solapan)")
