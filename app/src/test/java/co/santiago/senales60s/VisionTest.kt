package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.util.zip.GZIPInputStream

/**
 * v9.13: capturas reales del 25-oct (Asia Composite, velas de 15 s), una con el gráfico limpio y otra con los
 * indicadores de Olymp. La capa visual dibujada encima NO debe cambiar ninguna vela leída.
 */
class VisionTest {
    private fun load(name: String): Triple<IntArray, Int, Int> {
        val input = DataInputStream(GZIPInputStream(javaClass.classLoader!!.getResourceAsStream(name)))
        val w = input.readInt(); val h = input.readInt()
        val b = ByteArray(w * h * 3); input.readFully(b)
        return Triple(IntArray(w * h) { i -> (0xff shl 24) or ((b[3 * i].toInt() and 0xff) shl 16) or ((b[3 * i + 1].toInt() and 0xff) shl 8) or (b[3 * i + 2].toInt() and 0xff) }, w, h)
    }

    // Zona como la calcula la app: 5 % del ancho a la izquierda, hasta el eje de precios, alto según las etiquetas del eje.
    private val region = intArrayOf(36, 351, 558, 957)
    private fun read(px: IntArray, w: Int, h: Int) = ChartReader.readCore(px, w, h, region[0], region[1], region[2], region[3], null, 6, true)

    @Test fun graficoLimpioSinFragmentos() {
        val (px, w, h) = load("grafico_limpio.rgb.gz")
        val r = read(px, w, h)
        assertTrue("velas: ${r.candles.size}", r.candles.size >= 28)
        assertFalse("sin fragmentos angostos: ${r.candles.map { it.x1 - it.x0 + 1 }}", r.candles.dropLast(1).any { it.x1 - it.x0 + 1 <= 4 })
        assertFalse("sin la marca del rombo", r.candles.any { it.x0 in 426..430 && it.x1 - it.x0 <= 2 })
    }

    @Test fun laCapaNoCambiaLaLectura() {
        for (f in listOf("grafico_limpio.rgb.gz", "grafico_indicadores.rgb.gz")) {
            val (px, w, h) = load(f)
            val before = read(px, w, h)
            for (scan in 0 until 12) for (dir in listOf(1, -1)) {
                val plan = VisionPlan.build(region, before.candles, scan, h, dir, 0.58, "evaluando", if (dir > 0) 40.0 else -40.0,
                    dir, "racha4", "sobrecompra", 30, 0.44, "3 velas rojas")
                assertTrue(plan.lines.isNotEmpty())
                val drawn = px.copyOf()
                VisionPlan.rasterize(plan, drawn, w, h)
                val after = read(drawn, w, h)
                assertEquals("$f scan=$scan dir=$dir", before.candles, after.candles)
            }
        }
    }

    @Test fun nivelesFijosNoCambianLaLectura() {
        for (f in listOf("grafico_limpio.rgb.gz", "grafico_indicadores.rgb.gz")) {
            val (px, w, h) = load(f)
            val before = read(px, w, h)
            val ys = (0 until 6).map { region[1] + 5 + it * (region[3] - region[1] - 10) / 5 }
            val marks = ys.mapIndexed { i, y -> VisionPlan.LevelMark(y, if (i % 2 == 0) "R ×${i + 1}" else "S↺ ×$i", i % 2 == 1) }
            val plan = VisionPlan.build(region, before.candles, 2, h, 1, 0.6, "evaluando", 30.0, -1, "racha5", "normal", 0, 0.5, "", marks)
            val lastX = before.candles.last().x1
            val lvLines = plan.lines.filter { it.y0 == it.y1 && (it.color == VisionPlan.GREY || it.color == VisionPlan.ORANGE || it.color == VisionPlan.SKY) && it.y0 > region[1] && it.y0 < region[3] }  // V4.0: niveles de color
            assertTrue("dibuja los niveles: ${lvLines.size}", lvLines.size >= 6)
            for (l in lvLines) assertTrue("nivel solo a la derecha de la última vela", minOf(l.x0, l.x1) > lastX)
            assertTrue(plan.texts.any { it.text.startsWith("RACHA 5") })
            val drawn = px.copyOf()
            VisionPlan.rasterize(plan, drawn, w, h)
            assertEquals(f, before.candles, read(drawn, w, h).candles)
        }
    }

