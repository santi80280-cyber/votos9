import pandas as pd, numpy as np
g=pd.read_pickle('g.pkl')
g['seg']=((g.epoch_ms.diff()>8000)|(np.log10(g.precio).astype(int).diff()!=0)).cumsum()
rows=[]
for s,x in g.groupby('seg'):
    if len(x)<400: continue
    t=pd.to_datetime(x.epoch_ms,unit='ms'); p=pd.Series(x.precio.values,index=t)
    o=p.resample('5s').ohlc().dropna()
    if len(o)<60: continue
    c=o.close; d=c.diff()
    up=d.clip(lower=0).ewm(alpha=1/14,adjust=False).mean(); dn=(-d.clip(upper=0)).ewm(alpha=1/14,adjust=False).mean()
    rsi=100-100/(1+up/dn.replace(0,np.nan))
    hh=o.high.rolling(14).max(); ll=o.low.rolling(14).min(); k=(c-ll)/(hh-ll)*100
    m=c.rolling(20).mean(); sd=c.rolling(20).std(ddof=0); pb=(c-m)/(2*sd)
    tr=pd.concat([o.high-o.low,(o.high-c.shift()).abs(),(o.low-c.shift()).abs()],axis=1).max(axis=1); atr=tr.rolling(14).mean()
    e20=c.ewm(span=20,adjust=False).mean(); ext=(c-e20)/atr
    e5=c.ewm(span=5,adjust=False).mean(); e13=c.ewm(span=13,adjust=False).mean()
    # longer context: 1-min trend (60 candles = 5 min) slope sign
    tr5=(c-c.shift(60))/atr
    rsi_slope=rsi-rsi.shift(2)
    fut=c.shift(-12)-c   # 60 s later (12 candles)
    df=pd.DataFrame(dict(c=c,rsi=rsi,k=k,pb=pb,ext=ext,atr=atr,tr5=tr5,trend=(e5-e13)/atr,rsl=rsi_slope,fut=fut,seg=s))
    df['ms']=((df.index-pd.Timestamp(0)).total_seconds()*1000).astype('int64')+5000  # candle close time
    rows.append(df.iloc[30:])
I=pd.concat(rows).dropna(subset=['rsi','k','pb','atr'])
I.to_pickle('ind.pkl'); print(len(I), I.seg.nunique())
