package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V7.29 · protección de lectura del motor. */
class V729Test {
    private val T0 = 1_800_000_000_000L

    @Test fun cuentaLosPreciosDelUltimoMinuto() {
        val m = MotorV7(); var t = T0
        repeat(120) { m.tick(t, 100.0 + it * 0.01, 5, 30, 0.9); t += 2_000L }
        assertEquals(31, m.preciosUltimoMinuto(t - 2_000L))   // 60 s inclusive con un precio cada 2 s
    }

    @Test fun trasUnHuecoNoOperaUnosSegundos() {
        val m = MotorV7(); var t = T0
        repeat(400) { m.tick(t, 100.0 + Math.sin(it / 7.0), 5, 30, 0.9); t += 1_000L }
        t += 8_000L   // hueco de 8 s sin precio
        val d = m.tick(t, 100.5, 5, 30, 0.9)
        if (d != null) assertTrue(d.razon, d.dir == 0)
        m.cfg.proteccionLectura = false
        assertFalse(m.cfg.proteccionLectura)
    }
}
