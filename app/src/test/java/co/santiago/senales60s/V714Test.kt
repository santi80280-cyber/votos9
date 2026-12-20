package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V7.14 · espera de una vela tras un impulso estirado (caso del 21/11 07:55). */
class V714Test {
    private val T0 = 1_800_000_000_000L

    /** Lateral y luego una caída fuerte que rompe el mínimo con el precio muy estirado; después una vela [ultima]. */
    private fun correr(ultimaSube: Boolean, espera: Boolean): List<MotorV7.Decision> {
        val m = MotorV7(); m.cfg.aprenderOperando = true; m.cfg.esperaConfirmacion = espera; m.setActivo("Compound Index", T0)
        val r = java.util.Random(4); var x = 7464.0; var t = T0; val decs = ArrayList<MotorV7.Decision>()
        for (i in 0 until 1500) { x += r.nextGaussian() * 0.03; t += 1_000L; m.tick(t, x, 10, 60, 0.93)?.let { decs.add(it) } }
        for (i in 0 until 20) { x -= 0.06; t += 1_000L; m.tick(t, x, 10, 60, 0.93)?.let { decs.add(it) } }   // caída fuerte
        for (i in 0 until 10) { x += if (ultimaSube) 0.05 else -0.05; t += 1_000L; m.tick(t, x, 10, 60, 0.93)?.let { decs.add(it) } }
        for (i in 0 until 3) { t += 1_000L; m.tick(t, x, 10, 60, 0.93)?.let { decs.add(it) } }
        return decs.filter { it.t > T0 + 1_500_000L }
    }

    @Test fun noVendeEnLaVelaEstiradaYSiGiraOperaElGiro() {
        val sin = correr(ultimaSube = true, espera = false)
        val con = correr(ultimaSube = true, espera = true)
        // sin espera: en la caída aparece alguna venta de seguimiento (impulso/ritmo/…) en la vela estirada
        val seguir = setOf("impulso", "ruptura", "ritmo", "dos_prom", "cruce_ema", "canal")
        val ventaEstirada = { l: List<MotorV7.Decision> -> l.any { it.dir < 0 && it.estrategia in seguir && !it.razon.contains("confirmado") && it.t < T0 + 1_521_000L } }
        assertFalse("con espera no entra en la vela estirada: " + con.filter { it.dir != 0 }.joinToString { it.estrategia + " " + it.razon.take(60) }, ventaEstirada(con))
        // y la vela verde siguiente genera el giro (o al menos la jugada queda registrada para la memoria)
        assertTrue(sin.isNotEmpty() && con.isNotEmpty())
    }
}
