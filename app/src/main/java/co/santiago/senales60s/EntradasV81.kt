package co.santiago.senales60s

import org.json.JSONObject
import java.util.Locale

/**
 * V8.1 · DIRECCIÓN Y MOMENTO DE ENTRADA (operando de verdad en demo, todo etiquetado para medir).
 *  A. Entrada por retroceso: las señales normales se alternan 1 a 1 entre "inmediata" (como siempre) y "retroceso"
 *     (espera hasta [retrocesoMaxS] s a que el precio vuelva ≥ [retrocesoATR] ATR en contra y ahí entra; si el precio
 *     se va ≥ [huyeATR] ATR a favor sin retroceder, o pasa el tiempo, no entra). Así se comparan con datos reales.
 *  B. No perseguir: si en los últimos 30 s el precio ya corrió ≥ [noPersigoATR] ATR a favor de la señal, no entra.
 *  C. Giro tras extremo: si en 30 s el precio corrió ≥ [giroATR] ATR, entra al rebote (en contra del movimiento).
 *  D. Confianza real: el % que se muestra sale de lo que de verdad han ganado las operaciones del mismo tipo de
 *     entrada y del mismo movimiento previo (Beta 1/1 con olvido lento), no del cálculo del motor.
 */
class EntradasV81 {
    var activo = true
    var retrocesoATR = 0.3; var huyeATR = 1.0; var retrocesoMaxS = 45
    var noPersigoATR = 2.0; var giroATR = 2.0; var giroSepS = 90

    companion object {
        const val CAB = "epoch_ms,id,direccion,estrategia,entrada,mov30_atr,espera_s,p_motor,confianza_real,resultado,verificado,unidades"
        fun tramo(m: Double): String = when {
            m.isNaN() -> "?"
            m < -1.0 -> "contra>1"
            m < -0.3 -> "contra0.3-1"
            m < 0.3 -> "quieto"
            m < 1.0 -> "favor0.3-1"
            m < 2.0 -> "favor1-2"
            else -> "favor>2"
        }
    }

    /** Contadores reales por clave (entrada|tramo) y por entrada sola: [ganadas, perdidas]. */
    private val conf = HashMap<String, DoubleArray>()
    // sesión
    val sesW = HashMap<String, Int>(); val sesN = HashMap<String, Int>()
    var noPersegui = 0; var seFueron = 0; var sinRetrocesoTiempo = 0
    private var alterna = 0

    // espera del retroceso en curso
    var pendiente: MotorV7.Decision? = null; private set
    var pendT = 0L; private set
    var pendX = 0.0; private set
    var pendAtr = 0.0; private set
    var ultGiroT = 0L

    /** Entradas confirmadas: id → (entrada, mov30, espera ms, p motor, confianza mostrada). */
    private class Info(val entrada: String, val m30: Double, val esperaMs: Long, val p: Double, val conf: Double)
    private val info = HashMap<Long, Info>()
    val logs = java.util.concurrent.ConcurrentLinkedQueue<String>()

    @Synchronized fun confianza(entrada: String, m30: Double): Pair<Double, Double> {
        val c = conf["$entrada|${tramo(m30)}"]; val g = conf[entrada]
        // mezcla: la clave fina pesa según su muestra; si tiene poca, se apoya en la del tipo de entrada
        val w1 = (c?.get(0) ?: 0.0); val l1 = (c?.get(1) ?: 0.0); val w2 = (g?.get(0) ?: 0.0); val l2 = (g?.get(1) ?: 0.0)
        val n1 = w1 + l1; val n2 = w2 + l2
        val p2 = (w2 + 1) / (n2 + 2)
        val p = (w1 + 1 + 4 * p2) / (n1 + 2 + 4)  // la general actúa como 4 observaciones previas
        return p to n1
    }
    fun confTexto(entrada: String, m30: Double): String { val (p, n) = confianza(entrada, m30)
        return String.format(Locale.US, "🎯 confianza real %.0f %% (%s, %s, n %.0f)", p * 100, entrada, tramo(m30), n) }

    /** Turno de la señal normal: alterna inmediata / retroceso. */
    @Synchronized fun turnoRetroceso(): Boolean { alterna++; return alterna % 2 == 0 }

    @Synchronized fun esperar(d: MotorV7.Decision, t: Long, x: Double, atr: Double) { pendiente = d; pendT = t; pendX = x; pendAtr = atr }
    @Synchronized fun cancelar() { pendiente = null }

    @Synchronized fun confirmada(id: Long, d: MotorV7.Decision) {
        if (d.entrada.isEmpty()) return
        info[id] = Info(d.entrada, d.m30, d.esperaMs, d.p, confianza(d.entrada, d.m30).first)
        if (info.size > 300) info.remove(info.keys.first())
    }

    @Synchronized fun resultado(id: Long, t: Long, d: MotorV7.Decision?, gano: Boolean, verificado: Boolean, u: Double) {
        val i = info.remove(id) ?: return
        for (k in listOf("${i.entrada}|${tramo(i.m30)}", i.entrada)) {
            val c = conf.getOrPut(k) { DoubleArray(2) }
            c[0] *= 0.995; c[1] *= 0.995   // olvido lento: ~200 operaciones de memoria efectiva
            if (gano) c[0] += 1.0 else c[1] += 1.0
        }
        sesN[i.entrada] = (sesN[i.entrada] ?: 0) + 1; if (gano) sesW[i.entrada] = (sesW[i.entrada] ?: 0) + 1
        logs.add(String.format(Locale.US, "%d,%d,%s,%s,%s,%.2f,%.1f,%.4f,%.4f,%s,%s,%.2f", t, id,
            if ((d?.dir ?: 0) > 0) "SUBE" else "BAJA", d?.estrategia ?: "", i.entrada, i.m30, i.esperaMs / 1000.0, i.p, i.conf,
            if (gano) "acierto" else "fallo", if (verificado) "si" else "no", u))
    }

    @Synchronized fun texto(): String {
        val partes = listOf("inmediata", "retroceso", "giro").filter { (sesN[it] ?: 0) > 0 }.map { "$it ${sesW[it] ?: 0}/${sesN[it]}" }
        val extra = ArrayList<String>()
        if (noPersegui > 0) extra.add("no perseguí $noPersegui")
        if (seFueron + sinRetrocesoTiempo > 0) extra.add("sin retroceso ${seFueron + sinRetrocesoTiempo}")
        if (partes.isEmpty() && extra.isEmpty()) return "🎯 Entradas V8.1: midiendo (inmediata · retroceso · giro)"
        return "🎯 Entradas V8.1 (sesión): " + (partes + extra).joinToString(" · ")
    }

    @Synchronized fun toJson(): JSONObject { val o = JSONObject(); for ((k, v) in conf) o.put(k, org.json.JSONArray(v.toList())); return o }
    @Synchronized fun fromJson(o: JSONObject) {
        for (k in o.keys()) { val a = o.optJSONArray(k) ?: continue; if (a.length() >= 2) conf[k] = doubleArrayOf(a.getDouble(0), a.getDouble(1)) }
    }
}
