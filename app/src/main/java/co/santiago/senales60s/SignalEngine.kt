package co.santiago.senales60s

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

data class Feature(val name: String, val detail: String, val weight: Double, val value: Double)

/** level: 0 = informativo, 1 = precaución, 2 = bloquea la señal */
data class Risk(val level: Int, val title: String, val detail: String)

/**
 * state: "up"/"down" = operar; "lean_up"/"lean_down" = inclinación sin ventaja suficiente;
 * "wait" = sin dirección; "block" = condición de riesgo.
 */
data class SignalResult(
    val ready: Boolean,
    val state: String,
    val dir: Int,
    val strength: Double,
    val bucket: Int,
    val pModel: Double,
    val pEst: Double,
    val calibN: Int,
    val score: Double,
    val agree: Double,
    val thr: Double,
    val be: Double,
    val volRatio: Double,
    val atrPx: Double,
    val lastRangePx: Double,
    val projPx: Double,
    val horizon: Int,
    val features: List<Feature>,
    val risks: List<Risk>,
    val candles: Int,
    val xs: DoubleArray = DoubleArray(0),
    val pPriorUp: Double = 0.5,
    val backed: Boolean = true,
    /** Patrones de velas detectados en las últimas velas (texto para la burbuja). */
    val patterns: String = "",
    /** Por qué no se emite dictamen aunque la probabilidad alcance: "", "sesgo", "plano", "chico". */
    val hold: String = "",
    /** v9.11: valores crudos de RSI 14, estocástico %K y posición en Bollinger (1 = banda superior) para detectar zonas extremas. */
    val rsi: Double = Double.NaN,
    val stochK: Double = Double.NaN,
    val bbPos: Double = Double.NaN
)

/** Motor de señales para operaciones de 60 segundos. Los indicadores se calculan relativos al ATR. */
class SignalEngine {
    private var lastState = ""
    private var stableCount = 0
    var confirmed = "wait"
        private set

    private var wins = 0
    private var losses = 0
    private var streak = 0
    private var pauseUntil = 0L

    fun mark(win: Boolean) {
        if (win) {
            wins++
            streak = 0
        } else {
            losses++
            streak++
            if (streak >= 3) {
                pauseUntil = System.currentTimeMillis() + 15 * 60_000L
                streak = 0
            }
        }
    }

    fun manualStats(): Pair<Int, Int> = Pair(wins, losses)

    /** Devuelve true cuando aparece una nueva señal operable (para vibrar). */
    fun confirm(r: SignalResult): Boolean {
        if (r.state == lastState) stableCount++ else {
            lastState = r.state
            stableCount = 1
        }
        if (stableCount >= 2 && r.state != confirmed) {
            val prev = confirmed
            confirmed = r.state
            return (confirmed == "up" || confirmed == "down") && prev != confirmed
        }
        return false
    }

    fun bucketOf(strength: Double): Int = when {
        strength < 0.08 -> 0
        strength < 0.16 -> 1
        strength < 0.28 -> 2
        else -> 3
    }

