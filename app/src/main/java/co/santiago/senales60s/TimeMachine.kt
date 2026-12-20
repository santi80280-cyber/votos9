package co.santiago.senales60s

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/**
 * VOTOS V1.4 · MÁQUINA DEL TIEMPO.
 *
 * Guarda el precio segundo a segundo de las últimas horas (y al arrancar se alimenta con la grabación de las sesiones
 * anteriores). Cada 5 s anota la "forma" del precio: cuánto se movió en los últimos 5, 10 … 60 s (medido en su
 * movimiento normal) y en qué parte del rango del último minuto está. Cuando llega una señal busca los 60 momentos
 * pasados más parecidos del mismo activo, mira cómo terminaron exactamente al vencimiento (30 o 60 s) y repite ese
 * conjunto 10.000 veces al azar (bootstrap) para dar la probabilidad y su margen.
 *
 * Validación con las grabaciones (24-oct a 31-oct, 3.700 predicciones fuera de muestra): sola acierta 51–55 % según la
 * confianza. Usada como freno sobre las operaciones reales NO ayudó, por eso entra como un VOTO más con peso aprendido
 * en vivo (si resulta contraria, el peso se vuelve negativo) y como información en la tarjeta; no frena por sí sola.
 */
class TimeMachine {
    companion object {
        const val LOOKBACK = 300
        const val K = 60
        const val REPS = 10_000
        const val KEEP_SEC = 8 * 3600L
        const val LIB_SEC = 6 * 3600L
        const val FEATS = 13
    }

    private class Cand(val t: Long, val asset: String, val f: DoubleArray) { var out30 = 0; var out60 = 0 }

    class Result(val pUp: Double, val lo: Double, val hi: Double, val k: Int, val horizon: Int) {
        val dir: Int get() = if (k < K / 2 || abs(pUp - 0.5) < 0.05) 0 else if (pUp > 0.5) 1 else -1
    }

    private val ts = ArrayList<Long>()      // segundos
    private val ps = ArrayList<Double>()
    private val assets = ArrayList<String>()
    private val cands = ArrayList<Cand>()
    private var lastCandT = 0L
    private val rng = java.util.Random(31)
    @Volatile var preloaded = 0; private set
    @Volatile var lastResult: Result? = null

    /** Precio del segundo t (el más cercano a ≤ 3 s), null si no hay. */
    private fun priceAtSec(t: Long, asset: String): Double? {
        var lo = 0; var hi = ts.size - 1
        if (hi < 0) return null
        while (lo < hi) { val m = (lo + hi + 1) / 2; if (ts[m] <= t) lo = m else hi = m - 1 }
        var best = -1; var bd = Long.MAX_VALUE
        for (i in maxOf(0, lo - 1)..minOf(ts.size - 1, lo + 1)) { val d = abs(ts[i] - t); if (d < bd) { bd = d; best = i } }
        if (best < 0 || bd > 3 || assets[best] != asset) return null
        return ps[best]
    }

    private fun features(t: Long, asset: String): DoubleArray? {
        val p0 = priceAtSec(t, asset) ?: return null
        var sum = 0.0; var n = 0
        var prev = priceAtSec(t - LOOKBACK, asset) ?: return null
        var s = t - LOOKBACK + 5
        while (s <= t) { val p = priceAtSec(s, asset) ?: return null; sum += abs(p - prev); n++; prev = p; s += 5 }
        val sig = if (n > 0) sum / n else 0.0
        if (sig <= 0) return null
        val f = DoubleArray(FEATS)
        var lo = p0; var hi = p0
        for (k in 1..12) {
            val p = priceAtSec(t - 5L * k, asset) ?: return null
            f[k - 1] = (p0 - p) / sig
            if (p < lo) lo = p; if (p > hi) hi = p
        }
        f[12] = 2 * ((p0 - lo) / (hi - lo + 1e-12)) - 1
        return f
    }

    @Synchronized
    fun feed(tMs: Long, price: Double, asset: String) {
        if (price <= 0 || asset.isEmpty()) return
        val t = tMs / 1000
        if (ts.isNotEmpty() && t <= ts[ts.size - 1]) return
        ts.add(t); ps.add(price); assets.add(asset)
        // Recortar lo más viejo.
        if (ts.size > 40_000) {
            val cut = ts.indexOfFirst { it >= t - KEEP_SEC }.coerceAtLeast(ts.size - 30_000)
            ts.subList(0, cut).clear(); ps.subList(0, cut).clear(); assets.subList(0, cut).clear()
            cands.removeAll { it.t < t - KEEP_SEC }
        }
        // Resolver resultados a 30 y 60 s.
        for (i in cands.indices.reversed()) {
            val c = cands[i]
            if (t - c.t > 70) break
            if (c.out30 == 0 && t >= c.t + 30) priceAtSec(c.t + 30, c.asset)?.let { e -> priceAtSec(c.t, c.asset)?.let { s -> c.out30 = if (e > s) 1 else if (e < s) -1 else 2 } }
            if (c.out60 == 0 && t >= c.t + 60) priceAtSec(c.t + 60, c.asset)?.let { e -> priceAtSec(c.t, c.asset)?.let { s -> c.out60 = if (e > s) 1 else if (e < s) -1 else 2 } }
        }
        // Nuevo candidato cada 5 s.
        if (t - lastCandT >= 5) {
            features(t, asset)?.let { cands.add(Cand(t, asset, it)); lastCandT = t }
        }
    }

