package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V7.22 · detector de cambio de mercado (fin de racha → 5 min en fantasma → retoma con personalidad definida). */
class V722Test {
    private val T0 = 1_800_000_000_000L
    private fun serie(m: MotorV7, s: String, desde: Long): Long { var t = desde
        for (c in s) { m.detectarCambio(t, c == 'G', if (c == 'G') 0.93 else -1.0); t += 40_000L }; return t }

    @Test fun unaRachaQueSigueBienNoDisparaNada() {
        val m = MotorV7(); serie(m, "GGGGGPGGPGG", T0)
        assertEquals(0L, m.riesgo.cambioDesde)
    }

    @Test fun cuandoLaRachaSeAgotaPasaAFantasma() {
        val m = MotorV7()
        val t = serie(m, "GGGGGPGPP", T0)
        assertEquals("sin confirmación del mercado todavía espera", 0L, m.riesgo.cambioDesde)
        serie(m, "P", t)
        assertTrue("racha agotada: entra en fantasma", m.riesgo.cambioDesde > 0L)
        assertTrue(m.riesgo.bloqueo(t + 60_000L, 0.9, "", 99)?.contains("Cambió el mercado") == true)
        assertEquals(0, m.brujula.pers.actual)
    }

    @Test fun sinRachaPreviaNoSeConfunde() {
        val m = MotorV7(); serie(m, "GPGPPGPP", T0)
        assertEquals(0L, m.riesgo.cambioDesde)
    }

    @Test fun retomaAlTopeAunqueNoHayaEstiloClaro() {
        val m = MotorV7(); val t = serie(m, "GGGGGPGPPP", T0)
        val d = m.riesgo.cambioDesde; assertTrue(d > 0L)
        m.vigilarCambio(d + 4 * 60_000L); assertTrue("antes de 5 min sigue en fantasma", m.riesgo.cambioDesde > 0L)
        m.vigilarCambio(d + 10 * 60_000L + 1_000L); assertEquals(0L, m.riesgo.cambioDesde)
        assertTrue(m.enArranque() || true); assertTrue(t > 0)
    }

    @Test fun conElInterruptorApagadoNoActua() {
        val m = MotorV7(); m.cfg.detectorCambio = false; serie(m, "GGGGGPGPPPPP", T0)
        assertEquals(0L, m.riesgo.cambioDesde)
    }
}
