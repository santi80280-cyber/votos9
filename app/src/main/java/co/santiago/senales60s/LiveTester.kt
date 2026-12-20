package co.santiago.senales60s

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * V4.1 · TESTER EN VIVO.
 *
 * 1) Sigue el precio segundo a segundo (sin importar el tamaño de vela) y cada segundo proyecta hacia dónde irá
 *    en 20, 30 y 60 s con un modelo que APRENDE SOLO: cuando pasan esos segundos compara la proyección con lo que
 *    hizo el precio y corrige sus pesos (regresión logística en línea). Mide su propio acierto y el tamaño típico
 *    del movimiento, así que lo que muestra en pantalla está validado con datos frescos.
 *
 * 2) Sigue cada operación desde la entrada hasta 30 s DESPUÉS del vencimiento: cuánto llegó a ir a favor (MFE) y en
 *    contra (MAE), con qué margen terminó (amplio / medio / por centavos) y qué hizo el precio después
 *    (siguió a favor / se devolvió / lateral). Todo queda en seguimiento.csv y alimenta el diagnóstico.
 *
 * Todo en unidades de ATR (rango medio) para comparar mercados tranquilos y bruscos. Cálculo liviano (< 0,1 ms).
 */
class LiveTester {
    companion object {
        val H = intArrayOf(20, 30, 60)
        private const val NF = 7
        private const val LR = 0.01
        private const val L2 = 0.0005
        private const val DECAY = 0.998
        fun sig(z: Double) = 1.0 / (1.0 + exp(-z.coerceIn(-30.0, 30.0)))
        fun marginClass(m: Double) = when { abs(m) >= 0.5 -> "amplio"; abs(m) >= 0.15 -> "medio"; else -> "por centavos" }
        fun postClass(p: Double) = when { p > 0.2 -> "siguió a favor"; p < -0.2 -> "se devolvió"; else -> "lateral" }
        const val FILE = "seguimiento.csv"
        const val CSV_HEADER = "t,fecha,dir,estrategia,operada,entrada,venc_s,max_a_favor_atr,max_en_contra_atr,al_vencer_atr,margen,despues_30s_atr,despues,tester_a_favor,olymp_gano"
        const val GATE_ACC = 0.54
        const val GATE_N = 300.0
        const val GATE_P = 0.58

        /** Freno: solo con acierto demostrado y proyección fuerte en contra de la dirección. */
        fun gate(p: Proj, dir: Int): Boolean =
            dir != 0 && p.acc >= GATE_ACC && p.n >= GATE_N && p.dir != dir && max(p.pUp, 1 - p.pUp) >= GATE_P

        fun arrow(d: Int) = if (d > 0) "▲" else "▼"

        fun projText(ps: List<Proj>): String = if (ps.isEmpty()) "🔭 Tester: juntando 30 s de precio…" else
            "🔭 Tester " + ps.filter { it.h != 20 }.joinToString(" · ") { p ->
                String.format(Locale.US, "%ds %s %.0f%%", p.h, arrow(p.dir), max(p.pUp, 1 - p.pUp) * 100) +
                    (if (p.n < 30) " (aprendiendo)" else String.format(Locale.US, " (acierta %.0f%% de %.0f)", p.acc * 100, p.n))
            }

        fun traceText(tr: Trace): String {
            val res = if (tr.olympWin >= 0) (if (tr.olympWin == 1) "✓" else "✗") else (if (tr.priceWin) "✓" else "✗")
            return String.format(Locale.US, "📍 Última %s %s %s (%+.2f ATR) · máx a favor %+.2f / en contra %+.2f · después %s (%+.2f)",
                arrow(tr.dir), res, tr.margin, tr.atExp, tr.mfe, tr.mae, tr.after, tr.post)
        }
    }

    data class Proj(val h: Int, val pUp: Double, val expMove: Double, val acc: Double, val n: Double) {
        val dir: Int get() = if (pUp >= 0.5) 1 else -1
    }

    class Trace(val id: Long, val t0: Long, val dir: Int, var entry: Double, var horizonMs: Long, val atr: Double, val strategy: String, val tapped: Boolean) {
        var mfe = 0.0; var mae = 0.0
        var atExp = Double.NaN; var post = Double.NaN
        var projAgreed = 0      // +1 la proyección del tester estaba a favor, −1 en contra, 0 sin opinión
        var olympWin = -1       // resultado de Olymp si se conoce (1/0)
        var done = false
        val margin: String get() = if (atExp.isNaN()) "" else marginClass(atExp)
        val after: String get() = if (post.isNaN()) "" else postClass(post)
        val priceWin: Boolean get() = atExp > 0
    }

