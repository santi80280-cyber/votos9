#!/usr/bin/env python3
"""
E6 · Motor de memoria de patrones: ¿los escenarios históricos parecidos predicen la dirección a 60 s?

Evaluación prequential (cronológica): para cada instante t solo se buscan patrones cuyo resultado ya se conocía
(t_j + 61 s <= t). Una coincidencia por minuto como máximo (evita que un mismo episodio domine).
Compara, sobre las mismas observaciones limpias (sin operación real abierta):
  A) modelo actual (p_sube grabada = campeón)       B) memoria de patrones sola (k vecinos)
  C) combinación A+B (regresión logística ajustada en la 1.ª mitad, evaluada en la 2.ª)
  y referencias: moneda (0,5) e indicadores base (p_base).
Uso: python3 experimento_patrones.py --grabacion grabacion.csv --out e6.md
"""
import argparse
import math
import os
import sys

import numpy as np
import pandas as pd

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import experimentos_v96 as E  # noqa: E402

FEATS_IND = ["f0", "f1", "f2", "f3", "f4", "f5", "f6", "f7", "f8", "v_env", "v_pin", "v_3", "v_grande", "v_doji"]


def build(path):
    g = pd.read_csv(path, usecols=range(29), engine="python", on_bad_lines="skip").sort_values("epoch_ms")
    g["sec"] = g.epoch_ms // 1000
    s = g.groupby("sec").last()
    s = s.reindex(range(int(s.index.min()), int(s.index.max()) + 1))
    s["p"] = s.precio.ffill(limit=5)
    for c in ["f0","f1","f2","f3","f4","f5","f6","f7","f8","v_env","v_pin","v_3","v_grande","v_doji","vol_ratio","proy","p_sube","p_base","atr"]:
        s[c] = s[c].ffill(limit=5)
    atr = s.atr.where(s.atr > 0).ffill()
    p = s.p
    # Estructura de las últimas 6 velas de 5 s (reconstruidas del precio), normalizada por ATR.
    for k in range(6):
        a, b = 5 * (k + 1), 5 * k
        o = p.shift(a)
        c = p.shift(b)
        hi = p.rolling(5).max().shift(b)
        lo = p.rolling(5).min().shift(b)
        s[f"c{k}_body"] = (c - o) / atr
        s[f"c{k}_up"] = (hi - np.maximum(o, c)) / atr
        s[f"c{k}_lo"] = (np.minimum(o, c) - lo) / atr
    s["pos60"] = (p - p.rolling(60).min()) / (p.rolling(60).max() - p.rolling(60).min()).replace(0, np.nan)
    s["r30"] = (p - p.shift(30)) / atr
    s["r60"] = (p - p.shift(60)) / atr
    s["proyn"] = s.proy / atr
    s["up"] = (p.shift(-60) > p).astype(float)
    s.loc[p.shift(-60).isna() | p.isna(), "up"] = np.nan
    s["clean"] = s.op_abierta.ffill().fillna(0).rolling(62, min_periods=1).max().shift(-61).fillna(1) == 0
    return s


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--grabacion", required=True)
    ap.add_argument("--out", default="e6_patrones.md")
    ap.add_argument("--k", type=int, default=30)
    a = ap.parse_args()
    s = build(a.grabacion)
    cand = [c for c in s.columns if c.startswith("c") and "_" in c] + ["pos60", "r30", "r60", "proyn", "vol_ratio"]
    feats = FEATS_IND + cand
    d = s[(s.index % 5 == 0) & s.clean].dropna(subset=feats + ["up", "p_sube", "p_base"]).copy()
    d["t"] = d.index.values
    n = len(d)
    ntr = int(n * 0.2)
    mu = d[feats].iloc[:ntr].mean()
    sd = d[feats].iloc[:ntr].std().replace(0, 1)
    X = ((d[feats] - mu) / sd).clip(-5, 5).values.astype(np.float32)
    y = d.up.values
    t = d.t.values
    minute = t // 60
    pk = np.full(n, np.nan)
    nn = np.zeros(n, int)
    simm = np.full(n, np.nan)
    for i in range(ntr, n):
        past = np.where(t <= t[i] - 61)[0]
        if len(past) < 200:
            continue
        past = past[-8000:]
        dist = np.sqrt(((X[past] - X[i]) ** 2).mean(axis=1))
        order = np.argsort(dist)
        seen = set()
        sel = []
        for j in order:
            m = minute[past[j]]
            if m in seen:
                continue
            seen.add(m)
            sel.append(past[j])
            if len(sel) >= a.k:
                break
        w = y[sel].sum()
        pk[i] = (w + 1) / (len(sel) + 2)
        nn[i] = len(sel)
        simm[i] = float(np.exp(-dist[order[:len(sel)]]).mean())
    ev = ~np.isnan(pk)
    yy = y[ev]
    pc = d.p_sube.values[ev]
    pb = d.p_base.values[ev]
    pkk = pk[ev]
    half = len(yy) // 2
    Z = np.c_[E.logit(pc), E.logit(pkk)]
    w = E.fit_logistic(Z[:half], yy[:half], l2=1.0)
    pcomb = E.pred_logistic(w, Z[half:])
    L = ["# E6 · Memoria de patrones (vecinos más cercanos)\n",
         f"Grabación: {os.path.basename(a.grabacion)} · observaciones limpias evaluadas: {ev.sum()} (cada 5 s; las primeras {ntr} solo forman memoria) · "
         f"k = {a.k} vecinos, máximo 1 por minuto, solo patrones con resultado ya conocido. Huella: {len(feats)} variables "
         "(9 indicadores, 5 patrones de vela, estructura de 6 velas de 5 s, posición en el rango de 60 s, recorrido de 30 y 60 s, proyección, volatilidad relativa).\n",
         "Métrica principal fijada antes: log loss fuera de muestra (moneda = 0,6931; menor es mejor). La similitud NO es probabilidad.\n",
         "| Modelo | n | Log loss | Brier | AUC |\n|---|---|---|---|---|"]
    for name, p_, yv in [("Moneda (0,5)", np.full(len(yy), 0.5), yy), ("Indicadores base", pb, yy), ("A · Modelo actual (campeón)", pc, yy),
                         ("B · Memoria de patrones", pkk, yy)]:
        au = E.auc(yv, p_) if np.std(p_) > 0 else float("nan")
        L.append(f"| {name} | {len(yv)} | {E.ll(yv, p_):.4f} | {E.brier(yv, p_):.4f} | {'–' if au != au else f'{au:.3f}'} |")
    L.append(f"| A en la 2.ª mitad | {len(yy) - half} | {E.ll(yy[half:], pc[half:]):.4f} | {E.brier(yy[half:], pc[half:]):.4f} | {E.auc(yy[half:], pc[half:]):.3f} |")
    L.append(f"| B en la 2.ª mitad | {len(yy) - half} | {E.ll(yy[half:], pkk[half:]):.4f} | {E.brier(yy[half:], pkk[half:]):.4f} | {E.auc(yy[half:], pkk[half:]):.3f} |")
    L.append(f"| C · Combinación A+B (ajustada en la 1.ª mitad) en la 2.ª mitad | {len(yy) - half} | {E.ll(yy[half:], pcomb):.4f} | {E.brier(yy[half:], pcomb):.4f} | {E.auc(yy[half:], pcomb):.3f} |")
    L.append("")
    # Acierto direccional cuando la memoria es más extrema.
    L.append("Acierto de dirección según cuán marcada es la mayoría de los vecinos (B):\n")
    L.append("| Mayoría de vecinos | n | Acierto |\n|---|---|---|")
    conf = np.abs(pkk - 0.5)
    for lo, hi in [(0, 0.05), (0.05, 0.1), (0.1, 0.15), (0.15, 1)]:
        m = (conf >= lo) & (conf < hi)
        if m.sum():
            acc = ((pkk[m] >= 0.5) == (yy[m] == 1)).mean()
            L.append(f"| {50 + 100 * lo:.0f}–{50 + 100 * min(hi, 0.5):.0f} % | {m.sum()} | {100 * acc:.1f} % |")
    L.append("")
    better = E.ll(yy[half:], pcomb) < E.ll(yy[half:], pc[half:]) and E.ll(yy[half:], pkk[half:]) < 0.6931
    L.append("Conclusión: " + ("la memoria aporta información fuera de muestra; candidata a integrarse con validación adicional."
                               if better else "**la memoria de patrones no mejora fuera de muestra** al modelo actual ni a la moneda; "
                               "se integra solo como herramienta informativa (no decide)."))
    open(a.out, "w", encoding="utf-8").write("\n".join(L))
    print(f"Escrito {a.out}")


if __name__ == "__main__":
    main()
