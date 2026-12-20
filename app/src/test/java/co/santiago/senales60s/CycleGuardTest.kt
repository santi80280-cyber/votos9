package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CycleGuardTest {
    private val P = 5 * 60_000L

    @Test fun ochoOperacionesPausaCincoYPruebaHastaGanar() {
        val c = CycleGuard()
        var t = 0L
        repeat(7) { assertNull(c.onResult(it % 2 == 0, t, 8, P)); t += 70_000 }
        assertEquals("ciclo 7/8", c.cardText(8))
        val ev = c.onResult(false, t, 8, P)
        assertEquals("ciclo_fin", ev!!.kind)
        assertTrue(c.paused(t + 4 * 60_000L)); assertFalse(c.paused(t + 5 * 60_000L + 1))
        // Prueba perdida → otros 5 min
        t += P + 70_000
        assertEquals("ciclo_prueba_fallida", c.onResult(false, t, 8, P)!!.kind)
        assertTrue(c.paused(t + 60_000L))
        // Otra prueba perdida → otros 5
        t += P + 70_000
        assertEquals("ciclo_prueba_fallida", c.onResult(false, t, 8, P)!!.kind)
        // Gana → sigue normal, ciclo nuevo
        t += P + 70_000
        assertEquals("ciclo_reanuda", c.onResult(true, t, 8, P)!!.kind)
        assertFalse(c.paused(t + 1))
        assertEquals("ciclo 0/8", c.cardText(8))
        assertNull(c.onResult(false, t + 70_000, 8, P))     // una pérdida normal dentro del ciclo no pausa
        assertEquals(2, c.probeFails); assertEquals(1, c.cycles)
    }
}
