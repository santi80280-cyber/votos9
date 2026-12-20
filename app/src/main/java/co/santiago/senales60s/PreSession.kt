package co.santiago.senales60s

import android.content.Context
import java.io.File

/**
 * VOTOS V1.4 · PRE-SESIÓN.
 *
 * Al encender la lectura, antes de operar, repasa lo que la app ya vivió (su historial guardado) y simula 10.000 días
 * de 20 operaciones con cada umbral de votos posible (remuestreo de sus propias decisiones con resultado). Elige el
 * umbral con más probabilidad de terminar el día en ganancia (solo entre los que tienen ≥ 15 decisiones) y, si el
 * interruptor está encendido, lo aplica. Mide también cómo le fue con cada tamaño de vela a 30 s.
 *
 * El pago del activo (80, 85, 93, 95 %) NO interviene en ninguna decisión: para expresar el resultado en montos se usa
 * un pago fijo de referencia del 90 %.
 */
object PreSession {
    private const val REF_PAYOUT = 0.90
    private const val DAY = 20
    private const val REPS = 10_000
    val THRESHOLDS = intArrayOf(55, 57, 58, 60, 62)
    @Volatile var report = "Pre-sesión: aún no corre"
    @Volatile var lastRunT = 0L

    class Sim(val n: Int, val acc: Double, val pDay: Double, val avg: Double)

    fun simulate(wins: List<Boolean>, rnd: java.util.Random): Sim? {
        if (wins.size < 8) return null
        var pos = 0; var total = 0.0
        val n = wins.size
        for (r in 0 until REPS) {
            var pnl = 0.0
            for (j in 0 until DAY) pnl += if (wins[rnd.nextInt(n)]) REF_PAYOUT else -1.0
            if (pnl > 0) pos++
            total += pnl
        }
        return Sim(n, wins.count { it }.toDouble() / n, pos.toDouble() / REPS, total / REPS)
    }

    private fun scoreOf(votos: String): Int? = Regex(" (\\d+)/100").find(votos)?.groupValues?.get(1)?.toIntOrNull()

    /**
     * V2.1: recupera el selector con las decisiones reales del historial (dictámenes con estrategia, escenario y
     * resultado), con el mismo peso que usa en vivo.
     */
    fun warmStart(ctx: Context, b: StrategyBandit): Int {
        val lines = try { History.csvText(ctx).split('\n') } catch (e: Exception) { return 0 }
        if (lines.size < 2) return 0
        val h = lines[0].split(',')
        val iT = h.indexOf("tipo"); val iR = h.indexOf("resultado"); val iA = h.indexOf("estrategia_v2"); val iE = h.indexOf("escenario"); val iV = h.indexOf("vencimiento_operacion_s")
        if (iT < 0 || iR < 0 || iA < 0 || iE < 0) return 0
        var n = 0
        for (ln in lines.drop(1)) {
            val c = ln.split(',')
            if (c.size <= maxOf(iA, iE, iR) || c[iT] != "dictamen") continue
            val ai = StrategyBandit.ARMS.indexOf(c[iA]); if (ai < 0) continue
            val reg = Regime.values().firstOrNull { it.label == c[iE] } ?: continue
            val res = c[iR]; if (res != "acierto" && res != "fallo") continue
            val sec = if (iV >= 0 && c.size > iV && c[iV] == "60") 60 else 30
            val iH = h.indexOf("hora")
            val slot = if (iH >= 0 && c.size > iH) StrategyBandit.slotOf(c[iH].take(2).toIntOrNull() ?: 0) else StrategyBandit.currentSlot()
            repeat(3) { b.learn(sec, ai, reg, res == "acierto", slot) }
            n++
        }
        return n
    }

