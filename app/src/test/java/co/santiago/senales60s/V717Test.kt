package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V7.17 · brújula de tendencia: marcador por dirección + proyección de 5 min; lo que va en contra queda en fantasma. */
class V717Test {
    private val T0 = 1_800_000_000_000L
    /** Precio que sube limpio 1 punto por minuto. */
    private val sube: (Long) -> Double? = { t -> 100.0 + (t - T0) / 60_000.0 }
    private val lado: (Long) -> Double? = { t -> 100.0 + if (((t - T0) / 60_000L) % 2 == 0L) 0.0 else 1.0 }

    private fun marcadorSubeGana(b: BrujulaV7) {
        // últimos 20 min: SUBE gana 8/10, BAJA gana 2/10
        for (i in 0 until 10) b.registrar(T0 + 30 * 60_000L - (2 + i) * 60_000L, 1, i < 8)
        for (i in 0 until 10) b.registrar(T0 + 30 * 60_000L - (2 + i) * 60_000L + 30_000L, -1, i < 2)
    }

    @Test fun vaEnContraDeUnaSubidaQuedaEnFantasma() {
        val b = BrujulaV7(); marcadorSubeGana(b)
        val t = T0 + 30 * 60_000L
        val baja = b.leer(t, -1, sube); val compra = b.leer(t, 1, sube)
        assertEquals(8, baja.gS); assertEquals(10, baja.nS); assertEquals(2, baja.gB)
        assertEquals(1.0, baja.eff, 1e-9)
        assertTrue("vender en plena subida se frena", b.frena(baja))
        assertFalse("comprar a favor no se frena", b.frena(compra))
        assertTrue(compra.puntaje > 1.0)
    }

    @Test fun sinTendenciaNoFrenaNada() {
        val b = BrujulaV7()
        val t = T0 + 30 * 60_000L
        for (i in 0 until 8) { b.registrar(t - (2 + i) * 60_000L, 1, i % 2 == 0); b.registrar(t - (2 + i) * 60_000L, -1, i % 2 == 1) }
        assertFalse(b.frena(b.leer(t, -1, lado))); assertFalse(b.frena(b.leer(t, 1, lado)))
    }

    @Test fun conPocosDatosSoloPesaElPrecio() {
        val b = BrujulaV7(); val t = T0 + 30 * 60_000L
        b.registrar(t - 120_000L, 1, true)
        val l = b.leer(t, -1, lado)
        assertEquals(0, l.nB); assertFalse(b.frena(l))
    }

    @Test fun noMiraResultadosDelFuturoNiMuyViejos() {
        val b = BrujulaV7(); val t = T0 + 30 * 60_000L
        b.registrar(t - 30_000L, 1, true)          // aún no vencía cuando se decide
        b.registrar(t - 25 * 60_000L, 1, true)     // fuera de la ventana de 20 min
        assertEquals(0, b.leer(t, 1, lado).nS)
    }

    @Test fun lasFrenadasSeMidenYLaBrujulaSeAjustaSola() {
        val b = BrujulaV7(); marcadorSubeGana(b)
        var t = T0 + 30 * 60_000L
        val antes = b.umbral
        // 20 frenadas que HABRÍAN GANADO (el mercado cambió): debe relajarse y frenar menos
        repeat(20) {
            val l = b.leer(t, -1, sube); b.frenar(t, -1, 60, l)
            b.tick(t + 1_500L, 50.0, 1_500L, sube)            // precio de entrada
            b.tick(t + 62_000L, 40.0, 1_500L, sube)           // bajó: la venta habría ganado
            t += 70_000L
        }
        assertEquals(20, b.frenadasTot); assertEquals(0, b.frenadasPerdian)
        assertTrue("el umbral se relaja (${b.umbral})", b.umbral < antes)
        assertTrue(b.logs.any { it.contains(",ajuste,") })
    }

    @Test fun siLasFrenadasPierdenSeAfinaSinPasarDelTope() {
        val b = BrujulaV7(); var t = T0 + 30 * 60_000L
        repeat(60) {
            val l = BrujulaV7.Lectura(-1.0, 1.0, 8, 10, 2, 10, 1.0); b.frenar(t, -1, 60, l)
            b.tick(t + 1_500L, 50.0, 1_500L, sube); b.tick(t + 62_000L, 60.0, 1_500L, sube)
            t += 70_000L
        }
        assertEquals(60, b.frenadasPerdian)
        assertTrue(b.umbral <= b.cfg.umbralMax + 1e-9)
        assertTrue(b.umbral > -0.3)
    }

    @Test fun persisteEntreReinicios() {
        val b = BrujulaV7(); marcadorSubeGana(b)
        val c = BrujulaV7(); c.fromJson(b.toJson())
        val t = T0 + 30 * 60_000L
        assertEquals(b.leer(t, -1, sube).puntaje, c.leer(t, -1, sube).puntaje, 1e-9)
    }

    @Test fun apagadaNoFrena() {
        val b = BrujulaV7(); marcadorSubeGana(b); b.cfg.activo = false
        assertFalse(b.frena(b.leer(T0 + 30 * 60_000L, -1, sube)))
    }
}
