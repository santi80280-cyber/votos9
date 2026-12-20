package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V7.18 · mapa del mercado en vivo: aprende cada 10 s qué hace el precio en cada escenario y frena lo que viene perdiendo. */
class V718Test {
    private val T0 = 1_800_000_000_000L
    private val sube: (Long) -> Double? = { t -> 100.0 + (t - T0) / 60_000.0 }

    @Test fun escenarios() {
        val b = BrujulaV7()
        assertEquals("Uf", b.escenario(T0 + 30 * 60_000L, sube))
        val lado: (Long) -> Double? = { 100.0 }
        assertEquals("Ff", b.escenario(T0 + 30 * 60_000L, lado))
        assertNull("sin 5 min de precio no hay escenario", b.escenario(T0 + 30 * 60_000L) { t -> if (t < T0 + 29 * 60_000L) null else 100.0 })
    }

    @Test fun aprendeDuranteLaSesionYFrenaLaDireccionQuePierde() {
        val b = BrujulaV7(); val t = T0 + 30 * 60_000L
        // En este mercado, después de subir fuerte el precio RETROCEDE (vaivén): 20 lecturas, solo 5 subieron
        repeat(20) { i -> b.aprenderMapa(t - (20 - i) * 10_000L, "Uf", 60, i < 5) }
        val compra = b.leer(t, 1, sube, 60); val venta = b.leer(t, -1, sube, 60)
        assertEquals("Uf", compra.escenario)
        assertTrue("comprar tras subir fuerte: p=${compra.pMapa}", compra.pMapa < 0.47)
        assertTrue("la compra queda en fantasma aunque la tendencia diga SUBE", b.frena(compra))
        assertTrue(b.motivo(compra).contains("mapa en vivo"))
        assertTrue("vender en ese escenario es lo que viene ganando: no se frena aunque vaya contra la tendencia", !b.frena(venta))
    }

    @Test fun sinEvidenciaSuficienteManejaLaBrujulaComoAntes() {
        val b = BrujulaV7(); val t = T0 + 30 * 60_000L
        repeat(5) { b.aprenderMapa(t - 60_000L, "Uf", 60, false) }
        val compra = b.leer(t, 1, sube, 60)
        assertTrue(compra.nMapa < 15); assertFalse(b.frena(compra))
    }

    @Test fun loViejoPierdePeso() {
        val b = BrujulaV7(); val t = T0 + 30 * 60_000L
        repeat(30) { b.aprenderMapa(t - 120 * 60_000L, "Ff", 60, false) }   // hace 2 horas
        val (_, n) = b.pSube(t, "Ff", 60)
        assertTrue("con vida media de 15 min queda < 1 lectura efectiva: $n", n < 1.0)
    }

    @Test fun elTickAlimentaElMapaSolo() {
        val b = BrujulaV7()
        var t = T0
        while (t < T0 + 20 * 60_000L) { b.tick(t, sube(t)!!, 1_500L, sube); t += 1_000L }
        val (_, n) = b.pSube(t, "Uf", 60)
        assertTrue("lecturas aprendidas: $n", n > 10)
        assertTrue(b.pSube(t, "Uf", 60).first > 0.53)
        val c = BrujulaV7(); c.fromJson(b.toJson())
        assertEquals(b.pSube(t, "Uf", 60).second, c.pSube(t, "Uf", 60).second, 1e-6)
    }
}
