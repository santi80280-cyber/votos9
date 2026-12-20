package co.santiago.senales60s

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.*

/**
 * V7 · MODELO CANDIDATO: regresión logística en línea (AdaGrad + L2) que estima P(sube en H segundos) con las
 * características normalizadas de [IndicadoresV7] y el régimen. Un modelo por vencimiento.
 * Se evalúa de forma PREQUENCIAL: cada predicción se registra ANTES de aprender de su resultado (todo es fuera de muestra).
 */
class ModeloLogistico(val dim: Int) {
    val w = DoubleArray(dim + 1); private val g2 = DoubleArray(dim + 1) { 1e-8 }
    var n = 0.0; private set
    var lr = 0.05; var l2 = 1e-3
    // métricas prequenciales
    var brier = 0.0; var logloss = 0.0; var nEval = 0.0; private set
    var aciertos = 0.0; private set

    fun p(x: DoubleArray): Double { var z = w[dim]; for (i in 0 until dim) z += w[i] * x[i]; return 1 / (1 + exp(-z.coerceIn(-30.0, 30.0))) }

    /** y = 1 si subió. [peso] < 1 para observaciones solapadas (no son experiencias independientes). */
    fun aprender(x: DoubleArray, y: Int, peso: Double) {
        val pp = p(x)
        brier += peso * (pp - y).pow(2); logloss -= peso * (if (y == 1) ln(max(1e-9, pp)) else ln(max(1e-9, 1 - pp)))
        if ((pp > 0.5) == (y == 1)) aciertos += peso
        nEval += peso
        val err = (pp - y) * peso
        for (i in 0..dim) {
            val xi = if (i == dim) 1.0 else x[i]
            val g = err * xi + (if (i == dim) 0.0 else l2 * w[i] * peso)
            g2[i] += g * g; w[i] -= lr * g / sqrt(g2[i])
        }
        n += peso
    }
    fun brierMedio() = if (nEval > 0) brier / nEval else Double.NaN
    fun loglossMedio() = if (nEval > 0) logloss / nEval else Double.NaN
    fun acierto() = if (nEval > 0) aciertos / nEval else Double.NaN

    fun toJson(): JSONObject = JSONObject().put("w", JSONArray(w.toList())).put("g2", JSONArray(g2.toList())).put("n", n)
        .put("brier", brier).put("logloss", logloss).put("nEval", nEval).put("aciertos", aciertos)
    fun fromJson(o: JSONObject) {
        val a = o.optJSONArray("w") ?: return; val b = o.optJSONArray("g2") ?: return
        if (a.length() != dim + 1 || b.length() != dim + 1) return     // dimensión distinta: se empieza de cero (se avisa en el informe)
        for (i in 0..dim) { val x = a.optDouble(i); val y = b.optDouble(i); if (!x.isFinite() || !y.isFinite()) return }
        for (i in 0..dim) { w[i] = a.optDouble(i); g2[i] = b.optDouble(i) }
        n = o.optDouble("n", 0.0); brier = o.optDouble("brier", 0.0); logloss = o.optDouble("logloss", 0.0)
        nEval = o.optDouble("nEval", 0.0); aciertos = o.optDouble("aciertos", 0.0)
    }
}

/**
 * V7 · CALIBRACIÓN. Compara la probabilidad que dijo el modelo con lo que pasó en las operaciones (simuladas y
 * reales). Por tramos de 5 puntos, con contracción hacia lo predicho (k observaciones) y monotonía forzada.
 * Calcula Brier, log loss y error de calibración (ECE).
 */
class CalibradorV7 {
    private val lo = 0.40; private val paso = 0.05; private val nb = 10   // tramos 40–90 %
    val w = DoubleArray(nb); val n = DoubleArray(nb)
    var brier = 0.0; var logloss = 0.0; var tot = 0.0; private set
    var k = 30.0

    private fun bin(p: Double) = ((p - lo) / paso).toInt().coerceIn(0, nb - 1)
    private fun centro(i: Int) = lo + paso * (i + 0.5)

    fun registrar(p: Double, gano: Boolean) {
        val i = bin(p); n[i]++; if (gano) w[i]++
        brier += (p - if (gano) 1.0 else 0.0).pow(2); logloss -= if (gano) ln(max(1e-9, p)) else ln(max(1e-9, 1 - p)); tot++
    }

