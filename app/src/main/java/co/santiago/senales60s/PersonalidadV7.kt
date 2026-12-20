package co.santiago.senales60s

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * V7.20 · SELECTOR DE PERSONALIDAD. El Compound Index alterna entre ratos en que el precio SIGUE su movimiento
 * (21/11 06:12: seguir la tendencia de 5 min ganaba 62 %) y ratos en que VA Y VIENE (22/11 09:49: seguir 44 %, ir en
 * contra 56 %). El bot pone a jugar en fantasma, cada 10 s, a dos jugadores virtuales:
 *   · SEGUIDOR: va con el movimiento de 5 min.
 *   · CONTRARIO: va contra el extremo de 2 min (z ≥ 1,5) o, si no hay extremo, contra el movimiento de 5 min.
 * Cada lectura se resuelve a 30 s y a 60 s (las de 30 s dan opinión rápida, desde el sondeo de 90 s).
 * Las operaciones reales también cuentan (con el doble de peso).
 *
 * SE AJUSTA SOLO: mide al mismo tiempo con memorias de 3, 6 y 12 minutos y usa la que mejor viene acertando
 * a quién le va a ir bien (meta-aprendizaje). Así decide qué tan rápido cambiar de personalidad sin que haya que
 * tocar la app. Lo aprendido se guarda y pierde peso con el tiempo.
 *
 * Personalidad: SEGUIDOR si gana claramente el seguidor, CONTRARIO (vaivén) si gana el contrario, MIXTA si ninguno.
 * Evidencia (522 operaciones reales, 11 sesiones 19–22/11): −21,4 u → −13,7 u; 22/11 09:49: −11,8 → −8,4 u.
 */
class PersonalidadV7 {
    var margen = 0.06
    var nMin = 6.0
    val vidas = doubleArrayOf(3.0, 6.0, 12.0)
    private val vidaMeta = 20.0

    private class Marcador(var sG: Double = 0.0, var sN: Double = 0.0, var cG: Double = 0.0, var cN: Double = 0.0, var t: Long = 0L)
    private val m = Array(vidas.size) { Marcador() }
    private val metaG = DoubleArray(vidas.size); private val metaN = DoubleArray(vidas.size); private var metaT = 0L
    private class Lect(val t: Long, val hz: Int, val seg: Int, val con: Int, var ent: Double? = null)
    private val pend = ArrayList<Lect>()
    private val effHist = ArrayDeque<Pair<Long, Double>>()
    private var muestraT = 0L
    @Volatile var actual = 0; private set          // 1 seguidor · −1 contrario · 0 mixta
    /** V7.21 · histéresis: para cambiar, el nuevo estilo debe sostenerse [sostenerS] s; para volver a MIXTA, la
     *  diferencia debe bajar de [margenSalida]. Así un retroceso corto no lo hace cambiar de personalidad. */
    var sostenerS = 60
    var margenSalida = 0.02
    private var candidato = 0; private var candidatoT = 0L
    @Volatile var vidaUsada = 3.0; private set
    val logs = java.util.concurrent.ConcurrentLinkedQueue<String>()

    class Lectura(val lider: Int, val wS: Double, val wC: Double, val n: Double, val vida: Double)

    private fun decaer(k: Int, t: Long) { val x = m[k]
        if (x.t > 0 && t > x.t) { val d = Math.pow(0.5, (t - x.t) / 60_000.0 / vidas[k]); x.sG *= d; x.sN *= d; x.cG *= d; x.cN *= d }
        if (t > x.t) x.t = t }

    private fun liderDe(k: Int, t: Long): Lectura {
        val x = m[k]; val d = if (x.t > 0 && t > x.t) Math.pow(0.5, (t - x.t) / 60_000.0 / vidas[k]) else 1.0
        val sN = x.sN * d; val cN = x.cN * d
        val wS = (x.sG * d + 2) / (sN + 4); val wC = (x.cG * d + 2) / (cN + 4)
        val n = minOf(sN, cN)
        val l = if (n < nMin) 0 else if (wS - wC >= margen) 1 else if (wC - wS >= margen) -1 else 0
        return Lectura(l, wS, wC, n, vidas[k])
    }

    /** La memoria que mejor viene acertando a quién le va a ir bien. */
    @Synchronized fun mejorVida(): Int {
        var best = 0; var bs = -1.0
        for (k in vidas.indices) { val s = (metaG[k] + 2) / (metaN[k] + 4); if (s > bs + 1e-9) { bs = s; best = k } }
        return best
    }

