package co.santiago.senales60s

import org.json.JSONObject
import java.util.Locale
import kotlin.math.*

/**
 * V7.11 · PILOTO DE TEMPORALIDAD: decide la vela del gráfico y el vencimiento de Olymp según los resultados.
 *
 * Cada combinación (vela, vencimiento) es un "brazo". Con los resultados REALES verificados de cada brazo (con olvido
 * suave, y la memoria V7 como punto de partida) se hace muestreo de Thompson: el brazo con mejor ganancia esperada sale
 * elegido más seguido, pero los poco probados también se prueban (así se mide en distintas temporalidades).
 *
 * Reglas para no saltar de un lado a otro:
 *  - permanencia mínima: 20 min Y 15 operaciones en la combinación actual;
 *  - permanencia máxima: 60 min (luego se prueba otra para seguir midiendo);
 *  - urgencia: si el supervisor SAR está en pausa roja o la combinación actual va claramente por debajo del equilibrio
 *    (≥ 15 operaciones y media posterior < equilibrio − 3 puntos), se puede cambiar desde los 5 min y nunca a la misma.
 * No toca nada por sí mismo: devuelve la combinación a la que cambiar; los toques los hace AccionesOlymp.
 */
class PilotoTemporalidad {
    data class Conf(val vela: Int, val venc: Int) {
        fun clave() = "$vela/$venc"
        fun texto() = "velas de ${etq(vela)} · vence ${etq(venc)}"
        companion object { fun etq(s: Int) = if (s < 60) "${s}s" else if (s % 60 == 0) "${s / 60}m" else "${s}s" }
    }
    class Cfg {
        var permanenciaMinMs = 20 * 60_000L; var opsMin = 15
        var permanenciaMaxMs = 60 * 60_000L; var urgenciaMinMs = 5 * 60_000L
        var olvido = 0.995
    }
    val cfg = Cfg()
    val CONFS = listOf(Conf(10, 30), Conf(10, 60), Conf(15, 60), Conf(30, 60), Conf(30, 120), Conf(60, 120), Conf(60, 180))
    class Est(var w: Double = 0.0, var n: Double = 0.0)
    private val est = HashMap<String, Est>()
    var actual: Conf? = null; private set
    var desde = 0L; private set
    var opsDesde = 0; private set
    var ultimoMotivo = ""; private set
    var cambios = 0; private set

    /** Lo que muestra Olymp ahora (vela del gráfico y vencimiento elegido). Un cambio manual reinicia la permanencia. */
    fun observarPantalla(vela: Int, venc: Int, t: Long) {
        if (vela <= 0 || venc <= 0) return
        val c = Conf(vela, venc)
        if (c != actual) { actual = c; desde = t; opsDesde = 0 }
    }
    /** Brazo más cercano para un resultado con vela/vencimiento arbitrarios (p. ej. 26 s → 30 s). */
    fun brazo(vela: Int, venc: Int): Conf? = CONFS.minByOrNull { abs(ln(it.vela.toDouble() / max(1, vela))) * 2 + abs(ln(it.venc.toDouble() / max(1, venc))) }
        ?.takeIf { abs(ln(it.vela.toDouble() / max(1, vela))) < 0.5 && abs(ln(it.venc.toDouble() / max(1, venc))) < 0.45 }

    fun registrarReal(vela: Int, venc: Int, gano: Boolean) {
        val b = brazo(vela, venc) ?: return
        for (e in est.values) { e.w *= cfg.olvido; e.n *= cfg.olvido }
        val e = est.getOrPut(b.clave()) { Est() }; e.n += 1; if (gano) e.w += 1
        if (actual?.let { brazo(it.vela, it.venc) } == b) opsDesde++
    }
    /** Punto de partida desde la memoria (solo si el brazo no tiene datos propios), con tope de 40 operaciones. */
    fun sembrar(vela: Int, h: Int, w: Double, n: Double) {
        val b = brazo(vela, h) ?: return; if (n <= 0) return
        val e = est.getOrPut(b.clave()) { Est() }; if (e.n > 0) return
        val k = min(1.0, 40.0 / n); e.w = w * k; e.n = n * k
    }
    fun media(c: Conf): Pair<Double, Double> { val e = est[c.clave()]; return ((e?.w ?: 0.0) + 1) / ((e?.n ?: 0.0) + 2) to (e?.n ?: 0.0) }

