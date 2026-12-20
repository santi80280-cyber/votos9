package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.util.zip.GZIPInputStream

/** v9.7: capturas reales con operaciones SUBE abiertas (etiqueta verde partida, línea y círculos) y sin operación. */
class ChartReaderSubeTest {
    private fun read(name: String, filter: Boolean): CoreReading {
        val input = DataInputStream(GZIPInputStream(javaClass.classLoader!!.getResourceAsStream("$name.rgb.gz")))
        val w = input.readInt()
        val h = input.readInt()
        val b = ByteArray(w * h * 3)
        input.readFully(b)
        val px = IntArray(w * h) { i -> (0xff shl 24) or ((b[3 * i].toInt() and 0xff) shl 16) or ((b[3 * i + 1].toInt() and 0xff) shl 8) or (b[3 * i + 2].toInt() and 0xff) }
        return ChartReader.readCore(px, w, h, 36, 345, 565, 815, null, 6, filter)
    }

    private fun describe(name: String, r: CoreReading) =
        "$name: velas=${r.candles.size} overlay=${r.overlay} pill=${r.pill?.toList()} lineY=${r.tradeLineY} descartadas=${r.overlayDropped} " +
            "últimas=${r.candles.takeLast(3).map { "${it.x0}-${it.x1}${if (it.up) "v" else "r"}" }}"

    @Test fun operacionesSubeAbiertas() {
        for (n in listOf("sube1", "sube2", "sube4", "sube5")) {
            val old = read(n, false)
            val r = read(n, true)
            println("SIN FILTRO " + describe(n, old))
            println("CON FILTRO " + describe(n, r))
            println("   angostas: " + r.candles.filter { it.x1 - it.x0 <= 4 }.map { "${it.x0}-${it.x1} y${it.highY}-${it.lowY}" } + " marca=" + r.marker?.toList())
            assertTrue("$n detecta la marca", r.overlay)
            assertNotNull("$n etiqueta", r.pill)
            assertTrue("$n etiqueta completa (dos bloques unidos): ${r.pill!!.toList()}", r.pill!![3] - r.pill!![1] >= 40)
            // Nada a la derecha de la línea de "ahora" (≈ x 432–445): el círculo de vencimiento no es una vela.
            assertTrue("$n última vela en x=${r.candles.last().x0}", r.candles.last().x0 <= 448)
            // No quedan velas angostas creadas por los círculos de la línea de entrada.
            val y = r.tradeLineY
            val m = r.marker!!
            assertTrue("$n línea en y=$y", y > 0)
            assertFalse("$n vela angosta en la marca de entrada", r.candles.any { it.up && it.x1 - it.x0 <= 4 && it.x1 >= m[0] && it.x0 <= m[2] && it.highY >= m[1] - 2 && it.lowY <= m[3] + 2 })
        }
    }

    @Test fun sinOperacionNoCambia() {
        for (n in listOf("sube3", "sube6")) {
            val a = read(n, false)
            val b = read(n, true)
            println("SIN OPERACIÓN " + describe(n, b))
            assertFalse("$n no debe ver marca", b.overlay)
            assertEquals("$n mismas velas", a.candles, b.candles)
        }
    }
}