    private val buf = ArrayDeque<Pair<Long, Double>>()
    private var asset = ""
    private var lastT = 0L
    private val w = Array(H.size) { DoubleArray(NF + 1) }
    private val accC = DoubleArray(H.size)
    private val accN = DoubleArray(H.size)
    private val mag = DoubleArray(H.size) { 0.4 }
    /** count = la proyección cuenta para el acierto (solo una cada H s: proyecciones que no se pisan, acierto honesto). */
    private class Pending(val t: Long, val p0: Double, val x: DoubleArray, val pUp: Double, val atr: Double, val count: Boolean)
    private val lastCountT = LongArray(H.size)
    private val pend = Array(H.size) { ArrayDeque<Pending>() }
    private val open = ArrayList<Trace>()
    val finished = ArrayDeque<Trace>()
    @Volatile var last: List<Proj> = emptyList(); private set
    var onTraceDone: ((Trace) -> Unit)? = null

    private fun priceAgo(t: Long, sec: Int): Double? {
        val target = t - sec * 1000L
        var best: Pair<Long, Double>? = null
        for (e in buf) { if (e.first <= target) best = e else break }
        return best?.takeIf { target - it.first <= 2_500L }?.second
    }

    /** V4.4: cuánto se movió el precio en los últimos sec segundos (precio actual − precio de entonces); null si no hay datos. */
    @Synchronized
    fun move(t: Long, sec: Int): Double? { val now = buf.lastOrNull() ?: return null; if (t - now.first > 3_000L) return null; return priceAgo(t, sec)?.let { now.second - it } }

    private fun features(t: Long, p: Double, atr: Double, sarDir: Int, zzDir: Int): DoubleArray? {
        val a = if (atr > 1e-9) atr else return null
        val p5 = priceAgo(t, 5) ?: return null
        val p10 = priceAgo(t, 10) ?: return null
        val p30 = priceAgo(t, 30) ?: return null
        val win = buf.filter { t - it.first <= 60_000L }.map { it.second }
        if (win.size < 20) return null
        val mean = win.average()
        val sd = sqrt(win.map { (it - mean) * (it - mean) }.average()).coerceAtLeast(a * 0.05)
        fun c(v: Double) = v.coerceIn(-3.0, 3.0)
        return doubleArrayOf(c((p - p5) / a), c((p - p10) / a), c((p - p30) / a), c((p - mean) / sd),
            c((win.maxOrNull()!! - win.minOrNull()!!) / a / 3.0 - 1.0), sarDir.toDouble(), zzDir.toDouble())
    }

    private fun dot(k: Int, x: DoubleArray): Double { var z = w[k][0]; for (i in x.indices) z += w[k][i + 1] * x[i]; return z }

    /** Un precio por segundo como máximo. */
    @Synchronized
    fun feed(t: Long, price: Double, atr: Double, assetKey: String, sarDir: Int = 0, zzDir: Int = 0) {
        if (price <= 0 || price.isNaN()) return
        if (assetKey != asset) { asset = assetKey; buf.clear(); pend.forEach { it.clear() }; lastCountT.fill(0L) }
        if (t - lastT < 1_000L) { updateTraces(t, price); return }
        lastT = t
        buf.addLast(Pair(t, price))
        while (buf.isNotEmpty() && t - buf.first().first > 130_000L) buf.removeFirst()

        // 1. Resolver proyecciones vencidas y aprender.
        for (k in H.indices) {
            val q = pend[k]
            while (q.isNotEmpty() && q.first().t + H[k] * 1000L <= t) {
                val pd = q.removeFirst()
                val mv = price - pd.p0
                if (abs(mv) < 1e-12) continue
                val y = if (mv > 0) 1.0 else 0.0
                val err = y - pd.pUp
                w[k][0] += LR * err
                for (i in pd.x.indices) w[k][i + 1] += LR * (err * pd.x[i] - L2 * w[k][i + 1])
                if (pd.count) {
                    val hit = (pd.pUp >= 0.5) == (mv > 0)
                    accC[k] = accC[k] * DECAY + (if (hit) 1.0 else 0.0); accN[k] = accN[k] * DECAY + 1.0
                }
                if (pd.atr > 1e-9) mag[k] = 0.99 * mag[k] + 0.01 * min(5.0, abs(mv) / pd.atr)
            }
        }
        // 2. Proyectar.
        val x = features(t, price, atr, sarDir, zzDir)
        if (x != null) {
            last = H.indices.map { k ->
                val pUp = sig(dot(k, x))
                val cnt = t - lastCountT[k] >= H[k] * 1000L
                if (cnt) lastCountT[k] = t
                pend[k].addLast(Pending(t, price, x, pUp, atr, cnt))
                while (pend[k].size > 200) pend[k].removeFirst()
                Proj(H[k], pUp, (pUp - 0.5) * 2.0 * mag[k] * atr, if (accN[k] > 0) accC[k] / accN[k] else 0.5, accN[k])
            }
        }
        updateTraces(t, price)
    }

