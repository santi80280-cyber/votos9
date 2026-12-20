package co.santiago.senales60s

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * V8.6 · CEREBRO ÚNICO. Junta en una sola probabilidad lo que antes decidía una lectura suelta:
 * velas (cuerpos, mechas), tendencia (pendiente, estiramiento, impulso a 15/30/60/120 s), estructura (posición en el
 * rango, distancia a techo y piso), volatilidad y el voto de las 7 lecturas del escáner.
 *
 * Aprende SOLO, cada 5 s, con lo que hizo el precio (no necesita operar): antes de conocer el resultado anota su
 * predicción A CIEGAS y luego la compara. Ese acierto a ciegas es la CURVA DE APRENDIZAJE (la prueba de si aprende)
 * y, por mercado y vencimiento, el SEMÁFORO del examinador de mercados. Cada caso pesa según cuánto se movió el precio
 * (en ATR): equivocarse por un movimiento grande enseña más que por uno mínimo.
 *
 * Las variables son las mismas del laboratorio en Python (lab2/feat.py) para poder validarlo fuera del teléfono.
 */
class Cerebro {
    companion object {
        val NOMBRES = arrayOf("ext", "pos", "slope", "vol", "imp15", "imp30", "imp60", "imp120", "body1", "body2", "body3",
            "wup", "wdn", "dhi", "dlo", "ext2", "pos2", "extpos",
            "v_estructura", "v_tendencia", "v_presion", "v_rechazo", "v_rebote", "v_consenso", "v_dictamen")
        val LECTURAS = arrayOf("estructura", "tendencia", "presion", "rechazo", "rebote", "consenso", "dictamen")
        val NF = NOMBRES.size
        const val PASO_MS = 5_000L
        const val LAT_MS = 1_500L
        const val MADURO = 300            // predicciones a ciegas para que su dirección mande
        const val BLOQUE = 200            // tamaño de cada punto de la curva
        val CAL = doubleArrayOf(0.5, 0.55, 0.6, 0.65, 0.7, 0.8, 0.9)
        fun wilsonLo(w: Double, n: Double): Double { if (n <= 0) return 0.0; val z = 1.96; val p = w / n
            val d = 1 + z * z / n; val c = p + z * z / (2 * n); val r = z * sqrt(p * (1 - p) / n + z * z / (4 * n * n)); return (c - r) / d }
    }

    /** Un modelo por mercado y vencimiento («Compound Index|20»). */
    class Modelo {
        val w = DoubleArray(NF + 1)
        val mu = DoubleArray(NF); val m2 = DoubleArray(NF); var nStd = 0.0
        var nPred = 0; var aciertos = 0                 // a ciegas, todo
        var nConf = 0; var aciertosConf = 0             // a ciegas, con confianza ≥ umbral
        val curva = ArrayList<DoubleArray>()            // [t, n, aciertos] por bloque
        var bloqueN = 0; var bloqueA = 0; var bloqueT = 0L
        val recientes = ArrayDeque<Int>()               // 1/0 de las últimas 300 a ciegas con confianza ≥ umbral
        // V8.7.1 · CALIBRACIÓN: cuánto acertó de verdad con cada nivel de confianza (el 97 % del modelo no era real)
        val calN = DoubleArray(CAL.size); val calA = DoubleArray(CAL.size)
        fun calibrada(conf: Double): Double { val i = CAL.indexOfLast { conf >= it }.coerceAtLeast(0); return (calA[i] + 5.0) / (calN[i] + 10.0) }

        fun sd(i: Int) = if (nStd < 2) 1.0 else max(1e-6, sqrt(m2[i] / (nStd - 1)))
        fun z(x: DoubleArray) = DoubleArray(NF) { (x[it] - mu[it]) / sd(it) }
        fun p(x: DoubleArray): Double { val zz = z(x); var s = w[NF]; for (i in 0 until NF) s += w[i] * zz[i]; return 1.0 / (1.0 + exp(-s.coerceIn(-30.0, 30.0))) }
        fun aprender(x: DoubleArray, y: Int, peso: Double) {
            nStd += 1; for (i in 0 until NF) { val d = x[i] - mu[i]; mu[i] += d / nStd; m2[i] += d * (x[i] - mu[i]) }
            val zz = z(x); val pr = p(x); val g = (y - pr) * peso
            val lr = 0.03 / sqrt(1.0 + nStd / 2000.0)
            for (i in 0 until NF) w[i] += lr * (g * zz[i] - 1e-3 * w[i]); w[NF] += lr * g
        }
        fun acierto() = if (nPred == 0) Double.NaN else aciertos.toDouble() / nPred
        fun aciertoRecienteConf() = if (recientes.isEmpty()) Double.NaN else recientes.sum().toDouble() / recientes.size
    }

