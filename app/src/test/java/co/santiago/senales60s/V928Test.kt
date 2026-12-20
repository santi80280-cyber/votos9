package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V928Test {
    @Test fun operacionDe30sSeCierraA30sYSeMideA60sEnSombra() {
        val gt = GhostTracker()
        val g = Ghost(1_000_000L, 1, 100.0, 0, 0.6, 1, atr = 0.4)
        g.horizonMs = 30_000L
        gt.add(g)
        val px = mapOf(1_030_000L to 100.5, 1_060_000L to 99.5)
        // a los 30 s ya se resuelve (antes esperaba 60)
        val r1 = gt.resolve(1_031_300L, { t -> px[t] }, 0.0)
        assertEquals(1, r1.size); assertEquals(1, g.res)
        assertTrue(gt.activeVerdict() == null)
        // a los 60 s, sombra: habría perdido
        val r2 = gt.resolve60(1_061_300L, { t -> px[t] }, 0.0)
        assertEquals(1, r2.size); assertEquals(0, g.res60)
        // las de 60 s no generan sombra
        val h = Ghost(2_000_000L, -1, 100.0, 0, 0.6, 1); gt.add(h)
        gt.resolve(2_061_300L, { 99.0 }, 0.0)
        assertTrue(gt.resolve60(2_200_000L, { 99.0 }, 0.0).isEmpty())
    }
}

