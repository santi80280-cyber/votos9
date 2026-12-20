package co.santiago.senales60s

import java.util.Locale

/**
 * V2.5 · FRANJA DE PROBABILIDAD QUE SE VALIDA SOLA.
 * El 2-nov, en modo normal, las señales con probabilidad entre 55 y 65 % acertaron 60 %; por encima de 65 %, 50 %.
 * En lugar de fijar un techo a mano, la app mide el acierto de cada franja (< 55 %, 55–65 %, ≥ 65 %) con los
 * dictámenes reales y en sombra (sin el modo aprendizaje) y solo frena una franja si, con ≥ 25 resultados,
 * acierta menos de 48 % mientras otra franja acierta 52 % o más. Si la franja se recupera, vuelve a operar sola.
 * Lo frenado se sigue midiendo, así que nunca deja de aprender.
 */
class ProbBand {
    companion object {
        val LABEL = arrayOf("<55 %", "55–65 %", "≥65 %")
        const val MIN_N = 25.0
        private const val DECAY = 0.997
        fun bucket(p: Double): Int = if (p < 0.55) 0 else if (p < 0.65) 1 else 2
    }

    private val c = DoubleArray(3)
    private val n = DoubleArray(3)

    @Synchronized
    fun learn(p: Double, win: Boolean) {
        if (p.isNaN() || p <= 0) return
        val b = bucket(p)
        c[b] = c[b] * DECAY + (if (win) 1.0 else 0.0); n[b] = n[b] * DECAY + 1.0
    }

    @Synchronized
    fun acc(b: Int): Double = if (n[b] > 0) c[b] / n[b] else 0.5

    @Synchronized
    fun count(b: Int): Double = n[b]

    @Synchronized
    fun blocked(p: Double): Boolean {
        if (p.isNaN() || p <= 0) return false
        val b = bucket(p)
        if (n[b] < MIN_N || acc(b) >= 0.48) return false
        return (0..2).any { it != b && n[it] >= MIN_N && acc(it) >= 0.52 }
    }

    @Synchronized
    fun text(): String = (0..2).joinToString(" · ") { b ->
        String.format(Locale.US, "%s %.0f%% (%.0f)%s", LABEL[b], acc(b) * 100, n[b], if (n[b] >= MIN_N && acc(b) < 0.48) " ⏸" else "")
    }

    @Synchronized
    fun save(): String = (0..2).joinToString(";") { String.format(Locale.US, "%.2f,%.2f", c[it], n[it]) }

    @Synchronized
    fun load(s: String): Boolean {
        val p = s.split(";"); if (p.size != 3) return false
        return try { for (i in 0..2) { val (a, b) = p[i].split(",").map { it.toDouble() }; if (b >= 0 && a in 0.0..b) { c[i] = a; n[i] = b } }; true } catch (e: Exception) { false }
    }

    /** Arranque con los dictámenes del historial (sin modo aprendizaje). */
    fun warm(csv: String): Int {
        val lines = csv.split('\n'); if (lines.size < 2) return 0
        val h = lines[0].split(',')
        val iT = h.indexOf("tipo"); val iR = h.indexOf("resultado"); val iP = h.indexOf("probabilidad"); val iM = h.indexOf("motor_usado")
        if (iT < 0 || iR < 0 || iP < 0) return 0
        var k = 0
        for (ln in lines.drop(1)) {
            val x = ln.split(','); if (x.size <= maxOf(iR, iP) || x[iT] != "dictamen") continue
            if (iM >= 0 && x.size > iM && x[iM].startsWith("aprendizaje")) continue
            val r = x[iR]; if (r != "acierto" && r != "fallo") continue
            val p = x[iP].toDoubleOrNull() ?: continue
            learn(p, r == "acierto"); k++
        }
        return k
    }
}