    /** Lectura cruda (sin histéresis). */
    @Synchronized fun leerCrudo(t: Long): Lectura { val k = mejorVida(); vidaUsada = vidas[k]; return liderDe(k, t) }
    /** Lectura estable: la personalidad vigente (con histéresis) y los aciertos actuales. */
    @Synchronized fun leer(t: Long): Lectura { val c = leerCrudo(t); return Lectura(actual, c.wS, c.wC, c.n, c.vida) }
    /** Aplica la histéresis con la lectura cruda (se llama cada 10 s). */
    @Synchronized private fun actualizar(t: Long) {
        val c = leerCrudo(t)
        val dif = c.wS - c.wC
        val deseado = when {
            c.lider != 0 -> c.lider
            actual != 0 && c.n >= nMin && dif * actual > margenSalida -> actual   // sigue mandando aunque por poco
            else -> 0
        }
        if (deseado == actual) { candidato = actual; return }
        if (deseado != candidato) { candidato = deseado; candidatoT = t; return }
        if (t - candidatoT >= sostenerS * 1000L) {
            logs.add("$t,personalidad,${nombre(deseado)},,,,,,,,,\"" + String.format(Locale.US, "Seguidor %.0f %% · Contrario %.0f %% · memoria %.0f min", c.wS * 100, c.wC * 100, c.vida) + "\"")
            actual = deseado
        }
    }

    private fun anotar(t: Long, seg: Int?, con: Int?, peso: Double) {
        for (k in vidas.indices) { decaer(k, t)
            if (seg != null) { m[k].sG += seg * peso; m[k].sN += peso }
            if (con != null) { m[k].cG += con * peso; m[k].cN += peso } }
    }

    /** Eficiencia de 5 min registrada cerca de [t] (para clasificar las operaciones reales). */
    @Synchronized private fun effEn(t: Long): Double? = effHist.lastOrNull { it.first <= t + 5_000L && it.first >= t - 15_000L }?.second

    /** Cada precio: lanza lecturas cada 10 s y resuelve las vencidas. */
    @Synchronized fun tick(t: Long, x: Double, latMs: Long, precio: (Long) -> Double?, recorrido: (Long) -> Pair<Double, Double>?) {
        val it = pend.iterator()
        while (it.hasNext()) { val l = it.next()
            if (l.ent == null && t >= l.t + latMs) l.ent = x
            val e = l.ent ?: continue
            if (t < l.t + latMs + l.hz * 1000L) continue
            it.remove(); if (x == e) continue
            val up = if (x > e) 1 else -1
            val sg = if (l.seg != 0) (if (l.seg == up) 1 else 0) else null
            val cn = if (l.con != 0) (if (l.con == up) 1 else 0) else null
            // meta: ¿qué memoria habría elegido bien? (solo cuando los dos jugadores apostaron distinto, a 60 s)
            if (l.hz == 60 && sg != null && cn != null && sg != cn) {
                val d = if (metaT > 0 && t > metaT) Math.pow(0.5, (t - metaT) / 60_000.0 / vidaMeta) else 1.0
                for (k in vidas.indices) { metaG[k] *= d; metaN[k] *= d }; metaT = t
                for (k in vidas.indices) { val L = liderDe(k, l.t).lider
                    if (L != 0) { metaN[k] += 1.0; if ((L == 1 && sg == 1) || (L == -1 && cn == 1)) metaG[k] += 1.0 } }
            }
            anotar(t, sg, cn, 1.0)
        }
        if (t - muestraT >= 10_000L) { muestraT = t
            val r = recorrido(t)
            if (r != null) {
                val eff = r.first
                effHist.addLast(t to eff); while (effHist.size > 120) effHist.removeFirst()
                val seg = if (abs(eff) > 0.35) (if (eff > 0) 1 else -1) else 0
                val z = zeta(t, precio)
                val con = if (z != null && abs(z) >= 1.5) (if (z > 0) -1 else 1) else -seg
                if (seg != 0 || con != 0) { pend.add(Lect(t, 30, seg, con)); pend.add(Lect(t, 60, seg, con)) }
                if (pend.size > 200) pend.subList(0, pend.size - 200).clear()
            }
            actualizar(t); anotarBrecha(t)
        }
    }