    /** Probabilidad de que el precio esté más arriba al vencimiento, con 10.000 repeticiones. */
    private var cacheKey = ""
    private var cacheRes: Result? = null

    @Synchronized
    fun query(tMs: Long, asset: String, horizonSec: Int): Result? {
        val t = tMs / 1000
        val key = "$t|$asset|$horizonSec"
        if (key == cacheKey) return cacheRes
        cacheKey = key
        cacheRes = null
        val f = features(t, asset) ?: return null
        val h = if (horizonSec < 60) 30 else 60
        // K vecinos más cercanos (selección parcial simple).
        val bestD = DoubleArray(K) { Double.MAX_VALUE }
        val bestO = IntArray(K)
        var filled = 0
        for (c in cands) {
            if (c.asset != asset || c.t > t - h || c.t < t - LIB_SEC) continue
            val o = if (h == 30) c.out30 else c.out60
            if (o != 1 && o != -1) continue
            var d = 0.0
            for (i in 0 until FEATS) { val x = c.f[i] - f[i]; d += x * x }
            if (filled < K) { bestD[filled] = d; bestO[filled] = o; filled++; continue }
            var wi = 0
            for (i in 1 until K) if (bestD[i] > bestD[wi]) wi = i
            if (d < bestD[wi]) { bestD[wi] = d; bestO[wi] = o }
        }
        if (filled < K / 2) return null
        var ups = 0
        for (i in 0 until filled) if (bestO[i] > 0) ups++
        // 10.000 repeticiones: remuestreo de los parecidos → margen del 90 %.
        val sims = DoubleArray(REPS)
        for (r in 0 until REPS) {
            var u = 0
            for (j in 0 until filled) if (bestO[rng.nextInt(filled)] > 0) u++
            sims[r] = u.toDouble() / filled
        }
        sims.sort()
        val res = Result(ups.toDouble() / filled, sims[(REPS * 0.05).toInt()], sims[(REPS * 0.95).toInt()], filled, h)
        lastResult = res
        cacheRes = res
        return res
    }

    /** Al arrancar: se alimenta con el final de la grabación (sesiones anteriores, últimas horas). */
    fun preload(dir: File) {
        try {
            val f = File(dir, "grabacion.csv")
            if (!f.exists()) return
            val len = f.length()
            val start = maxOf(0L, len - 6_000_000L)
            val raf = RandomAccessFile(f, "r")
            raf.seek(start)
            val bytes = ByteArray((len - start).toInt())
            raf.readFully(bytes); raf.close()
            val lines = String(bytes).split('\n')
            val now = System.currentTimeMillis()
            var n = 0
            for ((i, line) in lines.withIndex()) {
                if (i == 0 && start > 0) continue
                val c = line.split(',')
                if (c.size < 3) continue
                val t = c[0].toLongOrNull() ?: continue
                if (now - t > LIB_SEC * 1000) continue
                val p = c[2].toDoubleOrNull() ?: continue
                feed(t, p, c[1]); n++
            }
            preloaded = n
        } catch (e: Exception) { }
    }

    /**
     * VOTOS V2.0: escenario del mercado a partir del precio segundo a segundo.
     * Eficiencia (2 min) = |avance neto| / recorrido total; volatilidad relativa = movimiento de 5 s del último minuto
     * frente al de los últimos 15 min.
     */
    @Synchronized
    fun regime(tMs: Long, asset: String, shock: Boolean): Regime {
        if (shock) return Regime.BRUSCO
        val t = tMs / 1000
        val p0 = priceAtSec(t, asset) ?: return Regime.TRANQUILO
        fun meanMove(from: Long, to: Long): Double? {
            var prev = priceAtSec(from, asset) ?: return null
            var sum = 0.0; var n = 0; var s = from + 5
            while (s <= to) { val p = priceAtSec(s, asset) ?: return null; sum += abs(p - prev); n++; prev = p; s += 5 }
            return if (n > 0) sum / n else null
        }
        val p120 = priceAtSec(t - 120, asset) ?: return Regime.TRANQUILO
        val path = meanMove(t - 120, t) ?: return Regime.TRANQUILO
        val eff = if (path > 0) abs(p0 - p120) / (path * 24) else 0.0
        val v1 = meanMove(t - 60, t) ?: path
        val v15 = meanMove(t - 900, t) ?: v1
        val vr = if (v15 > 0) v1 / v15 else 1.0
        return when {
            eff >= 0.45 -> Regime.TENDENCIA
            eff < 0.20 && vr >= 1.2 -> Regime.VAIVEN
            else -> Regime.TRANQUILO
        }
    }

    fun text(): String {
        val r = lastResult ?: return "⏳ Máquina del tiempo: juntando historia (${cands.size} momentos guardados)"
        return String.format(java.util.Locale.US, "⏳ Máquina del tiempo a %d s: sube %.0f %% [%.0f–%.0f] · %d parecidos · %,d repeticiones · %d momentos en memoria",
            r.horizon, r.pUp * 100, r.lo * 100, r.hi * 100, r.k, REPS, cands.size)
    }
}
