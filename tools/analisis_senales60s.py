#!/usr/bin/env python3
"""
Análisis externo de Señales 60s (fuera del teléfono).

Lee el historial y, opcionalmente, una o varias grabaciones exportadas por la app, y produce un informe
en Markdown con:
  - inventario de datos separado por categoría (real verificada, real ambigua, fantasma, muestra…);
  - acierto y expectativa con intervalos de confianza (Wilson y bootstrap por bloques de tiempo);
  - probabilidad posterior de superar el punto de equilibrio;
  - dependencia temporal de las muestras (autocorrelación y tamaño efectivo);
  - calibración de las probabilidades (Brier, log loss, tabla de confiabilidad);
  - campeón vs candidato (si el historial trae p_sube_candidato), evaluación cronológica;
  - costo de entrar tarde (si el historial trae los tiempos del toque) y simulación con latencia
    sobre las grabaciones;
  - tamaño de muestra necesario para distinguir una ventaja real.

Uso:
  python3 analisis_senales60s.py --historial historial.csv [--grabacion g1.csv g2.csv] [--out informe.md]

Solo usa numpy y pandas. No envía datos a ningún servicio.
"""
import argparse
import math
import sys

import numpy as np
import pandas as pd

RNG = np.random.default_rng(12345)
Z95 = 1.959964

# Fechas de compilación de cada versión (hora de Colombia). Se usan solo si el historial no trae la columna "version".
VERSION_BUILDS = [
    ("9.0", "2026-10-17 10:24"), ("9.1", "2026-10-17 14:08"), ("9.2", "2026-10-17 15:53"),
    ("9.3", "2026-10-17 16:00"), ("9.4", "2026-10-17 17:08"),
]


# ---------------------------------------------------------------- utilidades estadísticas
def wilson(w, n, z=Z95):
    if n == 0:
        return (float("nan"), float("nan"))
    p = w / n
    den = 1 + z * z / n
    c = (p + z * z / (2 * n)) / den
    h = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / den
    return (c - h, c + h)


def beta_prob_above(w, l, thr, draws=200_000):
    """P(p > thr) con prior uniforme Beta(1,1)."""
    s = RNG.beta(1 + w, 1 + l, draws)
    return float((s > thr).mean())


