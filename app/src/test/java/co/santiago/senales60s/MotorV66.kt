package co.santiago.senales60s

import org.json.JSONObject
import java.util.Locale
import kotlin.math.*

/**
 * V6.0 · CEREBRO DE RÉGIMEN
 *
 * Lo que mostraron 10.164 registros reales (1–15 nov):
 *  - la probabilidad del motor de votos no estaba calibrada (con > 70 % predicho acertó 49,9 %);
 *  - "reversa" fue la más operada y quedó en 48,5 %; lo que se sostiene son las señales de continuación;
 *  - el mercado cambia de régimen (lo que gana en uno pierde en otro) y el aprendizaje anterior cambiaba
 *    de opinión cada 2–3 operaciones.
 *
 * Cómo decide:
 *  1. Lee el régimen con velas de varios tamaños a la vez (la vela del gráfico — 5, 10, 15, 30 s o 1 min —
 *     más dos marcos mayores): tendencia ↑, tendencia ↓, rango, transición o caos.
 *  2. Busca 4 configuraciones en la vela del gráfico: continuación, ruptura de zona, rebote en zona y falsa
 *     ruptura. Cada una se mide también AL REVÉS (_inv): la memoria descubre si el mercado hace lo contrario.
 *  3. Aprende en sombra TODO lo que detecta, en varios vencimientos (10, 15, 20, 30, 60, 120, 300 s y el de Olymp),
 *     con olvido suave hacia una base: lo reciente pesa más pero no persigue rachas.
 *  4. Opera solo en el vencimiento que tienes puesto en Olymp y solo si la memoria muestra, con ≥ 80 % de
 *     confianza, un acierto por encima del equilibrio del pago. Además recomienda el vencimiento con mejor acierto.
 *  5. Riesgo propio: pausa tras 3 pérdidas reales seguidas y fuera del mercado en movimientos bruscos.
 *
 * Contexto de memoria: estrategia|régimen|volatilidad|vela|vencimiento (separado por vela: lo que sirve en
 * velas de 5 s no se mezcla con velas de 1 min).
 */
/** Copia congelada del motor V6.6 (solo para comparar V6.6 contra V7 en las pruebas). */
class MotorV66(memJson: String? = null, semillaJson: String? = null) {

    class Cfg {
        var decay = 0.99; var margen = 0.005; var confMin = 0.70; var nMin = 20
        var erTend = 0.16; var erRango = 0.07; var pausaPerdidas = 3; var pausaMin = 15; var separacionS = 20
        var payoutMin = 0.80
        /** V6.6: APRENDER OPERANDO (cuenta demo). Opera en cada vela con jugada válida eligiendo por muestreo de Thompson:
         *  lo que va ganando se elige más, lo que va perdiendo casi nunca, y lo nuevo se prueba. Aprende con el resultado REAL. */
        var explorar = false
        /** Peso del resultado real frente al aprendizaje en sombra (cada operación real cuenta por este número de vistas). */
        var pesoReal = 3
        /** No vuelve a probar una jugada con al menos [exploraN] vistas cuyo acierto quedó [exploraTol] bajo el equilibrio. */
        var exploraN = 20; var exploraTol = 0.0
        /** Máximo de segundos sin operar en modo aprender operando. */
        var maxSinOperarS = 180
        /** V6.2: muestras mínimas ya incluyen la semilla histórica; la confianza se ajusta en Ajustes. */
    }
    val cfg = Cfg()

    data class Decision(
        val tipo: String, val dir: Int, val razon: String, val regimen: String,
        val estrategia: String = "", val key: String = "", val p: Double = 0.0, val conf: Double = 0.0, val vencS: Int = 0, val t: Long = 0L
    )

    class V6Vela(val t: Long, val o: Double, var h: Double, var l: Double, var c: Double, var act: Int = 0)

