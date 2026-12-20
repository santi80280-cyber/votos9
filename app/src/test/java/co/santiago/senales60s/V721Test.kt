package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin

/** V7.21 · arranque cuidadoso, histéresis de la personalidad y reanudar solo. */
class V721Test {
    private val T0 = 1_800_000_000_000L
    private val vaiven: (Long) -> Double = { t -> 100.0 + 2.0 * sin((t - T0) / 1000.0 * 2 * Math.PI / 400.0) }

    private fun correr(b: BrujulaV7, desde: Long, hasta: Long, precio: (Long) -> Double) {
        var t = desde
        while (t < hasta) { b.tick(t, precio(t), 1_500L) { x -> if (x < T0) null else precio(x) }; t += 1_000L }
    }

    @Test fun laPersonalidadNoSaltaConCadaLectura() {
        val b = BrujulaV7(); correr(b, T0, T0 + 30 * 60_000L, vaiven)
        val cambios = b.logs.count { it.contains(",personalidad,") }
        assertTrue("cambios en 30 min: $cambios", cambios <= 6)
    }

    @Test fun unRetrocesoCortoNoCambiaElEstilo() {
        val b = BrujulaV7(); correr(b, T0, T0 + 25 * 60_000L, vaiven)
        assertEquals(-1, b.pers.leer(T0 + 25 * 60_000L).lider)
        // 40 s de algo distinto no alcanzan para cambiar (pide 60 s sostenidos)
        val sube: (Long) -> Double = { t -> if (t < T0 + 25 * 60_000L) vaiven(t) else vaiven(T0 + 25 * 60_000L) + (t - T0 - 25 * 60_000L) / 5_000.0 }
        correr(b, T0 + 25 * 60_000L, T0 + 25 * 60_000L + 40_000L, sube)
        assertEquals(-1, b.pers.leer(T0 + 25 * 60_000L + 40_000L).lider)
    }

    @Test fun arranqueSoloConSenalConfirmada() {
        val b = BrujulaV7()
        val clara = BrujulaV7.Lectura(1.0, 1.0, 0, 0, 0, 0, 1.0, lider = 1, fam = 1, wS = 0.63, wC = 0.40)
        val floja = BrujulaV7.Lectura(1.0, 1.0, 0, 0, 0, 0, 1.0, lider = 1, fam = 1, wS = 0.55, wC = 0.45)
        val sinEstilo = BrujulaV7.Lectura(0.0, 0.0, 0, 0, 0, 0, 0.0, lider = 0, fam = 0)
        val mapaBueno = BrujulaV7.Lectura(0.0, 0.0, 0, 0, 0, 0, 0.0, pMapa = 0.62, nMapa = 20.0, lider = 0, fam = 0)
        assertTrue(b.confirmadaParaArranque(clara, false))
        assertTrue("con estilo claro, aunque sea la forzada de 2 min", b.confirmadaParaArranque(clara, true))
        assertFalse("estilo con 55 % no alcanza el 58 % del arranque", b.confirmadaParaArranque(floja, false))
        assertFalse(b.confirmadaParaArranque(sinEstilo, false))
        assertTrue("de lado con el mapa a favor", b.confirmadaParaArranque(mapaBueno, false))
        assertFalse("pero no si es la forzada de 2 min", b.confirmadaParaArranque(mapaBueno, true))
    }

    @Test fun conColchonOperaNormalYSiLoPierdeVuelveACuidarse() {
        val m = MotorV7(); m.riesgo.cfg.perdidaMaxDia = 0.0; m.riesgo.cfg.opsMaxDia = 0
        m.tick(T0, 100.0, 10, 60, 0.9)     // primer precio: sondeo y base de la sesión
        assertTrue(m.enArranque())
        var t = T0 + 120_000L
        repeat(2) { m.riesgo.entrada(t, 60); m.riesgo.resultado(t + 61_000L, true, 1.0, 0.93); t += 70_000L }
        assertEquals(1.86, m.gananciaSesion(), 1e-9)
        assertFalse("con 1,86 u de colchón opera normal", m.enArranque())
        m.riesgo.entrada(t, 60); m.riesgo.resultado(t + 61_000L, false, 1.0, 0.93)
        assertTrue("bajó a 0,86 u: vuelve a cuidarse", m.enArranque())
    }

    @Test fun lasFrenadasDelArranqueAjustanLaExigencia() {
        val b = BrujulaV7(); var t = T0 + 30 * 60_000L
        val l = BrujulaV7.Lectura(0.0, 0.0, 0, 0, 0, 0, 0.0)
        repeat(12) { b.frenar(t, 1, 60, l, arranque = true); b.tick(t + 1_500L, 50.0, 1_500L) { 50.0 }; b.tick(t + 62_000L, 60.0, 1_500L) { 60.0 }; t += 70_000L }
        assertEquals(12, b.arrTot); assertEquals(0, b.arrPerdian)
        assertTrue("frenaba ganadoras: más flexible (${b.umbralArranque})", b.umbralArranque < 0.58)
    }

    @Test fun reanudarSoloRespetaLaParada() {
        val r = RiesgoV7(); r.cfg.perdidaMaxDia = 0.0; r.cfg.opsMaxDia = 0; r.cfg.velasTrasCambio = 0; r.cfg.separacionS = 0; r.cfg.rachaMax = 0; r.cfg.protegerDesde = 1e9
        var t = T0
        repeat(3) { r.entrada(t, 60); r.resultado(t + 61_000L, true, 1.0, 0.93); t += 70_000L }
        r.entrada(t, 60); r.resultado(t + 61_000L, false, 1.0, 0.93); t += 190_000L
        repeat(2) { r.entrada(t, 60); r.resultado(t + 61_000L, false, 1.0, 0.93); t += 70_000L }
        t += 130_000L; r.entrada(t, 60); r.resultado(t + 61_000L, false, 1.0, 0.93)
        assertTrue(r.parado.isNotEmpty())
        r.reanudarAuto(t + 700_000L, "prueba")
        assertEquals("", r.parado)
        assertNull(r.bloqueo(t + 701_000L, 0.93, "rango", 9))
    }
}
