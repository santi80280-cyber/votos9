package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V8.2 · sin exploración forzada y giro tras extremo como jugada principal (también entre velas). */
class V82Test {
    private val T0 = 1_800_000_000_000L

    private fun motor(): MotorV7 { val m = MotorV7(); m.cfg.aprenderOperando = true; m.cfg.arranque = false; m.cfg.sondeo = false
        m.cfg.sinExploracion = true; m.cfg.exploracionV8 = false; m.cfg.detectorCambio = false; m.setActivo("Compound Index", T0); return m }

    @Test fun sinExploracionNoAbreParaProbar() {
        val m = motor(); val r = java.util.Random(5); var x = 7480.0; var t = T0
        val ops = ArrayList<MotorV7.Decision>()
        for (i in 0 until 2400) { x += r.nextGaussian() * 0.05; t += 1_000L; m.tick(t, x, 15, 30, 0.95)?.let { if (it.dir != 0) ops.add(it) } }
        assertTrue("ninguna operación de exploración", ops.none { it.exploracion || it.razon.contains("Exploración") || it.razon.contains("Aprender operando") })
    }

    @Test fun giroEntraTrasExtremoEntreVelas() {
        val m = motor(); val r = java.util.Random(7); var x = 7480.0; var t = T0
        for (i in 0 until 600) { x += r.nextGaussian() * 0.05; t += 1_000L; m.tick(t, x, 15, 30, 0.95) }
        val atr = m.atrMedio; assertTrue(atr > 0)
        m.v81.ultGiroT = 0L
        // subida brusca: 4 ATR en 8 s, sin cierre de vela de por medio garantizado
        var giro: MotorV7.Decision? = null
        for (i in 1..8) { x += atr * 0.5; t += 1_000L; m.tick(t, x, 15, 30, 0.95)?.let { if (it.estrategia == "giro_extremo" && it.dir != 0) giro = giro ?: it } }
        assertNotNull("entra al rebote", giro); assertEquals(-1, giro!!.dir); assertEquals("giro", giro!!.entrada)
    }
}
