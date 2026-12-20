package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.util.zip.GZIPInputStream

/**
 * Pruebas con capturas reales de Olymp (720×1600) enviadas por el usuario:
 *  - open_trade.png: operación BAJA abierta (etiqueta roja "Đ 1,000 ↓", línea de entrada y rombo).
 *  - no_trade.png: gráfico normal sin operación.
 * Zona del gráfico aproximada a la que calcula la app con el eje de precios.
 */
class ChartReaderScreenshotTest {
    private fun load(name: String): Triple<IntArray, Int, Int> {
        // Formato: ancho y alto (int big-endian) y luego RGB, comprimido con gzip (sin clases de escritorio).
        val input = DataInputStream(GZIPInputStream(javaClass.classLoader!!.getResourceAsStream(name.replace(".png", ".rgb.gz"))))
        val w = input.readInt()
        val h = input.readInt()
        val bytes = ByteArray(w * h * 3)
        input.readFully(bytes)
        val px = IntArray(w * h) { i ->
            (0xff shl 24) or ((bytes[3 * i].toInt() and 0xff) shl 16) or ((bytes[3 * i + 1].toInt() and 0xff) shl 8) or (bytes[3 * i + 2].toInt() and 0xff)
        }
        return Triple(px, w, h)
    }

    private fun read(name: String, filter: Boolean): CoreReading {
        val (px, w, h) = load(name)
        return ChartReader.readCore(px, w, h, 36, 345, 565, 815, null, 6, filter)
    }

    @Test fun sinFiltroLaV95PierdeVelasYLeeElRombo() {
        val r = read("open_trade.png", filter = false)
        assertTrue("la v9.5 veía menos de 20 velas: ${r.candles.size}", r.candles.size < 20)
        // El rombo de entrada (x≈409–425) aparecía como una vela roja.
        assertTrue(r.candles.any { !it.up && it.x0 in 405..416 && it.x1 - it.x0 <= 4 })
    }

    @Test fun conFiltroQuitaLaMarcaDeLaOperacion() {
        val r = read("open_trade.png", filter = true)
        assertTrue(r.overlay)
        assertNotNull("detecta la etiqueta", r.pill)
        assertTrue("etiqueta en x≈218–400: ${r.pill!!.toList()}", r.pill!![0] in 205..235 && r.pill!![2] in 385..410)
        assertTrue("línea de entrada en y≈655: ${r.tradeLineY}", r.tradeLineY in 648..662)
        // Ya no hay una "vela" roja angosta en el rombo.
        assertFalse(r.candles.any { !it.up && it.x0 in 405..416 && it.x1 - it.x0 <= 4 })
        // La última vela es la verde real (x≈428–437), no el rombo.
        val last = r.candles.last()
        assertTrue("última vela x=${last.x0}..${last.x1}", last.up && last.x0 in 424..432)
        // Las velas a la izquierda de la etiqueta siguen ahí.
        assertTrue(r.candles.count { it.x1 < 218 } >= 10)
        assertTrue(r.overlayDropped >= 0)
    }

    @Test fun sinOperacionNoCambiaNada() {
        val a = read("no_trade.png", filter = false)
        val b = read("no_trade.png", filter = true)
        assertFalse("no debe ver una marca donde no la hay", b.overlay)
        assertNull(b.pill)
        assertEquals(a.candles, b.candles)
        assertTrue(b.candles.size >= 25)
    }
}
