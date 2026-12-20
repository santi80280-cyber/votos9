package co.santiago.senales60s

import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v9.9 · MOTOR DE MEMORIA DE PATRONES (solo informativo).
 *
 * v9.11: la huella se arma en CADA vela de 5 s mientras la app observa el gráfico (opere o no), se etiqueta con lo que
 * hizo el precio 60 s después y se busca en tiempo real. Se guardan aparte (columna fuente/cuenta) los patrones de
 * operaciones tocadas, pero en la búsqueda se usa todo el conocimiento por igual: observado, grabaciones, real y demo.
 *
 * En cada decisión arma una "huella técnica" con información disponible en ese instante:
 *  - los 14 valores del motor (9 indicadores + 5 patrones de velas),
 *  - la estructura de las 6 últimas velas cerradas (cuerpo y mechas en ATR),
 *  - posición del cierre en el rango de las últimas 12 velas, recorrido de 6 y 12 velas en ATR,
 *  - volatilidad relativa y proyección en ATR.
 * Al cerrarse el resultado (60 s, precio limpio) el patrón se guarda en `patrones.csv` (solo se agrega, nunca se
 * modifica). Para el escenario actual busca los k más parecidos del mismo activo y vela, con resultado ya conocido,
 * como máximo uno por minuto (para que un mismo episodio no domine).
 *
 * Evaluación fuera de muestra (tools/experimento_patrones.py, E6, 6.241 observaciones limpias): AUC 0,49 y log loss
 * peor que una moneda. Por eso NO decide: se muestra y se registra. La similitud no es probabilidad de acierto.
 */
object PatternMemory {
    const val VERSION = "huella-1"
    const val DIM = 14 + 18 + 5
    private const val FILE = "patrones.csv"
    private const val HEADER = "pattern_id,epoch_ms,activo,vela_s,horizonte_s,version,direccion,sube,fuente,calidad,huella,cuenta"
    /** v9.11: sin límite práctico (antes 6.000). 80.000 patrones ≈ 12 MB en memoria y < 30 ms por búsqueda. */
    private const val MAX_MEM = 80_000
    /** Base precargada con las grabaciones del usuario (17–25 oct), empaquetada en la app. */
    const val BASE_ASSET = "patrones_base.csv"

    /** fuente: "olymp" (operación tocada, real o demo), "observado" (precio en vivo, sin operar), "grabacion" (base). */
    private class P(val t: Long, val key: String, val v: FloatArray, val up: Int, val src: String)

    private val mem = ArrayList<P>()
    @Volatile private var loaded = false
    @Volatile var stored = 0
        private set
    @Volatile var baseCount = 0
        private set

    /** nReal = cuántos de los parecidos vienen de operaciones tocadas (real o demo); se usan todos por igual. */
    data class Match(
        val n: Int, val episodes: Int, val pUp: Double, val ciLo: Double, val ciHi: Double,
        val meanSim: Double, val nearestT: Long, val farthestT: Long, val nReal: Int = 0
    )

    /** Huella técnica a partir de lo que ya calculó el motor y de las velas cerradas. null si faltan datos. */
    fun fingerprint(xs: DoubleArray, cs: List<Candle>, atrPx: Double, volR: Double, projPx: Double): FloatArray? {
        if (xs.size < 14 || cs.size < 14 || atrPx <= 0) return null
        val v = FloatArray(DIM)
        for (i in 0 until 14) v[i] = xs[i].toFloat()
        val closed = cs.subList(0, cs.size - 1)   // la última está en formación
        var k = 14
        for (j in 1..6) {
            val c = closed[closed.size - j]
            v[k++] = clip((c.c - c.o) / atrPx)
            v[k++] = clip((c.h - max(c.o, c.c)) / atrPx)
            v[k++] = clip((min(c.o, c.c) - c.l) / atrPx)
        }
        val last12 = closed.takeLast(12)
        val hi = last12.maxOf { it.h }
        val lo = last12.minOf { it.l }
        val cl = closed.last().c
        v[k++] = if (hi > lo) ((cl - lo) / (hi - lo) * 2 - 1).toFloat() else 0f
        v[k++] = clip((cl - closed[closed.size - 7].c) / atrPx)
        v[k++] = clip((cl - closed[closed.size - 13].c) / atrPx)
        v[k++] = clip(volR - 1.0)
        v[k] = clip(projPx / atrPx)
        return v
    }

    private fun clip(x: Double): Float = max(-5.0, min(5.0, x)).toFloat()

    private fun file(dir: File) = File(dir, FILE)

