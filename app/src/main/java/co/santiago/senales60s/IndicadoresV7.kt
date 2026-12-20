package co.santiago.senales60s

import kotlin.math.*

/**
 * V7 · ANÁLISIS TÉCNICO INCREMENTAL sobre las velas del gráfico (una actualización por vela cerrada, sin recalcular
 * la historia): EMA 5/9/13/21/50, RSI 14, MACD 12/26/9, Bollinger 20/2, ATR 14, ADX 14 (+DI/−DI), estocástico 14,
 * momentum 10 y forma de la vela. Todo sale NORMALIZADO (en ATR o en escala −1..1) como características del modelo:
 * ningún indicador decide solo.
 */
class IndicadoresV7 {
    private class E(val n: Int) { var v = Double.NaN; fun up(x: Double): Double { val a = 2.0 / (n + 1); v = if (v.isNaN()) x else v + a * (x - v); return v } }

    // V7.6 · CRUCE DE EMAs 4 / 8 / 16 (la "rápida" que va pegada al precio, la media y la lenta)
    private val x4 = E(4); private val x8 = E(8); private val x16 = E(16)
    var ema4 = Double.NaN; private set
    var ema8 = Double.NaN; private set
    var ema16 = Double.NaN; private set
    /** +1 si en esta vela las tres quedaron alineadas al alza (4 > 8 > 16) y en la anterior no; −1 a la baja; 0 si no hubo cruce. */
    var cruce = 0; private set
    /** Velas desde el último cruce y su dirección. */
    var velasDesdeCruce = 99; private set
    var dirCruce = 0; private set
    private var alinPrev = 0
    fun alineacion(): Int = if (ema4.isNaN()) 0 else if (ema4 > ema8 && ema8 > ema16) 1 else if (ema4 < ema8 && ema8 < ema16) -1 else 0
    private val e5 = E(5); private val e9 = E(9); private val e13 = E(13); private val e21 = E(21); private val e50 = E(50)
    private val m12 = E(12); private val m26 = E(26); private val sig = E(9)
    private var gan = Double.NaN; private var per = Double.NaN
    private var atr = Double.NaN; private var pdm = Double.NaN; private var ndm = Double.NaN; private var adx = Double.NaN
    private val ult = ArrayDeque<V>()
    private data class V(val o: Double, val h: Double, val l: Double, val c: Double)
    var n = 0; private set

    /** Nombres de las características (mismo orden que [vector]). */
    companion object {
        val NOMBRES = arrayOf("precio-EMA5", "EMA5-EMA13", "EMA9-EMA21", "EMA21-EMA50", "RSI", "MACD hist", "posición Bollinger", "ancho Bollinger",
            "ADX", "+DI−DI", "estocástico", "momentum 10", "cuerpo", "mecha sup", "mecha inf", "distancia a zona", "eficiencia", "volatilidad relativa")
        val N = NOMBRES.size
    }

    // valores legibles (para la pantalla)
    var rsi = 50.0; private set
    var adxV = 0.0; private set
    var stoch = 50.0; private set
    var macdHist = 0.0; private set
    var bbPos = 0.0; private set
    val atrV get() = atr
    /** V7.5 · CANAL: media móvil simple de 20 velas de los MÁXIMOS (techo) y de los MÍNIMOS (piso). */
    var canalH = Double.NaN; private set
    var canalL = Double.NaN; private set
    private val canalHist = ArrayDeque<Pair<Double, Double>>()
    /** Canal de hace [k] velas (para ver si se inclina). */
    fun canalAtras(k: Int): Pair<Double, Double>? = canalHist.elementAtOrNull(canalHist.size - 1 - k)
    /** Mínimo de los mínimos y máximo de los máximos de las [n] velas anteriores a la última. */
    fun extremosPrevios(n: Int): Pair<Double, Double>? { val l = ult.toList(); if (l.size < n + 1) return null
        val p = l.subList(l.size - 1 - n, l.size - 1); return p.minOf { it.l } to p.maxOf { it.h } }
    fun ultimaVela(): DoubleArray? = ult.lastOrNull()?.let { doubleArrayOf(it.o, it.h, it.l, it.c) }
    fun ema(p: Int) = when (p) { 5 -> e5.v; 9 -> e9.v; 13 -> e13.v; 21 -> e21.v; else -> e50.v }

    fun reset() {
        listOf(e5, e9, e13, e21, e50, m12, m26, sig).forEach { it.v = Double.NaN }
        canalH = Double.NaN; canalL = Double.NaN; canalHist.clear()
        listOf(x4, x8, x16).forEach { it.v = Double.NaN }; ema4 = Double.NaN; ema8 = Double.NaN; ema16 = Double.NaN; cruce = 0; velasDesdeCruce = 99; dirCruce = 0; alinPrev = 0
        gan = Double.NaN; per = Double.NaN; atr = Double.NaN; pdm = Double.NaN; ndm = Double.NaN; adx = Double.NaN; ult.clear(); n = 0
    }

