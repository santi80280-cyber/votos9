package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShockGuardTest {
    @Test fun saltoSoloNoFrenaPeroPerderConSaltoSi() {
        val g = ShockGuard()
        var t = 0L
        repeat(180) { assertFalse(g.update(t, 7540.0 + (it % 3) * 0.1, 7540.0, 0.35)); t += 1000 }
        // v9.27: un salto de 2,6 ATR ya no cuenta (era ruido normal con el umbral viejo de 2)
        assertFalse(g.update(t, 7540.9, 7540.0, 0.6))
        assertFalse(g.armed(t))
        // Salto de 1,2 (≈ 3,4 ATR) en 60 s: se detecta, pero NO frena
        assertTrue(g.update(t, 7541.2, 7540.0, 0.6))
        assertFalse("el salto solo no frena", g.active(t + 1000))
        assertTrue(g.armed(t + 5 * 60_000L))
        // Gana: sigue normal. Pierde una operación abierta 2 min después del salto → espera 10 min
        val lossT = t + 3 * 60_000L
        assertTrue(g.onLoss(lossT, t + 2 * 60_000L, 0.4))
        assertTrue(g.active(lossT + 9 * 60_000L))
        assertFalse(g.active(lossT + 11 * 60_000L))
        assertTrue(g.waitText(lossT).startsWith("⚡"))
        assertEquals(1, g.count); assertEquals(1, g.pauses)
        // Sin salto cerca: una pérdida normal no espera; una pérdida con movimiento ≥ 2 ATR propio sí.
        val h = ShockGuard()
        assertFalse(h.onLoss(1_000_000L, 940_000L, 0.5))
        assertFalse(h.active(1_000_001L))
        assertTrue(h.onLoss(2_000_000L, 1_940_000L, 3.6))
        assertTrue(h.active(2_000_001L))
    }

    @Test fun termometroCuentaSoloDesdeElSalto() {
        val th = MarketThermo()
        val now = 10_000_000L
        // 20 muestras buenas antes del salto (las más viejas) y 10 malas después
        for (i in 0 until 20) th.add("Compound Index", now - 800_000L + i * 20_000L, true)
        val shockT = now - 400_000L
        for (i in 0 until 10) th.add("Compound Index", shockT + 10_000L + i * 30_000L, false)
        assertEquals(false, th.cold("Compound Index", now))      // sin marcar: pesan las buenas
        th.markShock("Compound Index", shockT)
        assertEquals(true, th.cold("Compound Index", now))       // marcado: solo las de después
    }
}
