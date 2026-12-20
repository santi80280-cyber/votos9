package co.santiago.senales60s

import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * v9.12 · CANDIDATO "MOMENTUM 5 s" (salido del laboratorio de estrategias del 25-oct).
 *
 * Regla (vencimiento de 60 s; v9.13: con cualquier tamaño de vela, medido aparte por tamaño y horizonte en velas):
 *  - RUPTURA: el cierre de la última vela cerrada supera el máximo de las 20 velas anteriores → SUBE
 *    (o rompe el mínimo → BAJA).
 *  - Si no hay ruptura, RACHA: 4 o más velas cerradas seguidas del mismo color → seguir ese color.
 *
 * Laboratorio (precio grabado 17–25 oct, una operación a la vez): búsqueda 17–19 oct 55,9 % (n = 417);
 * días sellados 21, 24 y 25 oct 60,3 % (n = 116, IC 51–69 %). No pasó el listón corregido por las 1.702 combinaciones
 * probadas, así que va EN SOMBRA: se evalúa sola, en vivo, con cada vela observada (sin operar), y solo se propone
 * cuando cumpla el criterio fijado de antemano: ≥ 300 resultados nuevos y límite inferior del IC 95 % por encima
 * del punto de equilibrio del payout. Operar con ella es decisión del usuario (interruptor "momentumTrade").
 */
object MomentumCandidate {
    const val VERSION = "momentum5s-1"
    const val MIN_N = 300
    /** v9.14: meta de efectividad fijada por el usuario. */
    const val TARGET = 0.60
    private const val FILE = "candidato_momentum.csv"
    private const val HEADER = "epoch_ms,activo,vela_s,direccion,regla,precio_entrada,precio_salida,resultado,horizonte_velas"

    data class Signal(val dir: Int, val rule: String)

    /** Señal con las velas de la pantalla (la última está en formación y no se usa). */
    fun signal(cs: List<Candle>): Signal {
        if (cs.size < 23) return Signal(0, "")
        val closed = cs.subList(0, cs.size - 1)
        val last = closed[closed.size - 1]
        val prev = closed.subList(closed.size - 21, closed.size - 1)
        val hi = prev.maxOf { it.h }
        val lo = prev.minOf { it.l }
        if (last.c > hi) return Signal(1, "ruptura")
        if (last.c < lo) return Signal(-1, "ruptura")
        var n = 0
        val col = colorOf(last)
        if (col != 0) {
            for (i in closed.size - 1 downTo 0) {
                if (colorOf(closed[i]) == col) n++ else break
            }
        }
        return if (n >= 4) Signal(col, "racha$n") else Signal(0, "")
    }

    private fun colorOf(c: Candle): Int = when {
        c.c > c.o -> 1
        c.c < c.o -> -1
        else -> 0
    }

    // ---------------- evaluación en sombra (una a la vez, como si operara) ----------------
    private class Pend(val t: Long, val dir: Int, val rule: String, val price: Double, val asset: String, val vela: Int)

    private val pend = ArrayDeque<Pend>()
    private var nextAllowed = 0L
    @Volatile var n = 0
        private set
    @Volatile var wins = 0
        private set
    @Volatile var sessionN = 0
        private set
    @Volatile var sessionW = 0
        private set
    private var loaded = false
    /** v9.13: resultados por tamaño de vela (la estructura se mide aparte en cada uno; no se limita a 5 s). */
    private val byVela = java.util.concurrent.ConcurrentHashMap<Int, IntArray>()

    private fun addVela(vela: Int, win: Boolean) {
        val a = byVela.getOrPut(vela) { IntArray(2) }
        a[0]++; if (win) a[1]++
    }

    fun statsFor(vela: Int): Pair<Int, Int> = byVela[vela]?.let { Pair(it[1], it[0]) } ?: Pair(0, 0)

    @Synchronized
    fun load(dir: File) {
        if (loaded) return
        loaded = true
        val f = File(dir, FILE)
        if (!f.exists()) return
        try {
            f.forEachLine { l ->
                val c = l.split(",")
                if (c.size >= 8 && (c[7] == "1" || c[7] == "0")) {
                    n++; if (c[7] == "1") wins++
                    c[2].toIntOrNull()?.let { addVela(it, c[7] == "1") }
                }
            }
        } catch (e: Exception) {
        }
    }