    private fun parse(line: String): P? {
        val c = line.split(",")
        if (c.size < 11 || c[5] != VERSION || c[7].isEmpty()) return null
        val vals = c[10].split(";").mapNotNull { it.toFloatOrNull() }
        if (vals.size != DIM) return null
        val asset = Rules.cleanAssetName(c[2]) ?: c[2]
        return P(c[1].toLong(), "$asset|${c[3]}", vals.toFloatArray(), c[7].toInt(), c[8])
    }

    /** Carga la base empaquetada y los patrones guardados en el teléfono (una vez por sesión). */
    fun load(dir: File, base: java.io.InputStream? = null) {
        synchronized(this) { if (loaded) return; loaded = true }
        val tmp = ArrayList<P>()
        try {
            base?.bufferedReader()?.useLines { seq -> seq.drop(1).forEach { l -> parse(l)?.let { tmp.add(it) } } }
        } catch (e: Exception) {
        }
        val nBase = tmp.size
        try {
            val f = file(dir)
            if (f.exists()) f.bufferedReader().useLines { seq -> seq.drop(1).forEach { l -> parse(l)?.let { tmp.add(it) } } }
        } catch (e: Exception) {
        }
        synchronized(this) {
            mem.addAll(0, tmp)
            baseCount = nBase
            if (mem.size > MAX_MEM) mem.subList(0, mem.size - MAX_MEM).clear()
        }
    }

    /**
     * Guarda un patrón con su resultado (inmutable). up = null si el resultado no es válido (dudoso, sin lectura,
     * contaminado): se registra igual, pero no entra en las búsquedas.
     */
    @Synchronized
    fun store(dir: File, id: String, t: Long, asset: String, vela: Int, dir1: Int, up: Int?, source: String, quality: String, v: FloatArray, account: String = "") {
        try {
            val f = file(dir)
            if (!f.exists()) f.writeText(HEADER + "\n")
            val huella = v.joinToString(";") { String.format(Locale.US, "%.3f", it) }
            f.appendText(listOf(id, t.toString(), asset.replace(",", " "), vela.toString(), "60", VERSION,
                if (dir1 > 0) "SUBE" else if (dir1 < 0) "BAJA" else "", up?.toString() ?: "", source, quality, huella, account).joinToString(",") + "\n")
            stored++
        } catch (e: Exception) {
        }
        if (up != null) {
            mem.add(P(t, "$asset|$vela", v, up, source))
            if (mem.size > MAX_MEM) mem.removeAt(0)
        }
    }

    /** Busca escenarios parecidos ya resueltos (resultado conocido antes de `now`). */
    @Synchronized
    fun search(v: FloatArray, asset: String, vela: Int, now: Long, k: Int = 30): Match? {
        val key = "$asset|$vela"
        val cand = mem.filter { it.key == key && it.t + 61_000L <= now }
        if (cand.size < MIN_CANDIDATES) return null
        val d = DoubleArray(cand.size) { i ->
            var s = 0.0
            val a = cand[i].v
            for (j in 0 until DIM) { val x = (a[j] - v[j]).toDouble(); s += x * x }
            sqrt(s / DIM)
        }
        val order = d.indices.sortedBy { d[it] }
        val minutes = HashSet<Long>()
        val sel = ArrayList<Int>()
        for (i in order) {
            if (minutes.add(cand[i].t / 60_000L)) sel.add(i)
            if (sel.size >= k) break
        }
        if (sel.size < 10) return null
        val ups = sel.count { cand[it].up == 1 }
        val (lo, hi) = Rules.wilson(ups, sel.size)
        val sim = sel.map { exp(-d[it]) }.average()
        val ts = sel.map { cand[it].t }
        return Match(sel.size, minutes.size, (ups + 1.0) / (sel.size + 2.0), lo, hi, sim, ts.maxOrNull() ?: 0L, ts.minOrNull() ?: 0L,
            sel.count { cand[it].src == "olymp" })
    }

    fun size(): Int = mem.size

    /** Patrones con resultado conocido de este activo y vela (para avisar cuando la memoria es poca). */
    @Synchronized
    fun count(asset: String, vela: Int, now: Long): Int = mem.count { it.key == "$asset|$vela" && it.t + 61_000L <= now }

    const val MIN_CANDIDATES = 40

    fun archivo(dir: File): File = file(dir)
    fun text(dir: File): String {
        val f = file(dir)
        return if (f.exists()) f.readText() else HEADER + "\n"
    }

    @Suppress("unused")
    private fun near(a: Double, b: Double) = abs(a - b) < 1e-9
}
