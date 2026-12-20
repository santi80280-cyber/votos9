package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V8.1 · entradas: retroceso, no perseguir, giro tras extremo y confianza real. */
class V81Test {
    private val D = MotorV7.Decision("SUBE", 1, "prueba", "rango", estrategia = "impulso", t = 0L, vencS = 120, x = 100.0, atr = 0.4)

    @Test fun confianzaRealAprendeYPersiste() {
        val e = EntradasV81()
        val d = D.copy(entrada = "retroceso", m30 = -0.5)
        repeat(8) { e.confirmada(it.toLong(), d); e.resultado(it.toLong(), 1000L + it, d, it < 6, true, 0.95) }
        val (p, n) = e.confianza("retroceso", -0.5)
        assertTrue("6 de 8 ganadas → sobre 60 %", p > 0.6); assertTrue(n > 7.5)
        assertTrue(e.confianza("inmediata", -0.5).first in 0.45..0.55)
        val e2 = EntradasV81(); e2.fromJson(e.toJson()); assertEquals(p, e2.confianza("retroceso", -0.5).first, 1e-9)
        assertTrue(e.texto().contains("retroceso 6/8"))
        assertEquals(8, e.logs.size)
    }

    @Test fun alternaInmediataYRetroceso() {
        val e = EntradasV81()
        assertFalse(e.turnoRetroceso()); assertTrue(e.turnoRetroceso()); assertFalse(e.turnoRetroceso())
    }

    @Test fun tramos() {
        assertEquals("favor>2", EntradasV81.tramo(2.5)); assertEquals("contra0.3-1", EntradasV81.tramo(-0.5)); assertEquals("quieto", EntradasV81.tramo(0.1))
    }

    @Test fun sinEntradaNoRegistra() {
        val e = EntradasV81(); e.confirmada(1L, D); e.resultado(1L, 10L, D, true, true, 0.95)
        assertEquals(0, e.logs.size)
    }
}
