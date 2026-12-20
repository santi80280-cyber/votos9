package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseGuardTest {
    @Test fun dosPerdidasSeguidasPausaSeisMinutos() {
        val p = PauseGuard()
        assertNull(p.onResult(false, 0.85, 0))
        val ev = p.onResult(false, 0.85, 70_000)
        assertEquals("pausa", ev!!.kind)
        assertTrue(p.paused(70_000 + 359_000))
        assertFalse(p.paused(70_000 + 361_000))
        assertTrue(p.waitText(100_000).startsWith("⏸ pausa"))
        // Una pérdida suelta después NO pausa (el contador se reinició).
        assertNull(p.onResult(false, 0.85, 500_000))
        assertNull(p.onResult(true, 0.85, 570_000))
        assertNull(p.onResult(false, 0.85, 640_000))
    }

    @Test fun protegeLaGanancia() {
        val p = PauseGuard()
        var t = 0L
        fun r(w: Boolean): PauseGuard.Event? { val e = p.onResult(w, 0.85, t); t += 70_000; return e }
        repeat(5) { r(true) }                                        // +4,25 u (pico)
        assertTrue(r(false)?.kind != "pausa_proteccion")             // 3,25
        // Gana/pierde alternado: baja 0,15 u por par sin 2 pérdidas seguidas, hasta devolver la mitad (≤ 2,125).
        var ev: PauseGuard.Event? = null
        var guard = 0
        while (ev?.kind != "pausa_proteccion" && guard++ < 20) { r(true); ev = r(false) }
        assertEquals("pausa_proteccion", ev!!.kind)
        assertTrue(p.units <= 4.25 * 0.5 + 1e-9)
        assertTrue(p.paused(t))
    }

    @Test fun rachaRotaSoloSeMide() {
        val p = PauseGuard()
        repeat(3) { p.onResult(true, 0.85, it * 70_000L) }
        val ev = p.onResult(false, 0.85, 300_000)
        assertEquals("racha_rota", ev!!.kind)
        assertFalse(p.paused(301_000))
        assertEquals(1, p.streakBreaks)
    }

    @Test fun interruptoresApagados() {
        val p = PauseGuard()
        p.onResult(false, 0.85, 0, pause2 = false)
        assertNull(p.onResult(false, 0.85, 70_000, pause2 = false))
        assertFalse(p.paused(80_000))
    }
}
