package co.santiago.senales60s

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * VOTOS V2.0 · ESCENARIO DEL MERCADO.
 * TRANQUILO: movimiento normal o bajo · TENDENCIA: el precio avanza en una sola dirección (eficiencia ≥ 0,45 en 2 min) ·
 * VAIVÉN: va y vuelve con más movimiento de lo normal (eficiencia < 0,20 y volatilidad ≥ 1,2× la de 15 min) ·
 * BRUSCO: hubo un salto ≥ umbral de salto (3 ATR) hace poco.
 */
enum class Regime(val label: String) { TRANQUILO("tranquilo"), TENDENCIA("tendencia"), VAIVEN("vaivén"), BRUSCO("brusco") }

/**
 * VOTOS V2.0 · SELECTOR DE ESTRATEGIAS QUE APRENDE SOLO (bandido multibrazo con muestreo de Thompson).
 *
 * Varias estrategias corren SIEMPRE en sombra (con las muestras del motor, una cada 15 s): cada una dice qué haría y
 * el resultado a 30 y a 60 s se anota por escenario. Cada estrategia tiene DOS MEMORIAS: larga (≈ 3.000 resultados desde V2.2) y
 * corta (≈ 25). Si la corta cae claramente por debajo de la larga, la estrategia queda "en deriva" y no opera hasta
 * recuperarse (así nunca deja de aprender, pero olvida a tiempo un mercado que cambió).
 *
 * En cada oportunidad, entre las estrategias que quieren operar, se sortea su acierto según lo que se sabe de ella
 * (Beta) y se elige la mejor. Opera solo si ese acierto sorteado supera el acierto mínimo de Ajustes. Así reparte las
 * operaciones hacia la que mejor está funcionando hoy, en este escenario, sin dejar de probar las demás.
 */