    class Muestra(val t: Long, val clave: String, val x: DoubleArray, val p: Double, val vencS: Int, val x0t: Long, val atr: Double)

    val modelos = HashMap<String, Modelo>()
    private val pendientes = ArrayList<Muestra>()
    var umbral = 0.55
    private var ultT = 0L

    // ── velas propias de 15 s (independientes del resto para que el cálculo sea el del laboratorio) ──
    private val ticks = ArrayDeque<Pair<Long, Double>>()
    private val bk = ArrayList<Long>(); private val bO = ArrayList<Double>(); private val bH = ArrayList<Double>()
    private val bL = ArrayList<Double>(); private val bC = ArrayList<Double>()

    @Synchronized fun tick(t: Long, x: Double) {
        if (!x.isFinite() || x <= 0) return
        if (ticks.isNotEmpty() && t - ticks.last().first > 300_000L) { ticks.clear(); bk.clear(); bO.clear(); bH.clear(); bL.clear(); bC.clear() }
        ticks.addLast(t to x); while (ticks.isNotEmpty() && t - ticks.first().first > 400_000L) ticks.removeFirst()
        val b = t / 15_000L
        if (bk.isEmpty() || bk.last() != b) { bk.add(b); bO.add(x); bH.add(x); bL.add(x); bC.add(x)
            while (bk.size > 60) { bk.removeAt(0); bO.removeAt(0); bH.removeAt(0); bL.removeAt(0); bC.removeAt(0) } }
        else { val i = bk.size - 1; bH[i] = max(bH[i], x); bL[i] = min(bL[i], x); bC[i] = x }
    }

    fun velasListas(): Int = bk.size

    /** V8.6.1: arranque rápido con las velas de 15 s que ya se ven en el gráfico (H, L, C), para no esperar 10 min leyendo. */
    @Synchronized fun sembrar(t: Long, velas: List<DoubleArray>) {
        if (bk.size >= 41 || velas.size < 41) return
        val cb = t / 15_000L; val n = velas.size
        bk.clear(); bO.clear(); bH.clear(); bL.clear(); bC.clear()
        for ((k, v) in velas.withIndex()) { val b = cb - (n - k)
            bk.add(b); bO.add(if (k == 0) v[2] else velas[k - 1][2]); bH.add(max(v[0], v[1])); bL.add(min(v[0], v[1])); bC.add(v[2]) }
        while (bk.size > 60) { bk.removeAt(0); bO.removeAt(0); bH.removeAt(0); bL.removeAt(0); bC.removeAt(0) }
    }

    fun precioEn(t: Long): Double? { var r: Double? = null; for ((a, x) in ticks) { if (a > t) return r ?: if (a - t < 3_000L) x else null; r = x }
        return if (ticks.isNotEmpty() && t - ticks.last().first < 3_000L) r else null }

    /** Variables en el instante t (null si faltan 40 velas seguidas). */
    @Synchronized fun variables(t: Long, votos: Map<String, Int>): DoubleArray? = variablesAtr(t, votos)?.first
    var ultAtr = Double.NaN; private set
    @Synchronized fun variablesAtr(t: Long, votos: Map<String, Int>): Pair<DoubleArray, Double>? {
        val n = bk.size; if (n < 41) return null
        val cb = t / 15_000L; val j = bk.indexOf(cb).let { if (it < 0) n else it }   // velas cerradas antes de la actual
        if (j < 40 || bk[j - 1] < cb - 3 || bk[j - 40] < cb - 52) return null   // tolera los huecos de las operaciones abiertas (precio congelado)
        val x = precioEn(t) ?: ticks.lastOrNull()?.takeIf { t - it.first < 20_000L }?.second ?: return null   // V8.6.2: al momento de tocar, el último precio sirve
        val tr = DoubleArray(40) { k -> val i = j - 40 + k; val pc = if (k == 0) bC[i] else bC[i - 1]; max(bH[i], pc) - min(bL[i], pc) }
        val atr = tr.takeLast(14).average(); val atrL = tr.average(); if (atr <= 0) return null
        val sma = (j - 20 until j).sumOf { bC[it] } / 20.0; val sma4 = (j - 24 until j - 4).sumOf { bC[it] } / 20.0
        var hi = x; var lo = x; for (i in j - 14 until j) { hi = max(hi, bH[i]); lo = min(lo, bL[i]) }
        fun imp(s: Int) = (precioEn(t - s * 1000L) ?: bk.indexOf((t - s * 1000L) / 15_000L).takeIf { it >= 0 }?.let { bC[it] })?.let { (x - it) / atr } ?: 0.0
        val ext = (x - sma) / atr; val pos = if (hi > lo) (x - lo) / (hi - lo) else 0.5
        val f = DoubleArray(NF)
        f[0] = ext; f[1] = pos; f[2] = (sma - sma4) / atr; f[3] = atr / atrL
        f[4] = imp(15); f[5] = imp(30); f[6] = imp(60); f[7] = imp(120)
        for (q in 1..3) f[7 + q] = (bC[j - q] - bO[j - q]) / atr
        f[11] = (bH[j - 1] - max(bC[j - 1], bO[j - 1])) / atr; f[12] = (min(bC[j - 1], bO[j - 1]) - bL[j - 1]) / atr
        f[13] = (hi - x) / atr; f[14] = (x - lo) / atr
        f[15] = ext * abs(ext); f[16] = (pos - 0.5) * (pos - 0.5); f[17] = ext * (pos - 0.5)
        for ((k, nom) in LECTURAS.withIndex()) f[18 + k] = (votos[nom] ?: 0).toDouble()
        ultAtr = atr
        return f to atr
    }