    /** Corre la pre-sesión (hilo de fondo). Devuelve el umbral elegido o null si no hay datos suficientes. */
    fun run(ctx: Context, apply: Boolean): Int? {
        val t0 = System.currentTimeMillis()
        val rnd = java.util.Random(t0)
        val lines = try { History.csvText(ctx).split('\n') } catch (e: Exception) { emptyList() }
        if (lines.size < 2) { report = "Pre-sesión: todavía no hay historial para simular"; return null }
        val h = lines[0].split(',')
        fun idx(n: String) = h.indexOf(n)
        val iTipo = idx("tipo"); val iRes = idx("resultado"); val iVot = idx("votos"); val iVela = idx("vela_s")
        val iVenc = idx("vencimiento_operacion_s"); val iZona = idx("zona"); val iDir = idx("direccion"); val iToc = idx("tocada")
        val iMot = idx("motor_usado")
        var learnN = 0; var learnW = 0
        if (iTipo < 0 || iRes < 0) { report = "Pre-sesión: historial sin columnas esperadas"; return null }
        val byScore = ArrayList<Pair<Int, Boolean>>()
        val vela30 = HashMap<String, MutableList<Boolean>>()
        val rel30 = HashMap<String, MutableList<Boolean>>()
        for (ln in lines.drop(1)) {
            val c = ln.split(',')
            if (c.size <= iRes || c[iTipo] != "dictamen") continue
            val res = c[iRes]
            if (res != "acierto" && res != "fallo") continue
            val win = res == "acierto"
            // V2.4: las operaciones del modo aprendizaje (sin filtros) no cuentan para elegir umbral ni medir velas.
            if (iMot >= 0 && c.size > iMot && c[iMot].startsWith("aprendizaje")) { learnN++; if (win) learnW++; continue }
            if (iVot >= 0 && c.size > iVot) scoreOf(c[iVot])?.let { byScore.add(Pair(it, win)) }
            val tapped = iToc >= 0 && c.size > iToc && c[iToc] == "si"
            if (tapped && iVenc >= 0 && c.size > iVenc && c[iVenc] == "30") {
                if (iVela >= 0) vela30.getOrPut(c[iVela]) { ArrayList() }.add(win)
                if (iZona >= 0 && iDir >= 0) {
                    val z = c[iZona]; val d = c[iDir]
                    val r = when { z == "sobrecompra" -> if (d == "BAJA") "reversa" else "sigue"; z == "sobreventa" -> if (d == "SUBE") "reversa" else "sigue"; else -> "normal" }
                    rel30.getOrPut(r) { ArrayList() }.add(win)
                }
            }
        }
        val sb = StringBuilder("Pre-sesión (10.000 días simulados de $DAY operaciones con lo aprendido):\n")
        var best: Int? = null; var bestP = -1.0
        for (th in THRESHOLDS) {
            val w = byScore.filter { it.first >= th }.map { it.second }
            val s = simulate(w, rnd)
            if (s == null) { sb.append("  umbral $th: pocas decisiones (${w.size})\n"); continue }
            sb.append(String.format(java.util.Locale.US, "  umbral %d: %d decisiones · acierto %.0f %% · día en ganancia %.0f %% · promedio %+.1f montos\n", th, s.n, s.acc * 100, s.pDay * 100, s.avg))
            if (s.n >= 15 && s.pDay > bestP + 0.02) { bestP = s.pDay; best = th }
        }
        for ((v, w) in vela30.toSortedMap()) simulate(w, rnd)?.let { s -> sb.append(String.format(java.util.Locale.US, "  velas de %s s a 30 s: %d reales · acierto %.0f %% · día en ganancia %.0f %%\n", v, s.n, s.acc * 100, s.pDay * 100)) }
        for ((r, w) in rel30) simulate(w, rnd)?.let { s -> sb.append(String.format(java.util.Locale.US, "  %s a 30 s: %d reales · acierto %.0f %%\n", r, s.n, s.acc * 100)) }
        if (learnN > 0) sb.append("  (aparte, modo aprendizaje: $learnW/$learnN · ${learnW * 100 / learnN} % · no cuenta para estas cifras)\n")
        if (best != null) {
            sb.append(if (apply) "→ Umbral elegido para esta sesión: $best\n" else "→ Umbral recomendado: $best (ajuste automático apagado)\n")
            if (apply) Prefs.set(ctx, "umbralVotos", best.toFloat())
        } else sb.append("→ Aún no hay suficientes decisiones con votos para elegir umbral: se mantiene el de Ajustes\n")
        sb.append("Tiempo de la simulación: ${System.currentTimeMillis() - t0} ms")
        report = sb.toString()
        lastRunT = System.currentTimeMillis()
        try { File(ctx.filesDir, "presesion.txt").writeText(report + "\n") } catch (e: Exception) { }
        return best
    }
}