    /** Probabilidad calibrada para una probabilidad del modelo. Sin datos devuelve la misma (no inventa). */
    fun calibrar(p: Double): Double {
        val est = DoubleArray(nb) { (w[it] + k * centro(it)) / (n[it] + k) }
        for (i in 1 until nb) if (est[i] < est[i - 1]) { val m = (est[i] * (n[i] + k) + est[i - 1] * (n[i - 1] + k)) / (n[i] + n[i - 1] + 2 * k); est[i] = m; est[i - 1] = m }
        val i = bin(p); val c = est[i] - centro(i)
        return (p + c).coerceIn(0.01, 0.99)
    }

    fun ece(): Double { if (tot <= 0) return Double.NaN; var s = 0.0; for (i in 0 until nb) if (n[i] > 0) s += n[i] / tot * abs(w[i] / n[i] - centro(i)); return s }
    fun brierMedio() = if (tot > 0) brier / tot else Double.NaN
    fun loglossMedio() = if (tot > 0) logloss / tot else Double.NaN
    fun tabla(): String { val sb = StringBuilder()
        for (i in 0 until nb) if (n[i] > 0) sb.append(String.format(Locale.US, "%.0f–%.0f %%: %.0f/%.0f = %.1f %%\n", (lo + paso * i) * 100, (lo + paso * (i + 1)) * 100, w[i], n[i], 100 * w[i] / n[i]))
        return sb.toString() }

    fun toJson(): JSONObject = JSONObject().put("w", JSONArray(w.toList())).put("n", JSONArray(n.toList())).put("brier", brier).put("logloss", logloss).put("tot", tot)
    fun fromJson(o: JSONObject) {
        val a = o.optJSONArray("w") ?: return; val b = o.optJSONArray("n") ?: return
        if (a.length() != nb || b.length() != nb) return
        for (i in 0 until nb) { w[i] = max(0.0, a.optDouble(i, 0.0)); n[i] = max(w[i], b.optDouble(i, 0.0)) }
        brier = o.optDouble("brier", 0.0); logloss = o.optDouble("logloss", 0.0); tot = o.optDouble("tot", 0.0)
    }
}

/**
 * V7 · CAMPEÓN Y CANDIDATO. Cada modelo hace sus operaciones simuladas (prequenciales, con la misma latencia).
 * El candidato reemplaza al campeón solo si, con ≥ [minOps] operaciones, su valor esperado por operación supera al del
 * campeón por [margen] Y es positivo en las dos mitades más recientes (no por una racha corta).
 * En cuenta REAL el cambio no es automático: queda "listo para autorizar".
 */
class SelectorV7 {
    class Hoja(var ops: Int = 0, var w: Int = 0, var ev: Double = 0.0) { val evOp get() = if (ops > 0) ev / ops else 0.0 }
    val stats = mapOf("bayes" to ArrayDeque<Double>(), "logistico" to ArrayDeque<Double>())
    val total = mapOf("bayes" to Hoja(), "logistico" to Hoja())
    var campeon = "bayes"; private set
    var cambios = 0; private set
    var minOps = 200; var margen = 0.02
    var ultimoCambio = ""; private set

    fun registrar(modelo: String, gano: Boolean, payout: Double) {
        val r = if (gano) payout else -1.0
        val q = stats[modelo] ?: return; q.addLast(r); while (q.size > 400) q.removeFirst()
        val h = total[modelo]!!; h.ops++; if (gano) h.w++; h.ev += r
    }

    private fun evRec(m: String, n: Int): Double { val q = stats[m]!!; if (q.isEmpty()) return 0.0; val s = q.toList().takeLast(n); return s.average() }
    private fun mitades(m: String): Pair<Double, Double>? { val q = stats[m]!!.toList().takeLast(minOps); if (q.size < minOps) return null
        val h = q.size / 2; return q.subList(0, h).average() to q.subList(h, q.size).average() }

    private fun wilsonBajo(q: List<Double>): Double { val n = q.size.toDouble(); if (n < 1) return 0.0; val p = q.count { it > 0 } / n; val z = 1.96
        val den = 1 + z * z / n; return ((p + z * z / (2 * n)) - z * sqrt(p * (1 - p) / n + z * z / (4 * n * n))) / den }

