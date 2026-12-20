package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V7.30 · freno de sesión, contexto de entrada. */
class V730Test {
    private val T0 = 1_800_000_000_000L

    @Test fun frenoDeSesionEnMenos4YRetoma() {
        val m = MotorV7(); m.riesgo.cfg.paradaTrasRacha = false
        var t = T0
        repeat(3) { m.resultadoReal(it.toLong(), t, false, true, 100.0, 0.95); t += 60_000L }
        assertEquals(0L, m.frenoHasta)
        m.resultadoReal(9L, t, false, true, 100.0, 0.95)
        assertTrue(m.frenoHasta >= t + 299_000L)
        // vuelve a frenar solo si pierde otras 4 u desde ahí
        m.resultadoReal(10L, t + 400_000L, false, true, 100.0, 0.95)
        assertTrue(m.frenoHasta < t + 400_000L)
    }

    @Test fun contextoDescribeZonaYPrevio() {
        val c = ContextoV7(); val precio: (Long) -> Double? = { tt -> 100.0 + (tt - T0) / 60_000.0 }  // sube 1 por minuto: en 30 s avanza ¼ del rango de 2 min (< 0,3) → quieto
        val t = T0 + 180_000L
        assertEquals("a favor|quieto", c.clave(t, 1, precio))
        assertEquals("en contra|quieto", c.clave(t, -1, precio))
    }

    @Test fun contextoAprendeYMarcaElMalo() {
        val c = ContextoV7(); c.nMin = 4.0
        repeat(6) { c.registrarReal("medio|quieto", T0 + it * 1000L, false) }
        assertTrue(c.malo("medio|quieto", T0 + 10_000L, 0.513))
        assertFalse(c.malo("a favor|quieto", T0 + 10_000L, 0.513))
        val c2 = ContextoV7(); c2.fromJson(c.toJson())
        assertEquals(c.acierto("medio|quieto", T0 + 10_000L).second, c2.acierto("medio|quieto", T0 + 10_000L).second, 1e-9)
    }
}
