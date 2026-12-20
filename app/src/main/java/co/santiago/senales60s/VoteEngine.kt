package co.santiago.senales60s

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Señales VOTOS V1 · MOTOR DE VOTOS.
 *
 * Cada señal que ya tenía la app vota SUBE (+1), BAJA (−1) o se abstiene (0):
 *  0 motor      → dirección del motor principal
 *  1 zona       → reversa en zona extrema (sobrecompra → BAJA, sobreventa → SUBE)
 *  2 nivel      → rebote en el nivel tocado más cercano (techo → BAJA, piso → SUBE)
 *  3 momentum   → dirección del candidato momentum
 *  4 tendencia  → hacia dónde se movió el precio en los últimos 30 s (si fue más de 0,3 ATR)
 *  5 patrones   → hacia dónde fueron los patrones parecidos de la memoria (si hay ≥ 10)
 *
 * El peso de cada voto se APRENDE en vivo con las muestras del motor (una cada 15 s), por separado a 30 s y a 60 s:
 * peso = ln(aciertos / fallos) de ese voto. Un voto que acierta más del 50 % suma; uno que acierta menos del 50 %
 * pesa negativo (la app aprende a ir en contra de él); uno en 50 % no pesa. Se arranca con una experiencia previa
 * pequeña sacada del historial (equivale a 40 muestras por voto) y lo vivo la va reemplazando.
 * Puntaje = suma de pesos × votos → probabilidad (0–100) de la dirección elegida. Opera solo si supera el umbral.
 */
class VoteEngine {
    companion object {
        val NAMES = arrayOf("Motor", "Zona", "Nivel", "Mom", "Tend", "Patr", "Máq", "RSI", "SAR", "ZZ", "Proy", "Env", "Estr", "Valor")
        const val N = 14
        const val REAL_MIN = 100.0
        private const val PRIOR_N = 40.0
        private const val MAX_N = 3000.0  // V2.2: ≈ 12 horas de muestras (antes 400 ≈ 1 h 40 min)
        private const val W_MAX = 1.2
        /** Acierto previo por voto (30 s, 60 s). La zona en reversa a 30 s: 59 % en 82 operaciones reales. */
        /** V2.5: RSI, SAR y ZigZag arrancan en 50 % (peso 0, "en observación") y solo pesan si aprenden que aciertan. */
        private val SEED30 = doubleArrayOf(0.52, 0.58, 0.52, 0.50, 0.48, 0.51, 0.50, 0.50, 0.50, 0.50, 0.50, 0.50, 0.50, 0.50)
        /**
         * V4.2: lo que la app ya había aprendido en vivo al 10-nov (boleta: Motor 50 %, Zona 49, Nivel 49, Mom 51, Tend 49,
         * Patr 48, Máq 52, RSI 48, SAR 51, ZZ 50, Proy 52). Se carga solo si no hay nada guardado (instalación nueva),
         * para no arrancar de cero. Mismo formato que save().
         */
        const val LEARNED_NOV10 = "500.00,1000.00;490.00,1000.00;490.00,1000.00;510.00,1000.00;490.00,1000.00;480.00,1000.00;520.00,1000.00;" +
            "144.00,300.00;153.00,300.00;150.00,300.00;73.00,140.00|" +
            "20.80,40.00;20.40,40.00;20.80,40.00;20.00,40.00;20.40,40.00;20.40,40.00;20.00,40.00;20.00,40.00;20.00,40.00;20.00,40.00;20.00,40.00"
        private val SEED60 = doubleArrayOf(0.52, 0.51, 0.52, 0.50, 0.51, 0.51, 0.50, 0.50, 0.50, 0.50, 0.50, 0.50, 0.50, 0.50)
    }

    class Decision(val dir: Int, val conf: Double, val votes: IntArray, val weights: DoubleArray, val horizon: Int) {
        /** Probabilidad en escala 0–100 de la dirección elegida. */
        val score: Int get() = (conf * 100).toInt()
        fun contribution(i: Int): Double = weights[i] * votes[i]
    }

    /** [horizonte 0=30 s, 1=60 s][voto] → aciertos / total (incluye la experiencia previa). */
    private val c = Array(2) { DoubleArray(N) }
    private val n = Array(2) { DoubleArray(N) }
    /** V2.0: memoria corta (≈ 25 resultados) para detectar deriva de cada voto. */
    private val sc = Array(2) { DoubleArray(N) }
    private val sn = Array(2) { DoubleArray(N) }
    var learned30 = 0; private set
    var learned60 = 0; private set