    fun analyze(
        r: Reading,
        payout: Double,
        minConf: Double,
        now: Long,
        candleSec: Double,
        calib: (Int, Int) -> Pair<Int, Int>,
        recent: Pair<Int, Int>,
        extraThr: Double,
        /** v9.8: bloqueo externo (guardia de régimen CUSUM) con su motivo; null = sin bloqueo. */
        externalBlock: String? = null,
        /** v9.8: false = no usar la guardia antigua (<35 % en las últimas 20 muestras). */
        legacyGuard: Boolean = true
    ): SignalResult {
        val be = 1.0 / (1.0 + payout / 100.0)
        val thr = (if (minConf > 0) max(be + 0.015, minConf / 100.0) else be + 0.015) + extraThr
        val cs = r.candles
        if (cs.size < 20) {
            val risks = listOf(
                Risk(
                    2, "No veo suficientes velas (${cs.size})",
                    "Usa gráfico de velas japonesas y deja visibles 30 a 60 velas."
                )
            )
            return SignalResult(false, "block", 1, 0.0, 0, 0.5, 0.5, 0, 0.0, 0.0, thr, be, 1.0, 0.0, 0.0, 0.0, 1, emptyList(), risks, cs.size)
        }

        val c = DoubleArray(cs.size) { cs[it].c }
        val a = atr(cs, 14)
        val last = cs[cs.size - 1]
        val prevCandle = cs[cs.size - 2]
        val f = ArrayList<Feature>()

        val e5 = emaArr(c, 5)
        val e13 = emaArr(c, 13)
        val trend = tanh((e5[e5.size - 1] - e13[e13.size - 1]) / a)
        f.add(Feature("Tendencia", "EMA 5 vs EMA 13", 1.2, trend))

        // Horizonte: cuántas velas caben en 1 minuto.
        val hz = max(1, min(12, (60.0 / max(1.0, candleSec)).roundToInt()))

        // Proyección a 1 minuto: regresión lineal de los cierres recientes extendida hz velas.
        val nReg = max(6, min(c.size, 2 * hz + 2))
        var sx = 0.0
        var sy = 0.0
        var sxy = 0.0
        var sxx = 0.0
        for (k in 0 until nReg) {
            val y = c[c.size - nReg + k]
            sx += k
            sy += y
            sxy += k * y
            sxx += k.toDouble() * k
        }
        val slope = (nReg * sxy - sx * sy) / (nReg * sxx - sx * sx)
        val projPx = slope * hz
        val proj = tanh(projPx / a * 0.8)
        f.add(Feature("Proyección 1 min", "tendencia de las últimas $nReg velas extendida $hz velas", 1.4, proj))

        val back = c[max(0, c.size - 1 - hz)]
        val mom = tanh((c[c.size - 1] - back) / a * 0.5)
        f.add(Feature("Impulso 1 min", "cambio en las últimas $hz velas", 1.0, mom))

        val rs = rsi(c, 14)
        val fr = when {
            rs > 70 -> -min(1.0, (rs - 70) / 20)
            rs < 30 -> min(1.0, (30 - rs) / 20)
            else -> (rs - 50) / 20 * 0.25
        }
        val rsTxt = when {
            rs > 70 -> " · sobrecompra"
            rs < 30 -> " · sobreventa"
            else -> ""
        }
        f.add(Feature("RSI 14", "RSI ${rs.roundToInt()}$rsTxt", 0.9, fr))

        val n20 = min(20, c.size)
        var sum = 0.0
        for (i in c.size - n20 until c.size) sum += c[i]
        val mid = sum / n20
        var sq = 0.0
        for (i in c.size - n20 until c.size) sq += (c[i] - mid) * (c[i] - mid)
        val sd = sqrt(sq / n20)
        val pb = if (sd > 0) (c[c.size - 1] - mid) / (2 * sd) else 0.0
        val fb = when {
            pb > 1 -> -min(1.0, (pb - 1) * 2 + 0.4)
            pb < -1 -> min(1.0, (-pb - 1) * 2 + 0.4)
            else -> -pb * 0.15
        }
        f.add(Feature("Bollinger", "posición ${(pb * 100).roundToInt()} %", 0.8, fb))

        var streakLen = 0
        val dirLast = prevCandle.up
        for (i in cs.size - 2 downTo 0) {
            if (cs[i].up == dirLast) streakLen++ else break
        }
        val fs = if (streakLen >= 4) (if (dirLast) -1.0 else 1.0) * min(1.0, (streakLen - 3) * 0.35) else 0.0
        f.add(Feature("Racha", "$streakLen velas ${if (dirLast) "verdes" else "rojas"} seguidas", 0.7, fs))

        val rej = clamp((wickBias(last) * 0.6 + wickBias(prevCandle) * 0.4) * 1.2)
        val rejTxt = when {
            rej > 0.1 -> "rechazo de precios bajos"
            rej < -0.1 -> "rechazo de precios altos"
            else -> "sin rechazo claro"
        }
        f.add(Feature("Mechas", rejTxt, 0.8, rej))

        var fst = 0.0
        var kTxt = "sin dato"
        var kVal = Double.NaN
        if (cs.size >= 17) {
            val ks = DoubleArray(3) { j ->
                val end = cs.size - 3 + j
                var hh = -Double.MAX_VALUE
                var ll = Double.MAX_VALUE
                for (i in end - 13..end) {
                    hh = max(hh, cs[i].h)
                    ll = min(ll, cs[i].l)
                }
                if (hh == ll) 50.0 else (cs[end].c - ll) / (hh - ll) * 100
            }
            val k = ks[2]
            kVal = k
            val d = ks.average()
            val ext = when {
                k > 85 -> -0.4
                k < 15 -> 0.4
                else -> 0.0
            }
            fst = clamp(clamp((k - d) / 25) * 0.6 + ext)
            kTxt = "%K ${k.roundToInt()} · %D ${d.roundToInt()}"
        }
        f.add(Feature("Estocástico", kTxt, 0.6, fst))

        var fm = 0.0
        var mTxt = "sin dato"
        if (c.size >= 35) {
            val ef = emaArr(c, 12)
            val es = emaArr(c, 26)
            val macd = DoubleArray(c.size) { ef[it] - es[it] }
            val sig = emaArr(macd, 9)
            val h1 = macd[macd.size - 1] - sig[sig.size - 1]
            val h0 = macd[macd.size - 2] - sig[sig.size - 2]
            fm = tanh(h1 / a * 1.5) * 0.6 + tanh((h1 - h0) / a * 4) * 0.4
            mTxt = "histograma " + (if (h1 >= 0) "positivo" else "negativo") + (if (h1 >= h0) ", creciendo" else ", cayendo")
        }
        f.add(Feature("MACD", mTxt, 0.9, fm))

        var sw = 0.0
        var sv = 0.0
        for (x in f) {
            sw += x.weight
            sv += x.weight * x.value
        }
        val score = sv / sw
        val dir = if (score >= 0) 1 else -1
        val active = f.filter { abs(it.value) > 0.1 }
        val agree = if (active.isEmpty()) 0.0 else active.count { (it.value >= 0) == (score >= 0) }.toDouble() / active.size

        // Fuerza = puntuación ajustada por el acuerdo entre indicadores.
        val agreeFactor = max(0.0, min(1.2, (agree - 0.4) / 0.4))
        val strength = abs(score) * agreeFactor
        val bucket = bucketOf(strength)
        val pModel = min(0.75, 0.5 + 0.3 * strength)

        // Modelo base + lo aprendido de resultados reales (Learner).
        val pPriorUp = if (score >= 0) pModel else 1 - pModel
        // Patrones de velas japonesas de las últimas velas: entran al aprendizaje en vivo,
        // que les da peso según su acierto real en este activo (empiezan en 0, sin opinión previa).
        val (pv, ptxt) = candlePatterns(cs)
        val xs = DoubleArray(f.size + pv.size) { if (it < f.size) f[it].value else pv[it - f.size] }
        val pUpL = Learner.predictUp(pPriorUp, xs)
        val fdir = if (pUpL >= 0.5) 1 else -1
        val pEst = max(pUpL, 1 - pUpL)
        val pUpNB = Learner.predictUpNoBias(pPriorUp, xs)
        val backed = (pUpNB - 0.5) * fdir > 0
        val cn = calib(bucket, fdir).second

        // Riesgos
        val risks = ArrayList<Risk>()
        val ranges = cs.map { it.h - it.l }.sorted()
        val med = max(ranges[ranges.size / 2], 1.0)
        val recentRange = cs.takeLast(3).map { it.h - it.l }.average()
        val volR = recentRange / med
        when {
            volR > 2.5 -> risks.add(Risk(2, "Volatilidad extrema", "Velas ${fmt1(volR)}× más grandes de lo normal."))
            volR > 1.7 -> risks.add(Risk(1, "Volatilidad alta", "Velas ${fmt1(volR)}× lo normal. Baja el monto."))
            volR < 0.4 -> risks.add(Risk(1, "Mercado plano", "Velas muy pequeñas: un tick decide la operación."))
            else -> risks.add(Risk(0, "Volatilidad normal", "Velas ${fmt1(volR)}× el promedio."))
        }
        if (last.h - last.l > 3 * med) {
            risks.add(Risk(2, "Vela gigante", "La vela actual es enorme. Espera a que el precio se calme."))
        }
        if (agree < 0.6) {
            risks.add(Risk(1, "Indicadores divididos", "Solo ${(agree * 100).roundToInt()} % apunta en la misma dirección."))
        }
        // Guardia de régimen (validada con 4,9 h de Silver OTC): si el modelo viene fallando
        // en sus muestras recientes, el mercado cambió de comportamiento y no se emiten dictámenes.
        if (externalBlock != null) {
            risks.add(Risk(2, "El modelo va fallando ahora", externalBlock))
        }
        if (legacyGuard && recent.second >= 20 && recent.first.toDouble() / recent.second < 0.35) {
            risks.add(Risk(2, "El modelo va fallando ahora", "Acertó ${recent.first} de las últimas ${recent.second} muestras. Pausa hasta que se recupere."))
        }
        if (now < pauseUntil) {
            val mins = (pauseUntil - now) / 60000 + 1
            risks.add(Risk(2, "Pausa por 3 pérdidas seguidas", "Vuelve en $mins min."))
        }

        val blocked = risks.any { it.level == 2 }
        // Filtros de calidad del dictamen: en mercado plano o con un movimiento esperado mínimo,
        // el resultado a 60 s lo decide el ruido (y la lectura no puede distinguirlo).
        // Movimiento del precio en el último minuto (en unidades de pantalla).
        val mv60 = c[c.size - 1] - c[max(0, c.size - 1 - hz)]
        // Dirección de los indicadores puros (sin lo aprendido). Validado con 22 h grabadas:
        // exigir que el dictamen coincida con ellos y no vaya contra un minuto de tendencia clara
        // subió el acierto de 53,9 % a 56,5 % y bajó las rachas de 3 pérdidas de 24 a 9.
        val baseDir = if (pPriorUp >= 0.5) 1 else -1
        val hold = when {
            // Configuración validada con búsqueda en un día y prueba en otro (15-16 vs 17 oct, ambos sentidos):
            // dirección igual a los indicadores base + volatilidad ≥ 0,7 del normal → 61 % y 62 % de acierto.
            !backed -> "sesgo"
            baseDir != fdir -> "contra"
            volR < 0.7 -> "plano"
            abs(projPx) < 0.2 * a -> "chico"
            else -> ""
        }
        val state = when {
            blocked -> "block"
            strength < 0.04 && pEst < 0.52 -> "wait"
            pEst >= thr && hold.isEmpty() -> if (fdir > 0) "up" else "down"
            else -> if (fdir > 0) "lean_up" else "lean_down"
        }
        return SignalResult(
            true, state, fdir, strength, bucket, pModel, pEst, cn, score, agree, thr, be,
            volR, a, last.h - last.l, projPx, hz, f, risks, cs.size, xs, pPriorUp, backed, ptxt, hold,
            rsi = rs, stochK = kVal, bbPos = pb
        )
    }

