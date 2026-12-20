import pandas as pd, numpy as np, re
g=pd.read_pickle('g.pkl').reset_index(drop=True)
for c in ['atr','p_sube','vol_ratio','proy']+[f'f{i}' for i in range(9)]+['v_env','v_pin','v_3','v_grande','v_doji']:
    g[c]=pd.to_numeric(g[c],errors='coerce')
g['vela_s']=pd.to_numeric(g.vela_s,errors='coerce').fillna(5).astype(int)
known=["Compound Index","Asia Composite Index","Crypto Composite Index","Europe Composite Index","Commodity Composite Index","Altcoin Index","Halal Market Axis"]
def norm(a):
    a=str(a).strip()
    if a.startswith('precio') or not a or a=='nan': return None
    if a.endswith('.') or a.endswith('…'):
        p=a.rstrip('.… ').lower(); m=[k for k in known if k.lower().startswith(p)]
        return m[0] if len(m)==1 else None
    return a
g['asset']=g.activo.map(norm)
g['seg']=((g.epoch_ms.diff()>8000)|(g.asset!=g.asset.shift())|(g.vela_s!=g.vela_s.shift())).cumsum()
clip=lambda x: float(np.clip(x,-5,5))
out=[]; skipped={}
for s,x in g.groupby('seg'):
    a=x.asset.iloc[0]
    if int(x.vela_s.iloc[0]) not in (5,10,15): continue
    if a is None or len(x)<200: continue
    x=x.reset_index(drop=True)
    t=x.epoch_ms.values; p=x.precio.values
    vs=int(x.vela_s.iloc[0]); b=t//(vs*1000)
    # candles from samples: per 5s bin
    bins={}
    for ti,pi,bi in zip(t,p,b):
        if bi in bins: o,h,l,c=bins[bi]; bins[bi]=(o,max(h,pi),min(l,pi),pi)
        else: bins[bi]=(pi,pi,pi,pi)
    keys=sorted(bins)
    idx={k:i for i,k in enumerate(keys)}
    O=np.array([bins[k] for k in keys])
    lastslot=-1
    for i in range(len(x)):
        if b[i]==lastslot: continue
        lastslot=b[i]
        # closed candles = bins strictly before current bin, contiguous
        ci=idx[b[i]]
        if ci<13: continue
        if keys[ci]-keys[ci-13]!=13: continue   # gap
        cl=O[ci-13:ci]  # 13 closed candles, oldest first
        atr=x.atr[i]
        if not atr>0 or np.isnan(x.f0[i]): continue
        if str(x.op_abierta[i])=='1': continue
        # label: price 60 s later
        j=np.searchsorted(t,t[i]+60000)
        if j>=len(t) or abs(t[j]-(t[i]+60000))>2000: continue
        if str(x.op_abierta[j])=='1': continue
        mv=p[j]-p[i]
        if abs(mv)<0.25*atr: continue
        v=[float(x[f'f{k}'][i]) for k in range(9)]+[float(x[c][i]) for c in ['v_env','v_pin','v_3','v_grande','v_doji']]
        for jj in range(1,7):
            o,h,l,c=cl[-jj]; v+= [clip((c-o)/atr),clip((h-max(o,c))/atr),clip((min(o,c)-l)/atr)]
        hi=cl[-12:,1].max(); lo=cl[-12:,2].min(); cc=cl[-1,3]
        v.append(float((cc-lo)/(hi-lo)*2-1) if hi>lo else 0.0)
        v.append(clip((cc-cl[-7,3])/atr)); v.append(clip((cc-cl[-13,3])/atr))
        vr=x.vol_ratio[i]; v.append(clip((vr if vr==vr else 1.0)-1.0)); pr=x.proy[i]; v.append(clip((pr if pr==pr else 0.0)/atr))
        assert len(v)==37
        d="SUBE" if x.p_sube[i]>=0.5 else "BAJA"
        out.append(f"g{t[i]},{t[i]},{a},{x.vela_s[i]},60,huella-1,{d},{1 if mv>0 else 0},grabacion,si,"+";".join(f"{q:.3f}" for q in v)+",")
hdr="pattern_id,epoch_ms,activo,vela_s,horizonte_s,version,direccion,sube,fuente,calidad,huella,cuenta"
import collections
print(len(out), collections.Counter(l.split(',')[2] for l in out), collections.Counter(l.split(',')[3] for l in out))
open('/home/claude/Senales60sAndroid/app/src/main/assets/patrones_base.csv','w').write(hdr+"\n"+"\n".join(out)+"\n")
