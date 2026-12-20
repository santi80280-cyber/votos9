package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V51Test {
    @Test fun arranqueConResultadosReales_MomentumPesaAlReves() {
        val e = VoteEngine(); e.useReal = true
        assertTrue("Momentum al revés", e.weight(30, 3) < -0.2)        // 41 % real → conviene ir contra el impulso
        assertTrue("Tendencia al revés", e.weight(30, 4) < -0.05)
        assertTrue("Nivel a favor", e.weight(30, 2) > 0.05)
        assertEquals(0.0, e.weight(30, 11), 1e-9)                       // técnicas nuevas: sin 100 reales no pesan
        // Con impulso y tendencia hacia arriba, el veredicto ahora apunta hacia ABAJO.
        val d = e.decide(e.votes(0, ZoneRule.Zone.NORMAL, 0, 1, 1, 0), 30)
        assertEquals(-1, d.dir)
        assertTrue(e.text(30).contains("al revés"))
    }

    @Test fun aprendeDeOperacionesReales() {
        val e = VoteEngine(); e.useReal = true
        val v = IntArray(VoteEngine.N); v[11] = 1                       // Envolvente apunta SUBE
        repeat(99) { e.learnReal(v, 1) }
        assertEquals(0.0, e.weight(30, 11), 1e-9)
        e.learnReal(v, 1)
        assertTrue(e.weight(30, 11) > 0.5)                              // 100 reales acertando: ya pesa
        val f = VoteEngine(); assertTrue(f.loadReal(e.saveReal())); assertEquals(e.saveReal(), f.saveReal())
        assertFalse(f.loadReal("x"))
        // Un voto que falla en real termina pesando al revés.
        val g = VoteEngine(); g.useReal = true; val z = IntArray(VoteEngine.N); z[0] = 1
        repeat(400) { g.learnReal(z, -1) }
        assertTrue(g.weight(30, 0) < -0.3)
    }

    @Test fun elModoAnteriorSigueDisponible() {
        val e = VoteEngine()
        assertFalse(e.useReal)
        assertEquals(0.0, e.weight(30, 8), 1e-9)                        // como antes: en observación
        assertTrue(e.weight(30, 1) > 0)                                 // semilla histórica de Zona
    }
}
