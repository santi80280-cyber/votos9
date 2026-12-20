package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V921Test {
    @Test fun termometroFrioYFavorable() {
        val th = MarketThermo()
        val now = 10_000_000L
        assertNull("sin datos no frena", th.cold("Compound Index", now))
        // 20 muestras en los últimos 15 min: 8 aciertos (40 %) → frío
        for (i in 0 until 20) th.add("Compound Index", now - 70_000L - i * 30_000L, i < 8)
        assertEquals(true, th.cold("Compound Index", now))
        assertTrue(th.text("Compound Index", now).contains("40 %"))
        // Otro activo favorable: 12 de 20
        for (i in 0 until 20) th.add("Asia Composite Index", now - 70_000L - i * 30_000L, i < 12)
        assertEquals(false, th.cold("Asia Composite Index", now))
        // Frío durante 15+ min → sugiere el otro activo
        val later = now + 16 * 60_000L
        for (i in 0 until 20) th.add("Compound Index", later - 70_000L - i * 30_000L, i < 6)
        th.cold("Compound Index", later)
        assertEquals("Asia Composite Index", th.suggestion("Compound Index", later))
        assertTrue(th.text("Compound Index", later), th.text("Compound Index", later).contains("prueba Asia Composite Index"))
        // Muestras viejas (más de 15 min) no cuentan
        assertEquals(0, th.window("Compound Index", later + 40 * 60_000L).second)
    }

    @Test fun pausaLargaSiVuelveAPerder() {
        val p = PauseGuard()
        p.onResult(false, 0.85, 0)
        p.onResult(false, 0.85, 70_000)
        assertEquals(PauseGuard.PAUSE_MS, p.pauseMs)
        val t = 70_000 + PauseGuard.PAUSE_MS + 1_000
        p.onResult(false, 0.85, t)
        val ev = p.onResult(false, 0.85, t + 70_000)
        assertEquals("pausa", ev!!.kind)
        assertEquals(PauseGuard.LONG_PAUSE_MS, p.pauseMs)
        assertTrue(ev.text.contains("12 min"))
        // Si gana una antes de las 2 pérdidas, vuelve a 6 min.
        val t2 = t + 70_000 + PauseGuard.LONG_PAUSE_MS + 1_000
        p.onResult(true, 0.85, t2); p.onResult(false, 0.85, t2 + 70_000); p.onResult(false, 0.85, t2 + 140_000)
        assertEquals(PauseGuard.PAUSE_MS, p.pauseMs)
    }

    @Test fun frenoDeSesionOpcional() {
        val p = PauseGuard()
        var t = 0L
        repeat(3) { p.onResult(false, 0.85, t, pause2 = false, stopLoss = 0.0); t += 70_000 }
        assertFalse("apagado (0) no frena", p.stopped)
        val q = PauseGuard()
        q.onResult(false, 0.85, 0, pause2 = false, stopLoss = 2.0)
        val ev = q.onResult(false, 0.85, 70_000, pause2 = false, stopLoss = 2.0)
        assertEquals("freno_sesion", ev!!.kind)
        assertTrue(q.waitText(80_000L).startsWith("⏹"))
        assertTrue("frena dentro de los 30 min", q.paused(80_000L))
        // V6.4: a los 30 min empieza una sesión nueva.
        assertFalse("se libera a los 30 min", q.paused(70_000L + PauseGuard.FRENO_MS + 1))
        assertEquals(0.0, q.units, 1e-9)
    }
}

class V922Test {
    /** v9.22: tras 47 min de precio congelado (pantalla quieta), al volver el movimiento los niveles se rearman. */
    @Test fun nivelesSeRecuperanTrasPantallaCongelada() {
        val lt = LevelTracker()
        var t = 1_000_000_000L
        fun feed(cs: List<Double>) { for (c in cs) for (k in 0 until 5) { lt.addPrice(t, c + if (k % 2 == 0) 0.02 else -0.02, 5); t += 1000 } }
        feed((0..10).map { 9.0 + it * 0.1 } + (1..8).map { 10.0 - it * 0.05 })
        // 47 minutos con el mismo precio exacto
        repeat(47 * 60) { lt.addPrice(t, 9.6, 5); t += 1000 }
        assertTrue("sin toques falsos durante la pantalla quieta", lt.levels.all { it.touches < 5 })
        // Vuelve el movimiento (precio algo distinto): debe aceptarlo y volver a formar niveles.
        feed((0..10).map { 9.3 + it * 0.1 } + (1..8).map { 10.3 - it * 0.05 })
        assertTrue("vuelve a tener niveles: ${lt.levels.size}", lt.levels.isNotEmpty())
        org.junit.Assert.assertNotNull(lt.relation(10.25, -1))
    }
}