    /** V7.9: filtro de lecturas sueltas del OCR: el máximo/mínimo usa la MEDIANA de las 3 últimas lecturas, así un
     *  número mal leído (p. ej. el −5,04 ATR que nunca existió en el gráfico) no queda como extremo de la operación. */
    private val ult3 = ArrayDeque<Double>()
    private fun updateTraces(t: Long, price0: Double) {
        ult3.addLast(price0); while (ult3.size > 3) ult3.removeFirst()
        val med = if (ult3.size < 3) price0 else ult3.sorted()[1]
        val it = open.iterator()
        while (it.hasNext()) {
            val tr = it.next()
            val a = if (tr.atr > 1e-9) tr.atr else 1.0
            // solo se corrige una lectura que se aparta más de 1,5 ATR de la mediana (un pico real dura varias lecturas)
            val price = if (abs(price0 - med) > 1.5 * a) med else price0
            val mv = (price - tr.entry) * tr.dir / a
            if (t <= tr.t0 + tr.horizonMs) { tr.mfe = max(tr.mfe, mv); tr.mae = min(tr.mae, mv) }
            if (tr.atExp.isNaN() && t >= tr.t0 + tr.horizonMs) tr.atExp = mv
            if (!tr.atExp.isNaN() && t >= tr.t0 + tr.horizonMs + 30_000L) {
                tr.post = mv - tr.atExp; tr.done = true
                it.remove(); finished.addLast(tr); while (finished.size > 300) finished.removeFirst()
                onTraceDone?.invoke(tr)
            }
            if (t - tr.t0 > tr.horizonMs + 120_000L) it.remove()   // sin precio: se descarta
        }
    }

    @Synchronized
    fun startTrade(id: Long, t0: Long, dir: Int, entry: Double, horizonMs: Long, atr: Double, strategy: String, tapped: Boolean) {
        if (dir == 0 || entry <= 0) return
        val tr = Trace(id, t0, dir, entry, horizonMs, atr, strategy, tapped)
        projFor(horizonMs)?.let { p -> tr.projAgreed = if (abs(p.pUp - 0.5) < 0.03) 0 else if (p.dir == dir) 1 else -1 }
        open.add(tr)
    }

    /** V7.9: alinea la operación con OLYMP: su precio de entrada (leído en pantalla) y su vencimiento real (su cuenta
     *  regresiva). Los extremos se reinician desde la entrada correcta. */
    @Synchronized
    fun alinearOlymp(id: Long, entrada: Double?, vencimientoT: Long?) {
        val tr = open.firstOrNull { it.id == id && it.atExp.isNaN() } ?: return
        if (entrada != null && entrada > 0 && entrada.isFinite()) { tr.entry = entrada; tr.mfe = 0.0; tr.mae = 0.0 }
        if (vencimientoT != null && vencimientoT > tr.t0) tr.horizonMs = vencimientoT - tr.t0
    }

    /** V5.0.1: corrige el vencimiento de una operación en seguimiento. */
    @Synchronized
    fun setHorizon(id: Long, ms: Long) { open.firstOrNull { it.id == id && it.atExp.isNaN() }?.horizonMs = ms }

    @Synchronized
    fun setOlymp(id: Long, win: Boolean) {
        (open.firstOrNull { it.id == id } ?: finished.lastOrNull { it.id == id })?.olympWin = if (win) 1 else 0
    }

