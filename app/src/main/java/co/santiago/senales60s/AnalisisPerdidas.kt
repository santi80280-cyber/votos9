package co.santiago.senales60s

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.*

/**
 * V7 · ANÁLISIS DE PÉRDIDAS. Cada operación perdida (real verificada o simulada) se revisa con el precio grabado
 * cuando ya pasaron 2 vencimientos, y se anotan solo las causas que los datos permiten VERIFICAR:
 *  - tarde:      el precio ya había avanzado ≥ 0,3 ATR a favor entre la decisión y la entrada (se persiguió el movimiento);
 *  - temprano:   a 1,5× o 2× el vencimiento habría ganado (la dirección era buena, el vencimiento corto);
 *  - largo:      a la mitad del vencimiento iba ganando (vencimiento largo);
 *  - cambio:     el régimen al vencer era otro que al entrar;
 *  - falsa:      era ruptura/impulso y el precio volvió al otro lado del nivel roto;
 *  - régimen:    la estrategia ya venía perdiendo en ese régimen (≥ 15 resultados bajo el equilibrio);
 *  - entrada:    la entrada real de Olymp difirió ≥ 0,2 ATR de la prevista;
 *  - ruido:      perdió por menos de 0,1 ATR.
 * Si nada se verifica, se dice "sin causa identificable".
 */
class AnalisisPerdidas {
    class Op(val id: Long, val fuente: String, val activo: String, val estr: String, val reg: String, val dir: Int, val h: Int,
             val tDec: Long, val xDec: Double, val tEnt: Long, val xEnt: Double, val atr: Double, val nivel: Double) {
        var xReal = Double.NaN
        var gano: Boolean? = null
    }
    class Informe(val id: Long, val t: Long, val fuente: String, val activo: String, val estr: String, val reg: String, val h: Int, val causas: List<String>, val texto: String)

    private val pend = ArrayList<Op>()
    val informes = ArrayDeque<Informe>()
    val conteo = HashMap<String, Int>()

    fun perdida(op: Op) { synchronized(this) { pend.add(op); if (pend.size > 60) pend.removeAt(0) } }

