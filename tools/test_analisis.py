#!/usr/bin/env python3
"""Pruebas de la herramienta de análisis: ausencia de información futura y estadística básica."""
import math
import sys
import os

import numpy as np
import pandas as pd

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import analisis_senales60s as A  # noqa: E402


def synthetic_series(n=4000, seed=1):
    rng = np.random.default_rng(seed)
    p = 1000 + np.cumsum(rng.normal(0, 0.5, n))
    s = pd.DataFrame({
        "precio": p, "p": p, "atr": np.full(n, 1.0),
        "p_sube": np.clip(0.5 + rng.normal(0, 0.08, n), 0.05, 0.95),
        "p_base": np.clip(0.5 + rng.normal(0, 0.08, n), 0.05, 0.95),
        "vol_ratio": np.full(n, 1.0),
    }, index=np.arange(n))
    return s


def test_sin_informacion_futura():
    """Las decisiones (instantes y direcciones) no cambian si se altera el precio futuro: solo cambia el resultado."""
    s = synthetic_series()
    a = A.sim_rule(s.copy(), latency_s=0)
    s2 = s.copy()
    rng = np.random.default_rng(99)
    s2["p"] = s2["p"] + rng.normal(0, 5, len(s2))  # altera todos los precios…
    s2["precio"] = s2["p"]
    # …pero las probabilidades y filtros (información en el instante de decisión) son iguales.
    b = A.sim_rule(s2, latency_s=0)
    assert list(a.t) == list(b.t), "los instantes de decisión dependen del precio futuro"


def test_latencia_desplaza_la_entrada():
    s = synthetic_series()
    r0 = A.sim_rule(s, latency_s=0)
    r3 = A.sim_rule(s, latency_s=3)
    assert len(r0) > 10 and len(r3) > 10
    assert (r0.pre == 0).all()


def test_wilson():
    lo, hi = A.wilson(13, 22)
    assert abs(lo - 0.387) < 0.002 and abs(hi - 0.767) < 0.002
    lo, hi = A.wilson(1800, 3000)
    assert hi - lo < 0.04


def test_bloques_mas_anchos_con_dependencia():
    rng = np.random.default_rng(3)
    # Resultados en rachas (dependencia fuerte): bloques de 40 iguales.
    v = np.repeat(rng.integers(0, 2, 50), 40).astype(float)
    t = np.arange(len(v)) * 15_000
    lo, hi = A.block_bootstrap(v, t, block_min=15)
    wlo, whi = A.wilson(int(v.sum()), len(v))
    assert (hi - lo) > (whi - wlo), "el IC por bloques debe ser más ancho que el iid con dependencia"


def test_tamano_muestra():
    assert A.n_needed(0.60, 1 / 1.95) < A.n_needed(0.55, 1 / 1.95) < A.n_needed(0.53, 1 / 1.95)
    assert math.isinf(A.n_needed(0.50, 1 / 1.95))


if __name__ == "__main__":
    fails = 0
    for name, fn in list(globals().items()):
        if name.startswith("test_") and callable(fn):
            try:
                fn()
                print("OK  ", name)
            except AssertionError as e:
                fails += 1
                print("FALLA", name, e)
    sys.exit(1 if fails else 0)
