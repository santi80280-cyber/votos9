package co.santiago.senales60s

import java.util.Locale

/**
 * V4.3 · RESULTADOS REALES POR TAMAÑO DE VELA.
 *
 * Hasta V4.2 todo lo aprendido mezclaba velas de 5, 10 y 15 s, y como casi todo el historial es de 5 s, lo que funciona en
 * velas de 15 s quedaba tapado. Aquí se lleva la cuenta SOLO con operaciones reales (resultado del saldo de Olymp), separada
 * por tamaño de vela (5 · 10 · 15 · 30+) y por estrategia, para:
 *   · mostrar qué vela está rindiendo de verdad,
 *   · REFORZAR, en la vela actual, la estrategia que más acierta (y bajar la que falla), con una cuenta prudente que no se
 *     deja llevar por pocas operaciones: acierto ajustado = (ganadas + 2) / (operaciones + 4).
 */
class CandleStats {
    companion object {
        val BUCKETS = intArrayOf(5, 10, 15, 30)
        fun bucket(sec: Int): Int = when { sec <= 7 -> 0; sec <= 12 -> 1; sec <= 22 -> 2; else -> 3 }
        const val MIN_N = 8.0
        const val BOOST = 0.58
        const val WEAK = 0.42
    }
    private val n = StrategyBandit.N
    private val c = Array(4) { DoubleArray(n + 1) }     // último índice = total de la vela
    private val t = Array(4) { DoubleArray(n + 1) }

    @Synchronized
    fun learn(candleSec: Int, arm: Int, win: Boolean) {
        if (candleSec <= 0) return
        val b = bucket(candleSec)
        t[b][n] += 1.0; if (win) c[b][n] += 1.0
        if (arm in 0 until n) { t[b][arm] += 1.0; if (win) c[b][arm] += 1.0 }
    }

    @Synchronized fun total(candleSec: Int): Pair<Double, Double> { val b = bucket(candleSec); return Pair(if (t[b][n] > 0) c[b][n] / t[b][n] else 0.5, t[b][n]) }
    @Synchronized fun wins(candleSec: Int, arm: Int): Double = if (arm in 0 until n) c[bucket(candleSec)][arm] else 0.0
    @Synchronized fun count(candleSec: Int, arm: Int): Double = if (arm in 0 until n) t[bucket(candleSec)][arm] else 0.0
    /** Acierto ajustado (prudente con pocas operaciones). */
    @Synchronized fun adj(candleSec: Int, arm: Int): Double { val b = bucket(candleSec); return if (arm in 0 until n) (c[b][arm] + 2.0) / (t[b][arm] + 4.0) else 0.5 }

    /** Estrategias reforzadas en esta vela: ≥ 8 reales y acierto ajustado ≥ 58 %. */
    @Synchronized
    fun boosted(candleSec: Int): BooleanArray = BooleanArray(n) { a -> candleSec > 0 && t[bucket(candleSec)][a] >= MIN_N && adj(candleSec, a) >= BOOST }

    /** Estrategias que en esta vela vienen fallando: ≥ 8 reales y acierto ajustado ≤ 42 %. */
    @Synchronized
    fun weak(candleSec: Int): BooleanArray = BooleanArray(n) { a -> candleSec > 0 && t[bucket(candleSec)][a] >= MIN_N && adj(candleSec, a) <= WEAK }

    @Synchronized
    fun text(candleSec: Int): String {
        val parts = (0..3).filter { t[it][n] >= 5 }.joinToString(" · ") { b ->
            String.format(Locale.US, "%s%d s %.0f%% de %.0f", if (candleSec > 0 && b == bucket(candleSec)) "▶" else "", BUCKETS[b], c[b][n] / t[b][n] * 100, t[b][n])
        }
        if (parts.isEmpty()) return "🕯 Por vela (real): aún sin operaciones reales"
        val bo = if (candleSec > 0) boosted(candleSec).withIndex().filter { it.value }.map { StrategyBandit.ARMS[it.index] } else emptyList()
        val we = if (candleSec > 0) weak(candleSec).withIndex().filter { it.value }.map { StrategyBandit.ARMS[it.index] } else emptyList()
        return "🕯 Por vela (real): $parts" + (if (bo.isNotEmpty()) " · refuerzo: ${bo.joinToString(", ")}" else "") + (if (we.isNotEmpty()) " · bajo: ${we.joinToString(", ")}" else "")
    }

    @Synchronized fun save(): String = (0..3).joinToString("|") { b -> (0..n).joinToString(";") { String.format(Locale.US, "%.0f,%.0f", c[b][it], t[b][it]) } }

    @Synchronized
    fun load(s: String): Boolean = try {
        val p = s.split("|")
        if (p.size != 4) false else {
            for (b in 0..3) { val q = p[b].split(";"); for (i in 0..minOf(n, q.size - 1)) { val (x, y) = q[i].split(",").map { it.toDouble() }; c[b][i] = x; t[b][i] = y } }
            (0..3).any { t[it][n] > 0 }
        }
    } catch (e: Exception) { false }

    /** Reconstruye la cuenta con el historial: solo dictámenes tocados con resultado de Olymp. */
    fun warm(csv: String): Int {
        val lines = csv.split('\n'); if (lines.size < 2) return 0
        val h = lines[0].split(',')
        val iT = h.indexOf("tipo"); val iR = h.indexOf("resultado"); val iA = h.indexOf("estrategia_v2"); val iV = h.indexOf("vela_s")
        val iK = h.indexOf("tocada"); val iF = h.indexOf("fuente_resultado")
        if (iT < 0 || iR < 0 || iV < 0 || iK < 0 || iF < 0) return 0
        var k = 0
        for (ln in lines.drop(1)) {
            val x = ln.split(','); if (x.size <= maxOf(iR, iV, iK, iF, iA)) continue
            if (x[iT] != "dictamen" || x[iK] != "si" || x[iF] != "olymp") continue
            val r = x[iR]; if (r != "acierto" && r != "fallo") continue
            val v = x[iV].toDoubleOrNull()?.toInt() ?: continue
            learn(v, if (iA >= 0) StrategyBandit.ARMS.indexOf(x[iA]) else -1, r == "acierto"); k++
        }
        return k
    }
}
