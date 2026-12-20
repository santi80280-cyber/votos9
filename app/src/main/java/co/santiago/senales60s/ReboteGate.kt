package co.santiago.senales60s

import java.util.Locale

/**
 * V4.4 · ↩ REBOTE MEDIDO.
 *
 * En 1.382 operaciones reales (resultado de Olymp), lo que había hecho el precio en el minuto anterior separó las
 * ganadoras de las perdedoras:
 *   · CONTRA un movimiento de 1 a 3 velas (rebote)  → 57,7 % en 456 operaciones (+49 montos, vencimiento ≥ 17 s)
 *   · a favor del movimiento                         → 49,4 %
 *   · mercado PLANO (menos de 1 vela en 60 s)        → 47,1 % (−42 montos)
 *   · contra un movimiento MUY FUERTE (> 3 velas en 30 s) → 43,8 %
 * La regla se encontró mirando el historial; por eso lleva su propio marcador con operaciones nuevas (reales y en sombra)
 * para comprobar que se sostiene.
 *
 * "Vela" = rango medio de vela (ATR). mov60 y mov30 = precio actual − precio de hace 60 / 30 s.
 */
class ReboteGate {
    enum class Cls(val label: String) { REBOTE("rebote"), PLANO("plano"), FAVOR("a favor"), FUERTE("muy fuerte"), SIN_DATOS("sin datos") }
    companion object {
        /** Clasifica una entrada en la dirección dir. minMove y maxMove en velas (ATR). */
        fun classify(dir: Int, mov60: Double?, mov30: Double?, atr: Double, minMove: Double = 1.0, maxMove: Double = 3.0): Cls {
            if (dir == 0 || mov60 == null || mov30 == null || atr <= 1e-9) return Cls.SIN_DATOS
            val m60 = mov60 / atr * dir; val m30 = mov30 / atr * dir
            return when {
                m30 <= -maxMove -> Cls.FUERTE
                m60 <= -minMove -> Cls.REBOTE
                m60 >= minMove -> Cls.FAVOR
                else -> Cls.PLANO
            }
        }
    }
    private class Sh(val t: Long, val dir: Int, val price: Double, val horizonMs: Long, val cls: Int)
    private val pend = ArrayDeque<Sh>()
    private var lastShT = -1_000_000L
    // 0 = reales en rebote (Olymp); 1..3 = sombra de plano / a favor / muy fuerte (con el precio)
    private val c = DoubleArray(4); private val n = DoubleArray(4)

    /** Señal que la regla dejó pasar SIN operar: se sigue en sombra (una cada 10 s como máximo). */
    @Synchronized
    fun shadow(t: Long, dir: Int, price: Double, horizonMs: Long, cls: Cls) {
        val k = when (cls) { Cls.PLANO -> 1; Cls.FAVOR -> 2; Cls.FUERTE -> 3; else -> return }
        if (t - lastShT < 10_000L || price <= 0 || dir == 0) return
        lastShT = t; pend.addLast(Sh(t, dir, price, horizonMs, k))
        while (pend.size > 60) pend.removeFirst()
    }

    @Synchronized
    fun feed(t: Long, price: Double) {
        while (pend.isNotEmpty() && t >= pend.first().t + pend.first().horizonMs) {
            val s = pend.removeFirst()
            if (t - (s.t + s.horizonMs) > 5_000L || price == s.price) continue      // sin precio a tiempo o empate: no cuenta
            n[s.cls] += 1.0; if ((price - s.price) * s.dir > 0) c[s.cls] += 1.0
        }
    }

    /** Operación REAL hecha con la regla (resultado de Olymp). */
    @Synchronized fun real(win: Boolean) { n[0] += 1.0; if (win) c[0] += 1.0 }

    @Synchronized fun stat(k: Int): Pair<Double, Double> = Pair(if (n[k] > 0) c[k] / n[k] else 0.5, n[k])

    @Synchronized
    fun text(): String {
        fun p(k: Int, name: String) = if (n[k] < 1) "$name —" else String.format(Locale.US, "%s %.0f%% de %.0f", name, c[k] / n[k] * 100, n[k])
        return "↩ Rebote medido · " + p(0, "reales") + " · sin operar (sombra): " + p(1, "plano") + " · " + p(2, "a favor") + " · " + p(3, "muy fuerte")
    }

    @Synchronized fun save(): String = (0..3).joinToString(";") { String.format(Locale.US, "%.0f,%.0f", c[it], n[it]) }

    @Synchronized
    fun load(s: String): Boolean = try {
        val q = s.split(";")
        if (q.size != 4) false else { for (i in 0..3) { val (a, b) = q[i].split(",").map { it.toDouble() }; if (b >= a && a >= 0) { c[i] = a; n[i] = b } }; true }
    } catch (e: Exception) { false }
}