    fun modelo(clave: String) = modelos.getOrPut(clave) { Modelo() }

    /** Cada 5 s: anota una predicción a ciegas para el vencimiento actual. */
    @Synchronized fun observar(t: Long, activo: String, vencS: Int, votos: Map<String, Int>) {
        if (t - ultT < PASO_MS || vencS <= 0) return
        val (x, atr) = variablesAtr(t, votos) ?: return
        ultT = t
        val clave = "$activo|$vencS"; val m = modelo(clave)
        pendientes.add(Muestra(t, clave, x, m.p(x), vencS, t + LAT_MS, atr))
        while (pendientes.size > 400) pendientes.removeAt(0)
    }

    /** Resuelve las predicciones vencidas con el precio real y aprende de ellas. */
    @Synchronized fun resolver(t: Long) {
        val it = pendientes.iterator()
        while (it.hasNext()) {
            val s = it.next(); val fin = s.x0t + s.vencS * 1000L
            if (t < fin + 1_000L) continue
            it.remove()
            val a = precioEn(s.x0t); val b = precioEn(fin)
            if (a == null || b == null || a == b) continue
            val y = if (b > a) 1 else 0
            val mag = abs(b - a) / s.atr      // cuánto se movió, en ATR
            val m = modelo(s.clave)
            val acerto = (s.p > 0.5) == (y == 1)
            m.nPred++; if (acerto) m.aciertos++
            val conf = max(s.p, 1 - s.p)
            CAL.indexOfLast { conf >= it }.coerceAtLeast(0).let { i -> m.calN[i] += 1.0; if (acerto) m.calA[i] += 1.0 }
            if (conf >= umbral) { m.nConf++; if (acerto) m.aciertosConf++; m.recientes.addLast(if (acerto) 1 else 0); while (m.recientes.size > 300) m.recientes.removeFirst() }
            if (m.bloqueN == 0) m.bloqueT = s.t
            m.bloqueN++; if (acerto) m.bloqueA++
            if (m.bloqueN >= BLOQUE) { m.curva.add(doubleArrayOf(m.bloqueT.toDouble(), m.bloqueN.toDouble(), m.bloqueA.toDouble())); m.bloqueN = 0; m.bloqueA = 0
                while (m.curva.size > 120) m.curva.removeAt(0) }
            m.aprender(s.x, y, mag.coerceIn(0.3, 2.0))
        }
    }

    /** Aprende de una operación REAL (pesa doble). Devuelve la probabilidad antes y después para la libreta. */
    @Synchronized fun aprenderReal(clave: String, x: DoubleArray, subio: Boolean): Pair<Double, Double> {
        val m = modelo(clave); val antes = m.p(x); m.aprender(x, if (subio) 1 else 0, 2.0); return antes to m.p(x)
    }

    /** [p] = acierto REAL medido con esa confianza (calibrado); [pModelo] = lo que dice el modelo. */
    class Lectura(val dir: Int, val p: Double, val maduro: Boolean, val x: DoubleArray?, val clave: String, val pModelo: Double = p)
    @Synchronized fun leer(t: Long, activo: String, vencS: Int, votos: Map<String, Int>): Lectura {
        val clave = "$activo|$vencS"; val m = modelo(clave); val x = variables(t, votos)
        if (x == null) return Lectura(0, 0.5, false, null, clave)
        val p = m.p(x); val c = max(p, 1 - p); return Lectura(if (p >= 0.5) 1 else -1, m.calibrada(c), m.nPred >= MADURO, x, clave, c)
    }

    /** Semáforo del examinador: VERDE solo si a ciegas (con confianza ≥ umbral) acierta ≥ 60 % con evidencia. */
    fun semaforo(clave: String): Pair<String, String> {
        val m = modelos[clave] ?: return "⚪" to "sin datos"
        val nr = m.recientes.size; val ar = m.aciertoRecienteConf()
        if (m.nPred < MADURO || nr < 50) return "⚪" to "aprendiendo ${m.nPred}/$MADURO"
        val lo = wilsonLo(m.recientes.sum().toDouble(), nr.toDouble())
        val txt = String.format(Locale.US, "%.0f %% en %d", ar * 100, nr)
        return when { ar >= 0.60 && lo >= 0.55 -> "🟢" to txt; ar >= 0.53 -> "🟡" to txt; else -> "🔴" to txt }
    }

