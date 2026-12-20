package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** V2.6: estrategia Ritmo (7.ª) y compatibilidad con lo guardado por la V2.2–V2.5 (6 estrategias). */
class V26Test {
    @Test fun sieteEstrategiasConRitmo() {
        assertEquals(7, StrategyBandit.N)
        assertEquals("ritmo", StrategyBandit.ARMS[6])
    }

    @Test fun cargaLoAprendidoConSeisEstrategias() {
        val old = StrategyBandit()
        repeat(50) { old.learn(30, 3, Regime.BRUSCO, it % 10 < 7, 1) }
        // Simula el formato v22 (6 estrategias × 9 memorias × 2 horizontes).
        val parts = old.save().removePrefix("v25;").split(";").filter { it.isNotBlank() }
        val per = 9
        val six = ArrayList<String>()
        for (h in 0..1) for (a in 0 until 6) for (r in 0 until per) six.add(parts[(h * 7 + a) * per + r])
        val b = StrategyBandit(); b.load("v22;" + six.joinToString(";") + ";")
        assertEquals(old.stat(30, 3, Regime.BRUSCO).acc, b.stat(30, 3, Regime.BRUSCO).acc, 1e-4)
        assertTrue(b.stat(30, 6, Regime.BRUSCO).n > 0)   // Ritmo con su experiencia previa
        val c = StrategyBandit(); c.load(b.save())
        assertEquals(b.stat(30, 3, Regime.BRUSCO).acc, c.stat(30, 3, Regime.BRUSCO).acc, 1e-4)
    }

    @Test fun eligeConArreglosViejosDeSeis() {
        val b = StrategyBandit()
        val p = b.choose(30, Regime.TRANQUILO, intArrayOf(0, 0, 1, 0, 0, 0), BooleanArray(6) { true }, 0.2)
        assertEquals(2, p!!.arm)
        val q = b.choose(30, Regime.TRANQUILO, intArrayOf(0, 0, 0, 0, 0, 0, -1), BooleanArray(7) { true }, 0.2)
        assertEquals(6, q!!.arm); assertEquals(-1, q.dir)
    }
}