def block_bootstrap(values, times_ms, block_min=15, reps=4000, stat=np.mean):
    """IC 95 % remuestreando bloques de tiempo completos (conserva la dependencia dentro de cada bloque)."""
    v = np.asarray(values, float)
    if len(v) < 5:
        return (float("nan"), float("nan"))
    blk = (np.asarray(times_ms) // (block_min * 60_000)).astype(np.int64)
    ids = np.unique(blk)
    groups = [v[blk == b] for b in ids]
    k = len(groups)
    if k < 3:
        return (float("nan"), float("nan"))
    out = np.empty(reps)
    for r in range(reps):
        pick = RNG.integers(0, k, k)
        out[r] = stat(np.concatenate([groups[i] for i in pick]))
    return (float(np.percentile(out, 2.5)), float(np.percentile(out, 97.5)))


def eff_n_ratio(values, times_ms, block_min=15, reps=3000):
    """Tamaño efectivo aproximado = n × var(iid) / var(bloques)."""
    v = np.asarray(values, float)
    n = len(v)
    if n < 20:
        return float("nan")
    var_iid = v.var(ddof=1) / n
    lo_hi = []
    blk = (np.asarray(times_ms) // (block_min * 60_000)).astype(np.int64)
    ids = np.unique(blk)
    groups = [v[blk == b] for b in ids]
    k = len(groups)
    if k < 3:
        return float("nan")
    means = np.empty(reps)
    for r in range(reps):
        pick = RNG.integers(0, k, k)
        means[r] = np.concatenate([groups[i] for i in pick]).mean()
    var_blk = means.var(ddof=1)
    return float(n * var_iid / var_blk) if var_blk > 0 else float("nan")


def max_streak(seq, val=0):
    best = cur = 0
    for x in seq:
        cur = cur + 1 if x == val else 0
        best = max(best, cur)
    return best


def prob_streak_at_least(n, k, p_loss, reps=20000):
    if n == 0 or k == 0:
        return float("nan")
    sims = RNG.random((reps, n)) < p_loss
    hit = 0
    for row in sims:
        cur = best = 0
        for x in row:
            cur = cur + 1 if x else 0
            if cur > best:
                best = cur
                if best >= k:
                    break
        hit += best >= k
    return hit / reps


def n_needed(p_true, be, alpha_z=1.645, power_z=0.8416):
    d = p_true - be
    if d <= 0:
        return float("inf")
    return math.ceil(((alpha_z + power_z) ** 2) * p_true * (1 - p_true) / (d * d))


def fmt_pct(x):
    return "–" if x != x else f"{100 * x:.1f} %"


def fmt_ci(ci):
    a, b = ci
    return "–" if a != a else f"[{100 * a:.1f} %, {100 * b:.1f} %]"


# ---------------------------------------------------------------- carga
def load_hist(path):
    d = pd.read_csv(path, dtype=str, keep_default_na=False)
    for c in ["epoch_ms"]:
        d[c] = pd.to_numeric(d[c], errors="coerce")
    for c in ["probabilidad", "entrada", "salida", "movimiento", "atr", "payout", "mov_en_atr", "vela_s"]:
        if c in d:
            d[c] = pd.to_numeric(d[c], errors="coerce")
    d = d.dropna(subset=["epoch_ms"]).sort_values("epoch_ms").drop_duplicates("epoch_ms", keep="last")
    d["dt"] = pd.to_datetime(d.epoch_ms, unit="ms") - pd.Timedelta(hours=5)
    if "version" not in d or (d["version"] == "").all():
        d["version"] = "≤8.5"
        for v, ts in VERSION_BUILDS:
            d.loc[d.dt >= pd.Timestamp(ts), "version"] = v + " (por fecha)"
    d["w"] = (d.resultado == "acierto").astype(int)
    d["decided"] = d.resultado.isin(["acierto", "fallo"])
    d["u"] = np.where(d.resultado == "acierto", d.payout / 100.0, np.where(d.resultado == "fallo", -1.0, 0.0))
    src = d.get("fuente_resultado", pd.Series("", index=d.index))
    d["fuente"] = src.replace("", "app")
    tap = d.tocada == "si"
    # Ventanas de operaciones reales abiertas (desde la señal hasta 64 s después). Una fantasma cuyo minuto
    # se cruza con una de ellas tiene el precio contaminado (hallazgo de la auditoría v9.5).
    starts = d.loc[tap, "epoch_ms"].values.astype(np.int64)
    ends = starts + 64_000
    t0 = d.epoch_ms.values.astype(np.int64)
    t1 = t0 + 61_200
    over = np.zeros(len(d), bool)
    if len(starts):
        order = np.argsort(starts)
        st, en = starts[order], ends[order]
        for i in range(len(d)):
            if tap.iloc[i]:
                continue
            j = np.searchsorted(st, t1[i])
            k = max(0, j - 3)
            over[i] = bool(((st[k:j] < t1[i]) & (en[k:j] > t0[i])).any())
    d["op_abierta"] = over
    d["categoria"] = np.select(
        [tap & (d.fuente == "olymp"), tap & (d.fuente != "olymp"),
         (d.tipo != "muestra") & ~tap & ~over, (d.tipo != "muestra") & ~tap & over,
         (d.tipo == "muestra") & ~over, (d.tipo == "muestra") & over],
        ["A. real verificada (saldo Olymp)", "B. real sin verificar / ambigua",
         "C1. dictamen fantasma, sin operación abierta", "C2. dictamen fantasma, con operación real abierta (precio poco fiable)",
         "D1. muestra silenciosa, sin operación abierta", "D2. muestra silenciosa, con operación real abierta (precio poco fiable)"],
        default="otro",
    )
    return d


# ---------------------------------------------------------------- secciones
def section_inventory(d, L):
    L.append("## 1. Inventario de datos por categoría\n")
    L.append("Las categorías NO se mezclan en una misma tasa de acierto. Solo la A mide el resultado económico real.\n")
    L.append("| Categoría | Registros | Con resultado ganó/perdió | Acierto (resultado por precio leído salvo A) | Mediana del movimiento (ATR) | Empates | Dudosos | Sin lectura |")
    L.append("|---|---|---|---|---|---|---|---|")
    for cat, g in d.groupby("categoria"):
        dd = g[g.decided]
        acc = fmt_pct(dd.w.mean()) if len(dd) else "–"
        L.append(f"| {cat} | {len(g)} | {int(g.decided.sum())} | {acc} | {g.mov_en_atr.median():.2f} | {(g.resultado == 'empate').sum()} | {(g.resultado == 'dudoso').sum()} | {(g.resultado == 'sin_lectura').sum()} |")
    L.append("")


def summarize(g, label, be_default):
    g = g[g.decided]
    n = len(g)
    w = int(g.w.sum())
    if n == 0:
        return f"| {label} | 0 | – | – | – | – | – |"
    be = float((1 / (1 + g.payout / 100)).mean()) if g.payout.notna().any() else be_default
    ci = wilson(w, n)
    ev = g.u.mean()
    evci = block_bootstrap(g.u.values, g.epoch_ms.values)
    pab = beta_prob_above(w, n - w, be)
    return (f"| {label} | {n} | {fmt_pct(w / n)} | {fmt_ci(ci)} | {ev:+.3f} | "
            f"{'–' if evci[0] != evci[0] else f'[{evci[0]:+.3f}, {evci[1]:+.3f}]'} | {100 * pab:.0f} % |")


def section_real(d, L):
    A = d[d.categoria.str.startswith("A")]
    L.append("## 2. Operaciones reales verificadas con el saldo de Olymp\n")
    if A.empty:
        L.append("No hay operaciones verificadas en este historial.\n")
        return
    be = float((1 / (1 + A.payout / 100)).mean())
    L.append(f"Punto de equilibrio medio con el payout real de estas operaciones: **{fmt_pct(be)}**.\n")
    L.append("Columnas: acierto puntual · IC 95 % de Wilson (supone independencia) · expectativa por $1 · "
             "IC 95 % bootstrap por bloques de 15 min (respeta la dependencia entre operaciones cercanas) · "
             "probabilidad posterior de que el acierto real supere el equilibrio (prior uniforme).\n")
    hdr = "| Grupo | n | Acierto | IC 95 % Wilson | Esperanza/$1 | IC 95 % bloques | P(acierto > equilibrio) |\n|---|---|---|---|---|---|---|"
    L.append(hdr)
    L.append(summarize(A, "**Todas**", be))
    for v, g in A.groupby("version"):
        L.append(summarize(g, f"Versión {v}", be))
    if "vela_s" in A:
        for v, g in A.groupby("vela_s"):
            L.append(summarize(g, f"Vela registrada {int(v)} s", be))
    if "vela_estado" in A and (A.vela_estado != "").any():
        for v, g in A.groupby("vela_estado"):
            L.append(summarize(g, f"Duración {v}", be))
    for v, g in A.groupby("direccion"):
        L.append(summarize(g, f"Dijo {v}", be))
    big = A.mov_en_atr >= 0.3
    L.append(summarize(A[big], "Movimiento final ≥ 0,3 ATR (se conoce después)", be))
    L.append(summarize(A[~big], "Movimiento final < 0,3 ATR (se conoce después)", be))
    L.append("")
    seq = A[A.decided].w.values
    k = max_streak(seq, 0)
    p_streak = prob_streak_at_least(len(seq), k, 1 - be)
    L.append(f"Peor racha de pérdidas: **{k}**. Si el acierto real fuera exactamente el de equilibrio, una racha "
             f"igual o peor en {len(seq)} operaciones aparecería por azar con probabilidad ≈ **{100 * p_streak:.0f} %**.\n")
    L.append("Nota: las filas de movimiento final ≥/< 0,3 ATR se separan con información posterior a la entrada; "
             "sirven para entender dónde se pierde, no son una regla operable.\n")


def section_dependence(d, L):
    L.append("## 3. Dependencia temporal (por qué miles de muestras no valen como miles de pruebas)\n")
    M = d[(d.tipo == "muestra") & d.decided].sort_values("epoch_ms")
    if len(M) < 50:
        L.append("Pocas muestras para medir dependencia.\n")
        return
    y = M.w.values.astype(float)
    ac = [float(np.corrcoef(y[:-k], y[k:])[0, 1]) for k in (1, 2, 3, 4)]
    neff = eff_n_ratio(y, M.epoch_ms.values)
    ci_iid = wilson(int(y.sum()), len(y))
    ci_blk = block_bootstrap(y, M.epoch_ms.values)
    L.append(f"- Muestras silenciosas con resultado: {len(y)} (una cada 15 s, cada una mira 60 s: se solapan 45 s con la siguiente).")
    L.append(f"- Autocorrelación del resultado a 1, 2, 3 y 4 muestras: {', '.join(f'{a:+.2f}' for a in ac)}.")
    L.append(f"- Tamaño efectivo aproximado: **{neff:.0f}** de {len(y)} ({100 * neff / len(y):.0f} %)." if neff == neff else "- Tamaño efectivo: no calculable.")
    L.append(f"- Acierto {fmt_pct(y.mean())}: IC suponiendo independencia {fmt_ci(ci_iid)}; IC por bloques {fmt_ci(ci_blk)}.\n")
    L.append("Además de la dependencia, los cambios de régimen entre días y la selección de parámetros (sección 7) "
             "hacen que la incertidumbre real sea mayor que la de estos intervalos.\n")


def section_calibration(d, L):
    L.append("## 4. Calibración de la probabilidad mostrada\n")
    for name, g in [("Reales verificadas", d[d.categoria.str.startswith("A") & d.decided]),
                    ("Dictámenes fantasma sin operación abierta (no tocados)", d[d.categoria.str.startswith("C1") & d.decided]),
                    ("Muestras silenciosas sin operación abierta", d[d.categoria.str.startswith("D1") & d.decided])]:
        if len(g) < 10:
            continue
        p = g.probabilidad.clip(0.01, 0.99).values
        y = g.w.values
        brier = float(((p - y) ** 2).mean())
        ll = float(-(y * np.log(p) + (1 - y) * np.log(1 - p)).mean())
        L.append(f"**{name}** (n = {len(g)}): Brier {brier:.4f} (moneda al aire = 0,2500) · log loss {ll:.4f} (moneda = 0,6931) · "
                 f"probabilidad media anunciada {fmt_pct(p.mean())} frente a acierto real {fmt_pct(y.mean())}.\n")
        bins = [0, 0.55, 0.6, 0.65, 0.7, 1.0]
        g = g.assign(b=pd.cut(g.probabilidad, bins))
        L.append("| Probabilidad anunciada | n | Acierto real | IC 95 % |\n|---|---|---|---|")
        for b, s in g.groupby("b", observed=True):
            L.append(f"| {b} | {len(s)} | {fmt_pct(s.w.mean())} | {fmt_ci(wilson(int(s.w.sum()), len(s)))} |")
        L.append("")


def section_champion(d, L):
    L.append("## 5. Campeón vs candidato (evaluación cronológica)\n")
    if "p_sube_candidato" not in d or (d.p_sube_candidato == "").all():
        L.append("El historial todavía no trae la probabilidad del candidato (empieza a registrarse en la versión 9.5).\n")
        return
    # Auditoría v9.6: solo etiquetas limpias (sin operación abierta; reales solo con saldo de Olymp).
    g = d[d.decided & (d.p_sube_candidato != "") & (d.p_sube_campeon != "")].copy()
    g = g[~g.categoria.str.startswith(("B", "C2", "D2"))]
    if len(g) < 30:
        L.append(f"Solo {len(g)} observaciones con ambas probabilidades: insuficiente para comparar.\n")
        return
    g["pc"] = pd.to_numeric(g.p_sube_campeon, errors="coerce").clip(0.01, 0.99)
    g["pk"] = pd.to_numeric(g.p_sube_candidato, errors="coerce").clip(0.01, 0.99)
    up = np.where(g.direccion == "SUBE", g.w, 1 - g.w)  # 1 si el precio subió
    g["up"] = up
    g["llc"] = -(g.up * np.log(g.pc) + (1 - g.up) * np.log(1 - g.pc))
    g["llk"] = -(g.up * np.log(g.pk) + (1 - g.up) * np.log(1 - g.pk))
    g["dll"] = g.llk - g.llc  # negativo = candidato mejor
    has_base = "p_sube_base" in g and (g.p_sube_base != "").all()
    if has_base:
        g["pb"] = pd.to_numeric(g.p_sube_base, errors="coerce").clip(0.01, 0.99)
        g["llb"] = -(g.up * np.log(g.pb) + (1 - g.up) * np.log(1 - g.pb))
    g["dia"] = g.dt.dt.date
    L.append("Cada probabilidad se registró ANTES de conocer el resultado (evaluación prequential, sin información futura). "
             "Solo etiquetas limpias: sin operación real abierta y, en reales, con saldo de Olymp.\n")
    if has_base:
        L.append(f"Referencias en las mismas {len(g)} observaciones: moneda al aire 0,6931 · indicadores base sin aprendizaje {g.llb.mean():.4f} · "
                 f"campeón {g.llc.mean():.4f} · candidato {g.llk.mean():.4f}. Brier: base {((g.pb - g.up) ** 2).mean():.4f} · "
                 f"campeón {((g.pc - g.up) ** 2).mean():.4f} · candidato {((g.pk - g.up) ** 2).mean():.4f}.\n")
    L.append("| Período | n | log loss campeón | log loss candidato | Diferencia (cand − camp) |\n|---|---|---|---|---|")
    for k, s in g.groupby("dia"):
        L.append(f"| {k} | {len(s)} | {s.llc.mean():.4f} | {s.llk.mean():.4f} | {s.dll.mean():+.4f} |")
    ci = block_bootstrap(g.dll.values, g.epoch_ms.values, block_min=30)
    L.append(f"| **Total** | {len(g)} | {g.llc.mean():.4f} | {g.llk.mean():.4f} | {g.dll.mean():+.4f} (IC 95 % bloques {ci[0]:+.4f} a {ci[1]:+.4f}) |\n")
    days_better = int((g.groupby("dia").dll.mean() < 0).sum())
    ndays = g.dia.nunique()
    ok = ci[1] < 0 and days_better >= max(2, math.ceil(0.75 * ndays)) and len(g) >= 1000
    L.append(f"Criterio de promoción (todos obligatorios): IC completo por debajo de 0 · mejor en ≥ 75 % de los días y en al menos 2 días · ≥ 1.000 observaciones · "
             f"luego confirmación con operaciones reales. Estado: **{'cumple los criterios estadísticos; falta la confirmación real' if ok else 'NO cumple: el campeón sigue activo'}** "
             f"(días mejores {days_better}/{ndays}).\n")


def section_latency(d, L):
    L.append("## 6. Costo de entrar tarde\n")
    if "lat_senal_toque_ms" not in d or (d.lat_senal_toque_ms == "").all():
        L.append("El historial todavía no trae los tiempos del toque (empiezan a registrarse en la versión 9.5). "
                 "Ver la simulación con latencia en la sección 7.\n")
        return
    g = d[(d.tocada == "si") & (d.lat_senal_toque_ms != "")].copy()
    for c in ["lat_senal_toque_ms", "lat_cuadro_senal_ms", "mov_hasta_toque_atr"]:
        if c in g:
            g[c] = pd.to_numeric(g[c], errors="coerce")
    L.append(f"Operaciones tocadas con tiempos: {len(g)}.\n")
    for c, lab in [("lat_cuadro_senal_ms", "Captura → decisión"), ("lat_senal_toque_ms", "Decisión → toque completado")]:
        if c in g and g[c].notna().any():
            s = g[c].dropna()
            L.append(f"- {lab}: mediana {s.median():.0f} ms · p90 {s.quantile(0.9):.0f} ms · máx {s.max():.0f} ms")
    if "mov_hasta_toque_atr" in g and g.mov_hasta_toque_atr.notna().any():
        s = g.mov_hasta_toque_atr.dropna()
        L.append(f"- Movimiento del precio entre la señal y el toque, a favor de la señal (+) o en contra (−): media {s.mean():+.3f} ATR · mediana {s.median():+.3f} ATR")
        A = g[g.fuente == "olymp"]
        A = A[A.decided]
        if len(A) >= 10:
            fav = A.mov_hasta_toque_atr > 0
            L.append(f"- Acierto real cuando el precio ya se había movido a favor antes del toque: {fmt_pct(A[fav].w.mean())} (n {fav.sum()}) · "
                     f"cuando no: {fmt_pct(A[~fav].w.mean())} (n {(~fav).sum()})")
    if "olymp_txt" in g and (g.olymp_txt != "").any():
        L.append(f"- Toques con texto de accesibilidad de Olymp registrado: {(g.olymp_txt != '').sum()} (revisar si incluye el precio de entrada).")
    L.append("")


def build_series(path):
    g = pd.read_csv(path).sort_values("epoch_ms")
    g["sec"] = g.epoch_ms // 1000
    s = g.groupby("sec").last()
    s = s.reindex(range(int(s.index.min()), int(s.index.max()) + 1))
    s["p"] = s.precio.ffill(limit=3)
    return s


def sim_rule(s, latency_s=0, pay=0.95, margin=0.015, volmin=0.7, strict=True, blocked=None):
    """Regla v9.3: |p| ≥ equilibrio+margen, dirección = base, vol_ratio ≥ volmin. Entrada a +latency_s, vence 60 s después."""
    p = s.p.values
    atr = s.atr.ffill().values
    ps = s.p_sube.values
    pb = s.p_base.fillna(0.5).values
    vr = s.vol_ratio.fillna(1).values
    t = s.index.values * 1000
    ok = s.precio.notna().values & (atr > 0) & ~np.isnan(ps)
    thr = 1 / (1 + pay) + margin
    last = -10 ** 9
    rows = []
    n = len(p)
    for i in range(0, n - 61 - latency_s, 5):
        if not ok[i] or i - last < 60:
            continue
        if blocked is not None and blocked[i:i + latency_s + 62].any():
            continue
        d = 1 if ps[i] >= 0.5 else -1
        if max(ps[i], 1 - ps[i]) < thr or vr[i] < volmin or (pb[i] - 0.5) * d <= 0:
            continue
        e, x = p[i + latency_s], p[i + latency_s + 60]
        if np.isnan(e) or np.isnan(x):
            continue
        last = i
        mv = (x - e) * d
        if strict:
            u = pay if mv > 0 else (0.0 if mv == 0 else -1.0)
        else:
            u = 0.5 * pay - 0.5 if abs(x - e) < 0.25 * atr[i] else (pay if mv > 0 else -1.0)
        rows.append((t[i], u, mv > 0, (p[i + latency_s] - p[i]) * d / atr[i] if atr[i] > 0 else 0.0))
    return pd.DataFrame(rows, columns=["t", "u", "win", "pre"])


def trade_mask(s, d):
    """True en los segundos de la grabación con una operación real abierta (columna op_abierta o, si no existe, por el historial)."""
    if "op_abierta" in s.columns and s.op_abierta.notna().any():
        return s.op_abierta.fillna(0).values.astype(bool)
    m = np.zeros(len(s), bool)
    if d is None:
        return m
    i0 = int(s.index.min())
    for t in (d.loc[d.tocada == "si", "epoch_ms"].values // 1000).astype(np.int64):
        a = int(t - i0)
        if -70 < a < len(s):
            m[max(a, 0):min(a + 64, len(s))] = True
    return m


def section_sim(paths, L, d=None):
    L.append("## 7. Simulación sobre las grabaciones, con latencia\n")
    if not paths:
        L.append("No se pasaron grabaciones.\n")
        return
    L.append("Regla v9.3 reproducida con las probabilidades grabadas segundo a segundo. Resultado estricto: gana si el precio "
             "leído terminó a favor, empate si terminó igual, pierde si no (sin descartar movimientos pequeños). "
             "La latencia es un SUPUESTO de escenario (entrada L segundos después de la señal), no una medición.\n")
    L.append("| Grabación | Latencia | n | Acierto | IC 95 % bloques (acierto) | Esperanza/$1 | Movimiento previo al toque (ATR, a favor +) |\n|---|---|---|---|---|---|---|")
    for path in paths:
        try:
            s = build_series(path)
        except Exception as e:
            L.append(f"| {path} | error: {e} | | | | | |")
            continue
        mask = trade_mask(s, d)
        for clean in (False, True):
            for lat in (0, 1, 2, 3):
                r = sim_rule(s, lat, blocked=mask if clean else None)
                if len(r) < 10:
                    continue
                ci = block_bootstrap(r.win.astype(float).values, r.t.values, block_min=30)
                tag = " · sin operación abierta" if clean else ""
                L.append(f"| {path.split('/')[-1]}{tag} | {lat} s | {len(r)} | {fmt_pct(r.win.mean())} | {fmt_ci(ci)} | {r.u.mean():+.3f} | {r.pre.mean():+.3f} |")
    L.append("")
    L.append("Las filas «sin operación abierta» excluyen las señales cuyo minuto se cruza con una operación real: en esos tramos la lectura del precio está degradada.\n")
    L.append("Advertencia de selección: los parámetros de la regla v9.3 salieron de una búsqueda de 480 combinaciones sobre dos grabaciones; "
             "en esas grabaciones el resultado está sesgado hacia arriba. Solo las grabaciones posteriores a la búsqueda son prueba fuera de muestra.\n")


def section_power(d, L):
    A = d[d.categoria.str.startswith("A")]
    be = float((1 / (1 + A.payout / 100)).mean()) if len(A) else 1 / 1.95
    L.append("## 8. Cuántas operaciones hacen falta para distinguir una ventaja real\n")
    L.append(f"Operaciones independientes necesarias para detectar, con 95 % de confianza (una cola) y 80 % de potencia, un acierto real frente al equilibrio de {fmt_pct(be)}:\n")
    L.append("| Acierto real supuesto | Operaciones necesarias |\n|---|---|")
    for p in (0.53, 0.55, 0.57, 0.60):
        L.append(f"| {fmt_pct(p)} | {n_needed(p, be)} |")
    L.append("\nCon dependencia temporal, el número real necesario es mayor.\n")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--historial", required=True)
    ap.add_argument("--grabacion", nargs="*", default=[])
    ap.add_argument("--out", default="informe_senales60s.md")
    a = ap.parse_args()
    d = load_hist(a.historial)
    L = [f"# Informe cuantitativo Señales 60s\n",
         f"Historial: {a.historial} · {len(d)} registros · {d.dt.min()} a {d.dt.max()} (hora de Colombia)\n"]
    section_inventory(d, L)
    section_real(d, L)
    section_dependence(d, L)
    section_calibration(d, L)
    section_champion(d, L)
    section_latency(d, L)
    section_sim(a.grabacion, L, d)
    section_power(d, L)
    open(a.out, "w", encoding="utf-8").write("\n".join(L))
    print(f"Informe escrito en {a.out}")


if __name__ == "__main__":
    main()