    /**
     * Patrones de velas sobre las 3 últimas velas cerradas. Devuelve 5 valores (+1 alcista, −1 bajista):
     * envolvente, pin bar (martillo/estrella fugaz), tres velas del mismo color, vela de impulso grande,
     * doji tras movimiento (indecisión que suele girar).
     */
    private fun candlePatterns(cs: List<Candle>): Pair<DoubleArray, String> {
        val out = DoubleArray(5)
        if (cs.size < 5) return Pair(out, "")
        val k0 = cs[cs.size - 2]  // última vela cerrada (la última de la lista está en formación)
        val k1 = cs[cs.size - 3]
        val k2 = cs[cs.size - 4]
        val ranges = cs.takeLast(30).map { it.h - it.l }.sorted()
        val med = max(ranges[ranges.size / 2], 1.0)
        fun body(k: Candle) = abs(k.c - k.o)
        fun upW(k: Candle) = k.h - max(k.o, k.c)
        fun loW(k: Candle) = min(k.o, k.c) - k.l
        val names = ArrayList<String>()
        if (k0.up && !k1.up && k0.c >= k1.o && k0.o <= k1.c) { out[0] = 1.0; names.add("envolvente alcista") }
        else if (!k0.up && k1.up && k0.c <= k1.o && k0.o >= k1.c) { out[0] = -1.0; names.add("envolvente bajista") }
        val r0 = k0.h - k0.l
        if (r0 > 0.5 * med) {
            if (loW(k0) >= 2 * body(k0) && upW(k0) <= body(k0)) { out[1] = 1.0; names.add("martillo") }
            else if (upW(k0) >= 2 * body(k0) && loW(k0) <= body(k0)) { out[1] = -1.0; names.add("estrella fugaz") }
        }
        if (k0.up && k1.up && k2.up && k0.c > k1.c && k1.c > k2.c) { out[2] = 1.0; names.add("3 velas verdes") }
        else if (!k0.up && !k1.up && !k2.up && k0.c < k1.c && k1.c < k2.c) { out[2] = -1.0; names.add("3 velas rojas") }
        if (body(k0) > 2 * med) { out[3] = if (k0.up) 1.0 else -1.0; names.add(if (k0.up) "vela grande verde" else "vela grande roja") }
        if (r0 > 0 && body(k0) < 0.1 * r0) {
            out[4] = if (k1.up) -1.0 else 1.0
            names.add(if (k1.up) "doji tras subida" else "doji tras bajada")
        }
        return Pair(out, names.joinToString(" · "))
    }

