package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V7.19 · sondeo de 90 s antes de operar y lectura del mercado con poco historial. */
class V719Test {
    private val T0 = 1_800_000_000_000L

    @Test fun conNoventaSegundosYaLeeElMercado() {
        val b = BrujulaV7(); val t = T0 + 30 * 60_000L
        val baja: (Long) -> Double? = { x -> if (x < t - 95_000L) null else 100.0 - (x - (t - 95_000L)) / 30_000.0 }
        val r = b.recorrido(t, baja); assertNotNull(r); assertEquals(-1.0, r!!.first, 1e-9)
        assertEquals("D", b.escenario(t, baja)!!.substring(0, 1))
        assertTrue(b.sondeoTxt(t, baja).contains("bajando"))
        val corto: (Long) -> Double? = { x -> if (x < t - 60_000L) null else 100.0 }
        assertNull("con menos de 90 s todavía no opina", b.recorrido(t, corto))
    }

    @Test fun alInicioElPrecioYaPesaEnLaBrujula() {
        val b = BrujulaV7(); val t = T0 + 30 * 60_000L
        val sube: (Long) -> Double? = { x -> if (x < t - 100_000L) null else 100.0 + (x - (t - 100_000L)) / 30_000.0 }
        val venta = b.leer(t, -1, sube, 60)
        assertEquals(-1.0, venta.puntaje, 1e-9)
        assertTrue("vender en plena subida al arrancar queda en fantasma", b.frena(venta))
    }

    @Test fun elPrimerPrecioAbreElSondeo() {
        val m = MotorV7()
        assertEquals(0L, m.sondeoHasta)
        m.tick(T0, 100.0, 10, 60, 0.9)
        assertEquals(T0 + 90_000L, m.sondeoHasta)
        m.tick(T0 + 1_000L, 100.1, 10, 60, 0.9)
        assertEquals("no se reinicia con cada precio", T0 + 90_000L, m.sondeoHasta)
        m.tick(T0 + 400_000L, 100.2, 10, 60, 0.9)   // más de 5 min sin precio
        assertEquals(T0 + 490_000L, m.sondeoHasta)
    }

    @Test fun apagadoNoHaySondeo() {
        val m = MotorV7(); m.cfg.sondeo = false
        m.tick(T0, 100.0, 10, 60, 0.9)
        assertEquals(0L, m.sondeoHasta)
    }
}
