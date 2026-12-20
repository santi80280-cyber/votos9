package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalTrackerTest {
    private fun cfg(on: Boolean) = GoalTracker.Cfg(on, 50_000.0, 600_000.0, 150_000.0, 30 * 60_000L, 60 * 60_000L, 150_000.0)

    @Test fun cuentaEnPesosYMetasSinFrenarConElModoApagado() {
        val g = GoalTracker()
        var t = 0L
        g.onResult(true, 0.93, t, cfg(false)); t += 70_000
        assertEquals(46_500.0, g.cycle, 0.01)
        g.onResult(false, 0.93, t, cfg(false)); t += 70_000
        assertEquals(-3_500.0, g.cycle, 0.01)
        var ev: GoalTracker.Event? = null
        repeat(14) { ev = g.onResult(true, 0.93, t, cfg(false)) ?: ev; t += 70_000 }
        assertEquals(1, g.goals)
        assertEquals("meta_alcanzada", ev!!.kind)
        assertFalse("apagado no frena", g.blocked(t, false))
        assertTrue(g.cardText(600_000.0).contains("metas 1"))
    }

    @Test fun modoMetaPausaUnaHoraYLuegoFrenoDefinitivo() {
        val g = GoalTracker()
        var t = 0L
        while (g.goals == 0) { g.onResult(true, 0.95, t, cfg(true)); t += 70_000 }
        assertTrue(g.blocked(t, true))
        assertEquals(GoalTracker.State.PAUSA_META, g.state)
        assertTrue(g.blocked(t + 58 * 60_000L, true))
        t += 61 * 60_000L
        assertFalse("vuelve a operar a la hora", g.blocked(t, true))
        // Pierde 150.000 después de la meta → freno definitivo
        g.onResult(false, 0.95, t, cfg(true)); g.onResult(false, 0.95, t + 70_000, cfg(true))
        val ev = g.onResult(false, 0.95, t + 140_000, cfg(true))
        assertEquals("freno_definitivo", ev!!.kind)
        assertTrue(g.blocked(t + 10 * 3_600_000L, true))
        // Apagar el modo meta lo libera
        assertFalse(g.blocked(t + 10 * 3_600_000L, false))
    }

    @Test fun modoMetaPierde150milParaMediaHora() {
        val g = GoalTracker()
        var t = 0L
        g.onResult(false, 0.93, t, cfg(true)); t += 70_000
        assertNull(g.onResult(false, 0.93, t, cfg(true))); t += 70_000
        val ev = g.onResult(false, 0.93, t, cfg(true))
        assertEquals("pausa_perdida", ev!!.kind)
        assertTrue(g.blocked(t + 29 * 60_000L, true))
        assertFalse(g.blocked(t + 31 * 60_000L, true))
        // Al volver, la pérdida se mide desde ahí: una pérdida más no vuelve a parar.
        assertNull(g.onResult(false, 0.93, t + 32 * 60_000L, cfg(true)))
    }

    @Test fun guardaYRecuperaElConteo() {
        val g = GoalTracker()
        g.onResult(true, 0.93, 0, cfg(false))
        val r = GoalTracker(); r.restore(g.save())
        assertEquals(46_500.0, r.cycle, 0.01)
    }
}
