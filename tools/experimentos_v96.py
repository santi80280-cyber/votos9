#!/usr/bin/env python3
"""
Experimentos preregistrados de la v9.6 (fuera del teléfono). Cada uno tiene hipótesis, métrica y variantes fijadas
ANTES de mirar el resultado; se registran todas las variantes evaluadas, también las negativas.

Uso:
  python3 experimentos_v96.py --historial historial.csv --grabaciones g_dia1.csv g_dia2.csv ... --out experimentos.md
  (las grabaciones en orden cronológico y sin solaparse; la última se usa como prueba)
"""
import argparse
import math
import os
import sys

import numpy as np
import pandas as pd

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import analisis_senales60s as A  # noqa: E402

RNG = np.random.default_rng(2026)


def ll(y, p):
    p = np.clip(p, 0.01, 0.99)
    return float(-(y * np.log(p) + (1 - y) * np.log(1 - p)).mean())


def brier(y, p):
    return float(((np.clip(p, 0.01, 0.99) - y) ** 2).mean())


def logit(p):
    p = np.clip(p, 0.02, 0.98)
    return np.log(p / (1 - p))


def fit_logistic(X, y, l2=1.0, iters=300):
    """Regresión logística regularizada por Newton (sin dependencias externas). X sin columna de unos."""
    X1 = np.c_[np.ones(len(X)), X]
    w = np.zeros(X1.shape[1])
    R = np.eye(X1.shape[1]) * l2
    R[0, 0] = 0
    for _ in range(iters):
        p = 1 / (1 + np.exp(-X1 @ w))
        g = X1.T @ (p - y) + R @ w
        H = X1.T @ (X1 * (p * (1 - p))[:, None]) + R
        step = np.linalg.solve(H, g)
        w -= step
        if np.abs(step).max() < 1e-8:
            break
    return w


def pred_logistic(w, X):
    return 1 / (1 + np.exp(-(np.c_[np.ones(len(X)), X] @ w)))


def auc(y, s):
    y = np.asarray(y)
    s = np.asarray(s)
    pos = s[y == 1]
    neg = s[y == 0]
    if len(pos) == 0 or len(neg) == 0:
        return float("nan")
    order = np.argsort(np.r_[pos, neg])
    ranks = np.empty(len(order))
    ranks[order] = np.arange(1, len(order) + 1)
    return float((ranks[:len(pos)].sum() - len(pos) * (len(pos) + 1) / 2) / (len(pos) * len(neg)))


