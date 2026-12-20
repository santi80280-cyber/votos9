package co.santiago.senales60s

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * V4.2 · TÉCNICAS DE LOS VIDEOS, calculadas sobre las velas ya leídas (sin leer la pantalla otra vez, < 1 ms).
 *
 *  1. ENVOLVENTE CON CONFIRMACIÓN ("no entres con la envolvente, entra con la vela de después"):
 *     tras una caída, una vela verde se traga a la roja anterior; se traza la MITAD del cuerpo de la envolvente y solo hay
 *     señal SUBE si la vela siguiente CIERRA por encima de esa mitad (mejor si es chiquita). Si cierra por debajo: no hay
 *     señal. Para BAJA, el espejo.
 *  2. ESTRUCTURA (BOS / CHoCH + retroceso al 50 %): cuando el precio rompe el último máximo de giro (BOS si la estructura ya
 *     era alcista, CHoCH si venía bajista) y después retrocede hasta la mitad del tramo, señal en la dirección de la ruptura.
 *  3. ÁREA DE VALOR (perfil): zona donde el precio pasó el 70 % del tiempo (VAL–VAH) y su nivel más transitado (POC).
 *     Si una vela cerró FUERA y la siguiente cierra otra vez DENTRO ("entras hacia adentro"), señal hacia el POC.
 *     Olymp no da volumen: el perfil se arma con el tiempo que el precio pasó en cada nivel.
 *
 * Solo se usan velas CERRADAS (la última leída está en formación). Todo en unidades de pantalla (más alto = más precio).
 * Estas señales NO deciden por sí solas: entran como votos "en observación" y con marcador propio de resultados reales.
 */
object Tecnicas {
    val NAMES = arrayOf("Envolvente", "Estructura", "Valor")

    data class Result(
        val envDir: Int, val envIdx: Int, val envMid: Double, val envState: String,
        val estrDir: Int, val estrKind: String, val estrMid: Double, val estrLevel: Double,
        val valDir: Int, val vah: Double, val vaL: Double, val poc: Double, val valState: String
    ) {
        val dirs: IntArray get() = intArrayOf(envDir, estrDir, valDir)
        private fun ar(d: Int) = if (d > 0) "▲" else if (d < 0) "▼" else "·"
        val text: String get() = "📚 Envolvente ${ar(envDir)}" + (if (envState.isNotEmpty()) " $envState" else "") +
            " · Estructura ${ar(estrDir)}" + (if (estrKind.isNotEmpty()) " $estrKind" else "") +
            " · Valor ${ar(valDir)}" + (if (valState.isNotEmpty()) " $valState" else "")
    }

    fun analyze(all: List<Candle>, pivots: List<TechAnalysis.Pivot>): Result? {
        val n = all.size - 1               // velas cerradas: 0 … n−1
        if (n < 12) return null
        val cs = all
        val avg = (max(0, n - 20) until n).map { max(cs[it].h - cs[it].l, 1e-9) }.average()

        // ---- 1. Envolvente + confirmación ----
        var envDir = 0; var envIdx = -1; var envMid = Double.NaN; var envState = ""
        run {
            val k = cs[n - 1]; val e = cs[n - 2]; val a = cs[n - 3]
            for (sgn in intArrayOf(1, -1)) {
                val be = (e.c - e.o) * sgn; val ba = (a.c - a.o) * sgn
                if (be <= 0 || ba >= 0) continue
                if (abs(e.c - e.o) < abs(a.c - a.o) || abs(e.c - e.o) < 0.5 * avg) continue
                val back = cs[max(0, n - 8)]
                if ((a.c - back.c) * sgn > -0.5 * avg) continue          // debe venir de un movimiento en contra
                envIdx = n - 2; envMid = (e.o + e.c) / 2
                val conf = (k.c - envMid) * sgn > 0
                val small = abs(k.c - k.o) < 0.5 * abs(e.c - e.o)
                if (conf) { envDir = sgn; envState = if (small) "confirmada (chiquita)" else "confirmada" }
                else envState = "sin confirmar: no hay entrada"
            }
        }

        // ---- 2. Estructura: ruptura del último giro + retroceso al 50 % ----
        var estrDir = 0; var estrKind = ""; var estrMid = Double.NaN; var estrLevel = Double.NaN
        run {
            val hs = pivots.filter { it.high && it.idx < n }; val ls = pivots.filter { !it.high && it.idx < n }
            if (hs.size < 2 || ls.size < 2) return@run
            val h1 = hs.last(); val h0 = hs[hs.size - 2]; val l1 = ls.last(); val l0 = ls[ls.size - 2]
            val upS = h1.price > h0.price && l1.price > l0.price; val dnS = h1.price < h0.price && l1.price < l0.price
            val from = max(h1.idx, l1.idx) + 1
            for (sgn in intArrayOf(1, -1)) {
                val level = if (sgn > 0) h1.price else l1.price
                var brk = -1
                for (i in max(from, n - 36) until n) if ((cs[i].c - level) * sgn > 0 && (i == 0 || (cs[i - 1].c - level) * sgn <= 0)) { brk = i; break }
                if (brk < 0) continue
                val origin = if (sgn > 0) (l1.idx until brk + 1).minOf { cs[it].l } else (h1.idx until brk + 1).maxOf { cs[it].h }
                val ext = if (sgn > 0) (brk until n).maxOf { cs[it].h } else (brk until n).minOf { cs[it].l }
                if (abs(ext - origin) < 2 * avg) continue
                val mid = (ext + origin) / 2
                val kind = (if ((sgn > 0 && upS) || (sgn < 0 && dnS)) "BOS" else if ((sgn > 0 && dnS) || (sgn < 0 && upS)) "CHoCH" else "ruptura") + (if (sgn > 0) "▲" else "▼")
                estrKind = kind; estrMid = mid; estrLevel = level
                val last = cs[n - 1]
                val touched = (brk + 1 until n).any { ((if (sgn > 0) cs[it].l else cs[it].h) - mid) * sgn <= 0 }
                val alive = (last.c - origin) * sgn > 0
                if (touched && alive && (last.c - mid) * sgn <= 0.5 * avg) { estrDir = sgn; estrKind = "$kind retroceso 50 %" }
                else if (!touched) estrKind = "$kind · espero el retroceso"
                break
            }
        }

        // ---- 3. Área de valor por tiempo en precio ----
        var valDir = 0; var vah = Double.NaN; var vaL = Double.NaN; var poc = Double.NaN; var valState = ""
        run {
            val w = (max(0, n - 60) until n).map { cs[it] }
            val lo = w.minOf { it.l }; val hi = w.maxOf { it.h }
            if (hi - lo < 1e-9) return@run
            val bins = 24; val hist = DoubleArray(bins); val bw = (hi - lo) / bins
            for (c in w) {
                val a = ((c.l - lo) / bw).toInt().coerceIn(0, bins - 1); val b = ((c.h - lo) / bw).toInt().coerceIn(0, bins - 1)
                val each = 1.0 / (b - a + 1)
                for (i in a..b) hist[i] += each
            }
            val total = hist.sum()
            var pc = 0; for (i in 1 until bins) if (hist[i] > hist[pc]) pc = i
            var a = pc; var b = pc; var acc = hist[pc]
            while (acc < 0.7 * total && (a > 0 || b < bins - 1)) {
                val la = if (a > 0) hist[a - 1] else -1.0; val lb = if (b < bins - 1) hist[b + 1] else -1.0
                if (la >= lb) { a--; acc += la } else { b++; acc += lb }
            }
            vaL = lo + a * bw; vah = lo + (b + 1) * bw; poc = lo + (pc + 0.5) * bw
            val k = cs[n - 1].c; val p = cs[n - 2].c
            fun side(x: Double) = if (x > vah) 1 else if (x < vaL) -1 else 0
            val sk = side(k); val sp = side(p)
            valState = when { sk > 0 -> "sobre VAH"; sk < 0 -> "bajo VAL"; else -> "dentro" }
            if (sp != 0 && sk == 0) { valDir = -sp; valState = "reingreso → POC" }
        }
        return Result(envDir, envIdx, envMid, envState, estrDir, estrKind, estrMid, estrLevel, valDir, vah, vaL, poc, valState)
    }
}

