package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.util.zip.GZIPInputStream

/** V6.0: la capa del cerebro de régimen sobre capturas reales no cambia ninguna vela leída. */
class V6VisionTest {
    private fun load(name: String): Triple<IntArray, Int, Int> {
        val input = DataInputStream(GZIPInputStream(javaClass.classLoader!!.getResourceAsStream(name)))
        val w = input.readInt(); val h = input.readInt()
        val b = ByteArray(w * h * 3); input.readFully(b)
        return Triple(IntArray(w * h) { i -> (0xff shl 24) or ((b[3 * i].toInt() and 0xff) shl 16) or ((b[3 * i + 1].toInt() and 0xff) shl 8) or (b[3 * i + 2].toInt() and 0xff) }, w, h)
    }
    private val region = intArrayOf(36, 351, 558, 957)
    private fun read(px: IntArray, w: Int, h: Int) = ChartReader.readCore(px, w, h, region[0], region[1], region[2], region[3], null, 6, true)

    private fun layer(cs: List<Candle>, dir: Int): VisionPlan.V6Layer {
        val n = cs.size
        val closes = cs.map { it.closeY.toDouble() }
        val mf = IntArray(n) { i -> closes.subList(maxOf(0, i - 3), i + 1).average().toInt() }
        val mm = IntArray(n) { i -> closes.subList(maxOf(0, i - 12), i + 1).average().toInt() }
        val hi = cs.minOf { it.highY }; val lo = cs.maxOf { it.lowY }
        val zonas = listOf(Triple(hi + 4, 4, "R"), Triple((hi + lo) / 2, 2, "S"), Triple(lo - 4, 3, "S"))
        val regs = List(n) { i -> listOf("rango", "transicion", "tend_alcista", "tend_alcista", "caos", "tend_bajista")[(i / 6) % 6] }
        return VisionPlan.V6Layer(zonas, mf, mm, regs, if (dir > 0) "SUBE" else "ESPERAR", dir, 0.61, "tend_alcista", 0.27, "Continuación", 60)
    }

    @Test fun capaV6NoCambiaLaLectura() {
        for (f in listOf("grafico_limpio.rgb.gz", "grafico_indicadores.rgb.gz")) {
            val (px, w, h) = load(f)
            val before = read(px, w, h)
            for (dir in listOf(1, 0, -1)) {
                val plan = VisionPlan.build(region, before.candles, 3, h, dir, 0.6, "evaluando", 0.0, 0, "", "normal", 0, 0.5, "",
                    bannerDir = dir, v6 = layer(before.candles, dir))
                assertTrue(plan.rects.isNotEmpty())
                val lastX = before.candles.last().x1
                for (r in plan.rects) assertTrue("rect fuera de las velas: $r", r.left > lastX || r.top > region[3])
                val drawn = px.copyOf()
                VisionPlan.rasterize(plan, drawn, w, h)
                assertEquals("$f dir=$dir", before.candles, read(drawn, w, h).candles)
                if (f == "grafico_indicadores.rgb.gz" && dir == 1) preview(plan, px, w, h)
            }
        }
    }

    /** Vista previa (solo para revisar el diseño): captura en crudo + plan en texto, se dibujan fuera de la prueba. */
    private fun preview(plan: VisionPlan.Plan, px: IntArray, w: Int, h: Int) {
        val out = java.io.DataOutputStream(java.io.FileOutputStream("/tmp/v6prev.raw"))
        out.writeInt(w); out.writeInt(h); for (v in px) out.writeInt(v); out.close()
        val sb = StringBuilder()
        for (r in plan.rects) sb.append("R\t${r.left}\t${r.top}\t${r.right}\t${r.bottom}\t${r.color}\n")
        for (l in plan.lines) sb.append("L\t${l.x0}\t${l.y0}\t${l.x1}\t${l.y1}\t${l.color}\t${l.dashed}\n")
        for (t in plan.texts.filter { it.panelLine < 0 }) sb.append("T\t${t.x}\t${t.y}\t${t.sizeSp}\t${t.color}\t${t.text}\n")
        java.io.File("/tmp/v6prev.txt").writeText(sb.toString())
    }
}