# ------------------------------------------------------------------ E1 calibración
def e1_calibration(d, L):
    L.append("## E1 · Calibración de la probabilidad\n")
    L.append("**Cómo se calcula hoy** (código de `SignalEngine` y `Learner`): `pModel = min(0,75; 0,5 + 0,3·fuerza)` es una "
             "transformación heurística de la puntuación de 9 indicadores; luego el Learner suma ajustes logísticos en línea "
             "(pesos por indicador y sesgo). **No es una probabilidad calibrada**: nunca se ajustó contra frecuencias observadas.\n")
    L.append("**Hipótesis (fijada antes):** un calibrador de Platt (2 parámetros) ajustado en la primera mitad cronológica reduce el log loss "
             "en la segunda mitad frente a la probabilidad actual, y viceversa. Variantes: actual · Platt sobre el campeón · Platt sobre la base · "
             "constante (frecuencia de subidas del período de ajuste). Isotónica descartada de antemano por tamaño de muestra.\n")
    g = d[d.decided & (d.p_sube_campeon != "") & ~d.categoria.str.startswith(("B", "C2", "D2"))].copy()
    if len(g) < 200:
        L.append(f"Datos insuficientes ({len(g)} observaciones limpias).\n")
        return None
    g = g.sort_values("epoch_ms")
    g["up"] = np.where(g.direccion == "SUBE", g.w, 1 - g.w)
    pc = pd.to_numeric(g.p_sube_campeon).values
    pb = pd.to_numeric(g.p_sube_base).values
    y = g.up.values.astype(float)
    half = len(g) // 2
    rows = []
    params = {}
    for name, tr, te in [("ajuste 1.ª mitad → prueba 2.ª", slice(0, half), slice(half, None)),
                         ("ajuste 2.ª mitad → prueba 1.ª", slice(half, None), slice(0, half))]:
        wc = fit_logistic(logit(pc[tr])[:, None], y[tr])
        wb = fit_logistic(logit(pb[tr])[:, None], y[tr])
        const = y[tr].mean()
        rows.append((name, len(y[te]), ll(y[te], pc[te]), ll(y[te], pred_logistic(wc, logit(pc[te])[:, None])),
                     ll(y[te], pred_logistic(wb, logit(pb[te])[:, None])), ll(y[te], np.full(len(y[te]), const)),
                     wc[1], wb[1]))
    wall = fit_logistic(logit(pc)[:, None], y)
    params["platt_campeon"] = (float(wall[0]), float(wall[1]))
    L.append("| Validación | n prueba | Actual | Platt (campeón) | Platt (base) | Constante | Pendiente Platt campeón | Pendiente Platt base |\n|---|---|---|---|---|---|---|---|")
    for r in rows:
        L.append(f"| {r[0]} | {r[1]} | {r[2]:.4f} | {r[3]:.4f} | {r[4]:.4f} | {r[5]:.4f} | {r[6]:+.3f} | {r[7]:+.3f} |")
    better = all(r[3] < r[2] for r in rows)
    flat = all(abs(r[6]) < 0.35 for r in rows)
    pcal = pred_logistic(wall, logit(pc)[:, None])
    L.append("")
    L.append(f"- Pendiente de Platt con todos los datos: {wall[1]:+.3f} (1 = la probabilidad actual ya está bien escalada; 0 = no contiene información). "
             f"Rango de la probabilidad calibrada resultante: {pcal.min():.3f}–{pcal.max():.3f}.")
    if better and flat:
        concl = ("**Mejora demostrada en métrica de probabilidad, pero por la razón incómoda:** Platt gana fuera de muestra en ambos sentidos "
                 "porque aplana la probabilidad hacia ~50 %. La probabilidad actual está sobreconfiada y, calibrada, casi no contiene información "
                 "direccional. Se adopta como **probabilidad calibrada solo informativa** (no decide).")
    elif better:
        concl = "**Mejora demostrada:** Platt mejora fuera de muestra en ambos sentidos y conserva pendiente. Se adopta como probabilidad calibrada informativa."
    else:
        concl = "**Mejora no demostrada:** se conserva el método actual y la calibración sigue sin resolverse."
    L.append(f"- Conclusión: {concl}\n")
    return params


# ------------------------------------------------------------------ E2 magnitud
FEATS = ["atr_rel", "vol_ratio", "rng60", "imp30", "absproy"]


def mag_frame(path, d):
    s = A.build_series(path)
    blocked = A.trade_mask(s, d)
    p = s.p
    atr = s.atr.where(s.atr > 0).ffill()
    f = pd.DataFrame(index=s.index)
    f["atr_rel"] = atr / atr.rolling(300, min_periods=120).mean()
    f["vol_ratio"] = s.vol_ratio
    f["rng60"] = (p.rolling(60).max() - p.rolling(60).min()) / atr
    f["imp30"] = (p - p.shift(30)).abs() / atr
    f["absproy"] = s.proy.abs() / atr
    fut = p.shift(-60)
    f["mov"] = (fut - p).abs() / atr
    f["dirwin"] = np.nan
    ps = s.p_sube
    f["d"] = np.where(ps >= 0.5, 1, -1)
    f["win"] = ((fut - p) * f["d"] > 0).astype(float)
    pb = s.p_base.fillna(0.5)
    thr = 1 / 1.94 + 0.015
    f["sig"] = (np.maximum(ps, 1 - ps) >= thr) & (s.vol_ratio.fillna(1) >= 0.7) & ((pb - 0.5) * f["d"] > 0)
    win_block = pd.Series(blocked, index=s.index).rolling(62, min_periods=1).max().shift(-61).fillna(1).astype(bool)
    f = f[(~win_block.values) & (s.index % 5 == 0)]
    return f.dropna(subset=FEATS + ["mov"])


