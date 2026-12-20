package co.santiago.senales60s

import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.*

/** V7.1 · "Aprender operando" en demo sobre la grabación: cuántas operaciones, cada cuánto y con qué acierto. */
class V71AprenderTest {
    @Test fun aprender() {
        val rows = File("/tmp/v6series.csv").takeIf { it.exists() }?.readLines()?.map { it.split(",") } ?: return
        val sb = StringBuilder()
        for ((vela, venc) in listOf(10 to 30, 15 to 30, 10 to 60)) for (rapOn in listOf(false, true)) {
            val m = MotorV7(); m.setActivo("grabacion", 0L)
            m.cfg.aprenderOperando = true; m.cfg.rapida = rapOn
            m.riesgo.cfg.perdidaMaxDia = 60.0; m.riesgo.cfg.opsMaxDia = 300; m.riesgo.cfg.protegerDesde = 1e9; m.riesgo.cfg.pausaMin = 3; m.riesgo.cfg.velasTrasCambio = 1; m.riesgo.cfg.separacionS = 10
            var seg = -1; var ops = 0; var w = 0; var id = 1L; var ab: Triple<Long, MotorV7.Decision, Long>? = null; var ent = Double.NaN
            var ultOp = -1L; var esperaMax = 0L; val esperas = ArrayList<Long>(); val mit = IntArray(4); val rnd = java.util.Random(3); var rach = 0; var rW = 0; var rL = 0; var tras2 = 0; var tras2w = 0
            for ((i, r) in rows.withIndex()) {
                val s = r[0].toInt(); val t = r[1].toLong(); val x = r[2].toDouble()
                if (s != seg) { m.reset(); seg = s; ab?.let { m.operacionFallida(it.third) }; ab = null; ultOp = t }
                val a = ab
                if (a != null) {
                    if (ent.isNaN() && t >= a.first) { ent = x; m.entradaConfirmada(a.third, t, a.second, x) }
                    if (!ent.isNaN() && t >= a.first + venc * 1000L) {
                        val g = if (x == ent) null else sign(x - ent).toInt() == a.second.dir
                        m.resultadoReal(a.third, t, g, true, x, 0.9)
                        if (g != null) { if (rach <= -2) { tras2++; if (g) tras2w++ }; rach = if (g) max(1, rach + 1) else min(-1, rach - 1); rW = max(rW, rach); rL = min(rL, rach); ops++; if (g) w++; val h = if (i < rows.size / 2) 0 else 2; mit[h + 1]++; if (g) mit[h]++ }
                        ab = null
                    }
                }
                val d = m.tick(t, x, vela, venc, 0.9) ?: continue
                if (d.dir != 0 && ab == null) { ab = Triple(t + 1500 + rnd.nextInt(600), d, id++); ent = Double.NaN
                    if (ultOp > 0) { esperas.add(t - ultOp); esperaMax = max(esperaMax, t - ultOp) }; ultOp = t }
            }
            val h = rows.size * 2 / 3600.0; val es = esperas.sorted()
            sb.append(String.format(Locale.US, "[rápida %s] tras 2 pérdidas %d/%d = %.1f %% · racha máx +%d / %d · ", if (rapOn) "SÍ" else "no", tras2w, tras2, 100.0 * tras2w / max(1, tras2), rW, rL))
            sb.append(String.format(Locale.US, "vela %d s / %d s → %d ops (%.1f por hora) · acierto %.1f %% · 1.ª mitad %.1f %% · 2.ª mitad %.1f %% · espera mediana %d s, máx %d s · %.1f u\n",
                vela, venc, ops, ops / h, 100.0 * w / max(1, ops), 100.0 * mit[0] / max(1, mit[1]), 100.0 * mit[2] / max(1, mit[3]), (es.getOrNull(es.size / 2) ?: 0) / 1000, esperaMax / 1000, w * 0.9 - (ops - w)))
        }
        File("/tmp/v71.txt").writeText(sb.toString())
    }
}