    private class Serie(val seg: Int) {
        val v = ArrayList<V6Vela>(); var cur: V6Vela? = null
        fun up(t: Long, x: Double): V6Vela? {
            val b = t / (seg * 1000L) * seg * 1000L; var cerrada: V6Vela? = null; val c0 = cur
            if (c0 == null || c0.t != b) {
                if (c0 != null) { v.add(c0); cerrada = c0; if (v.size > 400) v.removeAt(0) }
                cur = V6Vela(b, c0?.c ?: x, x, x, x)
            }
            val c = cur!!; if (x != c.c) c.act++; c.h = max(c.h, x); c.l = min(c.l, x); c.c = x; return cerrada
        }
        fun atr(n: Int = 14): Double? {
            if (v.size < 3) return null; var s = 0.0; var k = 0
            for (i in max(1, v.size - n) until v.size) { s += maxOf(v[i].h - v[i].l, abs(v[i].h - v[i - 1].c), abs(v[i].l - v[i - 1].c)); k++ }
            return s / k
        }
    }

    private class Ema(var tau: Double) { var v: Double? = null; var t = 0L
        fun up(tt: Long, x: Double) { val cur = v; if (cur == null) { v = x; t = tt; return }
            val a = 1 - exp(-(tt - t) / 1000.0 / tau); v = cur + a * (x - cur); t = tt } }

    class Zona(var p: Double, var f: Int, var t: Long, val tipo: String)
    private class Sombra(val t: Long, val key: String, val dir: Int, val h: Int, var ent: Double? = null, var done: Boolean = false)