def e2_magnitude(d, paths, L):
    L.append("## E2 · ¿Se puede anticipar si el movimiento será suficiente?\n")
    L.append("**Hipótesis (fijada antes):** con 5 variables disponibles antes de entrar (ATR relativo a 5 min, vol_ratio, rango de 60 s, impulso de 30 s y "
             "proyección, todas en ATR) una regresión logística regularizada predice fuera de muestra si |movimiento a 60 s| ≥ k·ATR mejor que la "
             "frecuencia base. Umbrales prefijados: k = 0,3 · 0,5 · 1,0. Entrenamiento en las grabaciones anteriores, prueba en la última. "
             "Solo minutos sin operación real abierta.\n")
    if len(paths) < 2:
        L.append("Hacen falta al menos dos grabaciones sin solaparse.\n")
        return
    frames = [mag_frame(p, d) for p in paths]
    tr = pd.concat(frames[:-1])
    te = frames[-1]
    L.append(f"Observaciones (cada 5 s): entrenamiento {len(tr)}, prueba {len(te)}.\n")
    L.append("| k | Frecuencia base (prueba) | AUC prueba | Log loss modelo | Log loss frecuencia base | ¿Mejora? |\n|---|---|---|---|---|---|")
    mu = tr[FEATS].mean()
    sd = tr[FEATS].std().replace(0, 1)
    Xtr = ((tr[FEATS] - mu) / sd).clip(-5, 5).values
    Xte = ((te[FEATS] - mu) / sd).clip(-5, 5).values
    best = None
    for k in (0.3, 0.5, 1.0):
        ytr = (tr.mov >= k).astype(float).values
        yte = (te.mov >= k).astype(float).values
        w = fit_logistic(Xtr, ytr, l2=5.0)
        p = pred_logistic(w, Xte)
        base = np.full(len(yte), ytr.mean())
        a = auc(yte, p)
        imp = ll(yte, p) < ll(yte, base)
        L.append(f"| {k} | {yte.mean():.3f} | {a:.3f} | {ll(yte, p):.4f} | {ll(yte, base):.4f} | {'sí' if imp else 'no'} |")
        if k == 0.5:
            best = (w, p)
    L.append("")
    # ¿Ayuda a decidir? Señales de la regla actual en la prueba, por tercil de magnitud predicha (k = 0,5).
    if best is not None:
        w, p = best
        te = te.assign(pm=p)
        sig = te[te.sig]
        if len(sig) >= 30:
            q = pd.qcut(sig.pm, 3, labels=["baja", "media", "alta"], duplicates="drop")
            L.append("Uso para decidir (señales de la regla actual en la grabación de prueba, por magnitud predicha):\n")
            L.append("| Magnitud predicha | n | Acierto de dirección | IC 95 % |\n|---|---|---|---|")
            for lab, x in sig.groupby(q, observed=True):
                L.append(f"| {lab} | {len(x)} | {A.fmt_pct(x.win.mean())} | {A.fmt_ci(A.wilson(int(x.win.sum()), len(x)))} |")
            L.append("")
    L.append("- Conclusión: ver tabla. Si el AUC no supera claramente 0,5 o la mejora no se traslada al acierto de dirección, "
             "**no se incorpora a producción** (magnitud y dirección son problemas distintos).\n")


# ------------------------------------------------------------------ E3 régimen
def detectors(seq, p0):
    """Devuelve la posición de la primera alarma de cada detector (o None)."""
    out = {}
    # Guardia actual: < 35 % de aciertos en las últimas 20.
    a = None
    for i in range(20, len(seq) + 1):
        if seq[i - 20:i].mean() < 0.35:
            a = i
            break
    out["guardia actual (<35 % en 20)"] = a
    # CUSUM de Bernoulli para detectar caída de p0 a p0 − 0,08 (umbral h = 5).
    p1 = p0 - 0.08
    llr_w = math.log(p1 / p0)
    llr_l = math.log((1 - p1) / (1 - p0))
    c = 0.0
    a = None
    for i, x in enumerate(seq):
        c = max(0.0, c + (llr_w if x else llr_l))
        if c > 5.0:
            a = i + 1
            break
    out["CUSUM (caída de 8 puntos, h=5)"] = a
    # EWMA (λ = 0,05) por debajo de p0 − 3 desviaciones estacionarias.
    lam = 0.05
    z = p0
    lim = p0 - 3 * math.sqrt(lam / (2 - lam) * p0 * (1 - p0))
    a = None
    for i, x in enumerate(seq):
        z = lam * x + (1 - lam) * z
        if i > 20 and z < lim:
            a = i + 1
            break
    out["EWMA (λ=0,05, 3σ)"] = a
    # Page-Hinkley sobre las pérdidas (δ = 0,02, λ = 8).
    m = 0.0
    mmin = 0.0
    mean = 0.0
    a = None
    for i, x in enumerate(seq):
        loss = 1 - x
        mean += (loss - mean) / (i + 1)
        m += loss - mean - 0.02
        mmin = min(mmin, m)
        if m - mmin > 8:
            a = i + 1
            break
    out["Page-Hinkley (δ=0,02, λ=8)"] = a
    return out


