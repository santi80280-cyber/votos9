package co.santiago.senales60s

import java.util.Locale

/**
 * V2.8 · ACIERTO DE CADA ESTRATEGIA POR ESCENARIO CON DICTÁMENES (operados y en sombra), como en la simulación.
 * El selector mezcla miles de lecturas en sombra medidas con el precio de la app (casi todas quedan en 48–53 %);
 * el modo activo decide con esta tabla, que solo cuenta dictámenes (resultado de Olymp en los operados).
 * Vaivén se cuenta junto con tranquilo (se comportan igual y así hay más datos). Olvida despacio (0,995 por dictamen).
 */
class DictStats {
    private val n = StrategyBandit.N
    private val c = Array(n) { DoubleArray(4) }
    private val t = Array(n) { DoubleArray(4) }

    private fun ri(r: Regime) = if (r == Regime.VAIVEN) Regime.TRANQUILO.ordinal else r.ordinal

    @Synchronized
    fun learn(arm: Int, r: Regime, win: Boolean) {
        if (arm !in 0 until n) return
        val k = ri(r)
        c[arm][k] = c[arm][k] * 0.995 + (if (win) 1.0 else 0.0); t[arm][k] = t[arm][k] * 0.995 + 1.0
    }

    @Synchronized
    fun stat(arm: Int, r: Regime): Pair<Double, Double> {
        if (arm !in 0 until n) return Pair(0.5, 0.0)
        val k = ri(r); return Pair(if (t[arm][k] > 0) c[arm][k] / t[arm][k] else 0.5, t[arm][k])
    }

    @Synchronized
    fun save(): String = (0 until n).joinToString(";") { a -> (0..3).joinToString(",") { k -> String.format(Locale.US, "%.3f:%.3f", c[a][k], t[a][k]) } }

    @Synchronized
    fun load(s: String): Boolean {
        val p = s.split(";"); if (p.size != n) return false
        return try {
            for (a in 0 until n) { val q = p[a].split(","); for (k in 0..3) { val (x, y) = q[k].split(":").map { it.toDouble() }; c[a][k] = x; t[a][k] = y } }
            true
        } catch (e: Exception) { false }
    }

    fun warm(csv: String): Int {
        val lines = csv.split('\n'); if (lines.size < 2) return 0
        val h = lines[0].split(',')
        val iT = h.indexOf("tipo"); val iR = h.indexOf("resultado"); val iA = h.indexOf("estrategia_v2"); val iE = h.indexOf("escenario")
        if (iT < 0 || iR < 0 || iA < 0 || iE < 0) return 0
        var k = 0
        for (ln in lines.drop(1)) {
            val x = ln.split(','); if (x.size <= maxOf(iR, iA, iE) || x[iT] != "dictamen") continue
            val r = x[iR]; if (r != "acierto" && r != "fallo") continue
            val a = StrategyBandit.ARMS.indexOf(x[iA]); if (a < 0) continue
            val reg = Regime.values().firstOrNull { it.label == x[iE] } ?: continue
            learn(a, reg, r == "acierto"); k++
        }
        return k
    }
}
