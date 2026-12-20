package co.santiago.senales60s

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * V2.5 · ANÁLISIS TÉCNICO RÁPIDO sobre las velas ya leídas (sin leer la pantalla otra vez, < 1 ms con 60 velas).
 *
 *  - Parabolic SAR (0,02 / 0,02 / 0,20): punto por vela; si el precio está encima del SAR la tendencia es SUBE.
 *  - ZigZag: giros confirmados cuando el precio retrocede ≥ 1,2 × el rango medio de vela. Cada giro se etiqueta
 *    HH/LH (máximos) y HL/LL (mínimos). Estructura: HH + HL = SUBE, LH + LL = BAJA, mezcla = sin dirección.
 *  - Fuerza de vela: cuerpo de la última vela frente al cuerpo medio de las 20 anteriores (×1,8 o más = grande,
 *    ×0,4 o menos = chica/doji).
 *
 * Los tres alimentan votos nuevos del motor de votos (RSI, SAR, ZZ) que arrancan "en observación" (peso 0) y
 * solo pesan cuando aprenden con resultados que aciertan; y se dibujan en la capa visual y la tarjeta.
 * Todo en "unidades de pantalla" de las velas (más alto = precio más alto).
 */
object TechAnalysis {
    data class Pivot(val idx: Int, val price: Double, val high: Boolean, val label: String)

    data class Result(
        val sar: DoubleArray,          // valor del SAR por vela
        val sarUp: BooleanArray,       // true = tendencia SAR alcista en esa vela
        val sarDir: Int,               // dirección SAR de la última vela (+1/−1)
        val sarFlipAgo: Int,           // velas desde el último cambio del SAR
        val pivots: List<Pivot>,       // giros confirmados del ZigZag
        val zzDir: Int,                // estructura (+1 HH/HL, −1 LH/LL, 0 mezcla)
        val zzText: String,            // "HH·HL", "LH·LL", …
        val legDir: Int,               // tramo en curso desde el último giro (+1/−1/0)
        val bodyRatio: Double,         // cuerpo de la última vela / cuerpo medio
        val bodyRatios: DoubleArray,   // por vela (para las barras de fuerza)
        val avgRange: Double
    ) {
        val candleText: String get() = when {
            bodyRatio >= 1.8 -> String.format(java.util.Locale.US, "vela grande ×%.1f", bodyRatio)
            bodyRatio <= 0.4 -> "vela chica/doji"
            else -> String.format(java.util.Locale.US, "vela normal ×%.1f", bodyRatio)
        }
    }

    fun analyze(cs: List<Candle>): Result? {
        val n = cs.size
        if (n < 6) return null
        val ranges = cs.map { max(it.h - it.l, 1e-9) }
        val avgRange = ranges.takeLast(20).average()

        // --- Parabolic SAR ---
        val sar = DoubleArray(n); val up = BooleanArray(n)
        var isUp = cs[1].c >= cs[0].c
        var ep = if (isUp) max(cs[0].h, cs[1].h) else min(cs[0].l, cs[1].l)
        var s = if (isUp) min(cs[0].l, cs[1].l) else max(cs[0].h, cs[1].h)
        var af = 0.02
        sar[0] = s; sar[1] = s; up[0] = isUp; up[1] = isUp
        var flip = 1
        for (i in 2 until n) {
            s += af * (ep - s)
            if (isUp) {
                s = min(s, min(cs[i - 1].l, cs[i - 2].l))
                if (cs[i].l < s) { isUp = false; s = ep; ep = cs[i].l; af = 0.02; flip = i }
                else if (cs[i].h > ep) { ep = cs[i].h; af = min(0.2, af + 0.02) }
            } else {
                s = max(s, max(cs[i - 1].h, cs[i - 2].h))
                if (cs[i].h > s) { isUp = true; s = ep; ep = cs[i].h; af = 0.02; flip = i }
                else if (cs[i].l < ep) { ep = cs[i].l; af = min(0.2, af + 0.02) }
            }
            sar[i] = s; up[i] = isUp
        }

        // --- ZigZag ---
        val thr = 1.2 * avgRange
        val raw = ArrayList<Triple<Int, Double, Boolean>>()
        var dir = 0
        var hiI = 0; var loI = 0
        for (i in 1 until n) {
            if (cs[i].h > cs[hiI].h) hiI = i
            if (cs[i].l < cs[loI].l) loI = i
            when (dir) {
                0 -> {
                    if (cs[hiI].h - cs[i].l >= thr && hiI < i) { raw.add(Triple(hiI, cs[hiI].h, true)); dir = -1; loI = i }
                    else if (cs[i].h - cs[loI].l >= thr && loI < i) { raw.add(Triple(loI, cs[loI].l, false)); dir = 1; hiI = i }
                }
                1 -> if (cs[hiI].h - cs[i].l >= thr && hiI < i) { raw.add(Triple(hiI, cs[hiI].h, true)); dir = -1; loI = i }
                -1 -> if (cs[i].h - cs[loI].l >= thr && loI < i) { raw.add(Triple(loI, cs[loI].l, false)); dir = 1; hiI = i }
            }
        }
        val pivots = ArrayList<Pivot>()
        var lastH = Double.NaN; var lastL = Double.NaN
        for ((i, p, isH) in raw) {
            val lbl = if (isH) { val l = if (lastH.isNaN()) "H" else if (p > lastH) "HH" else "LH"; lastH = p; l }
                      else { val l = if (lastL.isNaN()) "L" else if (p > lastL) "HL" else "LL"; lastL = p; l }
            pivots.add(Pivot(i, p, isH, lbl))
        }
        val lh = pivots.lastOrNull { it.high }?.label ?: ""
        val ll = pivots.lastOrNull { !it.high }?.label ?: ""
        val zzDir = when {
            lh == "HH" && ll == "HL" -> 1
            lh == "LH" && ll == "LL" -> -1
            else -> 0
        }
        val zzText = listOf(lh, ll).filter { it.isNotEmpty() }.joinToString("·").ifEmpty { "sin giros" }

        // --- Fuerza de vela ---
        val bodies = cs.map { abs(it.c - it.o) }
        val ratios = DoubleArray(n) { i ->
            val from = max(0, i - 20)
            val ref = if (i > from) bodies.subList(from, i).average() else bodies[i]
            if (ref > 1e-9) bodies[i] / ref else 1.0
        }
        return Result(sar, up, if (up[n - 1]) 1 else -1, n - 1 - flip, pivots, zzDir, zzText, dir, ratios[n - 1], ratios, avgRange)
    }

    /** Voto RSI (reversa): RSI ≤ 40 → SUBE, RSI ≥ 60 → BAJA, en medio se abstiene. */
    fun rsiVote(rsi: Double): Int = when {
        rsi.isNaN() -> 0
        rsi <= 40.0 -> 1
        rsi >= 60.0 -> -1
        else -> 0
    }
}
