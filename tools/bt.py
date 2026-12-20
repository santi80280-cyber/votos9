import pandas as pd, numpy as np, math, sys
def wil(k,n,z=1.96):
    if n==0: return "-"
    c=(k+z*z/2)/(n+z*z);d=z*math.sqrt(k*(n-k)/n+z*z/4)/(n+z*z);return f"[{c-d:.3f}-{c+d:.3f}]"
g=pd.read_pickle('../d25b/g.pkl')
g=g[~g.activo.astype(str).str.startswith('precio')]
g['seg']=((g.epoch_ms.diff()>3000)|(g.activo!=g.activo.shift())).cumsum()
def ema(a,n):
    k=2/(n+1); o=np.empty(len(a)); o[0]=a[0]
    for i in range(1,len(a)): o[i]=a[i]*k+o[i-1]*(1-k)
    return o
rows=[]
for s,x in g.groupby('seg'):
    t=x.epoch_ms.values; p=x.precio.values; op=x.op_abierta.astype(str).values
    if len(p)<500: continue
    for i in range(300,len(p)-70,5):
        P=p[i-300:i+1]
        # --- AnalisisTecnico.evaluar (ticks = muestras de 1 s; velas de 5 ticks)
        V=[(P[j],P[j:j+5].max(),P[j:j+5].min(),P[j+4]) for j in range(0,len(P)-5,5)]
        d=np.diff(P[-8:]); ag=d.clip(0).mean(); al=(-d.clip(None,0)).mean(); rsi=100.0 if al==0 else 100-100/(1+ag/al)
        ks=[]
        for j in range(5,len(V)+1):
            sub=V[j-5:j]; lo=min(v[2] for v in sub); hi=max(v[1] for v in sub); ks.append(50 if hi==lo else (sub[-1][3]-lo)/(hi-lo)*100)
        sk=ks[-1]; sd=np.mean(ks[-3:])
        trs=[max(V[j][1]-V[j][2],abs(V[j][1]-V[j-1][3]),abs(V[j][2]-V[j-1][3])) for j in range(1,len(V))]
        atr_ok=np.mean(trs[-14:])>=np.mean(trs)*0.85
        w20=P[-20:]; m=w20.mean(); sdv=w20.std(); bi,bs=m-2*sdv,m+2*sdv
        seg30=P[-30:]; so,re_=seg30.min(),seg30.max(); rg=(re_-so) or 1e-9
        er,el=ema(P,8),ema(P,18); ml=er-el; sg=ema(ml,6)
        fa,sl=ema(P,10)[-1],ema(P,35)[-1]; thr=np.std(P[-20:])*0.10
        tend="ALCISTA" if fa-sl>thr else ("BAJISTA" if fa-sl<-thr else "LATERAL")
        pa=P[-1]; S={}
        S['RSI']="CALL" if rsi<=28 else ("PUT" if rsi>=72 else None)
        S['ESTOCASTICO']="CALL" if (sk<=22 and sk>sd) else ("PUT" if (sk>=78 and sk<sd) else None)
        if pa<=bi: S['BOLLINGER']="CALL"
        elif pa>=bs: S['BOLLINGER']="PUT"
        elif tend=="BAJISTA" and pa>=m: S['BOLLINGER']="PUT"
        elif tend=="ALCISTA" and pa<=m: S['BOLLINGER']="CALL"
        else: S['BOLLINGER']=None
        S['SOP_RES']="CALL" if abs(pa-so)/rg<0.15 else ("PUT" if abs(pa-re_)/rg<0.15 else None)
        S['MACD']="CALL" if ml[-1]>sg[-1] else "PUT"
        a,b=V[-1],V[-2]; cu=abs(a[3]-a[0]); ra=(a[1]-a[2]) or 1e-9; pat=None
        if b[3]<b[0] and a[3]>a[0] and a[3]>=b[0] and a[0]<=b[3]: pat="EA"
        elif b[3]>b[0] and a[3]<a[0] and a[0]>=b[3] and a[3]<=b[0]: pat="EB"
        elif cu<0.35*ra:
            if min(a[0],a[3])-a[2]>1.8*cu: pat="EA"
            elif a[1]-max(a[0],a[3])>1.8*cu: pat="EB"
        S['VELA']="CALL" if pat=="EA" and tend!="BAJISTA" else ("PUT" if pat=="EB" and tend!="ALCISTA" else None)
        chase=False
        if (pa<=bi*1.0002) or rsi<30:
            if S['MACD']=="PUT": S['MACD']=None; chase=True
        if (pa>=bs*0.9998) or rsi>70:
            if S['MACD']=="CALL": S['MACD']=None; chase=True
        S['TENDENCIA']={"ALCISTA":"CALL","BAJISTA":"PUT"}.get(tend)
        if not atr_ok: continue
        sc=sum(1 for v in S.values() if v=="CALL"); sp=sum(1 for v in S.values() if v=="PUT")
        dfin,conf=(("CALL",sc/(sc+sp)) if sc>sp else (("PUT",sp/(sc+sp)) if sp>sc else (None,0.5))) if sc+sp else (None,0)
        do=None; kind=""
        if dfin and conf>=0.52: do=dfin; kind="confluencia"
        elif S['BOLLINGER']=="CALL" and S['ESTOCASTICO']=="CALL": do="CALL"; kind="rebote"
        elif S['BOLLINGER']=="PUT" and S['ESTOCASTICO']=="PUT": do="PUT"; kind="rebote"
        if not do: continue
        if not any(S.get(k)==do for k in ['RSI','ESTOCASTICO','VELA','SOP_RES','BOLLINGER','MACD']): continue
        dr=1 if do=="CALL" else -1
        # shadow ~2.5 s -> 3 muestras de 1 s
        sh=p[i+1:i+4]; favor=np.mean([(q>=pa) if dr>0 else (q<=pa) for q in sh])
        rev=(sh[-1]<sh[-2]) if dr>0 else (sh[-1]>sh[-2])
        shadow_ok= favor>=0.70 and not rev
        # resultado: entrando sin shadow (en i) y con shadow (en i+3)
        def res(e):
            j=np.searchsorted(t,t[e]+60000)
            if j>=len(t) or abs(t[j]-t[e]-60000)>2000 or op[e]=='1' or op[j]=='1': return None
            mv=(p[j]-p[e])*dr
            return None if mv==0 else int(mv>0)
        r0=res(i); r3=res(i+3)
        extreme = (S['RSI'] is not None) or (pa<=bi) or (pa>=bs)
        contra_ext = extreme and ((S['RSI']=="CALL" or pa<=bi) and dr>0 or (S['RSI']=="PUT" or pa>=bs) and dr<0)
        rows.append(dict(t=t[i],seg=s,act=x.activo.iloc[0],dir=dr,kind=kind,conf=conf,shadow=shadow_ok,r0=r0,r3=r3,contra=contra_ext,extreme=extreme,tend=tend,sec=pd.Timestamp(t[i],unit='ms').second))
