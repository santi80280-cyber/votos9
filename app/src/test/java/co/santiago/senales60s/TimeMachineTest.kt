package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeMachineTest {
    @Test fun encuentraParecidosYDaMargen() {
        val tm = TimeMachine()
        val r = java.util.Random(3)
        var p = 100.0
        val t0 = 1_000_000_000L
        for (s in 0 until 4000) { p += (r.nextGaussian() * 0.01) + 0.002; tm.feed((t0 + s) * 1000, p, "A") }
        val res = tm.query((t0 + 3999) * 1000, "A", 30)
        assertNotNull(res)
        assertEquals(TimeMachine.K, res!!.k)
        assertTrue(res.lo <= res.pUp && res.pUp <= res.hi)
    }

    @Test fun simulacionDePreSesion() {
        val wins = List(40) { it % 10 < 7 }
        val s = PreSession.simulate(wins, java.util.Random(1))!!
        assertEquals(0.7, s.acc, 1e-9)
        assertTrue(s.pDay > 0.9)
        val bad = PreSession.simulate(List(40) { it % 10 < 4 }, java.util.Random(1))!!
        assertTrue(bad.pDay < 0.2)
    }

    @Test fun votosGuardadosConSeisSeCargan() {
        val e = VoteEngine()
        e.load("26.00,50.00;23.20,40.00;20.80,40.00;20.00,40.00;19.20,40.00;20.40,40.00|20.80,40.00;20.40,40.00;20.80,40.00;20.00,40.00;20.40,40.00;20.40,40.00")
        assertTrue(e.weight(30, 0) > 0.05)
        assertEquals(0.0, e.weight(30, 6), 0.05)
    }
}