    // ---- V5.1 · VOTOS CON RESULTADOS REALES ----
    // Hasta V5.0 cada voto aprendía del precio leído en pantalla (ruidoso) y por eso el veredicto acertaba la dirección
    // solo 49 % en 1.477 operaciones reales; el voto Momentum (seguir el impulso) acertaba 41 %, es decir, convenía ir al
    // revés. Ahora el peso de cada voto sale de si acertó la dirección en operaciones REALES (resultado del saldo de Olymp).
    // Arranque medido con el historial (1–15 nov): cuántas veces cada voto apuntó a donde de verdad fue el precio.
    private val rc = doubleArrayOf(100.0, 100.0, 160.0, 132.0, 278.0, 100.0, 100.0, 100.0, 281.0, 155.0, 100.0, 0.0, 0.0, 0.0)
    private val rn = doubleArrayOf(200.0, 200.0, 300.0, 320.0, 600.0, 200.0, 200.0, 200.0, 600.0, 300.0, 200.0, 0.0, 0.0, 0.0)
    /** Lo enciende el servicio según el interruptor "votosReales" (encendido de fábrica). */
    @Volatile var useReal = false

    /** Aprende de una operación real: truth = +1 si el precio de verdad subió, −1 si bajó. */
    @Synchronized
    fun learnReal(v: IntArray?, truth: Int) {
        if (v == null || truth == 0) return
        for (i in 0 until minOf(N, v.size)) {
            if (v[i] == 0) continue
            if (rn[i] >= MAX_N) { val f = (MAX_N - 1) / rn[i]; rc[i] *= f; rn[i] *= f }
            rn[i] += 1.0; if (v[i] == truth) rc[i] += 1.0
        }
    }

    @Synchronized fun realAcc(i: Int): Double = if (rn[i] > 0) rc[i] / rn[i] else 0.5
    @Synchronized fun realN(i: Int): Double = rn[i]
    @Synchronized fun saveReal(): String = (0 until N).joinToString(";") { String.format(java.util.Locale.US, "%.2f,%.2f", rc[it], rn[it]) }

    @Synchronized
    fun loadReal(s: String): Boolean = try {
        val q = s.split(";")
        if (q.size < 6 || q.size > N) false else { for (i in q.indices) { val (a, b) = q[i].split(",").map { it.toDouble() }; if (b >= a && a >= 0) { rc[i] = a; rn[i] = b } }; true }
    } catch (e: Exception) { false }

    init { reset() }

    @Synchronized
    fun reset() {
        for (i in 0 until N) {
            c[0][i] = SEED30[i] * PRIOR_N; n[0][i] = PRIOR_N
            c[1][i] = SEED60[i] * PRIOR_N; n[1][i] = PRIOR_N
        }
        for (k in 0..1) for (i in 0 until N) { sc[k][i] = 0.0; sn[k][i] = 0.0 }
        learned30 = 0; learned60 = 0
    }

    /** V2.0: ¿el voto está en deriva? (memoria corta claramente por debajo de la larga, con ≥ 10 resultados recientes). */
    @Synchronized
    fun drift(horizonSec: Int, i: Int): Boolean {
        val k = h(horizonSec)
        if (sn[k][i] < 10) return false
        return sc[k][i] / sn[k][i] < c[k][i] / n[k][i] - StrategyBandit.DRIFT_GAP
    }

    private fun h(horizonSec: Int) = if (horizonSec < 60) 0 else 1

    @Synchronized
    fun weight(horizonSec: Int, i: Int): Double {
        // V5.1: con "votos reales", el peso sale del acierto en operaciones reales (≥ 100); si acierta menos de 50 %, pesa al revés.
        if (useReal) return if (rn[i] < REAL_MIN) 0.0 else ln((rc[i] + 1.0) / (rn[i] - rc[i] + 1.0)).coerceIn(-W_MAX, W_MAX)
        val k = h(horizonSec)
        // V2.5: los votos nuevos (RSI, SAR, ZZ) no pesan hasta tener 100 resultados propios.
        if (i >= 7 && n[k][i] < PRIOR_N + 100) return 0.0
        // V2.0: si el voto está en deriva, manda la memoria corta (lo que está pasando ahora).
        val (cc, nn) = if (drift(horizonSec, i)) Pair(sc[k][i], sn[k][i]) else Pair(c[k][i], n[k][i])
        val w = ln((cc + 1.0) / (nn - cc + 1.0))
        return w.coerceIn(-W_MAX, W_MAX)
    }

    /** V2.5: voto nuevo todavía en observación (menos de 100 resultados propios). */
    @Synchronized
    fun observing(horizonSec: Int, i: Int): Boolean = n[h(horizonSec)][i] < PRIOR_N + 100

    @Synchronized
    fun accuracy(horizonSec: Int, i: Int): Double { val k = h(horizonSec); return if (n[k][i] > 0) c[k][i] / n[k][i] else 0.5 }