    /**
     * Revisa si hay que cambiar de campeón. El candidato debe DEMOSTRAR superioridad:
     *  - ≥ [minOps] operaciones simuladas recientes,
     *  - el mínimo plausible de su acierto (Wilson 95 %) por encima del equilibrio [be],
     *  - valor esperado positivo en las dos mitades y mayor que el del campeón por [margen] (si el campeón tiene ≥ 50).
     * Un campeón logístico que con ≥ [minOps] queda con su máximo plausible bajo el equilibrio vuelve a la memoria bayesiana.
     * [automatico] = false (cuenta real): no cambia, queda "listo para autorizar".
     */
    fun revisar(automatico: Boolean, be: Double = 0.526): String? {
        val otro = if (campeon == "bayes") "logistico" else "bayes"
        val qc = stats[campeon]!!.toList().takeLast(minOps)
        if (campeon == "logistico" && qc.size >= minOps) {
            val n = qc.size.toDouble(); val p = qc.count { it > 0 } / n; val z = 1.96; val den = 1 + z * z / n
            val alto = ((p + z * z / (2 * n)) + z * sqrt(p * (1 - p) / n + z * z / (4 * n * n))) / den
            if (alto < be) { if (!automatico) { ultimoCambio = "LISTO PARA AUTORIZAR · volver a la memoria bayesiana (el logístico quedó bajo el equilibrio)"; return null }
                campeon = "bayes"; cambios++; ultimoCambio = "El modelo logístico quedó bajo el equilibrio: vuelve la memoria bayesiana"; stats.values.forEach { it.clear() }; return ultimoCambio }
        }
        val qo = stats[otro]!!.toList().takeLast(minOps)
        if (qo.size < minOps) return null
        val mo = mitades(otro) ?: return null
        val evO = qo.average(); val evC = if (qc.size >= 50) qc.average() else 0.0
        val lb = wilsonBajo(qo)
        val supera = lb > be && evO > evC + margen && mo.first > 0 && mo.second > 0
        if (!supera) return null
        val txt = String.format(Locale.US, "%s supera a %s: %+.3f vs %+.3f por operación en %d simuladas; acierto mínimo plausible %.1f %% > equilibrio %.1f %%", nombre(otro), nombre(campeon), evO, evC, minOps, lb * 100, be * 100)
        if (!automatico) { ultimoCambio = "LISTO PARA AUTORIZAR · $txt"; return null }
        campeon = otro; cambios++; ultimoCambio = txt
        stats.values.forEach { it.clear() }    // nueva comparación desde cero (el anterior debe demostrar de nuevo)
        return txt
    }
    fun forzar(m: String) { if (m in stats) campeon = m }
    fun nombre(m: String) = if (m == "bayes") "Memoria bayesiana de estrategias" else "Modelo logístico de indicadores"

    fun toJson(): JSONObject { val o = JSONObject().put("campeon", campeon).put("cambios", cambios).put("ultimo", ultimoCambio)
        for ((k, q) in stats) o.put("q_$k", JSONArray(q.toList())); for ((k, h) in total) o.put("t_$k", JSONArray().put(h.ops).put(h.w).put(h.ev)); return o }
    fun fromJson(o: JSONObject) {
        campeon = o.optString("campeon", "bayes").takeIf { it in stats } ?: "bayes"; cambios = o.optInt("cambios"); ultimoCambio = o.optString("ultimo")
        for ((k, q) in stats) { val a = o.optJSONArray("q_$k") ?: continue; q.clear(); for (i in 0 until a.length()) { val x = a.optDouble(i); if (x.isFinite()) q.addLast(x) } }
        for ((k, h) in total) { val a = o.optJSONArray("t_$k") ?: continue; h.ops = a.optInt(0); h.w = a.optInt(1); h.ev = a.optDouble(2, 0.0) }
    }
}

/** V7 · LATENCIAS por componente con percentiles P50 / P95 / P99 (últimas 300 mediciones). */
class Latencias {
    private val m = LinkedHashMap<String, ArrayDeque<Long>>()
    @Synchronized fun add(k: String, ms: Long) { val q = m.getOrPut(k) { ArrayDeque() }; q.addLast(ms); while (q.size > 300) q.removeFirst() }
    @Synchronized fun pct(k: String, p: Double): Long? { val q = m[k] ?: return null; if (q.isEmpty()) return null
        val s = q.sorted(); return s[((s.size - 1) * p).roundToInt().coerceIn(0, s.size - 1)] }
    @Synchronized fun claves() = m.keys.toList()
    fun texto(): String = claves().joinToString("\n") { k -> "$k: P50 ${pct(k, 0.5)} · P95 ${pct(k, 0.95)} · P99 ${pct(k, 0.99)} ms" }
}
