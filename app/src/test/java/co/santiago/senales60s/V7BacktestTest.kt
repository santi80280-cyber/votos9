package co.santiago.senales60s

import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.*

/**
 * V7 · BACKTEST WALK-FORWARD sobre la grabación real (/tmp/v6series.csv, 34 h, un precio cada 2 s).
 *  - memoria desde cero (sin la semilla, que se hizo con esta misma grabación: usarla sería ver el futuro);
 *  - cada señal se decide con lo que había antes (el aprendizaje en sombra solo se etiqueta al vencer);
 *  - tramos en orden de tiempo: 50 % solo aprende (no se cuenta), 25 % validación, 25 % prueba;
 *  - latencia de entrada 1,5 s + 0–0,6 s al azar, 3 % de lecturas perdidas, pago 90 %, empates no cuentan;
 *  - una operación abierta a la vez.
 * Escribe el informe en /tmp/v7_backtest.txt. No cambia nada de la app.
 */
class V7BacktestTest {
    class R(var ops: Int = 0, var w: Int = 0, var emp: Int = 0, var pnl: Double = 0.0, var pico: Double = 0.0, var dd: Double = 0.0) {
        fun add(g: Boolean, pay: Double) { ops++; if (g) { w++; pnl += pay } else pnl -= 1.0; pico = max(pico, pnl); dd = max(dd, pico - pnl) }
        override fun toString() = if (ops == 0) "0 ops" else String.format(Locale.US, "%d ops, %d ganadas = %.1f %% (IC95 %.1f–%.1f) · %+.1f u (%+.3f u/op) · caída máx %.1f u · %d empates",
            ops, w, 100.0 * w / ops, wl().first * 100, wl().second * 100, pnl, pnl / ops, dd, emp)
        fun wl(): Pair<Double, Double> { val n = ops.toDouble(); val p = w / n; val z = 1.96; val den = 1 + z * z / n; val c = (p + z * z / (2 * n)) / den
            val h = z * sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / den; return (c - h) to (c + h) }
    }

    private fun rows() = File("/tmp/v6series.csv").takeIf { it.exists() }?.readLines()?.map { it.split(",") }?.map { Triple(it[0].toInt(), it[1].toLong(), it[2].toDouble()) }

    private interface Motor { fun reset(); fun tick(t: Long, x: Double, vela: Int, venc: Int): Pair<Int, Long>?; fun abrio(id: Long, t: Long, x: Double); fun cerro(id: Long, t: Long, g: Boolean?, x: Double) }

    private fun correr(rows: List<Triple<Int, Long, Double>>, vela: Int, venc: Int, mk: () -> Motor): Triple<R, R, R> {
        val mot = mk(); val rnd = java.util.Random(7)
        val val_ = R(); val test = R(); val learn = R()
        var seg = -1; var abierta: Triple<Long, Int, Long>? = null; var entT = 0L; var ent = Double.NaN; var id = 1L
        val n = rows.size
        for ((i, r) in rows.withIndex()) {
            val (s, t, x) = r
            if (s != seg) { mot.reset(); seg = s; abierta = null }
            if (rnd.nextDouble() < 0.03) continue                         // lectura perdida
            val a = abierta
            if (a != null) {
                if (ent.isNaN() && t >= entT) { ent = x; mot.abrio(a.third, t, x) }
                if (!ent.isNaN() && t >= entT + venc * 1000L) {
                    val bucket = if (i < n / 2) learn else if (i < n * 3 / 4) val_ else test
                    if (x == ent) { bucket.emp++; mot.cerro(a.third, t, null, x) } else { val g = sign(x - ent).toInt() == a.second; bucket.add(g, 0.9); mot.cerro(a.third, t, g, x) }
                    abierta = null
                }
            }
            val d = mot.tick(t, x, vela, venc) ?: continue
            if (d.first != 0 && abierta == null) { abierta = Triple(t, d.first, id++); entT = t + 1500 + rnd.nextInt(600); ent = Double.NaN }
        }
        return Triple(learn, val_, test)
    }

