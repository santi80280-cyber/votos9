package co.santiago.senales60s

import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.*

/** Ablación V7.30 / V8: mismo motor sobre precios grabados, quitando un módulo a la vez. */
class AblacionTest {
    class Res(val ops: Int, val w: Int, val pnl: Double, val dd: Double, val primera: Double, val inactivoMax: Double, val horas: Double, val expl: Int, val explW: Int)

    companion object {
        var semilla = 1L
        fun correr(rows: List<Triple<Int, Long, Double>>, ajuste: (MotorV7) -> Unit): Res {
            val m = MotorV7(); m.setActivo("Compound Index", 0L)
            m.cfg.aprenderOperando = true; m.rnd = java.util.Random(semilla)
            m.riesgo.cfg.perdidaMaxDia = 1e9; m.riesgo.cfg.opsMaxDia = 100000; m.riesgo.cfg.protegerDesde = 1e9; m.riesgo.cfg.paradaTrasRacha = false
            ajuste(m)
            var seg = -1; var ops = 0; var w = 0; var id = 1L; var ab: Triple<Long, MotorV7.Decision, Long>? = null; var ent = Double.NaN
            var pnl = 0.0; var pico = 0.0; var dd = 0.0; val rnd = java.util.Random(7); var expl = 0; var explW = 0
            var segIni = 0L; var ultOp = 0L; val primeras = ArrayList<Double>(); var inMax = 0.0; var primeraSeg = true; var horas = 0.0; var tPrev = 0L
            for (r in rows) {
                val (s, t, x) = r
                if (s != seg) { if (seg >= 0) horas += (tPrev - segIni) / 3.6e6
                    seg = s; ab?.let { m.operacionFallida(it.third) }; ab = null; segIni = t; ultOp = t; primeraSeg = true }
                tPrev = t
                val a = ab
                if (a != null) {
                    if (ent.isNaN() && t >= a.first) { ent = x; m.entradaConfirmada(a.third, t, a.second, x) }
                    if (!ent.isNaN() && t >= a.first + 30_000L) {
                        val g = if (x == ent) null else sign(x - ent).toInt() == a.second.dir
                        m.resultadoReal(a.third, t, g, true, x, 0.95)
                        if (g != null) { ops++; if (g) w++; pnl += if (g) 0.95 else -1.0; pico = max(pico, pnl); dd = max(dd, pico - pnl)
                            if (a.second.exploracion || a.second.razon.contains("Aprender") || a.second.razon.contains("Exploración")) { expl++; if (g) explW++ } }
                        ab = null
                    }
                }
                if (ab == null && t - segIni > 300_000L) inMax = max(inMax, (t - ultOp) / 60_000.0)
                val d = m.tick(t, x, 15, 30, 0.95) ?: continue
                if (d.dir != 0 && ab == null) { ab = Triple(t + 1200 + rnd.nextInt(600), d, id++); ent = Double.NaN
                    if (primeraSeg) { primeras.add((t - segIni) / 60_000.0); primeraSeg = false }; ultOp = t }
            }
            horas += (tPrev - segIni) / 3.6e6
            val pr = primeras.sorted()
            return Res(ops, w, pnl, dd, pr.getOrElse(pr.size / 2) { -1.0 }, inMax, horas, expl, explW)
        }
        fun fila(n: String, r: Res) = String.format(Locale.US, "%-34s ops %4d (%4.1f/h) · acierto %5.1f %% · %+7.2f u · caída %5.2f · 1.ª op mediana %4.1f min · máx sin operar %5.1f min · exploración %d (%.1f %%)",
            n, r.ops, r.ops / max(0.01, r.horas), 100.0 * r.w / max(1, r.ops), r.pnl, r.dd, r.primera, r.inactivoMax, r.expl, 100.0 * r.explW / max(1, r.expl))
        fun leer(cual: String) = File("/tmp/serie_$cual.csv").readLines().filter { it.isNotBlank() }.map { val a = it.split(","); Triple(a[0].toInt(), a[1].toLong(), a[2].toDouble()) }
    }