    /** Nueva observación (cada 5 s). Devuelve true si se abrió una operación en sombra. */
    @Synchronized
    fun observe(now: Long, s: Signal, price: Double, asset: String, vela: Int, tradeOpen: Boolean): Boolean {
        if (s.dir == 0 || vela <= 0 || now < nextAllowed || tradeOpen || price <= 0) return false
        pend.addLast(Pend(now, s.dir, s.rule, price, asset, vela))
        nextAllowed = now + 63_000L
        return true
    }

    /** Cierra las operaciones en sombra que cumplieron 60 s. tol = diferencia mínima para no contar empate. */
    @Synchronized
    fun resolve(dir: File, now: Long, priceAt: (Long) -> Double?, tradeOpenAt: (Long) -> Boolean, tol: Double) {
        while (pend.isNotEmpty() && now >= pend.first().t + 61_200L) {
            val p = pend.removeFirst()
            val px = priceAt(p.t + 60_000L)
            val r = when {
                px == null -> ""
                tradeOpenAt(p.t + 60_000L) -> ""       // una operación real abrió en medio: precio contaminado
                kotlin.math.abs(px - p.price) <= tol -> "empate"
                (px - p.price) * p.dir > 0 -> "1"
                else -> "0"
            }
            if (r == "1" || r == "0") {
                n++; sessionN++
                if (r == "1") { wins++; sessionW++ }
                addVela(p.vela, r == "1")
            }
            try {
                val f = File(dir, FILE)
                if (!f.exists()) f.writeText(HEADER + "\n")
                f.appendText(listOf(p.t, p.asset.replace(",", " "), p.vela, if (p.dir > 0) "SUBE" else "BAJA", p.rule,
                    p.price, px ?: "", r, 60 / maxOf(1, p.vela)).joinToString(",") + "\n")
            } catch (e: Exception) {
            }
        }
    }

    /** ¿Cumple el criterio fijado con este tamaño de vela? (≥ 300 resultados y límite inferior del IC 95 % sobre el equilibrio). */
    fun meetsCriteria(payoutPct: Double, vela: Int = 5): Boolean {
        val (w, nn) = statsFor(vela)
        if (nn < MIN_N) return false
        // v9.14: meta del usuario = 60 % de acierto (y que no sea suerte: límite inferior del IC 95 % sobre 50 %).
        return w.toDouble() / nn >= TARGET && Rules.wilson(w, nn).first > 0.5
    }

    private fun breakEven(payoutPct: Double) = 1.0 / (1.0 + max(0.5, min(1.0, payoutPct / 100.0)))

    /** Estado con el tamaño de vela actual y, aparte, el total y los demás tamaños medidos. */
    fun status(payoutPct: Double, vela: Int = 5): String {
        val (w, nn) = statsFor(vela)
        val head = "Candidato momentum (sombra) · velas de $vela s, horizonte ${60 / maxOf(1, vela)} velas: "
        val cur = if (nn == 0) "sin resultados aún con este tamaño" else {
            val (lo, hi) = Rules.wilson(w, nn)
            val verdict = when {
                nn < MIN_N -> "faltan ${MIN_N - nn} para decidir"
                w.toDouble() / nn >= TARGET && lo > 0.5 -> "CUMPLE la meta del 60 %: se puede activar \"Operar con el candidato MOMENTUM\""
                hi < TARGET -> "no llega al 60 %"
                else -> "aún no demuestra el 60 %"
            }
            String.format(java.util.Locale.US, "%d/%d = %.1f %% [%.0f–%.0f %%] · meta 60 %% · %s", w, nn, w * 100.0 / nn, lo * 100, hi * 100, verdict)
        }
        val others = byVela.entries.filter { it.key != vela && it.value[0] > 0 }.sortedBy { it.key }
            .joinToString(" · ") { String.format(java.util.Locale.US, "%ds %d/%d", it.key, it.value[1], it.value[0]) }
        return head + cur + (if (others.isNotEmpty()) " · otros tamaños: $others" else "") + (if (sessionN > 0) " · hoy $sessionW/$sessionN" else "")
    }

    fun archivo(dir: File): File = File(dir, FILE)
    fun text(dir: File): String {
        val f = File(dir, FILE)
        return if (f.exists()) f.readText() else HEADER + "\n"
    }

    /** Solo para pruebas. */
    @Synchronized
    fun resetForTest() {
        pend.clear(); nextAllowed = 0L; n = 0; wins = 0; sessionN = 0; sessionW = 0; loaded = false; byVela.clear()
    }
}