    @Test fun backtest() {
        val rows = rows() ?: return
        val sb = StringBuilder()
        sb.append("BACKTEST WALK-FORWARD · ${rows.size} precios (${rows.size * 2 / 3600} h) · pago 90 % (equilibrio 52,6 %) · latencia 1,5–2,1 s · 3 % lecturas perdidas\n")
        sb.append("Tramos: aprendizaje 50 % (no cuenta) · validación 25 % · prueba 25 %. Memoria desde cero en ambos motores.\n\n")
        val tiempos = ArrayList<Long>()
        val bloq = HashMap<String, Int>()
        for ((vela, venc) in listOf(10 to 30, 10 to 60, 15 to 60, 10 to 120, 15 to 120, 5 to 30)) {
            val v66 = correr(rows, vela, venc) { object : Motor {
                val m = MotorV66(null, null).also { it.cfg.confMin = 0.70; it.cfg.nMin = 20; it.cfg.explorar = false }
                override fun reset() = m.reset()
                override fun tick(t: Long, x: Double, vela: Int, venc: Int) = m.tick(t, x, vela, venc, 0.9)?.let { it.dir to 0L }
                override fun abrio(id: Long, t: Long, x: Double) = m.entradaConfirmada(t)
                override fun cerro(id: Long, t: Long, g: Boolean?, x: Double) { if (g != null) m.resultadoReal(t, g, false, 1.0, 0.9) }
            } }
            var m7ref: MotorV7? = null
            val v7 = correr(rows, vela, venc) { object : Motor {
                val m = MotorV7().also { it.setActivo("grabacion", 0L); m7ref = it }
                var d: MotorV7.Decision? = null
                override fun reset() = m.reset()
                override fun tick(t: Long, x: Double, vela: Int, venc: Int): Pair<Int, Long>? { val t0 = System.nanoTime(); val r = m.tick(t, x, vela, venc, 0.9); tiempos.add(System.nanoTime() - t0)
                    if (r != null && r.dir != 0) d = r
                    if (r != null && r.tipo == "NO OPERAR") { val k = r.razon.replace(Regex("[0-9.,+−-]+"), "#").take(50); bloq[k] = (bloq[k] ?: 0) + 1 }
                    return r?.let { it.dir to 0L } }
                override fun abrio(id: Long, t: Long, x: Double) { d?.let { m.entradaConfirmada(id, t, it, x) } }
                override fun cerro(id: Long, t: Long, g: Boolean?, x: Double) { m.resultadoReal(id, t, g, true, x, 0.9); m.revisarPerdidas(t + 400_000L, 0.9) }
            } }
            val m7 = m7ref!!
            sb.append("━━ Velas $vela s · vencimiento $venc s\n")
            sb.append("V6.6 (estricto 70 %/20) · validación: ${v66.second}\n")
            sb.append("V6.6 (estricto 70 %/20) · prueba:     ${v66.third}\n")
            sb.append("V7  (campeón + riesgo) · aprendizaje: ${v7.first}\n")
            sb.append("V7  (campeón + riesgo) · validación: ${v7.second}\n")
            sb.append("V7  (campeón + riesgo) · prueba:     ${v7.third}\n")
            for ((k, h) in m7.selector.total) sb.append(String.format(Locale.US, "   simulado %s%s: %d/%d%s, %+.3f u/op\n", if (k == m7.selector.campeon) "🏆 " else "", m7.selector.nombre(k), h.w, h.ops,
                if (h.ops > 0) String.format(Locale.US, " = %.1f %%", 100.0 * h.w / h.ops) else "", h.evOp))
            if (m7.calB.tot > 0) sb.append(String.format(Locale.US, "   calibración bayes: %.0f resultados · Brier %.4f · log loss %.4f · ECE %.1f puntos\n", m7.calB.tot, m7.calB.brierMedio(), m7.calB.loglossMedio(), m7.calB.ece() * 100))
            m7.logitDe(MotorV7.bucketH(venc))?.let { sb.append(String.format(Locale.US, "   logístico %d s: %.0f etiquetas · acierto prequencial %.1f %% · Brier %.4f\n", MotorV7.bucketH(venc), it.nEval, it.acierto() * 100, it.brierMedio())) }
            sb.append("   pérdidas analizadas: ${m7.perdidas.resumen()}\n")
            sb.append("   bloqueos: " + bloq.entries.sortedByDescending { it.value }.take(6).joinToString(" · ") { "${it.key} ${it.value}" } + "\n"); bloq.clear()
            sb.append("   riesgo (último día): ${m7.riesgo.estado(rows.last().second)}\n\n")
        }
        val ord = tiempos.sorted()
        fun p(q: Double) = ord[((ord.size - 1) * q).roundToInt()] / 1000.0
        sb.append(String.format(Locale.US, "Tiempo del motor V7 por precio (JVM de prueba, no el celular): P50 %.0f µs · P95 %.0f µs · P99 %.0f µs · máx %.0f µs\n", p(0.5), p(0.95), p(0.99), ord.last() / 1000.0))
        File("/tmp/v7_backtest.txt").writeText(sb.toString())
    }
}