    @Test fun textosFueraDeLaZonaDeLectura() {
        val (px, w, h) = load("grafico_limpio.rgb.gz")
        val r = read(px, w, h)
        val plan = VisionPlan.build(region, r.candles, 0, h, 1, 0.6, "evaluando", 30.0, 0, "", "normal", 0, 0.5, "")
        val lastX = r.candles.last().x1
        for (t in plan.texts) assertTrue("texto \"${t.text}\" en y=${t.y}", t.y > region[3] || t.x > lastX)
        for (p in plan.panels) assertTrue(p.top > region[3])
        // v9.20: el panel ya no se dibuja en el gráfico (va en la tarjeta).
        assertTrue(plan.panels.isEmpty() && plan.texts.none { it.panelLine >= 0 })
        val withPanel = VisionPlan.build(region, r.candles, 0, h, 1, 0.6, "evaluando", 30.0, 0, "", "normal", 0, 0.5, "", panel = true)
        assertTrue(withPanel.texts.count { it.panelLine >= 0 } == 3)
    }

    /** v9.20: el escáner marca cada vela FUERA de la zona de lectura y sigue la vela analizada. */
    @Test fun escanerFueraDeLaZona() {
        val (px, w, h) = load("grafico_limpio.rgb.gz")
        val r = read(px, w, h)
        for (scan in listOf(0, 7, 29, 45)) {
            val plan = VisionPlan.build(region, r.candles, scan, h, 0, 0.5, "", 0.0, 0, "", "normal", 0, 0.5, "")
            val inside = plan.lines.filter { !it.dashed && maxOf(it.y0, it.y1) >= region[1] && minOf(it.y0, it.y1) <= region[3] }
            assertTrue("sin dirección ni niveles, nada sólido dentro de la zona: $inside", inside.isEmpty())
            val white = plan.lines.filter { it.color == VisionPlan.WHITE }
            val c = r.candles[Math.floorMod(scan, r.candles.size)]
            assertTrue(white.isNotEmpty() && white.all { (it.x0 + it.x1) / 2 in c.x0..c.x1 })
        }
        assertTrue(VisionPlan.cardLine(30, 4, 1, 0.58, "sobreventa", -1, "racha4", 30, 0.56).startsWith("leyendo 5/30 · ▲ 58 %"))
    }

    /** v9.16: con una operación abierta (etiqueta "Đ 100 ↓" de Olymp encima de las últimas velas) la capa se sigue dibujando. */
    @Test fun capaConOperacionAbierta() {
        val (px, w, h) = load("operacion_abierta_baja.rgb.gz")
        val reg = intArrayOf(36, 336, 558, 940)
        val r = ChartReader.readCore(px, w, h, reg[0], reg[1], reg[2], reg[3], null, 6, true)
        assertTrue("detecta la etiqueta de Olymp", r.overlay)
        assertTrue("velas visibles: ${r.candles.size}", r.candles.size in 4..19)   // menos de 20: el motor no queda listo
        val plan = VisionPlan.build(reg, r.candles, 3, h, 0, 0.5, "operación ▼ va ganando · quedan 30s", 0.0, 0, "", "normal", 0, 0.5, "")
        assertTrue(plan.lines.size > 20)
        val drawn = px.copyOf()
        VisionPlan.rasterize(plan, drawn, w, h)
        assertEquals(r.candles, ChartReader.readCore(drawn, w, h, reg[0], reg[1], reg[2], reg[3], null, 6, true).candles)
    }
}
