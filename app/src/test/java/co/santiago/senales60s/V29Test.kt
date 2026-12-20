package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** V2.9: racha protegida (voltear tras perder después de una racha; pausa si la volteada también pierde). */
class V29Test {
    private val P = 180_000L

    @Test fun pierdeTrasRachaYVoltea() {
        val g = StreakGuard(); var t = 0L
        g.onResult(true, false, t, P); t += 40_000
        g.onResult(true, false, t, P); t += 40_000
        assertEquals(2, g.streak)
        g.onResult(false, false, t, P); t += 40_000
        assertTrue(g.flipNext)
        assertTrue(g.takeFlip()); assertFalse(g.flipNext)
        // la volteada gana: sigue normal con racha 1
        assertFalse(g.onResult(true, true, t, P)); assertEquals(1, g.streak); assertFalse(g.paused(t + 1))
    }

    @Test fun laVolteadaPierdeYEspera3Minutos() {
        val g = StreakGuard(); var t = 0L
        repeat(3) { g.onResult(true, false, t, P); t += 40_000 }
        g.onResult(false, false, t, P); t += 40_000
        assertTrue(g.takeFlip())
        assertTrue(g.onResult(false, true, t, P))
        assertTrue(g.paused(t + 179_000)); assertFalse(g.paused(t + 181_000))
        assertEquals(0, g.streak); assertFalse(g.flipNext)
    }

    @Test fun sinRachaPreviaNoVoltea() {
        val g = StreakGuard()
        g.onResult(true, false, 0, P); g.onResult(false, false, 40_000, P)
        assertFalse(g.flipNext)
        g.onResult(false, false, 80_000, P); assertFalse(g.flipNext); assertFalse(g.paused(90_000))
    }

    @Test fun masDe5MinutosSinResultadosReinicia() {
        val g = StreakGuard()
        g.onResult(true, false, 0, P); g.onResult(true, false, 40_000, P)
        g.onResult(false, false, 40_000 + 400_000, P)
        assertFalse(g.flipNext)
    }
}

class V291Test {
    @Test fun dosPerdidasSeguidasEsperan2Minutos() {
        val g = StreakGuard()
        g.onResult(false, false, 0, 180_000, 120_000)
        assertTrue(g.onResult(false, false, 40_000, 180_000, 120_000))
        assertTrue(g.paused(40_000 + 119_000)); assertFalse(g.paused(40_000 + 121_000))
    }
    @Test fun rachaPerdidaVolteadaPerdidaEspera3() {
        val g = StreakGuard(); var t = 0L
        repeat(2) { g.onResult(true, false, t, 180_000, 120_000); t += 40_000 }
        assertFalse(g.onResult(false, false, t, 180_000, 120_000)); t += 40_000
        assertTrue(g.takeFlip())
        assertTrue(g.onResult(false, true, t, 180_000, 120_000))
        assertTrue(g.paused(t + 179_000)); assertFalse(g.paused(t + 181_000))
    }
    @Test fun sinPausa2SeComportaComoAntes() {
        val g = StreakGuard()
        g.onResult(false, false, 0, 180_000); assertFalse(g.onResult(false, false, 40_000, 180_000))
    }
}