    @Test fun ablacion() {
        val pedido = File("/tmp/abl_cual.txt").takeIf { it.exists() }?.readLines() ?: return
        val cual = pedido[0].trim(); val grupo = pedido.getOrElse(1) { "a" }.trim(); semilla = pedido.getOrElse(2) { "1" }.trim().toLong()
        val rows = leer(cual)
        val confs: List<Pair<String, (MotorV7) -> Unit>> = if (grupo == "a") listOf(
            "V7.30 completo" to { _ -> },
            "sin brújula (ni personalidad)" to { m -> m.cfg.brujula = false },
            "sin personalidad" to { m -> m.brujula.usarPersonalidad = false },
            "sin SAR" to { m -> m.sar.cfg.activo = false },
            "sin detector de cambio" to { m -> m.cfg.detectorCambio = false })
        else if (grupo == "v8") listOf(
            "V7.30 completo" to { _ -> },
            "V8.0" to { m -> m.cfg.exploracionV8 = true; m.cfg.arranque = false; m.consejo.persigueOperable = false; m.cfg.sondeoS = 150 },
            "V8.0 + arranque cuidadoso" to { m -> m.cfg.exploracionV8 = true; m.consejo.persigueOperable = false; m.cfg.sondeoS = 150 },
            "V8.0 sin detector de cambio" to { m -> m.cfg.exploracionV8 = true; m.cfg.arranque = false; m.consejo.persigueOperable = false; m.cfg.sondeoS = 150; m.cfg.detectorCambio = false })
        else if (grupo == "var") {
            val v8: (MotorV7) -> Unit = { m -> m.cfg.exploracionV8 = true; m.cfg.arranque = false; m.consejo.persigueOperable = false; m.cfg.sondeoS = 150 }
            listOf(
            "V8 ocioso≥52 %" to { m -> v8(m); m.cfg.explorarMinOcioso = 0.52 },
            "V8 ocioso≥52 %, presupuesto 2 u" to { m -> v8(m); m.cfg.explorarMinOcioso = 0.52; m.cfg.presupuestoExplorU = 2.0 },
            "V8 solo equilibrio−1 (sin ocioso)" to { m -> v8(m); m.cfg.explorarMinOcioso = 1.0 },
            "V8 ocioso 5 min ≥52 %, pres. 2 u" to { m -> v8(m); m.cfg.explorarMinOcioso = 0.52; m.cfg.presupuestoExplorU = 2.0; m.cfg.explorarTrasS = 300 }) }
        else if (grupo == "rob") {
            val v8: (MotorV7) -> Unit = { m -> m.cfg.exploracionV8 = true; m.cfg.arranque = false; m.consejo.persigueOperable = false; m.cfg.sondeoS = 150; m.cfg.explorarMinOcioso = 1.0 }
            listOf(
            "V8 eq−1 · sep 30 s" to { m -> v8(m); m.cfg.explorarSepS = 30 },
            "V8 eq−1 · sep 60 s" to { m -> v8(m); m.cfg.explorarSepS = 60 },
            "V8 eq−1 · presupuesto 4 u" to { m -> v8(m); m.cfg.presupuestoExplorU = 4.0 },
            "V8 eq−1 · sondeo 120 s" to { m -> v8(m); m.cfg.sondeoS = 120 }) }
        else listOf(
            "sin arranque cuidadoso" to { m -> m.cfg.arranque = false },
            "sin persigue" to { m -> m.consejo.persigueOperable = false },
            "sin protección de lectura" to { m -> m.cfg.proteccionLectura = false },
            "sin freno de sesión" to { m -> m.cfg.frenoSesionU = 0.0 },
            "sin exploración con criterio" to { m -> m.cfg.exploracionCriterio = false })
        val sb = StringBuilder()
        for ((n, f) in confs) { sb.append(fila(n, correr(rows, f))).append("\n"); File("/tmp/abl_${cual}_${grupo}_$semilla.txt").writeText(sb.toString()) }
    }
}