    /**
     * Revisa las pérdidas pendientes cuyo seguimiento (2 vencimientos) ya terminó.
     * [precio] precio en un instante (o null), [regimen] régimen en un instante, [histEstr] acierto previo
     * (ganadas, total) de la estrategia en ese régimen sin contar esta operación.
     */
    fun revisar(now: Long, precio: (Long) -> Double?, regimen: (Long) -> String?, otroH: ((Op, Int) -> Pair<Double, Double>)?, histEstr: (Op) -> Pair<Double, Double>?, be: Double): List<Informe> {
        val listos = synchronized(this) { pend.filter { now >= it.tEnt + 2L * it.h * 1000L + 3_000L }.also { pend.removeAll(it) } }
        val out = ArrayList<Informe>()
        for (op in listos) {
            val causas = ArrayList<String>(); val txt = ArrayList<String>()
            val a = if (op.atr > 0) op.atr else 1e-9
            val fin = precio(op.tEnt + op.h * 1000L)
            val ent = if (!op.xReal.isNaN()) op.xReal else op.xEnt
            // 1 · tarde
            val avance = (op.xEnt - op.xDec) * op.dir / a
            if (avance >= 0.3) { causas.add("tarde"); txt.add(String.format(Locale.US, "entró tarde: el precio ya había avanzado %.2f ATR a favor antes de la entrada", avance)) }
            // 2 · temprano / largo (otros vencimientos)
            val p15 = precio(op.tEnt + (op.h * 1500L)); val p2 = precio(op.tEnt + op.h * 2000L); val pm = precio(op.tEnt + op.h * 500L)
            // V7.2: el vencimiento solo se culpa si, además de este caso, lo aprendido muestra que el otro vencimiento acierta
            // al menos 3 puntos más con ≥ 30 observaciones (a la mitad de cualquier operación va ganando la mitad de las veces).
            val actual = otroH?.invoke(op, op.h)
            fun mejor(h2: Int): Pair<Double, Double>? { val o = otroH?.invoke(op, h2) ?: return null; val a0 = actual ?: return null
                return if (o.second >= 30 && o.first >= a0.first + 0.03) o else null }
            val ganaLargo = listOfNotNull(p15, p2).any { (it - ent) * op.dir > 0 }
            val mL = mejor(op.h * 2)
            if (ganaLargo && mL != null) { causas.add("temprano"); txt.add(String.format(Locale.US, "vencimiento corto: a %d s habría ganado y esa jugada acierta %.1f %% a %d s (vs %.1f %% a %d s)", op.h * 2, mL.first * 100, op.h * 2, actual!!.first * 100, op.h)) }
            val mC = mejor(op.h / 2)
            if (pm != null && (pm - ent) * op.dir > 0 && !ganaLargo && mC != null) { causas.add("largo"); txt.add(String.format(Locale.US, "vencimiento largo: a %d s iba ganando y esa jugada acierta %.1f %% a %d s (vs %.1f %%)", op.h / 2, mC.first * 100, op.h / 2, actual!!.first * 100)) }
            // 3 · cambio de régimen
            val rFin = regimen(op.tEnt + op.h * 1000L)
            if (rFin != null && rFin != op.reg && rFin != "calentando") { causas.add("cambio"); txt.add("el mercado cambió de ${MotorV7.REG[op.reg] ?: op.reg} a ${MotorV7.REG[rFin] ?: rFin} durante la operación") }
            // 4 · falsa ruptura
            if ((op.estr.startsWith("ruptura") || op.estr.startsWith("impulso")) && !op.nivel.isNaN() && fin != null && (fin - op.nivel) * op.dir < 0) {
                causas.add("falsa"); txt.add("falsa ruptura: el precio volvió al otro lado del nivel roto") }
            // 5 · estrategia en ese régimen
            histEstr(op)?.let { (w, n) -> if (n >= 15 && w / n < be) { causas.add("régimen"); txt.add(String.format(Locale.US, "la estrategia ya venía perdiendo en este régimen (%.0f/%.0f = %.1f %%)", w, n, 100 * w / n)) } }
            // 6 · entrada real distinta
            if (!op.xReal.isNaN() && abs(op.xReal - op.xEnt) / a >= 0.2) { causas.add("entrada"); txt.add(String.format(Locale.US, "la entrada real (%s) difirió %.2f ATR de la prevista", op.xReal.toString(), abs(op.xReal - op.xEnt) / a)) }
            // 7 · ruido
            if (fin != null && abs(fin - ent) / a < 0.1) { causas.add("ruido"); txt.add("perdió por un margen mínimo (< 0,1 ATR): ruido del precio") }
            if (causas.isEmpty()) { causas.add("sin_causa"); txt.add("sin causa identificable con los datos grabados") }
            val inf = Informe(op.id, op.tEnt, op.fuente, op.activo, op.estr, op.reg, op.h, causas, txt.joinToString("; "))
            synchronized(this) { informes.addLast(inf); while (informes.size > 200) informes.removeFirst(); for (c in causas) conteo[c] = (conteo[c] ?: 0) + 1 }
            out.add(inf)
        }
        return out
    }

    fun resumen(): String = synchronized(this) {
        if (conteo.isEmpty()) return "Aún no hay pérdidas analizadas"
        val tot = informes.size
        conteo.entries.sortedByDescending { it.value }.joinToString(" · ") { "${NOMBRE[it.key] ?: it.key} ${it.value}" } + " (de $tot pérdidas)"
    }
    companion object {
        val NOMBRE = mapOf("tarde" to "Entrada tardía", "temprano" to "Vencimiento corto", "largo" to "Vencimiento largo", "cambio" to "Cambio de régimen",
            "falsa" to "Falsa ruptura", "régimen" to "Estrategia floja en ese régimen", "entrada" to "Entrada real distinta", "ruido" to "Ruido", "sin_causa" to "Sin causa clara")
    }

    fun toJson(): JSONObject = synchronized(this) {
        val a = JSONArray()
        for (i in informes.toList().takeLast(200)) a.put(JSONObject().put("id", i.id).put("t", i.t).put("f", i.fuente).put("a", i.activo).put("e", i.estr).put("r", i.reg).put("h", i.h)
            .put("c", JSONArray(i.causas)).put("x", i.texto))
        JSONObject().put("informes", a).put("conteo", JSONObject(conteo as Map<*, *>))
    }
    fun fromJson(o: JSONObject) = synchronized(this) {
        val a = o.optJSONArray("informes") ?: return@synchronized
        informes.clear(); conteo.clear()
        for (i in 0 until a.length()) { val x = a.optJSONObject(i) ?: continue; val c = x.optJSONArray("c") ?: JSONArray()
            informes.addLast(Informe(x.optLong("id"), x.optLong("t"), x.optString("f"), x.optString("a"), x.optString("e"), x.optString("r"), x.optInt("h"),
                (0 until c.length()).map { c.optString(it) }, x.optString("x"))) }
        val cc = o.optJSONObject("conteo") ?: return@synchronized
        val it = cc.keys(); while (it.hasNext()) { val k = it.next(); conteo[k] = cc.optInt(k) }
    }
}