    private fun wickBias(k: Candle): Double {
        val range = k.h - k.l
        if (range <= 0) return 0.0
        val upper = k.h - max(k.o, k.c)
        val lower = min(k.o, k.c) - k.l
        return (lower - upper) / range
    }

    private fun emaArr(v: DoubleArray, n: Int): DoubleArray {
        val k = 2.0 / (n + 1)
        val out = DoubleArray(v.size)
        var e = v[0]
        for (i in v.indices) {
            e = if (i == 0) v[0] else v[i] * k + e * (1 - k)
            out[i] = e
        }
        return out
    }

    private fun rsi(v: DoubleArray, n: Int): Double {
        if (v.size < n + 1) return 50.0
        var g = 0.0
        var l = 0.0
        for (i in 1..n) {
            val d = v[i] - v[i - 1]
            if (d > 0) {
                g += d
            } else {
                l -= d
            }
        }
        g /= n
        l /= n
        for (i in n + 1 until v.size) {
            val d = v[i] - v[i - 1]
            g = (g * (n - 1) + max(d, 0.0)) / n
            l = (l * (n - 1) + max(-d, 0.0)) / n
        }
        if (l == 0.0) return if (g == 0.0) 50.0 else 100.0
        return 100 - 100 / (1 + g / l)
    }

    private fun atr(c: List<Candle>, n: Int): Double {
        if (c.size < 2) return 1.0
        val tr = ArrayList<Double>()
        for (i in 1 until c.size) {
            val p = c[i - 1].c
            tr.add(maxOf(c[i].h - c[i].l, abs(c[i].h - p), abs(c[i].l - p)))
        }
        val m = min(n, tr.size)
        var a = tr.take(m).average()
        for (i in m until tr.size) a = (a * (n - 1) + tr[i]) / n
        return max(a, 1.0)
    }

    private fun clamp(x: Double) = max(-1.0, min(1.0, x))
    private fun fmt1(x: Double) = String.format("%.1f", x)
}