    /** Votos de este instante. */
    fun votes(motorDir: Int, zone: ZoneRule.Zone, levelDir: Int, momDir: Int, trendDir: Int, patternDir: Int, machineDir: Int = 0,
              rsiDir: Int = 0, sarDir: Int = 0, zzDir: Int = 0, projDir: Int = 0,
              envDir: Int = 0, estrDir: Int = 0, valDir: Int = 0): IntArray =
        intArrayOf(
            motorDir.coerceIn(-1, 1),
            when (zone) { ZoneRule.Zone.SOBRECOMPRA -> -1; ZoneRule.Zone.SOBREVENTA -> 1; else -> 0 },
            levelDir.coerceIn(-1, 1), momDir.coerceIn(-1, 1), trendDir.coerceIn(-1, 1), patternDir.coerceIn(-1, 1),
            machineDir.coerceIn(-1, 1), rsiDir.coerceIn(-1, 1), sarDir.coerceIn(-1, 1), zzDir.coerceIn(-1, 1), projDir.coerceIn(-1, 1),
            envDir.coerceIn(-1, 1), estrDir.coerceIn(-1, 1), valDir.coerceIn(-1, 1)
        )

    @Synchronized
    fun decide(v: IntArray, horizonSec: Int, enabled: BooleanArray? = null): Decision {
        val w = DoubleArray(N) { weight(horizonSec, it) }
        var s = 0.0
        for (i in 0 until N) if (enabled == null || enabled[i]) s += w[i] * v.getOrElse(i) { 0 }
        val pUp = 1.0 / (1.0 + exp(-s))
        val dir = if (abs(s) < 1e-9) 0 else if (s > 0) 1 else -1
        val vv = IntArray(N) { if (enabled == null || enabled[it]) v.getOrElse(it) { 0 } else 0 }
        return Decision(dir, if (dir >= 0) pUp else 1 - pUp, vv, w, horizonSec)
    }

    /** Aprende de una muestra resuelta: outcome = +1 si el precio subió, −1 si bajó. */
    @Synchronized
    fun learn(horizonSec: Int, v: IntArray, outcome: Int) {
        if (outcome == 0) return
        val k = h(horizonSec)
        for (i in 0 until minOf(N, v.size)) {
            if (v[i] == 0) continue
            if (n[k][i] >= MAX_N) { val f = (MAX_N - 1) / n[k][i]; c[k][i] *= f; n[k][i] *= f }
            n[k][i] += 1.0
            if (v[i] == outcome) c[k][i] += 1.0
            sc[k][i] = sc[k][i] * 0.96 + (if (v[i] == outcome) 1.0 else 0.0); sn[k][i] = sn[k][i] * 0.96 + 1.0
        }
        if (k == 0) learned30++ else learned60++
    }

    @Synchronized
    fun save(): String = (0..1).joinToString("|") { k -> (0 until N).joinToString(";") { i -> String.format(java.util.Locale.US, "%.2f,%.2f", c[k][i], n[k][i]) } }

    @Synchronized
    fun load(s: String) {
        try {
            val parts = s.split("|")
            if (parts.size != 2) return
            for (k in 0..1) {
                val items = parts[k].split(";")
                // V1.4: acepta lo guardado por versiones con menos votos (los nuevos arrancan con su experiencia previa).
                if (items.size > N || items.size < 6) return
                for (i in 0 until items.size) {
                    val (a, b) = items[i].split(",").map { it.toDouble() }
                    if (b > 0 && a >= 0 && a <= b) { c[k][i] = a; n[k][i] = b }
                }
            }
        } catch (e: Exception) { }
    }

    /** Una línea por voto: acierto aprendido y peso, para el detalle. */
    fun text(horizonSec: Int): String = if (useReal) (0 until N).joinToString(" · ") { i ->
        if (rn[i] < REAL_MIN) String.format(java.util.Locale.US, "%s 👁 %.0f reales", NAMES[i], rn[i])
        else String.format(java.util.Locale.US, "%s %.0f%% real de %.0f (%+.2f%s)", NAMES[i], realAcc(i) * 100, rn[i], weight(horizonSec, i), if (weight(horizonSec, i) < -0.02) " al revés" else "")
    } else (0 until N).joinToString(" · ") { i ->
        String.format(java.util.Locale.US, "%s %.0f%% (%+.2f)%s%s", NAMES[i], accuracy(horizonSec, i) * 100, weight(horizonSec, i), if (drift(horizonSec, i)) " ⚠deriva" else "",
            if (i >= 7 && observing(horizonSec, i)) " 👁obs" else "")
    }
}
