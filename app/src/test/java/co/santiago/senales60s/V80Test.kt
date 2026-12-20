package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V8.0 · esperas con motivo, vencimientos en fantasma y presupuesto de exploración. */
class V80Test {
    private val T0 = 1_800_000_000_000L

    @Test fun registraEsperaYBloqueoConDuracion() {
        val m = MotorV7()
        m.anotarEstado(T0, MotorV7.Decision("ESPERAR", 0, "Sin ventaja todavía", "rango", t = T0))
        m.anotarEstado(T0 + 30_000L, MotorV7.Decision("NO OPERAR", 0, "🛡 Pausa tras 3 pérdidas", "rango", t = T0 + 30_000L))
        m.anotarEstado(T0 + 50_000L, MotorV7.Decision("SUBE", 1, "🧪 Exploración", "rango", t = T0 + 50_000L))
        val l = m.esperasLog.toList()
        assertEquals(2, l.size)
        assertTrue(l[0], l[0].contains(",ESPERA,30,"))
        assertTrue(l[1], l[1].contains(",BLOQUEADO,20,"))
        assertEquals("OPERA", m.estadoCat)
    }

    @Test fun vencimientosEnFantasmaSeMidenALaVez() {
        val h = HorizontesV8(); var t = T0
        h.anotar(t, 1)
        repeat(400) { h.tick(t, 100.0 + (t - T0) / 1000.0, 1_500L); t += 1_000L }   // sube siempre
        for (k in HorizontesV8.HS.indices) { assertEquals(1, h.nS[k]); assertEquals(1, h.gS[k]) }
        val h2 = HorizontesV8(); h2.fromJson(h.toJson()); assertEquals(1, h2.nT[5])
    }

    @Test fun exploracionV8LlegaRapidoYTienePresupuesto() {
        val m = MotorV7(); m.cfg.aprenderOperando = true; m.cfg.exploracionV8 = true; m.cfg.arranque = false; m.cfg.sondeoS = 150
        m.riesgo.cfg.paradaTrasRacha = false
        assertEquals(0.0, m.exploracionNeta(T0), 1e-9)
        var t = T0; var primera = -1L
        while (t < T0 + 20 * 60_000L && primera < 0) {
            val d = m.tick(t, 100.0 + Math.sin((t - T0) / 9_000.0) + (t - T0) / 400_000.0, 15, 30, 0.95)
            if (d != null && d.dir != 0) primera = t - T0
            t += 1_000L
        }
        assertTrue("primera operación a los ${primera / 1000} s", primera in 1..(12 * 60_000L))
    }
}
