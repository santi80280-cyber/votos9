package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V931Test {
    @Test fun muestrasSeCierranA30sSinTocarEl60() {
        val gt = GhostTracker()
        val g = Ghost(0L, 1, 100.0, 1, 0.6, 0, atr = 0.2)
        gt.add(g)
        val prices = mapOf(30_000L to 100.5, 60_000L to 99.0)
        assertTrue(gt.resolveShort(20_000L, { prices[it] }, 0.01, 30_000L).isEmpty())
        val done = gt.resolveShort(31_500L, { prices[it] }, 0.01, 30_000L)
        assertEquals(1, done.size)
        assertEquals(1, g.resS)
        assertEquals(-1, g.res)
        gt.resolve(61_500L, { prices[it] }, 0.01)
        assertEquals(0, g.res)
    }

    @Test fun termometro30UsaRetrasoCorto() {
        val th = MarketThermo(31_000L, "Mercado 30 s")
        for (i in 0 until 10) th.add("A", 1_000L + i * 15_000L, i % 4 != 0)
        val (w, n) = th.window("A", 1_000L + 9 * 15_000L + 31_000L)
        assertEquals(10, n)
        assertEquals(7, w)
        assertEquals(false, th.cold("A", 1_000L + 9 * 15_000L + 31_000L))
    }
}