/**
 * Marcador de cada técnica con RESULTADOS REALES de Olymp (no con el precio leído): cuántas veces "tuvo razón"
 * (operación a favor que ganó, u operación en contra que perdió). Solo cuando una técnica demuestra con ≥ [MIN_N]
 * operaciones reales que acierta ≥ 57 % (o ≤ 43 %, es decir, que conviene ir en su contra) el freno la usa.
 */
class TecStats {
    companion object {
        const val MIN_N = 80.0
        const val HI = 0.57
        const val LO = 0.43
        /** Arranque: operaciones reales del 1 al 10 de noviembre cruzadas con cada técnica (medido fuera de la app). */
        private val SEED_C = doubleArrayOf(26.0, 87.0, 1.0)
        private val SEED_N = doubleArrayOf(64.0, 166.0, 7.0)
    }
    private val c = SEED_C.copyOf()
    private val n = SEED_N.copyOf()

    @Synchronized
    fun learn(tec: IntArray?, dir: Int, win: Boolean) {
        if (tec == null || dir == 0) return
        for (i in 0 until min(3, tec.size)) {
            if (tec[i] == 0) continue
            n[i] += 1.0
            if ((tec[i] == dir) == win) c[i] += 1.0
        }
    }

    @Synchronized fun acc(i: Int): Double = if (n[i] > 0) c[i] / n[i] else 0.5
    @Synchronized fun count(i: Int): Double = n[i]

    /** ¿Alguna técnica YA DEMOSTRADA dice que esta dirección es mala idea? Devuelve el motivo o "". */
    @Synchronized
    fun blocks(tec: IntArray?, dir: Int): String {
        if (tec == null || dir == 0) return ""
        for (i in 0 until min(3, tec.size)) {
            if (tec[i] == 0 || n[i] < MIN_N) continue
            val a = c[i] / n[i]
            if (a >= HI && tec[i] != dir) return "${Tecnicas.NAMES[i]} (acierta ${(a * 100).toInt()} % real) apunta al otro lado"
            if (a <= LO && tec[i] == dir) return "${Tecnicas.NAMES[i]} suele fallar (${(a * 100).toInt()} % real) y apunta a este lado"
        }
        return ""
    }

    @Synchronized
    fun text(): String = "Técnicas con resultados reales: " + (0 until 3).joinToString(" · ") { i ->
        String.format(Locale.US, "%s %.0f%% de %.0f%s", Tecnicas.NAMES[i], acc(i) * 100, n[i], if (n[i] < MIN_N) " (midiendo)" else if (acc(i) >= HI || acc(i) <= LO) " ✓ demostrada" else " (sin ventaja)")
    }

    @Synchronized fun save(): String = (0 until 3).joinToString(";") { String.format(Locale.US, "%.1f,%.1f", c[it], n[it]) }

    @Synchronized
    fun load(s: String): Boolean = try {
        val q = s.split(";")
        if (q.size != 3) false else {
            for (i in 0 until 3) { val (a, b) = q[i].split(",").map { it.toDouble() }; if (b >= a && a >= 0) { c[i] = a; n[i] = b } }
            true
        }
    } catch (e: Exception) { false }
}
