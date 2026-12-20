package co.santiago.senales60s

import org.junit.Test
import java.io.File

/** V6: repetición de la grabación (memoria desde cero, sin semilla) y generación de la semilla histórica. */
class V6Test {
    private fun rows() = File("/tmp/v6series.csv").takeIf { it.exists() }?.readLines()?.map { it.split(",") }

    private fun correr(rows: List<List<String>>, vela: Int, venc: Int, conf: Double, nMin: Int, semilla: String? = null): Pair<MotorV66, String> {
        val m = MotorV66(null, semilla); m.cfg.confMin = conf; m.cfg.nMin = nMin
        var seg = -1; var ops = 0; var w = 0; var n = 0
        val abiertas = ArrayList<Triple<Long, Int, Double>>()
        val porEstr = HashMap<String, IntArray>()
        val ests = HashMap<Long, String>()
        for (r in rows) {
            val s = r[0].toInt(); val t = r[1].toLong(); val x = r[2].toDouble()
            if (s != seg) { m.reset(); seg = s; abiertas.clear() }
            val it = abiertas.iterator()
            while (it.hasNext()) { val o = it.next(); if (t >= o.first + venc * 1000L) {
                if (x != o.third) { n++; val g = Math.signum(x - o.third).toInt() == o.second; if (g) w++; m.resultadoReal(t, g, false, 1.0, 0.9)
                    val e = ests[o.first] ?: "?"; val a = porEstr.getOrPut(e) { IntArray(2) }; a[1]++; if (g) a[0]++ }
                it.remove() } }
            val d = m.tick(t, x, vela, venc, 0.90) ?: continue
            if (d.dir != 0 && abiertas.isEmpty()) { ops++; abiertas.add(Triple(t + 2000, d.dir, x)); ests[t + 2000] = d.estrategia; m.entradaConfirmada(t) }
        }
        val horas = rows.size * 2 / 3600.0
        return m to String.format(java.util.Locale.US, "vela=%d venc=%d conf=%.0f nMin=%d → %d ops (%.1f/h) acierto %d/%d = %.1f %% · %s", vela, venc, conf * 100, nMin, ops, ops / horas, w, n, if (n > 0) w * 100.0 / n else 0.0,
            porEstr.entries.joinToString { "${it.key} ${it.value[0]}/${it.value[1]}" })
    }

    @Test fun replay() {
        val rows = rows() ?: return
        val sb = StringBuilder()
        for ((vela, venc) in listOf(5 to 15, 5 to 30, 10 to 30, 10 to 60, 10 to 120, 15 to 60, 15 to 120))
            for ((c, nm) in listOf(0.60 to 12, 0.70 to 20)) sb.append(correr(rows, vela, venc, c, nm).second).append('\n')
        File("/tmp/v6replay.txt").writeText(sb.toString())
    }

    @Test fun semilla() {
        val rows = rows() ?: return
        val partes = ArrayList<String>()
        for (vela in listOf(5, 10, 15, 30)) { val js = correr(rows, vela, 60, 0.99, 9999).first.memJson(); if (js.length > 2) partes.add(js.substring(1, js.length - 1)) }
        File("/tmp/v6_semilla.json").writeText("{" + partes.joinToString(",") + "}")
    }
}