def e3_regime(d, L, n=200, reps=2000):
    L.append("## E3 · Detección de cambio de régimen sin reaccionar al ruido\n")
    L.append("**Hipótesis (fijada antes):** entre la guardia actual, CUSUM, EWMA y Page-Hinkley, se elige el que tenga ≤ 5 % de falsas alarmas "
             "en 200 operaciones sin cambio (acierto constante 51 %) y el menor retraso medio para detectar una caída a 43 % a partir de la operación 100. "
             "Se simulan secuencias con la autocorrelación observada en las muestras (+0,2 a 1 paso).\n")
    p0 = 0.51

    def seq_null(m, p):
        # Bernoulli con persistencia (cadena de Markov) que reproduce autocorrelación ≈ 0,2.
        rho = 0.2
        s = np.empty(m, bool)
        s[0] = RNG.random() < p
        for i in range(1, m):
            q = p + rho * ((1.0 if s[i - 1] else 0.0) - p)
            s[i] = RNG.random() < q
        return s.astype(float)

    names = None
    fa = {}
    delay = {}
    for _ in range(reps):
        r0 = detectors(seq_null(n, p0), p0)
        s1 = np.r_[seq_null(100, p0), seq_null(100, 0.43)]
        r1 = detectors(s1, p0)
        names = list(r0.keys())
        for k in names:
            fa[k] = fa.get(k, 0) + (r0[k] is not None)
            if r1[k] is not None and r1[k] > 100:
                delay.setdefault(k, []).append(r1[k] - 100)
    L.append("| Detector | Falsas alarmas en 200 operaciones sin cambio | Detecta la caída (después de la 100) | Retraso mediano (operaciones) |\n|---|---|---|---|")
    for k in names:
        dl = delay.get(k, [])
        L.append(f"| {k} | {100 * fa[k] / reps:.0f} % | {100 * len(dl) / reps:.0f} % | {np.median(dl) if dl else float('nan'):.0f} |")
    L.append("")
    A_ = d[d.categoria.str.startswith("A") & d.decided].sort_values("epoch_ms")
    if len(A_):
        r = detectors(A_.w.values.astype(float), p0)
        L.append("Aplicados a las operaciones reales verificadas (en orden): " + "; ".join(f"{k}: {'alarma en la ' + str(v) if v else 'sin alarma'}" for k, v in r.items()) + ".\n")
    L.append("- Conclusión: un detector solo puede **registrar y avisar**; no cambia la dirección ni los parámetros. "
             "Ver la tabla para elegir el de menor falsa alarma con detección útil.\n")


