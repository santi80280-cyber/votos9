package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V8.0.1 · freno con cuenta propia (igual que Olymp), detector de cambio menos sensible, vencimientos de las reales. */
class V801Test {
    private fun medianoche(): Long { val c = java.util.Calendar.getInstance(); c.set(2027, 0, 10, 0, 0, 0); c.set(java.util.Calendar.MILLISECOND, 0); return c.timeInMillis }

    @Test fun frenoNoSeConfundeAMedianoche() {
        // Caso real del 28 nov: ganancia previa en el día, sesión que cruza la medianoche, Olymp −2,2 u → NO debe frenar.
        val m = MotorV7(); m.riesgo.cfg.paradaTrasRacha = false; m.riesgo.cfg.rachaMax = 0; m.cfg.detectorCambio = false
        val t0 = medianoche() - 40 * 60_000L
        var t = t0 - 3 * 3_600_000L
        repeat(4) { m.resultadoReal(100L + it, t, true, true, 100.0, 0.95); t += 60_000L }   // sesión anterior del mismo día: +3,8 u
        m.reiniciarFreno()
        t = t0; var id = 1L
        for (c in "GPPPGPGPG") { m.resultadoReal(id++, t, c == 'G', true, 100.0, 0.95); t += 3 * 60_000L }
        m.resultadoReal(id++, medianoche() + 120_000L, false, true, 100.0, 0.95)
        assertEquals(-2.2, m.frenoAcum, 1e-6)
        assertEquals(0L, m.frenoHasta)
    }

    @Test fun frenoCuentaCadaOperacionUnaSolaVez() {
        val m = MotorV7(); m.riesgo.cfg.paradaTrasRacha = false; m.riesgo.cfg.rachaMax = 0; m.cfg.detectorCambio = false
        var t = 1_800_000_000_000L
        repeat(3) { m.resultadoReal(it.toLong(), t, false, true, 100.0, 0.95); m.resultadoReal(it.toLong(), t, false, true, 100.0, 0.95); t += 60_000L }
        assertEquals(-3.0, m.frenoAcum, 1e-9); assertEquals(0L, m.frenoHasta)
        m.resultadoReal(7L, t, false, true, 100.0, 0.95)
        assertTrue(m.frenoHasta >= t + 299_000L); assertEquals(0.0, m.frenoAcum, 1e-9)
    }

    @Test fun detectorExigeDevolver2uY1de4() {
        val m = MotorV7(); var t = 1_800_000_000_000L
        // racha y devuelve solo ~1 u con 2 de 4: antes entraba en fantasma; ahora no
        for (c in "GGGGGPGPP") { m.detectarCambio(t, c == 'G', if (c == 'G') 0.93 else -1.0); t += 40_000L }
        assertEquals(0L, m.riesgo.cambioDesde)
    }

    @Test fun vencimientosDeLasReales() {
        val h = HorizontesV8(); val t0 = 1_800_000_000_000L
        h.anotarReal(t0, 1, 100.0)
        h.tick(t0 + 31_000L, 99.0, 0L)    // a 30 s habría perdido
        h.tick(t0 + 121_000L, 101.0, 0L)  // a 60, 90 y 120 s habría ganado
        assertEquals(0, h.gR[0]); assertEquals(1, h.nR[0])
        assertEquals(1, h.gR[3]); assertEquals(1, h.nR[3])
        val h2 = HorizontesV8(); h2.fromJson(h.toJson()); assertEquals(1, h2.gRT[3])
        assertTrue(h.textoReal().contains("30 s"))
    }
}
