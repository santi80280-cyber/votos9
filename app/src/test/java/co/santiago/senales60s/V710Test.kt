package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V7.10 · dirección por la tendencia de 3 min (reemplaza al filtro del canal MM20). */
class V710Test {
    private val T0 = 1_800_000_000_000L

    private fun correr(deriva: Double, seed: Long): Pair<MotorV7, List<MotorV7.Decision>> {
        val m = MotorV7(); m.cfg.aprenderOperando = true; m.cfg.arranque = false; m.cfg.noForzarEnMixta = false; m.setActivo("Compound Index", T0)
        val r = java.util.Random(seed); var x = 7480.0; var t = T0; val decs = ArrayList<MotorV7.Decision>()
        for (i in 0 until 3000) { x += r.nextGaussian() * 0.05 + deriva; t += 1_000L; m.tick(t, x, 10, 60, 0.93)?.let { decs.add(it)
            // con la tendencia CLARA (≥ 0,5 ATR) jamás opera en contra (salvo el giro tras extremo, V8.2)
            if (it.dir != 0 && m.tendFuerza >= 0.5 && it.estrategia != "giro_extremo") assertEquals("contra tendencia clara: ${it.razon}", m.tendDir, it.dir) } }
        return m to decs
    }

    @Test fun conTendenciaClaraNoOperaEnContra() {
        val (m, up) = correr(+0.01, 11)
        assertEquals(1, m.tendDir); assertTrue(m.tendFuerza >= 0.5)
        val ops = up.filter { it.dir != 0 && it.t > T0 + 300_000L && it.estrategia != "giro_extremo" }
        assertTrue("opera", ops.isNotEmpty())
        assertTrue("subiendo: casi todo compras", ops.count { it.dir < 0 } <= ops.size / 10)
        val (m2, dn) = correr(-0.01, 12)
        assertEquals(-1, m2.tendDir)
        val dOps = dn.filter { it.dir != 0 && it.t > T0 + 300_000L && it.estrategia != "giro_extremo" }
        assertTrue("bajando: casi todo ventas", dOps.count { it.dir > 0 } <= dOps.size / 10)
    }

    @Test fun sinTendenciaOperaAmbosLados() {
        val (_, d) = correr(0.0, 13)
        val ops = d.filter { it.dir != 0 }
        assertTrue(ops.any { it.dir > 0 } && ops.any { it.dir < 0 })
    }
}