    // ---------------- memoria bayesiana ----------------
    class Ctx(var a: Double, var b: Double, var n: Int, var w: Int)
    val mem = HashMap<String, Ctx>()
    private val prior = mapOf("continuacion" to (11.0 to 9.0), "continuacion_inv" to (9.0 to 11.0), "falsa" to (10.5 to 9.5), "falsa_inv" to (9.5 to 10.5))
    private fun pr(key: String) = prior[key.substringBefore('|')] ?: (10.0 to 10.0)
    private fun ctx(key: String) = mem.getOrPut(key) { val p = pr(key); Ctx(p.first, p.second, 0, 0) }
    private fun aprender(key: String, gano: Boolean) {
        val m = ctx(key); val p = pr(key); val d = cfg.decay
        m.a = p.first + (m.a - p.first) * d + if (gano) 1 else 0
        m.b = p.second + (m.b - p.second) * d + if (gano) 0 else 1
        m.n++; if (gano) m.w++
    }
    class Eval(val p: Double, val conf: Double, val ev: Double, val nEff: Double, val be: Double)
    fun evaluar(key: String, payout: Double): Eval {
        val m = ctx(key); val be = 1 / (1 + payout); val p = m.a / (m.a + m.b)
        val s = sqrt(m.a * m.b / ((m.a + m.b).pow(2) * (m.a + m.b + 1)))
        val z = (p - (be + cfg.margen)) / s
        return Eval(p, 0.5 * (1 + erf6(z / sqrt(2.0))), p * payout - (1 - p), m.a + m.b - 20, be)
    }
    private fun erf6(x0: Double): Double { val s = sign(x0); val x = abs(x0); val t = 1 / (1 + 0.3275911 * x)
        val y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-x * x); return s * y }
    fun memJson(): String { val sb = StringBuilder("{"); synchronized(mem) { var first = true
        for ((k, c) in mem) { if (!first) sb.append(','); first = false
            sb.append('"').append(k).append("\":{\"a\":").append(String.format(Locale.US, "%.4f", c.a)).append(",\"b\":").append(String.format(Locale.US, "%.4f", c.b)).append(",\"n\":").append(c.n).append(",\"w\":").append(c.w).append('}') } }
        return sb.append('}').toString() }
    private fun cargar(js: String?, escala: Double) { if (js.isNullOrEmpty()) return; runCatching { val o = JSONObject(js); for (k in o.keys()) {
        if (k.split('|').size != 4) continue          // formato viejo (con volatilidad): se ignora
        val c = o.getJSONObject(k); val p = pr(k)
        mem[k] = Ctx(p.first + (c.getDouble("a") - p.first) * escala, p.second + (c.getDouble("b") - p.second) * escala, (c.optInt("n") * escala).toInt(), (c.optInt("w") * escala).toInt()) } } }
    /** V6.2: si un contexto aún no tiene memoria propia, arranca con lo aprendido en las 34 h grabadas (a la mitad de peso). */
    init { cargar(memJson, 1.0); if (mem.isEmpty()) cargar(semillaJson, 0.5); armarComun() }
    fun reiniciarConSemilla(semilla: String?) = synchronized(mem) { mem.clear(); cargar(semilla, 0.5); armarComun() }
    /** V6.5: arma la memoria común ("todos" los regímenes) sumando lo aprendido por régimen, si aún no existe. */
    private fun armarComun() {
        val acc = HashMap<String, DoubleArray>()
        for ((k, c) in mem) { val q = k.split('|'); if (q.size != 4 || q[1] == "todos") continue
            val kt = "${q[0]}|todos|${q[2]}|${q[3]}"; if (mem.containsKey(kt)) continue
            val p = pr(k); val v = acc.getOrPut(kt) { DoubleArray(4) }
            v[0] += c.a - p.first; v[1] += c.b - p.second; v[2] += c.n.toDouble(); v[3] += c.w.toDouble() }
        for ((kt, v) in acc) { val p = pr(kt); mem[kt] = Ctx(p.first + v[0], p.second + v[1], v[2].toInt(), v[3].toInt()) }
    }
    fun reiniciarMemoria() = synchronized(mem) { mem.clear() }

    // ---------------- estado de lectura ----------------
    private var vela = 15                          // vela del gráfico (s)
    private var micro = Serie(15); private var medio = Serie(60); private var macro = Serie(300)
    private val eF = Ema(60.0); private val eM = Ema(300.0); private val eS = Ema(900.0)
    private val ticks = ArrayDeque<Pair<Long, Double>>()
    var zonas: List<Zona> = emptyList(); private set
    private val sombras = ArrayList<Sombra>()
    @Volatile var ultima: Decision? = null; private set
    @Volatile var regimen = "calentando"; private set
    @Volatile var er = 0.0; private set
    @Volatile var vol = "medio"; private set
    @Volatile var mtf = intArrayOf(0, 0, 0); private set
    @Volatile var atrMedio = 0.0; private set
    private var racha = 0; private var pausaHasta = 0L; private var ultimaEntrada = 0L; private var inicioT = 0L
    var pnlSesion = 0.0; var opsW = 0; var opsN = 0

    /** Historial por vela cerrada para la capa visual: hora, régimen y medias rápida/media. */
    class Punto(val t: Long, val reg: String, val eF: Double, val eM: Double)
    val hist = ArrayDeque<Punto>()
    fun histEn(t: Long): Punto? { var best: Punto? = null; var bd = Long.MAX_VALUE
        synchronized(hist) { for (p in hist) { val d = abs(p.t - t); if (d < bd) { bd = d; best = p } } }
        return if (bd <= max(10_000L, vela * 1500L)) best else null }
    fun emaRapida() = eF.v
    fun emaMedia() = eM.v

    companion object {
        /** Vencimientos que se aprenden en sombra además del de Olymp. */
        val HS = intArrayOf(10, 15, 20, 30, 60, 120, 300)
        val NOMBRE = mapOf("continuacion" to "Continuación en tendencia", "ruptura" to "Ruptura de zona", "rebote" to "Rebote en zona", "falsa" to "Falsa ruptura", "impulso" to "Impulso (máximo/mínimo de 20 velas)", "ritmo" to "Ritmo (sigue la última vela)")
        /** Vencimiento de Olymp → el más cercano de la lista (27 s cuenta como 30 s): la memoria no se parte en pedazos. */
        fun bucketH(s: Int): Int = HS.minByOrNull { abs(it - s) } ?: s
        val REG = mapOf("tend_alcista" to "Tendencia ▲", "tend_bajista" to "Tendencia ▼", "rango" to "Rango", "transicion" to "Transición", "caos" to "Caos", "calentando" to "Calentando")
        fun nombre(s: String) = (NOMBRE[s.removeSuffix("_inv")] ?: s) + if (s.endsWith("_inv")) " (al revés)" else ""
    }

    /** Cambia la vela de lectura (la del gráfico de Olymp). Los marcos mayores se escalan con ella. */
    /** V6.5: la vela solo cambia si el valor nuevo se mantiene 20 s seguidos. Antes, una lectura suelta distinta
     *  (por ejemplo con el celular lento) borraba todas las velas y V6 se quedaba "calentando" sin fin. */
    private var velaCand = 0; private var velaCandT = 0L
    var reinicios = 0; private set
    fun setVela(seg: Int, t: Long = 0L) {
        val s = when { seg <= 5 -> 5; seg <= 10 -> 10; seg <= 15 -> 15; seg <= 30 -> 30; else -> 60 }
        if (s == vela) { velaCand = 0; return }
        if (vela != 0 && t > 0L) {
            if (s != velaCand) { velaCand = s; velaCandT = t; return }
            if (t - velaCandT < 20_000L) return
        }
        velaCand = 0
        if (vela != 0) reinicios++
        vela = s
        micro = Serie(s); medio = Serie(max(30, s * 4)); macro = Serie(max(120, s * 16))
        eF.tau = max(20.0, s * 4.0); eM.tau = max(100.0, s * 20.0); eS.tau = min(900.0, max(300.0, s * 60.0))
        eF.v = null; eM.v = null; eS.v = null
        zonas = emptyList()
        // V6.6: rearma las velas nuevas con los precios ya leídos (hasta 16 min): cambiar de vela ya no obliga a calentar.
        for ((tt, xx) in ticks) { eF.up(tt, xx); eM.up(tt, xx); eS.up(tt, xx); micro.up(tt, xx); if (medio.up(tt, xx) != null) actualizarZonas(); macro.up(tt, xx) }
    }
    init { vela = 0; setVela(15) }

    fun reset() { ticks.clear(); sombras.clear(); zonas = emptyList(); synchronized(hist) { hist.clear() }; val s = vela; vela = 0; setVela(s); regimen = "calentando"; reinicios = 0; inicioT = 0L }

    private fun erVentana(): Int = (vela * 20).coerceIn(100, 300)
    private fun erDe(seg: Int): Double {
        if (ticks.size < 3) return 0.0
        val last = ticks.last(); val t0 = last.first - seg * 1000L
        var i = ticks.size - 1; while (i > 0 && ticks[i - 1].first >= t0) i--
        if (last.first - ticks[i].first < seg * 800L) return 0.0
        var path = 0.0; for (j in i + 1 until ticks.size) path += abs(ticks[j].second - ticks[j - 1].second)
        return if (path > 0) abs(last.second - ticks[i].second) / path else 0.0
    }
    private fun rangoUltimos(seg: Int): Double {
        val t0 = ticks.last().first - seg * 1000L; var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        for (k in ticks.indices.reversed()) { val p = ticks[k]; if (p.first < t0) break; lo = min(lo, p.second); hi = max(hi, p.second) }
        return hi - lo
    }
    private fun actualizarZonas() {
        val v = medio.v; val atr = medio.atr() ?: return; if (v.size < 6) return
        val z = ArrayList<Zona>(); val tmin = v.last().t - max(30, medio.seg * 90) * 1000L * 1L
        for (i in 2 until v.size - 2) {
            if (v[i].t < tmin) continue
            val esR = v[i].h >= v[i - 1].h && v[i].h >= v[i - 2].h && v[i].h >= v[i + 1].h && v[i].h >= v[i + 2].h
            val esS = v[i].l <= v[i - 1].l && v[i].l <= v[i - 2].l && v[i].l <= v[i + 1].l && v[i].l <= v[i + 2].l
            for ((ok, p, tipo) in listOf(Triple(esR, v[i].h, "R"), Triple(esS, v[i].l, "S"))) {
                if (!ok) continue
                val f = z.find { abs(it.p - p) < 0.4 * atr }
                if (f != null) { f.p = (f.p * f.f + p) / (f.f + 1); f.f++; f.t = max(f.t, v[i].t) } else z.add(Zona(p, 1, v[i].t, tipo))
            }
        }
        zonas = z.sortedWith(compareByDescending<Zona> { it.f }.thenByDescending { it.t }).take(8)
    }
    fun zonaCercana(x: Double): Pair<Zona, Double>? { val atr = medio.atr() ?: return null; val z = zonas.minByOrNull { abs(x - it.p) } ?: return null; return z to (x - z.p) / atr }

    private fun resolver(t: Long, x: Double, latMs: Long) {
        for (s in sombras) {
            if (s.done) continue
            if (s.ent == null && t >= s.t + latMs) s.ent = x
            val e = s.ent
            if (e != null && t >= s.t + latMs + s.h * 1000L) { s.done = true; if (x != e) synchronized(mem) { aprender(s.key, sign(x - e).toInt() == s.dir) } }
        }
        sombras.removeAll { it.done }
        if (sombras.size > 8000) sombras.subList(0, sombras.size - 8000).clear()
    }

    /** Resultado REAL de una operación de V6 (solo para el riesgo: la memoria ya aprende con el precio). */
    fun resultadoReal(t: Long, gano: Boolean, empate: Boolean, montoUnidades: Double, payout: Double) {
        if (empate) return
        opsN++; if (gano) { opsW++; racha = 0; pnlSesion += montoUnidades * payout }
        else { pnlSesion -= montoUnidades; racha++; if (racha >= cfg.pausaPerdidas) { pausaHasta = t + cfg.pausaMin * 60_000L; racha = 0 } }
    }
    fun entradaConfirmada(t: Long) { ultimaEntrada = t }

    private val rnd = java.util.Random()
    private fun gamma(k: Double): Double {
        if (k < 1.0) return gamma(k + 1.0) * rnd.nextDouble().pow(1.0 / k)
        val d = k - 1.0 / 3.0; val c = 1.0 / sqrt(9.0 * d)
        while (true) { var x: Double; var v: Double
            do { x = rnd.nextGaussian(); v = 1.0 + c * x } while (v <= 0.0)
            v = v * v * v; val u = rnd.nextDouble()
            if (u < 1.0 - 0.0331 * x * x * x * x || ln(u) < 0.5 * x * x + d * (1.0 - v + ln(v))) return d * v }
    }
    private fun muestraBeta(c: Ctx): Double { val x = gamma(max(0.5, c.a)); val y = gamma(max(0.5, c.b)); return x / (x + y) }

    /** V6.6: el resultado REAL de Olymp entra a la memoria de esa jugada (y a la común) con peso [Cfg.pesoReal]. */
    fun aprenderReal(key: String, gano: Boolean) {
        if (key.split('|').size != 4) return
        val q = key.split('|'); val kt = "${q[0]}|todos|${q[2]}|${q[3]}"
        synchronized(mem) { repeat(cfg.pesoReal) { aprender(key, gano); if (kt != key) aprender(kt, gano) } }
    }
    fun pausaRestanteS(now: Long) = ((pausaHasta - now) / 1000).coerceAtLeast(0)

    /**
     * Cada precio leído. [velaSeg] = vela del gráfico, [vencS] = vencimiento puesto en Olymp, [payout] en fracción (0,85).
     * Devuelve una decisión cuando cierra la vela del gráfico (si no, null).
     */
    fun tick(t: Long, x: Double, velaSeg: Int, vencS: Int, payout: Double, latMs: Long = 1_500L): Decision? {
        if (velaSeg > 0) setVela(velaSeg, t)
        if (inicioT == 0L) inicioT = t
        if (ticks.isNotEmpty() && t <= ticks.last().first) return null
        ticks.addLast(t to x); while (ticks.isNotEmpty() && ticks.first().first < t - 1_000_000L) ticks.removeFirst()
        eF.up(t, x); eM.up(t, x); eS.up(t, x)
        val c = micro.up(t, x); val cm = medio.up(t, x); macro.up(t, x)
        if (cm != null) actualizarZonas()
        resolver(t, x, latMs)
        if (c == null) return null
        val d = evaluarVela(t, x, c, vencS, payout)
        ultima = d
        return d
    }

    private class Cand(val s: String, val dir: Int, val razon: String)

    private fun evaluarVela(t: Long, x: Double, c15: V6Vela, vencS: Int, payout: Double): Decision {
        // V6.6: si aún no hay 3 velas medias, el ATR sale de las velas del gráfico (escalado al tamaño de la vela media).
        val atr = medio.atr() ?: micro.atr()?.let { it * sqrt(medio.seg / vela.toDouble()) }; atrMedio = atr ?: 0.0
        val erN = erDe(erVentana()); val erC = erDe((erVentana() * 0.4).roundToInt())
        er = erN
        val a = eF.v ?: x; val b = eM.v ?: x; val cS = eS.v ?: x
        val dir = if (x > a && a > b) 1 else if (x < a && a < b) -1 else 0
        mtf = intArrayOf(sign(x - a).toInt(), sign(a - b).toInt(), sign(b - cS).toInt())
        var reg = "transicion"
        if (atr == null || micro.v.size < 3) reg = "calentando"
        else if (rangoUltimos(max(30, medio.seg)) > 3 * atr) reg = "caos"
        else if (erN >= cfg.erTend && dir != 0 && mtf[2] == dir) reg = if (dir > 0) "tend_alcista" else "tend_bajista"
        else if (erN <= cfg.erRango) reg = "rango"
        regimen = reg
        synchronized(hist) { hist.addLast(Punto(t, reg, a, b)); while (hist.size > 400) hist.removeFirst() }
        vol = "medio"
        if (atr != null && medio.v.size > 20) { val med = medio.v.takeLast(60).map { it.h - it.l }.average()
            vol = if (atr < 0.8 * med) "bajo" else if (atr > 1.25 * med) "alto" else "medio" }

        // ---- configuraciones en la vela del gráfico ----
        val cands = ArrayList<Cand>(); val v = micro.v
        if (v.size >= 4 && atr != null && reg != "calentando") {
            val prev = v[v.size - 2]; val trend = reg.startsWith("tend")
            if (trend) {
                val pull = sign(prev.c - prev.o).toInt() == -dir; val vuelve = sign(c15.c - c15.o).toInt() == dir
                if (pull && vuelve && abs(x - a) < atr) cands.add(Cand("continuacion", dir, "tendencia con retroceso terminado y vela de ${vela}s a favor"))
            }
            val zc = zonas.minByOrNull { abs(x - it.p) }
            if (zc != null && zc.f >= 2) {
                val dz = (x - zc.p) / atr
                val cruce = (prev.c - zc.p) * (c15.c - zc.p) < 0; val dirR = sign(c15.c - zc.p).toInt()
                val actMed = v.takeLast(20).sumOf { it.act } / min(20, v.size).toDouble()
                if (cruce && c15.act >= actMed && (dir == dirR || erC > 0.3) && reg != "rango") cands.add(Cand("ruptura", dirR, "rompe zona ${zc.tipo}${zc.f} con actividad ${c15.act}"))
                if (reg == "rango" && abs(dz) < 0.25) {
                    val arriba = zc.p >= x
                    val mecha = if (arriba) c15.h - max(c15.o, c15.c) else min(c15.o, c15.c) - c15.l
                    if (mecha > 0.5 * abs(c15.c - c15.o) && mecha > 0.1 * atr) cands.add(Cand("rebote", if (arriba) -1 else 1, "rango: rechazo en ${if (arriba) "resistencia" else "soporte"} ${zc.tipo}${zc.f}"))
                }
                val pp = v[v.size - 3]
                if ((pp.c - zc.p) * (prev.c - zc.p) < 0 && (prev.c - zc.p) * (c15.c - zc.p) < 0 && abs(prev.c - zc.p) < 0.6 * atr && !trend)
                    cands.add(Cand("falsa", sign(c15.c - zc.p).toInt(), "falsa ruptura de zona ${zc.tipo}${zc.f}"))
            }
            // V6.5 · RITMO: seguir la vela que acaba de cerrar si tiene cuerpo (≥ 25 % del ATR). Aparece casi en cada vela;
            // la memoria decide en qué régimen y vencimiento sirve (o si sirve al revés) y solo opera con evidencia.
            if (c15.c != c15.o && (cfg.explorar || abs(c15.c - c15.o) >= 0.25 * atr * vela / medio.seg.toDouble()) && reg != "caos")
                cands.add(Cand("ritmo", sign(c15.c - c15.o).toInt(), "vela de ${vela}s con cuerpo a favor"))
            // V6.2 · IMPULSO: cierre por encima del máximo (o debajo del mínimo) de las 20 velas anteriores. Fue la señal más
            // estable en la grabación (seguirla a 60 s: 52 % → 55,6 % en validación) y aparece seguido en cualquier régimen.
            if (v.size >= 21) {
                val ant = v.subList(v.size - 21, v.size - 1)
                val hh = ant.maxOf { it.c }; val ll = ant.minOf { it.c }
                if (c15.c > hh) cands.add(Cand("impulso", 1, "cierra sobre el máximo de 20 velas de ${vela}s"))
                else if (c15.c < ll) cands.add(Cand("impulso", -1, "cierra bajo el mínimo de 20 velas de ${vela}s"))
            }
        }

        // ---- registro en sombra (todos los vencimientos) y evaluación en el de Olymp ----
        val hOlymp = bucketH(vencS)
        val hsAll = HS.toList().filter { it >= vela || it == hOlymp }
        class Ev(val c: Cand, val s: String, val dir: Int, val h: Int, val key: String, val e: Eval)
        val evs = ArrayList<Ev>()
        for (c0 in cands) for (inv in listOf(false, true)) {
            val s = if (inv) c0.s + "_inv" else c0.s; val d = if (inv) -c0.dir else c0.dir
            for (h in hsAll) {
                val key = "$s|$reg|$vela|$h"
                // V6.5: también aprende la misma jugada sin distinguir régimen ("todos"). Si el régimen actual aún no tiene
                // muestras suficientes, decide con esa memoria común, salvo que el régimen ya muestre que ahí pierde.
                val keyT = "$s|todos|$vela|$h"
                sombras.add(Sombra(t, key, d, h)); sombras.add(Sombra(t, keyT, d, h))
                if (h == hOlymp) synchronized(mem) {
                    val eR = evaluar(key, payout)
                    if (eR.nEff >= cfg.nMin) evs.add(Ev(c0, s, d, h, key, eR))
                    else {
                        val eT = evaluar(keyT, payout)
                        val contra = ctx(key).n >= 8 && eR.p < eR.be
                        evs.add(if (!contra && eT.nEff >= cfg.nMin) Ev(c0, s, d, h, keyT, eT) else Ev(c0, s, d, h, key, eR))
                    }
                }
            }
        }

        fun esperar(r: String) = Decision("ESPERAR", 0, r, reg, t = t, vencS = vencS)
        return when {
            reg == "calentando" -> esperar("Leyendo las primeras velas de ${vela}s: ${min(micro.v.size, 3)}/3")
            reg == "caos" -> esperar("Movimiento brusco (> 3 ATR): fuera del mercado")
            payout < cfg.payoutMin -> esperar("Pago ${(payout * 100).roundToInt()} % bajo el mínimo")
            t < pausaHasta -> esperar("Enfriamiento tras ${cfg.pausaPerdidas} pérdidas seguidas: ${pausaRestanteS(t)} s")
            vencS !in 5..600 -> esperar("No leo el vencimiento de Olymp")
            evs.isEmpty() -> esperar("Sin configuración válida en esta vela")
            else -> {
                // V6.3: las estrategias "al revés" siguen aprendiendo, pero solo operan con evidencia fuerte
                // (en la primera sesión real fueron 2 de 8: entraban en rango con poca memoria propia).
                val ok = evs.filter { it.e.nEff >= cfg.nMin && it.e.conf >= cfg.confMin && it.e.ev > 0 &&
                    (!it.s.endsWith("_inv") || (ctx(it.key).n >= 100 && it.e.conf >= max(cfg.confMin, 0.85))) }.sortedByDescending { it.e.ev }
                if (ok.isEmpty() && cfg.explorar) {
                    // V6.6 · Thompson: una muestra de la probabilidad aprendida de cada jugada; gana la muestra más alta.
                    // Si lleva más de [maxSinOperarS] sin operar, toma la jugada con mejor acierto aprendido (no la muestra).
                    val forzar = inicioT > 0L && t - max(ultimaEntrada, inicioT) > cfg.maxSinOperarS * 1000L
                    val pick = synchronized(mem) { if (forzar) evs.maxByOrNull { it.e.p }!!.let { it to it.e.p } else evs.map { it to muestraBeta(ctx(it.key)) }.maxByOrNull { it.second }!! }
                    val e = pick.first
                    if (t - ultimaEntrada < cfg.separacionS * 1000L) esperar("Separación mínima entre operaciones")
                    else if (!forzar && ctx(e.key).n >= cfg.exploraN && e.e.p < e.e.be - cfg.exploraTol) esperar(String.format(Locale.US, "%s viene perdiendo (%.1f %% en %d): no la repito", nombre(e.s), e.e.p * 100, ctx(e.key).n))
                    else Decision(if (e.dir > 0) "SUBE" else "BAJA", e.dir,
                        String.format(Locale.US, "🎓 Aprendiendo: %s · %s · lleva %.1f %% en %d (equilibrio %.1f %%)", nombre(e.s), e.c.razon, e.e.p * 100, ctx(e.key).n, e.e.be * 100),
                        reg, e.s, e.key, e.e.p, e.e.conf, e.h, t)
                } else if (ok.isEmpty()) {
                    val m = evs.maxByOrNull { it.e.conf }!!
                    esperar(String.format(Locale.US, "%s: aprendiendo (%.1f %% con %d vistas, confianza %.0f %%)", nombre(m.s), m.e.p * 100, ctx(m.key).n, m.e.conf * 100))
                } else if (t - ultimaEntrada < cfg.separacionS * 1000L) esperar("Separación mínima entre operaciones")
                else {
                    val bst = ok.first()
                    Decision(if (bst.dir > 0) "SUBE" else "BAJA", bst.dir,
                        String.format(Locale.US, "%s · %s · acierto aprendido %.1f %% vs equilibrio %.1f %%", nombre(bst.s), bst.c.razon, bst.e.p * 100, bst.e.be * 100),
                        reg, bst.s, bst.key, bst.e.p, bst.e.conf, bst.h, t)
                }
            }
        }
    }

    /** Mejor vencimiento para el régimen y la vela actuales (por lo aprendido). */
    fun mejorVencimiento(payout: Double): Triple<Int, Double, Int>? = synchronized(mem) {
        val pref = "|$regimen|"; var best: Triple<Int, Double, Int>? = null; var bestEv = 0.0
        for ((k, c) in mem) {
            if (!k.contains(pref) || !k.contains("|$vela|")) continue
            if (c.n < cfg.nMin) continue
            val e = evaluar(k, payout); if (e.conf < 0.6) continue
            if (e.ev > bestEv) { bestEv = e.ev; best = Triple(k.substringAfterLast('|').toInt(), e.p, c.n) }
        }
        best
    }

    fun activos(payout: Double): Int = synchronized(mem) { mem.keys.count { val e = evaluar(it, payout); e.nEff >= cfg.nMin && e.conf >= cfg.confMin && e.ev > 0 } }

    fun velaActual() = vela
    fun marcoMedio() = medio.seg
}
