package co.santiago.senales60s

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.*

/**
 * V7 · MEMORIA ESTRUCTURADA POR ACTIVO.
 *
 * Celda = victorias y derrotas (con olvido suave) de una jugada en un contexto:
 *     activo | estrategia | régimen | vela | vencimiento
 * El activo "*" es la memoria GENERAL (todos los activos juntos) y el régimen "todos" es la memoria sin régimen.
 *
 * Tres fuentes separadas, que nunca se mezclan en el almacenamiento:
 *  - SOMBRA: observación del precio (lo que habría pasado). Es la mayor parte del aprendizaje.
 *  - SIM:    operaciones simuladas del modelo campeón (entrada con latencia simulada). Sirven para calibrar y comparar.
 *  - REAL:   operaciones abiertas en Olymp y verificadas con el saldo. Es la única "efectividad real".
 *
 * Evaluación jerárquica: la memoria propia del activo + la general, limitada a [Cfg.transferMax] observaciones
 * equivalentes, y solo si el activo no contradice a la general (si el activo ya muestra con evidencia que se comporta
 * distinto, la general no se transfiere).
 */
class MemoriaV7 {
    class Celda(var w: Double = 0.0, var l: Double = 0.0, var n: Double = 0.0, var t: Long = 0L) {
        val tot get() = w + l
    }
    enum class Fuente { SOMBRA, SIM, REAL }

    class Cfg { var decay = 0.995; var transferMax = 40.0; var pesoReal = 2.0; var margen = 0.005 }
    val cfg = Cfg()

    val sombra = HashMap<String, Celda>()
    val sim = HashMap<String, Celda>()
    val real = HashMap<String, Celda>()
    private fun mapa(f: Fuente) = when (f) { Fuente.SOMBRA -> sombra; Fuente.SIM -> sim; Fuente.REAL -> real }

    /** Base (prior) por estrategia: 10+10 = una moneda con poca certeza. */
    private val prior = mapOf("continuacion" to (11.0 to 9.0), "continuacion_inv" to (9.0 to 11.0), "falsa" to (10.5 to 9.5), "falsa_inv" to (9.5 to 10.5))
    fun pr(estr: String) = prior[estr] ?: (10.0 to 10.0)

    companion object {
        const val GENERAL = "*"
        const val TODOS = "todos"
        fun clave(activo: String, estr: String, reg: String, vela: Int, h: Int) = "${limpio(activo)}|$estr|$reg|$vela|$h"
        fun limpio(a: String) = a.trim().replace('|', '/').ifEmpty { GENERAL }
        fun partes(k: String) = k.split('|')
    }

    /** Suma una observación con peso [peso] (0..1+) en las cuatro vistas: activo y general, por régimen y "todos". */
    fun registrar(f: Fuente, activo: String, estr: String, reg: String, vela: Int, h: Int, gano: Boolean, peso: Double, t: Long) {
        val m = mapa(f)
        val acts = if (limpio(activo) == GENERAL) listOf(GENERAL) else listOf(limpio(activo), GENERAL)
        val regs = if (reg == TODOS) listOf(TODOS) else listOf(reg, TODOS)
        synchronized(this) {
            for (a in acts) for (r in regs) {
                val c = m.getOrPut(clave(a, estr, r, vela, h)) { Celda() }
                val d = cfg.decay.pow(peso)
                c.w = c.w * d + if (gano) peso else 0.0
                c.l = c.l * d + if (gano) 0.0 else peso
                c.n += peso; c.t = t
            }
        }
    }

    class Eval(val p: Double, val conf: Double, val ev: Double, val nEff: Double, val be: Double,
               val propia: Double, val transferida: Double, val real: Celda?, val sim: Celda?, val nivel: String)

    private fun conf(a: Double, b: Double, umbral: Double): Double {
        val p = a / (a + b); val s = sqrt(a * b / ((a + b).pow(2) * (a + b + 1)))
        return 0.5 * (1 + erf((p - umbral) / s / sqrt(2.0)))
    }

    /**
     * Probabilidad aprendida para (activo, estrategia, régimen, vela, H).
     * Si el régimen no tiene suficiente, usa "todos" (salvo que el régimen ya contradiga). [nMin] decide qué es suficiente.
     */
    fun evaluar(activo: String, estr: String, reg: String, vela: Int, h: Int, payout: Double, nMin: Double): Eval = synchronized(this) {
        val eR = evaluarNivel(activo, estr, reg, vela, h, payout)
        if (eR.nEff >= nMin || reg == TODOS) return eR
        val eT = evaluarNivel(activo, estr, TODOS, vela, h, payout)
        val contra = eR.nEff >= 8 && eR.p < eR.be
        if (!contra && eT.nEff >= nMin) eT else eR
    }