# ------------------------------------------------------------------ E4 pausas
def e4_pauses(d, L):
    L.append("## E4 · Efecto de las pausas (2 pérdidas seguidas o 1 pérdida grande)\n")
    L.append("**Métrica fijada antes:** acierto de los dictámenes emitidos DURANTE la pausa (tipo «refresco», no se operaron) frente al de las operaciones reales. "
             "Si aciertan igual, la pausa no mejora la expectativa: solo reduce la frecuencia (y quizá las rachas).\n")
    R = d[(d.tipo == "refresco") & d.decided]
    A_ = d[d.categoria.str.startswith("A") & d.decided]
    L.append(f"- Dictámenes durante la pausa: {len(R)} · acierto (resultado por precio leído) {A.fmt_pct(R.w.mean()) if len(R) else '–'} {A.fmt_ci(A.wilson(int(R.w.sum()), len(R))) if len(R) else ''}.")
    L.append(f"- Operaciones reales verificadas: {len(A_)} · acierto {A.fmt_pct(A_.w.mean())}.")
    seq = A_.sort_values("epoch_ms").w.values
    after2 = [seq[i] for i in range(2, len(seq)) if seq[i - 1] == 0 and seq[i - 2] == 0]
    L.append(f"- Operaciones reales justo después de 2 pérdidas seguidas (con la pausa ya cumplida): {len(after2)} · acierto {A.fmt_pct(np.mean(after2)) if after2 else '–'}.")
    L.append("- Conclusión: **datos insuficientes** para afirmar que la pausa mejora o empeora la expectativa; se conserva como está y se sigue midiendo.\n")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--historial", required=True)
    ap.add_argument("--grabaciones", nargs="*", default=[])
    ap.add_argument("--out", default="experimentos_v96.md")
    a = ap.parse_args()
    d = A.load_hist(a.historial)
    L = ["# Experimentos preregistrados · v9.6\n",
         f"Historial: {a.historial} ({len(d)} registros). Grabaciones (en orden; la última es la prueba): {', '.join(os.path.basename(p) for p in a.grabaciones)}.\n",
         "Registro de variantes: E1 = 4 variantes · E2 = 3 umbrales × 1 modelo · E3 = 4 detectores · E4 = 1 comparación. Total: 12 variantes.\n"]
    params = e1_calibration(d, L)
    e2_magnitude(d, a.grabaciones, L)
    e3_regime(d, L)
    e4_pauses(d, L)
    if params:
        L.append(f"Parámetros de Platt con todos los datos limpios (para la probabilidad calibrada informativa de la app): a = {params['platt_campeon'][0]:.4f}, b = {params['platt_campeon'][1]:.4f}.\n")
    open(a.out, "w", encoding="utf-8").write("\n".join(L))
    print(f"Experimentos escritos en {a.out}")


if __name__ == "__main__" and not (len(sys.argv) > 1 and sys.argv[1] == "e5"):
    main()