    fun up(o: Double, h: Double, l: Double, c: Double) {
        val prev = ult.lastOrNull()
        ult.addLast(V(o, h, l, c)); while (ult.size > 60) ult.removeFirst(); n++
        e5.up(c); e9.up(c); e13.up(c); e21.up(c); e50.up(c)
        ema4 = x4.up(c); ema8 = x8.up(c); ema16 = x16.up(c)
        val al = if (n >= 16) alineacion() else 0
        cruce = if (al != 0 && al != alinPrev) al else 0
        if (cruce != 0) { velasDesdeCruce = 0; dirCruce = cruce } else velasDesdeCruce++
        alinPrev = al
        val mac = m12.up(c) - m26.up(c); val s = sig.up(mac); macdHist = mac - s
        if (prev != null) {
            val d = c - prev.c
            val g = max(d, 0.0); val p = max(-d, 0.0)
            gan = if (gan.isNaN()) g else (gan * 13 + g) / 14; per = if (per.isNaN()) p else (per * 13 + p) / 14
            rsi = if (gan + per <= 0) 50.0 else 100 * gan / (gan + per)
            val tr = maxOf(h - l, abs(h - prev.c), abs(l - prev.c))
            val up = h - prev.h; val dn = prev.l - l
            val pd = if (up > dn && up > 0) up else 0.0; val nd = if (dn > up && dn > 0) dn else 0.0
            atr = if (atr.isNaN()) tr else (atr * 13 + tr) / 14
            pdm = if (pdm.isNaN()) pd else (pdm * 13 + pd) / 14; ndm = if (ndm.isNaN()) nd else (ndm * 13 + nd) / 14
            if (atr > 0) { val pdi = 100 * pdm / atr; val ndi = 100 * ndm / atr; val dx = if (pdi + ndi > 0) 100 * abs(pdi - ndi) / (pdi + ndi) else 0.0
                adx = if (adx.isNaN()) dx else (adx * 13 + dx) / 14; adxV = adx }
        } else atr = h - l
        val v20c = ult.toList().takeLast(20)
        if (v20c.size >= 20) { canalH = v20c.sumOf { it.h } / 20; canalL = v20c.sumOf { it.l } / 20
            canalHist.addLast(canalH to canalL); while (canalHist.size > 30) canalHist.removeFirst() }
        val v14 = ult.toList().takeLast(14); val hh = v14.maxOf { it.h }; val ll = v14.minOf { it.l }
        stoch = if (hh > ll) 100 * (c - ll) / (hh - ll) else 50.0
        val v20 = ult.toList().takeLast(20).map { it.c }; val mid = v20.average(); val sd = sqrt(v20.sumOf { (it - mid).pow(2) } / v20.size)
        bbPos = if (sd > 0) (c - mid) / (2 * sd) else 0.0
    }

    /** Vector normalizado (recortado a ±3). [zonaDist] = distancia firmada a la zona más cercana en ATR; [er] firmada. */
    fun vector(zonaDist: Double, erFirmada: Double, volRel: Double): DoubleArray? {
        if (n < 6 || atr.isNaN() || atr <= 0) return null
        val a = atr; val last = ult.last()
        val v20 = ult.toList().takeLast(20).map { it.c }; val mid = v20.average(); val sd = sqrt(v20.sumOf { (it - mid).pow(2) } / v20.size)
        val mom = if (ult.size > 10) last.c - ult.elementAt(ult.size - 11).c else 0.0
        val pdi = if (atr > 0 && !pdm.isNaN()) 100 * pdm / atr else 0.0; val ndi = if (atr > 0 && !ndm.isNaN()) 100 * ndm / atr else 0.0
        val f = doubleArrayOf(
            (last.c - e5.v) / a, (e5.v - e13.v) / a, (e9.v - e21.v) / a, (e21.v - e50.v) / a,
            (rsi - 50) / 25, macdHist / a, bbPos, ln(max(1e-6, 4 * sd / a)),
            (if (adx.isNaN()) 0.0 else adx) / 50, (pdi - ndi) / 50, (stoch - 50) / 50, mom / a,
            (last.c - last.o) / a, (last.h - max(last.o, last.c)) / a, (min(last.o, last.c) - last.l) / a,
            zonaDist, erFirmada * 3, ln(max(1e-6, volRel)))
        for (i in f.indices) f[i] = if (f[i].isNaN()) 0.0 else f[i].coerceIn(-3.0, 3.0)
        return f
    }
}