    /** Proyección del horizonte más cercano al vencimiento. */
    fun projFor(horizonMs: Long): Proj? = last.minByOrNull { abs(it.h * 1000L - horizonMs) }

    @Synchronized
    fun openTrace(): Trace? = open.lastOrNull { it.tapped && it.atExp.isNaN() }

    /** Operación en curso: cuánto va y extremos (en ATR), para el banner. */
    @Synchronized
    fun openText(t: Long, price: Double): String {
        val tr = open.lastOrNull { it.tapped } ?: return ""
        val a = if (tr.atr > 1e-9) tr.atr else 1.0
        val mv = (price - tr.entry) * tr.dir / a
        return if (tr.atExp.isNaN()) String.format(Locale.US, "EN OPERACIÓN %s va %+.2f ATR · máx %+.2f / mín %+.2f · %ds",
            arrow(tr.dir), mv, tr.mfe, tr.mae, ((tr.t0 + tr.horizonMs - t) / 1000).coerceAtLeast(0))
        else String.format(Locale.US, "VENCIÓ %s %s (%+.2f) · siguiendo 30 s: ahora %+.2f · %ds",
            arrow(tr.dir), tr.margin, tr.atExp, mv - tr.atExp, ((tr.t0 + tr.horizonMs + 30_000L - t) / 1000).coerceAtLeast(0))
    }

    /** Diagnóstico de las últimas n operaciones reales seguidas. */
    @Synchronized
    fun diagnosis(n: Int = 40): String {
        val r = finished.filter { it.tapped }.takeLast(n)
        if (r.size < 5) return ""
        val lost = r.filter { !it.priceWin }
        val cent = r.count { it.margin == "por centavos" }
        val lostCentFollow = lost.count { it.margin == "por centavos" && it.post > 0.2 }
        val rev = r.count { it.after == "se devolvió" }
        val agreeW = r.filter { it.projAgreed == 1 }; val disW = r.filter { it.projAgreed == -1 }
        val sb = StringBuilder(String.format(Locale.US, "%d ops: %.0f%% por centavos · tras vencer: %.0f%% se devolvió",
            r.size, cent * 100.0 / r.size, rev * 100.0 / r.size))
        if (agreeW.size >= 5 && disW.size >= 5) sb.append(String.format(Locale.US, " · con el tester a favor %.0f%% vs en contra %.0f%%",
            agreeW.count { it.priceWin } * 100.0 / agreeW.size, disW.count { it.priceWin } * 100.0 / disW.size))
        if (lost.size >= 5 && lostCentFollow * 2 >= lost.size) sb.append(" · ⚠ muchas pérdidas por centavos que después siguieron a favor: vencimiento algo corto")
        return sb.toString()
    }

    @Synchronized
    fun acc(h: Int): Pair<Double, Double> { val k = H.indexOf(h); return if (k < 0 || accN[k] <= 0) Pair(0.5, 0.0) else Pair(accC[k] / accN[k], accN[k]) }

    @Synchronized
    fun save(): String = H.indices.joinToString("|") { k ->
        (w[k].joinToString(",") { String.format(Locale.US, "%.5f", it) }) + ";" + String.format(Locale.US, "%.3f;%.3f;%.4f", accC[k], accN[k], mag[k])
    }

    @Synchronized
    fun load(s: String): Boolean {
        val parts = s.split("|"); if (parts.size != H.size) return false
        return try {
            for (k in H.indices) {
                val q = parts[k].split(";"); val ws = q[0].split(",").map { it.toDouble() }
                if (ws.size != NF + 1) return false
                for (i in ws.indices) w[k][i] = ws[i]
                accC[k] = q[1].toDouble(); accN[k] = q[2].toDouble(); mag[k] = q[3].toDouble()
            }
            true
        } catch (e: Exception) { false }
    }

    fun csvLine(tr: Trace): String = String.format(Locale.US, "%d,%s,%d,%s,%d,%.5f,%d,%.3f,%.3f,%.3f,%s,%.3f,%s,%d,%s",
        tr.t0, java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(java.util.Date(tr.t0)),
        tr.dir, tr.strategy, if (tr.tapped) 1 else 0, tr.entry, tr.horizonMs / 1000, tr.mfe, tr.mae, tr.atExp, tr.margin, tr.post, tr.after,
        tr.projAgreed, if (tr.olympWin < 0) "" else tr.olympWin.toString())
}