# ------------------------------------------------------------------ E5 cruces de osciladores (v9.7)
def candles5(s, sec=5):
    """Velas de 5 s reconstruidas del precio por segundo (cierre = último precio del intervalo)."""
    p = s.p
    grp = (s.index.values // sec)
    df = pd.DataFrame({"p": p.values, "g": grp}, index=s.index)
    c = df.groupby("g").p.agg(["first", "max", "min", "last"]).dropna()
    c.columns = ["o", "h", "l", "c"]
    c["t"] = c.index * sec + sec - 1   # segundo en que cierra la vela
    return c


def osc_events(c):
    """Eventos de cruce, todos calculados solo con velas ya cerradas."""
    ll = c.l.rolling(14).min()
    hh = c.h.rolling(14).max()
    k = 100 * (c.c - ll) / (hh - ll).replace(0, np.nan)
    k = k.rolling(3).mean()          # estocástico lento %K(14,3)
    d = k.rolling(3).mean()          # %D(3)
    ema = lambda x, n: x.ewm(span=n, adjust=False).mean()
    macd = ema(c.c, 12) - ema(c.c, 26)
    sig = ema(macd, 9)
    ev = []
    kd = k - d
    md = macd - sig
    for i in range(30, len(c)):
        t = int(c.t.iloc[i])
        if np.isnan(kd.iloc[i]) or np.isnan(kd.iloc[i - 1]):
            continue
        up_k = kd.iloc[i - 1] <= 0 < kd.iloc[i]
        dn_k = kd.iloc[i - 1] >= 0 > kd.iloc[i]
        if up_k or dn_k:
            dirn = 1 if up_k else -1
            ev.append(("estocástico %K/%D (cualquier zona)", t, dirn))
            if (up_k and k.iloc[i] < 25) or (dn_k and k.iloc[i] > 75):
                ev.append(("estocástico desde zona extrema (<25 / >75)", t, dirn))
        if not np.isnan(md.iloc[i]) and not np.isnan(md.iloc[i - 1]):
            if md.iloc[i - 1] <= 0 < md.iloc[i]:
                ev.append(("MACD / señal", t, 1))
            elif md.iloc[i - 1] >= 0 > md.iloc[i]:
                ev.append(("MACD / señal", t, -1))
        # Anticipar el cruce: líneas muy juntas y acercándose → apostar al lado hacia donde va %K.
        if abs(kd.iloc[i]) < 4 and abs(kd.iloc[i]) < abs(kd.iloc[i - 1]) and not (up_k or dn_k):
            dk = k.iloc[i] - k.iloc[i - 1]
            if abs(dk) > 1:
                ev.append(("anticipar cruce del estocástico", t, 1 if dk > 0 else -1))
    return ev


def e5_oscillators(d, paths, L):
    L.append("## E5 · ¿Los cruces de los osciladores anticipan el cambio de tendencia?\n")
    L.append("**Hipótesis del usuario:** cuando las líneas del oscilador de abajo se cruzan, el precio cambia de tendencia en esa dirección. "
             "**Fijado antes:** 4 variantes (cruce %K/%D del estocástico 14,3,3 en cualquier zona; el mismo cruce solo desde zona extrema; cruce MACD 12,26,9 "
             "con su señal; anticipar el cruce cuando las líneas están juntas y acercándose). Velas de 5 s reconstruidas del precio grabado; la decisión usa "
             "solo velas cerradas; entrada 1 s después del cierre de la vela (latencia medida ≈ 0,6 s); resultado a 60 s y a 30 s con el precio leído; "
             "solo minutos sin operación real abierta; una operación como máximo por minuto. Tres períodos independientes.\n")
    if not paths:
        L.append("Sin grabaciones.\n")
        return
    rows = []
    for path in paths:
        s = A.build_series(path)
        blocked = A.trade_mask(s, d)
        p = s.p.values
        i0 = int(s.index.min())
        c = candles5(s)
        last = {}
        for name, t, dirn in osc_events(c):
            i = t - i0 + 1
            if i < 0 or i + 61 >= len(p) or blocked[max(0, i - 1):i + 62].any():
                continue
            if t - last.get(name, -10 ** 9) < 60:
                continue
            e, x30, x60 = p[i], p[i + 30], p[i + 60]
            if np.isnan(e) or np.isnan(x60) or np.isnan(x30):
                continue
            last[name] = t
            rows.append((os.path.basename(path), name, t * 1000, float((x60 - e) * dirn > 0), float((x30 - e) * dirn > 0)))
    R = pd.DataFrame(rows, columns=["grab", "var", "t", "w60", "w30"])
    if R.empty:
        L.append("Sin eventos.\n")
        return
    L.append("| Variante | Período | n | Acierto a 60 s | IC 95 % | Acierto a 30 s |\n|---|---|---|---|---|---|")
    for v, g in R.groupby("var"):
        for gname, x in g.groupby("grab"):
            L.append(f"| {v} | {gname} | {len(x)} | {A.fmt_pct(x.w60.mean())} | {A.fmt_ci(A.wilson(int(x.w60.sum()), len(x)))} | {A.fmt_pct(x.w30.mean())} |")
        ci = A.block_bootstrap(g.w60.values, g.t.values, block_min=30)
        L.append(f"| **{v}** | **todos** | **{len(g)}** | **{A.fmt_pct(g.w60.mean())}** | **{A.fmt_ci(ci)}** (bloques) | **{A.fmt_pct(g.w30.mean())}** |")
    L.append("")
    L.append("Equilibrio con payout 95 %: 51,3 %. Una variante solo sería candidata si supera el equilibrio con su intervalo completo y en los tres períodos.\n")
    return R


def main_e5():
    ap = argparse.ArgumentParser()
    ap.add_argument("--historial", required=True)
    ap.add_argument("--grabaciones", nargs="*", default=[])
    ap.add_argument("--out", default="experimento_osciladores.md")
    a = ap.parse_args(sys.argv[2:])
    d = A.load_hist(a.historial)
    L = ["# Experimento E5 · cruces de osciladores\n"]
    e5_oscillators(d, a.grabaciones, L)
    open(a.out, "w", encoding="utf-8").write("\n".join(L))
    print(f"Escrito {a.out}")


if __name__ == "__main__" and len(sys.argv) > 1 and sys.argv[1] == "e5":
    main_e5()