    /** z del precio frente a su media de 2 min (12 muestras de 10 s). */
    fun zeta(t: Long, precio: (Long) -> Double?): Double? {
        val w = DoubleArray(12); for (k in 0 until 12) w[k] = precio(t - k * 10_000L) ?: return null
        val mu = w.average(); var v = 0.0; for (p in w) v += (p - mu) * (p - mu)
        val sd = sqrt(v / w.size); if (sd <= 1e-9) return 0.0
        return (w[0] - mu) / sd
    }

    /** Resultado de una operación REAL: cuenta para la familia que jugó (seguidor o contrario), con doble peso. */
    @Synchronized fun registrarReal(t: Long, dir: Int, gano: Boolean) {
        val e = effEn(t) ?: return
        if (abs(e) <= 0.35 || dir == 0) return
        val fam = if (dir * e > 0) 1 else -1
        if (fam == 1) anotar(t, if (gano) 1 else 0, null, 2.0) else anotar(t, null, if (gano) 1 else 0, 2.0)
    }

    /** V7.22 · el mercado cambió: olvida casi todo (queda 15 %), vuelve a MIXTA y prefiere la memoria corta para reaprender rápido. */
    @Synchronized fun reaprender(t: Long) {
        for (k in vidas.indices) { decaer(k, t); val x = m[k]; x.sG *= 0.15; x.sN *= 0.15; x.cG *= 0.15; x.cN *= 0.15 }
        for (k in vidas.indices) { metaG[k] = if (k == 0) 3.0 else 0.0; metaN[k] = 4.0 }
        if (actual != 0) logs.add("$t,personalidad,MIXTA,,,,,,,,,\"cambió el mercado: vuelve a medir desde cero\"")
        actual = 0; candidato = 0
    }
    /** Mayor diferencia entre los dos jugadores vista hace poco (para notar que la ventaja se está apagando). */
    private val brecha = ArrayDeque<Pair<Long, Double>>()
    @Synchronized fun brechaPico(t: Long): Double { while (brecha.isNotEmpty() && brecha.first().first < t - 10 * 60_000L) brecha.removeFirst(); return brecha.maxOfOrNull { it.second } ?: 0.0 }
    @Synchronized fun anotarBrecha(t: Long) { val l = leerCrudo(t); if (l.n >= nMin) { brecha.addLast(t to abs(l.wS - l.wC)); while (brecha.size > 120) brecha.removeFirst() } }
    @Synchronized fun brechaVida3(t: Long): Double { val l = liderDe(0, t); return if (l.n >= nMin) abs(l.wS - l.wC) else 0.0 }

    fun nombre(l: Int) = when (l) { 1 -> "SEGUIDOR"; -1 -> "CONTRARIO"; else -> "MIXTA" }
    fun texto(t: Long): String { val l = leer(t)
        return String.format(Locale.US, "🎭 %s · Seguidor %.0f %% · Contrario %.0f %% · memoria %.0f min",
            when (l.lider) { 1 -> "SEGUIDOR (el precio sigue su movimiento)"; -1 -> "CONTRARIO (vaivén)"; else -> "MIXTA (ninguno manda)" },
            l.wS * 100, l.wC * 100, l.vida) }

    @Synchronized fun toJson(): JSONObject {
        val a = JSONArray(); for (x in m) a.put(JSONArray().put(x.sG).put(x.sN).put(x.cG).put(x.cN).put(x.t))
        val g = JSONArray(); val n = JSONArray(); for (k in vidas.indices) { g.put(metaG[k]); n.put(metaN[k]) }
        return JSONObject().put("m", a).put("metaG", g).put("metaN", n).put("metaT", metaT)
    }
    @Synchronized fun fromJson(o: JSONObject) {
        o.optJSONArray("m")?.let { a -> for (k in 0 until minOf(a.length(), m.size)) { val r = a.getJSONArray(k)
            m[k] = Marcador(r.getDouble(0), r.getDouble(1), r.getDouble(2), r.getDouble(3), r.getLong(4)) } }
        o.optJSONArray("metaG")?.let { a -> for (k in 0 until minOf(a.length(), vidas.size)) metaG[k] = a.getDouble(k) }
        o.optJSONArray("metaN")?.let { a -> for (k in 0 until minOf(a.length(), vidas.size)) metaN[k] = a.getDouble(k) }
        metaT = o.optLong("metaT")
    }
}