    fun informe(): String {
        val sb = StringBuilder("# Cerebro: lo que aprende a ciegas (predice antes de ver el resultado)\n")
        for ((k, m) in modelos.entries.sortedByDescending { it.value.nPred }) {
            if (m.nPred == 0) continue
            val (s, txt) = semaforo(k)
            sb.append(String.format(Locale.US, "%s %s · a ciegas %.1f %% de %d · con confianza ≥ %.0f %%: %s\n", s, k.replace("|", " · ") + " s",
                m.acierto() * 100, m.nPred, umbral * 100, if (m.nConf == 0) "—" else String.format(Locale.US, "%.1f %% de %d", 100.0 * m.aciertosConf / m.nConf, m.nConf)))
            if (m.curva.isNotEmpty()) sb.append("   curva (cada $BLOQUE): " + m.curva.takeLast(12).joinToString(" → ") { String.format(Locale.US, "%.0f", 100 * it[2] / it[1]) } + " %\n")
            sb.append("   confianza del modelo → acierto real: " + CAL.indices.filter { m.calN[it] >= 20 }.joinToString(" · ") { String.format(Locale.US, "%.0f%%→%.0f%%", CAL[it] * 100, 100 * m.calA[it] / m.calN[it]) } + "\n")
            val top = (0 until NF).sortedByDescending { abs(m.w[it]) }.take(4)
            sb.append("   lo que más pesa: " + top.joinToString(", ") { NOMBRES[it] + (if (m.w[it] > 0) "↑" else "↓") } + "\n")
        }
        return sb.toString()
    }

    fun toJson(): JSONObject { val o = JSONObject(); val ms = JSONObject()
        for ((k, m) in modelos) ms.put(k, JSONObject().put("w", JSONArray(m.w.toList())).put("mu", JSONArray(m.mu.toList())).put("m2", JSONArray(m.m2.toList()))
            .put("ns", m.nStd).put("np", m.nPred).put("a", m.aciertos).put("nc", m.nConf).put("ac", m.aciertosConf)
            .put("cur", JSONArray(m.curva.map { JSONArray(it.toList()) })).put("rec", JSONArray(m.recientes.toList()))
            .put("cn", JSONArray(m.calN.toList())).put("ca", JSONArray(m.calA.toList())))
        return o.put("v", 1).put("modelos", ms).put("umbral", umbral) }

    fun fromJson(o: JSONObject) { try {
        umbral = o.optDouble("umbral", umbral); val ms = o.optJSONObject("modelos") ?: return
        for (k in ms.keys()) { val j = ms.getJSONObject(k); val m = Modelo()
            val w = j.getJSONArray("w"); if (w.length() != NF + 1) continue
            for (i in 0..NF) m.w[i] = w.getDouble(i); val mu = j.getJSONArray("mu"); val m2 = j.getJSONArray("m2")
            for (i in 0 until NF) { m.mu[i] = mu.getDouble(i); m.m2[i] = m2.getDouble(i) }
            m.nStd = j.optDouble("ns"); m.nPred = j.optInt("np"); m.aciertos = j.optInt("a"); m.nConf = j.optInt("nc"); m.aciertosConf = j.optInt("ac")
            j.optJSONArray("cur")?.let { c -> for (i in 0 until c.length()) { val r = c.getJSONArray(i); m.curva.add(doubleArrayOf(r.getDouble(0), r.getDouble(1), r.getDouble(2))) } }
            j.optJSONArray("rec")?.let { c -> for (i in 0 until c.length()) m.recientes.addLast(c.getInt(i)) }
            j.optJSONArray("cn")?.let { c -> if (c.length() == CAL.size) for (i in CAL.indices) m.calN[i] = c.getDouble(i) }
            j.optJSONArray("ca")?.let { c -> if (c.length() == CAL.size) for (i in CAL.indices) m.calA[i] = c.getDouble(i) }
            modelos[k] = m }
        // V8.8.3: modelos abiertos con el nombre del activo cortado ("Compound I", "Compound") → se quedan los del nombre completo
        val claves = modelos.keys.toList()
        for (k in claves) { val a = k.substringBefore('|'); val v = k.substringAfter('|', "")
            if (a == "*") continue
            NombreActivo.canon(a)
            if (claves.any { o -> o != k && o.substringAfter('|', "") == v && o.substringBefore('|').length > a.length && NombreActivo.mismo(a, o.substringBefore('|')) }) modelos.remove(k) }
    } catch (e: Exception) { } }
}