class StrategyBandit {
    companion object {
        val ARMS = arrayOf("votos55", "votos58", "reversa", "filtros", "maquina", "racha", "ritmo")
        val ARM_LABEL = arrayOf("Votos 55", "Votos 58", "Reversa", "Filtros 60s", "Máquina", "Racha fantasma", "Ritmo")
        const val N = 7
        /** V2.2: memoria larga de ≈ 3.000 resultados (≈ 12 horas de muestras): una mañana mala ya no borra lo de la noche. */
        private const val LONG_DECAY = 0.99967
        /** V2.2: franjas horarias (índices 5..8 de la memoria): madrugada 0–6, mañana 6–12, tarde 12–18, noche 18–24. */
        val SLOTS = arrayOf("madrugada", "mañana", "tarde", "noche")
        const val SLOT_MIN_N = 15.0
        fun slotOf(hour: Int) = (hour.coerceIn(0, 23)) / 6
        fun currentSlot(): Int = slotOf(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY))
        private const val SHORT_DECAY = 0.96    // ≈ 25 resultados
        const val DRIFT_GAP = 0.12
        const val MIN_REGIME_N = 15.0
        const val CONFIRM_N = 170.0
        /** Experiencia previa por estrategia (acierto, resultados), sacada del historial real a 30 s. */
        private val PRIOR = arrayOf(doubleArrayOf(0.54, 20.0), doubleArrayOf(0.60, 16.0), doubleArrayOf(0.56, 20.0), doubleArrayOf(0.53, 20.0), doubleArrayOf(0.50, 10.0), doubleArrayOf(0.52, 10.0), doubleArrayOf(0.50, 10.0))
        private const val M = 9
    }

    private class Mem { var c = 0.0; var n = 0.0 }

    /** [horizonte 0=30 s,1=60 s][estrategia][escenario 0..3, 4=todos, 5..8=franja horaria] → memoria larga y corta. */
    private val lng = Array(2) { Array(N) { Array(M) { Mem() } } }
    private val sht = Array(2) { Array(N) { Array(M) { Mem() } } }
    private val rnd = java.util.Random()
    var learned = 0; private set

    init { reset() }

    @Synchronized
    fun reset() {
        for (h in 0..1) for (a in 0 until N) for (r in 0 until M) {
            lng[h][a][r].c = 0.0; lng[h][a][r].n = 0.0; sht[h][a][r].c = 0.0; sht[h][a][r].n = 0.0
        }
        for (h in 0..1) for (a in 0 until N) { lng[h][a][4].c = PRIOR[a][0] * PRIOR[a][1]; lng[h][a][4].n = PRIOR[a][1] }
        learned = 0
    }

    private fun hi(sec: Int) = if (sec < 60) 0 else 1

    /** Resultado en sombra de una estrategia. */
    @Synchronized
    fun learn(sec: Int, arm: Int, regime: Regime, win: Boolean, slot: Int = currentSlot()) {
        val h = hi(sec)
        for (r in intArrayOf(regime.ordinal, 4, 5 + slot.coerceIn(0, 3))) {
            val l = lng[h][arm][r]; l.c = l.c * LONG_DECAY + (if (win) 1.0 else 0.0); l.n = l.n * LONG_DECAY + 1.0
            val s = sht[h][arm][r]; s.c = s.c * SHORT_DECAY + (if (win) 1.0 else 0.0); s.n = s.n * SHORT_DECAY + 1.0
        }
        learned++
    }

    class Stat(val acc: Double, val n: Double, val shortAcc: Double, val shortN: Double, val lo: Double, val hi: Double, val drift: Boolean, val regimeData: Boolean)

    @Synchronized
    fun stat(sec: Int, arm: Int, regime: Regime): Stat {
        val h = hi(sec)
        val rm = lng[h][arm][regime.ordinal]
        val useR = rm.n >= MIN_REGIME_N
        val l = if (useR) rm else lng[h][arm][4]
        val s = if (useR) sht[h][arm][regime.ordinal] else sht[h][arm][4]
        val acc = if (l.n > 0) l.c / l.n else 0.5
        val sAcc = if (s.n > 0) s.c / s.n else acc
        val drift = s.n >= 10 && sAcc < acc - DRIFT_GAP
        val (lo, up) = Rules.wilson(l.c.toInt(), l.n.toInt().coerceAtLeast(1))
        return Stat(acc, l.n, sAcc, s.n, lo, up, drift, useR)
    }

    /** V2.2: (acierto, resultados) de la estrategia en una franja horaria. */
    @Synchronized
    fun slotStat(sec: Int, arm: Int, slot: Int): Pair<Double, Double> {
        val m = lng[hi(sec)][arm][5 + slot.coerceIn(0, 3)]
        return Pair(if (m.n > 0) m.c / m.n else 0.5, m.n)
    }

    /** V2.2: sin ventaja medida en esta franja (≥ 15 resultados y acierto < 50 %) → la estrategia espera. */
    fun slotBlocked(sec: Int, arm: Int, slot: Int): Boolean { val (a, n) = slotStat(sec, arm, slot); return n >= SLOT_MIN_N && a < 0.5 }

    class Pick(val arm: Int, val dir: Int, val sampled: Double, val stat: Stat, val leader: Boolean = false)

    /**
     * V2.4 · ESTRATEGIA LÍDER: la que mejor está funcionando ahora (franja horaria si tiene ≥ 15 resultados; si no,
     * el escenario o el total), entre las que tienen ≥ 20 resultados, no están en deriva ni en pausa por franja.
     */
    @Synchronized
    fun leader(sec: Int, regime: Regime, enabled: BooleanArray): Int {
        var best = -1; var bestAcc = 0.0
        val slot = currentSlot()
        for (a in 0 until N) {
            if (!enabled.getOrElse(a) { true }) continue
            val st = stat(sec, a, regime)
            if (st.n < 20 || st.drift || slotBlocked(sec, a, slot)) continue
            val (sa, sn) = slotStat(sec, a, slot)
            val acc = if (sn >= SLOT_MIN_N) (sa + st.acc) / 2 else st.acc
            if (acc > bestAcc) { bestAcc = acc; best = a }
        }
        return best
    }

    /** V2.5: acierto medido de la líder (el mismo que usa para elegirla). */
    @Synchronized
    fun leaderAcc(sec: Int, regime: Regime, arm: Int): Double {
        val st = stat(sec, arm, regime)
        val (sa, sn) = slotStat(sec, arm, currentSlot())
        return if (sn >= SLOT_MIN_N) (sa + st.acc) / 2 else st.acc
    }

    /** V2.5: (acierto, resultados) de todas las estrategias juntas en una franja horaria. */
    @Synchronized
    fun slotPooled(sec: Int, slot: Int): Pair<Double, Double> {
        var c = 0.0; var n = 0.0
        for (a in 0 until N) { val m = lng[hi(sec)][a][5 + slot.coerceIn(0, 3)]; c += m.c; n += m.n }
        return Pair(if (n > 0) c / n else 0.5, n)
    }

    /**
     * V2.5 · FRANJA DÉBIL: con ≥ 60 resultados en la franja, las estrategias juntas aciertan menos de 52 %.
     * Ahí solo opera la líder y con semáforo V en verde (≥ 55 %); las demás siguen midiéndose en sombra.
     */
    fun weakSlot(sec: Int, slot: Int = currentSlot()): Boolean { val (a, n) = slotPooled(sec, slot); return n >= 60 && a < 0.52 }

    /** signals[a] = dirección que propone la estrategia a (0 = no quiere operar). */
    @Synchronized
    fun choose(sec: Int, regime: Regime, signals: IntArray, enabled: BooleanArray, explore: Double = 0.2): Pick? {
        // V2.4: si la líder quiere operar, la elige la mayoría de las veces (1 − exploración) con su acierto medido;
        // el resto de las veces sortea entre las demás para seguir comprobándolas.
        val lead = leader(sec, regime, enabled)
        if (lead >= 0 && signals.getOrElse(lead) { 0 } != 0 && rnd.nextDouble() >= explore) {
            val st = stat(sec, lead, regime)
            return Pick(lead, signals[lead], st.acc, st, true)
        }
        val exploring = lead >= 0 && signals.getOrElse(lead) { 0 } != 0
        var best: Pick? = null
        for (a in 0 until N) {
            if (!enabled.getOrElse(a) { true } || signals.getOrElse(a) { 0 } == 0) continue
            if (exploring && a == lead) continue
            val st = stat(sec, a, regime)
            if (st.drift) continue
            if (slotBlocked(sec, a, currentSlot())) continue
            val c = st.acc * st.n; val f = st.n - c
            val x = beta(c + 1.0, f + 1.0)
            if (best == null || x > best.sampled) best = Pick(a, signals[a], x, st)
        }
        // V2.7: si tocaba explorar pero ninguna otra estrategia quiere operar, se usa la líder (antes no operaba nada).
        if (best == null && exploring) { val st = stat(sec, lead, regime); return Pick(lead, signals[lead], st.acc, st, true) }
        return best
    }

    /**
     * V2.7 · MODO ACTIVO: opera seguido (como el aprendizaje) pero solo con lo que ya demostró funcionar en el
     * escenario actual. En brusco: solo la mejor estrategia de ese escenario (≥ 20 resultados y ≥ 55 %).
     * En tranquilo, vaivén o tendencia: cualquiera con ≥ 20 resultados en el escenario y ≥ 53 %, sin deriva;
     * la mejor de ellas se usa la mayoría de las veces y las demás se siguen comprobando.
     * Simulado sin mirar el futuro sobre el 2 y 3-nov: 205 operaciones, 51,7 %, −0,4 montos frente a 847 y −38,3.
     */
    @Synchronized
    fun chooseActive(sec: Int, regime: Regime, signals: IntArray, enabled: BooleanArray, explore: Double = 0.2,
                     minCalm: Double = 0.53, minRough: Double = 0.55, ds: DictStats? = null): Pick? {
        val minAcc = if (regime == Regime.BRUSCO) minRough else minCalm
        var bestArm = -1; var bestAcc = 0.0
        val ok = ArrayList<Int>()
        val sts = HashMap<Int, Stat>()
        // V2.8: con tabla de dictámenes, el acierto y el conteo salen de ahí (lo que se simuló); si no, del selector.
        fun accN(a: Int): Pair<Double, Double>? {
            if (ds != null) { val (ac, nn) = ds.stat(a, regime); return if (nn >= 20) Pair(ac, nn) else null }
            val st = stat(sec, a, regime); return if (!st.regimeData || st.n < 20 || st.drift) null else Pair(st.acc, st.n)
        }
        for (a in 0 until N) {
            if (!enabled.getOrElse(a) { true }) continue
            val (acc, _) = accN(a) ?: continue
            if (acc < minAcc) continue
            val nn = accN(a)!!.second
            val (lo, up) = Rules.wilson((acc * nn).toInt(), nn.toInt().coerceAtLeast(1))
            val st = Stat(acc, nn, acc, 0.0, lo, up, false, true)
            if (st.acc > bestAcc) { bestAcc = st.acc; bestArm = a }
            if (signals.getOrElse(a) { 0 } != 0) ok.add(a)
            sts[a] = st
        }
        if (regime == Regime.BRUSCO) {
            if (bestArm < 0 || signals.getOrElse(bestArm) { 0 } == 0) return null
            val st = sts[bestArm]!!; return Pick(bestArm, signals[bestArm], st.acc, st, true)
        }
        if (ok.isEmpty()) return null
        if (bestArm in ok && rnd.nextDouble() >= explore) { val st = sts[bestArm]!!; return Pick(bestArm, signals[bestArm], st.acc, st, true) }
        var best: Pick? = null
        for (a in ok) {
            val st = sts[a]!!; val c = st.acc * st.n
            val x = beta(c + 1.0, st.n - c + 1.0)
            if (best == null || x > best.sampled) best = Pick(a, signals[a], x, st, a == bestArm)
        }
        return best
    }

    /** V2.7: mejor estrategia del escenario (para el filtro "brusco → solo líder" del modo normal). */
    @Synchronized
    fun regimeBest(sec: Int, regime: Regime, enabled: BooleanArray): Pair<Int, Double> {
        var bestArm = -1; var bestAcc = 0.0
        for (a in 0 until N) {
            if (!enabled.getOrElse(a) { true }) continue
            val st = stat(sec, a, regime)
            if (!st.regimeData || st.n < 20 || st.drift) continue
            if (st.acc > bestAcc) { bestAcc = st.acc; bestArm = a }
        }
        return Pair(bestArm, bestAcc)
    }

    /** V2.3 · modo aprendizaje: elige igual por sorteo, pero sin descartar por deriva, franja ni acierto mínimo. */
    @Synchronized
    fun chooseAny(sec: Int, regime: Regime, signals: IntArray, enabled: BooleanArray, lowPriority: BooleanArray? = null): Pick? {
        var best: Pick? = null
        for (a in 0 until N) {
            if (!enabled.getOrElse(a) { true } || signals.getOrElse(a) { 0 } == 0) continue
            val st = stat(sec, a, regime)
            val c = st.acc * st.n
            // V3.0: las de baja prioridad (acierto real < 50 % en el escenario) se sortean con un 15 % menos: salen menos, no desaparecen.
            val x = beta(c + 1.0, st.n - c + 1.0) * (if (lowPriority?.getOrElse(a) { false } == true) 0.85 else 1.0)
            if (best == null || x > best.sampled) best = Pick(a, signals[a], x, st)
        }
        return best
    }

    // --- muestreo Beta (con dos Gamma; Marsaglia–Tsang) ---
    private fun gamma(k: Double): Double {
        if (k < 1.0) return gamma(k + 1.0) * Math.pow(rnd.nextDouble(), 1.0 / k)
        val d = k - 1.0 / 3.0; val c = 1.0 / sqrt(9.0 * d)
        while (true) {
            var x: Double; var v: Double
            do { x = rnd.nextGaussian(); v = 1.0 + c * x } while (v <= 0)
            v = v * v * v
            val u = rnd.nextDouble()
            if (u < 1 - 0.0331 * x * x * x * x) return d * v
            if (ln(u) < 0.5 * x * x + d * (1 - v + ln(v))) return d * v
        }
    }
    private fun beta(a: Double, b: Double): Double { val x = gamma(a); val y = gamma(b); return x / (x + y) }

    /** V2.1: ¿sigue solo con la experiencia previa? (nada aprendido todavía). */
    @Synchronized
    fun isPrior(): Boolean {
        for (h in 0..1) for (a in 0 until N) if (kotlin.math.abs(lng[h][a][4].n - PRIOR[a][1]) > 0.5 || lng[h][a][0].n + lng[h][a][1].n + lng[h][a][2].n + lng[h][a][3].n + lng[h][a][5].n + lng[h][a][6].n + lng[h][a][7].n + lng[h][a][8].n > 0.5) return false
        return true
    }

    @Synchronized
    fun save(): String {
        val sb = StringBuilder()
        sb.append("v25;")
        for (h in 0..1) for (a in 0 until N) for (r in 0 until M) {
            val l = lng[h][a][r]; val s = sht[h][a][r]
            sb.append(String.format(java.util.Locale.US, "%.3f,%.3f,%.3f,%.3f;", l.c, l.n, s.c, s.n))
        }
        return sb.toString()
    }

    @Synchronized
    fun load(str: String) {
        try {
            var it = str.split(";").filter { it.isNotBlank() }
            // V2.2: formato nuevo (6 estrategias × 9 memorias) o el de la V2.0/2.1 (5 × 5), que se conserva.
            // V2.6: "v25" = 7 estrategias (con Ritmo); "v22" = 6 (la nueva arranca con su experiencia previa).
            val (na, nm) = when (it.firstOrNull()) {
                "v25" -> { it = it.drop(1); Pair(N, M) }
                "v22" -> { it = it.drop(1); Pair(6, M) }
                else -> Pair(5, 5)
            }
            if (it.size != 2 * na * nm) return
            var i = 0
            for (h in 0..1) for (a in 0 until na) for (r in 0 until nm) {
                val v = it[i++].split(",").map { x -> x.toDouble() }
                lng[h][a][r].c = v[0]; lng[h][a][r].n = v[1]; sht[h][a][r].c = v[2]; sht[h][a][r].n = v[3]
            }
        } catch (e: Exception) { }
    }

    /** Resumen por estrategia para el detalle y la boleta. */
    fun text(sec: Int, regime: Regime): String = (0 until N).joinToString(" · ") { a ->
        val s = stat(sec, a, regime)
        String.format(java.util.Locale.US, "%s %.0f%% (%.0f%s)%s%s", ARM_LABEL[a], s.acc * 100, s.n, if (s.regimeData) " en ${regime.label}" else "", if (s.drift) " ⚠deriva" else "",
            if (slotBlocked(sec, a, currentSlot())) " ⏸franja" else "")
    }
}