    private fun evaluarNivel(activo: String, estr: String, reg: String, vela: Int, h: Int, payout: Double): Eval {
        val be = 1 / (1 + payout)
        val (pa, pb) = pr(estr)
        val act = limpio(activo)
        val own = sombra[clave(act, estr, reg, vela, h)]
        val gen = if (act != GENERAL) sombra[clave(GENERAL, estr, reg, vela, h)] else null
        val re = real[clave(act, estr, reg, vela, h)]
        val si = sim[clave(act, estr, reg, vela, h)]
        var a = pa; var b = pb
        val ow = own?.w ?: 0.0; val ol = own?.l ?: 0.0
        a += ow; b += ol
        // Transferencia desde la memoria general (otros activos), con tope y solo si no hay contradicción.
        var tr = 0.0
        if (gen != null && gen.tot > 0) {
            val gw = gen.w - ow; val gl = gen.l - ol            // la general incluye al propio activo: se resta
            val gt = gw + gl
            if (gt > 1) {
                val pg = gw / gt; val nOwn = ow + ol
                val contradice = nOwn >= 30 && abs(ow / nOwn - pg) > 2.0 * sqrt(pg * (1 - pg) / nOwn + pg * (1 - pg) / gt)
                if (!contradice) { val k = min(1.0, cfg.transferMax / gt); a += gw * k; b += gl * k; tr = gt * k }
            }
        }
        if (re != null) { a += re.w * cfg.pesoReal; b += re.l * cfg.pesoReal }
        val p = a / (a + b)
        val nEff = a + b - pa - pb
        return Eval(p, conf(a, b, be + cfg.margen), p * payout - (1 - p), nEff, be, ow + ol, tr, re, si, if (reg == TODOS) "sin régimen" else "por régimen")
    }

    fun muestraBeta(activo: String, estr: String, reg: String, vela: Int, h: Int, rnd: java.util.Random): Double {
        val e = synchronized(this) { evaluarNivel(activo, estr, reg, vela, h, 0.9) }
        val n = e.nEff + 20; val a = max(0.5, e.p * n); val b = max(0.5, (1 - e.p) * n)
        val x = gamma(a, rnd); val y = gamma(b, rnd); return x / (x + y)
    }

    private fun gamma(k: Double, rnd: java.util.Random): Double {
        if (k < 1.0) return gamma(k + 1.0, rnd) * rnd.nextDouble().pow(1.0 / k)
        val d = k - 1.0 / 3.0; val c = 1.0 / sqrt(9.0 * d)
        while (true) { var x: Double; var v: Double
            do { x = rnd.nextGaussian(); v = 1.0 + c * x } while (v <= 0.0)
            v = v * v * v; val u = rnd.nextDouble()
            if (u < 1.0 - 0.0331 * x * x * x * x || ln(u) < 0.5 * x * x + d * (1.0 - v + ln(v))) return d * v }
    }

    /** Wilson (95 %) del acierto de una celda de resultados (SIM o REAL). */
    fun wilson(c: Celda?): Pair<Double, Double>? {
        if (c == null || c.tot < 1) return null
        val n = c.tot; val p = c.w / n; val z = 1.96
        val den = 1 + z * z / n; val cen = (p + z * z / (2 * n)) / den
        val half = z * sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / den
        return (cen - half) to (cen + half)
    }

    // ------------------------------------------------------------------ persistencia
    fun toJson(): JSONObject = synchronized(this) {
        val o = JSONObject(); o.put("version", 7)
        for (f in Fuente.values()) {
            val m = JSONObject()
            for ((k, c) in mapa(f)) m.put(k, JSONArray().put(r4(c.w)).put(r4(c.l)).put(r4(c.n)).put(c.t))
            o.put(f.name.lowercase(Locale.US), m)
        }
        o
    }
    private fun r4(x: Double) = (x * 10000).roundToLong() / 10000.0

    /** Carga el formato V7. Devuelve (celdas cargadas, celdas descartadas por datos inválidos). */
    fun fromJson(o: JSONObject): Pair<Int, Int> = synchronized(this) {
        var ok = 0; var malas = 0
        for (f in Fuente.values()) {
            val m = o.optJSONObject(f.name.lowercase(Locale.US)) ?: continue
            val it = m.keys()
            while (it.hasNext()) {
                val k = it.next(); val a = m.optJSONArray(k)
                if (a == null || partes(k).size != 5) { malas++; continue }
                val c = Celda(a.optDouble(0), a.optDouble(1), a.optDouble(2), a.optLong(3))
                if (valida(c)) { mapa(f)[k] = c; ok++ } else malas++
            }
        }
        ok to malas
    }

    private fun valida(c: Celda) = c.w.isFinite() && c.l.isFinite() && c.n.isFinite() && c.w >= 0 && c.l >= 0 && c.n >= 0 && c.w + c.l <= c.n + 1e-6 + 1e9

    class Migracion(val migradas: Int, val descartadas: Int, val observaciones: Double, val detalle: String)

