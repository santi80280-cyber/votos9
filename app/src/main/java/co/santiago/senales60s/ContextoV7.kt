package co.santiago.senales60s

import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs
import kotlin.math.sign

/**
 * V7.30 · CONTEXTO DE ENTRADA. Aprende EN LA SESIÓN en qué situación del precio conviene entrar y en cuál no.
 *
 * Cada entrada (real o fantasma) se describe con dos cosas, mirando la dirección de la jugada:
 *  - ZONA dentro del rango de los últimos 2 min: "a favor" (compra arriba / vende abajo, ≥ 75 %), "medio", o
 *    "en contra" (compra abajo / vende arriba, ≤ 25 %: apuesta al giro).
 *  - PREVIO: cómo se movió el precio los 30 s anteriores respecto al rango: "venía a favor", "quieto" o "venía en contra".
 *
 * Cada 10 s se deja una lectura en fantasma para las DOS direcciones con su contexto y se resuelve al vencimiento en
 * uso; los resultados reales cuentan doble. Vida media [vidaMin] min. Si un contexto tiene ≥ [nMin] lecturas y acierta
 * menos que el punto de equilibrio − [margen], las entradas en ese contexto van a fantasma mientras siga así.
 */
class ContextoV7 {
    var vidaMin = 20.0
    var nMin = 12.0
    var margen = 0.03
    @Volatile var hz = 30

    private class M(var g: Double = 0.0, var n: Double = 0.0, var t: Long = 0L)
    private val m = HashMap<String, M>()
    private class Lect(val t: Long, val hz: Int, val claves: Array<String?>, var ent: Double? = null)
    private val lect = ArrayList<Lect>()
    private var lectT = 0L
    val logs = ConcurrentLinkedQueue<String>()

    companion object {
        val ZONAS = arrayOf("en contra", "medio", "a favor")
        val PREVIOS = arrayOf("venía en contra", "quieto", "venía a favor")
        fun nombre(k: String) = k.replace("|", " · ")
    }

    /** Contexto de una entrada en dirección [dir] (±1) en el instante [t]; null si no hay precio suficiente. */
    fun clave(t: Long, dir: Int, precio: (Long) -> Double?): String? {
        val p0 = precio(t) ?: return null
        var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE; var k = 0
        var tt = t - 120_000L; while (tt <= t) { precio(tt)?.let { lo = minOf(lo, it); hi = maxOf(hi, it); k++ }; tt += 5_000L }
        if (k < 12 || hi <= lo) return null
        val pos = (p0 - lo) / (hi - lo)
        val ext = if (dir > 0) pos else 1 - pos
        val zona = if (ext >= 0.75) 2 else if (ext <= 0.25) 0 else 1
        val p30 = precio(t - 30_000L) ?: return null
        val ch = (p0 - p30) * dir / (hi - lo)
        val prev = if (ch > 0.3) 2 else if (ch < -0.3) 0 else 1
        return ZONAS[zona] + "|" + PREVIOS[prev]
    }

    private fun dec(x: M, t: Long) { if (x.t > 0 && t > x.t) { val d = Math.pow(0.5, (t - x.t) / 60_000.0 / vidaMin); x.g *= d; x.n *= d }; if (t > x.t) x.t = t }
    @Synchronized fun acierto(k: String, t: Long): Pair<Double, Double> {
        val x = m[k] ?: return 0.5 to 0.0
        val d = if (x.t > 0 && t > x.t) Math.pow(0.5, (t - x.t) / 60_000.0 / vidaMin) else 1.0
        val n = x.n * d; return (if (n > 0) x.g * d / n else 0.5) to n
    }
    /** ¿Este contexto viene perdiendo? (bajo el equilibrio [be] con evidencia suficiente) */
    fun malo(k: String, t: Long, be: Double): Boolean { val (p, n) = acierto(k, t); return n >= nMin && p < be - margen }

    @Synchronized private fun anotar(k: String, t: Long, gano: Boolean, peso: Double) { val x = m.getOrPut(k) { M() }; dec(x, t); x.n += peso; if (gano) x.g += peso }
    /** Resultado de una operación real (cuenta doble). */
    fun registrarReal(k: String?, t: Long, gano: Boolean) { if (k != null) anotar(k, t, gano, 2.0) }

    /** Cada precio: lecturas fantasma cada 10 s para las dos direcciones y resolución al vencimiento. */
    @Synchronized fun tick(t: Long, x: Double, latMs: Long, precio: (Long) -> Double?) {
        val it = lect.iterator()
        while (it.hasNext()) { val l = it.next()
            if (l.ent == null && t >= l.t + latMs) l.ent = x
            val e = l.ent ?: continue
            if (t < l.t + latMs + l.hz * 1000L) continue
            it.remove(); if (x == e) continue
            val s = sign(x - e).toInt()
            l.claves[0]?.let { k -> val q = m.getOrPut(k) { M() }; dec(q, t); q.n += 1.0; if (s > 0) q.g += 1.0 }
            l.claves[1]?.let { k -> val q = m.getOrPut(k) { M() }; dec(q, t); q.n += 1.0; if (s < 0) q.g += 1.0 }
        }
        if (t - lectT >= 10_000L) { lectT = t
            val a = clave(t, 1, precio); val b = clave(t, -1, precio)
            if (a != null || b != null) lect.add(Lect(t, hz, arrayOf(a, b)))
            if (lect.size > 300) lect.subList(0, lect.size - 300).clear()
        }
    }

    /** Los contextos con más evidencia, para la burbuja. */
    @Synchronized fun texto(t: Long, be: Double): String {
        val l = m.keys.map { k -> Triple(k, acierto(k, t).first, acierto(k, t).second) }.filter { it.third >= nMin }
        if (l.isEmpty()) return "🧩 Contexto: midiendo"
        val mejor = l.maxByOrNull { it.second }!!; val peor = l.minByOrNull { it.second }!!
        val s = StringBuilder(String.format(Locale.US, "🧩 Mejor: %s %.0f %%", nombre(mejor.first), mejor.second * 100))
        if (peor.first != mejor.first) s.append(String.format(Locale.US, " · peor: %s %.0f %%%s", nombre(peor.first), peor.second * 100, if (peor.second < be - margen) " (en fantasma)" else ""))
        return s.toString()
    }

    @Synchronized fun toJson(): JSONObject { val o = JSONObject(); for ((k, x) in m) o.put(k, org.json.JSONArray().put(x.g).put(x.n).put(x.t)); return o }
    @Synchronized fun fromJson(o: JSONObject) { m.clear(); for (k in o.keys()) { val a = o.getJSONArray(k); m[k] = M(a.getDouble(0), a.getDouble(1), a.getLong(2)) } }
}
