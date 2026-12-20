package co.santiago.senales60s

import java.util.Locale
import kotlin.math.*

/**
 * V7.7 · PRUEBA RETROSPECTIVA DEL SAR (Implementación 4). Reconstruye CRONOLÓGICAMENTE las decisiones sobre operaciones
 * reales ya ocurridas: cada resultado solo llega al supervisor cuando "vence" (tiempo de decisión + vencimiento), así que
 * ninguna decisión usa información futura. Las operaciones que el SAR habría bloqueado se tratan como virtuales y su
 * resultado (el real que ocurrió) solo llega también al vencer.
 *
 * Limitación declarada: una operación bloqueada no se ejecuta, y su resultado real podría haber sido distinto con otra
 * entrada; aquí se usa el resultado registrado como la mejor aproximación disponible. Tampoco hay precios ni volatilidad
 * en estos datos, así que el detector trabaja solo con resultados, régimen y estrategia (es una cota del efecto real).
 */
object BacktestSAR {
    class Op(val t: Long, val estr: String, val reg: String, val dir: Int, val pago: Double, val gano: Boolean, val ver: Boolean, val p: Double, val sesion: String = "")
    class Res(val n: Int, val ejec: Int, val ganEjec: Int, val evitadasG: Int, val evitadasP: Int, val netoBase: Double, val netoSar: Double,
              val ddBase: Double, val ddSar: Double, val pausas: Int, val segPausa: Double, val bloqRojo: Int, val bloqOtros: Int) {
        fun texto(): String = String.format(Locale.US,
            "operaciones %d · ejecutadas con SAR %d (ganadas %d = %.1f %%) · omitidas %d\n" +
            "ganadoras evitadas %d · perdedoras evitadas %d\n" +
            "neto sin SAR %+.2f u · neto con SAR %+.2f u · diferencia %+.2f u\n" +
            "máxima caída sin SAR %.2f u · con SAR %.2f u\n" +
            "pausas rojas %d (%.0f s) · bloqueos en rojo %d · bloqueos fuera de rojo %d",
            n, ejec, ganEjec, if (ejec > 0) 100.0 * ganEjec / ejec else 0.0, n - ejec, evitadasG, evitadasP,
            netoBase, netoSar, netoSar - netoBase, ddBase, ddSar, pausas, segPausa, bloqRojo, bloqOtros)
    }

    fun correr(ops: List<Op>, vencS: Int = 30, ajustar: (SupervisorSAR.Cfg) -> Unit = {}): Res {
        val sar = SupervisorSAR(); ajustar(sar.cfg)
        class Ev(val tRes: Long, val id: Long, val op: Op, val real: Boolean)
        val cola = ArrayList<Ev>()
        var netoB = 0.0; var netoS = 0.0; var picoB = 0.0; var picoS = 0.0; var ddB = 0.0; var ddS = 0.0
        var ejec = 0; var gEj = 0; var evG = 0; var evP = 0; var bR = 0; var bO = 0; var ultT = 0L
        fun entregar(hasta: Long) {
            cola.sortBy { it.tRes }
            while (cola.isNotEmpty() && cola[0].tRes <= hasta) { val e = cola.removeAt(0)
                if (e.real) sar.resultadoReal(e.id, e.tRes, e.op.gano, e.op.ver, e.op.pago) else sar.resultadoVirtual(e.id, e.tRes, e.op.gano, e.op.pago) }
        }
        for (op in ops.sortedBy { it.t }) {
            if (ultT > 0 && op.t - ultT > 30 * 60_000L) { entregar(Long.MAX_VALUE); sar.reiniciarSesion() }   // sesión nueva
            ultT = op.t
            entregar(op.t)
            sar.observar(op.t, op.reg, 0.0, 1 / (1 + op.pago))
            val v = sar.autorizar(SupervisorSAR.Ctx(op.t, "hist", op.estr, op.reg, "medio", op.dir, vencS, op.p, 0.0, op.pago, 0.0))
            val u = if (op.gano) op.pago else -1.0
            netoB += u; picoB = max(picoB, netoB); ddB = max(ddB, picoB - netoB)
            if (v.autoriza) { ejec++; if (op.gano) gEj++; netoS += u; picoS = max(picoS, netoS); ddS = max(ddS, picoS - netoS) }
            else { if (op.gano) evG++ else evP++; if (v.estado == SupervisorSAR.Estado.ROJO) bR++ else bO++ }
            cola.add(Ev(op.t + vencS * 1000L + 1_500L, v.id, op, v.autoriza))
        }
        entregar(Long.MAX_VALUE)
        return Res(ops.size, ejec, gEj, evG, evP, netoB, netoS, ddB, ddS, sar.pausas, sar.tiempoPausaMs / 1000.0, bR, bO)
    }

    /** CSV: epoch_ms,estr,reg,dir,pay,gano,ver,p,v7,sesion */
    fun leer(csv: String, soloV7: Boolean = false): List<Op> = csv.lineSequence().drop(1).mapNotNull { l ->
        val c = l.split(','); if (c.size < 9) return@mapNotNull null
        if (soloV7 && c[8] != "1") return@mapNotNull null
        try { Op(c[0].toLong(), c[1], c[2], c[3].toInt(), c[4].toDouble(), c[5] == "1", c[6] == "1", c[7].toDouble(), c.getOrElse(9) { "" }) } catch (e: Exception) { null }
    }.toList()
}