    /**
     * MIGRACIÓN V6 → V7. La memoria V6 ("estrategia|régimen|vela|H" con a, b que incluyen la base) se aprendió
     * con todos los activos juntos, así que pasa a la memoria GENERAL ("*") como observación en sombra.
     * [escala] = 1 para la memoria propia, 0.5 para la semilla. Se valida cada celda (sin NaN, sin negativos).
     */
    fun migrarV6(js: String?, escala: Double): Migracion {
        if (js.isNullOrBlank()) return Migracion(0, 0, 0.0, "sin memoria V6")
        var ok = 0; var malas = 0; var obs = 0.0
        val o = try { JSONObject(js) } catch (e: Exception) { return Migracion(0, 0, 0.0, "memoria V6 ilegible: ${e.message}") }
        synchronized(this) {
            val it = o.keys()
            while (it.hasNext()) {
                val k = it.next(); val q = k.split('|')
                if (q.size != 4) { malas++; continue }
                val c = o.optJSONObject(k) ?: run { malas++; null } ?: continue
                val (pa, pb) = pr(q[0])
                val w = (c.optDouble("a", Double.NaN) - pa) * escala; val l = (c.optDouble("b", Double.NaN) - pb) * escala
                val n = c.optInt("n", 0) * escala
                val vela = q[2].toIntOrNull(); val h = q[3].toIntOrNull()
                if (!w.isFinite() || !l.isFinite() || vela == null || h == null) { malas++; continue }
                val cel = Celda(max(0.0, w), max(0.0, l), max(n, max(0.0, w) + max(0.0, l)), 0L)
                val key = clave(GENERAL, q[0], q[1], vela, h)
                val prev = sombra[key]
                if (prev == null || prev.tot < cel.tot) sombra[key] = cel
                ok++; obs += cel.tot
            }
        }
        return Migracion(ok, malas, obs, String.format(Locale.US, "%d celdas V6 migradas a la memoria general (%.0f observaciones), %d descartadas", ok, obs, malas))
    }

    /** Resumen por estrategia para la pantalla (REAL y SIM de un activo, todos los regímenes). */
    fun resumen(activo: String, f: Fuente): Map<String, Celda> = synchronized(this) {
        val out = HashMap<String, Celda>(); val pref = limpio(activo) + "|"
        for ((k, c) in mapa(f)) { if (!k.startsWith(pref)) continue; val q = partes(k); if (q[2] != TODOS) continue
            val s = out.getOrPut(q[1]) { Celda() }; s.w += c.w; s.l += c.l; s.n += c.n }
        out
    }
    fun resumenRegimen(activo: String, f: Fuente): Map<String, Celda> = synchronized(this) {
        val out = HashMap<String, Celda>(); val pref = limpio(activo) + "|"
        for ((k, c) in mapa(f)) { if (!k.startsWith(pref)) continue; val q = partes(k); if (q[2] == TODOS) continue
            val s = out.getOrPut(q[2]) { Celda() }; s.w += c.w; s.l += c.l; s.n += c.n }
        out
    }
    /** V7.13: experiencia REAL de una jugada en el mismo activo y régimen pero con OTRA vela o vencimiento.
     *  Pasa a medio peso con la misma vela (otro vencimiento) y a un cuarto con otra vela, para no empezar de cero
     *  cuando el piloto cambia de temporalidad. La celda exacta no se incluye (esa ya cuenta completa). */
    fun realTransferido(activo: String, estr: String, reg: String, vela: Int, h: Int): Pair<Double, Double> = synchronized(this) {
        val pref = "${limpio(activo)}|$estr|$reg|"; var w = 0.0; var l = 0.0
        for ((k, c) in real) { if (!k.startsWith(pref)) continue; val q = partes(k)
            val v = q.getOrNull(3)?.toIntOrNull() ?: continue; val hh = q.getOrNull(4)?.toIntOrNull() ?: continue
            if (v == vela && hh == h) continue
            val f = if (v == vela) 0.5 else 0.25; w += c.w * f; l += c.l * f }
        w to l
    }

    /** V7.11: resultados por (vela, vencimiento) de un activo, todas las estrategias: "vela/h" → celda (para el piloto). */
    fun resumenVelaH(activo: String, f: Fuente): Map<String, Celda> = synchronized(this) {
        val out = HashMap<String, Celda>(); val pref = limpio(activo) + "|"
        for ((k, c) in mapa(f)) { if (!k.startsWith(pref)) continue; val q = partes(k); if (q[2] != TODOS) continue
            val s = out.getOrPut("${q[3]}/${q[4]}") { Celda() }; s.w += c.w; s.l += c.l; s.n += c.n }
        out
    }
    fun activos(): Set<String> = synchronized(this) { sombra.keys.map { partes(it)[0] }.toSet() }
    fun tamano() = synchronized(this) { sombra.size + sim.size + real.size }
}

internal fun erf(x0: Double): Double { val s = sign(x0); val x = abs(x0); val t = 1 / (1 + 0.3275911 * x)
    val y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-x * x); return s * y }