    /** ¿A qué combinación cambiar ahora? null = quedarse. [sarRojo] = el supervisor está en pausa (momento ideal). */
    fun decidir(t: Long, payout: Double, sarRojo: Boolean, rnd: java.util.Random = java.util.Random()): Conf? {
        val a = actual ?: return null
        val be = 1 / (1 + payout); val dw = t - desde
        val (pa, na) = media(a)
        val mala = na >= 15 && pa < be - 0.03
        val urgente = (sarRojo || mala) && dw >= cfg.urgenciaMinMs
        val puede = urgente || (dw >= cfg.permanenciaMinMs && opsDesde >= cfg.opsMin) || dw >= cfg.permanenciaMaxMs
        if (!puede) return null
        var mejor: Conf? = null; var mejorEv = -9.0
        for (c in CONFS) {
            if (urgente && c == brazo(a.vela, a.venc)) continue
            val e = est[c.clave()]
            // prior Beta(10,10): una combinación sin datos se prueba a veces, pero no le gana siempre a una comprobada
            val p = beta(rnd, (e?.w ?: 0.0) + 10, ((e?.n ?: 0.0) - (e?.w ?: 0.0)) + 10)
            val ev = p * payout - (1 - p)
            if (ev > mejorEv) { mejorEv = ev; mejor = c }
        }
        if (mejor == null || mejor == brazo(a.vela, a.venc)) { if (dw >= cfg.permanenciaMaxMs) { desde = t; opsDesde = 0 }; return null }
        ultimoMotivo = when {
            sarRojo -> "pausa del supervisor: aprovecho para cambiar de temporalidad"
            mala -> String.format(Locale.US, "%s va %.1f %% (equilibrio %.1f %%)", a.texto(), pa * 100, be * 100)
            dw >= cfg.permanenciaMaxMs -> "60 min en la misma: pruebo otra para seguir midiendo"
            else -> String.format(Locale.US, "la muestra favorece %s", mejor.texto())
        }
        return mejor
    }
    fun cambiado(c: Conf, t: Long) { actual = c; desde = t; opsDesde = 0; cambios++ }

    private fun gamma(r: java.util.Random, k: Double): Double {
        if (k < 1) return gamma(r, k + 1) * r.nextDouble().pow(1 / k)
        val d = k - 1.0 / 3; val c = 1 / sqrt(9 * d)
        while (true) { var x: Double; var v: Double
            do { x = r.nextGaussian(); v = 1 + c * x } while (v <= 0)
            v = v * v * v; val u = r.nextDouble()
            if (u < 1 - 0.0331 * x * x * x * x || ln(u) < 0.5 * x * x + d * (1 - v + ln(v))) return d * v }
    }
    private fun beta(r: java.util.Random, a: Double, b: Double): Double { val x = gamma(r, a); val y = gamma(r, b); return x / (x + y) }

    fun resumen(payout: Double): String {
        val be = 1 / (1 + payout); val sb = StringBuilder()
        sb.append(String.format(Locale.US, "PILOTO DE TEMPORALIDAD · actual: %s · %d cambios\n", actual?.texto() ?: "sin leer", cambios))
        for (c in CONFS) { val (p, n) = media(c); sb.append(String.format(Locale.US, "  %s: %.0f ops · %.1f %%%s\n", c.texto(), n, p * 100, if (n >= 15 && p > be) " ✓" else "")) }
        if (ultimoMotivo.isNotEmpty()) sb.append("  último cambio: $ultimoMotivo\n")
        return sb.toString()
    }
    fun toJson(): JSONObject { val o = JSONObject(); for ((k, e) in est) o.put(k, org.json.JSONArray().put(e.w).put(e.n)); return JSONObject().put("est", o).put("cambios", cambios) }
    fun fromJson(j: JSONObject) { j.optJSONObject("est")?.let { o -> val it = o.keys(); while (it.hasNext()) { val k = it.next(); val a = o.optJSONArray(k) ?: continue
        val w = a.optDouble(0, 0.0); val n = a.optDouble(1, 0.0); if (n >= w && w >= 0 && n.isFinite()) est[k] = Est(w, n) } }; cambios = j.optInt("cambios") }
}
