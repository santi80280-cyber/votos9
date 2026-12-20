package co.santiago.senales60s

import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.*

/** Simulación V7.30 sobre precios grabados: mismo motor, con y sin las reglas nuevas. */
class SimV730Test {
    private fun correr(rows: List<Triple<Int, Long, Double>>, criterio: Boolean, ctx: Boolean, freno: Double): String {
        val m = MotorV7(); m.setActivo("Compound Index", 0L)
        m.cfg.aprenderOperando = true; m.cfg.exploracionCriterio = criterio; m.cfg.contextoFiltro = ctx; m.cfg.frenoSesionU = freno
        m.riesgo.cfg.perdidaMaxDia = 1e9; m.riesgo.cfg.opsMaxDia = 100000; m.riesgo.cfg.protegerDesde = 1e9; m.riesgo.cfg.paradaTrasRacha = false
        val dbg = freno > 0 && !criterio; val razones = HashMap<String, Int>()
        var seg = -1; var ops = 0; var w = 0; var id = 1L; var ab: Triple<Long, MotorV7.Decision, Long>? = null; var ent = Double.NaN
        var pnl = 0.0; var pico = 0.0; var dd = 0.0; val rnd = java.util.Random(7); var expl = 0; var explW = 0
        for (r in rows) {
            val (s, t, x) = r
            if (s != seg) { seg = s; ab?.let { m.operacionFallida(it.third) }; ab = null }
            val a = ab
            if (a != null) {
                if (ent.isNaN() && t >= a.first) { ent = x; m.entradaConfirmada(a.third, t, a.second, x) }
                if (!ent.isNaN() && t >= a.first + 30_000L) {
                    val g = if (x == ent) null else sign(x - ent).toInt() == a.second.dir
                    m.resultadoReal(a.third, t, g, true, x, 0.95)
                    if (g != null) { ops++; if (g) w++; pnl += if (g) 0.95 else -1.0; pico = max(pico, pnl); dd = max(dd, pico - pnl)
                        if (a.second.razon.contains("Aprender")) { expl++; if (g) explW++ } }
                    ab = null
                }
            }
            val d = m.tick(t, x, 15, 30, 0.95) ?: continue
            if (dbg && d.dir == 0) { val k = d.razon.take(28); razones[k] = (razones[k] ?: 0) + 1 }
            if (d.dir != 0 && ab == null) { ab = Triple(t + 1200 + rnd.nextInt(600), d, id++); ent = Double.NaN }
        }
        if (dbg) File("/tmp/sim_razones.txt").writeText(razones.entries.sortedByDescending { it.value }.take(15).joinToString("\n") { "${it.value}  ${it.key}" } + "\nfrenoHasta=${m.frenoHasta} pnl=${m.riesgo.pnl}")
        return String.format(Locale.US, "%-32s ops %4d · acierto %5.1f %% · resultado %+7.2f u · peor caída %5.2f u · exploración %d (%.1f %%)",
            "criterio=${if (criterio) "sí" else "no"} contexto=${if (ctx) "sí" else "no"} freno=${if (freno > 0) "-4" else "no"}",
            ops, 100.0 * w / max(1, ops), pnl, dd, expl, 100.0 * explW / max(1, expl))
    }
    @Test fun sim() {
        val cual = File("/tmp/sim_cual.txt").takeIf { it.exists() }?.readText()?.trim() ?: return
        val rows = File("/tmp/serie_$cual.csv").readLines().filter { it.isNotBlank() }.map { val a = it.split(","); Triple(a[0].toInt(), a[1].toLong(), a[2].toDouble()) }
        val sb = StringBuilder("== $cual (${rows.size} precios)\n")
        for (c in listOf(Triple(false, false, 0.0), Triple(true, false, 0.0), Triple(false, true, 0.0), Triple(false, false, 4.0), Triple(true, true, 4.0)))
            { sb.append(correr(rows, c.first, c.second, c.third)).append("\n"); File("/tmp/sim_$cual.txt").writeText(sb.toString()) }
    }
}
