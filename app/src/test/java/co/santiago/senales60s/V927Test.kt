package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V927Test {
    @Test fun segundosEnZonaExtrema() {
        val z = ZoneRule()
        z.update(ZoneRule.Zone.NORMAL, 0L)
        assertEquals(-1L, z.secondsInZone(0L))
        z.update(ZoneRule.Zone.SOBREVENTA, 10_000L)
        z.update(ZoneRule.Zone.SOBREVENTA, 40_000L)
        assertEquals(35L, z.secondsInZone(45_000L))
        // vuelve a normal más de 60 s → termina el episodio
        z.update(ZoneRule.Zone.NORMAL, 120_000L)
        assertEquals(-1L, z.secondsInZone(121_000L))
    }

    @Test fun nivelOriginalYVolteadoSeCuentanAparte() {
        val lt = LevelTracker()
        lt.recordTrade(null, LevelTracker.Rel("S", 1, 0.2, "rebote"), true, 1L)
        lt.recordTrade(null, LevelTracker.Rel("S", 2, 0.3, "rebote"), true, 2L)
        lt.recordTrade(null, LevelTracker.Rel("R↺", 1, 0.2, "ruptura"), false, 3L)
        assertEquals(Pair(2, 2), lt.typeStats(false))
        assertEquals(Pair(0, 1), lt.typeStats(true))
        assertTrue(LevelTracker.Rel("R↺", 1, 0.2, "rebote").flipped)
        assertFalse(LevelTracker.Rel("R", 1, 0.2, "rebote").flipped)
        assertEquals("orig 2/2 · volt 0/1", lt.typeText())
    }

    @Test fun umbralDelSaltoEditable() {
        val g = ShockGuard()
        g.threshold = 4.0
        var t = 0L
        repeat(120) { g.update(t, 100.0, 100.0, 0.25); t += 1000 }
        assertFalse(g.update(t, 100.9, 100.0, 0.25))   // 3,6 ATR < 4
        assertTrue(g.update(t + 1000, 101.1, 100.0, 0.25))  // 4,4 ATR
    }
}