R=pd.DataFrame(rows); R.to_pickle('bt.pkl')
def rep(n,x,c='r0'):
    x=x[x[c].notna()]; print(f"{n:55s} n={len(x):5d} acierto={x[c].mean() if len(x) else 0:.3f} {wil(int(x[c].sum()),len(x))}")
print("Puntos evaluados cada 5 s con entrada del bot:",len(R))
rep("Bot (sin IA), entrando de inmediato",R)
rep("Bot con validación shadow aprobada (entrada a +3 s)",R[R.shadow],'r3')
rep("Bot con shadow RECHAZADA (si hubiera entrado a +3 s)",R[~R.shadow],'r3')
rep("  tipo confluencia",R[R.kind=='confluencia']); rep("  tipo rebote (Bollinger+estocástico)",R[R.kind=='rebote'])
rep("  en extremo, operando el giro (anti-rebote)",R[R.contra]); rep("  en extremo, siguiendo el extremo",R[R.extreme&~R.contra])
rep("  fuera de extremo",R[~R.extreme])
rep("  segundos 57–02 del minuto",R[(R.sec>=57)|(R.sec<=2)]); rep("  resto de segundos",R[(R.sec<57)&(R.sec>2)])
for a,x in R.groupby('act'): rep("  activo "+a,x)
