package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoteEngineTest {
    @Test fun zonaEnReversaA30sDecideSola() {
        val e = VoteEngine()
        val v = e.votes(0, ZoneRule.Zone.SOBRECOMPRA, 0, 0, 0, 0)
        val d = e.decide(v, 30)
        assertEquals(-1, d.dir)
        assertTrue(d.score in 56..60)
    }

    @Test fun motorYZonaDeAcuerdoSubenElPuntaje() {
        val e = VoteEngine()
        val d1 = e.decide(e.votes(-1, ZoneRule.Zone.SOBRECOMPRA, 0, 0, 0, 0), 30)
        val d0 = e.decide(e.votes(0, ZoneRule.Zone.SOBRECOMPRA, 0, 0, 0, 0), 30)
        assertTrue(d1.score > d0.score)
    }

    @Test fun aprendeAIrEnContraDeUnVotoQueFalla() {
        val e = VoteEngine()
        val v = intArrayOf(0, 0, 0, 0, 1, 0)
        repeat(200) { e.learn(30, v, -1) }
        assertTrue(e.weight(30, 4) < -0.5)
        assertEquals(-1, e.decide(v, 30).dir)
    }

    @Test fun guardaYRecupera() {
        val e = VoteEngine()
        repeat(50) { e.learn(60, intArrayOf(1, 0, 0, 0, 0, 0), 1) }
        val f = VoteEngine(); f.load(e.save())
        assertEquals(e.weight(60, 0), f.weight(60, 0), 0.01)
    }

    @Test fun votoApagadoNoCuenta() {
        val e = VoteEngine()
        val en = BooleanArray(VoteEngine.N) { it != 1 }
        val d = e.decide(e.votes(0, ZoneRule.Zone.SOBRECOMPRA, 0, 0, 0, 0), 30, en)
        assertEquals(0, d.dir)
    }
}
